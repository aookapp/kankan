# 维护官网和版本下载

主分支保存公开网页、操作卡、截图和 Star 趋势图。播放器的开发与构建见[源码分支](https://github.com/aookapp/kankan/tree/release/community)。通用版不内置频道。请勿把签名材料、私人配置或访问凭据提交到仓库。

## 对外入口

- [看看TV 下载页](https://kk.935999.xyz/)与[家庭公益站](https://kk.935999.xyz/family/)使用同一套页面。网站文件位于 `docs/`，其中 `family/` 包含跟练和打印页。
- [GitHub Releases](https://github.com/aookapp/kankan/releases/latest)保留正式安装包和两份校验文件。GitHub Pages 从 `docs/` 发布备用页面。独立站需要另行导出与部署，推送网页源码不会自动替换独立站安装包。
- 画面和图标的说明见[界面图册](screens.md)。图册及说明文档用于仓库阅读，导出工具只打包公开页面需要的文件。

## 更新通用版

1. 在源码分支完成构建和签名校验。把已验签的黄色通用版 APK、`SHA256SUMS.txt` 和 `CERTIFICATE-SHA256.txt` 放进同一个仓库外目录，目录中只放这三个文件。
2. 在 GitHub 发布该版本，下载并核对三份文件。同步更新[备用下载页](index.html)里的版本、链接、大小和 SHA-256，对照[中文首页](../README.md)和[英文首页](../README.en.md)的官网与备用下载链接。升级时仍要核对上一版签名证书指纹。
3. 使用 Node.js 22 或以上版本在仓库根目录运行以下命令。单元测试使用本地样例。若已设置 `KANKAN_RELEASE_APK` 指向正式 APK，测试会另外核对下载页的包名、大小和摘要。

```sh
npm ci --ignore-scripts
npm test
```

4. 导出到全新的仓库外目录。将示例中的输入路径和网址换成实际发布位置，二维码 PNG 应指向该网站首页。未提供 `--qr` 时页面不显示二维码。使用 `--cloudflare` 时目标应为站点根目录。

```sh
npm run site -- --release ../verified-community --output ../public-site --base-url https://kk.935999.xyz/ --qr ../site-qr.png --cloudflare
```

5. 审查导出结果后再单独部署。访问首页、公益站、跟练与打印页，实测安装包可下载、断点续传可用，核对文件大小、SHA-256 和签名证书指纹。保留上一个可用版本直至核验完成。若只是制作离线包，省略网址、二维码和平台选项，把整个输出目录一并交付。

黄色通用版的主按钮直接下载官网文件，下面的“GitHub 备用下载”指向同版本的签名附件。离线包只保留本地 APK。导出逻辑见[导出工具](../scripts/export-site.js)，站点由 [Worker 入口](../deploy/site/public.mjs)分派到[通用版下载](../deploy/site/download.mjs)和[公益版开关](../deploy/site/family.mjs)。

## 复刻时配置自己的入口

播放器只需要本地播放列表就能使用。要在自己的构建中显示官网，请在源码分支的构建流程中设置仓库普通变量 `KK_PUBLIC_FAMILY_URL`，或在本机构建时传入 `-PublicFamilyUrl`。格式示例为 `https://example.org/family/`。不要填入订阅、令牌或带查询参数的地址。留空会隐藏这两个网页入口。

## 公益版下载开关

在 Cloudflare 控制台打开 **Workers 和 Pages → 承载下载站的 Worker → 设置 → 变量和机密**。按 [Cloudflare 变量说明](https://developers.cloudflare.com/workers/configuration/environment-variables/)设置两个文本变量，保存并部署后生效。更换安装包无需改网页或重新编译应用。

| 变量 | 填写内容 |
|---|---|
| `FAMILY_APK_URL` | 允许公开的公益版 APK 的 HTTPS 直链。默认留空 |
| `FAMILY_DOWNLOAD_ENABLED` | 小写 `true` 开放，`false` 关闭。默认关闭 |

1. **开放**　先核实要发布的文件、来源和签名。填写稳定直链，再将开关改为 `true`。检查 `/family/` 显示“免费下载”，并从固定入口 `/family/download` 下载核对。
2. **更新**　将地址换成同一签名的新版直链并保存。用户和二维码继续使用原来的入口。
3. **关闭**　只改回 `false` 即可保留地址。关闭或清空地址后，按钮显示“暂未开放下载”，直接访问固定入口会返回 403。黄色通用版的两个下载渠道不受影响。

地址应指向站点以外的公开主机，使用标准 HTTPS 端口，无需登录。不要填分享预览页、原始订阅、含有凭据的链接或自用包。文件服务应返回 APK 类型或 `application/octet-stream`。支持同源跳转和 GitHub Releases 到官方附件服务的跳转，最多三次。若服务器不支持 HEAD 并返回 405 或 501，会尝试小范围读取。文件不可用或返回普通网页时，下载入口保持关闭。

Worker 不把上游地址写入用户页面，下载时会检查返回类型和 ZIP 文件头。这不替代发布前的签名核验。关闭入口不能撤回已保存的文件，也不能关闭托管方自己的公开直链。GitHub Pages 和离线网页没有这个动态开关。

### 站点部署

普通网页更新应使用 [Wrangler 配置示例](../deploy/site/wrangler.example.jsonc) 中的 `keep_vars: true`。将打包后的 Worker 放在 `site.mjs`，公开静态目录放在同级的 `www/`，复制配置示例为 `wrangler.jsonc` 并核对项目名称。不要在配置文件、发布参数或仓库里写入这两个变量的值，避免覆盖控制台设置或公开下载源。参考 [Cloudflare 的变量保留说明](https://developers.cloudflare.com/workers/wrangler/configuration/#source-of-truth)。

## 手机网页更新

四个页面都提供手机布局。更新样式或脚本时，给对应引用换一个短版本号，例如 `?v=211m2`。网页与脚本使用同一版本一起发布。导出器会检查本地资源，并在离线包中移除版本号。已经发布的安装包按版本号独立保存，避免用户拿到过期的样式或失效的下载地址。

上线前在窄屏和横屏各试一次。手机首页点「安装指南」应首先显示安卓手机，仍可切到电视。公益版页头可直达版本说明。遥控器练习按确认、上、确认、返回走一遍，看图卡应能逐步放大查看并保留整张打印。

## 自动检查和 Star 趋势

[网站检查](../.github/workflows/check.yml)在原有触发范围内测试网页、导出工具、下载处理和星图。主分支预览只在内存中检查网页输出，不部署。

[星图更新任务](../.github/workflows/update.yml)沿用每天北京时间 07:00 的计划，实际运行可能延迟。手动运行默认仅预览。任务只更新 `docs/stars.svg`，数据未变或请求失败时保留旧图，不改动网站和安装包。星图使用公开的按日汇总数据，不能用来推断安装量或观看次数。
