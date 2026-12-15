. "$PSScriptRoot/website.ps1"

# Keep the same five component names and enabled states across updates. The first
# slot is always the installed default, even when its artwork is the orange wink.
function Write-KankanBrandManifest([string]$Source,[string]$Destination,[bool]$WithChannels,[string]$PublicFamilyUrl = '') {
    $document = [xml](Get-Content -LiteralPath $Source -Raw)
    Set-KankanFamilyPage $document $PublicFamilyUrl
    $ns = 'http://schemas.android.com/apk/res/android'
    $application = $document.manifest.application
    if ($WithChannels) {
        $aliases = @($application.'activity-alias')
        $primary = $aliases | Where-Object { $_.GetAttribute('name',$ns) -ceq 'app.kankantv.player.LaunchSun' }
        $other = $aliases | Where-Object { $_.GetAttribute('name',$ns) -ceq 'app.kankantv.player.LaunchWink' }
        foreach ($attr in 'icon','roundIcon','banner') {
            $yellow = $primary.GetAttribute($attr,$ns)
            $orange = $other.GetAttribute($attr,$ns)
            [void]$primary.SetAttribute($attr,$ns,$orange)
            [void]$other.SetAttribute($attr,$ns,$yellow)
            [void]$application.SetAttribute($attr,$ns,$orange)
        }
        foreach ($entry in @($application) + $aliases) {
            [void]$entry.SetAttribute('label',$ns,'看看电视')
        }
    }
    $document.Save($Destination)
    return $application.GetAttribute('label',$ns)
}

# Render the launcher and TV banner from the very same flat VectorDrawable.
function Export-KankanArtwork {
    param([Parameter(Mandatory)][string]$OutputPath, [string]$Label = '', [int]$Size = 192,
          [ValidateSet('','_wink','_retro','_night','_mint')][string]$Variant = '')

    Add-Type -AssemblyName PresentationCore,WindowsBase
    $ns = 'http://schemas.android.com/apk/res/android'
    $mark = ([xml](Get-Content "$PSScriptRoot/res/drawable/kk_brand_mark$Variant.xml" -Raw)).vector
    $background = ([xml](Get-Content "$PSScriptRoot/res/drawable/kk_brand_background$Variant.xml" -Raw)).shape.solid
    $yellow = [Windows.Media.BrushConverter]::new().ConvertFromInvariantString($background.GetAttribute('color',$ns))
    $width = if ($Label) { 320 } else { $Size }
    $height = if ($Label) { 180 } else { $Size }
    $visual = [Windows.Media.DrawingVisual]::new()
    $drawing = $visual.RenderOpen()
    try {
        $radius = if ($Label) { 0.0 } else { $Size * .23 }
        $drawing.DrawRoundedRectangle($yellow, $null, [Windows.Rect]::new(0,0,$width,$height), $radius, $radius)
        $markSize = if ($Label) { 116.0 } else { [double]$Size }
        $scale = $markSize / [double]$mark.GetAttribute('viewportWidth',$ns)
        $offset = if ($Label) { 6.0 } else { 0.0 }
        $drawing.PushTransform([Windows.Media.TranslateTransform]::new($offset,($height-$markSize)/2))
        $drawing.PushTransform([Windows.Media.ScaleTransform]::new($scale,$scale))
        $ink = $null
        foreach ($path in $mark.path) {
            $brush = [Windows.Media.BrushConverter]::new().ConvertFromInvariantString($path.GetAttribute('fillColor',$ns))
            if ($Variant -eq '_night' -and $path.GetAttribute('fillColor',$ns) -eq '#6451FE') {
                $brush=[Windows.Media.LinearGradientBrush]::new([Windows.Media.ColorConverter]::ConvertFromString('#4575FF'),
                    [Windows.Media.ColorConverter]::ConvertFromString('#7B38FF'),90.0)
            }
            if (!$ink) { $ink = if ($Variant -eq '_night') { [Windows.Media.Brushes]::White } else { $brush } }
            $geometry = [Windows.Media.Geometry]::Parse($path.GetAttribute('pathData',$ns))
            $drawing.DrawGeometry($brush,$null,$geometry)
        }
        $drawing.Pop()
        $drawing.Pop()
        if ($Label) {
            $type = [Windows.Media.Typeface]::new([Windows.Media.FontFamily]::new('Microsoft YaHei'),
                [Windows.FontStyles]::Normal,[Windows.FontWeights]::Bold,[Windows.FontStretches]::Normal)
            $caption = [Windows.Media.FormattedText]::new($Label,[Globalization.CultureInfo]::GetCultureInfo('zh-CN'),
                [Windows.FlowDirection]::LeftToRight,$type,41.0,$ink,1.0)
            $drawing.DrawText($caption,[Windows.Point]::new(207-$caption.Width/2,89-$caption.Height/2))
        }
    } finally { $drawing.Close() }

    $bitmap = [Windows.Media.Imaging.RenderTargetBitmap]::new($width,$height,96,96,[Windows.Media.PixelFormats]::Pbgra32)
    $bitmap.Render($visual)
    $png = [Windows.Media.Imaging.PngBitmapEncoder]::new()
    $png.Frames.Add([Windows.Media.Imaging.BitmapFrame]::Create($bitmap))
    $stream = [IO.File]::Create($OutputPath)
    try { $png.Save($stream) } finally { $stream.Dispose() }
}

function New-KankanBanner([string]$OutputPath,[string]$Label) {
    foreach($variant in @('','_wink','_retro','_night','_mint')){
        $path = Join-Path (Split-Path -Parent $OutputPath) ("tv_banner"+$variant+".png")
        Export-KankanArtwork -OutputPath $path -Label $Label -Variant $variant
    }
}
