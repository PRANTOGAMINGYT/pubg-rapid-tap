package com.pranto.rapidtap.engine

import android.content.Context
import android.os.Build
import android.os.Process as AndroidProcess
import com.pranto.rapidtap.data.EngineType
import com.pranto.rapidtap.data.RootStatus
import com.pranto.rapidtap.data.RuntimeState
import java.io.IOException
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.LockSupport
import kotlin.concurrent.thread

/**
 * Root engine: writes Linux evdev multitouch events straight to the touchscreen's /dev/input/eventN
 * node through ONE long-lived `su` process (`tee <device>`), so there is no process spawn per tap.
 *
 * The injected finger uses the panel's highest MT slot, so it coexists with the real finger that is
 * holding the floating button (slot 0). Because it comes from the same input device, Android sees it
 * as a second pointer of the real touchscreen. No scripts are executed, nothing is modified on disk.
 *
 * Why not /dev/uinput: creating a uinput device needs ioctl() calls, which cannot be made from
 * Kotlin/Java without shipping a native helper binary. That would mean executing our own binary as
 * root, which this engine deliberately avoids.
 */
class RootEngine(private val appContext: Context) : ClickEngine {
    override val type = EngineType.ROOT

    @Volatile private var device: TouchDevice? = null
    @Volatile private var session: Session? = null
    @Volatile private var activeToken = 0L
    private var tokenSeq = 0L // touched from the main thread only
    @Volatile private var worker: Thread? = null
    @Volatile private var contactDown = false
    private var trackingCounter = 0
    private val sessionLock = Any()

    private class Session(val process: Process, val out: OutputStream)
    private class ShellResult(val exitCode: Int, val output: String)

    private val eventSize = if (Build.SUPPORTED_64_BIT_ABIS.isNotEmpty()) 24 else 16

    // ------------------------------------------------------------------ status

    override fun unavailableReason(): String? = when (val s = RuntimeState.rootStatus.value) {
        is RootStatus.Ready -> if (device == null) "Root engine is not prepared yet" else null
        RootStatus.Unknown -> "Root access has not been checked yet"
        RootStatus.Checking -> "Checking root access..."
        is RootStatus.Denied -> s.reason
        is RootStatus.Unsupported -> s.reason
    }

    /** Blocking (shows the root manager prompt). Call from a background thread. */
    fun prepare(): RootStatus {
        RuntimeState.rootStatus.value = RootStatus.Checking
        val status = try {
            detect()
        } catch (e: Exception) {
            RootStatus.Unsupported("Root check failed: ${e.message ?: e.javaClass.simpleName}")
        }
        if (status !is RootStatus.Ready) device = null
        RuntimeState.rootStatus.value = status
        return status
    }

    private fun detect(): RootStatus {
        val id = try {
            runSu("id", 40)
        } catch (e: IOException) {
            return RootStatus.Unsupported("No su binary found. This device is not rooted.")
        } ?: return RootStatus.Denied("Superuser request timed out.")
        if (id.exitCode != 0 || !id.output.contains("uid=0")) {
            return RootStatus.Denied("Superuser permission was denied.")
        }

        val list = runSu("getevent -lp", 20)
        if (list == null || list.exitCode != 0) {
            return RootStatus.Unsupported("Could not list input devices (getevent failed).")
        }
        val dev = chooseDevice(GeteventParser.parse(list.output))
            ?: return RootStatus.Unsupported("No multi-touch touchscreen found in /dev/input.")
        if (dev.trackingMax < 0 || dev.slotMax < 1) {
            return RootStatus.Unsupported(
                "The touch panel reports a single contact only, so a second finger cannot be injected next to the real one."
            )
        }
        if (!DEVICE_PATH.matches(dev.path)) {
            return RootStatus.Unsupported("Unexpected input device path.")
        }
        val writable = runSu("test -w ${dev.path}", 10)
        if (writable == null || writable.exitCode != 0) {
            return RootStatus.Unsupported("${dev.path} is not writable even as root (blocked by SELinux or the kernel).")
        }
        grantOverlayPermission()
        device = dev
        return RootStatus.Ready(
            "evdev injection, ${dev.path} (${dev.name}), ${dev.xMax + 1}x${dev.yMax + 1}, slot ${dev.slotMax}"
        )
    }

