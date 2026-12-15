package app.kankantv.player

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier

/** Keep source selection, display geometry and audio processing independent. */
@Composable
internal fun PlaybackOptions(session: PanelSession, route: Route, revision: Int) {
    val a = session.a
    val selected = a.pictureMode()
    val available = a.multiQuality
    val active = session.current === route
    val direction = if(a.wide) "横屏" else "竖屏"
    val sources = a.channel?.sources.orEmpty()
    val output = sources.getOrNull(a.line)
    val captions = a.captions()
    val hasCaptions = output != null && captions.available()
    val focus = remember(route,hasCaptions) { route.focus }
    val stale = (route.page == Page.DECODER || route.page == Page.CAPTIONS) && output?.id != route.reference
    val restore = !stale && route.page != Page.CAPTIONS && when(focus) {
        "" -> false
        "清晰度" -> available
        "切换线路" -> sources.size > 1
        "视频解码", "兼容显示" -> output != null
        "字幕" -> hasCaptions
        else -> true
    }
    // A retry can move to another line between drawing a row and the button release.
    fun stillOn(id: String) = a.channel?.sources?.getOrNull(a.line)?.id == id

    @Composable
    fun row(name: String, icon: Int, note: String = "", detail: String = "", next: Boolean = false,
            tick: Boolean? = null, checked: Boolean = false, first: Boolean = false, action: () -> Unit) {
        PanelRow(name, icon, subtitle=note, detail=detail, chevron=next, checked=tick, active=checked,
            autoFocus=session.tv && active && (if(restore) name==focus else first),
            onFocus={route.focus=name}) {
            if(session.current === route) {route.focus=name;action()}
        }
    }

    val captionStatus = captions.activeLabel.ifBlank {
        if(captions.selected==CaptionTracks.OFF) "已关闭" else "等待字幕"
    }
    @Composable
    fun captionRow(source: String, first: Boolean = false) {
        val single = captions.options.singleOrNull()
        val enabled = captions.selected != CaptionTracks.OFF
        row("字幕",R.drawable.ic_subtitles,note=single?.label.orEmpty(),
            detail=if(single==null)captionStatus else "",next=single==null,
            tick=if(single==null)null else enabled,first=first) {
            if(!stillOn(source))return@row
            val latest=a.captions()
            if(single==null) {
                if(latest.options.size>1)session.push(Page.CAPTIONS,source)
            } else if(latest.options.singleOrNull()?.id==single.id && latest.selected==captions.selected) {
                a.selectCaption(if(enabled)CaptionTracks.OFF else CaptionTracks.AUTO)
            }
        }
    }

    Column(Modifier.fillMaxWidth().panelScroll(route.scroll)) {
        when(route.page) {
            Page.PICTURE -> {
                val info = a.videoDescription()
                if(info.isNotBlank()) Detail(info)
                key(hasCaptions) {
                    row("画面比例",R.drawable.ic_picture,detail=selected.label,next=true,first=true) {
                        session.push(Page.ASPECT)
                    }
                }
                if(available) row("清晰度",R.drawable.ic_image,detail=StreamQuality.get(a).label,next=true) {
                    session.push(Page.QUALITY)
                }
                if(sources.size > 1) {
                    row("切换线路",R.drawable.ic_route,detail=a.lineLabel(),next=true) {
                        session.push(Page.LINES)
                    }
                } else if(output!=null) Detail(a.lineLabel())
                if (output != null) {
                    DividerLine()
                    row("视频解码",R.drawable.ic_original,note=a.decoderStatus(),detail=a.decodeMode().label,next=true) {
                        if(stillOn(output.id))session.push(Page.DECODER,output.id)
                    }
                    val compatible = a.compatibleDisplay()
                    row("兼容显示",R.drawable.ic_tv_minimal_play,note="花屏或闪动时可切换，手动选择仅对本线路生效",tick=compatible) {
                        if(stillOn(output.id))a.setCompatibleDisplay(!compatible)
                    }
                    if(hasCaptions)captionRow(output.id)
                }
                DividerLine()
                val enabled = ChannelLeveler.enabled(a)
                row("音量均衡",R.drawable.ic_volume_2,tick=enabled) {
                    ChannelLeveler.setEnabled(a,!enabled)
                    a.render()
                }
                Detail("减小换台时的音量差。系统音量保持不变，音频直通时不生效。")
                DividerLine()
                row("换线超时",R.drawable.ic_hourglass,detail="${a.lineTimeoutSeconds()} 秒",next=true) {
                    session.push(Page.LINE_TIMEOUT)
                }
                row("中断自动换台",R.drawable.ic_skip_forward,tick=a.advance.enabled()) {
                    a.advance.setEnabled(!a.advance.enabled())
                }
                Detail("先重试本台。直播中断约 30 秒后倒计时 5 秒，再换到下一台。按返回可取消。")
            }
            Page.LINE_TIMEOUT -> {
                val current=a.lineTimeoutSeconds()
                for(seconds in listOf(5,10,15,20)) {
                    row("$seconds 秒",R.drawable.ic_hourglass,detail=if(seconds==5)"默认" else "",
                        checked=seconds==current,first=seconds==current) {
                        if(seconds!=a.lineTimeoutSeconds())a.selectLineTimeout(seconds)
                    }
                }
                Detail("下次连接生效。自动选线时，超时后会尝试本台其他线路。")
            }
            Page.ASPECT -> {
                for(mode in PictureMode.values()) {
                    val (icon,note) = when(mode) {
                        PictureMode.FIT -> R.drawable.ic_picture to "完整显示，保留原比例"
                        PictureMode.COVER -> R.drawable.ic_crop to "等比放大，裁切边缘"
                        PictureMode.STRETCH -> R.drawable.ic_stretch to "填满画面，可能变形"
                        PictureMode.ORIGINAL -> R.drawable.ic_original to "原始尺寸，超出部分裁切"
                        PictureMode.WIDE -> R.drawable.ic_wide to "按宽屏比例校正"
                        PictureMode.CLASSIC -> R.drawable.ic_classic to "按传统电视比例校正"
                    }
                    row(mode.label,icon,note=note,checked=mode==selected,first=mode==selected) {
                        a.setPicture(mode,false)
                    }
                }
                if(a.channel!=null) {
                    DividerLine()
                    val separate=a.channelPicture()
                    row("仅本台使用",R.drawable.ic_tv_minimal_play,
                        note=if(separate) "关闭后跟随"+direction+"默认设置" else "当前调整适用于"+direction,
                        tick=separate) { a.rememberPicture(!separate) }
                }
            }
            Page.DECODER -> {
                if(stale) {
                    Detail("线路已切换，请返回重新选择。")
                    row("返回",R.drawable.ic_chevron_left,first=true){session.back()}
                } else {
                    val chosen=a.decodeMode()
                    Detail("仅本线路 · "+a.decoderStatus())
                    for(mode in VideoDecode.Mode.values()) {
                        val (icon,note)=when(mode) {
                            VideoDecode.Mode.AUTO -> R.drawable.ic_refresh_cw to "系统解码失败时试软解"
                            VideoDecode.Mode.HARDWARE -> R.drawable.ic_tv_minimal_play to "使用硬件，更省电"
                            VideoDecode.Mode.SOFTWARE -> R.drawable.ic_activity to "硬解没有画面时试用"
                        }
                        row(mode.label,icon,note=note,checked=mode==chosen,first=mode==chosen) {
                            if(stillOn(route.reference) && mode!=a.decodeMode())a.selectDecoder(mode)
                        }
                    }
                    Detail("设备不支持时自动切换。软解可能发热或卡顿。")
                }
            }
            Page.CAPTIONS -> when {
                stale || !hasCaptions -> {
                    Detail(if(stale)"线路已切换，请返回重新选择。" else "当前线路暂无字幕。")
                    row("返回",R.drawable.ic_chevron_left,first=true){session.back()}
                }
                captions.options.size==1 -> captionRow(route.reference,first=true)
                else -> {
                    Detail("当前字幕 · "+captionStatus)
                    // A manifest refresh can reorder tracks or reuse the same display label.
                    val ids=listOf(CaptionTracks.AUTO,CaptionTracks.OFF)+captions.options.map { it.id }
                    key(ids) {
                        val chosen=captions.selected
                        val target=remember { route.focus.takeIf { it in ids } ?: chosen }
                        @Composable
                        fun option(id: String, label: String, note: String = "") {
                            PanelRow(label,R.drawable.ic_subtitles,subtitle=note,chevron=false,active=id==chosen,
                                autoFocus=session.tv && active && id==target,onFocus={route.focus=id}) {
                                if(session.current!==route || !stillOn(route.reference))return@PanelRow
                                val latest=a.captions()
                                if(latest.options.size>1 && latest.selected!=id && latest.accepts(id)) {
                                    route.focus=id
                                    a.selectCaption(id)
                                }
                            }
                        }
                        option(CaptionTracks.AUTO,"自动","优先简体中文")
                        option(CaptionTracks.OFF,"关闭")
                        for(track in captions.options)option(track.id,track.label)
                    }
                }
            }
            Page.QUALITY -> {
                if(!available) {
                    Detail("当前线路仅有一种清晰度。")
                    row("返回",R.drawable.ic_chevron_left,first=true){session.back()}
                } else {
                    val quality=StreamQuality.get(a)
                    for(option in StreamQuality.values()) {
                        val (icon,note)=when(option) {
                            StreamQuality.AUTO -> R.drawable.ic_signal to "随网络状况自动调整"
                            StreamQuality.ORIGINAL -> R.drawable.ic_image to "当前线路支持的最高画质"
                            StreamQuality.ECONOMY -> R.drawable.ic_radio to "优先 720p 及以下"
                        }
                        row(option.label,icon,note=note,checked=option==quality,first=option==quality) {
                            a.selectQuality(option)
                        }
                    }
                    Detail("仅影响提供多档画质的直播，切换后可能短暂缓冲。")
                }
            }
            else -> Unit
        }
    }
}
