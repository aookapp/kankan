#requires -Version 7.2
[CmdletBinding()]
param(
    [string]$JdkHome,
    [string]$Platform,
    [string]$BuildTools,
    [string]$ArtifactsRoot,
    [string]$SecureRoot,
    [string]$Gradle,
    [switch]$JavaTestsOnly,
    [switch]$UnsignedOnly
)

$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest
$repo = Split-Path -Parent $PSScriptRoot
$drive = [IO.Path]::GetPathRoot($repo)
if (!$ArtifactsRoot) { $ArtifactsRoot = Join-Path $drive 'DayuArtifacts/kankan' }
if (!$SecureRoot) { $SecureRoot = Join-Path $drive 'DayuSecure/kankan' }
$cache = Join-Path $ArtifactsRoot 'cache/android'
. "$PSScriptRoot/player-deps/resolve.ps1"
if (!$JdkHome) {
    $compiler = Get-ChildItem -LiteralPath "$cache/jdk" -Filter javac.exe -File -Recurse -ErrorAction SilentlyContinue |
        Select-Object -First 1
    $JdkHome = if ($compiler) { $compiler.Directory.Parent.FullName } else { $env:JAVA_HOME }
}
if (!$JdkHome) { throw 'Specify -JdkHome with a JDK 17 installation.' }
$sdk = if ($env:ANDROID_HOME) { $env:ANDROID_HOME } else { $env:ANDROID_SDK_ROOT }
if (!$Platform) {
    $Platform = if ($sdk -and (Test-Path "$sdk/platforms/android-35/android.jar")) {
        "$sdk/platforms/android-35"
    } else { "$cache/platform/android-35" }
}
if (!$BuildTools) {
    $BuildTools = if ($sdk -and (Test-Path "$sdk/build-tools/35.0.0/aapt2.exe")) {
        "$sdk/build-tools/35.0.0"
    } else { "$cache/tools/android-15" }
}

$java = Join-Path $JdkHome 'bin/java.exe'
$javac = Join-Path $JdkHome 'bin/javac.exe'
$keytool = Join-Path $JdkHome 'bin/keytool.exe'
$aapt = Join-Path $BuildTools 'aapt2.exe'
$align = Join-Path $BuildTools 'zipalign.exe'
$d8 = Join-Path $BuildTools 'lib/d8.jar'
$signer = Join-Path $BuildTools 'lib/apksigner.jar'
$androidJar = Join-Path $Platform 'android.jar'
$manifest = Join-Path $PSScriptRoot 'AndroidManifest.xml'
foreach ($item in @($java, $javac, $keytool, $aapt, $align, $d8, $signer, $androidJar, $manifest)) {
    if (!(Test-Path -LiteralPath $item -PathType Leaf)) { throw "Missing build input: $item" }
}

function Invoke-AndroidTool([string]$Executable, [string[]]$Arguments) {
    & $Executable @Arguments
    if ($LASTEXITCODE -ne 0) { throw "$(Split-Path $Executable -Leaf) failed with exit code $LASTEXITCODE" }
}

function New-KankanBanner([string]$OutputPath, [string]$Label) {
    Add-Type -AssemblyName System.Drawing.Common
    $image = [Drawing.Bitmap]::new(320, 180)
    $canvas = [Drawing.Graphics]::FromImage($image)
    $bounds = [Drawing.Rectangle]::new(0, 0, 320, 180)
    $background = [Drawing.Drawing2D.LinearGradientBrush]::new(
        $bounds, [Drawing.Color]::FromArgb(11, 76, 68), [Drawing.Color]::FromArgb(6, 45, 43), 35.0)
    $stroke = [Drawing.Pen]::new([Drawing.Color]::FromArgb(112, 235, 193), 6)
    $font = [Drawing.Font]::new('Microsoft YaHei', 38, [Drawing.FontStyle]::Bold, [Drawing.GraphicsUnit]::Pixel)
    $format = [Drawing.StringFormat]::new()
    try {
        $canvas.SmoothingMode = [Drawing.Drawing2D.SmoothingMode]::AntiAlias
        $canvas.TextRenderingHint = [Drawing.Text.TextRenderingHint]::AntiAliasGridFit
        $canvas.FillRectangle($background, $bounds)
        $stroke.LineJoin = [Drawing.Drawing2D.LineJoin]::Round
        $stroke.StartCap = $stroke.EndCap = [Drawing.Drawing2D.LineCap]::Round
        $canvas.DrawLines($stroke, [Drawing.Point[]]@(
            [Drawing.Point]::new(35, 91), [Drawing.Point]::new(49, 91), [Drawing.Point]::new(59, 67),
            [Drawing.Point]::new(72, 113), [Drawing.Point]::new(83, 78), [Drawing.Point]::new(91, 91),
            [Drawing.Point]::new(107, 91)))
        $format.Alignment = $format.LineAlignment = [Drawing.StringAlignment]::Center
        $canvas.DrawString($Label, $font, [Drawing.Brushes]::White, [Drawing.PointF]::new(206, 89), $format)
        $image.Save($OutputPath, [Drawing.Imaging.ImageFormat]::Png)
    } finally {
        $format.Dispose()
        $font.Dispose()
        $stroke.Dispose()
        $background.Dispose()
        $canvas.Dispose()
        $image.Dispose()
    }
}

