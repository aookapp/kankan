#requires -Version 7.2
param([string]$ArtifactsRoot,[string]$JdkHome,[string]$GradleHome,[string]$RoboLib)
$ErrorActionPreference='Stop'
if (!$ArtifactsRoot) { $ArtifactsRoot=Join-Path ([IO.Path]::GetPathRoot($PSScriptRoot)) 'DayuArtifacts/kankan' }
$cache="$ArtifactsRoot/cache/android"
if (!$GradleHome) { $GradleHome="$ArtifactsRoot/cache/gradle-home" }
if (!$JdkHome) { $JdkHome=(Get-ChildItem "$cache/jdk" -Recurse -File -Filter javac.exe | Select-Object -First 1).Directory.Parent.FullName }
if (!$RoboLib) {
    $RoboLib=(Get-ChildItem "$ArtifactsRoot/tests/android-*/lib/robolectric-4.14.1.jar" |
        Sort-Object LastWriteTime -Descending | Select-Object -First 1).DirectoryName
}
if (!$RoboLib) { throw 'Run the Android Java tests to populate the Robolectric cache first.' }
$base="$ArtifactsRoot/builds/vstv"
$release="$base/build"
$int="$release/intermediates"
$javaClasses="$int/javac/release/compileReleaseJavaWithJavac/classes"
$kotlinClasses="$release/tmp/kotlin-classes/release"
$r="$int/compile_and_runtime_not_namespaced_r_class_jar/release/processReleaseResources/R.jar"
$apk="$int/linked_resources_binary_format/release/processReleaseResources/linked-resources-binary-format-release.ap_"
$manifest="$int/packaged_manifests/release/processReleaseManifestForPackage/AndroidManifest.xml"
foreach ($inputFile in @("$javaClasses/com/dayucg/kankan/LiveActivity.class",
                           "$kotlinClasses/com/dayucg/kankan/VsPanel.class",$r,$apk,$manifest)) {
    if (!(Test-Path -LiteralPath $inputFile)) { throw "Missing release output $inputFile" }
}
$test=Join-Path $ArtifactsRoot ('tests/vstv-ui-'+(Get-Date -Format yyyyMMdd-HHmmss-ffff))
New-Item -ItemType Directory -Path "$test/com/android/tools","$test/lib" -Force | Out-Null
Write-Host "UI test output: $test"
$env:TEMP=$env:TMP=$test
$modules="$GradleHome/caches/modules-2/files-2.1"
$libs=Get-ChildItem -LiteralPath $modules -Directory | Where-Object {
    $_.Name -match '^(androidx\..+|org\.jetbrains\.kotlinx?|org\.jetbrains|com\.google\.zxing)$'
} | Get-ChildItem -File -Recurse | Where-Object {
    $_.Extension -eq '.aar' -or ($_.Extension -eq '.jar' -and $_.BaseName -match '^(annotation-jvm|core-common|collection-(jvm|ktx)|concurrent-futures|lifecycle-common|core-3\.5|annotations-23|kotlin-stdlib-2\.0\.20|kotlinx-coroutines-(android|core-jvm)-1\.7\.1|kotlinx-serialization-core-jvm)')
}
foreach ($file in $libs) {
    $dst="$test/lib/$($file.BaseName).jar"
    if ($file.Extension -eq '.jar') { Copy-Item -LiteralPath $file.FullName -Destination $dst; continue }
    $aar=[IO.Compression.ZipFile]::OpenRead($file.FullName)
    try {
        $classes=$aar.GetEntry('classes.jar')
        if ($classes) { [IO.Compression.ZipFileExtensions]::ExtractToFile($classes,$dst) }
    } finally { $aar.Dispose() }
}
@(
    "android_resource_apk=$apk"
    "android_merged_manifest=$manifest"
    "android_merged_assets=$base/assets"
    "android_merged_resources=$base/res"
    "android_custom_package=com.dayucg.kankan"
) | ForEach-Object { $_.Replace('\','/') } | Set-Content "$test/com/android/tools/test_config.properties" -Encoding utf8NoBOM
$cp="$test;$javaClasses;$kotlinClasses;$r;$RoboLib/*;$test/lib/*;$cache/platform/android-35/android.jar"
& "$JdkHome/bin/javac.exe" -proc:none -encoding UTF-8 -cp $cp -d $test "$PSScriptRoot/srcTest/VsPanelTest.java"
if ($LASTEXITCODE) { throw 'UI test compilation failed.' }
& "$JdkHome/bin/java.exe" "-Djava.io.tmpdir=$test" "-Duser.home=$test" "-Drobolectric.dependency.dir=$cache" '-Drobolectric.offline=true' -cp $cp org.junit.runner.JUnitCore com.dayucg.kankan.VsPanelTest 2>&1 |
    Tee-Object -FilePath "$test/junit.log"
if ($LASTEXITCODE) { throw "See $test/junit.log" }
Write-Host "$test/vs-panel.png"
