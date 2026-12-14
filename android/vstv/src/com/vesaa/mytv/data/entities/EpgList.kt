// SPDX-License-Identifier: MIT — VsTV v2.2.3, see ../../LICENSE-VSTV.txt
package com.vesaa.mytv.data.entities

import androidx.compose.runtime.Immutable
import com.vesaa.mytv.data.entities.Epg.Companion.currentProgrammes

@Immutable
data class EpgList(
    val value: List<Epg> = emptyList(),
) : List<Epg> by value {
    private val byId = value.associateBy { it.channelId }

    fun findChannel(item: Iptv): Epg? =
        if (item.tvgId.isNotEmpty()) byId[item.tvgId] else firstOrNull { it.matchesIptv(item) }

    companion object {
        /**
         * 当前节目/下一个节目
         */
        fun EpgList.currentProgrammes(iptv: Iptv): EpgProgrammeCurrent? {
            return findChannel(iptv)?.currentProgrammes()
        }
    }
}
