package com.ensignenterprises.audio.library

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

internal val libraryTabs =
    mapOf(
        Destination.HOME to ArchiveIcons.library,
        Destination.ALBUMS to ArchiveIcons.albums,
        Destination.STORIES to ArchiveIcons.stories,
        Destination.RECENT to ArchiveIcons.recent,
        Destination.MORE to ArchiveIcons.more,
    )

internal fun Destination.selectedTab(): Destination =
    when {
        this == Destination.STORY_FOLDERS -> Destination.STORIES
        this in libraryTabs -> this
        else -> Destination.MORE
    }

@Composable
internal fun LibraryLayout(
    nav: LibraryNavigation,
    wideNavigation: Boolean,
    header: @Composable () -> Unit,
    player: @Composable () -> Unit,
    content: @Composable () -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val rail = wideNavigation && maxWidth >= 840.dp
        Row(Modifier.fillMaxSize()) {
            if (rail) {
                NavigationRail {
                    libraryTabs.forEach { (tab, image) ->
                        NavigationRailItem(
                            selected = nav.page.selectedTab() == tab,
                            onClick = { nav.navigate(tab) },
                            icon = { Icon(image, null) },
                            label = { Text(tab.label) },
                        )
                    }
                }
            }
            Scaffold(
                modifier = Modifier.weight(1f),
                topBar = header,
                bottomBar = {
                    Column(Modifier.fillMaxWidth().navigationBarsPadding()) {
                        player()
                        if (!rail) LibraryTabs(nav.page, nav::navigate)
                    }
                },
            ) { padding ->
                Box(Modifier.fillMaxSize().padding(padding)) { content() }
            }
        }
    }
}
