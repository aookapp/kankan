package app.kankantv.player

import android.app.Dialog
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.KeyEvent
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.Window
import android.widget.ImageView
import androidx.activity.ComponentDialog
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.vesaa.mytv.data.entities.Epg
import com.vesaa.mytv.data.entities.EpgList
import com.vesaa.mytv.data.entities.EpgProgramme
import com.vesaa.mytv.data.entities.EpgProgrammeList
import com.vesaa.mytv.data.entities.Iptv
import com.vesaa.mytv.data.entities.IptvFavoriteEntry
import com.vesaa.mytv.data.entities.IptvGroup
import com.vesaa.mytv.data.entities.IptvGroupList
import com.vesaa.mytv.data.entities.IptvList
import com.vesaa.mytv.ui.screens.leanback.classicpanel.LeanbackClassicPanelScreen
import com.vesaa.mytv.ui.theme.LeanbackTheme

/** The panel only receives channel keys. Tuning and stream selection stay in LiveActivity. */
object VsPanel {
    @JvmStatic
    fun show(a: LiveActivity): Dialog {
        val dialog = ComponentDialog(a, android.R.style.Theme_Material_NoActionBar_Fullscreen)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        dialog.setOnKeyListener { _, code, event ->
            if (code != KeyEvent.KEYCODE_MENU) false
            else {
                if (event.action == KeyEvent.ACTION_UP) dialog.dismiss()
                true
            }
        }
        val channels = a.shown.toList()
        dialog.setContentView(ComposeView(dialog.context).apply {
            setContent {
                LeanbackTheme {
                    BoxWithConstraints(Modifier.fillMaxSize()) {
                        val density = LocalDensity.current
                        val scale = (maxWidth / 408.dp).coerceAtMost(1f).coerceAtLeast(0.5f)
                        CompositionLocalProvider(LocalDensity provides Density(density.density * scale, density.fontScale)) {
                            if (channels.isEmpty()) {
                                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                    Text("当前分组没有频道，请返回切换列表")
                                }
                            } else {
                                Panel(a, channels, dialog)
                            }
                        }
                    }
                }
            }
        })
        dialog.show()
        dialog.window?.setLayout(MATCH_PARENT, MATCH_PARENT)
        return dialog
    }

    @Composable
    private fun Panel(a: LiveActivity, channels: List<ChannelGuide.Channel>, dialog: Dialog) {
        val byId = remember { channels.associateBy { it.id } }
        val items = remember {
            channels.associate { ch ->
                ch.id to Iptv(
                    name = ch.name, channelName = ch.name, tvgId = ch.id,
                    logoUrl = if (a.logos && StationLogos.filename(ch.name) != null) ch.name else "",
                )
            }
        }
        val groups = remember {
            IptvGroupList(channels.groupBy { it.group }.map { (name, members) ->
                IptvGroup(name, IptvList(members.map { items.getValue(it.id) }))
            })
        }
        val current = remember { a.channel?.id?.let(items::get) ?: items.values.first() }
        val guide = a.guide
        val listings = remember(guide) {
            EpgList(channels.mapNotNull { ch ->
                val slots = guide?.programmes(ch.name).orEmpty()
                if (slots.isEmpty()) null else Epg(
                    channel = ch.name, channelId = ch.id,
                    programmes = EpgProgrammeList(slots.map { EpgProgramme(it.start, it.end, it.title) }),
                )
            })
        }
        var favorites by remember {
            mutableStateOf(channels.filter { ChannelGuide.favorite(a, it.id) }.map { it.id }.toSet())
        }
        val saved = remember(favorites) {
            favorites.mapNotNull { id -> items[id]?.let { IptvFavoriteEntry(it) } }
        }
        LeanbackClassicPanelScreen(
            iptvGroupListProvider = { groups },
            currentIptvProvider = { current },
            epgListProvider = { listings },
            showProgrammeProgressProvider = { true },
            iptvFavoriteEntriesProvider = { saved },
            onIptvFavoriteToggle = { item ->
                if (dialog.isShowing && item.tvgId in byId) {
                    ChannelGuide.toggleFavorite(a, item.tvgId)
                    val added = ChannelGuide.favorite(a, item.tvgId)
                    favorites = if (added) favorites + item.tvgId else favorites - item.tvgId
                    a.applyFilter(false)
                    a.toast(if (added) "已收藏 " + item.name else "已取消收藏 " + item.name)
                }
            },
            onIptvGroupLongPressAddToFavorites = { group ->
                val ids = group.iptvList.map { it.tvgId }.filterNot { it in favorites }
                ids.forEach { ChannelGuide.toggleFavorite(a, it) }
                favorites = favorites + ids
                a.applyFilter(false)
                a.toast("已新增收藏 " + ids.size + " 个频道")
            },
            onIptvSelected = { item, _ ->
                val channel = byId[item.tvgId]
                if (dialog.isShowing && channel != null && !a.isFinishing && !a.isDestroyed) {
                    dialog.dismiss()
                    a.choose(channel)
                }
            },
            onClose = { dialog.dismiss() },
        )
    }
}

@Composable
internal fun IptvLogoImage(logoUrl: String, contentDescription: String, size: Dp) {
    AndroidView(
        factory = { ImageView(it).apply { scaleType = ImageView.ScaleType.FIT_CENTER } },
        modifier = Modifier.size(size),
        update = {
            it.contentDescription = contentDescription
            StationLogos.bind(it, logoUrl, true)
        },
    )
}
