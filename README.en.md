# Kankan TV

**[Download Kankan TV](https://kk.935999.xyz/)** · **[Family setup and remote control practice (Chinese)](https://kk.935999.xyz/family/)** · [中文](README.md)

[Android](android/README.md) · [Component notices](android/PLAYER.md) · [Licensing](LICENSING.md)

[![Kankan TV on a phone and a TV](./docs/screens/cover.jpg)](./docs/screens.en.md)

**Kankan TV is a free Android player for TVs and phones.** The Community edition comes without channels. Open **My Channels** to add a stream or playlist you have permission to use. The player will try to reopen the last channel you watched. The screenshots show sample channels.

## Watching on a TV

Use **Up** and **Down** to change channels. Press **OK** to open the list, highlight a channel and press **OK** again to play it. The list stays open so you can try another channel. Press **Back** to close it.

**Version 2.1.0 remembers channel numbers on this device.** If you hide channel 2, you can step straight from 1 to 3. Pressing 3 still opens the same channel. Filtering to favorites keeps those numbers too.

Set a primary playlist in **My Channels**. The player opens the last saved list before refreshing it in the background. Channels with the same name in the same group can share alternative streams. Different groups stay separate.

Press **Menu** or hold **OK** for playback controls. **Back** moves up one menu level. Select the app icon labeled **回到看电视** to close the menu in one step. Pressing **Back** again during full-screen playback may leave the app.

<p align="center">
  <a href="./docs/screens/tv-channels.png"><img src="./docs/screens/tv-channels.png" width="48%" alt="TV channel groups alongside the video"></a>
  <a href="./docs/screens/tv-menu.png"><img src="./docs/screens/tv-menu.png" width="48%" alt="Playback controls and the TV menu"></a>
</p>

## Set up the remote for your family

In **Settings**, open **Family setup** (帮爸妈设置). Try larger text, choose which way Up changes channels, and set the default aspect ratio. Select **记住现在的设置** to save these choices on this device. To restore them, select **恢复家里设置** and review the changes before confirming. Subscriptions, favorites and hidden channels stay intact.

If the remote has no number keys, open **Numeric tuning** in the menu. Enter the channel number, check the channel name and select **Play**.

<p align="center">
  <a href="./docs/screens/tv-large.png"><img src="./docs/screens/tv-large.png" width="48%" alt="Large channel numbers and a high-contrast selection in senior mode"></a>
  <a href="./docs/screens/tv-digits.png"><img src="./docs/screens/tv-digits.png" width="48%" alt="On-screen keypad with a preview of channel 12"></a>
</p>

If the stream drops, the player tries to reconnect, then checks for an alternate stream for the same channel. You can also switch streams manually without closing the list.

## Watching on a phone

Open **My Channels** to add a stream link, subscribe to an M3U playlist or import a file. Swipe up or down to change channels. Tap the heart to save a favorite.

<p align="center">
  <a href="./docs/screens/phone-add.png"><img src="./docs/screens/phone-add.png" width="23%" alt="Add an individual stream, an M3U subscription or a file"></a>
  <a href="./docs/screens/phone-playing.png"><img src="./docs/screens/phone-playing.png" width="23%" alt="Portrait playback with the full-screen button at bottom right"></a>
  <a href="./docs/screens/phone-faves.png"><img src="./docs/screens/phone-faves.png" width="23%" alt="Favorite channels in a dedicated group"></a>
</p>

**[Browse the full gallery](./docs/screens.en.md)** for landscape playback, alternate streams, aspect ratio controls and all five icons.

## Building your own setup

Use the Android player on its own or add the M3U and XMLTV generator and optional network measurement service. Personal streams stay on your device and are excluded from health checks and reports.

## Installation

The [download page](https://kk.935999.xyz/) offers only the signed Community APK for Android 6.0 or later. The same file works on phones and TVs. Playback is free and requires no paid activation. From version 2.1.1, the About menu links to the website and the family edition page. On TV, scan the QR code with a phone. To update, install a newer release signed with the same certificate over your existing copy. Look for **看看TV** with the yellow icon unless you changed it in Settings.

Public streams use the current system network, including a VPN. Carrier-only streams still require an eligible network. Measurement and reporting remain disabled on VPNs.

**Source version 2.1.4** simplifies first use of the bundled edition. One confirmation enables regional matching and quality reports. If the first channel cannot start, the player tries its other streams before trying an alternative channel. The download page lists the current signed Community release.

Maintainers can [build and sign locally](android/COMMUNITY_RELEASE.md), run the [content processor](deploy/content/README.md) or [optional quality service](server/deploy/README.md) and [replicate encrypted snapshots](server/deploy/SYNC.md). A standby does not accept writes. Keep signing keys, restore identities and personal feed data out of the public repository.

For self-distributed builds, the [read-only update server](server/updates.py) serves a signed APK and its manifest from a directory you control. See the [setup guide](MAINTENANCE.md#自建应用更新入口). Keep private packages outside any public download directory.

## Viewing

Up increases the displayed channel number by default. Reverse the direction in Settings. Enter digits on the remote or open the on-screen keypad. Large controls and favorites-only filtering are independent. The red remote key hides the current channel. Press Back while the undo prompt is visible to restore it. The optional TV boot preference depends on the TV launcher and Android restrictions. Five launcher icons are available in Settings.

On a phone, the timeline shows the current programme’s progress when available. The programme and full-screen buttons keep the same height and the controls stay in place when the guide changes.

The bundled edition explains network matching and quality reports before asking the viewer to confirm or exit. The Community release ships without a reporting service. Other self-hosted builds may offer a separate sharing choice. It uses the current unmetered Wi-Fi connection, or Ethernet on a TV, without reading a network name or asking for location permissions. After about 30 seconds of stable playback the first eligible result can be shared. Later results are batched approximately every five minutes and at the end of a sweep. Turn sharing off under Network Checks to discard pending uploads. Imported and personal links are excluded.

The gear opens Settings directly. The three-line button opens the playback menu. Both include Picture and Sound. You can compare channels, search results, routes, picture sizes and quality levels without reopening the panel. Back goes up one level. Close returns directly to the picture.

Under Picture and Sound, choose a 5, 10, 15 or 20 second startup timeout per attempt. The default is 5 seconds. The route indicator shows the source category, current position and total. Decoder preferences and selectable captions are saved per route. The player shows the actual decoder and can switch subtitle tracks without restarting playback. A local build with the optional FFmpeg video module has additional [licensing terms](LICENSING.md).

Compatibility display is available per route in Picture and Sound. It switches the output from SurfaceView to TextureView, using the same system decoder. Android 8 and 8.1 phones reporting Qualcomm hardware use it by default. Other phones on these versions try it for 4K HEVC regardless of HDR tags. The choice uses the selected video format and actual dimensions. Up to 128 automatic results are kept locally. Manual overrides take priority.

The player retries an interrupted live channel up to three times, with delays of 0.7, 2 and 4.5 seconds. It respects pause, station changes and normal completion of on-demand video. Press OK on the remote or tap Retry to reconnect. When a confirmed live outage lasts about 30 seconds, a five-second countdown offers a single switch to the next visible channel. Back cancels it. Disable it in Settings → Picture and Sound. The player tries to keep the last frame visible while the replacement loads, using one decoder.

## Managing subscriptions

Run `npm run maintain -- ../inputs ../previews` with Node.js 22+ after installing the dependencies. Use separate directories for private inputs and generated previews. The local console can edit shared subscriptions, roll back saved revisions, import an optional line filter and review a fresh candidate list. It never publishes files. See [maintenance](MAINTENANCE.md) and [regional quality](server/README.md).

Use the guide refresh button to merge the enabled XMLTV feeds for today and tomorrow in Beijing time. It keeps an overnight show while it is still on air. Only guide inputs are downloaded. The local playlists and current preview are left untouched. Dedicated UHD listings take precedence over ordinary satellite listings.

The player keeps station groups separate from source labels. Local playback evidence takes priority. Regional HTTP data can break ties when enabled. A successful HTTP request alone does not demonstrate successful playback.

For self-distributed Android builds, an optional `updateBase` HTTPS origin enables foreground update checks. The user explicitly chooses to download and then install the verified package. The default community build has no update origin or package-install permission. The console can prepare separate release files for each application ID without publishing them.

## Offline example

With Node.js 22 or newer, run these commands from the repository root.

```sh
npm ci --ignore-scripts
npm test
npm run example
npm run validate -- out/example
```

The example uses local files and fictional media URLs. With an explicit `KANKAN_OUTPUT`, use `npm run validate` without a directory argument.

## Your own inputs

Copy [the example profile](config/example.json) outside the source tree. Replace the relative paths with your own inputs, or use a `url` field in place of `file`. Keep one or both of the `cn` and `hn` groups. The XMLTV input is optional.

```sh
export KANKAN_CONFIG=../inputs/sources.json
export KANKAN_OUTPUT=../generated
npm run update
npm run validate
```

Relative input paths are resolved against the configuration file. Set either `KANKAN_CONFIG` or `KANKAN_CONFIG_JSON`. Required inputs must all succeed before output files are replaced. For a regional directory, see [regions.example.json](config/regions.example.json) and run `npm run regions` with an explicit output directory outside the repository. The directory exposes the configured playlist URLs to its readers.

## Android

Use Windows, PowerShell 7.2+, JDK 17, Gradle 8.7, Android SDK 35 and Build Tools 35.0.0. Pass `-ArtifactsRoot` and `-SecureRoot` for separate output and signing directories outside the repository. The default build is Community. To bundle your generated files, add `-Edition Custom -ProfileDir ../generated -ApplicationId org.example.myplayer`. A local build needs no server. For online refresh, put your own `android.json` next to the generated playlists using [the sample](config/android.example.json). Never put credentials in the APK.

The player resumes cached channels before refreshing in the background. The picture menu includes fit, crop, stretch, native size and two aspect corrections. Orientation and channel choices are remembered separately. Quality controls appear for streams with multiple supported renditions. Optional level balancing processes decoded 16-bit PCM locally without changing device volume. Tap in landscape to show playback controls. Resume reconnects to the live point. Long-press a channel to hide it or save it to favorites. Hidden channels can be restored in Settings. HTTP checks measure reachability and response time. They cannot determine viewing figures or prove that a stream decodes. Location matching and optional reporting require separate choices.

Optionally set `projectRepository` to a public GitHub `owner/repo` in your external Android configuration to enable the project page.

## Redistribution

Retain the upstream [MIT text for VsTV](android/player-deps/LICENSE-VSTV.txt), [Apache-2.0](android/player-deps/LICENSE-2.0.txt) and [other notices](android/player-deps/NOTICE.txt). No repository-wide license has yet been selected for original code. Software permissions do not extend to media or third-party subscriptions. Keep private configuration, real playlists, signing material and reports outside shared archives.

![GitHub Star history](./docs/stars.svg)
