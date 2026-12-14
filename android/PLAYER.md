# 直播组件选型与开源声明 · 1.5

本版采用 VsTV 的历史开源实现作为部分播放策略的基础，解码和媒体加载使用 AndroidX Media3。原有检测与家庭服务继续独立运行。项目与 VsTV、myTV 均无官方隶属关系。

## 复用边界

| 组件 | 检查结果 | 本版接入方式 |
| --- | --- | --- |
| [VsTV v2.2.3](https://github.com/vesaaa/vstv/tree/v2.2.3) | [MIT](player-deps/LICENSE-VSTV.txt)，标签对应 063982fd8e2afbf45f180644d05823770673bd2d | 将下列 Kotlin 逻辑移植到 Java，保留原声明 |
| [VsTV v2.8.6](https://github.com/vesaaa/vstv/releases/tag/v2.8.6) | 检查时该标签的源码归档仅含说明、许可证和文档脚本 | 支持 M3U 文件交换，未复制、反编译或内嵌该版 APK |
| [myTV stable](https://github.com/mytv-android/mytv-android/tree/stable) | AGPL-3.0，包含其他 MIT 声明 | 仅使用公开的 mytv://play 和 mytv://add 应用间接口，未并入其源代码或 APK |
| [M3UAndroid](https://github.com/oxyroid/M3UAndroid) | GPL-3.0，审查时已归档 | 未引入 |
| [AndroidX Media3 1.9.4](https://github.com/androidx/media/tree/1.9.4) | [Apache-2.0](player-deps/LICENSE-2.0.txt) | ExoPlayer、HLS、Progressive，用户主动选台后才创建引擎 |

## VsTV 移植记录

1.5 将 v2.2.3 的 ClassicPanelScreen、分组列表、频道列表、节目单、自动收起、主题与必要的数据实体直接作为 Kotlin 源码引入 android/vstv/src。保留 MIT 版权与原许可（android/player-deps/LICENSE-VSTV.txt）。VsPanel 负责桥接 Kankan 的频道、收藏和节目单。没有引入上游的私有组件、安装器、系统自启、常驻配置服务、界面预览或回看入口。手机扫码在用户发起时启用单独的限时会话，二维码使用 ZXing 3.5.3。


- [Media3VideoPlayer.kt](https://github.com/vesaaa/vstv/blob/v2.2.3/app/src/main/java/com/vesaa/mytv/ui/screens/leanback/video/player/Media3VideoPlayer.kt) → VsTvPlayback.java。沿用直播起播缓冲及解码器回退机制，为小内存电视调整缓存上限。不内置 FFmpeg、AV3A、UDP 组播或其他原生扩展。
- [VideoPlayerState.kt](https://github.com/vesaaa/vstv/blob/v2.2.3/app/src/main/java/com/vesaa/mytv/ui/screens/leanback/video/VideoPlayerState.kt) → VsTvPlayback.error。针对标准 Media3 错误码调整中文提示。
- [PanelChannelNoSelectScreen.kt](https://github.com/vesaaa/vstv/blob/v2.2.3/app/src/main/java/com/vesaa/mytv/ui/screens/leanback/panel/PanelChannelNoSelectScreen.kt) → VsTvPlayback.confirmDelay、LiveActivity。将协程防抖替换成 Handler 定时确认，支持四位数字、提前确认和取消。

VsTV 移植部分按原 MIT 许可提供，版权归 yaoxieyoulei 与 vesaaa 等原作者，许可全文随源码与 APK 保存。在应用中选择“更多 → 关于与开源许可 → 开源许可”。[依赖声明](player-deps/NOTICE.txt) 和 [构件哈希](player-deps/artifacts.sha256) 随包分发。未对仓库已有代码、订阅、台标、节目单或影音内容统一重新授权。

## 可选网络资源

[myEPG](https://github.com/mytv-android/myEPG) 提供节目单，[myTVlogo](https://github.com/mytv-android/myTVlogo) 使用 main 分支的台标目录。[iptv-api](https://github.com/mytv-android/iptv-api) 提供综合清单与网页入口；[地方卫视](https://github.com/mytv-android/China-TV-Live-M3U8) 使用 main/iptv.m3u。[北京台](https://github.com/mytv-android/BRTV-Live-M3U8) 原始链接已失效，检查时其替代清单只有占位符，未作为直播放入。没有将这些外部订阅、图标和节目单打包进安装文件。各数据提供者的使用及再分发条件独立于播放器代码许可。
