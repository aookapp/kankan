package app.kankantv.player

import android.view.KeyEvent
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal val LocalEasy = compositionLocalOf { false }
internal val Pearl = Color(PlayerStyle.PEARL)
internal val Ink = Color(PlayerStyle.INK)
internal val Muted = Color(PlayerStyle.MUTED)
internal val Accent = Color(PlayerStyle.ACCENT)
internal val Air = Color(PlayerStyle.HEART)
internal val Frost = Color.White.copy(alpha = .09f)
internal val Mist = Brush.linearGradient(listOf(
    Color(0xF6323544), Color(0xF0262834), Color(0xF1171821),
))
internal val Rim = Brush.verticalGradient(listOf(Color(0x48FFFFFF), Color(0x0EFFFFFF), Color(0x21FFFFFF)))

// Draw in the list gutter. The thumb does not take focus or change the row widths.
private fun DrawScope.scrollThumb(visible: Float, progress: Float) {
    val gutter = 3.dp.toPx()
    val track = size.height - 2 * gutter
    if (track < 28.dp.toPx() || visible <= 0f || visible >= 1f) return
    val height = (track * visible).coerceAtLeast(22.dp.toPx())
    val top = gutter + (track - height) * progress.coerceIn(0f,1f)
    val x = size.width - 1.5.dp.toPx()
    drawLine(Pearl.copy(alpha=.42f), Offset(x,top), Offset(x,top+height), 2.dp.toPx(),StrokeCap.Round)
}

internal fun Modifier.panelScroll(scroll: ScrollState) = drawWithContent {
    drawContent()
    val limit = scroll.maxValue
    if (limit in 1 until Int.MAX_VALUE)
        scrollThumb(size.height / (size.height + limit), scroll.value.toFloat() / limit)
}.verticalScroll(scroll)

internal fun Modifier.listThumb(state: LazyListState) = drawWithContent {
    drawContent()
    val info = state.layoutInfo
    val visible = info.visibleItemsInfo
    if ((state.canScrollBackward || state.canScrollForward) && visible.isNotEmpty()) {
        val average = (visible.last().offset + visible.last().size - visible.first().offset).toFloat() / visible.size
        val pixels = average * info.totalItemsCount
        val shift = average * state.firstVisibleItemIndex + state.firstVisibleItemScrollOffset
        if (pixels > size.height) scrollThumb(size.height / pixels, when {
            !state.canScrollBackward -> 0f
            !state.canScrollForward -> 1f
            else -> shift / (pixels - size.height)
        })
    }
}

@Composable
internal fun Glyph(res: Int, tint: Color = Pearl, size: Int = 21, description: String? = null) {
    Icon(painterResource(res), description, Modifier.size(size.dp), tint)
}

@Composable
internal fun OneLine(value: String, color: Color = Pearl, size: Int = 16, bold: Boolean = false,
                     modifier: Modifier = Modifier) {
    Text(value, modifier, color = color, fontSize = size.sp, lineHeight = (size + 5).sp,
        fontWeight = if (bold) FontWeight.SemiBold else FontWeight.Normal,
        overflow = TextOverflow.Ellipsis, maxLines = 1)
}

@Composable
internal fun Detail(value: String, modifier: Modifier = Modifier) {
    val easy=LocalEasy.current
    Text(value, modifier.padding(horizontal = 12.dp, vertical = 8.dp), color = if(easy)Pearl else Muted,
        fontSize = (if(easy)18 else 14).sp, lineHeight = (if(easy)26 else 21).sp)
}

@Composable
internal fun DividerLine() {
    Box(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)
        .height(1.dp).background(Color.White.copy(alpha = .12f)))
}

