# 看看TV

[English](README.en.md) · [Android 构建](android/README.md) · [播放器来源](android/PLAYER.md) · [许可范围](LICENSING.md)

[![看看TV 的手机播放页和电视选台界面](./docs/screens/cover.jpg)](./docs/screens.md)

**看看TV 是一款免费的安卓直播播放器，电视和手机都能用。** 添加频道后，再打开会优先回到上次看的台。通用版不内置频道，图中内容为模拟演示。

## 电视上，按熟悉的键就能换台

按**上下键**换台，按**确认键**打开频道列表。左边找台，右边的节目接着播。按**菜单键**可以暂停或回到上一个台。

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

## 自己搭建和维护

只用播放器不需要自建服务器。仓库还提供 M3U 与 XMLTV 生成工具，以及可选的检测报告服务。请只使用有权访问和处理的来源。

| 目的 | 操作 |
| --- | --- |
| 在设备上看片 | 安装黄色双眼的「看看TV」，在“我的频道”粘贴直播或 M3U 订阅地址，也可导入本机文件。 |
| 生成自己的列表 | 复制示例配置到仓库外，填写来源，运行 `npm run update`。 |
| 打包带列表的客户端 | 用 `-Edition Custom -ProfileDir` 指向生成结果，详见 [打包步骤](android/README.md)。 |
| 提供在线更新 | 将经过授权的输出放到自己的 HTTPS 站点，构建时设置 `subscriptionBase`。 |
| 测速或运营地区目录 | 本机测速不需要后台。地区识别和自动共享线路质量需要单独配置[服务](server/README.md)。 |
| 只更新节目单 | 在本机维护台点“更新节目单”，按北京时间合并今天和明天的节目，不改频道和播放地址。 |
| 用浏览器维护多份订阅 | 打开[本机维护台](MAINTENANCE.md)，修改输入、查看黑名单命中和生成预览。 |

## 安装和更新

在仓库的 **Releases** 下载带正式签名的 `KankanCommunity` 安装包。桌面上显示为黄色双眼的「看看TV」。Android 6.0 及以上的手机、电视共用一份。首次打开后，在“我的频道”添加自己有权使用的直播链接或 M3U。日常观看不要求自建服务器。测试版与正式版的证书不同，请先保留原始订阅和设置。

开启系统 VPN 时，公开频道沿用系统当前网络。运营商专网频道需要相应的本地网络。VPN 开启期间不把出口地区当作运营商接入凭据，也不进行线路测速和质量上传。遇到部分台不能播时，先在“画面与声音”试同台其他可用线路。

| 桌面名称 | 默认图标 | 打开之后 |
| --- | --- | --- |
| **看看TV** | <img src="android/res/mipmap-xxxhdpi/ic_launcher.png" width="44" height="44" alt="黄色双眼"> | 公开通用版。先到“我的频道”添加自己的内容。 |
| **看看电视** | <img src="android/res/mipmap-xxxhdpi/ic_launcher_wink.png" width="44" height="44" alt="橙色眨眼"> | 打包时配置了频道，打开即可从列表选台。 |

两个版本独立安装。“设置 → 应用图标”支持切换，恢复默认时回到各自的图标。自行添加频道不会改变桌面名称。

### 给维护者

| 需要 | 操作 |
| --- | --- |
| 生成通用 APK | [社区版构建和本机签名](android/COMMUNITY_RELEASE.md)。仓库构建只生成未签名文件，安装包由维护者在本机签名。 |
| 融合播放列表与两天节目单 | [内容处理容器](deploy/content/README.md)。挂载独立配置和输出目录，支持不联网的演练。 |
| 部署质量服务 | [服务容器](server/deploy/README.md)。可单独运行，也可准备一台不接收写入的备用主机。 |
| 保留和验证备份 | [质量库加密同步](server/deploy/SYNC.md)。主机单写，备用机只保存密文，恢复私钥离线保管。 |

## 给家人看的操作说明

