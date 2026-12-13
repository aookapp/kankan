#requires -Version 7.2
[CmdletBinding()]
param(
    [string]$JdkHome,
    [string]$Platform,
    [string]$BuildTools,
    [string]$ArtifactsRoot,
    [string]$SecureRoot
)

$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest
$repo = Split-Path -Parent $PSScriptRoot
$drive = [IO.Path]::GetPathRoot($repo)
if (!$ArtifactsRoot) { $ArtifactsRoot = Join-Path $drive 'DayuArtifacts/kankan' }
if (!$SecureRoot) { $SecureRoot = Join-Path $drive 'DayuSecure/kankan' }
$cache = Join-Path $ArtifactsRoot 'cache/android'
if (!$JdkHome) {
    $compiler = Get-ChildItem -LiteralPath "$cache/jdk" -Filter javac.exe -File -Recurse -ErrorAction SilentlyContinue |
        Select-Object -First 1
    $JdkHome = if ($compiler) { $compiler.Directory.Parent.FullName } else { $env:JAVA_HOME }
}
if (!$JdkHome) { throw 'Specify -JdkHome with a JDK 17 installation.' }
if (!$Platform) { $Platform = Join-Path $cache 'platform/android-35' }
if (!$BuildTools) { $BuildTools = Join-Path $cache 'tools/android-15' }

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

$version = ([xml](Get-Content -LiteralPath $manifest -Raw)).manifest.GetAttribute('versionName', 'http://schemas.android.com/apk/res/android')
if ($version -notmatch '^[0-9]+\.[0-9]+\.[0-9]+$') { throw 'Expected three-part android:versionName in the manifest.' }
$run = Join-Path $ArtifactsRoot ('builds/android/' + (Get-Date -Format 'yyyyMMdd-HHmmss-ffff'))
$release = Join-Path $ArtifactsRoot 'releases/android'
$keys = Join-Path $SecureRoot 'android-local-test'
$store = Join-Path $keys 'kankan-local.p12'
$passwordFile = Join-Path $keys 'store.pass'
New-Item -ItemType Directory -Path "$run/classes", "$run/dex", "$run/generated", $release, $keys -Force | Out-Null
$unsigned = Join-Path $run 'unsigned.apk'
$aligned = Join-Path $run 'aligned.apk'
$name = "KankanNode-$version.apk"
$signed = Join-Path $run $name
$dest = Join-Path $release $name

Invoke-AndroidTool $aapt @('compile', '--dir', "$PSScriptRoot/res", '-o', "$run/res.zip")
$link = @('link', '-I', $androidJar, '--manifest', $manifest, '--java', "$run/generated",
          '--min-sdk-version', '26', '--target-sdk-version', '35', '-o', $unsigned)
$assetDir = New-Item -ItemType Directory -Path "$run/assets"
Copy-Item -LiteralPath "$repo/hn.m3u" -Destination "$assetDir/hn.m3u"
$link += @('-A', $assetDir.FullName)
Invoke-AndroidTool $aapt ($link + "$run/res.zip")

$sources = Get-ChildItem -LiteralPath "$PSScriptRoot/src", "$run/generated" -Filter '*.java' -File -Recurse |
    Sort-Object FullName | Select-Object -ExpandProperty FullName
Invoke-AndroidTool $javac (@('-encoding', 'UTF-8', '-source', '8', '-target', '8', '-bootclasspath', "$androidJar;$BuildTools/core-lambda-stubs.jar",
                           '-g:none', '-d', "$run/classes") + $sources)
[IO.Compression.ZipFile]::CreateFromDirectory("$run/classes", "$run/classes.jar")
Invoke-AndroidTool $java @('-cp', $d8, 'com.android.tools.r8.D8', '--release', '--min-api', '26',
                           '--lib', $androidJar, '--output', "$run/dex", "$run/classes.jar")

$apk = [IO.Compression.ZipFile]::Open($unsigned, [IO.Compression.ZipArchiveMode]::Update)
try {
    $dex = [IO.Compression.ZipFileExtensions]::CreateEntryFromFile(
        $apk, "$run/dex/classes.dex", 'classes.dex', [IO.Compression.CompressionLevel]::NoCompression)
    $dex.LastWriteTime = [DateTimeOffset]::new(2000, 1, 1, 0, 0, 0, [TimeSpan]::Zero)
} finally { $apk.Dispose() }
Invoke-AndroidTool $align @('-p', '4', $unsigned, $aligned)

# Reuse the local installation identity so updates retain the phone's settings and history.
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
