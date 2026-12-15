package app.kankantv.player

import android.app.Dialog
import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewTreeObserver
import android.view.Window
import android.view.WindowManager
import androidx.activity.ComponentDialog
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.kankantv.player.ChannelGuide.Channel
import com.vesaa.mytv.ui.screens.leanback.classicpanel.LeanbackClassicPanelScreen
import com.vesaa.mytv.ui.screens.leanback.classicpanel.components.LeanbackClassicPanelEpgList
import com.vesaa.mytv.ui.theme.LeanbackTheme

internal enum class Page(val label: String) {
    FAMILY("帮爸妈设置"), FAMILY_REVIEW("确认设置"), FAMILY_ASPECT("全局画面比例"),
    ICONS("应用图标"), DIAL("数字选台"), DIRECTION("换台方向"), BOOT("开机自动播放"), STATION("频道操作"), HIDDEN("已屏蔽频道"),
    PICTURE("画面与声音"), ASPECT("画面比例"), QUALITY("清晰度"), DECODER("视频解码"), CAPTIONS("字幕"), LINE_TIMEOUT("换线超时"),
    PERSONAL("我的频道"), FEED("管理链接"), MORE("更多设置"), REGION("地区"), PROVINCE("选择省份"), CARRIER("选择运营商"),
    MENU("菜单"), CHANNELS("直播频道"), SEARCH("搜索频道"), LINES("播放线路"),
    GUIDE("节目单"), SETTINGS("设置"), SOURCE("频道范围"), CHECKS("网络检测"),
    ABOUT("关于"), UPDATE("软件更新"), LICENSE("开源许可"), GROUP("收藏分组")
}

internal class Route(val page: Page, val depth: Int, val reference: String = "") {
    var focus = ""
    var group by mutableStateOf<String?>(null)
    var station by mutableStateOf("")
    var followStation by mutableStateOf("")
    var search by mutableStateOf("")
    var digits by mutableStateOf("")
    var hardwareDigits = false
    val scroll = ScrollState(0)
}

/** One window and one stack. Playback remains owned by the activity. */
internal class PanelSession(val a: LiveActivity, private val host: ComponentDialog, start: Int) {
    val appName = LauncherIcon.appName(a)
    fun title(page: Page) = when(page) {
        Page.MENU -> appName
        Page.ABOUT -> "关于$appName"
        else -> page.label
    }
    val portrait = !a.wide
    val tv = a.tv
    val stack = mutableStateListOf(Route(when(start) {
        LiveActivity.DIAL -> Page.DIAL
        LiveActivity.PICTURE -> Page.PICTURE
        LiveActivity.SETTINGS -> Page.SETTINGS
        LiveActivity.PERSONAL -> Page.PERSONAL
        LiveActivity.CHANNELS -> Page.CHANNELS
        LiveActivity.LINES -> Page.LINES
        LiveActivity.GUIDE -> Page.GUIDE
        LiveActivity.SEARCH -> Page.SEARCH
        else -> Page.MENU
    }, 0))
    val current get() = stack.last()
    var version by mutableIntStateOf(0)
    val subscriptions = AppConfig.subscriptions(a)
    val guideOnline = AppConfig.onlineGuide(a)
    val directory = AppConfig.directory(a)
    val channels get() = a.shown.toList()
    fun numberFor(ch: Channel): Int = a.stationNumber(ch)
    fun dial(number: Int): Boolean {
        if(!host.isShowing || !a.canView())return false
        val target=StationNumbers.find(a.shown,number) ?: return false
        // Dismissing the menu can publish an updated list. Resolve the selected ID again.
        close()
        val current=StationNumbers.find(a.shown,number)?.takeIf {
            it.matchesId(target.id) || target.matchesId(it.id)
        }
        if(current==null){a.toast("频道已更新，请重新选台");return false}
        if(!a.stillPlaying(current))a.choose(current)
        return true
    }
    fun importPlaylist() { close(); a.importPlaylist() }
    fun addPersonal(subscription: Boolean) { close(); a.personal.edit(null,subscription) }
    val station get() = a.channel
    enum class StationState(val label: String, val icon: Int) {
        OTHER("", 0),
        SELECTED("当前频道", R.drawable.ic_check),
        PLAYING("正在播放", R.drawable.ic_audio_lines),
        PAUSED("已暂停", R.drawable.ic_pause),
        BUFFERING("缓冲中", R.drawable.ic_hourglass),
        FAILED("播放失败", R.drawable.ic_circle_alert),
        WAITING("等待网络", R.drawable.ic_wifi_off),
        ENDED("播放已结束", R.drawable.ic_play)
    }

