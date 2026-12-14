// SPDX-License-Identifier: MIT — VsTV v2.2.3, see ../../LICENSE-VSTV.txt
package com.vesaa.mytv.data.entities

import androidx.compose.runtime.Immutable

@Immutable
data class EpgProgrammeList(
    val value: List<EpgProgramme> = emptyList(),
) : List<EpgProgramme> by value
