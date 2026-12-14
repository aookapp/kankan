#requires -Version 7.2
# Exercise profile export and update packaging with previously signed local APKs only.
[CmdletBinding()]
param(
    [Parameter(Mandatory)][string[]]$SignedApks,
    [Parameter(Mandatory)][string]$BuildTools,
    [Parameter(Mandatory)][string]$JdkHome,
    [Parameter(Mandatory)][string]$OutputDir,
    [string]$UnsignedApk
)

$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest
. "$PSScriptRoot/../profile.ps1"
. "$PSScriptRoot/../update-package.ps1"

$root = Join-Path $OutputDir ('update-fixture-' + [Guid]::NewGuid().ToString('N'))
$inputDir = Join-Path $root 'input'
$assets = Join-Path $root 'assets'
New-Item -ItemType Directory -Path $inputDir, $assets | Out-Null
function Assert-KankanUpdateRejected([scriptblock]$Run) {
    try { & $Run | Out-Null } catch { return }
    throw 'Expected invalid update input to be rejected.'
}

function Read-KankanExample([hashtable]$Data) {
    $Data | ConvertTo-Json -Compress | Set-Content -LiteralPath "$inputDir/android.json" -Encoding utf8NoBOM
    Export-KankanProfile $inputDir $assets
    Get-Content -LiteralPath "$assets/android.json" -Raw | ConvertFrom-Json -AsHashtable
}

$off = Read-KankanExample @{subscriptionBase='https://example.org'}
if ($off.Contains('updateBase')) { throw 'Subscriptions enabled updates without a separate request.' }
$updates = Read-KankanExample @{updateBase='https://updates.example.org:8443/'; privateSetting='ignored'}
if ($updates.updateBase -cne 'https://updates.example.org:8443' -or $updates.Contains('subscriptionBase') -or
    $updates.Contains('serviceBase') -or $updates.Contains('privateSetting') -or $updates.onlineGuide -or
    $updates.playlists.Count) {
    throw 'An update-only profile inherited another feature.'
}
$invalid = @('http://example.org', 'https://demo@example.org', 'https://example.org/private',
    'https://example.org/?arg=one', 'https://example.org/#fragment', 'https://127.0.0.1',
    'https://[::1]', 'https://localhost', 'https://host.local', 'https://-bad.example.org',
    'https://example.org:0', 'https://example.org:65536', ('https://example.org' + [char]10), 42, $false)
foreach ($origin in $invalid) {
    Assert-KankanUpdateRejected { Read-KankanExample @{subscriptionBase='https://example.org'; updateBase=$origin} }
}
Assert-KankanUpdateRejected { Read-KankanExample @{subscriptionBase='https://example.org'; updateBase=@('https://example.org')} }

$parameters = @{ArtifactsRoot=$root; BuildTools=$BuildTools; JdkHome=$JdkHome}
$paths = @{}
foreach ($apk in $SignedApks) {
    $info = Get-KankanApkMetadata $apk $BuildTools
    $app = $info.packageName
    $code = $info.versionCode
    $manifest = Export-KankanUpdate @parameters -ApkPath $apk -ApplicationId $app
    $expected = Join-Path $root "releases/android/updates/$app/$code/$app.json"
    if ($manifest -cne (Get-Item -LiteralPath $expected).FullName) { throw 'Wrong output location.' }
    $paths[$manifest] = $apk
    $data = Get-Content -LiteralPath $manifest -Raw | ConvertFrom-Json -AsHashtable
    if (($data.Keys -join ',') -cne 'schema,packageName,versionCode,versionName,minSdk,apk,size,sha256,notes' -or
        $data.schema -ne 1 -or $data.packageName -cne $app -or $data.versionName -cne $info.versionName -or
        $data.versionCode -ne $code -or $data.versionCode -isnot [long] -or $data.minSdk -ne $info.minSdk -or
        $data.minSdk -isnot [long] -or $data.notes -cne '' -or $data.apk -cne "$app-$code.apk" -or
        $data.size -isnot [long] -or $data.sha256 -cnotmatch '\A[a-f0-9]{64}\z') {
        throw 'Unexpected fields or metadata in generated manifest.'
    }
    Assert-KankanUpdatePayload $apk $data
    $payload = Join-Path (Split-Path $manifest) $data.apk
    Assert-KankanUpdatePayload $payload $data
    $data.size++
    Assert-KankanUpdateRejected { Assert-KankanUpdatePayload $payload $data }
    $data.size--
    $data.sha256 = '0' * 64
    Assert-KankanUpdateRejected { Assert-KankanUpdatePayload $payload $data }
}

$first = $SignedApks[0]
$owner = (Get-KankanApkMetadata $first $BuildTools).packageName
$notes = '优化直播体验' + [char]10 + '改进电视遥控操作'
$long = Export-KankanUpdate @parameters -ApkPath $first -ApplicationId $owner -Notes ('一' * 500)
if ((Get-Content -LiteralPath $long -Raw | ConvertFrom-Json -AsHashtable).notes.Length -ne 500) {
    throw 'Valid 500-character release notes were not preserved.'
}
$updated = Export-KankanUpdate @parameters -ApkPath $first -ApplicationId $owner -Notes $notes
if ((Get-Content -LiteralPath $updated -Raw | ConvertFrom-Json -AsHashtable).notes -cne $notes) {
    throw 'Multiline notes did not round trip.'
}
foreach ($bad in @('https://example.org', 'example.org', 'C:\example\file', ('一' * 501), ('a' + [char]7 + 'b'),
    '192.0.2.1', 'example.org更新', 'intent:example', 'mailto:example', ([string][char]0xd800))) {
    Assert-KankanUpdateRejected { Export-KankanUpdate @parameters -ApkPath $first -ApplicationId $owner -Notes $bad }
}
Assert-KankanUpdateRejected { Export-KankanUpdate @parameters -ApkPath $first -ApplicationId "$owner.mismatch" }
if ($UnsignedApk) {
    $unsignedId = (Get-KankanApkMetadata $UnsignedApk $BuildTools).packageName
    Assert-KankanUpdateRejected { Export-KankanUpdate @parameters -ApkPath $UnsignedApk -ApplicationId $unsignedId }
}
foreach ($path in $paths.Keys) {
    $info = Get-Content -LiteralPath $path -Raw | ConvertFrom-Json -AsHashtable
    $dir = Split-Path $path
    if (@(Get-ChildItem -LiteralPath $dir -Force).Count -ne 2) { throw 'Unexpected files in a release directory.' }
    Assert-KankanUpdatePayload $paths[$path] $info
    $apk = Join-Path $dir $info.apk
    Assert-KankanUpdatePayload $apk $info
    $actual = Get-KankanApkMetadata $apk $BuildTools
    if ($actual.packageName -cne $info.packageName -or $actual.versionName -cne $info.versionName -or
        $actual.versionCode -ne $info.versionCode -or $actual.minSdk -ne $info.minSdk) {
        throw 'Generated metadata changed after packaging.'
    }
}
if ($paths.Count -ne $SignedApks.Count) { throw 'Supply APKs with distinct package/version pairs.' }
Write-Host "Verified $($paths.Count) isolated update pairs, profile validation, integrity and notes."
Write-Host "Test output: $root"