    fun stationState(ch: Channel): StationState {
        val active = a.channel ?: return StationState.OTHER
        if (!ch.matchesId(active.id)) return StationState.OTHER
        return when {
            a.paused -> StationState.PAUSED
            a.waiting -> StationState.WAITING
            a.failed && a.message == LiveEngine.FINISHED -> StationState.ENDED
            a.failed -> StationState.FAILED
            a.buffering || a.recovery.waiting() -> StationState.BUFFERING
            a.foreground && a.session != null && a.rendering -> StationState.PLAYING
            else -> StationState.SELECTED
        }
    }

    private fun needsTune(ch: Channel): Boolean {
        val state = stationState(ch)
        if (state != StationState.PLAYING && state != StationState.BUFFERING) return true
        // A refreshed catalogue can contain a new object for the same playing URL.
        // If the URL was filtered out, the next explicit selection uses its replacement.
        val source = a.channel?.sources?.getOrNull(a.line) ?: return false
        return ch.sources.none { it.id == source.id }
    }

    val guide get() = a.guide
    val logos get() = a.logos
    val isUpdating get() = a.fetching
    val simple get() = a.simple
    fun close() { if (host.isShowing) a.dismissPanel() }
    fun back() {
        if (stack.size == 1) close()
        else stack.removeAt(stack.lastIndex)
    }
    // Key events and the system callback are alternative delivery paths. Only an
    // explicit Back request on the empty TV list may undo hiding the last station.
    fun backFromSystem() {
        if (!host.isShowing || a.chooser !== host) return
        if (tv && current.page == Page.CHANNELS && a.shown.isEmpty() && a.undoHide()) return
        back()
    }
    fun push(page: Page, reference: String = "") {
        if (current.page == page) return
        val index = stack.indexOfLast { it.page == page }
        if (index >= 0) {
            while (stack.lastIndex > index) stack.removeAt(stack.lastIndex)
        } else stack.add(Route(page,stack.size,reference))
    }
    fun menuKey() { if(current.page == Page.MENU) close() else push(Page.MENU) }
    fun actions(ch: Channel) { current.station=ch.id;push(Page.STATION,ch.id) }
    fun favorite(ch: Channel) = ChannelGuide.favorite(a,ch)
    fun toggle(ch: Channel) {
        a.favorite(ch)
        a.toast(if (favorite(ch)) "已收藏 " + ch.name else "已取消收藏 " + ch.name)
    }
    fun tune(ch: Channel) {
        if (!host.isShowing || !a.foreground || !a.shown.contains(ch)) return
        // A row changes the picture in place. Keep the search, group and scroll position.
        if (needsTune(ch)) a.choose(ch)
    }
    fun handleTuneKey(event: KeyEvent): Boolean {
        val page = current.page
        val browsing = page == Page.CHANNELS || page == Page.SEARCH || page == Page.LINES || page == Page.MENU
        val before = station?.id
        if (!a.handleTuneKey(event, page != Page.SEARCH, browsing)) return false
        // Follow hardware channel keys only. Touch and D-pad selection already own their focus.
        val next = station
        if (host.isShowing && page == Page.CHANNELS && next != null && next.id != before) {
            if (current.group != "" || !favorite(next)) current.group = next.group
            current.station = next.id
            current.focus = "channels"
            current.followStation = next.id
        }
        return true
    }
    fun slots(channel: Channel?) = if (channel == null) emptyList() else
        a.guide?.let { it.programmes(channel.guideName(it)) }.orEmpty()
    fun refreshGuide() = a.readGuide(true)
    fun showGuide(ch: Channel?) { push(Page.GUIDE,ch?.id.orEmpty()) }
}

object VsPanel {
    @JvmStatic fun show(a: LiveActivity, start: Int): Dialog = Sheet(a,start).apply { show() }

