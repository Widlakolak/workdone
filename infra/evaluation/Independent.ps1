#requires -Version 7.5
$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest
$schema = 'real-matching-observations-v1'
$categories = 'JAVA_BACKEND_FULL_STACK','AI_AUTOMATION_INTEGRATION','SUPPORT_QA_PROJECT_SUPPORT','FREELANCE','PROBLEMATIC','OTHER'

function Get-PrivatePath([string]$Path) {
    $full = $ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($Path)
    $repo = [IO.Path]::GetFullPath("$PSScriptRoot/../..")
    $node = $full
    while ($node) {
        if ($node -eq $repo) { throw 'Wybierz katalog poza repozytorium.' }
        if ([IO.FileInfo]::new($node).LinkTarget -or [IO.DirectoryInfo]::new($node).LinkTarget) {
            throw 'Użyj ścieżki bez dowiązań.'
        }
        $node = [IO.Path]::GetDirectoryName($node)
    }
    return $full
}

function Read-Data([string]$Path) {
    $text = [IO.File]::ReadAllText((Get-PrivatePath $Path))
    if (!(Test-Json -Json $text)) { throw 'Niepoprawny JSON.' }
    return ConvertFrom-Json -InputObject $text -AsHashtable -DateKind String -NoEnumerate
}

function Write-NewFile([string]$Path, [string]$Text) {
    $full = Get-PrivatePath $Path
    $temp = "$full.$([guid]::NewGuid()).tmp"
    try {
        [IO.File]::WriteAllText($temp, $Text)
        [IO.File]::Move($temp, $full)
    } finally { [IO.File]::Delete($temp) }
}

function Write-Data([string]$Path, $Value) {
    Write-NewFile $Path (ConvertTo-Json -InputObject $Value -Depth 100 -WarningAction Stop)
}

function Get-Key([string]$Text) {
    return ($Text.Normalize([Text.NormalizationForm]::FormKC).Trim().ToLowerInvariant() -replace '\s+', ' ')
}

function Read-Manifest([string]$Path) {
    $rows = @(Import-Csv -LiteralPath (Get-PrivatePath $Path) -Encoding utf8)
    if (!$rows.Count) { throw 'Pusty manifest.' }
    $ids = @{}
    $urls = [Collections.Generic.HashSet[string]]::new()
    foreach ($row in $rows) {
        $url = $row.url -as [uri]
        if (!$row.id.Trim() -or !$row.title.Trim() -or $row.category -cnotin $categories -or
            !$url -or !$url.IsAbsoluteUri -or $url.Scheme -notin 'http','https' -or $url.UserInfo) {
            throw 'Sprawdź id, category, title i url w CSV.'
        }
        $key = $url.GetLeftPart([UriPartial]::Path).TrimEnd('/') + $url.Query
        if ($ids.ContainsKey($row.id.Trim()) -or !$urls.Add($key)) { throw 'Powtórzone ID lub URL.' }
        $ids[$row.id.Trim()] = $true
        [ordered]@{ id=$row.id.Trim(); category=$row.category; title=$row.title; url=$row.url }
    }
}

function Read-Session([string]$Directory, $Rows) {
    $path = "$Directory/session.json"
    if (![IO.File]::Exists($path)) { return }
    $data = Read-Data $path
    foreach ($item in $data) {
        $match = @($Rows | Where-Object { $_.id -ceq $item.source.id })
        if ($match.Count -ne 1 -or (ConvertTo-Json $match[0]) -cne (ConvertTo-Json $item.source)) {
            throw 'Zmieniono lub usunięto zapisany wiersz manifestu.'
        }
        $item
    }
}
