package app.kankantv.player

import android.text.format.DateFormat
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier

@Composable
internal fun EmptyChannels(session: PanelSession, route: Route) {
    val active = session.current === route
    val a = session.a
    val family = remember(a) {
        a.packageName == COMMUNITY_PACKAGE && ProjectPage.familyUrl(a).isNotEmpty()
    }
    Column(Modifier.fillMaxWidth().panelScroll(route.scroll)) {
        val hidden=HiddenChannels.items(session.a).isNotEmpty() || OfficialBlocklist.enabled(session.a)
        val damaged=PersonalFeeds.damaged(session.a)
        val undo=session.a.canUndoHide()
        if(undo) PanelRow("撤销刚才的屏蔽",R.drawable.ic_undo_2,chevron=false,autoFocus=session.tv && active){session.a.undoHide()}
        if(hidden) PanelRow(if(OfficialBlocklist.enabled(session.a)) "管理频道屏蔽" else "恢复已屏蔽频道",R.drawable.ic_hide,autoFocus=session.tv && active && !undo) {session.push(Page.HIDDEN)}
        if(damaged) PanelRow("修复个人列表",R.drawable.ic_refresh_cw,chevron=false,autoFocus=session.tv && active && !hidden) {session.a.personal.recover()}
        Detail(if(session.subscriptions) "暂无可用频道，可添加自己的链接。" else "添加自己的直播链接或播放列表。")
        PanelRow("添加直播链接",R.drawable.ic_link,chevron=false,autoFocus=session.tv && active && !hidden && !damaged) { session.addPersonal(false) }
        PanelRow("添加 M3U 订阅",R.drawable.ic_add,chevron=false) { session.addPersonal(true) }
        PanelRow("导入播放列表",R.drawable.ic_file_text,chevron=false) { session.importPlaylist() }
        if (session.tv) PanelRow("用手机添加",R.drawable.ic_smartphone,chevron=false) {session.close(); session.a.pairPhone()}
        if (family && !undo && !hidden && !damaged) {
            PanelRow(FAMILY_ENTRY, R.drawable.ic_tv_minimal_play, chevron = false,
                onFocus = { route.focus = FAMILY_ENTRY }) {
                if (session.current === route && !a.canUndoHide()) ProjectPage.showFamily(a)
            }
        }
        if (session.directory) PanelRow("选择地区",R.drawable.ic_antenna) {session.push(Page.REGION)}
        PanelRow("设置",R.drawable.ic_settings) {session.push(Page.SETTINGS)}
    }
}

