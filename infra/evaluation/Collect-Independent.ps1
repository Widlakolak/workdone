#requires -Version 7.5
param(
    [Parameter(Mandatory)][string]$Directory,
    [switch]$NoBrowser
)
. "$PSScriptRoot/Independent.ps1"
$dir = Get-PrivatePath $Directory
if ([IO.Directory]::Exists("$dir/frozen")) { throw 'Zbiór już zamrożony.' }
$rows = @(Read-Manifest "$dir/manifest.csv")
$session = @(Read-Session $dir $rows)
foreach ($row in $rows) {
    if ($session | Where-Object { $_.source.id -eq $row.id }) { continue }
    Write-Host "$($row.id) - $($row.title)"
    if (!$NoBrowser) {
        $url = ([uri]$row.url).AbsoluteUri
        if ($IsWindows) { Start-Process -FilePath $url }
        elseif ($IsMacOS) { Start-Process -FilePath open -ArgumentList $url }
        else { Start-Process -FilePath xdg-open -ArgumentList $url }
    }
    $action = Read-Host 'Enter - zapisz, s - pomiń niedostępną, q - przerwij'
    if ($action -eq 'q') { break }
    $item = [ordered]@{ source=$row; observedAt=[DateTimeOffset]::UtcNow.ToString('o'); offer=$null }
    if ($action -eq '') {
        $file = Read-Host 'Plik UTF-8 z pełnym opisem (Enter - schowek)'
        $body = if ($file) { [IO.File]::ReadAllText((Get-PrivatePath $file)) } else { Get-Clipboard -Raw }
        if ([string]::IsNullOrWhiteSpace($body) -or $body.Length -gt 100000) { throw 'Sprawdź długość opisu.' }
        $offer = [ordered]@{
            title=$row.title; description=$body; location=$null; salary=$null; rawSalary=$null
            techStack=$null; publishedAt=$null; sourceDate=$null; observedAt=$item.observedAt
            provenance=$null; sourceMetadata=$null
        }
        $file = Read-Host 'Plik metadanych JSON (Enter - brak danych)'
        if ($file) {
            $metadata = Read-Data $file
            foreach ($key in $metadata.Keys) {
                if ($key -cnotin 'location','salary','rawSalary','techStack','publishedAt','sourceDate','sourceMetadata') {
                    throw 'Nieznane pole metadanych.'
                }
                $offer[$key] = $metadata[$key]
            }
        }
        $item.offer = $offer
    } elseif ($action -ne 's') { throw 'Nieznana akcja.' }
    $session += $item
    $path = Get-PrivatePath "$dir/session.json"
    $temp = "$path.$([guid]::NewGuid())"
    Write-Data $temp $session
    [IO.File]::Move($temp, $path, $true)
}
Write-Host "Obsłużono $($session.Count) z $($rows.Count)."
