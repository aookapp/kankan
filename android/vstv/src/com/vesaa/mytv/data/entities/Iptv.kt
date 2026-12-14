// SPDX-License-Identifier: MIT — VsTV v2.2.3, see ../../LICENSE-VSTV.txt
package com.vesaa.mytv.data.entities

import androidx.compose.runtime.Immutable

/**
 * 直播源
 */
@Immutable
data class Iptv(
    /**
     * 直播源名称
     */
    val name: String = "",

    /**
     * 频道名称，用于查询节目单
     */
    val channelName: String = "",

    /**
     * M3U 中 tvg-id，常与 XMLTV 的 channel id 一致；用于与节目单匹配
     */
    val tvgId: String = "",

    /**
     * M3U 中 tvg-logo（台标 URL）；空则界面不显示图标
     */
    val logoUrl: String = "",
)
