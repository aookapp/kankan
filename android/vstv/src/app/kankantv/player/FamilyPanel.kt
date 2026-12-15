package app.kankantv.player

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

private const val RETURN = "回到看电视"
private const val SAVE = "记住现在的设置"
private const val RESTORE = "恢复家里设置"
private const val RESET = "恢复默认并刷新"

@Composable
internal fun ReturnToLiveRow(session: PanelSession, route: Route, autoFocus: Boolean) {
    val easy = session.simple
    val icon = remember(route) { LauncherIcon.current(session.a) }
    SurfaceButton(
        onClick = { if (session.current === route) session.close() },
        modifier = Modifier.fillMaxWidth().heightIn(min = if (easy) 66.dp else 52.dp),
        autoFocus = autoFocus, onFocus = { route.focus = RETURN },
    ) { tint, _ ->
        Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            IconArt(icon, Modifier.size(if (easy) 42.dp else 34.dp))
            Spacer(Modifier.width(12.dp))
            OneLine(RETURN, tint, if (easy) 21 else 17, true, Modifier.weight(1f))
        }
    }
}

private fun reviewText(action: String, model: FamilySettings, refresh: Boolean): String {
    val before = if (action == SAVE) model.saved else model.current
    val after = when (action) {
        SAVE -> model.current
        RESTORE -> model.saved ?: return "还没有可用的家里设置。"
        else -> FamilySettings.DEFAULTS
    }
    val lines = mutableListOf(when (action) {
        SAVE -> if (before == null) "记住这台设备的设置？" else "替换上次记住的设置？"
        RESTORE -> "改回家里记住的设置？"
        else -> "改回初始设置？"
    })
    fun change(label: String, old: String?, new: String) {
        if (old == null) lines.add("$label　$new")
        else if (old != new) lines.add("$label　$old → $new")
    }
    fun size(v: FamilySettings.Values) = if (v.simple) "大字" else "标准"
    fun up(v: FamilySettings.Values) = if (v.up) "加台" else "减台"
    change("字号", before?.let { size(it) }, size(after))
    change("上键", before?.let { up(it) }, up(after))
    change("横屏", before?.wide?.label, after.wide.label)
    change("竖屏", before?.portrait?.label, after.portrait.label)
    if (before == after) lines.add("当前设置无需调整。")
    if (action == RESET) lines.add(if (refresh) "保留家里设置，后台刷新内置频道。" else "保留家里设置，没有内置频道。")
    if (action != SAVE) lines.add("订阅、收藏、屏蔽、单台比例和授权都保留。")
    return lines.joinToString("\n")
}

// Update the stage only. Do not rebuild the playlist or start a new playback session.
private fun applyFamilyValues(a: LiveActivity, previous: FamilySettings.Values) {
    val value = FamilySettings.load(a).current
    a.simple = value.simple
    a.upIncreases = value.up
    if (previous.simple != value.simple) a.player.applyReadability()
    if (previous.wide != value.wide || previous.portrait != value.portrait) a.player.refreshPicture()
    a.render()
}

private fun refreshAfterReset(session: PanelSession) {
    val a = session.a
    when {
        !session.subscriptions -> a.toast("已恢复默认设置，个人频道已保留")
        !a.networkAvailable() -> a.toast("已恢复默认设置，离线保留原频道")
        else -> {
            a.toast("已恢复默认设置，正在刷新内置频道")
            a.areas.reopen()
            if (session.guideOnline) a.readGuide(true)
        }
    }
}

