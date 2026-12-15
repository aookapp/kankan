#requires -Version 7.2
# Exercise the same profile and zip checks used by the Android build, without network access.
[CmdletBinding()]
param([string]$OutputDir)

$ErrorActionPreference='Stop'
Set-StrictMode -Version Latest
. "$PSScriptRoot/../profile.ps1"
if (!$OutputDir) { $OutputDir = [IO.Path]::GetTempPath() }
$root=Join-Path $OutputDir ("profiles-"+[Guid]::NewGuid().ToString('N'))
$inputPath="$root/input"
$assets="$root/assets"
New-Item -ItemType Directory -Path $inputPath,$assets | Out-Null
$example=Join-Path $PSScriptRoot '../../examples'
Copy-Item -LiteralPath "$example/channels.m3u" -Destination "$inputPath/cn.m3u"
Copy-Item -LiteralPath "$example/guide.xml" -Destination "$inputPath/epg.xml"
foreach ($name in 'sources.json','store.pass','input.key','regions.json','unrelated.m3u') {
    'EXAMPLE_ONLY' | Set-Content -LiteralPath "$inputPath/$name"
}
@{
    subscriptionBase='https://example.org/'
    regionalDirectory=$true
    regionHosts=@('cdn.example.org')
    playlists=@('cn')
    projectRepository='example/player'
    serviceBase='https://node.example.org'
    serviceLocation='测试区域'
    onlineGuide=$false
    privateSetting='EXAMPLE_ONLY'
    autoRegion=$true
} | ConvertTo-Json | Set-Content -LiteralPath "$inputPath/android.json"
Export-KankanProfile $inputPath $assets
$names = (Get-ChildItem -LiteralPath $assets -File).Name | Sort-Object
if (($names -join ',') -ne 'android.json,cn.m3u,epg.xml') {throw 'Incorrect inputs copied'}
$json = Get-Content -LiteralPath "$assets/android.json" -Raw
if ($json.Contains('EXAMPLE_ONLY')) {throw 'Private profile settings were copied'}
$settings=$json | ConvertFrom-Json
if ('autoRegion' -in $settings.PSObject.Properties.Name) { throw 'An input file must not change the first-run flow.' }
$personal=New-Item -ItemType Directory -Path "$root/personal"
Export-KankanProfile $inputPath $personal.FullName -AutoRegion
$bundled=Get-Content -LiteralPath "$root/personal/android.json" -Raw | ConvertFrom-Json -AsHashtable
if ($bundled['autoRegion'] -ne $true) { throw 'Bundled region matching missing' }
$offline=New-Item -ItemType Directory -Path "$root/offline"
$localOnly=New-Item -ItemType Directory -Path "$root/localOnly"
Copy-Item -LiteralPath "$inputPath/cn.m3u" -Destination $offline.FullName
Export-KankanProfile $offline.FullName $localOnly.FullName -AutoRegion
$noServer=Get-Content -LiteralPath "$root/localOnly/android.json" -Raw | ConvertFrom-Json -AsHashtable
if ($noServer.Contains('autoRegion')) { throw 'Offline builds must not request regional matching' }
if ($settings.projectRepository -ne 'example/player' -or $settings.subscriptionBase -ne 'https://example.org' -or $settings.onlineGuide -or
    !$settings.bundledGuide -or $settings.playlists.Count -ne 1 -or $settings.regionHosts.Count -ne 1) {
    throw 'Unexpected normalized profile'
}
function Test-KankanRejection([scriptblock]$Action) {
    $failed = $false
    try { & $Action } catch { $failed=$true }
    if (!$failed) { throw 'Invalid package or configuration accepted' }
}
[IO.Compression.ZipFile]::CreateFromDirectory($assets,"$root/valid.zip",[IO.Compression.CompressionLevel]::Fastest,$true)
Assert-KankanAssets $assets "$root/valid.zip"
'changed' | Add-Content -LiteralPath "$assets/cn.m3u"
Test-KankanRejection { Assert-KankanAssets $assets "$root/valid.zip" }
Copy-Item -LiteralPath "$inputPath/cn.m3u" -Destination "$assets/cn.m3u" -Force
Copy-Item -LiteralPath "$inputPath/sources.json" -Destination $assets
[IO.Compression.ZipFile]::CreateFromDirectory($assets,"$root/extra.zip",[IO.Compression.CompressionLevel]::Fastest,$true)
$expected=New-Item -ItemType Directory -Path "$root/expected"
Export-KankanProfile $inputPath $expected.FullName
Test-KankanRejection { Assert-KankanAssets $expected.FullName "$root/extra.zip" }
$bad = @(
    @{projectRepository='https://example.org/private'},
    @{projectRepository='example/player?token=demo'},
    @{projectRepository='example/..'},
    @{subscriptionBase='https://example.org/path'},
    @{subscriptionBase='https://example.org/?key=dummy'},
    @{subscriptionBase='https://demo@example.org'},
    @{subscriptionBase='http://example.org'},
    @{serviceBase='https://node.example.org'},
    @{regionalDirectory=$true},
    @{playlists=@('other')},
    @{playlists=@('hn')},
    @{regionalDirectory=$true; subscriptionBase='https://example.org'; regionHosts=@('*.example.org')},
    @{regionalDirectory=$true; subscriptionBase='https://example.org'; minRoutes=0}
)
foreach($profile in $bad) {
    $profile | ConvertTo-Json | Set-Content -LiteralPath "$inputPath/android.json"
    Test-KankanRejection { Export-KankanProfile $inputPath $assets }
}
Write-Host "Profile and asset checks passed. Rejected $($bad.Count) invalid profiles and two incorrect packages."