$app = ([xml](Get-Content -LiteralPath $manifest -Raw)).manifest
$androidNs = 'http://schemas.android.com/apk/res/android'
$version = $app.GetAttribute('versionName', $androidNs)
if ($version -notmatch '^[0-9]+\.[0-9]+\.[0-9]+$') { throw 'Expected three-part android:versionName in the manifest.' }
$run = Join-Path $ArtifactsRoot ('builds/android/' + (Get-Date -Format 'yyyyMMdd-HHmmss-ffff'))
$release = Join-Path $ArtifactsRoot 'releases/android'
$keys = Join-Path $SecureRoot 'android-local-test'
$store = Join-Path $keys 'kankan-local.p12'
$passwordFile = Join-Path $keys 'store.pass'
New-Item -ItemType Directory -Path "$run/classes", "$run/dex", "$run/generated" -Force | Out-Null
$unsigned = Join-Path $run 'unsigned.apk'
$aligned = Join-Path $run 'aligned.apk'
$name = "KankanNode-$version.apk"
$signed = Join-Path $run $name
$dest = Join-Path $release $name

Copy-Item -LiteralPath "$PSScriptRoot/res" -Destination "$run/res" -Recurse
New-Item -ItemType Directory -Path "$run/res/drawable-xhdpi" -Force | Out-Null
New-KankanBanner "$run/res/drawable-xhdpi/tv_banner.png" $app.application.GetAttribute('label', $androidNs)
if (!$JavaTestsOnly) {
    if (!$Gradle) {
        $Gradle="$cache/gradle/gradle-8.7/bin/gradle.bat"
        if (!(Test-Path $Gradle)) { $Gradle=(Get-Command gradle.bat -ErrorAction Stop).Source }
    }
    $env:JAVA_HOME=$JdkHome
    if (!$sdk) { $sdk="$cache/compose-sdk" }
    $env:ANDROID_HOME=$env:ANDROID_SDK_ROOT=$sdk
    $env:ANDROID_USER_HOME="$cache/home"
    $env:GRADLE_USER_HOME="$ArtifactsRoot/cache/gradle-home"
    $env:GRADLE_OPTS="-Duser.home=$cache/home -Djava.io.tmpdir=$ArtifactsRoot/tests"
    $env:TEMP=$env:TMP="$ArtifactsRoot/tests"
    $output="$ArtifactsRoot/builds/vstv"
    New-Item -ItemType Directory -Force "$output/res/drawable-xhdpi","$output/assets",$env:TEMP|Out-Null
    Copy-Item "$run/res/drawable-xhdpi/tv_banner.png" "$output/res/drawable-xhdpi/" -Force
    Copy-Item "$repo/hn.m3u","$repo/cn.m3u","$PSScriptRoot/player-deps/LICENSE-2.0.txt","$PSScriptRoot/player-deps/LICENSE-VSTV.txt","$PSScriptRoot/player-deps/NOTICE.txt" "$output/assets/" -Force
    Invoke-AndroidTool $Gradle @('-p',"$PSScriptRoot/vstv",'--project-cache-dir',"$ArtifactsRoot/cache/gradle-project",
        "-PkankanOutput=$output","-Pkotlin.project.persistent.dir=$ArtifactsRoot/cache/kankan-kotlin",
        "-PappVersion=$version","-PappCode=$($app.GetAttribute('versionCode',$androidNs))",'--console=plain','assembleRelease')
    Copy-Item "$output/build/outputs/apk/release/KankanLive-release-unsigned.apk" $aligned
    Invoke-AndroidTool $align @('-c','4',$aligned)
} else {
    # Pure Java harness used by Robolectric. Never sign or ship this variant.
    $UnsignedOnly=$true
    Invoke-AndroidTool $aapt @('compile', '--dir', "$run/res", '-o', "$run/res.zip")
    $link = @('link', '-I', $androidJar, '--manifest', $manifest, '--java', "$run/generated",
              '--min-sdk-version', '26', '--target-sdk-version', '35', '-o', $unsigned)
    $assetDir = New-Item -ItemType Directory -Path "$run/assets"
    Copy-Item -LiteralPath "$repo/hn.m3u", "$repo/cn.m3u" -Destination $assetDir.FullName
    $media = Initialize-PlayerDependencies $cache $run
    $link += @('-A', $assetDir.FullName, '--extra-packages', ($media.Packages -join ':'))
    foreach ($dir in $media.Resources) {
        $archive = "$dir.zip"
        Invoke-AndroidTool $aapt @('compile', '--dir', $dir, '-o', $archive)
        $link += $archive
    }
    Invoke-AndroidTool $aapt ($link + "$run/res.zip")

    $sources = Get-ChildItem -LiteralPath "$PSScriptRoot/src", "$run/generated" -Filter '*.java' -File -Recurse |
        Sort-Object FullName | Select-Object -ExpandProperty FullName
    Invoke-AndroidTool $javac (@('-encoding', 'UTF-8', '-source', '8', '-target', '8', '-bootclasspath', "$androidJar;$BuildTools/core-lambda-stubs.jar",
                               '-cp', ($media.Jars -join ';'), '-g:none', '-d', "$run/classes") + $sources)
    [IO.Compression.ZipFile]::CreateFromDirectory("$run/classes", "$run/classes.jar")
    Invoke-AndroidTool $java (@('-cp', $d8, 'com.android.tools.r8.D8', '--release', '--min-api', '26',
                                '--lib', $androidJar, '--output', "$run/dex", "$run/classes.jar") + $media.Jars)

    $apk = [IO.Compression.ZipFile]::Open($unsigned, [IO.Compression.ZipArchiveMode]::Update)
    try {
        if (!(Test-Path -LiteralPath "$run/dex/classes.dex")) { throw 'D8 did not produce classes.dex' }
        foreach ($file in Get-ChildItem -LiteralPath "$run/dex" -File -Filter 'classes*.dex' | Sort-Object Name) {
            $dex = [IO.Compression.ZipFileExtensions]::CreateEntryFromFile(
                $apk, $file.FullName, $file.Name, [IO.Compression.CompressionLevel]::NoCompression)
            $dex.LastWriteTime = [DateTimeOffset]::new(2000, 1, 1, 0, 0, 0, [TimeSpan]::Zero)
        }
    } finally { $apk.Dispose() }
    Invoke-AndroidTool $align @('-p', '4', $unsigned, $aligned)
}
if ($UnsignedOnly) {
    Get-FileHash -LiteralPath $aligned -Algorithm SHA256 | Format-List Path, Hash
    return
}

