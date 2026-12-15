#requires -Version 7.2
# Build the unconfigured edition or inspect an existing public package. No signing inputs.
[CmdletBinding(DefaultParameterSetName='Build')]
param(
    [Parameter(Mandatory,ParameterSetName='Build')][string]$ArtifactsRoot,
    [Parameter(ParameterSetName='Build')][string]$Gradle,
    [Parameter(Mandatory,ParameterSetName='Inspect')][string]$InspectApk,
    [Parameter(ParameterSetName='Inspect')][switch]$Signed,
    [Parameter(ParameterSetName='Inspect')][ValidatePattern('^[0-9a-fA-F]{64}$')][string]$ExpectedCertificateSHA256,
    [Parameter(Mandatory,ParameterSetName='Build')][Parameter(ParameterSetName='Inspect')][string]$OutputDir,
    [string]$BuildTools,
    [string]$JdkHome = $env:JAVA_HOME,
    [string]$PublicFamilyUrl = ''
)

$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest
$PSNativeCommandUseErrorActionPreference = $false
. "$PSScriptRoot/website.ps1"
Assert-KankanPublicFamilyUrl $PublicFamilyUrl
$pageCheck = @{}
if ($PSCmdlet.ParameterSetName -eq 'Build' -or $PSBoundParameters.ContainsKey('PublicFamilyUrl')) {
    $pageCheck.PublicFamilyUrl = $PublicFamilyUrl
}
$sdk = if ($env:ANDROID_HOME) { $env:ANDROID_HOME } else { $env:ANDROID_SDK_ROOT }
if (!$BuildTools -and $sdk) { $BuildTools = Join-Path $sdk 'build-tools/35.0.0' }
if (!$JdkHome -or !$BuildTools) { throw 'Specify JDK 17 and Android Build Tools 35.0.0.' }
$java = Join-Path $JdkHome 'bin/java.exe'
$aapt = Join-Path $BuildTools 'aapt2.exe'
$align = Join-Path $BuildTools 'zipalign.exe'
$verifier = Join-Path $BuildTools 'lib/apksigner.jar'
foreach ($tool in $java,$aapt,$align,$verifier) {
    if (!(Test-Path -LiteralPath $tool -PathType Leaf)) { throw "Missing Android build tool: $tool" }
}
if ($ExpectedCertificateSHA256 -and !$Signed) { throw 'Certificate validation requires -Signed.' }
$repo = (Split-Path -Parent $PSScriptRoot) + [IO.Path]::DirectorySeparatorChar
function Get-CommunityDestination([string]$Path) {
    $absolute = $ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($Path)
    if (($absolute + [IO.Path]::DirectorySeparatorChar).StartsWith($repo,[StringComparison]::OrdinalIgnoreCase)) {
        throw 'Keep generated files outside the checkout.'
    }
    return $absolute
}
if ($OutputDir) {
    $OutputDir = Get-CommunityDestination $OutputDir
    if ((Test-Path -LiteralPath $OutputDir) -and
        (!(Test-Path -LiteralPath $OutputDir -PathType Container) -or
         (Get-ChildItem -Force -LiteralPath $OutputDir | Select-Object -First 1))) {
        throw 'Use a new or empty output directory.'
    }
}

