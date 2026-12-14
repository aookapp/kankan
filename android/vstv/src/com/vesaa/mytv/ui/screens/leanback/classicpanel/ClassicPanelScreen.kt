// SPDX-License-Identifier: MIT — VsTV v2.2.3, see ../../LICENSE-VSTV.txt
package com.vesaa.mytv.ui.screens.leanback.classicpanel

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import com.vesaa.mytv.data.entities.EpgList
import com.vesaa.mytv.data.entities.Iptv
import com.vesaa.mytv.data.entities.IptvFavoriteEntry
import com.vesaa.mytv.data.entities.IptvGroup
import com.vesaa.mytv.data.entities.IptvGroupList
import com.vesaa.mytv.data.entities.IptvGroupList.Companion.iptvGroupIdx
import com.vesaa.mytv.data.entities.IptvList
import androidx.activity.compose.BackHandler
import com.vesaa.mytv.ui.screens.leanback.components.LeanbackPadding
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.input.key.onPreviewKeyEvent
import com.vesaa.mytv.ui.screens.leanback.classicpanel.components.LeanbackClassicPanelEpgList
import com.vesaa.mytv.ui.screens.leanback.classicpanel.components.LeanbackClassicPanelIptvGroupList
import com.vesaa.mytv.ui.screens.leanback.classicpanel.components.LeanbackClassicPanelIptvList
import com.vesaa.mytv.ui.screens.leanback.components.LeanbackVisible
import com.vesaa.mytv.ui.screens.leanback.panel.PanelAutoCloseState
import com.vesaa.mytv.ui.screens.leanback.panel.rememberPanelAutoCloseState

import kotlin.math.max

@Composable
fun LeanbackClassicPanelScreen(
    modifier: Modifier = Modifier,
    iptvGroupListProvider: () -> IptvGroupList = { IptvGroupList() },
    epgListProvider: () -> EpgList = { EpgList() },
    currentIptvProvider: () -> Iptv = { Iptv() },
    playbackStatusProvider: () -> String = { "" },
    showProgrammeProgressProvider: () -> Boolean = { false },
    iptvFavoriteEnableProvider: () -> Boolean = { true },
    iptvFavoriteEntriesProvider: () -> List<IptvFavoriteEntry> = { emptyList() },
    iptvFavoriteListVisibleProvider: () -> Boolean = { false },
    onIptvFavoriteListVisibleChange: (Boolean) -> Unit = {},
    onIptvSelected: (Iptv, String?) -> Unit = { _, _ -> },
    onIptvFavoriteToggle: (Iptv) -> Unit = {},
    onIptvGroupLongPressAddToFavorites: (IptvGroup) -> Unit = {},
    onClose: () -> Unit = {},
    autoCloseState: PanelAutoCloseState = rememberPanelAutoCloseState(
        timeout = 30_000L,
        onTimeout = onClose,
    ),
) {
    LaunchedEffect(Unit) {
        autoCloseState.active()
    }

    LeanbackClassicPanelScreenWrapper(
        modifier = modifier,
        onClose = onClose,
    ) {
        LeanbackClassicPanelScreenContent(
            iptvGroupListProvider = iptvGroupListProvider,
            epgListProvider = epgListProvider,
            currentIptvProvider = currentIptvProvider,
            playbackStatusProvider = playbackStatusProvider,
            showProgrammeProgressProvider = showProgrammeProgressProvider,
            onIptvSelected = onIptvSelected,
            iptvFavoriteEnableProvider = iptvFavoriteEnableProvider,
            iptvFavoriteEntriesProvider = iptvFavoriteEntriesProvider,
            iptvFavoriteListVisibleProvider = iptvFavoriteListVisibleProvider,
            onIptvFavoriteListVisibleChange = onIptvFavoriteListVisibleChange,
            onIptvFavoriteToggle = onIptvFavoriteToggle,
            onIptvGroupLongPressAddToFavorites = onIptvGroupLongPressAddToFavorites,
            onUserAction = { autoCloseState.active() },
        )
    }
}

