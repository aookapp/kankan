# 许可范围与分发

## 播放器

[VsTV v2.2.3](https://github.com/vesaaa/vstv/tree/v2.2.3) 的[原许可](https://raw.githubusercontent.com/vesaaa/vstv/v2.2.3/LICENSE)为 MIT。许可允许使用、复制、修改、合并、发布、分发、再许可及销售其覆盖的代码，未要求公开修改后的全部源码。再分发原软件或实质部分时，保留两位权利人的版权和许可全文。原许可中的免责声明一并保留。

- Copyright (c) 2020-PRESENT yaoxieyoulei
- Copyright (c) 2026 vesaaa (vstv fork)

项目在 [LICENSE-VSTV.txt](android/player-deps/LICENSE-VSTV.txt) 包含原文。改动包括选台面板、遥控器交互、数字选台、缓冲与错误处理，具体路径见 [改造记录](android/PLAYER.md)。应用的“设置 → 关于看看电视 → 开源许可”可查看第三方声明。

[AndroidX Media3](https://github.com/androidx/media/tree/1.9.4)、Compose、OkHttp、ZXing 等组件适用 [Apache License 2.0](android/player-deps/LICENSE-2.0.txt)。再分发时按其第 4 条保留许可和适用声明，修改受许可覆盖的文件时标注改动。图标来源及各自条款见 [NOTICE.txt](android/player-deps/NOTICE.txt)。本项目未使用其他播放器的 APK 作为组件。

## 可选视频解码扩展

默认构建只调用设备的视频解码器。开启 `-FfmpegVideo` 的构建额外包含 [NextLib media3ext](https://github.com/anilbeesetti/nextlib/blob/v1.9.1-0.11.0/LICENSE) 及其 FFmpeg 等原生依赖。该构件采用 GPL-3.0，另见 [组件与许可原文](android/player-deps/NOTICE-FFMPEG.txt)。应用的开源许可页也会显示该文件。

对外提供带扩展的安装包之前，应单独核对整个组合的许可兼容性、相应源码、构建材料与声明。仅保留 VsTV 的 MIT 声明不足以覆盖这些组件。本项目未为原创代码新增授权。

## 生成器与服务

- Node 依赖由 [package-lock.json](package-lock.json) 指定。已锁定版本的包声明为 opencc-js（MIT 和 Apache-2.0）、saxes（ISC）、xmlchars（MIT）。分发包含依赖的成品时，按实际包含的软件和数据保留相应声明。
- 可选地区数据库使用上游数据时，须另行核实数据许可并随数据保留适用声明。源代码包不附带地区数据库或用户报告。
- 播放器软件许可不提供商标、频道、节目单、台标、媒体文件、直播信号或第三方订阅的传播授权。下载、打包和分发前需分别确认权利。

## 原创代码

本仓库暂未为全部原创代码指定统一的开源许可。第三方组件的原许可继续有效，其范围不自动扩展到其他文件。未经相应权利人授权，不要将整仓标为 MIT 或按其发布。项目维护者决定开放的范围和条款后，应在正式发布前补充适用的项目许可。
