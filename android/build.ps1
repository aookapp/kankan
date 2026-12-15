#requires -Version 7.2
[CmdletBinding()]
param(
    [string]$JdkHome,
    [string]$Platform,
    [string]$BuildTools,
    [string]$ArtifactsRoot,
    [string]$SecureRoot,
    [string]$Gradle,
    [ValidateSet('Community','Custom','Personal')]
    [string]$Edition = 'Community',
    [string]$ProfileDir,
    [string]$ApplicationId,
    [switch]$JavaTestsOnly,
    [switch]$FfmpegVideo,
    [switch]$UnsignedOnly,
    [string]$UpdateNotes = '',
    [string]$PublicFamilyUrl = ''
)

$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest
$repo = Split-Path -Parent $PSScriptRoot
if (!$ArtifactsRoot) { $ArtifactsRoot = Join-Path $HOME '.kankan/artifacts' }
if (!$SecureRoot) { $SecureRoot = Join-Path $HOME '.kankan/signing' }
$cache = Join-Path $ArtifactsRoot 'cache/android'
. "$PSScriptRoot/profile.ps1"
. "$PSScriptRoot/update-package.ps1"
. "$PSScriptRoot/brand.ps1"
Assert-KankanPublicFamilyUrl $PublicFamilyUrl
if ($JavaTestsOnly -and ($Edition -ne 'Community' -or $ProfileDir -or $ApplicationId -or $PublicFamilyUrl)) {
    throw 'The test harness uses synthetic fixtures only.'
}
if ($Edition -eq 'Community' -and ($ProfileDir -or $ApplicationId)) {
    throw 'Use -Edition Custom with -ProfileDir to supply your own playlists.'
}
if ($Edition -eq 'Personal' -and !$ProfileDir) { $ProfileDir = Join-Path $SecureRoot 'profile' }
if (!$ApplicationId) {
    $ApplicationId = switch ($Edition) {
        'Personal' { 'app.kankantv.player' }
        'Custom' { 'app.kankantv.player.custom' }
        default { 'app.kankantv.player.community' }
    }
}
if ($ApplicationId -cnotmatch '\A[a-z][a-z0-9_]*(\.[a-z][a-z0-9_]*)+\z' -or
    ($Edition -eq 'Personal' -and $ApplicationId -in @('app.kankantv.player.custom','app.kankantv.player.community')) -or
    ($Edition -eq 'Custom' -and $ApplicationId -in @('app.kankantv.player','app.kankantv.player.community'))) {
    throw 'Use a separate lower-case Android application ID.'
}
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

$app = ([xml](Get-Content -LiteralPath $manifest -Raw)).manifest
$androidNs = 'http://schemas.android.com/apk/res/android'
$version = $app.GetAttribute('versionName', $androidNs)
if ($version -notmatch '^[0-9]+\.[0-9]+\.[0-9]+$') { throw 'Expected three-part android:versionName in the manifest.' }
# Test-only and signed builds can start in the same Windows clock tick.
$run = Join-Path $ArtifactsRoot ('builds/android/' + (Get-Date -Format 'yyyyMMdd-HHmmss-ffff') + '-' + [Guid]::NewGuid().ToString('N').Substring(0,8))
$release = Join-Path $ArtifactsRoot 'releases/android'
$variant = $Edition.ToLowerInvariant()
$keyDir = if ($Edition -eq 'Personal') { 'android-local-test' } else { "android-$variant-test" }
$keys = Join-Path $SecureRoot $keyDir
$store = Join-Path $keys 'kankan-local.p12'
$passwordFile = Join-Path $keys 'store.pass'
New-Item -ItemType Directory -Path "$run/classes", "$run/dex", "$run/generated" -Force | Out-Null
$unsigned = Join-Path $run 'unsigned.apk'
$aligned = Join-Path $run 'aligned.apk'
$label = if ($Edition -eq 'Personal') { 'Node' } else { (Get-Culture).TextInfo.ToTitleCase($variant) }
$name = "Kankan$label-$version.apk"
$signed = Join-Path $run $name
$dest = Join-Path $release $name

