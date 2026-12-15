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

网站导出逻辑见[导出工具](../scripts/export-site.js)。独立站的静态资源和下载请求由[站点入口](../deploy/site/public.mjs)及[下载处理](../deploy/site/download.mjs)处理。家庭版下载仍受独立开关和服务绑定控制，默认关闭。

## 自动检查和 Star 趋势

[网站检查](../.github/workflows/check.yml)在原有触发范围内测试网页、导出工具、下载处理和星图。主分支预览只在内存中检查网页输出，不部署。

[星图更新任务](../.github/workflows/update.yml)沿用每天北京时间 07:00 的计划，实际运行可能延迟。手动运行默认仅预览。任务只更新 `docs/stars.svg`，数据未变或请求失败时保留旧图，不改动网站和安装包。星图使用公开的按日汇总数据，不能用来推断安装量或观看次数。
