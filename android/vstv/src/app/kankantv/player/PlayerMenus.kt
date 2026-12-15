package app.kankantv.player

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vesaa.mytv.ui.screens.leanback.classicpanel.components.LeanbackClassicPanelIptvList

internal const val COMMUNITY_PACKAGE = "app.kankantv.player.community"
internal const val FAMILY_ENTRY = "看看电视公益版"
private const val FREE_NOTICE = "永久免费 · 无需购买或激活"

@Composable
internal fun PanelHeader(session: PanelSession, route: Route, revision: Int, compact: Boolean, width: Dp) {
    val rootMenu = route.page == Page.MENU
    val channels = route.page == Page.CHANNELS
    val easy=session.simple
    val scale = LocalDensity.current.fontScale
    val largeText = scale > 1.25f
    // Budget for the back/menu, search and close targets before adding shortcuts.
    val guide = !largeText && (session.guideOnline || session.guide!=null) && width >= 304.dp
    val shortcut = width >= 192.dp + (if(guide) 48.dp else 0.dp) + (48 * scale).dp
    val titleSpace = width - 144.dp - (if (shortcut) 48.dp else 0.dp) - (if (guide) 48.dp else 0.dp)
    val title = when (route.page) {
        Page.CHANNELS -> if(easy||largeText||titleSpace < (80*scale).dp) "选台" else "直播频道"
        Page.MENU -> session.station?.name ?: session.appName
        else -> session.title(route.page)
    }
    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp), verticalAlignment = Alignment.CenterVertically) {
        when {
            route.depth > 0 -> RoundAction(R.drawable.ic_chevron_left,"返回上一级",glass=false) { session.back() }
            channels -> RoundAction(R.drawable.ic_menu,"打开菜单",glass=false) { session.push(Page.MENU) }
            rootMenu && !compact -> IconArt(LauncherIcon.current(session.a),Modifier.padding(start=4.dp,end=5.dp).size(42.dp))
            else -> Spacer(Modifier.width(10.dp))
        }
        Column(Modifier.weight(1f)) {
            OneLine(title, size = if(easy)22 else 19, bold = true)
            if (route.page==Page.LINES && session.station!=null) {
                val size=if(easy)16 else 13
                Row(horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                    OneLine(session.a.channel.name,Muted,size,modifier=Modifier.weight(1f,fill=false))
                    OneLine(session.a.lineLabel(),Muted,size)
                }
            }
            if (rootMenu && session.station != null) {
                val a = session.a
                val live = a.rendering && !a.paused && !a.buffering
                val titleNow = a.guide?.let { it.now(a.channel.guideName(it)) }.orEmpty()
                val position = a.stationNumber(a.channel)
                val prefix=if(position>0) "第 "+position+" 台 · " else ""
                OneLine(prefix+if (live) titleNow.ifEmpty { a.channel.group + " · 直播" } else a.message,
                    color = Muted, size = 13)
            }
        }
        if (rootMenu && compact && session.station != null) {
            PlayAction(session,revision)
            Spacer(Modifier.width(5.dp))
            SaveAction(session,revision)
        }
        if (channels) {
            if (shortcut) {
                if(easy||largeText) RoundAction(R.drawable.ic_dial,"数字选台",glass=false){session.push(Page.DIAL)}
                else RoundAction(R.drawable.ic_list_plus,"我的频道",glass=false) { session.push(Page.PERSONAL) }
            }
            RoundAction(R.drawable.ic_search,"搜索频道",glass = false) { session.push(Page.SEARCH) }
            if (guide) RoundAction(R.drawable.ic_calendar_days,"查看节目单",glass = false) {
                session.showGuide(session.channels.firstOrNull { it.id == route.station } ?: session.station)
            }
        } else if (route.page == Page.GUIDE) {
            val station = session.channels.firstOrNull { it.id == route.reference } ?: session.station
            if (session.guideOnline && session.slots(station).isNotEmpty())
                RoundAction(R.drawable.ic_refresh_cw,"更新节目单",glass = false) { session.refreshGuide() }
        }
        RoundAction(R.drawable.ic_x, "关闭菜单",glass=false) { session.close() }
    }
    if(!rootMenu) DividerLine()
}

