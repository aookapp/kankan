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
            $resources += "$dir/res"
        }
    }
    [PSCustomObject]@{
        Jars = @(Get-ChildItem -LiteralPath $jars.FullName -File -Filter '*.jar' | Sort-Object Name | Select-Object -ExpandProperty FullName)
        Resources = $resources
        Packages = $packages
    }
}