Copy-Item -LiteralPath "$PSScriptRoot/res" -Destination "$run/res" -Recurse
New-Item -ItemType Directory -Path "$run/res/drawable-xhdpi" -Force | Out-Null
$assetDir = New-Item -ItemType Directory -Path "$run/assets"
$withChannels = $false
if ($Edition -ne 'Community') {
    if (!$ProfileDir -or !(Test-Path -LiteralPath $ProfileDir -PathType Container)) { throw 'Specify -ProfileDir.' }
    Export-KankanProfile $ProfileDir $assetDir.FullName -AutoRegion:($Edition -eq 'Personal')
    $profile = Get-Content -LiteralPath "$run/assets/android.json" -Raw | ConvertFrom-Json -AsHashtable
    $withChannels = $profile['playlists'].Count -gt 0
}
$appName = Write-KankanBrandManifest $manifest "$run/AndroidManifest.xml" $withChannels -PublicFamilyUrl $PublicFamilyUrl
$manifest = "$run/AndroidManifest.xml"
New-KankanBanner "$run/res/drawable-xhdpi/tv_banner.png" $appName
if (!$JavaTestsOnly) {
    Copy-Item -LiteralPath "$PSScriptRoot/player-deps/LICENSE-2.0.txt","$PSScriptRoot/player-deps/LICENSE-VSTV.txt","$PSScriptRoot/player-deps/NOTICE.txt" -Destination $assetDir.FullName
    $videoArchive = ''
    if ($FfmpegVideo) {
        $videoArchive = Resolve-KankanVideoExtension $cache $run
        Copy-Item -LiteralPath "$PSScriptRoot/player-deps/NOTICE-FFMPEG.txt" -Destination $assetDir.FullName
    }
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
    $output=if ($Edition -eq 'Personal') { "$ArtifactsRoot/builds/vstv" } else { "$ArtifactsRoot/builds/vstv-$variant" }
    New-Item -ItemType Directory -Force "$output/res/drawable-xhdpi",$env:TEMP|Out-Null
    Copy-Item "$run/res/drawable-xhdpi/tv_banner*.png" "$output/res/drawable-xhdpi/" -Force
    Invoke-AndroidTool $Gradle @('-p',"$PSScriptRoot/vstv",'--project-cache-dir',"$ArtifactsRoot/cache/gradle-project-$variant",
        "-PvideoArchive=$videoArchive","-PkankanOutput=$output","-PkankanManifest=$manifest","-PkankanAssets=$run/assets","-PkankanAppId=$ApplicationId","-Pkotlin.project.persistent.dir=$ArtifactsRoot/cache/kankan-kotlin-$variant",
        "-PappVersion=$version","-PappCode=$($app.GetAttribute('versionCode',$androidNs))",'--console=plain','assembleRelease')
    Copy-Item "$output/build/outputs/apk/release/KankanLive-release-unsigned.apk" $aligned
    Invoke-AndroidTool $align @('-c','4',$aligned)
    # Inspect the packaged APK, since Gradle may reuse the previous asset merge.
    Assert-KankanAssets $assetDir.FullName $aligned
    $zip = [IO.Compression.ZipFile]::OpenRead($aligned)
    try {
        $abis = @('arm64-v8a','armeabi-v7a','x86','x86_64')
        foreach ($abi in $abis) {
            foreach ($lib in 'avcodec','avutil','media3ext','swresample','swscale') {
                if ([bool]$zip.GetEntry("lib/$abi/lib$lib.so") -ne [bool]$FfmpegVideo) {
                    throw "Unexpected video decoder packaging for $abi / $lib"
                }
            }
        }
    } finally { $zip.Dispose() }
} else {
    # Pure Java harness used by Robolectric. Never sign or ship this variant.
    $UnsignedOnly=$true
    Invoke-AndroidTool $aapt @('compile', '--dir', "$run/res", '-o', "$run/res.zip")
    $link = @('link', '-I', $androidJar, '--manifest', $manifest, '--java', "$run/generated",
              '--min-sdk-version', '23', '--target-sdk-version', '35', '-o', $unsigned)
    & "$PSScriptRoot/tests/prepare-fixtures.ps1" -OutputDir "$run/fixtures"
    Copy-Item -LiteralPath "$run/fixtures/hn.m3u", "$run/fixtures/cn.m3u" -Destination $assetDir.FullName
    @{subscriptionBase='https://cdn.example.org'; serviceBase='https://node.example.org'
        serviceLocation='测试地区'; regionalDirectory=$true; autoRegion=$true; minRoutes=30} |
        ConvertTo-Json -Compress | Set-Content "$run/assets/android.json" -Encoding utf8NoBOM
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
    Invoke-AndroidTool $java (@('-cp', $d8, 'com.android.tools.r8.D8', '--release', '--min-api', '23',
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
    '--ks-pass', "file:$passwordFile", '--v1-signing-enabled', 'true', '--v4-signing-enabled', 'false',
    '--out', $signed, $aligned)
Invoke-AndroidTool $java @('-jar', $signer, 'verify', '--verbose', '--print-certs', $signed)
Invoke-AndroidTool $align @('-c', '4', $signed)
$updatePackage = @{
    ApkPath = $signed
    ArtifactsRoot = $ArtifactsRoot
    ApplicationId = $ApplicationId
    BuildTools = $BuildTools
    JdkHome = $JdkHome
    Notes = $UpdateNotes
}
$updateManifest = Export-KankanUpdate @updatePackage
Write-Host "Update manifest: $updateManifest"
Copy-Item -LiteralPath $signed -Destination $dest -Force
Get-FileHash -LiteralPath $dest -Algorithm SHA256 | Format-List Path, Hash
