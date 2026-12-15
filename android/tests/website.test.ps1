#requires -Version 7.2
# Exercise manifest generation and inspection without a network, JDK or signing key.
[CmdletBinding()]
param([string]$OutputDir = [IO.Path]::GetTempPath())
$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest
$android = Split-Path -Parent $PSScriptRoot
. "$android/brand.ps1"
$path = Join-Path $android 'AndroidManifest.xml'
$before = (Get-FileHash -LiteralPath $path).Hash
$folder = Join-Path $OutputDir ('website-' + [guid]::NewGuid().ToString('N'))
[void][IO.Directory]::CreateDirectory($folder)
$fixture = Join-Path $folder 'AndroidManifest.xml'
$ok = 'https://example.org/family/'
$key = 'app.kankantv.player.PUBLIC_FAMILY_PAGE'
$ns = 'http://schemas.android.com/apk/res/android'

function Assert-Denied([scriptblock]$Run) {
    try { & $Run | Out-Null }
    catch {
        if ($_.Exception.Message -match 'https?://|private-value') { throw 'A rejected value was exposed.' }
        return
    }
    throw 'Invalid family configuration was accepted.'
}

foreach ($channels in $false,$true) {
    foreach ($enabled in $true,$false) {
        $params = @{}
        if ($enabled) { $params.PublicFamilyUrl = $ok }
        $name = Write-KankanBrandManifest $path $fixture $channels @params
        $doc = [xml](Get-Content -LiteralPath $fixture -Raw)
        $meta = @($doc.SelectNodes('/manifest/application/meta-data') | Where-Object { $_.GetAttribute('name',$ns) -ceq $key })
        if ($meta.Count -ne [int]$enabled -or ($enabled -and $meta[0].GetAttribute('value',$ns) -cne $ok)) {
            throw 'Family page was lost, duplicated or persisted across builds.'
        }
        $expectedName = if ($channels) { '看看电视' } else { '看看TV' }
        if ($name -cne $expectedName) { throw 'Build branding changed.' }
        if ($enabled) { Assert-Denied { Set-KankanFamilyPage $doc $ok } }
    }
}

$max = ('a' * 63 + '.') * 3 + 'org.' + 'z' * 57
Assert-KankanPublicFamilyUrl "https://$max/family/"
Assert-KankanPublicFamilyUrl 'https://a-b.0.example.org/family/'
$bad = @(
    ' ', 'http://example.org/family/', 'HTTPS://example.org/family/', 'https://EXAMPLE.org/family/',
    'https://example.org:443/family/', 'https://name:private-value@example.org/family/',
    'https://example.org/family/?private-value', 'https://example.org/family/#private-value',
    'https://example.org/family', 'https://example.org/%66amily/', 'https://example.org/./family/',
    'https://example.org/FAMILY/', 'https://example.org\family/', " $ok", ($ok + [char]10),
    'https://127.0.0.1/family/', 'https://[::1]/family/', 'https://192.168.0.1/family/',
    'https://localhost/family/', 'https://xn--.org/family/', 'https://用户.org/family/',
    'https://.org/family/', 'https://x..org/family/', 'https://x.org./family/',
    'https://a-.org/family/', 'https://-a.org/family/', 'https://a_b.org/family/',
    'https://a.b/family/', "https://$('a' * 64).org/family/", "https://$($max)z/family/"
)
foreach ($suffix in 'local','localhost','internal','lan','home','arpa','invalid','test','onion','example','corp','intranet','private','localdomain') {
    $bad += "https://service.$suffix/family/"
}
foreach ($value in $bad) { Assert-Denied { Write-KankanBrandManifest $path $fixture $false -PublicFamilyUrl $value } }
if ((Get-FileHash -LiteralPath $path).Hash -ne $before) { throw 'Source manifest was modified.' }

$app = '      E: application (line=1)'
$entry = @"
          E: meta-data (line=2)
            A: $($ns):name(0x01010003)="$key"
            A: $($ns):value(0x01010024)="$ok"
"@
$tree = $app + [char]10 + $entry
Assert-KankanFamilyPageDump $app ''
Assert-KankanFamilyPageDump $tree
Assert-KankanFamilyPageDump $tree $ok
Assert-Denied { Assert-KankanFamilyPageDump $app $ok }
Assert-Denied { Assert-KankanFamilyPageDump $tree '' }
Assert-Denied { Assert-KankanFamilyPageDump $tree 'https://other.example.org/family/' }
Assert-Denied { Assert-KankanFamilyPageDump ($tree + [char]10 + $entry) }
Assert-Denied { Assert-KankanFamilyPageDump ($tree.Replace('https://','http://')) }
Assert-Denied { Assert-KankanFamilyPageDump ($tree.Replace('E: meta-data','    E: meta-data')) }
Write-Host "Family page checks passed with both editions, empty builds and $($bad.Count) invalid URLs."
