@file:Suppress("MagicNumber", "LongParameterList")

package com.ensignenterprises.audio.reader

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Listening and the line guide, with the way back in the middle while looking around. */
@Composable
internal fun ReaderToolRow(
    tools: ReadingTools,
    speaking: Boolean,
    onSpeak: () -> Unit,
    speed: Float,
    guide: Boolean,
    onGuide: (Boolean) -> Unit,
    homePercent: Int?,
    onBack: () -> Unit,
    onStay: () -> Unit,
) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onSpeak) {
            Icon(
                if (speaking) ReaderIcons.Pause else ReaderIcons.Speak,
                contentDescription = if (speaking) "Pause" else "Read aloud",
                tint = if (speaking) ReaderColors.Accent else ReaderColors.Muted,
            )
        }
        IconToggleButton(
            checked = guide,
            onCheckedChange = onGuide,
            colors =
                IconButtonDefaults.iconToggleButtonColors(
                    contentColor = ReaderColors.Muted,
                    checkedContainerColor = ReaderColors.Line,
                    checkedContentColor = ReaderColors.Ivory,
                ),
        ) { Icon(ReaderIcons.Guide, contentDescription = "Line guide") }
        Spacer(Modifier.weight(1f))
        if (homePercent != null) {
            WayBack(homePercent, onBack, onStay)
            Spacer(Modifier.weight(1f))
        }
        TextButton(
            onClick = { tools.choice = "Speed" },
            modifier = Modifier.semantics { contentDescription = "Narration speed $speed" },
        ) { Text("${speed.toString().removeSuffix(".0")}×", color = ReaderColors.Muted) }
        IconButton(onClick = { tools.choice = "Sleep" }) {
            Icon(ReaderIcons.Sleep, contentDescription = "Sleep timer", tint = ReaderColors.Muted)
        }
    }
}

@Composable
private fun WayBack(
    percent: Int,
    onBack: () -> Unit,
    onStay: () -> Unit,
) {
    Row(
        Modifier
            .height(48.dp)
            .padding(vertical = 5.dp)
            .clip(CircleShape)
            .background(ReaderColors.Ivory),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            Modifier
                .height(48.dp)
                .clickable(onClickLabel = "Back to your place", role = Role.Button, onClick = onBack)
                .padding(start = 12.dp, end = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(ReaderIcons.Return, contentDescription = null, Modifier.size(18.dp), tint = ReaderColors.Background)
            Text("Back $percent%", color = ReaderColors.Background, fontSize = 14.sp)
        }
        IconButton(onClick = onStay, Modifier.size(40.dp)) {
            val size = Modifier.size(18.dp)
            Icon(Icons.Default.Close, contentDescription = "Stay here", size, tint = ReaderColors.Background)
        }
    }
}
