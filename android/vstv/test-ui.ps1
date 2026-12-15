#requires -Version 7.2
param([string]$ArtifactsRoot,[string]$JdkHome,[string]$GradleHome,[string]$RoboLib,
    [ValidateSet('Personal','Custom','Community')][string]$Edition='Community',
    [string]$ApkPath,[switch]$RemoteBackOnly,[string]$TestRoot)
$ErrorActionPreference='Stop'
if (!$ArtifactsRoot) { $ArtifactsRoot=Join-Path $HOME '.kankan/artifacts' }
$cache="$ArtifactsRoot/cache/android"
if (!$GradleHome) { $GradleHome="$ArtifactsRoot/cache/gradle-home" }
if (!$JdkHome) {
    $compiler = Get-ChildItem "$cache/jdk" -Recurse -File -Filter javac.exe -ErrorAction SilentlyContinue | Select-Object -First 1
    $JdkHome=if ($compiler) { $compiler.Directory.Parent.FullName } else { $env:JAVA_HOME }
}
$platform="$cache/platform/android-35/android.jar"
if (!(Test-Path -LiteralPath $platform)) {
    $sdk=if ($env:ANDROID_HOME) { $env:ANDROID_HOME } else { $env:ANDROID_SDK_ROOT }
    $platform="$sdk/platforms/android-35/android.jar"
}
if (!$RoboLib) {
    $RoboLib=(Get-ChildItem "$ArtifactsRoot/tests/android-*/lib/robolectric-4.14.1.jar" |
        Sort-Object LastWriteTime -Descending | Select-Object -First 1).DirectoryName
}
if (!$RoboLib) { throw 'Run the Android Java tests to populate the Robolectric cache first.' }
$base = if ($Edition -eq 'Personal') { "$ArtifactsRoot/builds/vstv" } else { "$ArtifactsRoot/builds/vstv-$($Edition.ToLowerInvariant())" }
$release="$base/build"
$int="$release/intermediates"
$javaClasses="$int/javac/release/compileReleaseJavaWithJavac/classes"
$kotlinClasses="$release/tmp/kotlin-classes/release"
$r="$int/compile_and_runtime_not_namespaced_r_class_jar/release/processReleaseResources/R.jar"
$apk=if ($ApkPath) { (Resolve-Path -LiteralPath $ApkPath).Path } else { "$release/outputs/apk/release/KankanLive-release-unsigned.apk" }
$env:KANKAN_BUILD_EDITION=$Edition
$manifest="$int/packaged_manifests/release/processReleaseManifestForPackage/AndroidManifest.xml"
foreach ($inputFile in @("$javaClasses/app/kankantv/player/LiveActivity.class",
                           "$kotlinClasses/app/kankantv/player/VsPanel.class",$r,$apk,$manifest)) {
    if (!(Test-Path -LiteralPath $inputFile)) { throw "Missing release output $inputFile" }
}
if (!$TestRoot) { $TestRoot=Join-Path $ArtifactsRoot 'tests' }
$test=Join-Path $TestRoot ('vstv-ui-'+(Get-Date -Format yyyyMMdd-HHmmss-ffff))
New-Item -ItemType Directory -Path "$test/com/android/tools","$test/lib" -Force | Out-Null
Write-Host "UI test output: $test"
$env:TEMP=$env:TMP=$test
& "$PSScriptRoot/../tests/prepare-fixtures.ps1" -OutputDir "$test/fixtures"
$env:KANKAN_REGION_INDEX="$test/fixtures/regions.json"
$modules="$GradleHome/caches/modules-2/files-2.1"
$libs=Get-ChildItem -LiteralPath $modules -Directory | Where-Object {
    $_.Name -match '^(androidx\..+|org\.jetbrains\.kotlinx?|org\.jetbrains|com\.squareup\.(okhttp3|okio)|com\.google\.zxing)$'
} | Get-ChildItem -File -Recurse | Where-Object {
    $_.Extension -eq '.aar' -or ($_.Extension -eq '.jar' -and $_.BaseName -match '^(okhttp-4\.12\.0|okio-jvm-3\.6\.0|annotation-jvm|core-common|collection-(jvm|ktx)|concurrent-futures|lifecycle-common|core-3\.5|annotations-23|kotlin-stdlib-2\.0\.20|kotlinx-coroutines-(android|core-jvm)-1\.7\.1|kotlinx-serialization-core-jvm)')
}
foreach ($file in $libs) {
    $dst="$test/lib/$($file.BaseName).jar"
    if ($file.Extension -eq '.jar') { Copy-Item -LiteralPath $file.FullName -Destination $dst; continue }
    $aar=[IO.Compression.ZipFile]::OpenRead($file.FullName)
    try {
        $classes=$aar.GetEntry('classes.jar')
        if ($classes -and !(Test-Path -LiteralPath $dst)) { [IO.Compression.ZipFileExtensions]::ExtractToFile($classes,$dst) }
    } finally { $aar.Dispose() }
}
@(
    "android_resource_apk=$apk"
    "android_merged_manifest=$manifest"
    "android_merged_assets=$int/assets/release/mergeReleaseAssets"
    "android_merged_resources=$base/res"
    "android_custom_package=app.kankantv.player"
) | ForEach-Object { $_.Replace('\','/') } | Set-Content "$test/com/android/tools/test_config.properties" -Encoding utf8NoBOM
$cp="$test;$javaClasses;$kotlinClasses;$r;$RoboLib/*;$test/lib/*;$platform"
$sources=@("$PSScriptRoot/srcTest/VsPanelTest.java", "$PSScriptRoot/srcTest/LegacyStartupTest.java")
$classesToRun=@('app.kankantv.player.LegacyStartupTest', 'app.kankantv.player.VsPanelTest')
if ($RemoteBackOnly) {
    $sources+="$PSScriptRoot/srcTest/RemoteBackProbe.java"
    $classesToRun=@('app.kankantv.player.RemoteBackProbe')
}
& "$JdkHome/bin/javac.exe" -proc:none -encoding UTF-8 -cp $cp -d $test @sources
if ($LASTEXITCODE) { throw 'UI test compilation failed.' }
& "$JdkHome/bin/java.exe" "-Djava.io.tmpdir=$test" "-Duser.home=$test" "-Drobolectric.dependency.dir=$cache" '-Drobolectric.offline=true' -cp $cp org.junit.runner.JUnitCore @classesToRun 2>&1 |
    Tee-Object -FilePath "$test/junit.log"
if ($LASTEXITCODE) { throw "See $test/junit.log" }
if ($RemoteBackOnly) { Write-Host "$test/junit.log" } else { Write-Host "$test/vs-panel.png" }
