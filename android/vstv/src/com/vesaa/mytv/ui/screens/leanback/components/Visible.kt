// SPDX-License-Identifier: MIT — VsTV v2.2.3, see ../../LICENSE-VSTV.txt
package com.vesaa.mytv.ui.screens.leanback.components

import androidx.compose.runtime.Composable

@Composable
fun LeanbackVisible(
    visibleProvider: () -> Boolean = { false },
    content: @Composable () -> Unit
) {
    if (visibleProvider()) {
        content()
    }
}
