#requires -Version 7.2
param([string]$ArtifactsRoot, [string]$JdkHome, [string]$Maven = 'mvn.cmd')
$ErrorActionPreference = 'Stop'
$repo = Split-Path $PSScriptRoot -Parent
if (!$ArtifactsRoot) { $ArtifactsRoot = Join-Path ([IO.Path]::GetPathRoot($repo)) 'DayuArtifacts/kankan' }
$cache = Join-Path $ArtifactsRoot 'cache/android'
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
$apk = (Get-ChildItem "$ArtifactsRoot/builds/android/*/KankanNode-*.apk" | Sort-Object LastWriteTime -Descending | Select-Object -First 1)
if (!$apk) { throw 'Build the application first.' }
$build = $apk.Directory.FullName
& $Maven -B -ntp -f "$PSScriptRoot/tests/pom.xml" org.apache.maven.plugins:maven-dependency-plugin:3.8.1:copy-dependencies "-DoutputDirectory=$lib"
if ($LASTEXITCODE) { throw 'Could not resolve test dependencies.' }
Get-ChildItem $lib -Filter *.aar | ForEach-Object {
    $zip = [IO.Compression.ZipFile]::OpenRead($_.FullName)
    try { [IO.Compression.ZipFileExtensions]::ExtractToFile($zip.GetEntry('classes.jar'), "$lib/$($_.BaseName).jar") }
    finally { $zip.Dispose() }
}
foreach ($version in '11-robolectric-6757853-i7','15-robolectric-12650502-i7') {
    $file = "android-all-instrumented-$version.jar"
    $url = "https://repo.maven.apache.org/maven2/org/robolectric/android-all-instrumented/$version/$file"
    if (!(Test-Path "$cache/$file")) { Invoke-WebRequest $url -OutFile "$cache/$file" }
    $expected = (Invoke-RestMethod "$url.sha1").Trim()
    if ((Get-FileHash "$cache/$file" -Algorithm SHA1).Hash -ne $expected) { throw "Checksum mismatch for $file" }
}
@(
    "android_resource_apk=$($apk.FullName)"
    "android_merged_manifest=$PSScriptRoot/AndroidManifest.xml"
    "android_merged_assets=$build/assets"
    "android_merged_resources=$PSScriptRoot/res"
    "android_custom_package=com.dayucg.kankan"
) | ForEach-Object { $_.Replace('\','/') } | Set-Content "$test/com/android/tools/test_config.properties" -Encoding utf8NoBOM
$cp = "$build/classes;$test;$lib/*;$cache/platform/android-35/android.jar"
& "$JdkHome/bin/javac.exe" -proc:none -encoding UTF-8 -cp $cp -d $test "$PSScriptRoot/tests/NodeTest.java" "$PSScriptRoot/tests/CatalogTest.java"
if ($LASTEXITCODE) { throw 'Test compilation failed.' }
& "$JdkHome/bin/java.exe" -cp $cp com.dayucg.kankan.CatalogTest "$repo/hn.m3u"
if ($LASTEXITCODE) { throw 'Catalogue tests failed.' }
& "$JdkHome/bin/java.exe" "-Djava.io.tmpdir=$test" "-Duser.home=$cache/home" "-Drobolectric.dependency.dir=$cache" '-Drobolectric.offline=true' -cp $cp org.junit.runner.JUnitCore com.dayucg.kankan.NodeTest
if ($LASTEXITCODE) { throw 'Android tests failed.' }
