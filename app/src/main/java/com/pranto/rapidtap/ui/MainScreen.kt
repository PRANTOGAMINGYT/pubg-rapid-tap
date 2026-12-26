package com.pranto.rapidtap.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.pranto.rapidtap.RapidTapApp
import com.pranto.rapidtap.data.EngineResolver
import com.pranto.rapidtap.data.EngineType
import com.pranto.rapidtap.data.Limits
import com.pranto.rapidtap.data.RootStatus
import com.pranto.rapidtap.data.RuntimeState
import com.pranto.rapidtap.service.OverlayService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

@Composable
fun MainScreen(app: RapidTapApp, requestNotifications: () -> Unit) {
    val ctx = LocalContext.current
    val activity = ctx as ComponentActivity
    val scope = rememberCoroutineScope()

    var tick by remember { mutableIntStateOf(0) }
    DisposableEffect(activity) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) tick++
        }
        activity.lifecycle.addObserver(observer)
        onDispose { activity.lifecycle.removeObserver(observer) }
    }

    val settings by app.settings.state.collectAsState()
    val a11yOn by RuntimeState.accessibilityConnected.collectAsState()
    val running by RuntimeState.overlayRunning.collectAsState()
    val rootStatus by RuntimeState.rootStatus.collectAsState()

    val overlayOk = remember(tick) { Settings.canDrawOverlays(ctx) }
    val notifOk = remember(tick) {
        Build.VERSION.SDK_INT < 33 ||
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
    }
    var advanced by remember { mutableStateOf(false) }

    fun selectEngine(type: EngineType) {
        app.settings.update { it.copy(engine = type) }
        if (type == EngineType.ROOT) {
            scope.launch(Dispatchers.IO) {
                val st = app.rootEngine.prepare()
                if (st !is RootStatus.Ready) {
                    app.settings.update { it.copy(engine = EngineType.ACCESSIBILITY) }
                }
            }
        }
    }

    val active = EngineResolver.resolve(settings.engine, rootStatus)
    val rootLine = when (val r = rootStatus) {
        is RootStatus.Ready -> "Root: granted. ${r.summary}"
        RootStatus.Checking -> "Root: waiting for the root manager..."
        is RootStatus.Denied -> "Root: ${r.reason}"
        is RootStatus.Unsupported -> "Root: ${r.reason}"
        RootStatus.Unknown -> "Root: not checked yet"
    }

    Column(
        Modifier
            .fillMaxSize()
            .background(Palette.bg)
            .statusBarsPadding()
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Column {
            Text("Rapid Tap", color = Palette.text, fontSize = 28.sp, fontWeight = FontWeight.Bold)
            Text(
                "Hold the floating button to fire rapid taps. Release to stop.",
                color = Palette.dim,
                fontSize = 14.sp,
            )
        }

        Card {
            SectionTitle("Setup")
            PermissionRow(
                title = "Display over other apps",
                why = "Draws the floating button above your game.",
                granted = overlayOk,
                action = "Grant",
            ) {
                runCatching {
                    ctx.startActivity(
                        Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${ctx.packageName}"))
                    )
                }
            }
            PermissionRow(
                title = "Accessibility service",
                why = "Lets the Accessibility Engine inject the taps. Not needed for the Root Engine. " +
                    "If the switch is greyed out: App info, three-dot menu, Allow restricted settings.",
                granted = a11yOn,
                action = "Open",
            ) { runCatching { ctx.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) } }
            if (Build.VERSION.SDK_INT >= 33) {
                PermissionRow(
                    title = "Notifications",
                    why = "Shows a notification with a Stop button while the button is on screen.",
                    granted = notifOk,
                    action = "Allow",
                ) { requestNotifications() }
            }
        }

        Card {
            SectionTitle("Engine")
            EngineRow(
                title = "Accessibility Engine",
                sub = if (a11yOn) "No root. Service enabled." else "No root. Service not enabled.",
                selected = settings.engine == EngineType.ACCESSIBILITY,
            ) { selectEngine(EngineType.ACCESSIBILITY) }
            EngineRow(
                title = "Root Engine",
                sub = "Needs superuser (Magisk, KernelSU, APatch).",
                selected = settings.engine == EngineType.ROOT,
            ) { selectEngine(EngineType.ROOT) }
            Spacer(Modifier.height(4.dp))
            Text(
                "Active: ${if (active.type == EngineType.ROOT) "Root Engine" else "Accessibility Engine"}",
                color = Palette.good,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
            )
            active.note?.let { Text(it, color = Palette.amber, fontSize = 12.sp) }
            Text(rootLine, color = Palette.dim, fontSize = 12.sp)
        }

        Button(
            onClick = {
                if (running) ctx.stopService(Intent(ctx, OverlayService::class.java))
                else ContextCompat.startForegroundService(ctx, Intent(ctx, OverlayService::class.java))
            },
            enabled = overlayOk,
            modifier = Modifier.fillMaxWidth().height(54.dp),
            shape = RoundedCornerShape(16.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = if (running) Palette.danger else Palette.accent,
                disabledContainerColor = Palette.card,
            ),
        ) {
            Text(
                if (running) "Stop floating button" else "Start floating button",
                color = if (overlayOk) Palette.bg else Palette.dim,
                fontWeight = FontWeight.SemiBold,
            )
        }
        if (!overlayOk) {
            Text("Grant \"Display over other apps\" to start.", color = Palette.amber, fontSize = 12.sp)
        }
        Text(
            "Tap the small edit icon next to the button to set interval, transparency, sizes and position.",
            color = Palette.dim,
            fontSize = 12.sp,
        )

        Card {
            Row(
                Modifier.fillMaxWidth().clickable { advanced = !advanced },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SectionTitle("Advanced settings", Modifier.weight(1f))
                Text(if (advanced) "Hide" else "Show", color = Palette.dim, fontSize = 13.sp)
            }
            AnimatedVisibility(advanced) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Root Mode", color = Palette.text, fontSize = 14.sp)
                            Text(
                                "Requests superuser. Falls back to Accessibility if denied.",
                                color = Palette.dim,
                                fontSize = 12.sp,
                            )
                        }
                        Switch(
                            checked = settings.engine == EngineType.ROOT,
                            onCheckedChange = { selectEngine(if (it) EngineType.ROOT else EngineType.ACCESSIBILITY) },
                            colors = SwitchDefaults.colors(checkedTrackColor = Palette.accent),
                        )
                    }
                    OutlinedButton(
                        onClick = { scope.launch(Dispatchers.IO) { app.rootEngine.prepare() } },
                        shape = RoundedCornerShape(12.dp),
                    ) { Text("Re-check root", color = Palette.text) }

                    Column {
                        Row {
                            Text("Safety auto-stop", color = Palette.text, fontSize = 14.sp, modifier = Modifier.weight(1f))
                            Text(
                                if (settings.safetyTimeoutSec == 0) "Off" else "${settings.safetyTimeoutSec} s",
                                color = Palette.dim,
                                fontSize = 12.sp,
                            )
                        }
                        Slider(
                            value = settings.safetyTimeoutSec.toFloat(),
                            onValueChange = { v -> app.settings.update { it.copy(safetyTimeoutSec = (v / 5f).roundToInt() * 5) } },
                            valueRange = 0f..Limits.SAFETY_MAX_SEC.toFloat(),
                            colors = SliderDefaults.colors(
                                thumbColor = Palette.accent,
                                activeTrackColor = Palette.accent,
                                inactiveTrackColor = Palette.stroke,
                            ),
                        )
                        Text(
                            "Releases a hold after this time even if Android never reports the finger lifting.",
                            color = Palette.dim,
                            fontSize = 12.sp,
                        )
                    }
                    Text(
                        "Root Engine writes touch events to your touchscreen's /dev/input node through su. " +
                            "It runs no scripts and changes nothing on the system.",
                        color = Palette.dim,
                        fontSize = 12.sp,
                    )
                }
            }
        }
        Spacer(Modifier.height(12.dp))
    }
}