    /**
     * Root can grant the "Display over other apps" app-op directly, so the floating button works
     * without the user toggling it manually. Only fixed, validated package names are passed to su.
     */
    private fun grantOverlayPermission() {
        val pkg = appContext.packageName
        if (!PACKAGE_NAME.matches(pkg)) return
        val r = try {
            runSu("appops set $pkg SYSTEM_ALERT_WINDOW allow", 15)
        } catch (_: IOException) {
            null
        }
        if (r == null || r.exitCode != 0) {
            try {
                runSu("cmd appops set $pkg SYSTEM_ALERT_WINDOW allow", 15)
            } catch (_: IOException) {
            }
        }
    }

    private fun chooseDevice(all: List<TouchDevice>): TouchDevice? {
        val usable = all.filter { it.xMax > it.xMin && it.yMax > it.yMin && it.slotMax >= 0 }
        val direct = usable.filter { it.direct }
        val pool = if (direct.isNotEmpty()) direct else usable
        return pool.maxByOrNull { (it.xMax - it.xMin).toLong() * (it.yMax - it.yMin) }
    }

    /**
     * Runs a FIXED command through `su -c`. Only constant strings and a path that already matched
     * [DEVICE_PATH] are ever passed in, never user input.
     */
    private fun runSu(command: String, timeoutSec: Long): ShellResult? {
        val p = ProcessBuilder("su", "-c", command).redirectErrorStream(true).start()
        runCatching { p.outputStream.close() }
        val sb = StringBuilder()
        val reader = thread(name = "rapidtap-su-read", isDaemon = true) {
            try {
                p.inputStream.bufferedReader().use { r ->
                    val buf = CharArray(4096)
                    while (true) {
                        val n = r.read(buf)
                        if (n < 0) break
                        sb.append(buf, 0, n)
                    }
                }
            } catch (_: IOException) {
            }
        }
        if (!p.waitFor(timeoutSec, TimeUnit.SECONDS)) {
            p.destroyForcibly()
            reader.join(500)
            return null
        }
        reader.join(2000)
        return ShellResult(p.exitValue(), sb.toString())
    }

    // ------------------------------------------------------------------ clicking

    override fun press(request: PressRequest, intervalMs: () -> Int) {
        val dev = device ?: return
        val token = ++tokenSeq
        activeToken = token
        val previous = worker
        worker = thread(name = "rapidtap-root", isDaemon = true) {
            AndroidProcess.setThreadPriority(AndroidProcess.THREAD_PRIORITY_URGENT_DISPLAY)
            try {
                previous?.join(300)
            } catch (_: InterruptedException) {
            }
            runLoop(token, dev, request, intervalMs)
        }
    }

    override fun release() {
        activeToken = 0L
        worker?.let { LockSupport.unpark(it) }
    }

    /** Stops clicking, lifts the contact and closes the root shell. */
    fun close() {
        release()
        worker?.join(300)
        liftQuietly()
        closeSession()
    }

    private fun runLoop(token: Long, dev: TouchDevice, req: PressRequest, intervalMs: () -> Int) {
        val (rx, ry) = dev.map(req.x, req.y, req.screenWidth, req.screenHeight, req.rotation)
        var next = System.nanoTime() + req.initialDelayMs * 1_000_000L
        try {
            val s = obtainSession(dev)
            while (activeToken == token) {
                if (!sleepUntil(next, token)) break
                val interval = intervalMs().coerceAtLeast(MIN_INTERVAL_MS)
                writeFrame(s, downFrame(dev, rx, ry, nextTrackingId(dev)))
                contactDown = true
                val holdNs = (interval / 3L).coerceIn(2L, 12L) * 1_000_000L
                sleepUntil(System.nanoTime() + holdNs, token) // returns early on release; we lift right after
                writeFrame(s, upFrame(dev))
                contactDown = false
                next += interval * 1_000_000L
                val now = System.nanoTime()
                if (next < now) next = now
            }
        } catch (e: IOException) {
            RuntimeState.events.tryEmit("Root injection stopped: ${e.message ?: "stream closed"}")
            closeSession()
        } finally {
            if (contactDown) liftQuietly()
        }
    }

