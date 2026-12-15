package app.kankantv.player

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

private fun provinceName(code: String) = Lists.names[Lists.index(Lists.codes, code)]
private fun carrierName(id: String) = Lists.carrierNames[Lists.index(Lists.carriers, id)]

@Composable
internal fun RegionPanel(session: PanelSession, route: Route, revision: Int) {
    val a = session.a
    val region = Node.region(a)
    val carrier = Node.carrier(a)
    val automatic = Regional.auto(a)
    val focus = remember(route) { route.focus }
    // A recycled LazyColumn item must not steal focus when scrolling back past it.
    val entering = remember(route) { mutableStateOf(true) }
    val active = session.current === route

    @Composable
    fun entry(label: String, glyph: Int, note: String = "", next: Boolean = false,
              checked: Boolean? = null, selected: Boolean = false, first: Boolean = false,
              action: () -> Unit) {
        PanelRow(label, glyph, subtitle = note, chevron = next, checked = checked,
            active = selected,
            autoFocus = session.tv && active && entering.value && (if (focus.isEmpty()) first else label == focus),
            onFocus = { entering.value = false; route.focus = label }) {
            if (session.current === route) {
                route.focus = label
                action()
            }
        }
    }

    when (route.page) {
        Page.REGION -> Column(Modifier.fillMaxWidth().panelScroll(route.scroll)) {
            val online = AppConfig.service(a).isNotEmpty()
            // A background playlist refresh must never lock out a new region choice.
            if (online) entry("自动识别", R.drawable.ic_antenna, checked = automatic, first = true) {
                if (automatic) a.chooseArea(Node.region(a), Node.carrier(a))
                else if (!Terms.online(a) && !AppConfig.autoRegion(a)) { session.close(); Terms.show(a) }
                else {
                    if (!Terms.online(a)) Terms.enableRegion(a)
                    a.detectArea()
                }
            }
            if (online) DividerLine()
            val link = if (automatic) Node.wifi(a) else null
            val pending = automatic && !Regional.active(a, link)
            val resolving = automatic && a.areaResolving
            val unknown = when {
                !automatic -> "未选择"
                resolving -> "识别中"
                link == null -> "待识别"
                else -> "未识别"
            }
            entry("省份", R.drawable.ic_antenna, if (pending || region == "00") unknown else provinceName(region),
                next = true, first = !online) { session.push(Page.PROVINCE) }
            entry("运营商", R.drawable.ic_signal, if (pending || carrier == "unknown") unknown else carrierName(carrier),
                next = true) {
                if (region == "00" || pending) session.push(Page.PROVINCE) else session.push(Page.CARRIER, region)
            }
            when {
                resolving -> Detail(if (pending) "正在识别地区…" else "正在核对地区…")
                automatic && link == null -> Detail(when {
                    Node.vpn(a) -> "已连接 VPN，暂停自动识别"
                    session.tv -> "连接 Wi-Fi 或网线后自动识别"
                    else -> "连接 Wi-Fi 后自动识别"
                })
                automatic && (pending || region == "00" || carrier == "unknown") ->
                    Detail("未能识别，可手动选择省份和运营商")
                !Regional.supported(region, carrier) -> Detail("可收看全国频道")
                else -> Unit
            }
        }

        Page.PROVINCE -> {
            // Re-enter at the last browsed province, even before a carrier is committed.
            val codes = remember { Lists.codes.filterNot { it == "00" } }
            val target = remember(route) {
                codes.firstOrNull { provinceName(it) == focus }
                    ?: region.takeIf { it in codes } ?: codes.first()
            }
            val list = rememberLazyListState((codes.indexOf(target) - 1).coerceAtLeast(0))
            LazyColumn(Modifier.fillMaxSize().listThumb(list), state = list, contentPadding = PaddingValues(vertical = 3.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp)) {
                items(codes, key = { it }) { code ->
                    entry(provinceName(code), R.drawable.ic_antenna, next = true, selected = region == code,
                        first = code == target) { session.push(Page.CARRIER, code) }
                }
            }
        }

        Page.CARRIER -> Column(Modifier.fillMaxWidth().panelScroll(route.scroll)) {
            val code = route.reference
            val ids = remember { listOf("mobile", "telecom", "unicom", "other") }
            val current = carrier.takeIf { code == region && it in ids }
            Detail(provinceName(code))
            ids.forEach { id ->
                entry(carrierName(id), R.drawable.ic_signal, selected = current == id,
                    first = id == (current ?: ids.first())) {
                    if (a.chooseArea(code, id)) session.push(Page.REGION)
                }
            }
        }

        else -> Unit
    }
}
