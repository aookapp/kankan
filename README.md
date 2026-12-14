# Kankan · 看看聚合

[English](README.en.md)

<img src="https://github.com/aookapp/kankan/raw/v2.0.0/android/res/mipmap-xxxhdpi/ic_launcher.png" width="64" height="64" align="left" alt="看看TV 黄色双眼">

**[下载看看TV 2.0.0 安卓通用版](https://github.com/aookapp/kankan/releases/download/v2.0.0/KankanCommunity-2.0.0.apk)**  ·  [安装说明与校验文件](https://github.com/aookapp/kankan/releases/tag/v2.0.0)  ·  [播放器源码](https://github.com/aookapp/kankan/tree/release/community)

Android 6.0 及以上手机和电视共用。通用版不带频道，打开“我的频道”添加直播链接或 M3U 订阅。遥控器按确认键选台、上下键换台，长辈模式可放大台号和按钮。

Kankan 根据一份频道模板生成两份 M3U 播放列表和一份 XMLTV 节目单。可在本地运行，也可以通过 GitHub Actions 定时更新。程序处理链接和节目元数据，不托管音视频。

## 选择播放列表

| 文件 | 用途 | 注意事项 |
| --- | --- | --- |
| `cn.m3u` | 面向全国的通用列表 | 按频道去重，每个频道最多保留 5 个地址。未逐条检查可播放性。 |
| `hn.m3u` | HN 移动网络列表 | 包含手动维护的 `ss.m3u`，可选远程检查候选地址。结果受运行环境的网络影响。 |
| `epg.xml` | 两份列表共用的节目单 | 默认保留北京时间今天和明天的节目。部分频道可能没有节目数据。 |

在支持 M3U 的播放器中导入文件或填写对应的 Raw 链接。以自行部署到 GitHub 的仓库为例，替换下面的所有者、仓库名和分支名。

```text
https://raw.githubusercontent.com/OWNER/REPO/main/cn.m3u
https://raw.githubusercontent.com/OWNER/REPO/main/hn.m3u
https://raw.githubusercontent.com/OWNER/REPO/main/epg.xml
```

播放列表首行的 `x-tvg-url` 指向节目单。若播放器无法自动识别，手动填入第三个链接。若只有部分频道无法播放，请在目标网络下核对来源和访问权限。

## 本地运行

使用 Node.js 22 或 24 和 npm。在仓库根目录执行以下命令，先检查现有文件。

```sh
npm ci
npm test
npm run validate
```

更新前请检查下方的来源和节目单配置。以下命令联网读取上游数据，先在临时目录生成三份文件。全部校验通过后才替换原文件。请先保存手工修改。

```sh
npm run update
```

也可以从仓库根目录执行 `npm run validate -- <目录>`，将占位符替换为输出目录。校验通过只能说明文件满足程序检查的规则，不能保证每个地址都能在播放器中打开。

如需在不覆盖仓库文件的情况下试运行，请先切换到空的输出目录，按顺序执行下列命令。将 `/path/to/kankan` 替换为安装好依赖的仓库绝对路径。

```sh
node /path/to/kankan/scripts/index-hn.js
node /path/to/kankan/scripts/index-cn.js
node /path/to/kankan/scripts/epg-merge.js
node /path/to/kankan/scripts/validate.js .
```

### HN 可选远程检查

默认不向测活服务发送候选地址。只有同时配置 `TENCENT_API_URL` 和 `KANKAN_PROBE_TOKEN` 才启用检查。本地使用进程环境变量，GitHub Actions 使用同名仓库 Secrets。启用后，脚本会把需检查的候选 URL 和令牌发送到指定服务。请使用可信的 HTTPS 服务，确认有权共享这些链接，尤其注意带鉴权参数的地址。

## 从模板到节目单

1. 在 [scripts/template.txt](scripts/template.txt) 中按播放顺序列出频道。以 `#` 开头的行定义分组，以 `//` 开头的行是注释。先用几个频道测试匹配结果。

   ```text
   #央视
   CCTV1
   CCTV5
   CCTV5+
   // 以下为地方频道
   #卫视
   湖南卫视
   ```

2. 检查 [全国脚本](scripts/index-cn.js) 和 [HN 脚本](scripts/index-hn.js) 中的 `TASKS`，按优先级排列有权使用的来源。按需在根目录 `ss.m3u` 添加 HN 列表的自定义条目。频道名称仍需匹配模板。
3. 用 [alias.js](scripts/alias.js) 将播放列表中的不同叫法映射到模板名称。用 [blocklist.js](scripts/blocklist.js) 按 URL 子串排除不需要的地址。若误删了频道，请检查过滤词是否过宽。
4. [epg-merge.js](scripts/epg-merge.js) 读取 XML 或 gzip 压缩的 XMLTV 数据，按频道和日期取首个有数据的来源。后续来源补齐缺失的频道日期组合，不会填补已有日期中的单个时段。脚本用 `opencc-js` 将节目内容转为简体，并用 `AD_KEYWORDS` 清理指定文本。若需保留昨天的节目，将 `INCLUDE_YESTERDAY` 设为 `true`。
5. 自行部署时，将两份播放列表脚本中的 `CUSTOM_EPG` 改为自己发布的 `epg.xml` 地址。重新生成后检查两份列表的首行。

运行 `node scripts/remote-check.js` 可以用空列表验证服务授权。两个配置均留空时跳过检查。只配置一项、认证失败或返回格式错误时，本次更新停止，保留旧文件。

## 定时维护

[更新工作流](.github/workflows/update.yml) 计划每天 23:00 UTC（北京时间次日 07:00）运行。也可在 GitHub 的 **Actions → Update IPTV → Run workflow** 手动触发。自行部署需启用 Actions，并允许更新工作流写入目标分支。排查失败时，先在任务日志中区分来源请求失败、文件校验失败和提交失败。

## 代码与数据权限

代码、第三方播放地址、频道标志、节目单和音视频内容的权利归属可能不同。公开可访问不代表取得再分发授权。请仅使用和发布获授权的数据，遵守来源条款和地区限制。请勿将含私人凭据的订阅地址写入公开仓库、日志或生成文件。

## 家庭网络质量排序

[安卓检测端](android/README.md) 支持本地轮询、静音试播和导出。需要把家庭试播结果用于河南列表时，可部署[单家庭统计服务](server/README.md)。配置可选的 Actions Secrets `KANKAN_HOME_URL` 和 `KANKAN_HOME_READ_TOKEN` 后，近七天最新一次家庭试播成功的地址优先参与排序。手机写入令牌只用于手机和统计服务。全国列表不读取家庭报告。
