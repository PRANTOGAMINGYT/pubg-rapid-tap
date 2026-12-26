package com.pranto.rapidtap.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.width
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.pranto.rapidtap.RapidTapApp
import com.pranto.rapidtap.data.EngineResolver
import com.pranto.rapidtap.data.EngineType
import com.pranto.rapidtap.data.Limits
import com.pranto.rapidtap.data.RootStatus
import com.pranto.rapidtap.data.RuntimeState
import com.pranto.rapidtap.data.TapSettings
import com.pranto.rapidtap.service.OverlayService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.max
import kotlin.math.roundToInt

private enum class BgTarget { MAIN, CARD, SETTINGS, PANEL }

private data class CropRequest(val sourcePath: String, val target: BgTarget)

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
    LaunchedEffect(settings.themeId) {
        Palette.apply(settings.themeId)
    }
    val a11yOn by RuntimeState.accessibilityConnected.collectAsState()
    val running by RuntimeState.overlayRunning.collectAsState()
    val rootStatus by RuntimeState.rootStatus.collectAsState()

    var settingsOpen by remember { mutableStateOf(false) }
    var cropRequest by remember { mutableStateOf<CropRequest?>(null) }
    var pickTarget by remember { mutableStateOf(BgTarget.MAIN) }

    // Photo picker for the main / card background image. The chosen image is copied into app
    // storage as the original source, then the crop dialog opens before it is saved and applied.
    val pickImage = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            val target = pickTarget
            scope.launch {
                val dest = File(
                    ctx.filesDir,
                    when (target) {
                        BgTarget.CARD -> "custom_card_src"
                        BgTarget.SETTINGS -> "custom_settings_src"
                        BgTarget.PANEL -> "custom_panel_src"
                        BgTarget.MAIN -> "custom_theme_src"
                    },
                )
                val ok = withContext(Dispatchers.IO) {
                    runCatching {
                        val input = ctx.contentResolver.openInputStream(uri) ?: return@runCatching false
                        input.use { ins -> dest.outputStream().use { out -> ins.copyTo(out) } }
                        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                        BitmapFactory.decodeFile(dest.absolutePath, opts)
                        opts.outWidth > 0 && opts.outHeight > 0
                    }.getOrDefault(false)
                }
                if (ok) {
                    settingsOpen = false
                    cropRequest = CropRequest(dest.absolutePath, target)
                }
            }
        }
    }

    // The bundled anime image is the default main background; it is always on and can only be replaced.
    val defaultBgImage by produceState<ImageBitmap?>(initialValue = null) {
        value = withContext(Dispatchers.IO) { loadAssetThemeImage(ctx, "default_main_bg.jpg") }
    }
    val defaultPanelBgImage by produceState<ImageBitmap?>(initialValue = null) {
        value = withContext(Dispatchers.IO) { loadAssetThemeImage(ctx, "default_panel_bg.jpg") }
    }
    val hasCustomMain = settings.customThemePath.isNotEmpty()
    val customBgImage by produceState<ImageBitmap?>(
        initialValue = null,
        settings.customThemePath,
        hasCustomMain,
    ) {
        value = if (hasCustomMain) {
            withContext(Dispatchers.IO) { loadThemeImage(settings.customThemePath) }
        } else null
    }
    val mainBgImage: ImageBitmap? =
        if (hasCustomMain) customBgImage ?: defaultBgImage else defaultBgImage
    val cardCustomActive = settings.useCustomCardImage && settings.customCardThemePath.isNotEmpty()
    val cardOwnImage by produceState<ImageBitmap?>(
        initialValue = null,
        settings.customCardThemePath,
        cardCustomActive,
    ) {
        value = if (cardCustomActive) {
            withContext(Dispatchers.IO) { loadThemeImage(settings.customCardThemePath) }
        } else null
    }
    // Card background image: follows the main image when synced, otherwise uses its own image.
    val effectiveCardImage: ImageBitmap? = if (settings.syncBackgrounds) {
        mainBgImage
    } else {
        if (settings.useCustomCardImage) cardOwnImage else null
    }
    // Settings dialog card background: follows the main image unless the user picks its own.
    val hasCustomSettingsImage = settings.customSettingsThemePath.isNotEmpty()
    val customSettingsImage by produceState<ImageBitmap?>(
        initialValue = null,
        settings.customSettingsThemePath,
        hasCustomSettingsImage,
    ) {
        value = if (hasCustomSettingsImage) {
            withContext(Dispatchers.IO) { loadThemeImage(settings.customSettingsThemePath) }
        } else null
    }
    val settingsCardImage: ImageBitmap? =
        if (settings.useCustomSettingsImage && hasCustomSettingsImage) customSettingsImage else mainBgImage
    // Floating quick-settings panel card background.
    val hasCustomPanelImage = settings.customPanelThemePath.isNotEmpty()
    val customPanelImage by produceState<ImageBitmap?>(
        initialValue = null,
        settings.customPanelThemePath,
        hasCustomPanelImage,
    ) {
        value = if (hasCustomPanelImage) {
            withContext(Dispatchers.IO) { loadThemeImage(settings.customPanelThemePath) }
        } else null
    }
    val panelCardImage: ImageBitmap? =
        if (hasCustomPanelImage) customPanelImage ?: defaultPanelBgImage else defaultPanelBgImage

    val overlayOk = remember(tick) { Settings.canDrawOverlays(ctx) }
    val notifOk = remember(tick) {
        Build.VERSION.SDK_INT < 33 ||
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
    }
    val batteryOk = remember(tick) {
        (ctx.getSystemService(Context.POWER_SERVICE) as PowerManager)
            .isIgnoringBatteryOptimizations(ctx.packageName)
    }
    var advanced by remember { mutableStateOf(false) }

    fun selectEngine(type: EngineType) {
        app.settings.update { it.copy(engine = type) }
        if (type == EngineType.ROOT) {
            scope.launch {
                val st = withContext(Dispatchers.IO) { app.rootEngine.prepare() }
                if (st !is RootStatus.Ready) {
                    app.settings.update { it.copy(engine = EngineType.ACCESSIBILITY) }
                }
                tick++ // refresh overlay-permission status (root auto-grants it)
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

    Box(Modifier.fillMaxSize().background(Palette.bg)) {
        if (mainBgImage != null) {
            Image(
                bitmap = mainBgImage,
                contentDescription = null,
                modifier = Modifier.matchParentSize(),
                contentScale = ContentScale.Crop,
            )
            Box(
                Modifier
                    .matchParentSize()
                    .background(Palette.bg.copy(alpha = 0.28f))
            )
        }
        Column(
            Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Rapid Tap", color = Palette.text, fontSize = 28.sp, fontWeight = FontWeight.Bold)
                Text(
                    "Hold the floating button to fire rapid taps. Release to stop.",
                    color = Palette.dim,
                    fontSize = 14.sp,
                )
            }
            Box(
                Modifier
                    .size(44.dp)
                    .background(Palette.card, RoundedCornerShape(14.dp))
                    .border(1.dp, Palette.stroke, RoundedCornerShape(14.dp))
                    .clickable { settingsOpen = true },
                contentAlignment = Alignment.Center,
            ) {
                Text("⚙\uFE0E", color = Palette.text, fontSize = 22.sp)
            }
        }

        Card(cardImage = effectiveCardImage, cardOpacity = settings.cardOpacityPct / 100f) {
            SectionTitle("Setup")
            PermissionRow(
                title = "Display over other apps",
                why = "Draws the floating button above your game.",
                granted = overlayOk,
                action = "Grant",
            ) {
                ctx.startActivity(
                    Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${ctx.packageName}"))
                )
            }
            PermissionRow(
                title = "Accessibility service",
                why = "Lets the Accessibility Engine inject the taps. Not needed for the Root Engine. " +
                    "If the switch is greyed out: App info, three-dot menu, Allow restricted settings.",
                granted = a11yOn,
                action = "Open",
            ) { ctx.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
            PermissionRow(
                title = "Battery optimization",
                why = "Keep alive: stops Android from closing the floating button in the background. " +
                    "On Xiaomi, Samsung, Oppo, Vivo etc. also allow Auto-start in App info.",
                granted = batteryOk,
                action = "Allow",
            ) {
                val req = Intent(
                    Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:${ctx.packageName}"),
                )
                try {
                    ctx.startActivity(req)
                } catch (_: Exception) {
                    ctx.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                }
            }
            OutlinedButton(
                onClick = {
                    ctx.startActivity(
                        Intent(
                            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.parse("package:${ctx.packageName}"),
                        )
                    )
                },
                shape = RoundedCornerShape(12.dp),
            ) { Text("App info (Auto-start / Unrestricted battery)", color = Palette.text) }
            if (Build.VERSION.SDK_INT >= 33) {
                PermissionRow(
                    title = "Notifications",
                    why = "Shows a notification with a Stop button while the button is on screen.",
                    granted = notifOk,
                    action = "Allow",
                ) { requestNotifications() }
            }
        }

        Card(cardImage = effectiveCardImage, cardOpacity = settings.cardOpacityPct / 100f) {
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
                color = Color.White,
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

        Card(cardImage = effectiveCardImage, cardOpacity = settings.cardOpacityPct / 100f) {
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
                        onClick = {
                            scope.launch {
                                withContext(Dispatchers.IO) { app.rootEngine.prepare() }
                                tick++
                            }
                        },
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

    if (settingsOpen) {
        SettingsDialog(
            settings = settings,
            mainBgImage = mainBgImage,
            cardBgImage = effectiveCardImage,
            settingsCardImage = settingsCardImage,
            panelBgImage = panelCardImage,
            onClose = { settingsOpen = false },
            onPreset = { id -> app.settings.update { it.copy(themeId = id) } },
            onPickMainImage = {
                pickTarget = BgTarget.MAIN
                pickImage.launch("image/*")
            },
            onCropMainImage = {
                val src = File(ctx.filesDir, "custom_theme_src")
                val path = when {
                    src.exists() -> src.absolutePath
                    settings.customThemePath.isNotEmpty() -> settings.customThemePath
                    else -> {
                        runCatching {
                            ctx.assets.open("default_main_bg.jpg").use { ins ->
                                src.outputStream().use { out -> ins.copyTo(out) }
                            }
                        }
                        if (src.exists()) src.absolutePath else ""
                    }
                }
                if (path.isNotEmpty()) {
                    settingsOpen = false
                    cropRequest = CropRequest(path, BgTarget.MAIN)
                }
            },
            onClearMainImage = {
                runCatching { File(settings.customThemePath).delete() }
                runCatching { File(ctx.filesDir, "custom_theme_src").delete() }
                app.settings.update { it.copy(customThemePath = "", useCustomImage = true) }
            },
            onToggleSync = { on ->
                app.settings.update { it.copy(syncBackgrounds = on) }
            },
            onToggleCardImage = { on -> app.settings.update { it.copy(useCustomCardImage = on) } },
            onPickCardImage = {
                pickTarget = BgTarget.CARD
                pickImage.launch("image/*")
            },
            onCropCardImage = {
                val src = File(ctx.filesDir, "custom_card_src")
                val path = if (src.exists()) src.absolutePath else settings.customCardThemePath
                if (path.isNotEmpty()) {
                    settingsOpen = false
                    cropRequest = CropRequest(path, BgTarget.CARD)
                }
            },
            onClearCardImage = {
                runCatching { File(settings.customCardThemePath).delete() }
                runCatching { File(ctx.filesDir, "custom_card_src").delete() }
                app.settings.update { it.copy(customCardThemePath = "", useCustomCardImage = false) }
            },
            onToggleSettingsImage = { on -> app.settings.update { it.copy(useCustomSettingsImage = on) } },
            onPickSettingsImage = {
                pickTarget = BgTarget.SETTINGS
                pickImage.launch("image/*")
            },
            onCropSettingsImage = {
                val src = File(ctx.filesDir, "custom_settings_src")
                val path = when {
                    src.exists() -> src.absolutePath
                    settings.customSettingsThemePath.isNotEmpty() -> settings.customSettingsThemePath
                    settings.customThemePath.isNotEmpty() && File(settings.customThemePath).exists() ->
                        settings.customThemePath
                    else -> {
                        runCatching {
                            ctx.assets.open("default_main_bg.jpg").use { ins ->
                                src.outputStream().use { out -> ins.copyTo(out) }
                            }
                        }
                        if (src.exists()) src.absolutePath else ""
                    }
                }
                if (path.isNotEmpty()) {
                    settingsOpen = false
                    cropRequest = CropRequest(path, BgTarget.SETTINGS)
                }
            },
            onClearSettingsImage = {
                runCatching { File(settings.customSettingsThemePath).delete() }
                runCatching { File(ctx.filesDir, "custom_settings_src").delete() }
                app.settings.update { it.copy(customSettingsThemePath = "", useCustomSettingsImage = false) }
            },
            onPickPanelImage = {
                pickTarget = BgTarget.PANEL
                pickImage.launch("image/*")
            },
            onCropPanelImage = {
                val src = File(ctx.filesDir, "custom_panel_src")
                val path = when {
                    src.exists() -> src.absolutePath
                    settings.customPanelThemePath.isNotEmpty() -> settings.customPanelThemePath
                    else -> {
                        runCatching {
                            ctx.assets.open("default_panel_bg.jpg").use { ins ->
                                src.outputStream().use { out -> ins.copyTo(out) }
                            }
                        }
                        if (src.exists()) src.absolutePath else ""
                    }
                }
                if (path.isNotEmpty()) {
                    settingsOpen = false
                    cropRequest = CropRequest(path, BgTarget.PANEL)
                }
            },
            onClearPanelImage = {
                runCatching { File(settings.customPanelThemePath).delete() }
                runCatching { File(ctx.filesDir, "custom_panel_src").delete() }
                app.settings.update { it.copy(customPanelThemePath = "", useCustomPanelImage = true) }
            },
            onCardOpacity = { pct -> app.settings.update { it.copy(cardOpacityPct = pct) } },
        )
    }

    val pendingCrop = cropRequest
    if (pendingCrop != null) {
        CropDialog(
            sourcePath = pendingCrop.sourcePath,
            initialAspect = if (pendingCrop.target == BgTarget.PANEL) 1f else null,
            onCancel = {
                cropRequest = null
                settingsOpen = true
            },
            onApply = { aspect, zoom, centerX, centerY ->
                cropRequest = null
                scope.launch {
                    val target = pendingCrop.target
                    val prefix = when (target) {
                        BgTarget.CARD -> "custom_card_bg"
                        BgTarget.SETTINGS -> "custom_settings_bg"
                        BgTarget.PANEL -> "custom_panel_bg"
                        BgTarget.MAIN -> "custom_theme_bg"
                    }
                    val dst = File(ctx.filesDir, "${prefix}_${System.currentTimeMillis()}.jpg")
                    val ok = withContext(Dispatchers.IO) {
                        cropThemeImage(pendingCrop.sourcePath, dst.absolutePath, aspect, zoom, centerX, centerY)
                    }
                    if (ok) {
                        val cur = app.settings.current
                        val old = when (target) {
                            BgTarget.CARD -> cur.customCardThemePath
                            BgTarget.SETTINGS -> cur.customSettingsThemePath
                            BgTarget.PANEL -> cur.customPanelThemePath
                            BgTarget.MAIN -> cur.customThemePath
                        }
                        when (target) {
                            BgTarget.CARD -> app.settings.update {
                                it.copy(customCardThemePath = dst.absolutePath, useCustomCardImage = true)
                            }
                            BgTarget.SETTINGS -> app.settings.update {
                                it.copy(customSettingsThemePath = dst.absolutePath, useCustomSettingsImage = true)
                            }
                            BgTarget.PANEL -> app.settings.update {
                                it.copy(customPanelThemePath = dst.absolutePath, useCustomPanelImage = true)
                            }
                            BgTarget.MAIN -> app.settings.update {
                                it.copy(customThemePath = dst.absolutePath, useCustomImage = true)
                            }
                        }
                        if (old.isNotEmpty() && old != dst.absolutePath) {
                            runCatching { File(old).delete() }
                        }
                    }
                    settingsOpen = true
                }
            },
        )
    }
}

@Composable
private fun SettingsDialog(
    settings: TapSettings,
    mainBgImage: ImageBitmap?,
    cardBgImage: ImageBitmap?,
    settingsCardImage: ImageBitmap?,
    panelBgImage: ImageBitmap?,
    onClose: () -> Unit,
    onPreset: (String) -> Unit,
    onPickMainImage: () -> Unit,
    onCropMainImage: () -> Unit,
    onClearMainImage: () -> Unit,
    onToggleSync: (Boolean) -> Unit,
    onToggleCardImage: (Boolean) -> Unit,
    onPickCardImage: () -> Unit,
    onCropCardImage: () -> Unit,
    onClearCardImage: () -> Unit,
    onToggleSettingsImage: (Boolean) -> Unit,
    onPickSettingsImage: () -> Unit,
    onCropSettingsImage: () -> Unit,
    onClearSettingsImage: () -> Unit,
    onPickPanelImage: () -> Unit,
    onCropPanelImage: () -> Unit,
    onClearPanelImage: () -> Unit,
    onCardOpacity: (Int) -> Unit,
) {
    Dialog(
        onDismissRequest = onClose,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        val shape = RoundedCornerShape(24.dp)
        Box(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .clip(shape)
                .background(Palette.card),
        ) {
            // Settings card background: custom image when chosen, otherwise synced with the main image.
            if (settingsCardImage != null) {
                Image(
                    bitmap = settingsCardImage,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.matchParentSize(),
                )
                Box(
                    Modifier
                        .matchParentSize()
                        .background(Palette.card.copy(alpha = 0.55f))
                )
            }
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "Settings",
                    color = Palette.text,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    "Close",
                    color = Palette.dim,
                    fontSize = 14.sp,
                    modifier = Modifier.clickable(onClick = onClose).padding(8.dp),
                )
            }

            Text("Button theme", color = Palette.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            ThemePresets.all.forEach { preset ->
                val selected = settings.themeId == preset.id
                val preview = preset.colors()
                val rowShape = RoundedCornerShape(14.dp)
                Row(
                    Modifier
                        .fillMaxWidth()
                        .background(
                            if (selected) Palette.accent.copy(alpha = 0.16f) else Palette.bg.copy(alpha = 0.55f),
                            rowShape,
                        )
                        .border(1.dp, if (selected) Palette.accent else Palette.stroke, rowShape)
                        .clickable { onPreset(preset.id) }
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        Modifier
                            .size(22.dp)
                            .background(preview.accent, RoundedCornerShape(11.dp))
                            .border(1.dp, Palette.stroke, RoundedCornerShape(11.dp))
                    )
                    Spacer(Modifier.width(10.dp))
                    Text(preset.name, color = Palette.text, fontSize = 14.sp, modifier = Modifier.weight(1f))
                    if (selected) {
                        Text("Selected", color = Palette.accent, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                    }
                }
            }
            Text(
                "Theme changes only the button and control accent colors. The app stays in white mode.",
                color = Palette.dim,
                fontSize = 12.sp,
            )

            Text("Main background image", color = Palette.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            val hasCustomImage = settings.customThemePath.isNotEmpty()
            val imgShape = RoundedCornerShape(14.dp)
            Row(
                Modifier
                    .fillMaxWidth()
                    .background(Palette.accent.copy(alpha = 0.16f), imgShape)
                    .border(1.dp, Palette.accent, imgShape)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (mainBgImage != null) {
                    Image(
                        bitmap = mainBgImage,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .size(44.dp)
                            .clip(RoundedCornerShape(10.dp)),
                    )
                    Spacer(Modifier.width(10.dp))
                }
                Column(Modifier.weight(1f)) {
                    Text("Main background image", color = Palette.text, fontSize = 14.sp)
                    Text(
                        if (hasCustomImage) "Using your custom image. Always on."
                        else "Using the built-in default image. Always on.",
                        color = Palette.dim,
                        fontSize = 11.sp,
                    )
                }
                Text("Always on", color = Palette.accent, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = onPickMainImage,
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(12.dp),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                ) {
                    Text("Change", color = Palette.accent, fontSize = 13.sp)
                }
                OutlinedButton(
                    onClick = onCropMainImage,
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(12.dp),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                ) {
                    Text("Crop", color = Palette.accent, fontSize = 13.sp)
                }
                if (hasCustomImage) {
                    OutlinedButton(
                        onClick = onClearMainImage,
                        shape = RoundedCornerShape(12.dp),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                    ) {
                        Text("Reset", color = Palette.danger, fontSize = 13.sp)
                    }
                }
            }

            Text("Settings card background image", color = Palette.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            val hasCustomSettingsImage = settings.customSettingsThemePath.isNotEmpty()
            val settingsUseCustom = settings.useCustomSettingsImage && hasCustomSettingsImage
            Row(
                Modifier
                    .fillMaxWidth()
                    .background(
                        if (settingsUseCustom) Palette.accent.copy(alpha = 0.16f)
                        else Palette.bg.copy(alpha = 0.55f),
                        imgShape,
                    )
                    .border(
                        1.dp,
                        if (settingsUseCustom) Palette.accent else Palette.stroke,
                        imgShape,
                    )
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (settingsCardImage != null) {
                    Image(
                        bitmap = settingsCardImage,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .size(44.dp)
                            .clip(RoundedCornerShape(10.dp)),
                    )
                    Spacer(Modifier.width(10.dp))
                }
                Column(Modifier.weight(1f)) {
                    Text("Use custom settings card image", color = Palette.text, fontSize = 14.sp)
                    Text(
                        when {
                            settingsUseCustom -> "Using your custom image."
                            hasCustomSettingsImage -> "Off — using the main background image."
                            else -> "Synced with the main background image by default."
                        },
                        color = Palette.dim,
                        fontSize = 11.sp,
                    )
                }
                Switch(
                    checked = settingsUseCustom,
                    onCheckedChange = onToggleSettingsImage,
                    enabled = hasCustomSettingsImage,
                    colors = SwitchDefaults.colors(checkedTrackColor = Palette.accent),
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = onPickSettingsImage,
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(12.dp),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                ) {
                    Text("Change", color = Palette.accent, fontSize = 13.sp)
                }
                OutlinedButton(
                    onClick = onCropSettingsImage,
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(12.dp),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                ) {
                    Text("Crop", color = Palette.accent, fontSize = 13.sp)
                }
                if (hasCustomSettingsImage) {
                    OutlinedButton(
                        onClick = onClearSettingsImage,
                        shape = RoundedCornerShape(12.dp),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                    ) {
                        Text("Reset", color = Palette.danger, fontSize = 13.sp)
                    }
                }
            }

            Text("Floating panel background image", color = Palette.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            val hasCustomPanel = settings.customPanelThemePath.isNotEmpty()
            Row(
                Modifier
                    .fillMaxWidth()
                    .background(Palette.accent.copy(alpha = 0.16f), imgShape)
                    .border(1.dp, Palette.accent, imgShape)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (panelBgImage != null) {
                    Image(
                        bitmap = panelBgImage,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .size(44.dp)
                            .clip(RoundedCornerShape(10.dp)),
                    )
                    Spacer(Modifier.width(10.dp))
                }
                Column(Modifier.weight(1f)) {
                    Text("Rapid Tap panel background", color = Palette.text, fontSize = 14.sp)
                    Text(
                        if (hasCustomPanel) "Using your custom image. Always on."
                        else "Using the built-in default image. Always on. Crop default: 1:1.",
                        color = Palette.dim,
                        fontSize = 11.sp,
                    )
                }
                Text("Always on", color = Palette.accent, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = onPickPanelImage,
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(12.dp),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                ) {
                    Text("Change", color = Palette.accent, fontSize = 13.sp)
                }
                OutlinedButton(
                    onClick = onCropPanelImage,
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(12.dp),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                ) {
                    Text("Crop", color = Palette.accent, fontSize = 13.sp)
                }
                if (hasCustomPanel) {
                    OutlinedButton(
                        onClick = onClearPanelImage,
                        shape = RoundedCornerShape(12.dp),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                    ) {
                        Text("Reset", color = Palette.danger, fontSize = 13.sp)
                    }
                }
            }

            Text("Card background image", color = Palette.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            val hasCardImage = settings.customCardThemePath.isNotEmpty()
            // Sync switch: cards use the same image as the main background.
            Row(
                Modifier
                    .fillMaxWidth()
                    .background(
                        if (settings.syncBackgrounds) Palette.accent.copy(alpha = 0.16f)
                        else Palette.bg.copy(alpha = 0.55f),
                        imgShape,
                    )
                    .border(
                        1.dp,
                        if (settings.syncBackgrounds) Palette.accent else Palette.stroke,
                        imgShape,
                    )
                    .clickable { onToggleSync(!settings.syncBackgrounds) }
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (settings.syncBackgrounds && cardBgImage != null) {
                    Image(
                        bitmap = cardBgImage,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .size(44.dp)
                            .clip(RoundedCornerShape(10.dp)),
                    )
                    Spacer(Modifier.width(10.dp))
                }
                Column(Modifier.weight(1f)) {
                    Text("Sync with main background", color = Palette.text, fontSize = 14.sp)
                    Text(
                        if (settings.syncBackgrounds) "Card background image is synced with the main background image."
                        else "Cards can use a separate image (or plain translucent card).",
                        color = Palette.dim,
                        fontSize = 11.sp,
                    )
                }
                Switch(
                    checked = settings.syncBackgrounds,
                    onCheckedChange = onToggleSync,
                    colors = SwitchDefaults.colors(checkedTrackColor = Palette.accent),
                )
            }

            if (!settings.syncBackgrounds) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .background(
                            if (settings.useCustomCardImage && hasCardImage) Palette.accent.copy(alpha = 0.16f)
                            else Palette.bg.copy(alpha = 0.55f),
                            imgShape,
                        )
                        .border(
                            1.dp,
                            if (settings.useCustomCardImage && hasCardImage) Palette.accent else Palette.stroke,
                            imgShape,
                        )
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (cardBgImage != null) {
                        Image(
                            bitmap = cardBgImage,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .size(44.dp)
                                .clip(RoundedCornerShape(10.dp)),
                        )
                        Spacer(Modifier.width(10.dp))
                    }
                    Column(Modifier.weight(1f)) {
                        Text("Use card background image", color = Palette.text, fontSize = 14.sp)
                        Text(
                            if (hasCardImage) "Layered over the theme card color."
                            else "Choose a separate image for cards.",
                            color = Palette.dim,
                            fontSize = 11.sp,
                        )
                    }
                    Switch(
                        checked = settings.useCustomCardImage && hasCardImage,
                        onCheckedChange = onToggleCardImage,
                        enabled = hasCardImage,
                        colors = SwitchDefaults.colors(checkedTrackColor = Palette.accent),
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = onPickCardImage,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(12.dp),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                    ) {
                        Text(
                            if (!hasCardImage) "Choose card image" else "Change",
                            color = Palette.accent,
                            fontSize = 13.sp,
                        )
                    }
                    if (hasCardImage) {
                        OutlinedButton(
                            onClick = onCropCardImage,
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(12.dp),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                        ) {
                            Text("Crop", color = Palette.accent, fontSize = 13.sp)
                        }
                        OutlinedButton(
                            onClick = onClearCardImage,
                            shape = RoundedCornerShape(12.dp),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                        ) {
                            Text("Remove", color = Palette.danger, fontSize = 13.sp)
                        }
                    }
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "Card transparency",
                    color = Palette.text,
                    fontSize = 14.sp,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    "${100 - settings.cardOpacityPct}%",
                    color = Palette.dim,
                    fontSize = 12.sp,
                )
            }
            Slider(
                value = settings.cardOpacityPct.toFloat(),
                onValueChange = { onCardOpacity(it.roundToInt()) },
                valueRange = 0f..100f,
                colors = SliderDefaults.colors(
                    thumbColor = Palette.accent,
                    activeTrackColor = Palette.accent,
                    inactiveTrackColor = Palette.stroke,
                ),
            )
            Text(
                "0% = solid white card. 100% = fully transparent, so the main background shows through the cards. " +
                    "Default: 60%.",
                color = Palette.dim,
                fontSize = 12.sp,
            )
            Text(
                "Theme colors and the background image are separate: pick any theme and still show your own image. " +
                    "The image is copied into the app, so it keeps working after reboot.",
                color = Palette.dim,
                fontSize = 12.sp,
            )
        }
            Box(
                Modifier
                    .matchParentSize()
                    .border(1.dp, Palette.stroke, shape)
            )
        }
    }
}

private fun baseCropSize(iw: Float, ih: Float, aspect: Float): Pair<Float, Float> =
    if (iw / ih > aspect) (ih * aspect) to ih else iw to (iw / aspect)

@Composable
private fun CropDialog(
    sourcePath: String,
    initialAspect: Float? = null,
    onCancel: () -> Unit,
    onApply: (aspect: Float, zoom: Float, centerX: Float, centerY: Float) -> Unit,
) {
    val config = LocalConfiguration.current
    val screenAspect = (config.screenWidthDp.toFloat() / config.screenHeightDp.toFloat())
        .coerceIn(0.4f, 2.5f)
    val aspects = remember(screenAspect) {
        listOf(
            "Screen" to screenAspect,
            "1:1" to 1f,
            "4:3" to 4f / 3f,
            "3:4" to 3f / 4f,
            "16:9" to 16f / 9f,
            "9:16" to 9f / 16f,
        )
    }
    var aspect by remember(screenAspect, initialAspect) { mutableFloatStateOf(initialAspect ?: screenAspect) }
    var zoom by remember { mutableFloatStateOf(1f) }
    var centerX by remember { mutableFloatStateOf(0.5f) }
    var centerY by remember { mutableFloatStateOf(0.5f) }
    var viewW by remember { mutableFloatStateOf(1f) }
    var viewH by remember { mutableFloatStateOf(1f) }
    val image by produceState<ImageBitmap?>(initialValue = null, sourcePath) {
        value = withContext(Dispatchers.IO) { loadThemeImage(sourcePath, 2048) }
    }

    LaunchedEffect(zoom, aspect, image) {
        val bmp = image ?: return@LaunchedEffect
        val (baseW, baseH) = baseCropSize(bmp.width.toFloat(), bmp.height.toFloat(), aspect)
        val halfCx = (baseW / zoom / 2f) / bmp.width
        val halfCy = (baseH / zoom / 2f) / bmp.height
        centerX = centerX.coerceIn(halfCx, 1f - halfCx)
        centerY = centerY.coerceIn(halfCy, 1f - halfCy)
    }

    Dialog(
        onDismissRequest = onCancel,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        val shape = RoundedCornerShape(24.dp)
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .background(Palette.card, shape)
                .border(1.dp, Palette.stroke, shape)
                .verticalScroll(rememberScrollState())
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "Crop background image",
                    color = Palette.text,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    "Cancel",
                    color = Palette.dim,
                    fontSize = 14.sp,
                    modifier = Modifier.clickable(onClick = onCancel).padding(8.dp),
                )
            }

            val bmp = image
            if (bmp == null) {
                Box(
                    Modifier.fillMaxWidth().height(200.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text("Loading image...", color = Palette.dim, fontSize = 14.sp)
                }
            } else {
                BoxWithConstraints(Modifier.fillMaxWidth()) {
                    val maxPreviewH = 380.dp
                    val fullH = (maxWidth.value / aspect).dp
                    val previewH = if (fullH > maxPreviewH) maxPreviewH else fullH
                    val previewW = (previewH.value * aspect).dp
                    Box(
                        Modifier
                            .align(Alignment.Center)
                            .width(previewW)
                            .height(previewH)
                            .clip(RoundedCornerShape(14.dp))
                            .background(Color.Black)
                            .onSizeChanged {
                                viewW = it.width.toFloat().coerceAtLeast(1f)
                                viewH = it.height.toFloat().coerceAtLeast(1f)
                            }
                            .pointerInput(bmp, aspect, viewW, viewH) {
                                detectTransformGestures { centroid, pan, gestureZoom, _ ->
                                    val iw = bmp.width.toFloat()
                                    val ih = bmp.height.toFloat()
                                    val (baseW, baseH) = baseCropSize(iw, ih, aspect)
                                    val curCW = baseW / zoom
                                    val curCH = baseH / zoom
                                    val u = (centroid.x / viewW).coerceIn(0f, 1f)
                                    val v = (centroid.y / viewH).coerceIn(0f, 1f)
                                    val curLeft = centerX * iw - curCW / 2f
                                    val curTop = centerY * ih - curCH / 2f
                                    val srcX = curLeft + u * curCW
                                    val srcY = curTop + v * curCH
                                    val newZoom = (zoom * gestureZoom).coerceIn(1f, 4f)
                                    val newCW = baseW / newZoom
                                    val newCH = baseH / newZoom
                                    val newLeft = srcX - u * newCW - (pan.x / viewW) * newCW
                                    val newTop = srcY - v * newCH - (pan.y / viewH) * newCH
                                    val halfCx = (newCW / 2f) / iw
                                    val halfCy = (newCH / 2f) / ih
                                    centerX = ((newLeft + newCW / 2f) / iw).coerceIn(halfCx, 1f - halfCx)
                                    centerY = ((newTop + newCH / 2f) / ih).coerceIn(halfCy, 1f - halfCy)
                                    zoom = newZoom
                                }
                            },
                    ) {
                        Canvas(Modifier.fillMaxSize()) {
                            val iw = bmp.width.toFloat()
                            val ih = bmp.height.toFloat()
                            val (baseW, baseH) = baseCropSize(iw, ih, aspect)
                            val cropW = baseW / zoom
                            val cropH = baseH / zoom
                            val left = (centerX * iw - cropW / 2f)
                                .coerceIn(0f, (iw - cropW).coerceAtLeast(0f))
                            val top = (centerY * ih - cropH / 2f)
                                .coerceIn(0f, (ih - cropH).coerceAtLeast(0f))
                            val srcX = left.roundToInt().coerceIn(0, (bmp.width - 1).coerceAtLeast(0))
                            val srcY = top.roundToInt().coerceIn(0, (bmp.height - 1).coerceAtLeast(0))
                            val srcW = cropW.roundToInt().coerceIn(1, bmp.width - srcX)
                            val srcH = cropH.roundToInt().coerceIn(1, bmp.height - srcY)
                            drawImage(
                                image = bmp,
                                srcOffset = IntOffset(srcX, srcY),
                                srcSize = IntSize(srcW, srcH),
                                dstOffset = IntOffset.Zero,
                                dstSize = IntSize(
                                    size.width.roundToInt().coerceAtLeast(1),
                                    size.height.roundToInt().coerceAtLeast(1),
                                ),
                                filterQuality = FilterQuality.Medium,
                            )
                        }
                        Box(
                            Modifier
                                .matchParentSize()
                                .border(1.dp, Color.White.copy(alpha = 0.35f), RoundedCornerShape(14.dp))
                        )
                    }
                }

                Row(
                    Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    aspects.forEach { (label, value) ->
                        CropChip(label, aspect == value) {
                            aspect = value
                            centerX = 0.5f
                            centerY = 0.5f
                            zoom = 1f
                        }
                    }
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Zoom", color = Palette.text, fontSize = 13.sp, modifier = Modifier.weight(1f))
                    Text("${(zoom * 100).roundToInt()}%", color = Palette.dim, fontSize = 12.sp)
                }
                Slider(
                    value = zoom,
                    onValueChange = { zoom = it.coerceIn(1f, 4f) },
                    valueRange = 1f..4f,
                    colors = SliderDefaults.colors(
                        thumbColor = Palette.accent,
                        activeTrackColor = Palette.accent,
                        inactiveTrackColor = Palette.stroke,
                    ),
                )
                Text(
                    "Drag with one finger to move the image up, down or sideways. Pinch with two fingers " +
                        "to zoom in or out, or use the slider. Pick a crop shape above.",
                    color = Palette.dim,
                    fontSize = 12.sp,
                )

                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedButton(
                        onClick = onCancel,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(12.dp),
                    ) { Text("Cancel", color = Palette.text) }
                    Button(
                        onClick = { onApply(aspect, zoom, centerX, centerY) },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Palette.accent),
                    ) { Text("Apply crop", color = Color.White, fontWeight = FontWeight.SemiBold) }
                }
            }
        }
    }
}

@Composable
private fun CropChip(label: String, selected: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(12.dp)
    Box(
        Modifier
            .background(if (selected) Palette.accent.copy(alpha = 0.18f) else Palette.bg.copy(alpha = 0.55f), shape)
            .border(1.dp, if (selected) Palette.accent else Palette.stroke, shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            color = if (selected) Palette.accent else Palette.text,
            fontSize = 12.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
        )
    }
}

@Composable
private fun Card(
    cardImage: ImageBitmap? = null,
    cardOpacity: Float = 1f,
    content: @Composable () -> Unit,
) {
    val shape = RoundedCornerShape(20.dp)
    val alpha = cardOpacity.coerceIn(0f, 1f)
    Box(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(Palette.card.copy(alpha = alpha)),
    ) {
        if (cardImage != null && alpha > 0f) {
            Image(
                bitmap = cardImage,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .matchParentSize()
                    .alpha(alpha),
            )
            Box(
                Modifier
                    .matchParentSize()
                    .background(Palette.card.copy(alpha = 0.78f * alpha))
            )
        }
        Column(
            Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) { content() }
        Box(
            Modifier
                .matchParentSize()
                .border(1.dp, Palette.stroke, shape)
        )
    }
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
