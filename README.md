# 看看TV

**[官网下载与安装指南](https://aookapp.github.io/kankan/)**　·　[家庭公益站](https://aookapp.github.io/kankan/family/)　·　[直接下载 APK](https://github.com/aookapp/kankan/releases/download/v2.1.0/KankanCommunity-2.1.0.apk)　·　[版本说明和校验文件](https://github.com/aookapp/kankan/releases/latest)　·　[播放器源码](https://github.com/aookapp/kankan/tree/release/community)　·　[English](README.en.md)

[![看看TV 的手机播放页和电视选台界面](./docs/screens/cover.jpg)](./docs/screens.md)

**看看TV 是一款免费的安卓直播播放器，电视和手机都能用。** 添加频道后，再打开会优先回到上次看的台。通用版不内置频道，图中内容为模拟演示。

## 电视上，按熟悉的键就能换台

按**上下键**换台，按**确认键**打开频道列表。左边找台，右边的节目接着播。按**菜单键**可以暂停或回到上一个台。

**2.1.0 会在本机记住台号。** 第一次升级请核对常看的台号。以后隐藏其他台、重排或刷新列表，原来的号仍可用。打开「帮爸妈设置」，还能记住和恢复字号、换台方向和画面比例。

有多份订阅时，在「我的频道」选择主列表。同组同名的台可以共用备用线路。打开先用本机列表，后台刷新失败也能保留上次的频道。

[陪长辈练习遥控器](https://aookapp.github.io/kankan/family/practice/?edition=community&icon=sun)　·　[打印一张看图卡](https://aookapp.github.io/kankan/family/cards/?edition=community&icon=sun)

<p align="center">
  <a href="./docs/screens/tv-channels.png"><img src="./docs/screens/tv-channels.png" width="48%" alt="电视分组列表，左侧选择自然观察，右侧保留播放画面"></a>
  <a href="./docs/screens/tv-menu.png"><img src="./docs/screens/tv-menu.png" width="48%" alt="电视播放菜单中的换台、暂停与数字选台入口"></a>
</p>

## 让爸妈照着老习惯换台

打开**长辈模式**，台号和按键都会放大。按上键是加台还是减台，可以在**换台方向**里调。遥控器没有数字键，也能用屏幕键盘直接选台。

<p align="center">
  <a href="./docs/screens/tv-large.png"><img src="./docs/screens/tv-large.png" width="48%" alt="长辈模式下放大的台号、频道名和选中行"></a>
  <a href="./docs/screens/tv-digits.png"><img src="./docs/screens/tv-digits.png" width="48%" alt="屏幕数字键盘预览第 12 台长江纪行"></a>
</p>

直播中断时，播放器会先重连。还连不上，就尝试同一个台的备用线路。手动换线时，线路列表会留在屏幕上。

## 手机上，常看的台放在一起

打开**我的频道**，添加直播链接、M3U 订阅或本机播放列表。上下滑动换台，点亮爱心后，在**收藏**里就能找到喜欢的台。

<p align="center">
  <a href="./docs/screens/phone-add.png"><img src="./docs/screens/phone-add.png" width="23%" alt="我的频道，支持添加链接、M3U 订阅和本机列表"></a>
  <a href="./docs/screens/phone-playing.png"><img src="./docs/screens/phone-playing.png" width="23%" alt="手机竖屏播放和底部全屏键"></a>
  <a href="./docs/screens/phone-faves.png"><img src="./docs/screens/phone-faves.png" width="23%" alt="收藏分组里的常看频道"></a>
</p>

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
