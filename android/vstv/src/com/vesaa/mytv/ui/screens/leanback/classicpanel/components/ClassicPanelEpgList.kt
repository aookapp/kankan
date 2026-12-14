// SPDX-License-Identifier: MIT — adapted from VsTV v2.2.3, android/player-deps/LICENSE-VSTV.txt
package com.vesaa.mytv.ui.screens.leanback.classicpanel.components

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.kankantv.player.*
import app.kankantv.player.R
import java.text.SimpleDateFormat
import java.util.*

/** A continuous timeline instead of a third column that clips at phone widths. */
@Composable
internal fun LeanbackClassicPanelEpgList(session: PanelSession, route: Route, revision: Int) {
    val ch = session.channels.firstOrNull {it.id==route.reference} ?: session.station
    val rows = remember(ch, revision){session.slots(ch)}
    val now = remember(revision){System.currentTimeMillis()}
    val clock = remember { SimpleDateFormat("HH:mm",Locale.CHINA) }
    val calendar = remember { SimpleDateFormat("M月d日 E",Locale.CHINA) }
    val current = rows.indexOfFirst { it.end > now }.coerceAtLeast(0)
    val list = rememberLazyListState()
    LaunchedEffect(ch,session.guide) {
        if (rows.isNotEmpty()) list.scrollToItem((current-1).coerceAtLeast(0))
    }
    val name = ch?.name ?: "当前频道"
    val reference = session.guide?.usesStandardSchedule(name,now) == true
    OneLine(if(reference) "$name · 同名卫视参考" else name,Accent,17,true,
        Modifier.padding(horizontal=12.dp,vertical=8.dp))
    if(rows.isEmpty()){
        Detail(if(session.isUpdating)"正在更新节目单…" else "暂无节目安排")
        if (session.guideOnline) PanelRow("更新节目单",R.drawable.ic_refresh_cw,chevron=false,autoFocus=session.tv,
            disabled=session.isUpdating){session.refreshGuide()}
        return
    }
    LazyColumn(Modifier.fillMaxSize().listThumb(list), list, verticalArrangement=Arrangement.spacedBy(4.dp)) {
        itemsIndexed(rows,key={_,item->item.start}) { index, item ->
            val live = now in item.start until item.end
            val day = calendar.format(Date(item.start))
            if (index==0 || day!=calendar.format(Date(rows[index-1].start)))
                OneLine(day,Muted,13,true,Modifier.padding(horizontal=14.dp,vertical=8.dp))
            SurfaceButton(onClick={session.back()},modifier=Modifier.fillMaxWidth().heightIn(min=54.dp),
                active=live,autoFocus=session.tv&&index==current&&session.current===route,
                caption=clock.format(Date(item.start))+" "+item.title+"，返回") {fg, light ->
                Column(Modifier.fillMaxWidth().padding(horizontal=14.dp,vertical=10.dp)){
                    Row(verticalAlignment=Alignment.CenterVertically) {
                        OneLine(clock.format(Date(item.start)),if(light)Ink else if(live)Accent else Muted,14,
                            modifier=Modifier.width(54.dp))
                        Text(item.title,Modifier.weight(1f),fontSize=15.sp,lineHeight=21.sp,color=fg)
                        if(live) OneLine("直播", if(light)Ink else Air,12,true,Modifier.padding(start=5.dp))
                    }
                    if(live) {
                        val progress = ((now-item.start).toFloat()/(item.end-item.start)).coerceIn(0f,1f)
                        Box(Modifier.fillMaxWidth().padding(top=9.dp).height(3.dp).clip(CircleShape)
                            .background(if(light) Ink.copy(.16f) else Frost)){
                            Box(Modifier.fillMaxHeight().fillMaxWidth(progress).background(if(light) Ink else Accent))
                        }
                    }
                }
            }
        }
    }
}
