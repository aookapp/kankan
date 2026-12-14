# 直播组件选型与开源声明

本版采用 VsTV 的历史开源实现作为部分播放策略的基础，解码和媒体加载使用 AndroidX Media3。客户端的检测与社区质量同步独立于播放器。项目与 VsTV、myTV 均无官方隶属关系。

## 复用边界

| 组件 | 检查结果 | 本版接入方式 |
| --- | --- | --- |
| [VsTV v2.2.3](https://github.com/vesaaa/vstv/tree/v2.2.3) | [MIT](player-deps/LICENSE-VSTV.txt)，标签对应 063982fd8e2afbf45f180644d05823770673bd2d | 将下列 Kotlin 逻辑移植到 Java，保留原声明 |
| [VsTV v2.8.6](https://github.com/vesaaa/vstv/releases/tag/v2.8.6) | 检查时该标签的源码归档仅含说明、许可证和文档脚本 | 支持 M3U 文件交换，未复制、反编译或内嵌该版 APK |
| [myTV stable](https://github.com/mytv-android/mytv-android/tree/stable) | AGPL-3.0，包含其他 MIT 声明 | 已移除外部播放器跳转，未并入其源代码或 APK |
| [M3UAndroid](https://github.com/oxyroid/M3UAndroid) | GPL-3.0，审查时已归档 | 未引入 |
| [AndroidX Media3 1.9.4](https://github.com/androidx/media/tree/1.9.4) | [Apache-2.0](player-deps/LICENSE-2.0.txt) | ExoPlayer、HLS、Progressive、RTSP/TCP，单播放器，启动后直接连接上次频道 |

## VsTV 移植记录

客户端延续 v2.2.3 的分组、频道和节目单分栏思路及播放策略，改写了 ClassicPanelScreen 和各列表的布局、焦点与交互。侧栏共用一个窗口和返回栈，直接读 ChannelGuide、GuideNow 与收藏状态。已删除重复的实体转换、未使用的旧触摸工具、回看占位和旧界面依赖。保留 MIT 版权与原许可（android/player-deps/LICENSE-VSTV.txt）。二维码使用 ZXing 3.5.3，仅在电视上手动打开手机管理时使用。

- [Media3VideoPlayer.kt](https://github.com/vesaaa/vstv/blob/v2.2.3/app/src/main/java/com/vesaa/mytv/ui/screens/leanback/video/player/Media3VideoPlayer.kt) → VsTvPlayback.java。沿用直播起播缓冲及解码器回退机制，为小内存电视调整缓存上限。默认构建使用系统解码。可选 FFmpeg 视频扩展独立配置，未接入 AV3A 或 UDP 组播。
- [VideoPlayerState.kt](https://github.com/vesaaa/vstv/blob/v2.2.3/app/src/main/java/com/vesaa/mytv/ui/screens/leanback/video/VideoPlayerState.kt) → VsTvPlayback.error。针对标准 Media3 错误码调整中文提示。
- [PanelChannelNoSelectScreen.kt](https://github.com/vesaaa/vstv/blob/v2.2.3/app/src/main/java/com/vesaa/mytv/ui/screens/leanback/panel/PanelChannelNoSelectScreen.kt) → VsTvPlayback.confirmDelay、LiveActivity。将协程防抖替换成 Handler 定时确认，支持四位数字、提前确认和取消。

VsTV 移植部分按原 MIT 许可提供，版权归 yaoxieyoulei 与 vesaaa 等原作者，许可全文随源码与 APK 保存。在设置中打开“关于”页面，选择“开源许可”。[依赖声明](player-deps/NOTICE.txt) 随包分发。[构件哈希](player-deps/artifacts.sha256) 供 Java 离线测试使用。未对仓库已有代码、订阅、台标、节目单或影音内容统一重新授权。

## 解码和显示

播放器使用 Media3 调用设备提供的解码器。普通线路以 SurfaceView 输出。个别 Android 8 手机播放超高清 HEVC 直播时，独立视频层可能出现绿紫色块或伴随整屏闪动。兼容显示通过 TextureView 交给应用窗口合成，按线路记忆。它不会安装第二个解码器，也不更改设备的显示或开发者选项。详见 [Android 输出类型](https://developer.android.com/media/media3/ui/surface)。

上游 [VsTV v2.2.3 依赖](https://github.com/vesaaa/vstv/blob/v2.2.3/app/build.gradle.kts#L179-L187) 包含 Jellyfin FFmpeg 扩展。其 [HEVC 恢复策略](https://github.com/vesaaa/vstv/blob/v2.2.3/app/src/main/java/com/vesaa/mytv/ui/screens/leanback/video/player/Media3VideoPlayer.kt#L804-L819) 会在特定异常时优先重试扩展解码器。上游另有 [mediax](https://github.com/vesaaa/mediax) 扩展，本项目未打包该扩展。

### 视频解码与字幕

- 系统解码沿用 Media3 的格式判断。用户可以针对当前线路选择自动、优先硬解或优先软解。播放器先检查实际格式、分辨率和设备能力。偏好与当前解码器的状态分别显示，切换视频解码不会改动音频处理。
- 只在明确的视频解码错误，或已有视频输入、持续播放仍未出首帧时，尝试一次备用解码。换线默认等 5 秒，支持 10、15 和 20 秒。同一线路的格式识别、首次显示切换与起播解码回退共用时间，播放后的持续缓冲另计。
- 软解连续两个 4 秒区间帧率偏低且明显丢帧时，自动模式先尝试同一条流的低清晰度。没有可用低档时可切至同台未试的线路。手动选择软解时仅提示。设备解码故障不参与线路扣分。
- 字幕由 Media3 的 SubtitleView 在可见画面内绘制。语言选择仅调整文字轨道。字幕内容、解码器信息和显示偏好不进入线路质量报告。详见 [Media3 轨道选择](https://developer.android.com/media/media3/exoplayer/track-selection)。

### 可选原生视频解码

为本机构建添加 `-FfmpegVideo` 可引入 [NextLib media3ext 1.9.1-0.11.0](https://github.com/anilbeesetti/nextlib/tree/v1.9.1-0.11.0)。下载和校验在 [resolve.ps1](player-deps/resolve.ps1) 完成，只接入视频渲染器。系统有合适的软件解码器时优先使用系统能力。FFmpeg 结束后替换其写入过的视频输出层，避免硬解重用已连接的缓冲队列，见 [上游问题 190](https://github.com/anilbeesetti/nextlib/issues/190)。

原生扩展会增加包体，4K 高码率软解可能造成掉帧、发热及 HDR 色彩变化。其 [第三方声明](player-deps/NOTICE-FFMPEG.txt) 随启用该扩展的 APK 一起打包，分发前请阅读 [许可范围](../LICENSING.md)。

### 按实际视频参数选择输出

- Android 8.0、8.1 非电视设备上的 HEVC 流，长边至少 3840、短边至少 2160 时尝试兼容输出。先读已选轨的输入格式，尺寸晚到时再用解码后尺寸复核。频道名、域名、地区和 HDR 标签均不参与判断。
- 用户明确选择的优先级最高。自动记录按线路摘要隔离，在真实视频首帧输出后才记住。自动记录最多 128 条，成功后保留 14 天，兼容启动失败后退回标准并暂缓 1 小时。后台换表先重新确认频道和源标识，再用当前下标，避免换到别的线路。
- 输出变化仅重建当前显示会话。仍然只有一个解码实例，不重复占用同台重试次数。兼容失败回退本身不计入网络评分，显示方式也不会进入社区报告。

上游 [VsTV 的显示选择](https://github.com/vesaaa/vstv/blob/v2.2.3/app/src/main/java/com/vesaa/mytv/ui/screens/leanback/video/VideoScreen.kt#L41-L75)区分 SurfaceView 和 TextureView，[分屏页面](https://github.com/vesaaa/vstv/blob/v2.2.3/app/src/main/java/com/vesaa/mytv/ui/screens/leanback/main/components/SplitPlaybackScreen.kt#L250-L258) 使用后者。[无视频帧监测](https://github.com/vesaaa/vstv/blob/v2.2.3/app/src/main/java/com/vesaa/mytv/ui/screens/leanback/video/player/Media3VideoPlayer.kt#L756-L819)针对播放中长期不出帧的情形。仍在连续出帧的显示闪动不会满足这个条件。上述 Android 8 选择规则来自本项目的设备验证。

## 图标与可选网络资源

- 启动图标、电视横幅和应用内标识使用同一组双眼和眨眼图形。部分播放与菜单图标由 [Lucide](https://lucide.dev/license) 0.468.0 转为 Android 矢量资源。适用声明随 APK 分发。
- [myTVlogo](https://github.com/mytv-android/myTVlogo) 为用户可选的外部台标来源，默认关闭。软件许可不覆盖台标、节目表、频道内容或第三方订阅。请先确认相应使用与再分发权限。
- 默认构建不含播放列表、节目单、地区目录和检测服务地址。启用自有订阅的步骤见 [构建说明](README.md)。