@Composable
private fun PlayAction(session: PanelSession, revision: Int) {
    val a = session.a
    val play = a.session == null || a.paused
    RoundAction(if(a.failed) R.drawable.ic_refresh_cw else if(play) R.drawable.ic_play else R.drawable.ic_pause,
        if(a.failed) "重试" else if(play) "播放" else "暂停") { a.togglePlay() }
}
@Composable
private fun SaveAction(session: PanelSession, revision: Int) {
    val ch=session.station ?: return
    val saved=session.favorite(ch)
    RoundAction(if(saved) R.drawable.ic_heart_filled else R.drawable.ic_heart,
        if(saved) "取消收藏" else "收藏",tint = if(saved) Air else Pearl) { session.toggle(ch) }
}
@Composable
private fun Transport(session: PanelSession, revision: Int) {
    if(session.station==null)return
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
        RoundAction(R.drawable.ic_skip_back,"上一台") { session.a.step(-1) }
        PlayAction(session,revision)
        RoundAction(R.drawable.ic_skip_forward,"下一台") { session.a.step(1) }
        if(session.a.hasLastChannel()) {
            SurfaceButton({ session.a.lastChannel() }, Modifier.heightIn(min=48.dp),
                caption="返回上次频道",glass=true) { fg, _ ->
                OneLine("上次台",fg,14,true,Modifier.padding(horizontal=8.dp))
            }
        }
        SaveAction(session,revision)
    }
    DividerLine()
}

private fun sourceName(name: String) = when(name){
    "cn" -> "全国"
    "hn" -> "河南"
    "custom" -> "本省"
    "extra" -> "已导入"
    else -> "本省与全国"
}

@Composable
internal fun MenuContent(session: PanelSession, route: Route, revision: Int, compact: Boolean) {
    if (route.page != Page.MENU) {
        MenuRows(session, route, revision, compact)
        return
    }
    // Keep the notice in the panel itself, outside the scrolling and focusable actions.
    Column(Modifier.fillMaxSize()) {
        Box(Modifier.weight(1f).fillMaxWidth()) { MenuRows(session, route, revision, compact) }
        val size = if (session.simple) 16 else 14
        DividerLine()
        Text(FREE_NOTICE, Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 5.dp),
            color = if (session.simple) Pearl else Muted, fontSize = size.sp, lineHeight = (size+5).sp,
            textAlign = TextAlign.Center)
    }
}

