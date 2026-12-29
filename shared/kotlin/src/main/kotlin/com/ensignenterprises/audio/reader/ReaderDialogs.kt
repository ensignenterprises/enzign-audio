@file:Suppress("MagicNumber")

package com.ensignenterprises.audio.reader

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt

/** A sheet without a scrim, so the page behind shows each size while the slider moves. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ReaderAppearance(
    settings: ReaderSettings,
    onSettings: (ReaderSettings) -> Unit,
    sliders: @Composable () -> Unit,
    onVoice: () -> Unit,
    onClose: () -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onClose,
        containerColor = ReaderColors.Surface,
        contentColor = ReaderColors.Ivory,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        scrimColor = Color.Transparent,
    ) {
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(start = 24.dp, end = 24.dp, bottom = 24.dp),
        ) {
            LayoutPicker(settings.layout) { onSettings(settings.copy(layout = it)) }
            sliders()
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ReaderFont.entries.forEach { font ->
                    FilterChip(
                        selected = settings.font == font,
                        onClick = { onSettings(settings.copy(font = font)) },
                        label = { Text(if (font == ReaderFont.SERIF) "Serif" else "Sans serif") },
                        colors =
                            FilterChipDefaults.filterChipColors(
                                labelColor = ReaderColors.Muted,
                                selectedContainerColor = ReaderColors.Line,
                                selectedLabelColor = ReaderColors.Ivory,
                            ),
                    )
                }
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Dim words already read", Modifier.weight(1f))
                Switch(
                    settings.dimRead,
                    { onSettings(settings.copy(dimRead = it)) },
                    colors =
                        SwitchDefaults.colors(
                            checkedThumbColor = ReaderColors.Ink,
                            checkedTrackColor = ReaderColors.Ivory,
                            uncheckedThumbColor = ReaderColors.Muted,
                            uncheckedTrackColor = ReaderColors.Background,
                            uncheckedBorderColor = ReaderColors.Muted,
                        ),
                )
            }
            TextButton(onClick = onVoice, contentPadding = PaddingValues(0.dp)) {
                Text("Voice", color = ReaderColors.Ivory)
            }
        }
    }
}

/** [onChosen] runs when the finger lifts. Until then a size only shows. */
@Composable
internal fun TextSizeSlider(
    size: Int,
    onSize: (Int) -> Unit,
    onChosen: () -> Unit,
) {
    Text("$size", Modifier.fillMaxWidth(), textAlign = TextAlign.Center, fontSize = 20.sp)
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("A", fontFamily = FontFamily.Serif, fontSize = 16.sp)
        Slider(
            value = size.toFloat(),
            onValueChange = { onSize(it.roundToInt()) },
            onValueChangeFinished = onChosen,
            colors =
                SliderDefaults.colors(
                    thumbColor = ReaderColors.Ivory,
                    activeTrackColor = ReaderColors.Ivory,
                    inactiveTrackColor = ReaderColors.Line,
                ),
            valueRange = readerTextSizes.first.toFloat()..readerTextSizes.last.toFloat(),
            modifier =
                Modifier.weight(1f).padding(horizontal = 12.dp).semantics {
                    contentDescription = "Text size"
                    stateDescription = "$size"
                },
        )
        Text("A", fontFamily = FontFamily.Serif, fontSize = 34.sp)
    }
}
