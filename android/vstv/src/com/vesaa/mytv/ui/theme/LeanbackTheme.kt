// SPDX-License-Identifier: MIT — adapted from VsTV v2.2.3, android/player-deps/LICENSE-VSTV.txt
package com.vesaa.mytv.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import app.kankantv.player.Accent
import app.kankantv.player.Ink
import app.kankantv.player.Muted
import app.kankantv.player.Pearl

private val night = darkColorScheme(
    primary = Accent, onPrimary = Ink, background = Ink,
    onBackground = Pearl, surface = Ink, onSurface = Pearl, onSurfaceVariant = Muted
)

@Composable
fun LeanbackTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = night, content = content)
}
