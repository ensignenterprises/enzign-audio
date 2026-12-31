@file:Suppress("MagicNumber", "MatchingDeclarationName")

package com.ensignenterprises.audio.reader

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Where the buttons are. The ones other than [STANDARD] feel like other reading apps. */
internal enum class ReaderLayout(
    val label: String,
) {
    STANDARD("Standard"),
    RIGHT("Right"),
    LEFT("Left"),
    BOTTOM("Bottom"),
    ;

    val side get() = this == RIGHT || this == LEFT

    /** What a tap does at [part] of the width of the page: true and false turn it, null shows or hides the controls. */
    fun turnAt(part: Float): Boolean? =
        when {
            this == STANDARD -> null
            part < TAP_EDGE -> false
            part > 1 - TAP_EDGE -> true
            else -> null
        }
}

private const val TAP_EDGE = 0.22f
private val railWidth = 56.dp

/** All buttons along one side of the page. [hidden] keeps their room, so the text doesn't move. */
@Composable
internal fun ReaderRail(
    controls: ReaderControls,
    layout: ReaderLayout,
    hidden: Boolean,
) {
    if (hidden) return Box(Modifier.width(railWidth))
    Row(Modifier.width(railWidth).fillMaxHeight()) {
        if (layout == ReaderLayout.RIGHT) VerticalDivider(color = ReaderColors.Line)
        Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
            Column(
                Modifier.weight(1f).verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                SearchButton(controls)
                ContentsButton(controls)
                AppearanceButton(controls)
                BookmarkButton(controls)
                GuideButton(controls)
                SpeakButton(controls)
                if (controls.speaking) {
                    SpeedButton(controls)
                    SleepButton(controls)
                }
            }
            Column(Modifier.padding(vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                TurnButton(controls, forward = false, DpSize(46.dp, 60.dp))
                TurnButton(controls, forward = true, DpSize(46.dp, 60.dp))
            }
        }
        if (layout == ReaderLayout.LEFT) VerticalDivider(color = ReaderColors.Line)
    }
}

/** The lower of the two rows in reach of a thumb. */
@Composable
internal fun ReaderBottomBar(controls: ReaderControls) =
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SearchButton(controls)
        ContentsButton(controls)
        TurnButton(controls, forward = false)
        TurnButton(controls, forward = true)
        AppearanceButton(controls)
        BookmarkButton(controls)
    }

@Composable
internal fun LayoutPicker(
    chosen: ReaderLayout,
    onChosen: (ReaderLayout) -> Unit,
) = Row(Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
    ReaderLayout.entries.forEach { layout ->
        val selected = layout == chosen
        val shape = RoundedCornerShape(8.dp)
        val color = if (selected) ReaderColors.Ivory else ReaderColors.Muted
        Column(
            Modifier
                .weight(1f)
                .clip(shape)
                .background(if (selected) ReaderColors.Line else Color.Transparent)
                .border(1.dp, if (selected) ReaderColors.Ivory else Color.Transparent, shape)
                .selectable(selected, role = Role.RadioButton) { onChosen(layout) }
                .padding(vertical = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Canvas(Modifier.size(34.dp, 58.dp)) { drawLayout(layout, color) }
            Text(layout.label, color = color, fontSize = 13.sp, maxLines = 1)
        }
    }
}

/** A small page with its lines, and dots where the buttons are. */
private fun DrawScope.drawLayout(
    layout: ReaderLayout,
    color: Color,
) {
    val faint = color.copy(alpha = 0.55f)
    val unit = size.width / 34
    drawRoundRect(faint, size = size, cornerRadius = CornerRadius(3 * unit), style = Stroke(1.5f * unit))
    val edge = 10 * unit
    val left = if (layout == ReaderLayout.LEFT) edge + 4 * unit else 6 * unit
    val right = size.width - if (layout == ReaderLayout.RIGHT) edge + 4 * unit else 6 * unit
    val lines =
        if (layout.side) {
            10..46 step 6
        } else if (layout == ReaderLayout.BOTTOM) {
            9..33 step 6
        } else {
            17..41 step 6
        }
    for (y in lines) drawLine(faint, Offset(left, y * unit), Offset(right, y * unit), 1.5f * unit)
    if (layout.side) {
        val x = if (layout == ReaderLayout.LEFT) edge else size.width - edge
        drawLine(faint, Offset(x, 0f), Offset(x, size.height), unit)
    }
    val across = listOf(8, 17, 26)
    val dots =
        when (layout) {
            ReaderLayout.STANDARD -> across.map { it to 8 } + across.map { it to 50 }
            ReaderLayout.RIGHT -> listOf(9, 16, 23, 43, 50).map { 29 to it }
            ReaderLayout.LEFT -> listOf(9, 16, 23, 43, 50).map { 5 to it }
            ReaderLayout.BOTTOM -> across.map { it to 43 } + across.map { it to 50 }
        }
    dots.forEach { (x, y) ->
        val dot = Size(4 * unit, 3 * unit)
        drawRoundRect(color, Offset((x - 2) * unit, (y - 1.5f) * unit), dot, CornerRadius(1.5f * unit))
    }
}