@Composable
internal fun PersonalOptions(session: PanelSession, route: Route, revision: Int) {
    val a = session.a
    val personal = a.personal
    val items = remember(revision) { PersonalFeeds.items(a) }
    val primary = remember(revision) { PersonalLineup.primary(a, items) }
    val imported = remember(revision) { PersonalLineup.hasImport(a) }
    val multiple = items.count { it.subscription } + (if (imported) 1 else 0) > 1
    val focus = remember(route) { route.focus }
    val active = session.current === route

    @Composable
    fun row(name: String, glyph: Int, key: String = name, note: String = "", next: Boolean = false,
            first: Boolean = false, disabled: Boolean = false, action: () -> Unit) {
        PanelRow(name, glyph, subtitle=note, chevron=next, disabled=disabled,
            autoFocus = active && session.tv && if(focus.isEmpty()) first else focus == key,
            onFocus = {route.focus=key}) {
            if(session.current === route){route.focus=key;action()}
        }
    }
    Column(Modifier.fillMaxWidth().panelScroll(route.scroll)) {
        when(route.page) {
            Page.PERSONAL -> {
                val damaged=remember(revision){PersonalFeeds.damaged(a)}
                if(damaged) row("修复个人列表",R.drawable.ic_refresh_cw,first=true){personal.recover()}
                row("添加直播链接",R.drawable.ic_link,first=!damaged){session.addPersonal(false)}
                row("添加 M3U 订阅",R.drawable.ic_add){session.addPersonal(true)}
                row("导入播放列表",R.drawable.ic_file_text){session.importPlaylist()}
                if(session.tv)row("用手机添加",R.drawable.ic_smartphone){session.close();a.pairPhone()}
                DividerLine()
                if(multiple) Detail("先用本机列表，同组同名的频道可自动换线。主列表优先，已记住的台号不变。")
                if(imported) {
                    val selected = primary == PersonalLineup.IMPORTED
                    if(selected) Detail("本地导入 · 主列表")
                    else row("本地导入",R.drawable.ic_file_text,note="设为主列表") {
                        personal.primary(PersonalLineup.IMPORTED)
                    }
                }
                if(items.isEmpty() && !imported) Detail("保存的链接会出现在这里，可随时编辑或移除。")
                for(item in items){
                    val role = if(primary==item.id) "主列表" else "订阅"
                    val kind=if(item.subscription) role+" · "+item.count+" 条线路" else "直播链接"
                    row(item.name,if(item.subscription)R.drawable.ic_list_video else R.drawable.ic_tv_minimal_play,
                        key=item.id,note=kind,next=true) {session.push(Page.FEED,item.id)}
                }
            }
            Page.FEED -> {
                val item=items.firstOrNull { it.id==route.reference }
                if(item==null)row("返回我的频道",R.drawable.ic_chevron_left,first=true){session.back()}
                else {
                    Detail(item.name+(if(item.subscription) " · "+item.count+" 条线路" else ""))
                    row(if(item.subscription) "播放首台" else "播放",R.drawable.ic_play,first=true) {
                        personal.play(item)
                    }
                    if(item.subscription) {
                        if(item.id==primary) Detail("当前主列表")
                        else row("设为主列表",R.drawable.ic_list_video,note="不打断当前播放") {
                            personal.primary(item.id)
                            session.back()
                        }
                        val time=DateFormat.format("MM月dd日 HH:mm",item.updated)
                        row("更新订阅",R.drawable.ic_refresh_cw,note=if(personal.busy)"正在更新…" else "上次更新 "+time,
                            disabled=personal.busy) { personal.refresh(item) }
                    }
                    row("编辑",R.drawable.ic_edit){session.close();personal.edit(item,item.subscription)}
                    row("移除",R.drawable.ic_trash){personal.remove(item)}
                }
            }
            else -> Unit
        }
    }
}

@Composable
internal fun HiddenOptions(session: PanelSession, route: Route, revision: Int) {
    val a=session.a
    val list=remember(revision){HiddenChannels.items(a)}
    val active=session.tv && session.current===route
    val target=remember(route) { mutableStateOf(0) }
    val official=OfficialBlocklist.available(a)
    val enabled=official && OfficialBlocklist.enabled(a)
    val count=if (official) OfficialBlocklist.count(a) else 0
    val scroll = rememberLazyListState()
    LazyColumn(Modifier.fillMaxSize().listThumb(scroll),state=scroll) {
        if(official) item(key="official") {
            PanelRow("订阅官方黑名单",R.drawable.ic_shield_check,checked=enabled,chevron=false,
                autoFocus=active && list.isEmpty(),
                subtitle=if(count>0) "$count 条线路规则" else "等待更新") {
                if(session.current===route && !a.setOfficialBlocklist(!enabled)) a.toast("暂时无法更改，请稍后重试")
            }
            Detail("自动跳过订阅中的问题线路，有备用线路的频道仍可看。不会影响自己添加的链接。")
            DividerLine()
        }
        if(list.isEmpty()) item(key="empty") {
            Detail("没有手动屏蔽的频道。长按频道名称可将它隐藏。")
            PanelRow("返回",R.drawable.ic_chevron_left,chevron=false,autoFocus=active && !official) { session.back() }
        } else {
            if(list.size>1) item(key="restore") {
                PanelRow("恢复手动屏蔽的频道",R.drawable.ic_refresh_cw,chevron=false) {
                    a.restoreStation(null)
                    session.back()
                }
            }
            item(key="hint") { Detail("选择频道即可恢复，原来的收藏会保留。") }
            itemsIndexed(list,key={_,item -> item.id}) { index,item ->
                PanelRow(item.name,R.drawable.ic_tv_minimal_play,subtitle=item.group,detail="恢复",chevron=false,
                    autoFocus=active && index==target.value) {
                    target.value=index.coerceAtMost((list.size-2).coerceAtLeast(0))
                    a.restoreStation(item.id)
                    if(list.size==1)session.back()
                }
            }
        }
    }
}