@Composable
private fun MenuRows(session: PanelSession, route: Route, revision: Int, compact: Boolean) {
    val a = session.a
    val prefs = a.prefs()
    val channel = a.channel
    val focus = remember(route) { route.focus }
    val active = session.current === route
    fun auto(label: String, first: Boolean) = active && session.tv && if(focus.isEmpty()) first else label==focus
    @Composable
    fun entry(label: String, glyph: Int, page: Page? = null, note: String = "", detail: String = "",
              first: Boolean = false, tick: Boolean? = null, selected: Boolean = false, disabled: Boolean = false,
              action: () -> Unit = { if(page!=null) session.push(page) }) {
        PanelRow(label, glyph, subtitle = note, detail = detail, chevron = page != null,
            checked = tick, active = selected, disabled = disabled, autoFocus = auto(label,first),
            onFocus = { route.focus = label }) {
                if(session.current === route) { route.focus = label; action() }
            }
    }
    @Composable
    fun pictureEntry() = entry("画面与声音",R.drawable.ic_sliders_horizontal,Page.PICTURE,detail=a.pictureMode().label)
    Column(Modifier.fillMaxWidth().panelScroll(route.scroll)) {
        when(route.page) {
            Page.MENU -> {
                if (!compact) Transport(session,revision)
                entry("直播频道",R.drawable.ic_list_video,Page.CHANNELS,first = true)
                if(a.simple)entry("数字选台",R.drawable.ic_dial,Page.DIAL)
                else entry("搜索频道",R.drawable.ic_search,Page.SEARCH)
                if(channel!=null && (session.guideOnline || session.guide!=null)){
                    entry("节目单",R.drawable.ic_calendar_days,Page.GUIDE)
                }
                if (!compact) DividerLine()
                entry("设置",R.drawable.ic_settings,Page.SETTINGS,detail=if(a.updates.offered()) "有新版本" else "")
                pictureEntry()
                if(channel!=null) ReturnToLiveRow(session,route,auto("回到看电视",false))
                if(!a.simple)entry("数字选台",R.drawable.ic_dial,Page.DIAL)
                val stationId=channel?.id
                if(channel!=null&&channel.id==stationId)entry("屏蔽本台",R.drawable.ic_hide,note=channel.name) {
                    if (a.channel?.id==stationId) a.quickHide()
                    else a.toast("频道已变化，请重新选择")
                }
                if(a.simple)entry("退出长辈模式",R.drawable.ic_accessibility){a.toggleSimple()}
                if(a.tv) entry("退出直播",R.drawable.ic_power) { session.close(); a.finish() }
            }
            Page.SETTINGS -> {
                val area = Regional.area(a)
                if (session.directory) entry("地区",R.drawable.ic_antenna,Page.REGION,
                    detail=if(Regional.auto(a)) "自动" else area.title(),first=true)
                entry("长辈模式",R.drawable.ic_accessibility,tick=a.simple,first=!session.directory) { a.toggleSimple() }
                if (session.tv) entry(if (a.pairing?.isOpen == true) "结束遥控" else "手机遥控",
                    R.drawable.ic_smartphone){a.pairPhone()}
                pictureEntry()
                entry("更多设置",R.drawable.ic_settings,Page.MORE)
                entry("帮爸妈设置",R.drawable.ic_accessibility,Page.FAMILY)
                entry("我的频道",R.drawable.ic_list_plus,Page.PERSONAL)
                val hidden=remember(revision){HiddenChannels.items(a).size}
                entry("已屏蔽频道",R.drawable.ic_hide,Page.HIDDEN,detail=if(hidden>0) hidden.toString() else "")
                entry("换台方向",R.drawable.ic_direction,Page.DIRECTION,
                    note=if(a.upIncreases) "↑ 加台　↓ 减台" else "↑ 减台　↓ 加台")
                entry("仅看收藏",R.drawable.ic_heart,tick=a.favoritesOnly) { a.toggleFavoritesOnly() }
                if(a.tv)entry("开机自动播放",R.drawable.ic_power,Page.BOOT,
                    detail=if(TvStartup.enabled(a))"已开启" else "已关闭")
                DividerLine()
                entry("应用图标",R.drawable.ic_image,Page.ICONS,detail=LauncherIcon.current(a).label)
                entry("用户协议与隐私",R.drawable.ic_shield_check) {session.close(); Terms.show(a)}
                entry(session.title(Page.ABOUT),R.drawable.ic_info,Page.ABOUT,detail=if(a.updates.offered()) "有新版本" else "")
            }
            Page.DIRECTION -> {
                for(up in listOf(true,false)){
                    val checked=up==a.upIncreases
                    entry(if(up)"↑ 加台　↓ 减台" else "↑ 减台　↓ 加台",R.drawable.ic_direction,
                        first=checked,selected=checked) {a.setUpIncreases(up)}
                }
                Detail("播放时生效，适用于方向键、翻页键和上下滑动。菜单里仍按原方向移动，频道 ＋ / − 不变。")
            }
            Page.BOOT -> {
                if(a.tv){
                    val enabled=TvStartup.enabled(a)
                    entry("开机自动播放",R.drawable.ic_power,first=true,tick=enabled){
                        if(!TvStartup.setEnabled(a,!enabled))a.toast("当前电视未能保存设置")
                        a.render()
                    }
                    Detail("完全开机时尝试播放上次频道，待机唤醒不触发。部分电视还需在系统里允许自启动，或设为开机应用。")
                    entry("打开系统设置",R.drawable.ic_settings){
                        if(!TvStartup.openSettings(a))a.toast("请在电视的应用管理中查看")
                    }
                }
            }
            Page.MORE -> {
                val alternate = channel!=null && channel.sources.size>1
                if(alternate)entry("切换线路",R.drawable.ic_route,Page.LINES,detail=a.lineLabel(),first=true)
                val scope=session.directory || AppConfig.hasList(a,"hn") ||
                    (AppConfig.hasList(a,"cn") && Lists.file(a,"extra").baseFile.exists())
                if (scope) entry("频道范围",R.drawable.ic_list_filter,Page.SOURCE,detail=sourceName(Node.profile(a)),first=!alternate)
                if(session.directory && (Regional.migu(a) || (Node.carrier(a)=="mobile" && CarrierDirectory.has("migu")))){
                    val enabled=Regional.migu(a)
                    entry("移动咪咕",R.drawable.ic_radio,tick=enabled,note=a.migu.note(),
                        disabled=!enabled && a.migu.unavailable().isNotEmpty()){a.setMigu(!Regional.migu(a))}
                    if(a.migu.canRetry())entry("重试咪咕",R.drawable.ic_refresh_cw){a.migu.refresh(true)}
                }
                entry("在线台标",R.drawable.ic_image,tick=a.logos,first=!alternate && !scope) { a.toggleLogos() }
                entry("网络检测",R.drawable.ic_activity,Page.CHECKS)
            }
            Page.SOURCE -> {
                val selected = Node.profile(a)
                val items = remember { buildList {
                    if (session.directory || AppConfig.hasList(a,"cn")) add("all")
                    if (AppConfig.hasList(a,"cn") && session.directory) add("cn")
                    if (session.directory) add("custom")
                    if (AppConfig.hasList(a,"hn")) add("hn")
                    if (Lists.file(a,"extra").baseFile.exists()) add("extra")
                } }
                items.forEach { id ->
                    val current = selected == id
                    entry(sourceName(id), if(id=="custom"||id=="extra")R.drawable.ic_file_text else R.drawable.ic_radio,
                        selected=current,first=current) { a.changeSource(id) }
                }
            }
            Page.CHECKS -> {
                val enabled = Terms.testing(a)
                val quiet = enabled && prefs.getBoolean("quietChecks",true)
                val upload = ReportSync.enabled(a)
                entry("自动检测",R.drawable.ic_activity,first=true,tick=quiet) {
                    if (!enabled) { session.close(); Terms.show(a) }
                    else {
                        prefs.edit().putBoolean("quietChecks",!quiet).apply()
                        if(quiet) a.quiet.stop() else if(a.rendering && !a.paused && !a.buffering) a.quiet.stable()
                        a.render()
                    }
                }
                Detail("播放稳定后检测，换台或缓冲时暂停。")
                if(enabled && ReportSync.available(a)){
                    entry("自动共享线路质量",R.drawable.ic_refresh_cw,tick=upload) {
                        a.setCommunity(!upload)
                    }
                    Detail(when {
                        !upload -> "开启后自动上传检测结果，帮助大家选线。"
                        !quiet -> "自动检测已暂停，全测完成后同步。"
                        else -> "连接非计费网络时自动同步检测结果。"
                    })
                }
                DividerLine()
                entry("线路质量",R.drawable.ic_list,note="检测全部线路，查看本机报告"){a.openDetector()}
            }
            Page.LINES -> {
                if(channel==null) Detail("请先选择频道")
                else {
                    // Only read the current network snapshot. Opening a menu never probes a stream.
                    val quality = remember(channel,revision) { LineQuality.describeAll(a,channel.sources) }
                    // Keep focus on the row the viewer is comparing, including during automatic fallback.
                    val initialLine = remember(route,channel.id) { a.line }
                    // Keep the same order and numbering as the remote and automatic fallback.
                    channel.sources.forEachIndexed { i,source ->
                        val selected = i == a.line
                        val icon = when (source.sourceClass) {
                            Catalog.SourceClass.LOCAL -> R.drawable.ic_antenna
                            Catalog.SourceClass.NATIONAL -> R.drawable.ic_tv_minimal_play
                            Catalog.SourceClass.MIGU -> R.drawable.ic_radio
                            else -> R.drawable.ic_signal
                        }
                        val label = a.lineLabel(i)
                        val state = when {
                            !selected -> ""
                            a.paused -> "已暂停"
                            a.waiting -> "等待网络"
                            a.failed -> "可重试"
                            a.buffering -> "缓冲中"
                            a.rendering -> "正在播放"
                            else -> "当前"
                        }
                        val detail = if(a.simple && selected) "" else if(a.simple) quality[i].simple else quality[i].detail
                        entry(label,icon,detail=state,note=detail,first=i==initialLine,selected=selected) {
                            a.selectLine(channel.id,source.id)
                        }
                    }
                }
            }
            Page.STATION -> {
                val target=session.channels.firstOrNull {it.id==route.reference}
                if(target==null)entry("返回频道列表",R.drawable.ic_chevron_left,first=true){session.back()}
                else {
                    Detail(target.name)
                    val saved=session.favorite(target)
                    entry(if(saved)"取消收藏" else "收藏频道",
                        if(saved)R.drawable.ic_heart_filled else R.drawable.ic_heart,first=true) {
                        session.toggle(target)
                        session.back()
                    }
                    entry("屏蔽此频道",R.drawable.ic_hide){a.hideStation(target)}
                    Detail("屏蔽后将跳过这台的所有线路，可在设置中恢复。")
                }
            }
            Page.GROUP -> {
                val group=route.reference
                val items=session.channels.filter { it.group==group }
                Detail("将「"+group+"」的 "+items.size+" 个频道加入收藏，已有的收藏会保留。")
                entry("取消",R.drawable.ic_x,first=true){session.back()}
                entry("收藏整组",R.drawable.ic_heart){
                    items.filterNot(session::favorite).forEach { ChannelGuide.toggleFavorite(a,it) }
                    a.refreshChannels();session.back()
                }
            }
            Page.ABOUT -> {
                val version = remember { a.packageManager.getPackageInfo(a.packageName,0).versionName }
                val website = remember(a) { ProjectPage.websiteUrl(a).isNotEmpty() }
                val project = AppConfig.project(a)
                val updates = a.updates.enabled()
                Detail(session.appName + "  " + version)
                Detail(FREE_NOTICE)
                if(updates)entry("检查更新",R.drawable.ic_refresh_cw,Page.UPDATE,
                    detail=if(a.updates.offered()) "有新版本" else "",first=true) {
                    session.push(Page.UPDATE)
                    if(!a.updates.ready())a.updates.check(true)
                }
                if (website) {
                    entry("访问官网", R.drawable.ic_globe, first = !updates) {
                        if (LauncherIcon.defaultFor(a) == LauncherIcon.WINK) ProjectPage.showFamily(a)
                        else ProjectPage.showWebsite(a)
                    }
                    if (a.packageName == COMMUNITY_PACKAGE) {
                        entry(FAMILY_ENTRY, R.drawable.ic_tv_minimal_play) { ProjectPage.showFamily(a) }
                    }
                }
                if(project.isNotEmpty())entry("开源代码",R.drawable.ic_source_code,first=!updates && !website){
                    ProjectPage.show(a,project)
                }
                entry("开源许可",R.drawable.ic_file_text,Page.LICENSE,first=project.isEmpty() && !updates && !website)
                DividerLine()
                Detail(if(a.tv) "上下换台，左右换线，按确认选台，按返回收起列表。按菜单可用数字选台。红键屏蔽本台，误按可用返回键撤销。"
                       else "上下滑动换台，左右滑动换线。可连续选台和试线路，轻点画面收起列表。点台号可输入数字，长按频道可收藏或屏蔽。")
                if(session.directory) Detail("地区频道仅供有权访问的网络使用。")
                Detail(if(a.tv) "画面比例键循环切换显示方式，回看键返回上次频道。"
                       else "双指张开放大占满，合拢恢复原比例。长按上一台可返回上次频道。")
                Detail("在线台标由 myTVlogo 提供，默认关闭。")
                Detail("使用 AndroidX Media3 播放器，选台面板与播放策略基于 VsTV 2.2.3 的 MIT 授权代码改造。")
            }
            Page.UPDATE -> {
                val updater = a.updates
                val offer = updater.info
                val current = remember { updater.currentVersion() }
                val ready = updater.ready()
                val state = updater.state
                DisposableEffect(route) { onDispose { updater.leavePage() } }
                Detail("当前版本  "+current)
                val status = when(state) {
                    AppUpdates.State.CHECKING -> "正在检查更新…"
                    AppUpdates.State.CURRENT -> "已是最新版本"
                    AppUpdates.State.NEW -> "发现新版本"
                    AppUpdates.State.UNSUPPORTED -> "新版本需要更高的安卓版本，当前版本可继续使用。"
                    AppUpdates.State.MISSING -> "更新信息尚未发布，当前版本可继续使用。"
                    AppUpdates.State.UNREACHABLE -> "暂时无法检查更新，请检查网络后重试。"
                    AppUpdates.State.DOWNLOADING -> "正在下载，请保持应用在前台。"
                    AppUpdates.State.VERIFYING -> "正在核对安装包…"
                    AppUpdates.State.READY -> if(ready) "已验证安装包，请确认安装。" else "可重新下载更新。"
                    AppUpdates.State.INVALID -> "下载或校验失败，未安装任何更新。"
                    else -> "点击下方按钮检查新版本。"
                }
                if(offer!=null && updater.offered()){
                    val size = String.format(java.util.Locale.ROOT,"%.1f MB",offer.size/1048576.0)
                    val newVersion = "新版本 "+offer.versionName+"  ·  "+size
                    Detail(newVersion)
                    if(state!=AppUpdates.State.NEW)Detail(status)
                }else Detail(status)
                if(state==AppUpdates.State.DOWNLOADING){
                    entry("取消下载",R.drawable.ic_x,first=true){updater.cancelDownload()}
                }else if(updater.offered() && !updater.busy()){
                    if(ready){
                        val canInstall=updater.permitted()
                        entry(if(canInstall) "安装更新" else "查看安装设置",
                            if(canInstall) R.drawable.ic_shield_check else R.drawable.ic_settings,first=true){
                            updater.install()
                        }
                        if(!canInstall)Detail("系统需要你允许本应用安装更新。允许后请返回这里再点安装。")
                    }else entry("下载更新",R.drawable.ic_download,first=true){updater.download()}
                }
                if(offer!=null && offer.notes.isNotBlank()) Detail(offer.notes)
                entry("重新检查",R.drawable.ic_refresh_cw,first=!updater.offered() || state==AppUpdates.State.CHECKING) {
                    updater.check(true)
                }
                DividerLine()
                entry("自动检查",R.drawable.ic_activity,tick=updater.automatic()){
                    updater.setAutomatic(!updater.automatic())
                }
                Detail("打开应用时在非计费网络检查，每天最多一次。下载和安装均由你确认。")
            }
            Page.LICENSE -> {
                val notices = remember {
                    val files = mutableListOf("LICENSE-VSTV.txt","NOTICE.txt","LICENSE-2.0.txt")
                    if(runCatching { a.assets.list("")?.contains("NOTICE-FFMPEG.txt") == true }.getOrDefault(false))
                        files.add("NOTICE-FFMPEG.txt")
                    files.flatMap { file ->
                        runCatching { a.assets.open(file).bufferedReader().use { it.readText() }.split("\n\n") }
                            .getOrDefault(listOf("无法读取 "+file))
                    }
                }
                notices.forEach { text -> Detail(text, Modifier.focusable()) }
            }
            else -> Unit
        }
    }
}

