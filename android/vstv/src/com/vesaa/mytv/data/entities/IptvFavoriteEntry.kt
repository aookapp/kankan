// SPDX-License-Identifier: MIT — VsTV v2.2.3, see ../../LICENSE-VSTV.txt
package com.vesaa.mytv.data.entities


/** Live-only adapter: favorites are owned by ChannelGuide, not a second local store. */
data class IptvFavoriteEntry(private val channel: Iptv) {
    fun toIptv() = channel
}