| 想做什么 | 怎么操作 |
| --- | --- |
| 选台 | 电视按确认键。手机竖屏轻点画面，横屏轻点后选“频道”。 |
| 连续试台 | 选台、搜索、换线路后列表保持打开。按返回退一级，点右上角关闭键收起。 |
| 花屏或闪动 | 进入“画面与声音 → 兼容显示”。只记住当前线路，可以切回。 |
| 换线路 | “全国 · 2/4”表示当前是第 2 条，共 4 条。换线默认等 5 秒，可在“画面与声音”调整。 |
| 有声音没画面 | 在“画面与声音 → 视频解码”试“优先软解”。卡顿时切回自动。 |
| 换字幕 | 有独立字幕的频道会显示“字幕”，可以换语言或关闭。 |
| 看进度 | 竖屏白线显示节目已播进度。没有节目单时隐藏时间，按钮位置保持不变。 |
| 自动共享 | 配置了社区服务的版本可选择“同意并自动共享”。连接 Wi-Fi 后自动检测和上传，无需绑定。可在“设置 → 更多设置 → 网络检测”关闭。 |
| 找设置 | 齿轮直达设置，三横线打开菜单。“画面与声音”用滑杆图标。 |
| 直播中断 | 手机点“重试”，电视按确认。默认先恢复本台，持续约 30 秒仍中断时，倒计时 5 秒再换台。返回可取消，也可在“设置 → 画面与声音”关闭。 |
| 换台 | 默认 ↑ 加台、↓ 减台。手机可以上下滑。需要相反方向时，在“设置 → 换台方向”修改。 |
| 输入台号 | 直接按遥控器数字键。没有数字键时，选“菜单 → 数字选台”，输入后看一眼台名，再按“播放”。手机可点左上角台号。 |
| 字太小 | 打开“设置 → 长辈模式”。只看喜欢的台，可以另外开启“仅看收藏”。 |
| 不想看某台 | 手机点划线眼睛图标，电视可按红键或从菜单选“屏蔽本台”。误按时立即点“撤销”或按电视返回键。 |
| 恢复屏蔽 | 在“设置 → 已屏蔽频道”选一台或全部恢复。配置了官方线路规则的版本还可单独启用“订阅官方黑名单”。 |
| 看线路 | “画面与声音 → 切换线路”可看本地、全国、咪咕和其他来源。先参考本机实际播放，失败后自动尝试同台备用线路。 |
| 开机接着看 | 支持自动启动的电视可开启“设置 → 开机自动播放”。系统限制和待机唤醒情况见 [电视说明](android/README.md)。 |
| 检查更新 | 已接入更新服务的版本，在设置的“关于”页面选择“检查更新”查看版本，按需下载。 |
| 更换图标 | 打开“设置 → 应用图标”，从五款图标中选择，也可以恢复默认。 |

首次使用默认版时，在“我的频道”添加有权观看的内容。单个节目的 M3U8 地址选“添加直播链接”，包含多台的 M3U 地址选“添加 M3U 订阅”。电视可以通过同一可信局域网配对手机输入，保存前需在电视上确认。

播放时可在“画面与声音”选择显示比例、可用画质和音量均衡。双指张开等比占满，合拢恢复原比例。个人频道不进入测速或回传。订阅更新不中断正在播放的节目，更新失败沿用本机缓存。[详细操作与构建](android/README.md)

## 离线试跑

使用 Node.js 22 或更高版本。安装依赖后，下面的示例仅读取 [examples](examples) 的虚构输入，不需要账号或真实订阅。示例域名用于测试格式，不提供直播。

```sh
npm ci --ignore-scripts
npm test
npm run example
npm run validate -- out/example
```

输出目录默认是 `out/example`。如已指定环境变量 `KANKAN_OUTPUT`，请改用 `npm run validate`。示例不会覆盖已有的不同内容。

## 替换为自己的来源

可从 [config/example.json](config/example.json) 开始。最小配置只要一个 `cn` 分组。将下面的 JSON 存在仓库外，例如 `../inputs/sources.json`，将自己的 M3U 文件放在同一目录。

