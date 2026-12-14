#requires -Version 7.2
# Use only a public unsigned APK. No test keys or signing material are required.
[CmdletBinding()]
param(
    [Parameter(Mandatory)][string]$InputApk,
    [Parameter(Mandatory)][string]$OutputDir,
    [Parameter(Mandatory)][string]$BuildTools,
    [Parameter(Mandatory)][string]$JdkHome
)
$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest
$android = Split-Path -Parent $PSScriptRoot
$ci = Join-Path $android 'ci-community.ps1'
$sign = Join-Path $android 'sign-community.ps1'
$tools = @{ BuildTools=$BuildTools; JdkHome=$JdkHome }
$root = $ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($OutputDir)
$repo = (Split-Path -Parent $android) + [IO.Path]::DirectorySeparatorChar
if (($root + [IO.Path]::DirectorySeparatorChar).StartsWith($repo,[StringComparison]::OrdinalIgnoreCase) -or
    ((Test-Path -LiteralPath $root) -and (Get-ChildItem -LiteralPath $root -Force | Select-Object -First 1))) {
    throw 'Use a new or empty test directory outside the checkout.'
}
$source = (Get-Item -LiteralPath $InputApk).FullName
$hash = (Get-FileHash -LiteralPath $source).Hash.ToLowerInvariant()
$export = Join-Path $root 'public'
$summary = & $ci -InspectApk $source -OutputDir $export @tools
$name = 'KankanCommunity-' + $summary.VersionName + '-unsigned.apk'
if ($summary.PackageName -cne 'app.kankantv.player.community' -or $summary.CertificateSHA256 -or
    $summary.FileName -cne $name -or $summary.SHA256 -cne $hash -or
    @(Get-ChildItem -LiteralPath $export -Force).Count -ne 2 -or
    (Get-FileHash -LiteralPath "$export/$name").Hash -ine $hash -or
    (Get-Content -LiteralPath "$export/SHA256SUMS.txt" -Raw).Trim() -cne "$hash  $name") {
    throw 'Unsigned public output failed validation.'
}

function Assert-CommunityRejected([string]$Reason,[scriptblock]$Check) {
    try { & $Check | Out-Null } catch {
        if ($_.Exception.Message -notlike "*$Reason*") { throw }
        return
    }
    throw "Expected rejection: $Reason"
}
Assert-CommunityRejected 'empty output' { & $ci -InspectApk $source -OutputDir $export @tools }
Assert-CommunityRejected 'release signer' { & $ci -InspectApk $source -Signed @tools }
Assert-CommunityRejected 'requires -Signed' { & $ci -InspectApk $source -ExpectedCertificateSHA256 $hash @tools }

# Prove rejection is based on archive contents, not on an APK filename.
$cases = @(
    @('assets/android.json','private configuration'),
    @('assets/cn.m3u','private configuration'),
    @('assets/epg.xml','private configuration'),
    @('lib/arm64-v8a/libavcodec.so','native extension'),
    @('assets/NOTICE-FFMPEG.txt','Unexpected APK asset'),
    @('assets/NOTICE.txt','Duplicate or invalid'),
    @('assets/LICENSE-VSTV.txt','Missing third-party notice'),
    @('assets/LICENSE-2.0.txt','differs from this checkout'),
    @('META-INF/LOCAL.SF','unsigned APK')
)
foreach ($case in $cases) {
    $member,$reason = $case
    $copy = Join-Path $root ('fixture-' + [Guid]::NewGuid().ToString('N') + '.apk')
    [IO.File]::Copy($source,$copy,$false)
    try {
        $zip = [IO.Compression.ZipFile]::Open($copy,[IO.Compression.ZipArchiveMode]::Update)
        try {
            if ($member -like 'assets/LICENSE-*') { $zip.GetEntry($member).Delete() }
            if ($member -ne 'assets/LICENSE-VSTV.txt') {
                $stream = $zip.CreateEntry($member).Open()
                try { $stream.WriteByte(65) } finally { $stream.Dispose() }
            }
        } finally { $zip.Dispose() }
        Assert-CommunityRejected $reason { & $ci -InspectApk $copy @tools }
    } finally {
        [IO.File]::Delete($copy)
    }
}

# These two paths deliberately do not exist. Both failures must precede signing.
$invalid = @{
    InputApk=$source; Alias='fixture'; OutputDir="$root/rejected"
    KeyStore="$root/nonexistent-store"; PasswordFile="$root/nonexistent-password"
}
Assert-CommunityRejected 'SHA-256 mismatch' { & $sign @invalid @tools -ExpectedSHA256 ('0'*64) }
Assert-CommunityRejected 'existing signing files' { & $sign @invalid @tools -ExpectedSHA256 $hash }
if ((Test-Path -LiteralPath $invalid.KeyStore) -or (Test-Path -LiteralPath $invalid.PasswordFile) -or
    (Test-Path -LiteralPath $invalid.OutputDir) -or (Get-FileHash -LiteralPath $source).Hash -ine $hash) {
    throw 'Unexpected side effect of a rejected operation.'
}
# Ensure the exported file still passes after all of the rejection fixtures.
$verified = & $ci -InspectApk "$export/$name" @tools
if ($LASTEXITCODE -ne 0 -or $verified.SHA256 -cne $hash) { throw 'Final exported APK verification failed.' }
Write-Host 'Verified Community APK export and 14 rejection cases without a signing key.'
