package com.pranto.rapidtap.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import java.io.File
import kotlin.math.roundToInt

/** Fixed white-app colors with button/control accents supplied by the selected preset. */
data class AppColors(
    val bg: Color,
    val panel: Color,
    val card: Color,
    val stroke: Color,
    val accent: Color,
    val good: Color,
    val amber: Color,
    val danger: Color,
    val text: Color,
    val dim: Color,
    val isDark: Boolean,
)

/** A selectable theme. Only button/control accent colors change; app surfaces stay white. */
data class ThemePreset(
    val id: String,
    val name: String,
    val accent: Color,
    val good: Color,
    val amber: Color,
) {
    fun colors(): AppColors = AppColors(
        bg = Color(0xFFF3F4F8),
        panel = Color(0xFFFFFFFF),
        card = Color(0xFFFFFFFF),
        stroke = Color(0x220F1015),
        accent = accent,
        good = good,
        amber = amber,
        danger = Color(0xFFD94343),
        text = Color(0xFF14161E),
        dim = Color(0xFF5D6478),
        isDark = false,
    )
}

object ThemePresets {
    val all: List<ThemePreset> = listOf(
        ThemePreset(
            id = "classic", name = "Classic",
            accent = Color(0xFF4F5BD5), good = Color(0xFF0E9F6E), amber = Color(0xFFB45309),
        ),
        ThemePreset(
            id = "ocean", name = "Ocean",
            accent = Color(0xFF0284C7), good = Color(0xFF0D9488), amber = Color(0xFFB45309),
        ),
        ThemePreset(
            id = "emerald", name = "Emerald",
            accent = Color(0xFF059669), good = Color(0xFF16A34A), amber = Color(0xFFB45309),
        ),
        ThemePreset(
            id = "sunset", name = "Sunset",
            accent = Color(0xFFD97706), good = Color(0xFF16A34A), amber = Color(0xFFA16207),
        ),
        ThemePreset(
            id = "violet", name = "Violet",
            accent = Color(0xFF9333EA), good = Color(0xFF16A34A), amber = Color(0xFFB45309),
        ),
    )

    fun byId(id: String): ThemePreset = all.firstOrNull { it.id == id } ?: all.first()
}

/**
 * Global palette backed by Compose snapshot state: every composable that reads [Palette.accent],
 * [Palette.card], etc. recomposes automatically when [apply] is called.
 */
object Palette {
    private var current by mutableStateOf(ThemePresets.byId("classic").colors())

    val isDark get() = current.isDark
    val bg get() = current.bg
    val panel get() = current.panel
    val card get() = current.card
    val stroke get() = current.stroke
    val accent get() = current.accent
    val good get() = current.good
    val amber get() = current.amber
    val danger get() = current.danger
    val text get() = current.text
    val dim get() = current.dim

    fun apply(presetId: String) {
        val next = ThemePresets.byId(presetId).colors()
        if (next != current) current = next
    }
}

/** Decodes an image file, downsampled so it fits comfortably in memory. */
private fun decodeBitmapFile(path: String, maxDim: Int): Bitmap? {
    if (path.isEmpty()) return null
    if (!File(path).exists()) return null
    return try {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (bounds.outWidth / sample > maxDim || bounds.outHeight / sample > maxDim) sample *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        BitmapFactory.decodeFile(path, opts)
    } catch (_: Throwable) {
        null
    }
}

/** Decodes a user-picked background image, downsampled so it fits comfortably in memory. */
fun loadThemeImage(path: String, maxDim: Int = 1600): ImageBitmap? =
    decodeBitmapFile(path, maxDim)?.asImageBitmap()

/** Decodes a bundled default background image from assets. */
fun loadAssetThemeImage(context: android.content.Context, assetName: String): ImageBitmap? = try {
    context.assets.open(assetName).use { BitmapFactory.decodeStream(it) }?.asImageBitmap()
} catch (_: Throwable) {
    null
}

/**
 * Renders the crop described by the preview in the crop dialog:
 *  - [aspect] is output width / height,
 *  - [zoom] is the zoom multiplier (1 = largest crop box with this aspect that fits the image),
 *  - [centerX] / [centerY] are the crop centre as a fraction (0..1) of the image width / height.
 * The crop rect always stays inside the image, so the result never has empty/black borders.
 * The result is saved as a JPEG at [dstPath].
 */
fun cropThemeImage(
    srcPath: String,
    dstPath: String,
    aspect: Float,
    zoom: Float,
    centerX: Float,
    centerY: Float,
): Boolean {
    val src = decodeBitmapFile(srcPath, 2400) ?: return false
    var out: Bitmap? = null
    return try {
        val a = aspect.coerceIn(0.3f, 3f)
        val z = zoom.coerceIn(1f, 4f)
        val outW: Int
        val outH: Int
        if (a >= 1f) {
            outW = 1920
            outH = (1920f / a).roundToInt().coerceAtLeast(1)
        } else {
            outH = 1920
            outW = (1920f * a).roundToInt().coerceAtLeast(1)
        }
        val iw = src.width.toFloat()
        val ih = src.height.toFloat()
        // Largest crop rect with the requested aspect that fits the source image.
        val baseCropW: Float
        val baseCropH: Float
        if (iw / ih > a) {
            baseCropH = ih
            baseCropW = ih * a
        } else {
            baseCropW = iw
            baseCropH = iw / a
        }
        val cropW = baseCropW / z
        val cropH = baseCropH / z
        val left = (centerX.coerceIn(0f, 1f) * iw - cropW / 2f)
            .coerceIn(0f, (iw - cropW).coerceAtLeast(0f))
        val top = (centerY.coerceIn(0f, 1f) * ih - cropH / 2f)
            .coerceIn(0f, (ih - cropH).coerceAtLeast(0f))
        val sx = outW / cropW
        val sy = outH / cropH
        val matrix = Matrix().apply {
            setScale(sx, sy)
            postTranslate(-left * sx, -top * sy)
        }
        val bmp = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        out = bmp
        val canvas = Canvas(bmp)
        canvas.drawColor(android.graphics.Color.BLACK)
        canvas.drawBitmap(src, matrix, Paint(Paint.FILTER_BITMAP_FLAG))

        val dst = File(dstPath)
        dst.parentFile?.mkdirs()
        val tmp = File(dstPath + ".tmp")
        val ok = tmp.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 92, it) }
        if (ok) {
            if (dst.exists()) dst.delete()
            tmp.renameTo(dst)
        } else {
            tmp.delete()
        }
        ok && dst.exists()
    } catch (_: Throwable) {
        false
    } finally {
        out?.recycle()
        src.recycle()
    }
}

@Composable
fun RapidTapTheme(content: @Composable () -> Unit) {
    val scheme = lightColorScheme(
        primary = Palette.accent,
        onPrimary = Color.White,
        background = Palette.bg,
        surface = Palette.card,
        onSurface = Palette.text,
        onBackground = Palette.text,
        secondary = Palette.good,
    )
    MaterialTheme(colorScheme = scheme, content = content)
}