    /** Parks until [deadlineNs]; returns false as soon as this press has been released. */
    private fun sleepUntil(deadlineNs: Long, token: Long): Boolean {
        while (true) {
            if (activeToken != token) return false
            val remaining = deadlineNs - System.nanoTime()
            if (remaining <= 0L) return true
            LockSupport.parkNanos(this, remaining)
        }
    }

    // ------------------------------------------------------------------ su stream

    private fun obtainSession(dev: TouchDevice): Session = synchronized(sessionLock) {
        val existing = session
        if (existing != null && existing.process.isAlive) return existing
        closeSession()
        require(DEVICE_PATH.matches(dev.path)) { "bad device path" }
        val p = ProcessBuilder("su", "-c", "tee ${dev.path}")
            .redirectErrorStream(true)
            .redirectOutput(java.io.File("/dev/null"))
            .start()
        Session(p, p.outputStream).also { session = it }
    }

    private fun closeSession() = synchronized(sessionLock) {
        val s = session ?: return@synchronized
        session = null
        runCatching { s.out.close() }
        runCatching { s.process.destroy() }
    }

    private fun writeFrame(s: Session, bytes: ByteArray) {
        s.out.write(bytes)
        s.out.flush()
    }

    /** Best effort: sends "tracking id -1" for our slot so no contact is ever left pressed. */
    private fun liftQuietly() {
        val dev = device
        val s = session
        if (dev != null && s != null) {
            runCatching { writeFrame(s, upFrame(dev)) }
        }
        contactDown = false
    }

    // ------------------------------------------------------------------ evdev frames

    private fun nextTrackingId(dev: TouchDevice): Int {
        val span = maxOf(1, dev.trackingMax / 2)
        val base = maxOf(0, dev.trackingMax - span)
        return base + (trackingCounter++ % span)
    }

    private fun downFrame(d: TouchDevice, x: Int, y: Int, id: Int): ByteArray {
        val ev = ArrayList<IntArray>(8)
        ev += intArrayOf(EV_ABS, ABS_MT_SLOT, d.slotMax)
        ev += intArrayOf(EV_ABS, ABS_MT_TRACKING_ID, id)
        ev += intArrayOf(EV_ABS, ABS_MT_POSITION_X, x)
        ev += intArrayOf(EV_ABS, ABS_MT_POSITION_Y, y)
        d.pressureMax?.let { ev += intArrayOf(EV_ABS, ABS_MT_PRESSURE, maxOf(1, it / 3)) }
        d.touchMajorMax?.let { ev += intArrayOf(EV_ABS, ABS_MT_TOUCH_MAJOR, minOf(it, 6).coerceAtLeast(1)) }
        ev += intArrayOf(EV_SYN, SYN_REPORT, 0)
        return frame(ev)
    }

    private fun upFrame(d: TouchDevice): ByteArray = frame(
        listOf(
            intArrayOf(EV_ABS, ABS_MT_SLOT, d.slotMax),
            intArrayOf(EV_ABS, ABS_MT_TRACKING_ID, -1),
            intArrayOf(EV_SYN, SYN_REPORT, 0),
        )
    )

    /** struct input_event = timeval (zeroed, the kernel stamps it) + u16 type + u16 code + s32 value. */
    private fun frame(events: List<IntArray>): ByteArray {
        val buf = ByteBuffer.allocate(eventSize * events.size).order(ByteOrder.LITTLE_ENDIAN)
        for (e in events) {
            buf.position(buf.position() + eventSize - 8)
            buf.putShort(e[0].toShort())
            buf.putShort(e[1].toShort())
            buf.putInt(e[2])
        }
        return buf.array()
    }

