// SPDX-License-Identifier: MIT — adapted from VsTV v2.2.3, android/player-deps/LICENSE-VSTV.txt
package com.vesaa.mytv.ui.screens.leanback.classicpanel.components

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.material3.Text
import app.kankantv.player.*

@Composable
internal fun LeanbackClassicPanelIptvGroupList(session: PanelSession, route: Route, names: List<String>,
                                               selected: String, requestFocus: Boolean, entered: () -> Unit) {
    // Only rename the virtual row. Imported group names must round-trip unchanged.
    val savedTitle = remember(names) {
        val used = names.mapTo(hashSetOf()) { it.trim() }
        listOf("收藏", "我的收藏", "收藏夹", "已收藏", "系统收藏").firstOrNull { it !in used }
            ?: generateSequence(1) { it + 1 }.map { "收藏夹 $it" }.first { it !in used }
    }
    val state = rememberLazyListState((names.indexOf(selected)-1).coerceAtLeast(0))
    LazyColumn(Modifier.fillMaxSize().padding(end = 6.dp),state,
        contentPadding=PaddingValues(vertical=3.dp),verticalArrangement=Arrangement.spacedBy(3.dp)) {
        items(names, key={ it }) { name ->
            val saved = name.isEmpty()
            val active = name == selected
            val label = if (saved) savedTitle else name
            val select = {
                entered()
                route.focus = "groups"
                if (selected != name) {
                    route.group = name
                    route.station = ""
                }
                route.followStation = ""
            }
            SurfaceButton(select,Modifier.fillMaxWidth().heightIn(min=48.dp),
                caption=if (saved) label else "频道分组，$name",
                active=active,autoFocus=requestFocus&&active, onFocus=select,
                onLongClick=if(saved) null else ({session.push(Page.GROUP,name)}),
                longLabel=if(saved) null else "收藏整组",
                left={if(route.depth>0)session.back() else session.push(Page.MENU)}) { tint,light ->
                Text(label,Modifier.padding(horizontal=5.dp,vertical=9.dp),
                    color=if (!active&&!light) Muted else tint,
                    fontWeight=if(active) FontWeight.SemiBold else FontWeight.Normal,
                    fontSize=15.sp,lineHeight=19.sp,maxLines=2,overflow=TextOverflow.Ellipsis,
                    textAlign=TextAlign.Center)
            }
        }
    }
}
