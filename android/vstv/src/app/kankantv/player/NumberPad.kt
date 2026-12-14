package app.kankantv.player

import android.view.KeyEvent
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

private const val ERASE = "退格"
private const val PLAY = "播放"
private val keys = listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", ERASE, "0", PLAY)

private fun enterDigit(session: PanelSession, route: Route, digit: String) {
    // Match the player's four-digit TV entry, but never tune on a timer.
    if (route.digits.length >= 4) {
        session.a.toast("台号最多 4 位，请先退格或清空")
        return
    }
    route.digits = if (route.digits == "0") digit else route.digits + digit
}

private fun confirmDial(session: PanelSession, route: Route) {
    if (session.current !== route) return
    val number = route.digits.toIntOrNull()
    if (number == null || number !in 1..session.channels.size) {
        session.a.toast("请输入有效台号")
        return
    }
    if (!session.dial(number) && session.current === route) {
        route.digits = ""
        session.a.toast("频道列表已更新，请重新输入台号")
    }
}

/** Handle physical digits here before the player's immediate channel shortcuts. */
internal fun handleNumberPadKey(session: PanelSession, event: KeyEvent): Boolean {
    val route = session.current
    if (route.page != Page.DIAL) return false
    val down = event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0 && !event.isCanceled
    val key=event.keyCode
    if(down){
        if(key in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 || key in KeyEvent.KEYCODE_NUMPAD_0..KeyEvent.KEYCODE_NUMPAD_9)
            route.hardwareDigits=true
        if(key==KeyEvent.KEYCODE_DPAD_LEFT||key==KeyEvent.KEYCODE_DPAD_RIGHT||
            key==KeyEvent.KEYCODE_DPAD_UP||key==KeyEvent.KEYCODE_DPAD_DOWN)
            route.hardwareDigits=false
    }
    if(route.hardwareDigits&&(key==KeyEvent.KEYCODE_ENTER||key==KeyEvent.KEYCODE_DPAD_CENTER)){
        if(event.action==KeyEvent.ACTION_UP&&!event.isCanceled)confirmDial(session,route)
        return true
    }
    when (key) {
        in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 ->
            if (down) enterDigit(session, route, (key - KeyEvent.KEYCODE_0).toString())
        in KeyEvent.KEYCODE_NUMPAD_0..KeyEvent.KEYCODE_NUMPAD_9 ->
            if (down) enterDigit(session, route, (key - KeyEvent.KEYCODE_NUMPAD_0).toString())
        KeyEvent.KEYCODE_DEL, KeyEvent.KEYCODE_FORWARD_DEL ->
            if (down) route.digits = route.digits.dropLast(1)
        KeyEvent.KEYCODE_CLEAR -> if (down) route.digits = ""
        KeyEvent.KEYCODE_NUMPAD_ENTER ->
            if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) confirmDial(session, route)
        // Center and Enter activate the currently focused button.
        else -> return false
    }
    return true
}

@Composable
internal fun NumberPad(session: PanelSession, route: Route, revision: Int) {
    val channels = remember(session, revision) { session.channels }
    val active = session.current === route
    val large = session.simple
    if (channels.isEmpty()) {
        Column(Modifier.fillMaxWidth().panelScroll(route.scroll)) {
            Detail("当前没有可选频道")
            PanelRow("查看频道", R.drawable.ic_list_video, chevron = false, autoFocus = session.tv && active) {
                if (session.current === route) session.push(Page.CHANNELS)
            }
        }
        return
    }

    val digits = route.digits
    val number = digits.toIntOrNull() ?: 0
    val station = channels.getOrNull(number - 1)?.takeIf { session.numberFor(it) == number }
    val ready = station != null
    val range = "可选 1 至 " + channels.size + " 台"
    val preview = when {
        digits.isEmpty() -> range
        station == null -> "无此台号，" + range
        else -> station.name
    }
    val first = remember(route) { route.focus.ifEmpty { "1" } }
    val title = when {
        digits.isEmpty() -> "请输入台号"
        LocalDensity.current.fontScale > 1.3f -> digits
        else -> "第 " + digits + " 台"
    }

    Column(Modifier.fillMaxSize()) {
        // Keep the preview visible when large text or a short screen makes the keys scroll.
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp).heightIn(min = if (large) 64.dp else 50.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }) {
                OneLine(title, size = if (large) 25 else 21, bold = true)
                OneLine(preview, color = when {
                    ready -> Accent
                    digits.isEmpty() -> Muted
                    else -> Air
                }, size = if (large) 19 else 16, bold = ready)
            }
            SurfaceButton(onClick = { route.hardwareDigits=false;route.digits = "" }, modifier = Modifier.sizeIn(minWidth = 58.dp, minHeight = 48.dp),
                caption = "清空台号", disabled = digits.isEmpty(), onFocus = { route.focus = "清空" }) { fg, light ->
                OneLine("清空", if (light || digits.isEmpty()) fg else Accent, if (large) 18 else 16)
            }
        }
        BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
            val gap = when {
                maxHeight < 248.dp -> 2.dp
                maxHeight < 290.dp -> 6.dp
                else -> 10.dp
            }
            val short = maxHeight < 248.dp
            val height = ((maxHeight - gap * 4) / 4).coerceIn(if (large&&!short) 56.dp else 48.dp, 86.dp)
            val showPlayIcon = maxWidth >= 264.dp && LocalDensity.current.fontScale <= 1.2f
            Column(Modifier.fillMaxWidth().panelScroll(route.scroll).padding(top = gap),
                verticalArrangement = Arrangement.spacedBy(gap)) {
                repeat(4) { row ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(gap)) {
                        repeat(3) { column ->
                            val key = keys[row * 3 + column]
                            val play = key == PLAY
                            val erase = key == ERASE
                            SurfaceButton(
                                onClick = {
                                    route.hardwareDigits=false
                                    if (session.current === route) when (key) {
                                        PLAY -> confirmDial(session, route)
                                        ERASE -> route.digits = route.digits.dropLast(1)
                                        else -> enterDigit(session, route, key)
                                    }
                                },
                                modifier = Modifier.weight(1f).heightIn(min = height),
                                glass = true, bright = play && ready && !session.tv,
                                disabled = play && !ready,
                                autoFocus = active && session.tv && key == first,
                                onFocus = { route.focus = key },
                                onLongClick = if (erase) ({ route.digits = "" }) else null,
                                longLabel = if (erase) "清空台号" else null,
                            ) { fg, light ->
                                val tint = if (play && ready && !light) Accent else fg
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    if (play && showPlayIcon) {
                                        Glyph(R.drawable.ic_play, tint, 17)
                                        Spacer(Modifier.width(4.dp))
                                    }
                                    val size = if (play || erase) {
                                        if (large) 19 else 17
                                    } else if (large&&!short) 32 else 25
                                    OneLine(key, tint, size, bold = true)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