function Assert-CommunityArchive([string]$Path) {
    $expected = @('LICENSE-2.0.txt','LICENSE-VSTV.txt','NOTICE.txt')
    $seen = [Collections.Generic.HashSet[string]]::new([StringComparer]::Ordinal)
    $zip = [IO.Compression.ZipFile]::OpenRead($Path)
    try {
        foreach ($entry in $zip.Entries) {
            $name = $entry.FullName
            if (!$seen.Add($name) -or $name -match '(^/|\\|(^|/)\.\.?(/|$))') {
                throw 'Duplicate or invalid APK entry.'
            }
            if ($name -match '^lib/|\.so$|(^|/)(?:android|sources|regions|blocklist)\.json$|(^|/)epg\.xml(?:\.gz)?$|\.(?:m3u8?|p12|jks|pass|keystore)$') {
                throw 'Community APK contains private configuration, media data or a native extension.'
            }
            if (!$Signed -and $name -match '^META-INF/(?:MANIFEST\.MF|[^/]+\.(?:SF|RSA|EC|DSA))$') {
                throw 'Expected an unsigned APK.'
            }
            if ($name -notmatch '^assets/') { continue }
            if ($name -cin 'assets/dexopt/baseline.prof','assets/dexopt/baseline.profm') { continue }
            $leaf = $name.Substring(7)
            if ($leaf -cnotin $expected -or $entry.Length -gt 128KB) { throw 'Unexpected APK asset.' }
            # Git checkouts may differ in line endings. Compare the full notice text.
            $reader = [IO.StreamReader]::new($entry.Open(),[Text.UTF8Encoding]::new($false,$true))
            try { $actual = $reader.ReadToEnd() } finally { $reader.Dispose() }
            $source = [IO.File]::ReadAllText((Join-Path $PSScriptRoot "player-deps/$leaf"))
            if (!$actual.ReplaceLineEndings().Equals($source.ReplaceLineEndings(),[StringComparison]::Ordinal)) {
                throw 'Packaged third-party notice differs from this checkout.'
            }
        }
        foreach ($leaf in $expected) {
            if (!$seen.Contains("assets/$leaf")) { throw 'Missing third-party notice.' }
        }
        if (!$seen.Contains('classes.dex') -or !$seen.Contains('AndroidManifest.xml')) { throw 'Incomplete APK.' }
    } finally { $zip.Dispose() }
}

# aapt2 emits UTF-8 even on runners using a different console code page.
function Read-CommunityDump {
    $start = [Diagnostics.ProcessStartInfo]::new($aapt)
    $start.UseShellExecute = $false
    $start.CreateNoWindow = $true
    $start.RedirectStandardOutput = $true
    $start.StandardOutputEncoding = [Text.Encoding]::UTF8
    $start.ArgumentList.Add('dump')
    foreach ($arg in $args) { $start.ArgumentList.Add($arg) }
    $proc = [Diagnostics.Process]::Start($start)
    try {
        $text = $proc.StandardOutput.ReadToEnd()
        $proc.WaitForExit()
        if ($proc.ExitCode -ne 0) { throw 'Cannot inspect Community APK resources.' }
        return $text
    } finally { $proc.Dispose() }
}

