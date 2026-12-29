@file:Suppress("MagicNumber")

package com.ensignenterprises.audio.reader

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.ensignenterprises.audio.platform.LocalScreenLight
import kotlin.math.roundToInt

/** The darkest setting still shows the page, so the way back stays in sight. */
internal val readerBrightness = 5..100

/**
 * Lights the screen at [percent] while the book is open, or leaves it to the
 * device. Where an app can't light the screen, the page itself is darkened.
 */
@Composable
internal fun Modifier.readerLight(percent: Int?): Modifier {
    val light = LocalScreenLight.current
    if (light == null) {
        val shade = Color.Black.copy(alpha = (1 - (percent ?: 100) / 100f) * 0.78f)
        return drawWithContent {
            drawContent()
            drawRect(shade)
        }
    }
    SideEffect { light.set(percent?.let { it / 100f }) }
    DisposableEffect(light) { onDispose { light.set(null) } }
    return this
}

/** [onChosen] runs when the finger lifts. Null leaves the light to the device. */
@Composable
internal fun BrightnessSlider(
    percent: Int?,
    onPercent: (Int?) -> Unit,
    onChosen: () -> Unit,
) {
    val light = LocalScreenLight.current
    val shown = percent ?: ((light?.current() ?: 1f) * 100).roundToInt().coerceIn(readerBrightness)
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Icon(ReaderIcons.Dim, contentDescription = null, Modifier.size(20.dp))
        Slider(
            value = shown.toFloat(),
            onValueChange = { onPercent(it.roundToInt()) },
            onValueChangeFinished = onChosen,
            colors =
                SliderDefaults.colors(
                    thumbColor = ReaderColors.Ivory,
                    activeTrackColor = ReaderColors.Ivory,
                    inactiveTrackColor = ReaderColors.Line,
                ),
            valueRange = readerBrightness.first.toFloat()..readerBrightness.last.toFloat(),
            modifier =
                Modifier.weight(1f).semantics {
                    contentDescription = "Brightness"
                    stateDescription = "$shown%"
                },
        )
        Icon(ReaderIcons.Bright, contentDescription = null, Modifier.size(28.dp))
        if (light != null) {
            FilterChip(
                selected = percent == null,
                onClick = {
                    onPercent(if (percent == null) shown else null)
                    onChosen()
                },
                label = { Text("Auto") },
                colors =
                    FilterChipDefaults.filterChipColors(
                        labelColor = ReaderColors.Muted,
                        selectedContainerColor = ReaderColors.Line,
                        selectedLabelColor = ReaderColors.Ivory,
                    ),
            )
        }
    }
}