    @Suppress("DEPRECATION")
    internal class Sheet(val owner: LiveActivity, start: Int) :
        ComponentDialog(owner,android.R.style.Theme_Material_NoActionBar_Fullscreen), LiveActivity.PanelObserver {
        val state = PanelSession(owner,this,start)
        init {
            requestWindowFeature(Window.FEATURE_NO_TITLE)
            window?.apply {
                setBackgroundDrawable(ColorDrawable(android.graphics.Color.TRANSPARENT))
                setDimAmount(0f)
                setWindowAnimations(R.style.SidebarMotion)
                setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
                PlaybackWindow.prepare(this)
            }
            setContentView(ComposeView(context).apply {
                setContent { LeanbackTheme { Shell(state) } }
            })
        }
        override fun onStart() {
            super.onStart()
            window?.apply {
                setLayout(MATCH_PARENT,MATCH_PARENT)
                PlaybackWindow.hide(this)
            }
        }
        override fun onWindowFocusChanged(hasFocus: Boolean) {
            super.onWindowFocusChanged(hasFocus)
            if(hasFocus) PlaybackWindow.hide(window)
        }
        override fun refresh(){state.version++}
        override fun showingRegion() = when (state.current.page) {
            Page.MORE -> Regional.migu(state.a)
            Page.REGION, Page.PROVINCE, Page.CARRIER -> true
            else -> false
        }
        override fun dispatchKeyEvent(event: KeyEvent): Boolean {
            if(event.keyCode==KeyEvent.KEYCODE_PAGE_UP||event.keyCode==KeyEvent.KEYCODE_PAGE_DOWN){
                val move=if(event.keyCode==KeyEvent.KEYCODE_PAGE_UP)KeyEvent.KEYCODE_DPAD_UP else KeyEvent.KEYCODE_DPAD_DOWN
                val direction=KeyEvent(event.downTime,event.eventTime,event.action,move,event.repeatCount)
                handleNumberPadKey(state,direction)
                super.dispatchKeyEvent(direction)
                return true
            }
            if(handleNumberPadKey(state,event))return true
            if (state.handleTuneKey(event)) return true
            val key = event.keyCode
            val up = event.action == KeyEvent.ACTION_UP
            if (key == KeyEvent.KEYCODE_BACK && state.current.page != Page.SEARCH) {
                if (up && !event.isCanceled) state.backFromSystem()
                return true
            }
            if (key == KeyEvent.KEYCODE_MENU || key == KeyEvent.KEYCODE_SETTINGS) {
                if (up && !event.isCanceled) {
                    if (key == KeyEvent.KEYCODE_SETTINGS) state.push(Page.SETTINGS) else state.menuKey()
                }
                return true
            }
            if (key == KeyEvent.KEYCODE_DPAD_CENTER || key == KeyEvent.KEYCODE_ENTER) {
                if (!up && event.repeatCount == 0) owner.longConfirm = false
                if (owner.longConfirm) {
                    if (up) owner.longConfirm = false
                    return true
                }
            }
            if (key == KeyEvent.KEYCODE_DPAD_LEFT && state.current.page != Page.CHANNELS &&
                state.current.page != Page.SEARCH && state.current.page != Page.MENU &&
                state.current.page != Page.DIAL && state.current.page != Page.ICONS) {
                if (!up && event.repeatCount == 0) state.back()
                return true
            }
            return super.dispatchKeyEvent(event)
        }
    }
}

@Composable
private fun Shell(state: PanelSession) {
    val revision = state.version
    CompositionLocalProvider(LocalEasy provides state.simple) {
        PanelBody(state,revision)
    }
}

// API 23–29 can retain an obsolete IME inset on a fullscreen dialog. Use
// only the portion of this view that is still hidden after any system resize.
internal object SearchKeyboard {
    @JvmStatic fun overlap(viewTop: Int, height: Int, visibleBottom: Int, minimum: Int): Int {
        if(height <= 0 || visibleBottom <= viewTop) return 0
        val obscured = viewTop + height - visibleBottom
        return if (obscured >= minimum) obscured else 0
    }
}

@Composable
private fun Modifier.searchKeyboardPadding(): Modifier {
    if (Build.VERSION.SDK_INT >= 30) return imePadding()
    val host = LocalView.current
    val density = LocalDensity.current
    val minimum = with(density) { 96.dp.roundToPx() }
    var bottom by remember(host) { mutableIntStateOf(0) }
    DisposableEffect(host,minimum) {
        val frame = Rect()
        val location = IntArray(2)
        val listener = ViewTreeObserver.OnGlobalLayoutListener {
            host.getWindowVisibleDisplayFrame(frame)
            host.getLocationOnScreen(location)
            bottom = SearchKeyboard.overlap(location[1],host.height,frame.bottom,minimum)
        }
        val observer = host.viewTreeObserver
        observer.addOnGlobalLayoutListener(listener)
        listener.onGlobalLayout()
        onDispose {
            if (observer.isAlive) observer.removeOnGlobalLayoutListener(listener)
        }
    }
    return padding(bottom = with(density) { bottom.toDp() })
}