@Composable
internal fun FamilyPanel(session: PanelSession, route: Route, revision: Int) {
    val a = session.a
    // Keep the exact preview until it is accepted or canceled. Stale writes are rejected in the store.
    val model = remember(route, if (route.page == Page.FAMILY_REVIEW) 0 else revision) { FamilySettings.load(a) }
    val current = model.current
    val wide = a.wide
    val mode = if (wide) current.wide else current.portrait
    val orientation = if (wide) "横屏" else "竖屏"
    val focus = remember(route) { route.focus }
    fun auto(label: String, first: Boolean) =
        session.tv && session.current === route && (if (focus.isEmpty()) first else label == focus)

    @Composable
    fun row(label: String, icon: Int, note: String = "", next: Boolean = false, first: Boolean = false,
            tick: Boolean? = null, selected: Boolean = false, disabled: Boolean = false, click: () -> Unit) {
        PanelRow(label, icon, subtitle = note, chevron = next, checked = tick, active = selected,
            disabled = disabled, autoFocus = auto(label, first), onFocus = { route.focus = label }) {
            if (session.current === route && a.canView()) {
                route.focus = label
                click()
            }
        }
    }

    fun finish(ok: Boolean, toTop: Boolean = false): Boolean {
        if (route.page != Page.FAMILY) session.back()
        if (toTop) {
            // Recreate the route so a disabled Undo row cannot retain focus on a TV.
            session.stack[session.stack.lastIndex] = Route(Page.FAMILY, session.current.depth)
        }
        if (ok) applyFamilyValues(a, current)
        else {
            a.toast("设置未保存，请重新确认")
            a.render()
        }
        return ok
    }

    Column(Modifier.fillMaxWidth().panelScroll(route.scroll)) {
        when (route.page) {
            Page.FAMILY -> {
                if (a.channel != null) ReturnToLiveRow(session, route, auto(RETURN, true))
                row("长辈模式", R.drawable.ic_accessibility, "放大文字和按键", first = a.channel == null,
                    tick = current.simple) { finish(model.edit(a, current.withSimple(!current.simple))) }
                row("上键换台", R.drawable.ic_direction,
                    if (current.up) "↑ 加台　↓ 减台" else "↑ 减台　↓ 加台") {
                    finish(model.edit(a, current.withDirection(!current.up)))
                }
                row("全局画面比例", R.drawable.ic_picture, "$orientation　${mode.label}", next = true) {
                    session.push(Page.FAMILY_ASPECT)
                }
                DividerLine()
                val match = model.saved == current
                row(SAVE, R.drawable.ic_check, if (match) "已记住" else "只保存在这台设备上",
                    next = true, disabled = match) { session.push(Page.FAMILY_REVIEW, SAVE) }
                row(RESTORE, R.drawable.ic_undo_2, when {
                    model.damaged -> "记录损坏，请重新记住"
                    model.saved == null -> "先记住一次设置"
                    match -> "已经是家里的设置"
                    else -> "先看看会改哪几项"
                }, next = true, disabled = model.saved == null || match) {
                    session.push(Page.FAMILY_REVIEW, RESTORE)
                }
                row("撤销上一步", R.drawable.ic_undo_2, disabled = !model.canUndo) {
                    if (finish(model.undo(a), true)) a.toast("已撤销上一步")
                }
                row(RESET, R.drawable.ic_refresh_cw, "只还原字号、换台方向和全局比例", next = true) {
                    session.push(Page.FAMILY_REVIEW, RESET)
                }
            }
            Page.FAMILY_ASPECT -> {
                Detail(if (a.channelPicture()) "仅调整$orientation，本台仍使用单独比例。" else "只调整$orientation，保留单台比例。")
                for (item in PictureMode.values()) {
                    val icon = when (item) {
                        PictureMode.FIT -> R.drawable.ic_picture
                        PictureMode.COVER -> R.drawable.ic_crop
                        PictureMode.STRETCH -> R.drawable.ic_stretch
                        PictureMode.ORIGINAL -> R.drawable.ic_original
                        PictureMode.WIDE -> R.drawable.ic_wide
                        PictureMode.CLASSIC -> R.drawable.ic_classic
                    }
                    row(item.label, icon, first = mode == item, selected = mode == item) {
                        finish(model.edit(a, current.withPicture(wide, item)))
                    }
                }
            }
            Page.FAMILY_REVIEW -> {
                val action = route.reference
                Detail(reviewText(action, model, session.subscriptions))
                row("先不改", R.drawable.ic_undo_2, first = true) { session.back() }
                when (action) {
                    SAVE -> row("确认记住", R.drawable.ic_check) {
                        if (finish(model.remember(a), true)) a.toast("已记住家里设置")
                    }
                    RESTORE -> if (model.saved != null) row("确认恢复", R.drawable.ic_check) {
                        if (finish(model.restore(a), true)) a.toast("已恢复家里设置")
                    }
                    RESET -> row("确认恢复并刷新", R.drawable.ic_check) {
                        if (finish(model.defaults(a), true)) refreshAfterReset(session)
                    }
                }
            }
            else -> Unit
        }
    }
}
