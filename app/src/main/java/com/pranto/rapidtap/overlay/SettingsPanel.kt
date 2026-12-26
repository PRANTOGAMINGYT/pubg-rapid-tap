package com.pranto.rapidtap.overlay

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pranto.rapidtap.data.EngineResolver
import com.pranto.rapidtap.data.EngineType
import com.pranto.rapidtap.data.Limits
import com.pranto.rapidtap.data.RuntimeState
import com.pranto.rapidtap.data.SettingsStore
import com.pranto.rapidtap.ui.Palette
import com.pranto.rapidtap.ui.RapidTapTheme
import com.pranto.rapidtap.ui.loadAssetThemeImage
import com.pranto.rapidtap.ui.loadThemeImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

@Composable
fun SettingsPanel(
    store: SettingsStore,
    maxHeightDp: Int,
    onClose: () -> Unit,
    onMove: () -> Unit,
) {
    RapidTapTheme {
        val s by store.state.collectAsState()
        LaunchedEffect(s.themeId) { Palette.apply(s.themeId) }
        val root by RuntimeState.rootStatus.collectAsState()
        val a11y by RuntimeState.accessibilityConnected.collectAsState()
        var shown by remember { mutableStateOf(false) }
        LaunchedEffect(Unit) { shown = true }

        val shape = RoundedCornerShape(24.dp)
        val ctx = LocalContext.current
        val panelActive = s.useCustomPanelImage && s.customPanelThemePath.isNotEmpty()
        val defaultPanelImage by produceState<ImageBitmap?>(initialValue = null) {
            value = withContext(Dispatchers.IO) { loadAssetThemeImage(ctx, "default_panel_bg.jpg") }
        }
        val customPanelImage by produceState<ImageBitmap?>(
            initialValue = null,
            s.customPanelThemePath,
            panelActive,
        ) {
            value = if (panelActive) {
                withContext(Dispatchers.IO) { loadThemeImage(s.customPanelThemePath) }
            } else null
        }
        val panelImage: ImageBitmap? =
            if (panelActive) customPanelImage ?: defaultPanelImage else defaultPanelImage
        AnimatedVisibility(
            visible = shown,
            enter = fadeIn(tween(160)) + slideInVertically(tween(180)) { it / 10 },
        ) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .heightIn(max = maxHeightDp.dp)
                    .clip(shape)
                    .background(Palette.panel)
                    .border(1.dp, Palette.stroke, shape),
            ) {
                if (panelImage != null) {
                    Image(
                        bitmap = panelImage!!,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.matchParentSize(),
                    )
                    Box(
                        Modifier
                            .matchParentSize()
                            .background(Palette.panel.copy(alpha = 0.55f))
                    )
                }
                Column(
                    Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 18.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Rapid Tap", color = Palette.text, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.weight(1f))
                    Text(
                        "Close",
                        color = Palette.dim,
                        fontSize = 14.sp,
                        modifier = Modifier
                            .clickable(onClick = onClose)
                            .padding(8.dp),
                    )
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Session", color = Palette.text, fontSize = 14.sp)
                        Text(
                            if (s.sessionOn) "ON, hold the button to click" else "OFF, no clicks will be sent",
                            color = Palette.dim,
                            fontSize = 12.sp,
                        )
                    }
                    Switch(
                        checked = s.sessionOn,
                        onCheckedChange = { v -> store.update { it.copy(sessionOn = v) } },
                        colors = SwitchDefaults.colors(checkedTrackColor = Palette.accent),
                    )
                }

                PanelSlider(
                    label = "Click interval",
                    valueText = "${s.intervalMs} ms  (~${1000 / s.intervalMs} taps/s)",
                    value = s.intervalMs.toFloat(),
                    range = Limits.INTERVAL_MIN.toFloat()..Limits.INTERVAL_MAX.toFloat(),
                ) { v -> store.update { it.copy(intervalMs = v.roundToInt()) } }

                PanelSlider(
                    label = "Button transparency",
                    valueText = "${100 - s.opacityPct}%",
                    value = s.opacityPct.toFloat(),
                    range = Limits.OPACITY_MIN.toFloat()..Limits.OPACITY_MAX.toFloat(),
                ) { v -> store.update { it.copy(opacityPct = v.roundToInt()) } }

                PanelSlider(
                    label = "Button size",
                    valueText = "${s.buttonDp} dp",
                    value = s.buttonDp.toFloat(),
                    range = Limits.BUTTON_MIN.toFloat()..Limits.BUTTON_MAX.toFloat(),
                ) { v -> store.update { it.copy(buttonDp = v.roundToInt()) } }

                PanelSlider(
                    label = "Trigger area",
                    valueText = "${s.triggerDp} dp",
                    value = s.triggerDp.toFloat(),
                    range = Limits.TRIGGER_MIN.toFloat()..Limits.TRIGGER_MAX.toFloat(),
                ) { v -> store.update { it.copy(triggerDp = v.roundToInt()) } }

                Spacer(Modifier.height(6.dp))
                Button(
                    onClick = onMove,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Palette.accent),
                ) { Text("Move button", color = androidx.compose.ui.graphics.Color.White, fontWeight = FontWeight.SemiBold) }

                val active = EngineResolver.resolve(s.engine, root)
                val engineName = if (active.type == EngineType.ROOT) "Root" else "Accessibility"
                val ready = if (active.type == EngineType.ROOT) true else a11y
                Text(
                    text = "Engine: $engineName" +
                        (if (ready) "" else " (not enabled)") +
                        (active.note?.let { ". $it" } ?: ""),
                    color = if (ready) Palette.dim else Palette.amber,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(top = 6.dp),
                )
                }
            }
        }
    }
}

@Composable
private fun PanelSlider(
    label: String,
    valueText: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onChange: (Float) -> Unit,
) {
    Column(Modifier.padding(top = 4.dp)) {
        Row {
            Text(label, color = Palette.text, fontSize = 13.sp, modifier = Modifier.weight(1f))
            Text(valueText, color = Palette.dim, fontSize = 12.sp)
        }
        Slider(
            value = value,
            onValueChange = onChange,
            valueRange = range,
            colors = SliderDefaults.colors(
                thumbColor = Palette.accent,
                activeTrackColor = Palette.accent,
                inactiveTrackColor = Palette.stroke,
            ),
        )
    }
}
