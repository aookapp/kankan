# The lock covers runtime classes only. In particular, annotation-jvm replaces
# the Kotlin metadata-only annotation module and Guava supplies ListenableFuture.
function Initialize-PlayerDependencies([string]$CacheRoot, [string]$Destination) {
    $jars = New-Item -ItemType Directory -Path "$Destination/player-jars"
    Copy-Item -LiteralPath "$PSScriptRoot/LICENSE-VSTV.txt", "$PSScriptRoot/LICENSE-2.0.txt", "$PSScriptRoot/NOTICE.txt", "$PSScriptRoot/artifacts.sha256" -Destination "$Destination/assets"

    $resources = @()
    $packages = @()
    foreach ($line in Get-Content -LiteralPath "$PSScriptRoot/artifacts.sha256") {
        if ($line -notmatch '^([a-f0-9]{64})  ([a-zA-Z0-9_./-]+\.(aar|jar))$') {
            throw "Invalid Media3 dependency record: $line"
        }
        $sha, $path, $kind = $Matches[1], $Matches[2], $Matches[3]
        $artifact = Join-Path $CacheRoot "m2/$path"
        $name = [IO.Path]::GetFileNameWithoutExtension($path)
        if (!(Test-Path -LiteralPath $artifact -PathType Leaf) -or
            (Get-FileHash -LiteralPath $artifact -Algorithm SHA256).Hash -ne $sha) {
            $mirror = if ($path.StartsWith('androidx/')) {
                'https://dl.google.com/dl/android/maven2'
            } else {
                'https://repo.maven.apache.org/maven2'
            }
            New-Item -ItemType Directory -Path (Split-Path -Parent $artifact) -Force | Out-Null
            $pending = "$Destination/$name.download"
            Invoke-WebRequest -Uri "$mirror/$path" -OutFile $pending -MaximumRetryCount 2 -TimeoutSec 120
            if ((Get-FileHash -LiteralPath $pending -Algorithm SHA256).Hash -ne $sha) {
                throw "Unexpected download checksum for $path"
            }
            [IO.File]::Move($pending, $artifact, $true)
        }
        $jar = Join-Path $jars.FullName "$name.jar"
        if ($kind -eq 'jar') {
            Copy-Item -LiteralPath $artifact -Destination $jar
            continue
        }
        $dir = Join-Path $Destination "aars/$name"
        [IO.Compression.ZipFile]::ExtractToDirectory($artifact, $dir)
        Copy-Item -LiteralPath "$dir/classes.jar" -Destination $jar
        if ((Test-Path -LiteralPath "$dir/R.txt") -and (Get-Item -LiteralPath "$dir/R.txt").Length) {
            $packages += ([xml](Get-Content -LiteralPath "$dir/AndroidManifest.xml" -Raw)).manifest.package
            if (Test-Path -LiteralPath "$dir/res" -PathType Container) {
                $resources += "$dir/res"
            }
        }
    }
    [PSCustomObject]@{
        Jars = @(Get-ChildItem -LiteralPath $jars.FullName -File -Filter '*.jar' | Sort-Object Name | Select-Object -ExpandProperty FullName)
        Resources = $resources
        Packages = $packages
    }
}

# Optional prebuilt video renderer for local builds. The Java test harness and
# the default player remain independent of native libraries and extra ABIs.
function Resolve-KankanVideoExtension([string]$CacheRoot,[string]$BuildDir) {
    $path = 'io/github/anilbeesetti/nextlib-media3ext/1.9.1-0.11.0/nextlib-media3ext-1.9.1-0.11.0.aar'
    $expected = '975500ecb0227f11d00d46eaca57098a0aef7b109044aaf3acee303beb7b723c'
    $artifact = Join-Path $CacheRoot "m2/$path"
    if (!(Test-Path -LiteralPath $artifact -PathType Leaf) -or
            (Get-FileHash -LiteralPath $artifact -Algorithm SHA256).Hash -ne $expected) {
        $pending = Join-Path $BuildDir 'nextlib.aar.download'
        Invoke-WebRequest -Uri "https://repo.maven.apache.org/maven2/$path" -OutFile $pending -MaximumRetryCount 2 -TimeoutSec 120
        if ((Get-FileHash -LiteralPath $pending -Algorithm SHA256).Hash -ne $expected) {
            throw 'Unexpected NextLib video archive checksum.'
        }
        New-Item -ItemType Directory -Path (Split-Path -Parent $artifact) -Force | Out-Null
        [IO.File]::Move($pending, $artifact, $true)
    }
    return $artifact
}
