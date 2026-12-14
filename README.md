<img src="./docs/icon.png" alt="看看TV" width="80" height="80">

# 看看TV

**上下换台，按数字找台，打开就接着看。** Android 6.0 及以上手机和电视共用一个安装包。

**[下载安卓通用版](https://github.com/aookapp/kankan/releases/download/v2.0.1/KankanCommunity-2.0.1.apk)**　·　[版本说明和校验文件](https://github.com/aookapp/kankan/releases/latest)　·　[播放器源码](https://github.com/aookapp/kankan/tree/release/community)　·　[English](README.en.md)

### 第一次使用

1. 找到黄色双眼图标的「看看TV」，打开「我的频道」。通用版不带频道，可以添加自己的直播链接、M3U 订阅，或导入本机文件。
2. 电视按确认键打开频道列表，上下键换台。输入台号可以直达。手机轻点画面选台，横屏后按返回退出全屏。
3. 家里长辈使用时，在设置里打开「长辈模式」，放大台号和按钮。遇到中断，播放器会先尝试恢复同一台。

### 订阅文件

| 文件 | 用途 |
| --- | --- |
| [cn.m3u](https://example.invalid/playlist.m3u) | 全国频道。实际可用性取决于线路和当前网络。 |
| [hn.m3u](https://example.invalid/playlist.m3u) | 河南频道。部分线路要求对应的运营商网络。 |
| [epg.xml](https://example.invalid/guide.xml) | 两份列表共用的节目单，按北京时间保留今天和明天。 |
| [regions.json](https://example.invalid/directory.json) | 省份和运营商目录。 |

使用现有订阅的播放器无需重新添加。首次订阅时，打开所需文件，复制 Raw 地址到播放器。请只使用有权访问的内容。

### 复刻与维护

- [自建播放器、订阅和质量服务](https://github.com/aookapp/kankan/tree/release/community)。可从自己的列表开始，单独使用播放器不要求有服务器。
- [维护订阅和检查更新](./docs/maintenance.md) · [维护记录](https://github.com/aookapp/kankan/tree/archive/maintenance)

![GitHub Star 趋势](./docs/stars.svg)
