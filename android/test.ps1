#requires -Version 7.2
param(
    [string]$ArtifactsRoot,
    [string]$JdkHome,
    [string]$Maven,
    [string]$Platform,
    [string]$ApkPath,
    [switch]$Offline
)
$ErrorActionPreference = 'Stop'
$repo = Split-Path $PSScriptRoot -Parent
if (!$ArtifactsRoot) { $ArtifactsRoot = Join-Path ([IO.Path]::GetPathRoot($repo)) 'DayuArtifacts/kankan' }
$cache = Join-Path $ArtifactsRoot 'cache/android'
if (!$Maven) {
    $local = Join-Path $cache 'apache-maven-3.9.9/bin/mvn.cmd'
    $Maven = if (Test-Path -LiteralPath $local) { $local } else { 'mvn.cmd' }
}
if (!$Platform) {
    $sdk = if ($env:ANDROID_HOME) { $env:ANDROID_HOME } else { $env:ANDROID_SDK_ROOT }
    $Platform = if ($sdk -and (Test-Path "$sdk/platforms/android-35/android.jar")) {
        "$sdk/platforms/android-35"
    } else { "$cache/platform/android-35" }
}
if (!$JdkHome) {
    $compiler = Get-ChildItem "$cache/jdk" -Filter javac.exe -Recurse -File -ErrorAction SilentlyContinue | Select-Object -First 1
    $JdkHome = if ($compiler) { $compiler.Directory.Parent.FullName } else { $env:JAVA_HOME }
}
$env:JAVA_HOME = $JdkHome
$test = Join-Path $ArtifactsRoot ('tests/android-' + (Get-Date -Format yyyyMMdd-HHmmss-ffff))
$lib = Join-Path $test 'lib'
New-Item -ItemType Directory "$test/com/android/tools",$lib -Force | Out-Null
$env:TMP = $test
$env:TEMP = $test
$env:MAVEN_OPTS = "-Dmaven.repo.local=$cache/m2 -Duser.home=$cache/home"
$apk = if ($ApkPath) { Get-Item -LiteralPath $ApkPath } else {
    Get-ChildItem "$ArtifactsRoot/builds/android/*/aligned.apk" | Where-Object { Test-Path (Join-Path $_.DirectoryName 'player-jars') } | Sort-Object LastWriteTime -Descending | Select-Object -First 1
}
if (!$apk) { throw 'Run android/build.ps1 -JavaTestsOnly first.' }
$build = $apk.Directory.FullName
if (!(Test-Path -LiteralPath "$build/player-jars")) { throw 'Use a current APK from builds/android with its compiled classes and player-jars.' }
$options = @('-B', '-ntp', '-f', "$PSScriptRoot/tests/pom.xml")
if ($Offline) { $options += '-o' }
& $Maven @options org.apache.maven.plugins:maven-dependency-plugin:3.8.1:copy-dependencies "-DoutputDirectory=$lib"
if ($LASTEXITCODE) { throw 'Could not resolve test dependencies.' }
Get-ChildItem $lib -Filter *.aar | ForEach-Object {
    $zip = [IO.Compression.ZipFile]::OpenRead($_.FullName)
    try { [IO.Compression.ZipFileExtensions]::ExtractToFile($zip.GetEntry('classes.jar'), "$lib/$($_.BaseName).jar") }
    finally { $zip.Dispose() }
}
$androidHashes = @{
    '11-robolectric-6757853-i7' = '7F4ACCAE465A47E75E7591877B98E71FB982A908CFFC4BA4B3CA0319CB6A0A10'
    '15-robolectric-12650502-i7' = '33C2D7CC4186D4605269D5D411FA1818972C5B30A9F70BFBBD3D430B076AF52F'
}
foreach ($version in $androidHashes.Keys) {
    $file = "android-all-instrumented-$version.jar"
    $url = "https://repo.maven.apache.org/maven2/org/robolectric/android-all-instrumented/$version/$file"
    if (!(Test-Path "$cache/$file")) {
        if ($Offline) { throw "Offline cache missing $file" }
        Invoke-WebRequest $url -OutFile "$cache/$file"
    }
    if ((Get-FileHash "$cache/$file" -Algorithm SHA256).Hash -ne $androidHashes[$version]) { throw "Checksum mismatch for $file" }
}
@(
    "android_resource_apk=$($apk.FullName)"
    "android_merged_manifest=$PSScriptRoot/AndroidManifest.xml"
    "android_merged_assets=$build/assets"
    "android_merged_resources=$PSScriptRoot/res"
    "android_custom_package=com.dayucg.kankan"
) | ForEach-Object { $_.Replace('\','/') } | Set-Content "$test/com/android/tools/test_config.properties" -Encoding utf8NoBOM
$cp = "$build/classes;$test;$lib/*;$build/player-jars/*;$Platform/android.jar"
$tests = @(Get-ChildItem -LiteralPath "$PSScriptRoot/tests" -File -Filter '*.java' | Sort-Object Name)
$junit = @($tests | Where-Object { $_.Name -like '*Test.java' -and $_.Name -ne 'CatalogTest.java' } |
    ForEach-Object { 'com.dayucg.kankan.' + $_.BaseName })
if (!$junit.Count) { throw 'No Android test classes found.' }
Write-Host "Test output: $test"
Write-Host "JUnit: $($junit -join ', ')"
& "$JdkHome/bin/javac.exe" -proc:none -encoding UTF-8 -cp $cp -d $test $tests.FullName
if ($LASTEXITCODE) { throw 'Test compilation failed.' }
& "$JdkHome/bin/java.exe" -cp $cp com.dayucg.kankan.CatalogTest "$repo/hn.m3u"
if ($LASTEXITCODE) { throw 'Catalogue tests failed.' }
& "$JdkHome/bin/java.exe" "-Djava.io.tmpdir=$test" "-Duser.home=$cache/home" "-Drobolectric.dependency.dir=$cache" '-Drobolectric.offline=true' -cp $cp org.junit.runner.JUnitCore @junit |
    Tee-Object -FilePath "$test/junit.log"
if ($LASTEXITCODE) { throw 'Android tests failed.' }
