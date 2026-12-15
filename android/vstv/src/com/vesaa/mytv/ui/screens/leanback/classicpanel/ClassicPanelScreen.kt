// SPDX-License-Identifier: MIT — adapted from VsTV v2.2.3, android/player-deps/LICENSE-VSTV.txt
package com.vesaa.mytv.ui.screens.leanback.classicpanel

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import app.kankantv.player.*
import app.kankantv.player.R
import com.vesaa.mytv.ui.screens.leanback.classicpanel.components.*

/** The two-column VsTV picker. Empty string denotes the saved group, never an IPTV label. */
@Composable
internal fun LeanbackClassicPanelScreen(session: PanelSession, route: Route, revision: Int) {
    val channels = remember(revision) { session.channels }
    if (channels.isEmpty()) {
        EmptyChannels(session,route)
        return
    }
    if(session.simple || androidx.compose.ui.platform.LocalDensity.current.fontScale>1.3f &&
        session.portrait && androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp<400){
        LeanbackClassicPanelIptvList(session,route,channels,true,revision)
        return
    }
    val groups = remember(channels) { channels.groupBy { it.group } }
    val selected = route.group?.takeIf { it.isEmpty() || groups.containsKey(it) }
        ?: session.station?.group?.takeIf { it in groups } ?: groups.keys.first()
    val members = if (selected.isEmpty()) channels.filter(session::favorite) else groups[selected].orEmpty()
    val names = remember(groups) { listOf("") + groups.keys }
    // Consume entry focus once per page. Recreating the right list while
    // navigating over the original group must not pull focus off the left rail.
    val initial = remember { selected }
    var entering by remember { mutableStateOf(true) }
    val restoreGroup = members.isEmpty() || route.focus == "groups"
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val column = (maxWidth * .325f).coerceIn(86.dp,136.dp)
        Row(Modifier.fillMaxSize()) {
            Box(Modifier.width(column)) {
                LeanbackClassicPanelIptvGroupList(session,route,names,selected,
                    session.tv && entering && restoreGroup && selected == initial) { entering = false }
            }
            Box(Modifier.fillMaxHeight().width(1.dp).background(Color.White.copy(.10f)))
            Spacer(Modifier.width(6.dp))
            Box(Modifier.weight(1f)) {
                if (members.isEmpty()) Detail("长按频道可加入收藏")
                else key(selected) {
                    LeanbackClassicPanelIptvList(session,route,members,
                        entering && !restoreGroup && selected == initial,revision,
                        // A single favourite may still have a namesake outside this filter.
                        nameScope = if (selected.isEmpty()) channels else members) { entering = false }
                }
            }
        }
    }
}