@Composable
private fun Card(content: @Composable () -> Unit) {
    val shape = RoundedCornerShape(20.dp)
    Column(
        Modifier
            .fillMaxWidth()
            .background(Palette.card, shape)
            .border(1.dp, Palette.stroke, shape)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) { content() }
}

@Composable
private fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(text, color = Palette.text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, modifier = modifier)
}

@Composable
private fun PermissionRow(title: String, why: String, granted: Boolean, action: String, onClick: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 10.dp)) {
            Text(title, color = Palette.text, fontSize = 14.sp)
            Text(why, color = Palette.dim, fontSize = 12.sp)
        }
        if (granted) {
            Text("Done", color = Palette.good, fontSize = 13.sp, fontWeight = FontWeight.Medium)
        } else {
            OutlinedButton(onClick = onClick, shape = RoundedCornerShape(12.dp)) {
                Text(action, color = Palette.accent)
            }
        }
    }
}

@Composable
private fun EngineRow(title: String, sub: String, selected: Boolean, onSelect: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onSelect),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(
            selected = selected,
            onClick = onSelect,
            colors = RadioButtonDefaults.colors(selectedColor = Palette.accent, unselectedColor = Palette.dim),
        )
        Column {
            Text(title, color = Palette.text, fontSize = 14.sp)
            Text(sub, color = Palette.dim, fontSize = 12.sp)
        }
    }
}