// Share TV focus, touch feedback, long press and selection semantics across all levels.
@OptIn(ExperimentalFoundationApi::class, androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
internal fun SurfaceButton(
    onClick: () -> Unit, modifier: Modifier = Modifier,
    caption: String? = null, active: Boolean = false, bright: Boolean = false,
    glass: Boolean = false, circle: Boolean = false, disabled: Boolean = false, role: Role = Role.Button,
    autoFocus: Boolean = false, onLongClick: (() -> Unit)? = null, longLabel: String? = null,
    onFocus: () -> Unit = {}, right: (() -> Unit)? = null, left: (() -> Unit)? = null,
    content: @Composable (Color, Boolean) -> Unit,
) {
    val requester = remember { FocusRequester() }
    var focused by remember { mutableStateOf(false) }
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val highlighted = !disabled && (focused || bright)
    val background = when {
        highlighted -> if (pressed) Color(PlayerStyle.PRESSED) else Pearl
        pressed -> Color(0x46FFFFFF)
        active -> Color(0x29FFFFFF)
        glass -> Frost
        else -> Color.Transparent
    }
    val fill = background
    val shape = if (circle) CircleShape else RoundedCornerShape(24.dp)
    val tint = if (disabled) Color(0xFF9294A2) else if (highlighted) Ink else Pearl
    val held = remember { booleanArrayOf(false) }
    Box(
        modifier
            .clip(shape).background(fill)
            .semantics(mergeDescendants = true) {
                if (caption != null) contentDescription = caption
                if (active) selected = true
            }
            .focusRequester(requester)
            .onFocusChanged {
                focused = it.isFocused
                if (it.isFocused) onFocus()
            }
            .onPreviewKeyEvent { input ->
                val event = input.nativeKeyEvent
                val move = when (event.keyCode) {
                    KeyEvent.KEYCODE_DPAD_LEFT -> left
                    KeyEvent.KEYCODE_DPAD_RIGHT -> right
                    else -> null
                }
                if (move != null) {
                    if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) move()
                    true
                } else if (!disabled && (event.keyCode == KeyEvent.KEYCODE_DPAD_CENTER ||
                            event.keyCode == KeyEvent.KEYCODE_ENTER || event.keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER)) {
                    if (event.action == KeyEvent.ACTION_DOWN) {
                        if (event.repeatCount == 0) held[0] = true
                        if (event.repeatCount == 1 && held[0] && onLongClick != null) {
                            held[0] = false
                            onLongClick()
                        }
                    } else if (event.action == KeyEvent.ACTION_UP && held[0]) {
                        held[0] = false
                        if (!event.isCanceled) onClick()
                    }
                    true
                } else false
            }
            .combinedClickable(interactionSource = source, indication = null, enabled = !disabled,
                role = role, onLongClick = onLongClick, onLongClickLabel = longLabel, onClick = onClick),
        contentAlignment = Alignment.Center
    ) { content(tint, highlighted) }
    val mode = androidx.compose.ui.platform.LocalInputModeManager.current
    LaunchedEffect(autoFocus) {
        if (autoFocus && !disabled) {
            mode.requestInputMode(androidx.compose.ui.input.InputMode.Keyboard)
            requester.requestFocus()
        }
    }
}

@Composable
internal fun RoundAction(icon: Int, title: String, modifier: Modifier = Modifier,
                         glass: Boolean = true, tint: Color = Pearl, onClick: () -> Unit) {
    SurfaceButton(onClick, modifier.size(PlayerStyle.TARGET.dp), caption = title, glass = glass, circle = true) { fg, light ->
        Glyph(icon, if (light) fg else tint, 21)
    }
}

@Composable
internal fun PanelRow(
    name: String, icon: Int, modifier: Modifier = Modifier,
    subtitle: String = "", detail: String = "", chevron: Boolean = true,
    checked: Boolean? = null, active: Boolean = false, autoFocus: Boolean = false,
    disabled: Boolean = false, onFocus: () -> Unit = {}, onClick: () -> Unit,
) {
    val easy=LocalEasy.current
    SurfaceButton(onClick, modifier.fillMaxWidth().heightIn(min = if(easy)66.dp else 50.dp).semantics {
        if (checked != null) {
            toggleableState = ToggleableState(checked)
            stateDescription = if (checked) "已开启" else "已关闭"
        }
    }, role=if(checked==null)Role.Button else Role.Switch,active = active, autoFocus = autoFocus, onFocus = onFocus, disabled = disabled,
        right = if (chevron && !disabled) onClick else null) { fg, light ->
        val secondary = if (light) Color(0xFF575962) else Muted
        Row(Modifier.fillMaxWidth().padding(start = 10.dp, end = 13.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(if(easy)37.dp else 31.dp).clip(CircleShape).background(if (light) Ink.copy(.08f) else Frost),
                contentAlignment = Alignment.Center) { Glyph(icon, fg, if(easy)22 else 18) }
            Spacer(Modifier.width(11.dp))
            Column(Modifier.weight(1f)) {
                Text(name, color = fg, fontSize = (if(easy)21 else 16).sp, lineHeight = (if(easy)28 else 21).sp,
                    fontWeight = if(easy)FontWeight.SemiBold else FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (subtitle.isNotBlank()) Text(subtitle, color=if(easy&&!light)Pearl else secondary,
                    fontSize=(if(easy)16 else 13).sp,lineHeight=(if(easy)22 else 18).sp,
                    maxLines=2,overflow=TextOverflow.Ellipsis)
                if(detail.isNotEmpty() && (easy || LocalDensity.current.fontScale>1.3f))
                    OneLine(detail,secondary,if(easy)16 else 14)
            }
            if (detail.isNotEmpty() && !easy && LocalDensity.current.fontScale <= 1.3f)
                OneLine(detail, secondary, 13, modifier = Modifier.widthIn(max = 90.dp).padding(start = 6.dp))
            if (checked != null) {
                Box(Modifier.padding(start = 6.dp).size(38.dp, 23.dp).clip(CircleShape)
                    .background(if (checked) Color(PlayerStyle.ON) else Color(PlayerStyle.OFF)).padding(3.dp),
                    contentAlignment = if (checked) Alignment.CenterEnd else Alignment.CenterStart) {
                    Box(Modifier.size(17.dp).background(Pearl, CircleShape))
                }
            } else if (active) Glyph(R.drawable.ic_check, if (light) Ink else Accent, 19)
            else if (chevron) Glyph(R.drawable.ic_chevron_right, secondary, 17)
        }
    }
}
