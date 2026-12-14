#requires -Version 7.2
# Local packaging only. Upload the two files from one version directory to /updates/.
function Get-KankanApkMetadata([string]$ApkPath, [string]$BuildTools) {
    $aapt = Join-Path $BuildTools 'aapt2.exe'
    $info = (& $aapt dump badging $ApkPath 2>$null) -join "`n"
    if ($LASTEXITCODE -ne 0) { throw 'Cannot inspect the APK manifest.' }
    $package = [regex]::Match($info, "(?m)^package: name='([a-z][a-z0-9_]*(?:\.[a-z][a-z0-9_]*)+)' versionCode='([1-9][0-9]*)' versionName='([0-9]+\.[0-9]+\.[0-9]+)'")
    $sdk = [regex]::Match($info, "(?m)^(?:minSdkVersion|sdkVersion):'([1-9][0-9]*)'")
    if (!$package.Success -or !$sdk.Success) { throw 'Invalid application ID, version or minimum SDK in the APK.' }
    [pscustomobject]@{
        packageName = $package.Groups[1].Value
        versionCode = [int]$package.Groups[2].Value
        versionName = $package.Groups[3].Value
        minSdk = [int]$sdk.Groups[1].Value
    }
}

function Assert-KankanUpdatePayload([string]$ApkPath, $Metadata) {
    $file = Get-Item -LiteralPath $ApkPath -ErrorAction Stop
    if ($file.Length -ne $Metadata.size -or
        (Get-FileHash -LiteralPath $ApkPath -Algorithm SHA256).Hash.ToLowerInvariant() -cne $Metadata.sha256) {
        throw 'Update payload does not match the manifest size or SHA-256.'
    }
}

function Export-KankanUpdate {
    [CmdletBinding()]
    param(
        [Parameter(Mandatory)][string]$ApkPath,
        [Parameter(Mandatory)][string]$ArtifactsRoot,
        [Parameter(Mandatory)][string]$ApplicationId,
        [Parameter(Mandatory)][string]$BuildTools,
        [Parameter(Mandatory)][string]$JdkHome,
        [string]$Notes = ''
    )
    $ErrorActionPreference = 'Stop'
    # Keep the publisher in sync with UpdatePackage.validNotes. No automatic build metadata.
    $Notes = $Notes.Replace("`r`n", "`n").Replace("`r", "`n")
    $forbidden = '[\p{Cc}-[\n]]|[\p{Cf}\\]|//|(?:https?|ftp|file|intent|javascript|mailto|tel|data|market|sms):|www\.|' +
        '(?:[a-z0-9_-]+\.)+[a-z]{2,}(?![a-z])|(?:[0-9]{1,3}\.){3}[0-9]{1,3}|' +
        'BEGIN [A-Z ]*KEY'
    try { [void][Text.UTF8Encoding]::new($false,$true).GetByteCount($Notes) }
    catch { throw 'Release notes must be valid UTF-8 text.' }
    if ($Notes.Length -gt 500 -or $Notes.Normalize([Text.NormalizationForm]::FormKC) -match $forbidden) {
        throw 'Use up to 500 UTF-16 units of public release notes without links, control characters or credentials.'
    }
    $source = Get-Item -LiteralPath $ApkPath
    if ($source.PSIsContainer -or $source.Length -le 0 -or $source.Length -gt 128MB) {
        throw 'Expected a nonempty APK no larger than 128 MiB.'
    }
    $java = Join-Path $JdkHome 'bin/java.exe'
    $signer = Join-Path $BuildTools 'lib/apksigner.jar'
    $hash = (Get-FileHash -LiteralPath $source.FullName -Algorithm SHA256).Hash.ToLowerInvariant()
    & $java -jar $signer verify $source.FullName *> $null
    if ($LASTEXITCODE -ne 0) { throw 'Refusing to package an unsigned or invalid APK.' }
    $metadata = Get-KankanApkMetadata $source.FullName $BuildTools
    if ($ApplicationId -cne $metadata.packageName) { throw 'The signed APK belongs to another application.' }
    $code = $metadata.versionCode
    $payload = [ordered]@{
        schema = 1
        packageName = $metadata.packageName
        versionCode = $code
        versionName = $metadata.versionName
        minSdk = $metadata.minSdk
        apk = "$ApplicationId-$code.apk"
        size = $source.Length
        sha256 = $hash
        notes = $Notes
    }

    $dir = Join-Path $ArtifactsRoot "releases/android/updates/$ApplicationId/$code"
    $folder = [IO.Directory]::CreateDirectory($ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($dir))
    $file = Join-Path $folder.FullName $payload.apk
    $json = Join-Path $folder.FullName "$ApplicationId.json"
    $nonce = [Guid]::NewGuid().ToString('N')
    $staging = Join-Path $folder.FullName ".$nonce.apk"
    $pending = Join-Path $folder.FullName ".$nonce.json"
    $backup = Join-Path $folder.FullName ".$nonce.previous"
    try {
        [IO.File]::Copy($source.FullName, $staging)
        $payload | ConvertTo-Json -Compress | Set-Content -LiteralPath $pending -Encoding utf8NoBOM
        $record = Get-Content -LiteralPath $pending -Raw | ConvertFrom-Json -AsHashtable
        Assert-KankanUpdatePayload $staging $record
        # Install metadata last. If that step fails, leave the previous pair usable.
        if ([IO.File]::Exists($file)) { [IO.File]::Replace($staging, $file, $backup) }
        else { [IO.File]::Move($staging, $file) }
        try { [IO.File]::Move($pending, $json, $true) }
        catch {
            if ([IO.File]::Exists($backup)) { [IO.File]::Move($backup, $file, $true) }
            else { Remove-Item -LiteralPath $file -Force }
            throw
        }
        if ([IO.File]::Exists($backup)) { Remove-Item -LiteralPath $backup -Force }
        Assert-KankanUpdatePayload $file $record
        return $json
    } finally {
        foreach ($temporary in @($staging, $pending)) {
            if ([IO.File]::Exists($temporary)) { Remove-Item -LiteralPath $temporary -Force }
        }
    }
}
