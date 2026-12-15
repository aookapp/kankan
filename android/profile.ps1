# Prepare a new, allow-listed asset directory for this invocation only.
function Export-KankanProfile([string]$Directory, [string]$Assets, [switch]$AutoRegion) {
    $settings = @{}
    $source = Join-Path $Directory 'android.json'
    if (Test-Path -LiteralPath $source -PathType Leaf) {
        try { $settings = Get-Content -LiteralPath $source -Raw | ConvertFrom-Json -AsHashtable }
        catch { throw 'Invalid android.json. Use a JSON object without comments.' }
        if ($settings -isnot [Collections.IDictionary]) { throw 'Expected an android.json object.' }
    }
    $clean = [ordered]@{}
    if ($settings.Contains('projectRepository')) {
        $project=$settings['projectRepository']
        if ($project -isnot [string] -or $project -cnotmatch '\A[a-zA-Z0-9](?:[a-zA-Z0-9-]{0,37}[a-zA-Z0-9])?/[a-zA-Z0-9._-]{1,100}\z' -or
            $project -match '/\.{1,2}$|\.git$|^[^/]*--') {
            throw 'projectRepository requires a public GitHub owner/repository name.'
        }
        $clean['projectRepository']=$project
    }
    # Every remote feature is opt-in. The update origin never inherits another base.
    $originPattern = '\Ahttps://(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.)+[a-z][a-z0-9-]{0,61}[a-z0-9](?::[1-9][0-9]{0,4})?/?\z'
    foreach ($key in @('subscriptionBase','serviceBase','updateBase')) {
        if (!$settings.Contains($key)) { continue }
        $url = $settings[$key]
        if ($url -is [string] -and !$url.Length) { continue }
        if ($url -isnot [string] -or $url -cnotmatch $originPattern -or
            ![Uri]::IsWellFormedUriString($url,[UriKind]::Absolute) -or ([uri]$url).HostNameType -ne 'Dns' -or
            ([uri]$url).Host.Length -gt 253 -or ([uri]$url).Host -match '\.(?:local|localhost|internal|lan|home|home\.arpa|invalid|test|onion)$') {
            throw "$key requires a public HTTPS origin. Do not put paths, passwords or tokens in the APK."
        }
        $clean[$key] = $url.TrimEnd('/')
    }
    if ($clean['serviceBase']) {
        $location = $settings['serviceLocation']
        if ($location -isnot [string] -or $location -cnotmatch '^[\p{L}\p{M} ·()-]{2,40}$') {
            throw 'Set serviceLocation to the actual service location shown in consent dialogs.'
        }
        $clean['serviceLocation'] = $location
    }
    if ($settings.Contains('regionalQuality')) {
        if ($settings['regionalQuality'] -isnot [bool]) { throw 'regionalQuality must be a boolean.' }
        if ($settings['regionalQuality']) {
            if (!$clean['serviceBase']) { throw 'regionalQuality requires a configured service.' }
            $clean['regionalQuality'] = $true
        }
    }
    if ($settings.Contains('regionalDirectory') -and $settings['regionalDirectory'] -isnot [bool]) {
        throw 'regionalDirectory must be a boolean.'
    }
    if ($settings['regionalDirectory']) {
        if (!$clean['subscriptionBase']) { throw 'regionalDirectory requires subscriptionBase.' }
        $clean['regionalDirectory'] = $true
        if ($settings.Contains('minRoutes')) {
            $minimum = $settings['minRoutes']
            if ($minimum -isnot [long] -and $minimum -isnot [int] -or $minimum -lt 1 -or $minimum -gt 102) {
                throw 'minRoutes must be an integer between 1 and 102.'
            }
            $clean['minRoutes'] = $minimum
        }
        if ($settings.Contains('regionHosts')) {
            $hosts = $settings['regionHosts']
            if ($hosts -isnot [array] -or $hosts.Count -gt 32) { throw 'Expected up to 32 regionHosts.' }
            foreach ($item in $hosts) {
                if ($item -isnot [string] -or $item -cnotmatch '^[a-z0-9-]+(\.[a-z0-9-]+)*\.[a-z]{2,63}$' -or
                    [Uri]::CheckHostName($item) -ne 'Dns') { throw 'Expected bare DNS names for regionHosts.' }
            }
            $clean['regionHosts'] = @($hosts | Sort-Object -Unique)
        }
    }
    if ($settings.Contains('officialBlocklist') -and $settings['officialBlocklist'] -isnot [bool]) {
        throw 'officialBlocklist must be a boolean.'
    }
    if ($settings['officialBlocklist']) {
        $policy = Join-Path $Directory 'blocklist.json'
        if (!(Test-Path -LiteralPath $policy -PathType Leaf) -or (Get-Item -LiteralPath $policy).Length -gt 64KB) {
            throw 'Provide a compiled blocklist.json up to 64 KiB.'
        }
        try { $data = Get-Content -LiteralPath $policy -Raw | ConvertFrom-Json -AsHashtable }
        catch { throw 'Invalid blocklist.json.' }
        if ($data -isnot [Collections.IDictionary] -or $data.Count -ne 6 -or
            $data.schema -isnot [long] -or $data.schema -ne 1 -or $data.revision -isnot [long] -or
            $data.revision -lt 1 -or $data.revision -gt 9007199254740991) {
            throw 'Expected a versioned blocklist.json.'
        }
        $total = 0
        foreach ($kind in 'hosts','suffixes','prefixes','streams') {
            $rules = $data[$kind]
            if ($rules -isnot [array] -or $rules.Count -gt 512 -or
                @($rules | Where-Object { $_ -isnot [string] -or $_ -cnotmatch '\A[a-f0-9]{64}\z' }).Count -or
                @($rules | Sort-Object -Unique).Count -ne $rules.Count) {
                throw 'Only unique SHA-256 entries are permitted in blocklist.json.'
            }
            $total += $rules.Count
        }
        if ($total -gt 512) { throw 'Too many rules.' }
        $clean['officialBlocklist'] = $true
        Copy-Item -LiteralPath $policy -Destination $Assets
    }
    $lists = @()
    foreach ($name in @('cn.m3u','hn.m3u')) {
        $file = Join-Path $Directory $name
        if (!(Test-Path -LiteralPath $file -PathType Leaf)) { continue }
        if ((Get-Item -LiteralPath $file).Length -gt 1MB -or
            !(Select-String -LiteralPath $file -Pattern '^#EXTINF:' -Quiet)) { throw "Invalid $name" }
        Copy-Item -LiteralPath $file -Destination $Assets
        $lists += [IO.Path]::GetFileNameWithoutExtension($name)
    }
    if (!$lists.Count -and !$clean['subscriptionBase'] -and !$clean['updateBase']) {
        throw 'Provide a local playlist, subscriptionBase or updateBase.'
    }
    if ($settings.Contains('playlists')) {
        $active = $settings['playlists']
        if ($active -isnot [array] -or !$active.Count -or @($active | Where-Object { $_ -cnotin 'cn','hn' }).Count) {
            throw 'playlists in android.json must select cn, hn, or both.'
        }
        if (!$clean['subscriptionBase'] -and @($active | Where-Object { $_ -notin $lists }).Count) {
            throw 'An offline build requires a local file for each selected playlist.'
        }
        if (@($lists | Where-Object { $_ -notin $active }).Count) {
            throw 'Keep only selected M3U files in the build profile directory.'
        }
        $lists = $active
    } elseif (!$lists.Count -and $clean['subscriptionBase']) { $lists = @('cn','hn') }
    $clean['playlists'] = @($lists | Sort-Object -Unique)
    if ($AutoRegion -and $clean['regionalDirectory'] -and $clean['serviceBase'] -and $lists -contains 'cn') {
        $clean['autoRegion'] = $true
    }
    if ($settings.Contains('onlineGuide') -and $settings['onlineGuide'] -isnot [bool]) {
        throw 'onlineGuide must be a boolean.'
    }
    $guide = Join-Path $Directory 'epg.xml'
    if (Test-Path -LiteralPath $guide -PathType Leaf) {
        $size = (Get-Item -LiteralPath $guide).Length
        if ($size -le 0 -or $size -gt 8MB) { throw 'Provide an XMLTV file up to 8 MiB.' }
        Copy-Item -LiteralPath $guide -Destination $Assets
        $clean['bundledGuide'] = $true
    }
    $clean['onlineGuide'] = [bool]$clean['subscriptionBase'] -and $settings['onlineGuide'] -ne $false
    $clean | ConvertTo-Json -Compress | Set-Content -LiteralPath "$Assets/android.json" -Encoding utf8NoBOM
}

function Assert-KankanAssets([string]$Assets, [string]$ApkPath) {
    $expected = @{}
    foreach ($file in Get-ChildItem -LiteralPath $Assets -File) {
        $expected['assets/' + $file.Name] = (Get-FileHash -LiteralPath $file.FullName).Hash
    }
    $zip = [IO.Compression.ZipFile]::OpenRead($ApkPath)
    try {
        foreach ($entry in $zip.Entries) {
            $path = $entry.FullName
            if (!$path.StartsWith('assets/') -or $path -in 'assets/dexopt/baseline.prof','assets/dexopt/baseline.profm') {
                continue
            }
            if (!$expected.ContainsKey($path)) { throw 'Unexpected asset in the packaged APK.' }
            $stream = $entry.Open()
            try { $hash = (Get-FileHash -InputStream $stream -Algorithm SHA256).Hash }
            finally { $stream.Dispose() }
            if ($hash -ne $expected[$path]) { throw 'Packaged asset differs from the selected profile.' }
            $expected.Remove($path)
        }
        if ($expected.Count) { throw 'Incomplete APK assets.' }
    } finally { $zip.Dispose() }
}
