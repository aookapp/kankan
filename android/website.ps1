# Validate the literal URL, without parsing away a port, escaped path or whitespace.
# This is a public link, never a credential or a source of playlist configuration.
function Assert-KankanPublicFamilyUrl([string]$PublicFamilyUrl) {
    if ([string]::IsNullOrEmpty($PublicFamilyUrl)) { return }
    $invalid = 'Expected a lowercase public HTTPS hostname and the exact /family/ path.'
    if ($PublicFamilyUrl -cnotmatch '\Ahttps://([a-z0-9.-]{3,253})/family/\z') { throw $invalid }
    $labels = $Matches[1].Split('.')
    $reserved = 'local','localhost','internal','lan','home','arpa','invalid','test','onion','example','corp','intranet','private','localdomain'
    if ($labels.Count -lt 2 -or $labels[-1] -cnotmatch '\A[a-z]{2,63}\z' -or $labels[-1] -cin $reserved) {
        throw $invalid
    }
    foreach ($label in $labels) {
        if ($label -cnotmatch '\A[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\z') { throw $invalid }
    }
}

function Set-KankanFamilyPage([xml]$Document, [string]$PublicFamilyUrl) {
    Assert-KankanPublicFamilyUrl $PublicFamilyUrl
    $ns = 'http://schemas.android.com/apk/res/android'
    $key = 'app.kankantv.player.PUBLIC_FAMILY_PAGE'
    $application = $Document.manifest.application
    foreach ($node in $Document.SelectNodes('//meta-data')) {
        if ($node.GetAttribute('name',$ns) -ceq $key) { throw 'Family page must not be embedded in source.' }
    }
    if (!$PublicFamilyUrl) { return }
    $meta = $Document.CreateElement('meta-data')
    [void]$meta.SetAttribute('name',$ns,$key)
    [void]$meta.SetAttribute('value',$ns,$PublicFamilyUrl)
    [void]$application.AppendChild($meta)
}

# Check the packaged manifest after Gradle merging. An offline signer may inspect
# a configured artifact without having to supply the publisher's configuration.
function Assert-KankanFamilyPageDump([string]$XmlTree, [string]$PublicFamilyUrl = '') {
    $nodes = @($XmlTree -csplit '(?m)(?=^ +E: )' -cmatch '^ +E: meta-data ' -cmatch ':name\(\w+\)="app\.kankantv\.player\.PUBLIC_FAMILY_PAGE"')
    if (!$nodes.Count) {
        if ($PublicFamilyUrl) { throw 'Expected family page missing from the APK.' }
        return
    }
    if ($nodes.Count -ne 1 -or $XmlTree -cnotmatch '(?m)^( +)E: application ' -or
        !$nodes[0].StartsWith($Matches[1] + '    E: meta-data ',[StringComparison]::Ordinal) -or
        $nodes[0] -cnotmatch ':value\(\w+\)="([^"]+)"') {
        throw 'Expected one literal family page in the APK.'
    }
    $actual = $Matches[1]
    Assert-KankanPublicFamilyUrl $actual
    if ($PSBoundParameters.ContainsKey('PublicFamilyUrl') -and $actual -cne $PublicFamilyUrl) {
        throw 'APK family page does not match build configuration.'
    }
}
