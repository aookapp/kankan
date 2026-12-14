// SPDX-License-Identifier: MIT — VsTV v2.2.3, see ../../LICENSE-VSTV.txt
package com.vesaa.mytv.data.entities

import androidx.compose.runtime.Immutable

/**
 * 当前节目/下一个节目
 */
@Immutable
data class EpgProgrammeCurrent(
    /**
     * 当前正在播放
     */
    val now: EpgProgramme? = null,

    /**
     * 稍后播放
     */
    val next: EpgProgramme? = null,
) {
    /** 频道条、列表副标题等：优先当前档，仅有下一条时显示下一条 */
    fun primaryProgramme(): EpgProgramme? = now ?: next

}
