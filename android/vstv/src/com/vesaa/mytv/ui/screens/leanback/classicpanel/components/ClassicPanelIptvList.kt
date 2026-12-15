// SPDX-License-Identifier: MIT — adapted from VsTV v2.2.3, android/player-deps/LICENSE-VSTV.txt
package com.vesaa.mytv.ui.screens.leanback.classicpanel.components

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import app.kankantv.player.*
import app.kankantv.player.R
import app.kankantv.player.ChannelGuide.Channel

private fun namesInMultipleGroups(channels: List<Channel>): Set<String> {
    val firstGroup = mutableMapOf<String, String>()
    val duplicates = mutableSetOf<String>()
    for (channel in channels) {
        val name = channel.name.trim().lowercase()
        if (firstGroup.getOrPut(name) { channel.group } != channel.group) duplicates.add(name)
    }
    return duplicates
}

@Composable
internal fun LeanbackClassicPanelIptvList(session: PanelSession, route: Route, members: List<Channel>,
                                          initial: Boolean, revision: Int,
                                          nameScope: List<Channel> = members, entered: () -> Unit = {}) {
    val duplicates = remember(nameScope) { namesInMultipleGroups(nameScope) }
    val target = remember {
        val last = route.station.ifBlank { session.station?.id.orEmpty() }
        members.firstOrNull { it.id==last }?.id ?: members.first().id
    }
    val first = members.indexOfFirst { it.id==target }.coerceAtLeast(0)
    val list = rememberLazyListState((first-1).coerceAtLeast(0))
    val keyboard = LocalSoftwareKeyboardController.current
    val follow = route.followStation
    val canFocus = session.tv && initial && session.current === route
    LaunchedEffect(follow) {
        if (follow.isEmpty()) return@LaunchedEffect
        val index = members.indexOfFirst { it.id == follow }
        if (index >= 0 && list.layoutInfo.visibleItemsInfo.none { it.index == index })
            list.scrollToItem((index - 1).coerceAtLeast(0))
        if (index < 0 || !session.tv) route.followStation = ""
    }
    LazyColumn(Modifier.fillMaxSize().listThumb(list),list,contentPadding=PaddingValues(vertical=3.dp),
        verticalArrangement=Arrangement.spacedBy(3.dp)) {
        itemsIndexed(members, key={ _,it -> it.id }) { index,ch ->
            val state = remember(ch, session.version) { session.stationState(ch) }
            val current = state != PanelSession.StationState.OTHER
            val selected = current && !session.tv
            val saved = session.favorite(ch)
            val programme = session.guide?.let { it.now(ch.guideName(it)) }.orEmpty()
            val easy=session.simple
            val number=ch.number
            val status = when(state) {
                PanelSession.StationState.BUFFERING, PanelSession.StationState.PAUSED,
                PanelSession.StationState.WAITING, PanelSession.StationState.ENDED -> state.label
                PanelSession.StationState.FAILED -> if (session.tv) "按确认键重试" else "轻点重试"
                else -> ""
            }
            val needsGroup = duplicates.isNotEmpty() && ch.name.trim().lowercase() in duplicates
            val showGroup = needsGroup || (programme.isBlank() &&
                (easy || route.page==Page.SEARCH || LocalDensity.current.fontScale>1.3f))
            val secondary = when {
                needsGroup && programme.isNotBlank() -> ch.group + " · " + programme
                showGroup -> ch.group
                else -> programme
            }
            val retry = state == PanelSession.StationState.FAILED || state == PanelSession.StationState.WAITING
            val spoken=(if(number>0) "第 "+number+" 台，" else "")+ch.name+
                (if(showGroup)"，分组，"+ch.group else "")+(if(current)"，"+state.label else "")+
                (if(saved)"，已收藏" else "")+(if(programme.isNotBlank())"，"+programme else "")+
                (if(!retry) "" else if(session.tv) "，按确认键重试" else "，轻点重试")
            SurfaceButton(
                onClick={
                    if (route.page == Page.SEARCH) keyboard?.hide()
                    route.station=ch.id
                    session.tune(ch)
                },
                modifier=Modifier.fillMaxWidth().heightIn(min=if(easy)78.dp else 59.dp),
                caption=spoken,active=current,bright=selected,
                autoFocus=if(follow.isEmpty()) canFocus&&index==first else session.tv&&follow==ch.id,
                onFocus={
                    entered();route.focus="channels";route.station=ch.id
                    if (route.followStation==ch.id) route.followStation=""
                },
                onLongClick={session.actions(ch)},longLabel="收藏或屏蔽频道",
                left=if(easy) ({ if(route.depth>0)session.back() else session.push(Page.MENU) }) else null,
                right=if(session.guideOnline || session.guide!=null) ({session.showGuide(ch)}) else null
            ){ fg,light ->
                Row(Modifier.fillMaxWidth().padding(horizontal=if(easy)14.dp else 10.dp,vertical=8.dp),
                    verticalAlignment=Alignment.CenterVertically) {
                    val digits=if (number>0) number.toString() else "—"
                    OneLine(digits,if(light) Ink else if(easy)Pearl else Accent,
                        if(easy) (if(digits.length>=4)20 else 25) else 16,true,
                        modifier=Modifier.widthIn(min=if(easy)38.dp else 23.dp))
                    Spacer(Modifier.width(if(easy)12.dp else 7.dp))
                    if(session.logos && !easy && LocalDensity.current.fontScale<=1.2f) StationArt(ch.name)
                    Column(Modifier.weight(1f)) {
                        OneLine(ch.name,fg,if(easy)22 else 16,easy||current||light)
                        val detailColor=if(light)Color(0xff52545D) else Muted
                        val detailSize=if(easy)17 else 13
                        if (needsGroup && status.isNotEmpty()) OneLine(ch.group,detailColor,detailSize)
                        if(status.isNotEmpty() || secondary.isNotEmpty())
                            OneLine(status.ifEmpty { secondary },detailColor,detailSize)
                    }
                    if (current || saved) {
                        Spacer(Modifier.width(5.dp))
                        Glyph(if(current)state.icon else R.drawable.ic_heart_filled,
                            if(light)Ink else if(current)Accent else Air,16)
                    }
                }
            }
        }
    }
}