@Composable
private fun PanelBody(state: PanelSession,revision: Int) {
    val a = state.a
    val route = state.current
    val previousDepth = remember { intArrayOf(route.depth) }
    val portrait = state.portrait
    BackHandler { state.backFromSystem() }
    Box(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize().background(if (portrait) Color.Transparent else Color.Black.copy(.18f))
            .pointerInput(Unit) { detectTapGestures(onTap = { state.close() }) })
        // A transient status or navigation bar overlays the view. Only the cutout
        // and an actual search keyboard change the usable panel area.
        val safe = Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.displayCutout)
        Column(if (route.page == Page.SEARCH) safe.searchKeyboardPadding() else safe) {
            if (portrait) {
                Spacer(Modifier.fillMaxWidth().height(with(LocalDensity.current) { a.player.previewHeight().toDp() })
                    .pointerInput(Unit) { detectTapGestures(onTap = { state.close() }) })
            }
            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()
                .padding(horizontal = if (portrait) 6.dp else 14.dp, vertical = if (portrait) 6.dp else 12.dp)) {
                // Leave a useful part of the picture visible even on short landscape phones.
                val sideLimit = if (state.tv) maxWidth else
                    (maxWidth * .54f).coerceAtLeast(if (state.simple) 338.dp else 304.dp).coerceAtMost(maxWidth)
                val width = when {
                    portrait -> maxWidth
                    route.page==Page.ICONS -> minOf(436.dp,maxWidth)
                    route.page==Page.DIAL -> minOf(if(state.simple) 420.dp else 340.dp,maxWidth)
                    state.simple && route.page!=Page.LICENSE -> minOf(448.dp,sideLimit)
                    route.page == Page.CHANNELS -> minOf(452.dp,sideLimit)
                    route.page == Page.SEARCH || route.page == Page.GUIDE -> minOf(392.dp,sideLimit)
                    route.page == Page.LICENSE -> minOf(528.dp,maxWidth)
                    else -> minOf(if (a.tv) 308.dp else 326.dp,sideLimit)
                }
                val edge = RoundedCornerShape(if (portrait) 26.dp else 30.dp)
                val compact = !state.tv && maxHeight < 430.dp
                Box(Modifier.width(width).fillMaxHeight()
                    .clip(edge).background(Mist).border(1.dp,Rim,edge)
                    .pointerInput(route) {
                        var distance = 0f
                        detectHorizontalDragGestures(onDragStart = { distance = 0f }, onDragEnd = {
                            if (distance < -76.dp.toPx()) state.back()
                        }) { _,dx -> distance += dx }
                    }
                ) {
                    // Only one level owns focus at any time, including during a fast Back.
                    key(route) {
                        val screen = route
                        val delta = remember { Animatable((screen.depth-previousDepth[0]).coerceIn(-1,1).toFloat()) }
                        LaunchedEffect(screen) {
                            previousDepth[0] = screen.depth
                            delta.animateTo(0f, tween(190, easing = LinearOutSlowInEasing))
                        }
                        Column(Modifier.fillMaxSize().graphicsLayer {
                            translationX = delta.value * 22.dp.toPx()
                            alpha = 1f - kotlin.math.abs(delta.value) * .25f
                        }.padding(horizontal = 10.dp, vertical = 9.dp)
                            .semantics { paneTitle = state.title(screen.page) }) {
                            PanelHeader(state, screen, revision, compact, width - 20.dp)
                            when(screen.page) {
                                Page.FAMILY, Page.FAMILY_REVIEW, Page.FAMILY_ASPECT -> FamilyPanel(state,screen,revision)
                                Page.ICONS -> IconPicker(state,screen,revision)
                                Page.DIAL -> NumberPad(state,screen,revision)
                                Page.CHANNELS -> LeanbackClassicPanelScreen(state, screen, revision)
                                Page.PICTURE, Page.ASPECT, Page.QUALITY, Page.DECODER, Page.CAPTIONS, Page.LINE_TIMEOUT ->
                                    PlaybackOptions(state,screen,revision)
                                Page.PERSONAL, Page.FEED -> PersonalOptions(state,screen,revision)
                                Page.HIDDEN -> HiddenOptions(state,screen,revision)
                                Page.REGION,Page.PROVINCE,Page.CARRIER -> RegionPanel(state,screen,revision)
                                Page.SEARCH -> ChannelSearch(state, screen, revision)
                                Page.GUIDE -> LeanbackClassicPanelEpgList(state,screen,revision)
                                else -> MenuContent(state,screen,revision,compact)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun StationArt(name: String) {
    if (StationLogos.filename(name) == null) return
    androidx.compose.ui.viewinterop.AndroidView(
        factory = { android.widget.ImageView(it).apply { scaleType = android.widget.ImageView.ScaleType.FIT_CENTER } },
        modifier = Modifier.padding(end = 7.dp).size(30.dp),
        update = { StationLogos.bind(it,name,true) },
    )
}
