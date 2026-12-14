// SPDX-License-Identifier: MIT — VsTV v2.2.3, see ../../LICENSE-VSTV.txt
package com.vesaa.mytv.data.entities

import androidx.compose.runtime.Immutable

/**
 * 直播源列表
 */
@Immutable
data class IptvList(
    val value: List<Iptv> = emptyList(),
) : List<Iptv> by value
