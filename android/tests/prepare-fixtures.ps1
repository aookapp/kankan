#requires -Version 7.2
param([Parameter(Mandatory)][string]$OutputDir)
$ErrorActionPreference='Stop'
Set-StrictMode -Version Latest
$target=(New-Item -ItemType Directory -Path $OutputDir -Force).FullName
$encoding=[Text.UTF8Encoding]::new($false)

# This script only writes offline test inputs. No provider catalogue or
# production URL is required to exercise the parser, importer or playback.
function Write-KankanFixture([string]$Name,[string]$Body) {
    [IO.File]::WriteAllText((Join-Path $target $Name),$Body,$encoding)
}
foreach($scope in 'hn','cn'){
    $count=if($scope -eq 'hn'){48}else{16}
    $list=[Text.StringBuilder]::new("#EXTM3U`n")
    foreach($i in 1..$count){
        [void]$list.AppendLine('#EXTINF:-1 group-title="测试",'+$scope+' 示例 '+$i)
        [void]$list.AppendLine("https://example.org/$scope/$i.m3u8")
    }
    Write-KankanFixture "$scope.m3u" $list.ToString()
}

$routes=foreach($spec in @(
    '41 mobile hnyd','41 telecom hndx','43 mobile hunyd','14 mobile shxyd',
    '61 mobile sxyd','13 mobile hebyd','42 mobile hbyd','32 mobile jsyd',
    '33 mobile zjyd','23 telecom hljdx','23 unicom hljlt','21 telecom lndx',
    '15 unicom nmglt','42 unicom hblt','11 mobile demo11','12 mobile demo12',
    '15 mobile demo15','21 mobile demo21','22 mobile demo22','23 mobile demo23',
    '31 mobile demo31','34 mobile demo34','35 mobile demo35','36 mobile demo36',
    '37 mobile demo37','44 mobile demo44','45 mobile demo45','46 mobile demo46',
    '50 mobile demo50','51 mobile demo51','52 mobile demo52','53 mobile demo53',
    '54 mobile demo54','62 mobile demo62'
)){
    $code,$isp,$route=$spec.Split(' ')
    [ordered]@{region=$code;carrier=$isp;id=$route;url="https://cdn.example.org/$route.m3u"}
}
# Reserved documentation networks, never contacted by the tests.
$pins=foreach($spec in 'lndx rtsp://192.0.2.21:554','nmglt http://198.51.100.15:80','hblt rtsp://203.0.113.42:554'){
    $key,$origin=$spec.Split(' ')
    Write-KankanFixture "sample-$key.m3u" ("#EXTM3U`n#EXTINF:-1,Sample`n$origin/fixture`n")
    [Convert]::ToHexString([Security.Cryptography.SHA256]::HashData($encoding.GetBytes("$key|$origin"))).ToLowerInvariant()
}
$manifest=[ordered]@{
    schema=1
    userAgent='ExamplePlayer/1.0.0'
    routes=$routes
    migu='https://cdn.example.org/migu.m3u'
    origins=$pins
    trimLabels=@('hunyd')
}
Write-KankanFixture 'regions.json' ($manifest|ConvertTo-Json -Depth 5 -Compress)

$xml=@'
<?xml version="1.0" encoding="UTF-8"?>
<tv>
  <channel id="one"><display-name>CCTV-1</display-name></channel>
  <channel id="local"><display-name>河南卫视</display-name></channel>
  <channel id="sport"><display-name>CCTV5+</display-name></channel>
  <programme channel="one" start="20261214120000 +0800" stop="20261214123000 +0800"><title>新闻30分</title></programme>
  <programme channel="one" start="20261214123000 +0800" stop="20261214130000 +0800"><title>今日说法</title></programme>
  <programme channel="local" start="20261214115500 +0800" stop="20261214122000 +0800"><title>快乐生活</title></programme>
  <programme channel="local" start="20261214122000 +0800" stop="20261214123000 +0800"><title>午间天气预报</title></programme>
  <programme channel="sport" start="20261214100000 +0800" stop="20261214140000 +0800"><title>英超集锦</title></programme>
</tv>
'@
$compressed=[IO.Compression.GZipStream]::new([IO.File]::Create((Join-Path $target 'test-epg.gz')),[IO.Compression.CompressionMode]::Compress)
try{
    $bytes=$encoding.GetBytes($xml)
    $compressed.Write($bytes,0,$bytes.Length)
}finally{$compressed.Dispose()}
$now=[DateTime]::UtcNow
$start=$now.AddMinutes(-30).ToString('yyyyMMddHHmmss',[Globalization.CultureInfo]::InvariantCulture)
$stop=$now.AddDays(1).ToString('yyyyMMddHHmmss',[Globalization.CultureInfo]::InvariantCulture)
Write-KankanFixture 'current-epg.xml' @"
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE tv SYSTEM "xmltv.dtd">
<tv><programme channel="CCTV10" start="$start +0000" stop="$stop +0000"><title>示例节目</title></programme></tv>
"@