function Assert-CommunityLauncher([string]$Path) {
    # Resource numbers and compressed filenames vary between builds.
    $table = Read-CommunityDump resources $Path
    $ids = @{}
    $xml = @{}
    foreach ($key in 'mipmap/ic_launcher','drawable/kk_brand_background','drawable/ic_launcher_foreground','drawable/kk_brand_mark') {
        if ($table -cnotmatch "(?m)^ +resource (0x[0-9a-f]+) $key\r?\n((?: +\([^\n]+\n)+)") {
            throw "Missing launcher resource: $key"
        }
        $ids[$key] = $Matches[1]
        $formats = $Matches[2]
        if ($key -eq 'mipmap/ic_launcher' -and
            ($formats -notmatch 'type=PNG' -or $formats -notmatch 'anydpi-v26' -or $formats -notmatch 'anydpi-v33')) {
            throw 'Missing legacy or adaptive launcher icons.'
        }
        $xml[$key] = @([regex]::Matches($formats,'\(file\) (res/\S+\.xml) type=XML') | ForEach-Object {
            Read-CommunityDump xmltree $Path --file $_.Groups[1].Value
        })
    }
    $icon = $ids['mipmap/ic_launcher']
    $background = $ids['drawable/kk_brand_background']
    $foreground = $ids['drawable/ic_launcher_foreground']
    $mark = $ids['drawable/kk_brand_mark']
    if ($xml['mipmap/ic_launcher'].Count -lt 2 -or ($xml['mipmap/ic_launcher'] -notmatch "=@$background\b") -or
        ($xml['mipmap/ic_launcher'] -notmatch "=@$foreground\b") -or
        !($xml['drawable/kk_brand_background'] -match ':color\(\w+\)=#ffffd305\b') -or
        !($xml['drawable/ic_launcher_foreground'] -match "=@$mark\b") -or
        [regex]::Matches(($xml['drawable/kk_brand_mark'] -join ''),':fillColor\(\w+\)=#ffffffff\b').Count -ne 2) {
        throw 'Expected the yellow two-eye launcher artwork.'
    }
    $manifest = Read-CommunityDump xmltree $Path --file AndroidManifest.xml
    Assert-KankanFamilyPageDump -XmlTree $manifest @pageCheck
    $nodes = $manifest -csplit '(?m)(?=^ +E: (?:application|activity(?:-alias)?|service|provider|receiver) )'
    $application = @($nodes -cmatch '^ +E: application ')
    $launch = @($nodes -cmatch '^ +E: activity(?:-alias)? ' -cmatch '"android\.intent\.category\.(?:LEANBACK_)?LAUNCHER"' -cnotmatch ':enabled\(\w+\)=false')
    if ($application.Count -ne 1 -or $launch.Count -ne 1 -or $launch[0] -cnotmatch '^ +E: activity-alias ' -or
        $launch[0] -cnotmatch ':name\(\w+\)="app\.kankantv\.player\.LaunchSun"' -or $launch[0] -cnotmatch ':exported\(\w+\)=true' -or
        $launch[0] -cnotmatch '"android\.intent\.action\.MAIN"' -or $launch[0] -cnotmatch '"android\.intent\.category\.LAUNCHER"' -or
        $launch[0] -cnotmatch '"android\.intent\.category\.LEANBACK_LAUNCHER"') {
        throw 'LaunchSun must be the only enabled launcher for both phones and TVs.'
    }
    foreach ($node in $application[0],$launch[0]) {
        if ($node -cnotmatch ':label\(\w+\)="看看TV"' -or $node -cnotmatch ":icon\(\w+\)=@$icon\b" -or
            $node -cnotmatch ":roundIcon\(\w+\)=@$icon\b") {
            throw 'Expected the literal 看看TV label and default icon on the application and launcher.'
        }
    }
}

if ($PSCmdlet.ParameterSetName -eq 'Build') {
    $ArtifactsRoot = Get-CommunityDestination $ArtifactsRoot
    if (!$Gradle) { $Gradle = (Get-Command gradle.bat -CommandType Application).Source }
    & "$PSScriptRoot/build.ps1" -Edition Community -UnsignedOnly -ArtifactsRoot $ArtifactsRoot -Gradle $Gradle -JdkHome $JdkHome -BuildTools $BuildTools -PublicFamilyUrl $PublicFamilyUrl
    $InspectApk = Join-Path $ArtifactsRoot 'builds/vstv-community/build/outputs/apk/release/KankanLive-release-unsigned.apk'
}
$file = Get-Item -LiteralPath $InspectApk
if ($file.PSIsContainer -or $file.Extension -ine '.apk' -or $file.Length -le 0 -or $file.Length -gt 128MB) {
    throw 'Expected a nonempty APK no larger than 128 MiB.'
}
$path = $file.FullName
$digest = (Get-FileHash -LiteralPath $path -Algorithm SHA256).Hash.ToLowerInvariant()
Assert-CommunityArchive $path
$app = ([xml](Get-Content -LiteralPath "$PSScriptRoot/AndroidManifest.xml" -Raw)).manifest
$ns = 'http://schemas.android.com/apk/res/android'
$version = $app.GetAttribute('versionName',$ns)
$code = $app.GetAttribute('versionCode',$ns)
if ($version -notmatch '^\d+\.\d+\.\d+$' -or $code -notmatch '^[1-9]\d*$') { throw 'Invalid source version.' }
$id = 'app.kankantv.player.community'
$metadata = (Read-CommunityDump badging $path) -split '\r?\n'
if (!$metadata -or
    !$metadata[0].StartsWith("package: name='$id' versionCode='$code' versionName='$version'",[StringComparison]::Ordinal) -or
    !($metadata -cmatch "^(?:minSdkVersion|sdkVersion):'23'$") -or !($metadata -cmatch "^targetSdkVersion:'35'$") -or
    ($metadata -match 'application-debuggable|REQUEST_INSTALL_PACKAGES|^native-code:')) {
    throw 'Wrong package, version, SDK or permissions for the Community edition.'
}
Assert-CommunityLauncher $path