```json
{
  "playlists": {
    "cn": [{ "file": "channels.m3u" }]
  }
}
```

```powershell
$env:KANKAN_CONFIG = "../inputs/sources.json"
$env:KANKAN_OUTPUT = "../generated"
npm run update
npm run validate
```

Linux 或 macOS 终端使用 `export KANKAN_CONFIG=../inputs/sources.json` 和 `export KANKAN_OUTPUT=../generated` 设置同名变量。也可在运行环境注入 `KANKAN_CONFIG_JSON`，两个配置入口只设置一个。文件路径相对配置文件所在目录解析，内联 JSON 的路径相对当前工作目录解析。

- `cn` 对应 `cn.m3u`，`hn` 对应 `hn.m3u`。可单独设置任意一组，支持 M3U 和带分组的 TXT。同名频道的多条线路会保留。
- 每项输入只能选 `file` 或 `url`。在线示例为 `{"url":"https://example.org/channels.m3u","headers":{"User-Agent":"ExamplePlayer/1.0"}}`。请遵守提供方的许可、网络范围与请求条件。
- `epg` 接受 XMLTV 或 gzip 文件，生成 `epg.xml`。可用 `epgUrl` 写入播放列表头部。未配置节目单时只生成播放列表。
- 多份节目单按配置顺序填补空档，时间重叠时优先保留先前已选的完整节目。使用 `"epgWindow": "current"` 限定北京时间今天和明天，也保留跨零点仍未播完的节目。额外频道名称写入 `epgChannels`，不需要添加播放地址。
- 默认每个输入都必须有效。仅对可缺失的来源设置 `"optional": true`。生成器先校验整批文件，再替换已有结果。下载、解析或写入失败会报错，避免发布不完整的文件。
- 可选 `aliases`、`blocklist`、`template` 和 `ranking` 的格式见 [配置解析](scripts/config.js) 与 [测试](tests/update.test.js)。默认不调用家庭报告或远程检测。启用远程检测会把待检地址交给配置的服务。
- 为输入、输出和源码使用不同目录。无配置的 `npm run update` 会退出。运行日志显示统计与输入序号，不打印来源详情。

## 一个入口管理地区

需要地区列表时，参照 [config/regions.example.json](config/regions.example.json) 填写省份代码、运营商、唯一标识、清单地址和允许的媒体来源。每个省份与运营商组合对应一份清单。`id` 必须与文件名一致，例如 `demo-yd` 对应 `/local/demo-yd.m3u`。`origins` 填媒体源站的协议、主机和可选端口。`userAgent` 是对外可见的公开请求头，不能填写凭据。

```powershell
$env:KANKAN_CONFIG = "config/regions.example.json"
$env:KANKAN_OUTPUT = "../generated-regions"
npm run regions
npm run validate
```

地区数据要求显式指定仓库外的输出目录。也可将 `regions` 放进含 `playlists` 的配置，用 `npm run update` 一次生成。生成的 `regions.json` 含地区清单 URL 和媒体来源摘要，**拿到文件的人能看到清单 URL**。它不会代替网络接入授权，也不会把各省频道正文转存到仓库。客户端只取已选择的地区和适用的通用列表，识别失败时可手选或导入。

## 自定义项目主页

在自用或定制版的外部 `android.json` 中设置 `"projectRepository": "example/player"`，把示例替换为已公开的 GitHub 仓库名。设置中“关于”页面的“项目主页”支持手机打开和电视扫码。不填就不显示该入口。二维码在设备上生成。

## 分发前检查

公开源码请从干净的提交导出并检查文件清单。分支仍然继承历史，不能隐藏曾提交过的内容。不要上传自用配置、真实清单、节目表、报告、私钥或自用安装包。软件许可和内容授权是两件事。第三方许可及本仓原创部分的授权状态见 [LICENSING.md](LICENSING.md)。

![GitHub Star 趋势](./docs/stars.svg)