@Composable
internal fun ChannelSearch(session: PanelSession, route: Route, revision: Int) {
    val requester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val active = route === session.current
    LaunchedEffect(active) { if(active){withFrameNanos { };requester.requestFocus()} }
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(Frost)
        .heightIn(min=48.dp).padding(horizontal=12.dp),verticalAlignment=Alignment.CenterVertically) {
        Glyph(R.drawable.ic_search,Muted,19)
        BasicTextField(value = route.search, onValueChange = { route.search=it.take(80) },
            singleLine=true, textStyle = TextStyle(color = Pearl,fontSize=16.sp),
            cursorBrush=SolidColor(Accent),
            modifier=Modifier.weight(1f).padding(horizontal=8.dp).focusRequester(requester)
                .semantics {contentDescription="频道名或分组"},
            keyboardOptions=KeyboardOptions(imeAction=ImeAction.Search),
            keyboardActions=KeyboardActions(onSearch={keyboard?.hide()}),
            decorationBox={ field ->
                Box { if(route.search.isEmpty())OneLine("频道名或分组",Muted,15);field() }
            })
        if(route.search.isNotEmpty()) RoundAction(R.drawable.ic_x,"清除",glass=false){route.search=""}
    }
    Spacer(Modifier.height(8.dp))
    val matches=remember(route.search,revision){
        val visible=session.channels
        val typed=route.search.trim()
        val number=typed.takeIf {it.length in 1..4&&it.all {d->d in '0'..'9'}}?.toIntOrNull()
        val exact=number?.let { StationNumbers.find(visible,it) }
        val byName=ChannelGuide.filter(session.a,visible,"",typed,false)
        if(exact==null) byName else listOf(exact)+byName.filterNot {it.id==exact.id}
    }
    if(matches.isEmpty())Detail("没有匹配的频道，试试台号或分组名。")
    else key(route.search) { LeanbackClassicPanelIptvList(session,route,matches,false,revision,nameScope=session.channels) }
}
