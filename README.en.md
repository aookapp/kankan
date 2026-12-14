<img src="./docs/icon.png" alt="看看TV" width="80" height="80">

# Kankan TV

**Browse with the remote, enter a channel number, or resume the last channel.** One APK supports Android 6.0 and later on phones and TVs.

**[Download the Android APK](https://github.com/aookapp/kankan/releases/download/v2.0.1/KankanCommunity-2.0.1.apk)** · [Release notes and checksums](https://github.com/aookapp/kankan/releases/latest) · [Player source](https://github.com/aookapp/kankan/tree/release/community) · [简体中文](README.md)

### First use

1. Find the yellow icon labeled 看看TV. The Community edition starts without channels. In My Channels, enter a stream URL, subscribe to an M3U playlist or import a file.
2. Press OK on a TV remote to browse. Change channels with Up and Down or enter a channel number. On a phone, tap to browse and press Back to leave full screen.
3. Use the large controls option in Settings for larger buttons and channel numbers. If playback stops unexpectedly, the player first tries to recover the current channel.

### Subscriptions

| File | Purpose |
| --- | --- |
| [cn.m3u](https://example.invalid/playlist.m3u) | National channels. Availability depends on your connection. |
| [hn.m3u](https://example.invalid/playlist.m3u) | Henan channels. Some streams require a specific carrier network. |
| [epg.xml](https://example.invalid/guide.xml) | Shared programme guide for today and tomorrow in Beijing time. |
| [regions.json](https://example.invalid/directory.json) | Regional and carrier directory. |

Existing subscriptions keep their addresses. To subscribe, open the file and copy its Raw URL into your player. Use only sources you have permission to access.

### Build and maintain

- [Player, generator and optional service](https://github.com/aookapp/kankan/tree/release/community). You can use the player without a server.
- [Subscription maintenance](./docs/maintenance.md) · [Maintenance history](https://github.com/aookapp/kankan/tree/archive/maintenance)

![GitHub Star history](./docs/stars.svg)
