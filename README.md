# 看看TV

**[下载安卓通用版](https://github.com/aookapp/kankan/releases/download/v2.0.1/KankanCommunity-2.0.1.apk)**　·　[版本说明和校验文件](https://github.com/aookapp/kankan/releases/latest)　·　[播放器源码](https://github.com/aookapp/kankan/tree/release/community)　·　[English](README.en.md)

[![看看TV 的手机播放页和电视选台界面](./docs/screens/cover.jpg)](./docs/screens.md)

**看看TV 是一款免费的安卓直播播放器，手机和电视都能用。** 添加频道后，再打开会优先回到上次看的台。通用版不内置频道，图中内容为模拟演示。

## 电视上，按熟悉的键就能换台

按**上下键**换台，按**确认键**打开频道列表，选台时还能看到正在播的画面。家里长辈看不清台号，可以在设置中打开**长辈模式**。遥控器没有数字键，也能用屏幕键盘直接选台。

<p align="center">
  <a href="./docs/screens/tv-large.png"><img src="./docs/screens/tv-large.png" width="48%" alt="长辈模式下放大的台号、频道名和选中行"></a>
  <a href="./docs/screens/tv-digits.png"><img src="./docs/screens/tv-digits.png" width="48%" alt="屏幕数字键盘预览第 12 台长江纪行"></a>
</p>

## 手机上，常看的台放在一起

打开**我的频道**，添加直播链接、M3U 订阅或本机播放列表。上下滑动换台，点亮爱心后，在**收藏**分组里就能找到喜欢的频道。

<p align="center">
  <a href="./docs/screens/phone-add.png"><img src="./docs/screens/phone-add.png" width="31%" alt="我的频道，支持添加链接、M3U 订阅和本机列表"></a>
  <a href="./docs/screens/phone-playing.png"><img src="./docs/screens/phone-playing.png" width="31%" alt="手机竖屏播放和底部全屏键"></a>
  <a href="./docs/screens/phone-faves.png"><img src="./docs/screens/phone-faves.png" width="31%" alt="收藏分组里的常看频道"></a>
</p>

直播突然中断，播放器会先重连当前频道。有备用线路时，它会尝试同台换线。手动切换线路后，列表也会留在原处。

**[查看完整界面图册](./docs/screens.md)**，了解横屏播放、切换线路、画面比例和五款桌面图标。

## 订阅文件

| 文件 | 用途 |
| --- | --- |
| [cn.m3u](https://example.invalid/playlist.m3u) | 全国频道。实际可用性取决于线路和当前网络。 |
| [hn.m3u](https://example.invalid/playlist.m3u) | 河南频道。部分线路要求对应的运营商网络。 |
| [epg.xml](https://example.invalid/guide.xml) | 两份列表共用的节目单，按北京时间保留今天和明天。 |
| [regions.json](https://example.invalid/directory.json) | 省份和运营商目录。 |

使用现有订阅的播放器无需重新添加。首次订阅时，打开所需文件，复制 Raw 地址到播放器。请只使用有权访问的内容。

## 复刻与维护

- [自建播放器、订阅和质量服务](https://github.com/aookapp/kankan/tree/release/community)。可从自己的列表开始，单独使用播放器不要求有服务器。
- [维护订阅和检查更新](./docs/maintenance.md) · [维护记录](https://github.com/aookapp/kankan/tree/archive/maintenance)

![GitHub Star 趋势](./docs/stars.svg)
