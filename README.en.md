# Kankan TV

**[Download and setup (中文)](https://aookapp.github.io/kankan/)** · [Family guide (中文)](https://aookapp.github.io/kankan/family/) · [Direct APK download](https://github.com/aookapp/kankan/releases/download/v2.1.0/KankanCommunity-2.1.0.apk) · [Release notes and checksums](https://github.com/aookapp/kankan/releases/latest) · [Player source](https://github.com/aookapp/kankan/tree/release/community) · [简体中文](README.md)

[![Kankan TV on a phone and a TV](./docs/screens/cover.jpg)](./docs/screens.en.md)

**Kankan TV is a free Android player for TVs and phones.** Add your own channels and return to the last one you watched. The Community edition starts with an empty list. The screenshots use sample channels.

## Watching on a TV

Use **Up** and **Down** to change channels. Press **OK** to browse while the video stays visible. Press **Menu** to pause or return to the previous channel.

**New in 2.1.0** — Keep familiar channel numbers on this device, choose a primary playlist and combine matching channels in the same group. The player starts with your saved list and keeps it if a refresh fails. **帮爸妈设置** lets you save and restore the household’s text size, tuning direction and screen fit.

[Practice with the remote](https://aookapp.github.io/kankan/family/practice/?edition=community&icon=sun) · [Print a picture guide](https://aookapp.github.io/kankan/family/cards/?edition=community&icon=sun) (Chinese)

<p align="center">
  <a href="./docs/screens/tv-channels.png"><img src="./docs/screens/tv-channels.png" width="48%" alt="TV channel groups alongside the video"></a>
  <a href="./docs/screens/tv-menu.png"><img src="./docs/screens/tv-menu.png" width="48%" alt="Playback controls and the TV menu"></a>
</p>

## Set up the remote for your family

In **Settings**, turn on **Senior mode** for larger channel numbers and controls. Choose whether Up moves to a higher or lower channel number. If the remote has no number keys, use the on-screen keypad.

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
