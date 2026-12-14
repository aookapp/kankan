#requires -Version 7.2
# Local signing only. Reuse the existing release identity. Never create a signing key here.
[CmdletBinding()]
param(
    [Parameter(Mandatory)][string]$InputApk,
    [Parameter(Mandatory)][ValidatePattern('^[a-fA-F0-9]{64}$')][string]$ExpectedSHA256,
    [Parameter(Mandatory)][string]$KeyStore,
    [Parameter(Mandatory)][string]$PasswordFile,
    [Parameter(Mandatory)][string]$Alias,
    [Parameter(Mandatory)][string]$OutputDir,
    [Parameter(Mandatory)][string]$BuildTools,
    [Parameter(Mandatory)][string]$JdkHome,
    [ValidatePattern('^[a-fA-F0-9]{64}$')][string]$ExpectedCertificateSHA256
)

$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest
$PSNativeCommandUseErrorActionPreference = $false
$repo = (Split-Path -Parent $PSScriptRoot) + [IO.Path]::DirectorySeparatorChar
$dest = $ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($OutputDir)
if (($dest + [IO.Path]::DirectorySeparatorChar).StartsWith($repo,[StringComparison]::OrdinalIgnoreCase)) {
    throw 'Keep generated files outside the checkout.'
}
if ((Test-Path -LiteralPath $dest) -and
    (!(Test-Path -LiteralPath $dest -PathType Container) -or
     (Get-ChildItem -Force -LiteralPath $dest | Select-Object -First 1))) {
    throw 'Use a new or empty output directory.'
}

$source = (Get-Item -LiteralPath $InputApk).FullName
$tools = @{ BuildTools=$BuildTools; JdkHome=$JdkHome }
$inspect = Join-Path $PSScriptRoot 'ci-community.ps1'
# Deny writes to the unsigned input from checksum verification through signing.
$lock = [IO.File]::Open($source,[IO.FileMode]::Open,[IO.FileAccess]::Read,[IO.FileShare]::Read)
try {
    if ((Get-FileHash -InputStream $lock -Algorithm SHA256).Hash -ine $ExpectedSHA256) {
        throw 'Unsigned APK SHA-256 mismatch.'
    }
    $checked = & $inspect -InspectApk $source @tools
    if ($checked.SHA256 -ine $ExpectedSHA256) { throw 'Unsigned APK changed during inspection.' }
    foreach ($file in $KeyStore,$PasswordFile) {
        $resolved = $ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($file)
        if ($resolved.StartsWith($repo,[StringComparison]::OrdinalIgnoreCase) -or ![IO.File]::Exists($resolved)) {
            throw 'Supply existing signing files from outside this checkout.'
        }
    }
    $java = Join-Path $JdkHome 'bin/java.exe'
    $signer = Join-Path $BuildTools 'lib/apksigner.jar'
    $parent = [IO.Directory]::CreateDirectory($dest).Parent.FullName
    $temporary = Join-Path $parent ('community-' + [Guid]::NewGuid().ToString('N') + '.apk')
    try {
        # apksigner reads the password file itself. Its diagnostics are never copied into a release log.
        $arguments = @('-jar',$signer,'sign','--ks',$KeyStore,'--ks-key-alias',$Alias,
            # The PKCS12 key uses its store password. Passing the same file twice
            # asks apksigner for a second line and breaks single-line files.
            '--ks-pass',"file:$PasswordFile",
            '--v1-signing-enabled','true','--v2-signing-enabled','true',
            '--v3-signing-enabled','true','--v4-signing-enabled','false','--out',$temporary,$source)
        & $java @arguments *> $null
        if ($LASTEXITCODE -ne 0) { throw 'Local signing failed. Verify the selected identity and password file.' }
        if ($ExpectedCertificateSHA256) { $tools.ExpectedCertificateSHA256=$ExpectedCertificateSHA256 }
        & $inspect -InspectApk $temporary -Signed -OutputDir $dest @tools
    } finally {
        [IO.File]::Delete($temporary)
    }
} finally {
    $lock.Dispose()
}