# Reuse the local installation identity so updates retain the phone's settings and history.
New-Item -ItemType Directory -Path $release, $keys -Force | Out-Null
if (!(Test-Path -LiteralPath $store)) {
    if (!(Test-Path -LiteralPath $passwordFile)) {
        $random = [Security.Cryptography.RandomNumberGenerator]::GetBytes(32)
        [IO.File]::WriteAllText($passwordFile, [Convert]::ToHexString($random))
    }
    Invoke-AndroidTool $keytool @('-genkeypair', '-storetype', 'PKCS12', '-keystore', $store,
        '-alias', 'kankan-local', '-storepass:file', $passwordFile, '-keypass:file', $passwordFile,
        '-dname', 'CN=Kankan Node Local Test', '-keyalg', 'RSA', '-keysize', '3072', '-validity', '10000', '-noprompt')
}
if (!(Test-Path -LiteralPath $passwordFile)) { throw 'Restore the local signing password file before rebuilding.' }
Invoke-AndroidTool $java @('-jar', $signer, 'sign', '--ks', $store, '--ks-key-alias', 'kankan-local',
    '--ks-pass', "file:$passwordFile", '--v4-signing-enabled', 'false',
    '--out', $signed, $aligned)
Invoke-AndroidTool $java @('-jar', $signer, 'verify', '--verbose', '--print-certs', $signed)
Invoke-AndroidTool $align @('-c', '4', $signed)
Copy-Item -LiteralPath $signed -Destination $dest -Force
Get-FileHash -LiteralPath $dest -Algorithm SHA256 | Format-List Path, Hash