$certificate = ''
$filename = "KankanCommunity-$version-unsigned.apk"
if ($Signed) {
    $report = (& $java -jar $verifier verify --verbose --print-certs $path 2>$null) -join [Environment]::NewLine
    if ($LASTEXITCODE -ne 0 -or $report -notmatch '(?m)^Number of signers: 1\s*$' -or
        $report -match '(?i)CN\s*=\s*(?:Android Debug|Kankan Node Local Test)') {
        throw 'Expected a valid APK with a single release signer.'
    }
    foreach ($scheme in 1,2,3) {
        if ($report -notmatch "(?m)^Verified using v$scheme scheme [^:]+: true\s*$") {
            throw "Missing APK signature scheme v$scheme."
        }
    }
    if ($report -notmatch '(?m)^Signer #1 certificate SHA-256 digest: ([a-fA-F0-9]{64})\s*$') {
        throw 'Cannot determine the signing certificate digest.'
    }
    $certificate = $Matches[1].ToLowerInvariant()
    if ($ExpectedCertificateSHA256 -and $certificate -ine $ExpectedCertificateSHA256) { throw 'Unexpected signing certificate.' }
    $filename = "KankanCommunity-$version.apk"
} else {
    # Also detect APKs with a v2/v3 signing block but no v1 JAR entries.
    $report = (& $java -jar $verifier verify --min-sdk-version 24 $path 2>&1) -join [Environment]::NewLine
    if ($LASTEXITCODE -eq 0 -or $report -notmatch 'Missing META-INF/MANIFEST.MF') {
        throw 'Expected an unsigned APK with no signing block.'
    }
}

# Finish with a positive verification. Unsigned APKs intentionally fail apksigner verify.
& $align -c 4 $path *> $null
if ($LASTEXITCODE -ne 0) { throw 'APK alignment check failed.' }

if ($OutputDir) {
    [void][IO.Directory]::CreateDirectory($OutputDir)
    $dest = Join-Path $OutputDir $filename
    $created = [Collections.Generic.List[string]]::new()
    try {
        [IO.File]::Copy($path,$dest,$false)
        $created.Add($dest)
        if ((Get-FileHash -LiteralPath $dest).Hash -ine $digest) { throw 'APK changed during inspection.' }
        $files = [ordered]@{ 'SHA256SUMS.txt' = "$digest  $filename" }
        if ($Signed) { $files['CERTIFICATE-SHA256.txt'] = $certificate }
        foreach ($entry in $files.GetEnumerator()) {
            $target = Join-Path $OutputDir $entry.Key
            $stream = [IO.File]::Open($target,[IO.FileMode]::CreateNew,[IO.FileAccess]::Write)
            try {
                $created.Add($target)
                $bytes = [Text.Encoding]::ASCII.GetBytes($entry.Value+[char]10)
                $stream.Write($bytes,0,$bytes.Length)
            } finally { $stream.Dispose() }
        }
    } catch {
        foreach ($item in $created) { [IO.File]::Delete($item) }
        throw
    }
}
[pscustomobject]@{ FileName=$filename; PackageName=$id; VersionName=$version; VersionCode=[int]$code; SHA256=$digest; CertificateSHA256=$certificate }