    private companion object {
        const val MIN_INTERVAL_MS = 10
        val DEVICE_PATH = Regex("^/dev/input/event[0-9]{1,3}$")
        val PACKAGE_NAME = Regex("^[A-Za-z0-9_.]+$")

        const val EV_SYN = 0
        const val EV_ABS = 3
        const val SYN_REPORT = 0
        const val ABS_MT_SLOT = 0x2f
        const val ABS_MT_TOUCH_MAJOR = 0x30
        const val ABS_MT_POSITION_X = 0x35
        const val ABS_MT_POSITION_Y = 0x36
        const val ABS_MT_TRACKING_ID = 0x39
        const val ABS_MT_PRESSURE = 0x3a
    }
}

/** Touchscreen axes as reported by `getevent -lp`. */
data class TouchDevice(
    val path: String,
    val name: String,
    val direct: Boolean,
    val xMin: Int,
    val xMax: Int,
    val yMin: Int,
    val yMax: Int,
    val slotMax: Int,
    val trackingMax: Int,
    val pressureMax: Int?,
    val touchMajorMax: Int?,
) {
    /** Screen pixels (current orientation) to raw panel coordinates (panel's natural orientation). */
    fun map(x: Float, y: Float, w: Int, h: Int, rotation: Int): Pair<Int, Int> {
        val fx = (x / w.coerceAtLeast(1)).coerceIn(0f, 1f)
        val fy = (y / h.coerceAtLeast(1)).coerceIn(0f, 1f)
        val (nx, ny) = when (rotation) {
            1 -> (1f - fy) to fx          // ROTATION_90
            2 -> (1f - fx) to (1f - fy)   // ROTATION_180
            3 -> fy to (1f - fx)          // ROTATION_270
            else -> fx to fy              // ROTATION_0
        }
        return Pair(
            xMin + Math.round(nx * (xMax - xMin)),
            yMin + Math.round(ny * (yMax - yMin)),
        )
    }
}

internal object GeteventParser {
    private val DEVICE = Regex("add device \\d+:\\s*(/dev/input/event\\d+)")
    private val NAME = Regex("name:\\s*\"(.*)\"")
    private val AXIS =
        Regex("(ABS_MT_[A-Z_]+|ABS_X|ABS_Y)\\s*:\\s*value\\s+-?\\d+,\\s*min\\s+(-?\\d+),\\s*max\\s+(-?\\d+)")

    fun parse(text: String): List<TouchDevice> {
        val out = ArrayList<TouchDevice>()
        var path: String? = null
        var name = ""
        var direct = false
        val axes = HashMap<String, IntArray>()

        fun flush() {
            val p = path ?: return
            val x = axes["ABS_MT_POSITION_X"]
            val y = axes["ABS_MT_POSITION_Y"]
            if (x != null && y != null) {
                out += TouchDevice(
                    path = p,
                    name = name,
                    direct = direct,
                    xMin = x[0], xMax = x[1], yMin = y[0], yMax = y[1],
                    slotMax = axes["ABS_MT_SLOT"]?.get(1) ?: -1,
                    trackingMax = axes["ABS_MT_TRACKING_ID"]?.get(1) ?: -1,
                    pressureMax = axes["ABS_MT_PRESSURE"]?.get(1)?.takeIf { it > 0 },
                    touchMajorMax = axes["ABS_MT_TOUCH_MAJOR"]?.get(1)?.takeIf { it > 0 },
                )
            }
            axes.clear()
        }

        for (line in text.lineSequence()) {
            val d = DEVICE.find(line)
            if (d != null) {
                flush()
                path = d.groupValues[1]
                name = ""
                direct = false
                continue
            }
            NAME.find(line)?.let { name = it.groupValues[1] }
            if (line.contains("INPUT_PROP_DIRECT")) direct = true
            AXIS.find(line)?.let {
                axes[it.groupValues[1]] = intArrayOf(it.groupValues[2].toInt(), it.groupValues[3].toInt())
            }
        }
        flush()
        return out
    }
}
