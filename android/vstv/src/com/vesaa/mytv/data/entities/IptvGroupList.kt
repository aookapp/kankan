// SPDX-License-Identifier: MIT — VsTV v2.2.3, see ../../LICENSE-VSTV.txt
package com.vesaa.mytv.data.entities

import androidx.compose.runtime.Immutable

/**
 * 直播源分组列表
 */
@Immutable
data class IptvGroupList(
    val value: List<IptvGroup> = emptyList(),
) : List<IptvGroup> by value {
    companion object {
        fun IptvGroupList.iptvGroupIdx(iptv: Iptv) =
            this.indexOfFirst { group -> group.iptvList.any { it == iptv } }

        fun IptvGroupList.iptvIdx(iptv: Iptv) =
            this.flatMap { it.iptvList }.indexOfFirst { it == iptv }

        val IptvGroupList.iptvList: List<Iptv>
            get() = this.flatMap { it.iptvList }
    }
}

/** 按分组名剔除（用户隐藏整组）；[hiddenNames] 为空则原样返回 */
fun IptvGroupList.withoutHiddenGroupNames(hiddenNames: Set<String>): IptvGroupList {
    if (hiddenNames.isEmpty()) return this
    return IptvGroupList(filter { it.name !in hiddenNames })
}