@Composable
private fun LeanbackClassicPanelScreenWrapper(
    modifier: Modifier = Modifier,
    onClose: () -> Unit = {},
    content: @Composable () -> Unit,
) {
    val childPadding = LeanbackPadding(6.dp, 8.dp, 6.dp, 8.dp)

    Box(
        modifier = modifier
            .fillMaxSize()
            .pointerInput(Unit) { detectTapGestures(onTap = { onClose() }) }
    ) {
        Box(
            modifier = Modifier
                .pointerInput(Unit) { detectTapGestures(onTap = { }) }
                .padding(
                    top = childPadding.top,
                    start = childPadding.start,
                    bottom = childPadding.bottom,
                    end = childPadding.end,
                )
                .clip(MaterialTheme.shapes.small),
        ) {
            content()
        }
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun LeanbackClassicPanelScreenContent(
    modifier: Modifier = Modifier,
    iptvGroupListProvider: () -> IptvGroupList = { IptvGroupList() },
    epgListProvider: () -> EpgList = { EpgList() },
    currentIptvProvider: () -> Iptv = { Iptv() },
    playbackStatusProvider: () -> String = { "" },
    showProgrammeProgressProvider: () -> Boolean = { false },
    onIptvSelected: (Iptv, String?) -> Unit = { _, _ -> },
    iptvFavoriteEnableProvider: () -> Boolean = { true },
    iptvFavoriteEntriesProvider: () -> List<IptvFavoriteEntry> = { emptyList() },
    iptvFavoriteListVisibleProvider: () -> Boolean = { false },
    onIptvFavoriteListVisibleChange: (Boolean) -> Unit = {},
    onIptvFavoriteToggle: (Iptv) -> Unit = {},
    onIptvGroupLongPressAddToFavorites: (IptvGroup) -> Unit = {},
    onUserAction: () -> Unit = {},
) {
    val iptvGroupList = iptvGroupListProvider()

    var focusedIptvGroup by remember {
        mutableStateOf(
            if (iptvFavoriteListVisibleProvider())
                LeanbackClassicPanelScreenFavoriteIptvGroup
            else when {
                iptvGroupList.isEmpty() && iptvFavoriteEnableProvider() ->
                    LeanbackClassicPanelScreenFavoriteIptvGroup
                else -> {
                    val gIdx = max(0, iptvGroupList.iptvGroupIdx(currentIptvProvider()))
                    iptvGroupList.getOrNull(gIdx) ?: IptvGroup()
                }
            }
        )
    }

    var focusedIptv by remember { mutableStateOf(currentIptvProvider()) }
    var focusedIptvFocusRequester by remember { mutableStateOf(FocusRequester.Default) }

    var epgListVisible by remember { mutableStateOf(false) }

    val compact = LocalConfiguration.current.screenWidthDp < 720
    val closeGuide: () -> Unit = {
        if (!compact && focusedIptvFocusRequester != FocusRequester.Default) {
            runCatching { focusedIptvFocusRequester.requestFocus() }
        }
        epgListVisible = false
        onUserAction()
    }
    BackHandler(enabled = epgListVisible, onBack = closeGuide)
    Row(modifier = modifier.onPreviewKeyEvent { onUserAction(); false }) {
        if (!compact || !epgListVisible) {
            LeanbackClassicPanelIptvGroupList(
                iptvGroupListProvider = {
                    if (iptvFavoriteEnableProvider())
                        IptvGroupList(listOf(LeanbackClassicPanelScreenFavoriteIptvGroup) + iptvGroupList)
                    else
                        iptvGroupList
                },
                initialIptvGroupProvider = {
                    if (iptvFavoriteListVisibleProvider())
                        LeanbackClassicPanelScreenFavoriteIptvGroup
                    else {
                        focusedIptvGroup.takeIf { it == LeanbackClassicPanelScreenFavoriteIptvGroup || it in iptvGroupList }
                            ?: if (iptvGroupList.isEmpty() && iptvFavoriteEnableProvider()) {
                                LeanbackClassicPanelScreenFavoriteIptvGroup
                            } else {
                                IptvGroup()
                            }
                    }
                },
                onIptvGroupFocused = {
                    epgListVisible = false
                    if (focusedIptvGroup != it) focusedIptvFocusRequester = FocusRequester.Default
                    focusedIptvGroup = it
                    onIptvFavoriteListVisibleChange(it == LeanbackClassicPanelScreenFavoriteIptvGroup)
                },
                onIptvGroupLongPressAddToFavorites = onIptvGroupLongPressAddToFavorites,
                exitFocusRequesterProvider = { focusedIptvFocusRequester },
                onUserAction = onUserAction,
            )

            LeanbackClassicPanelIptvList(
                modifier = Modifier
                    .onPreviewKeyEvent {
                        val key = it.nativeKeyEvent
                        if (key.keyCode == android.view.KeyEvent.KEYCODE_DPAD_RIGHT && !epgListVisible) {
                            if (key.action == android.view.KeyEvent.ACTION_DOWN) epgListVisible = true
                            true
                        } else false
                    }
                    .focusProperties {
                        exit = {
                            if (epgListVisible && it == FocusDirection.Left) {
                                epgListVisible = false
                                FocusRequester.Cancel
                            } else {
                                FocusRequester.Default
                            }
                        }
                    },
                iptvGroupProvider = { focusedIptvGroup },
                iptvListProvider = {
                    if (focusedIptvGroup == LeanbackClassicPanelScreenFavoriteIptvGroup) {
                        IptvList(iptvFavoriteEntriesProvider().map { it.toIptv() })
                    } else {
                        focusedIptvGroup.iptvList
                    }
                },
                epgListProvider = epgListProvider,
                initialIptvProvider = { focusedIptv },
                playbackStatusProvider = playbackStatusProvider,
                onIptvSelected = { iptv -> onIptvSelected(iptv, null) },
                onIptvFavoriteToggle = { onUserAction(); onIptvFavoriteToggle(it) },
                onIptvFocused = { iptv, focusRequester ->
                    focusedIptv = iptv
                    focusedIptvFocusRequester = focusRequester
                },
                showProgrammeProgressProvider = showProgrammeProgressProvider,
                onUserAction = onUserAction,
                isFavoriteListProvider = { focusedIptvGroup == LeanbackClassicPanelScreenFavoriteIptvGroup },
            )

        }
        LeanbackVisible({ epgListVisible }) {
            LeanbackClassicPanelEpgList(
                epgProvider = { epgListProvider().findChannel(focusedIptv) },
                onReturn = closeGuide,
                exitFocusRequesterProvider = { if (compact) FocusRequester.Default else focusedIptvFocusRequester },
                onUserAction = onUserAction,
            )
        }
        LeanbackVisible({ !epgListVisible && (focusedIptvGroup.iptvList.isNotEmpty() || (focusedIptvGroup == LeanbackClassicPanelScreenFavoriteIptvGroup && iptvFavoriteEntriesProvider().isNotEmpty())) }) {
            LeanbackClassicPanelVerticalTip(
                modifier = Modifier
                    .background(MaterialTheme.colorScheme.background.copy(0.7f))
                    .padding(horizontal = 4.dp),
                text = "向右查看节目单",
                onTap = { epgListVisible = true; onUserAction() },
            )
        }
    }
}

@Composable
private fun LeanbackClassicPanelVerticalTip(
    modifier: Modifier = Modifier,
    text: String,
    onTap: () -> Unit = {},
) {
    Column(
        modifier = modifier
            .fillMaxHeight()
            .pointerInput(Unit) {
                detectTapGestures(onTap = { onTap() })
            },
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        text.map {
            Text(text = it.toString(), style = MaterialTheme.typography.labelSmall)
        }
    }
}

val LeanbackClassicPanelScreenFavoriteIptvGroup = IptvGroup(name = IptvGroup.FAVORITE_GROUP_NAME)
