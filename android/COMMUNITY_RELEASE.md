# 看看TV 社区版发布

公开发行包的名称为「看看TV」，默认图标是黄色双眼。使用 `app.kankantv.player.community`，支持 Android 6.0 及以上手机和电视。安装后从“我的频道”添加自己的直播链接、M3U 订阅或导入文件。默认包使用设备提供的解码器，不附送频道、节目表、报告服务、自用更新站点或可选 FFmpeg 扩展。

推送到 `release/` 开头的开发分支时，仓库检查流程使用 Windows runner 执行通用包构建，未签名包保留 7 天。下载后须核对构建提交及 SHA-256，再按本文步骤完成本机签名。公开分发只使用验签成功的成品。

## 构建未签名包

在 Windows 上使用 PowerShell 7.2 以上、JDK 17、Gradle 8.7、Android SDK Platform 35 和 Build Tools 35.0.0。将 `JAVA_HOME` 和 `ANDROID_HOME` 指向对应工具，将 Gradle 加入当前终端的可执行路径。以下命令在仓库根目录运行。所有输出留在仓库外。

```powershell
$root = Join-Path $env:RUNNER_TEMP 'community'
$tools = @{
    JdkHome = $env:JAVA_HOME
    BuildTools = Join-Path $env:ANDROID_HOME 'build-tools/35.0.0'
}
./android/ci-community.ps1 @tools -ArtifactsRoot "$root/work" -OutputDir "$root/unsigned"
```

本机执行时将 `$root` 改为新的本机构建目录。若需要指定 Gradle，增加 `-Gradle` 和 `gradle.bat` 的完整路径。CI 只归档 `unsigned` 内的两个文件。

| 文件 | 用途 |
| --- | --- |
| `KankanCommunity-<版本>-unsigned.apk` | 交给维护者本地签名，不能直接安装 |
| `SHA256SUMS.txt` | 未签名 APK 的 SHA-256 摘要 |

构建脚本只选择 Community，校验包名、版本、最低及目标 SDK、文件对齐、第三方声明和资源清单。请勿把签名证书库、密码文件、私有配置或自用安装包放进 CI、仓库、日志和发布附件。普通 `build.ps1` 默认创建的本地测试签名不可用于正式发布。

## 无密钥验证

从未签名输出中取出 APK。验证会复查归档，并用独立的临时副本检查额外资源、缺失声明、错误摘要和缺少签名材料等失败情况。每次使用新的或空的输出目录。

```powershell
$inputApk = (Get-ChildItem "$root/unsigned/*-unsigned.apk" -File).FullName
./android/tests/community-release.test.ps1 @tools -InputApk $inputApk -OutputDir "$root/check"
```

## 在维护者电脑上签名

先核对构建对应的提交、版本和来源。通过可信的构建记录确认未签名 APK 的 SHA-256，避免只依赖与 APK 一起收到的文本。以下示例中的变量由发行方在本机设置，摘要均为不带冒号的 64 位十六进制。密码文件由 Android 签名工具直接读取，密钥和证书库使用同一密码。

```powershell
$release = @{
    InputApk = $inputApk
    ExpectedSHA256 = $approvedApkDigest
    KeyStore = $localKeystorePath
    PasswordFile = $localPasswordFilePath
    Alias = $releaseAlias
    OutputDir = "$root/signed"
    ExpectedCertificateSHA256 = $trustedCertificateDigest
}
./android/sign-community.ps1 @tools @release
```

签名脚本只使用已有密钥。首次发布若尚未记录证书摘要，可先省略 `ExpectedCertificateSHA256`，发布前独立核对并妥善保存证书摘要。后续发布传入相同摘要，递增 `AndroidManifest.xml` 中的版本号。历史测试签名与正式签名不同时，旧测试版无法直接覆盖安装。

签名后脚本再次检查社区包内容、单一签名者、v1、v2、v3 签名和文件对齐。仅从 `signed` 目录选取以下公开附件。

- `KankanCommunity-<版本>.apk` 可安装的社区版。
- `SHA256SUMS.txt` 已签名 APK 的摘要，签名后文件摘要会变化。
- `CERTIFICATE-SHA256.txt` 发行证书的公开摘要。

以上步骤只在本机准备文件，不上传或发布。发布前另行核对[许可范围](../LICENSING.md)，并使用最终签名包验证首次安装、升级、手机触控和电视遥控。
