#Requires -Version 7.0
# Local, read-only preview. Run during a pause in imports.
[CmdletBinding()]
param(
    [string]$ProfilesFile,
    [string]$OutputName = 'leads-utf8.json'
)

$ErrorActionPreference = 'Stop'
if ($OutputName -notmatch '^[A-Za-z0-9_-]+\.json$') { throw 'Expected a JSON filename.' }
$directory = Join-Path $HOME 'workdone-preview'
$target = Join-Path $directory $OutputName
if (Test-Path -LiteralPath $target) { throw 'Choose a new output filename.' }
$profiles = ''
if ($ProfilesFile) {
    $file = (Resolve-Path -LiteralPath $ProfilesFile).ProviderPath
    $profiles = ' --profiles-file "' + $file + '"'
}

$utf8 = [Text.UTF8Encoding]::new($false, $true)
$originalEncoding = [Console]::OutputEncoding
$originalOptions = $env:JAVA_TOOL_OPTIONS
$pages = [Collections.Generic.List[string]]::new()
Push-Location (Join-Path $PSScriptRoot '..\backend')
try {
    # JavaExec stdout -> Gradle -> PowerShell must agree before the JSON reaches disk.
    $env:JAVA_TOOL_OPTIONS = "$originalOptions -Dstdout.encoding=UTF-8"
    [Console]::OutputEncoding = $utf8
    $offset = 0
    do {
        $arguments = "--limit 100 --offset $offset$profiles"
        $json = (& .\gradlew.bat -q --console=plain gmailLeadPreview "--args=$arguments" 2>$null) -join [Environment]::NewLine
        if ($LASTEXITCODE -ne 0) { throw 'Preview failed.' }
        try { $page = ConvertFrom-Json -InputObject $json }
        catch { throw 'Invalid preview JSON.' }
        if ($null -eq $page.groups -or $page.offset -ne $offset -or $json.Contains([char]0xfffd)) {
            throw 'Unexpected preview page or replacement character.'
        }
        $pages.Add($json)
        $offset = $page.nextOffset
        if ($null -ne $offset -and $offset -ne $page.offset + 100) { throw 'Unexpected next offset.' }
    } while ($null -ne $offset)
} finally {
    [Console]::OutputEncoding = $originalEncoding
    $env:JAVA_TOOL_OPTIONS = $originalOptions
    Pop-Location
}

[void][IO.Directory]::CreateDirectory($directory)
$bytes = $utf8.GetBytes('[' + ($pages -join ',') + ']')
$stream = [IO.File]::Open($target, [IO.FileMode]::CreateNew, [IO.FileAccess]::Write)
try { $stream.Write($bytes, 0, $bytes.Length) }
finally { $stream.Dispose() }
