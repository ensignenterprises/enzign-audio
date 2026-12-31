@file:Suppress("MagicNumber", "LongParameterList")

package com.ensignenterprises.audio.reader

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.OutlinedIconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** What the buttons around the page show and do. Each [ReaderLayout] puts them somewhere else. */
internal class ReaderControls(
    val bookmarked: Boolean,
    val canBookmark: Boolean,
    val speaking: Boolean,
    val speed: Float,
    val guide: Boolean,
    val canTurnBack: Boolean,
    val canTurnOn: Boolean,
    val onSearch: () -> Unit,
    val onContents: () -> Unit,
    val onAppearance: () -> Unit,
    val onBookmark: () -> Unit,
    val onSpeak: () -> Unit,
    val onGuide: (Boolean) -> Unit,
    val onSpeed: () -> Unit,
    val onSleep: () -> Unit,
    val onTurn: (Boolean) -> Unit,
)

@Composable
internal fun SearchButton(controls: ReaderControls) =
    IconButton(onClick = controls.onSearch) {
        Icon(ReaderIcons.Search, contentDescription = "Search this book")
    }

@Composable
internal fun ContentsButton(controls: ReaderControls) =
    IconButton(onClick = controls.onContents) {
        Icon(ReaderIcons.Chapters, contentDescription = "Bookmarks and chapters")
    }

@Composable
internal fun AppearanceButton(controls: ReaderControls) =
    IconButton(
        onClick = controls.onAppearance,
        modifier = Modifier.semantics { contentDescription = "Reading appearance" },
    ) {
        Text("Aa", fontFamily = FontFamily.Serif, fontSize = 20.sp)
    }

@Composable
internal fun BookmarkButton(controls: ReaderControls) =
    IconToggleButton(
        checked = controls.bookmarked,
        onCheckedChange = { controls.onBookmark() },
        enabled = controls.canBookmark,
    ) {
        Icon(
            if (controls.bookmarked) ReaderIcons.BookmarkOn else ReaderIcons.Bookmark,
            contentDescription = "Bookmark",
            tint = ReaderColors.Ivory,
        )
    }

@Composable
internal fun SpeakButton(controls: ReaderControls) =
    IconButton(onClick = controls.onSpeak) {
        Icon(
            if (controls.speaking) ReaderIcons.Pause else ReaderIcons.Speak,
            contentDescription = if (controls.speaking) "Pause" else "Read aloud",
            tint = if (controls.speaking) ReaderColors.Accent else ReaderColors.Muted,
        )
    }

@Composable
internal fun GuideButton(controls: ReaderControls) =
    IconToggleButton(
        checked = controls.guide,
        onCheckedChange = controls.onGuide,
        colors =
            IconButtonDefaults.iconToggleButtonColors(
                contentColor = ReaderColors.Muted,
                checkedContainerColor = ReaderColors.Line,
                checkedContentColor = ReaderColors.Ivory,
            ),
    ) { Icon(ReaderIcons.Guide, contentDescription = "Line guide") }

@Composable
internal fun SpeedButton(controls: ReaderControls) =
    TextButton(
        onClick = controls.onSpeed,
        modifier = Modifier.semantics { contentDescription = "Narration speed ${controls.speed}" },
    ) { Text("${controls.speed.toString().removeSuffix(".0")}×", color = ReaderColors.Muted, maxLines = 1) }

@Composable
internal fun SleepButton(controls: ReaderControls) =
    IconButton(onClick = controls.onSleep) {
        Icon(ReaderIcons.Sleep, contentDescription = "Sleep timer", tint = ReaderColors.Muted)
    }

@Composable
internal fun TurnButton(
    controls: ReaderControls,
    forward: Boolean,
    size: DpSize = DpSize(64.dp, 48.dp),
) {
    val enabled = if (forward) controls.canTurnOn else controls.canTurnBack
    OutlinedIconButton(
        onClick = { controls.onTurn(forward) },
        modifier = Modifier.size(size),
        enabled = enabled,
        shape = RoundedCornerShape(8.dp),
        border = BorderStroke(1.dp, ReaderColors.Muted.copy(alpha = if (enabled) 0.6f else 0.25f)),
    ) {
        Icon(
            if (forward) Icons.Default.KeyboardArrowDown else Icons.Default.KeyboardArrowUp,
            contentDescription = if (forward) "Page down" else "Page up",
            Modifier.size(28.dp),
        )
    }
}
