# Kankan TV

**[Download the Android APK](https://github.com/aookapp/kankan/releases/download/v2.0.1/KankanCommunity-2.0.1.apk)** · [Release notes and checksums](https://github.com/aookapp/kankan/releases/latest) · [Player source](https://github.com/aookapp/kankan/tree/release/community) · [简体中文](README.md)

[![Kankan TV on a phone and a TV](./docs/screens/cover.jpg)](./docs/screens.en.md)

**Kankan TV is a free Android player for phones and TVs.** Add your own channels and return to the last one you watched. The Community edition starts with an empty list. The screenshots use sample channels.

## On a TV

Press **OK** to browse while the video stays on screen. **Up** and **Down** change channels. Large controls make channel numbers easier to read from the sofa. If your remote has no number keys, use the on-screen keypad.

<p align="center">
  <a href="./docs/screens/tv-large.png"><img src="./docs/screens/tv-large.png" width="48%" alt="Large channel numbers and a high-contrast selection in senior mode"></a>
  <a href="./docs/screens/tv-digits.png"><img src="./docs/screens/tv-digits.png" width="48%" alt="On-screen keypad with a preview of channel 12"></a>
</p>

## On a phone

Open **My Channels** to add a stream link, subscribe to an M3U playlist or import a file. Swipe up or down to change channels. Tap the heart to keep favorites together.

<p align="center">
  <a href="./docs/screens/phone-add.png"><img src="./docs/screens/phone-add.png" width="31%" alt="Add an individual stream, an M3U subscription or a file"></a>
  <a href="./docs/screens/phone-playing.png"><img src="./docs/screens/phone-playing.png" width="31%" alt="Portrait playback with the full-screen button at bottom right"></a>
  <a href="./docs/screens/phone-faves.png"><img src="./docs/screens/phone-faves.png" width="31%" alt="Favorite channels in a dedicated group"></a>
</p>

When live video cuts out, the player tries to reconnect and can switch to another stream for the same channel. You can also try streams manually without leaving the list.

**[Browse the full gallery](./docs/screens.en.md)** for landscape playback, alternate streams, aspect ratio controls and all five icons.

## Subscriptions

| File | Purpose |
| --- | --- |
| [cn.m3u](https://example.invalid/playlist.m3u) | National channels. Availability depends on your connection. |
| [hn.m3u](https://example.invalid/playlist.m3u) | Henan channels. Some streams require a specific carrier network. |
| [epg.xml](https://example.invalid/guide.xml) | Shared programme guide for today and tomorrow in Beijing time. |
| [regions.json](https://example.invalid/directory.json) | Regional and carrier directory. |

Existing subscriptions keep their addresses. To subscribe, open the file and copy its Raw URL into your player. Use only sources you have permission to access.

## Build and maintain

- [Player, generator and optional service](https://github.com/aookapp/kankan/tree/release/community). You can use the player without a server.
- [Subscription maintenance](./docs/maintenance.md) · [Maintenance history](https://github.com/aookapp/kankan/tree/archive/maintenance)

![GitHub Star history](./docs/stars.svg)
