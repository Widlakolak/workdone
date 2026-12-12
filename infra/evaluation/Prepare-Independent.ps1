#requires -Version 7.5
param(
    [Parameter(Mandatory)][string]$Directory,
    [Parameter(Mandatory)][string]$Previous,
    [ValidateSet('Draft','Freeze')][string]$Stage = 'Draft',
    [switch]$ApproveLabels,
    [switch]$ApproveAnonymization,
    [switch]$ConfirmIndependence,
    [switch]$UseLocalGradle
)
. "$PSScriptRoot/Independent.ps1"

function Assert-Unique($Entries, $PreviousEntries) {
    $seen = @{}
    $descriptions = @{}
    $titles = @{}
    foreach ($entry in @($PreviousEntries) + @($Entries)) {
        $offer = $entry.offer
        $title = Get-Key $offer.title
        $description = Get-Key $offer['description']
        $location = Get-Key $offer['location']
        $key = ConvertTo-Json @($title,$description,$location) -Compress
        if ($seen.ContainsKey($key)) {
            throw "Duplikat $($entry.id) i $($seen[$key]). Sprawdź manifest: $($sourceIds[$entry.id])."
        }
        $seen[$key] = $entry.id
        if ($titles.ContainsKey($title)) {
            Write-Warning "Porównaj podobne oferty $($entry.id) i $($titles[$title])."
        }
        $titles[$title] = $entry.id
        if ($description -and $descriptions.ContainsKey($description)) {
            Write-Warning "Ten sam opis w $($entry.id) i $($descriptions[$description])."
        }
        $descriptions[$description] = $entry.id
    }
}

function New-ContextCopy([string]$Path, [string]$Time) {
    $original = Read-Data $Path
    if ($original.approvedContext -isnot [bool] -or $original.schema -cne 'real-matching-context-v1' -or $true -ne $original.approvedContext -or
        [DateTimeOffset]$original.evaluatedAt -gt [DateTimeOffset]$Time) { throw 'Sprawdź kontekst i czas.' }
    # Keep even decimal precision and date strings in nested configuration intact.
    $text = [IO.File]::ReadAllText($Path)
    $pattern = [regex]'("evaluatedAt"\s*:\s*")[^"]*"'
    if ($pattern.Matches($text).Count -ne 1) { throw 'Niejednoznaczny evaluatedAt.' }
    return $pattern.Replace($text, { param($m) $m.Groups[1].Value + $Time + '"' })
}

$dir = Get-PrivatePath $Directory
$destination = Get-PrivatePath "$dir/frozen"
if ([IO.Directory]::Exists($destination)) { throw 'Zbiór już zamrożony.' }
$old = Get-PrivatePath $Previous
if ($dir -eq $old) { throw 'Użyj osobnego katalogu.' }
$previousFile = Get-PrivatePath "$old/observations-approved.json"
$baseline = Read-Data $previousFile
if ($baseline.approvedLabels -isnot [bool] -or $baseline.approvedAnonymized -isnot [bool] -or
    $baseline.schema -cne $schema -or $true -ne $baseline.approvedLabels -or
    $true -ne $baseline.approvedAnonymized -or !$baseline.entries.Count) { throw 'Brak zatwierdzonej poprzedniej próby.' }
$rows = @(Read-Manifest "$dir/manifest.csv")
$session = @(Read-Session $dir $rows)
if ($session.Count -ne $rows.Count) { throw 'Dokończ sesję.' }
$captured = @($session | Where-Object { $null -ne $_.offer })
$duplicates = Get-PrivatePath "$dir/duplicates.csv"
if ([IO.File]::Exists($duplicates)) {
    foreach ($row in Import-Csv -LiteralPath $duplicates -Encoding utf8) {
        if (!$row.reason.Trim() -or $row.id -cnotin $captured.source.id) { throw 'Sprawdź duplicates.csv.' }
        $captured = @($captured | Where-Object { $_.source.id -cne $row.id })
    }
}
if (!$captured.Count -or $captured.Count -gt 150) { throw 'Poza zakresem OfflineRealInputs (1-150).' }
$used = @{}
foreach ($entry in $baseline.entries) { $used[$entry.id] = $true }
$next = 0
$sourceIds = @{}
$entries = @(foreach ($item in $captured) {
    do { $id = 'obs-{0:D4}' -f (++$next) } while ($used.ContainsKey($id))
    $sourceIds[$id] = $item.source.id
    [ordered]@{
        id=$id; language=$null; stratum=$item.source.category; completeness=$null
        acquisition='INDEPENDENT'; historicalQueryRefs=$null; duplicateGroup=$null
        labels=[ordered]@{ eligibility=$null; usefulness=$null; reason=$null }
        offer=$item.offer
    }
})
Assert-Unique $entries $baseline.entries
$draft = "$dir/observations-draft.json"
$contextNames = 'context-approved.json','context-enriched-approved.json'
$inputs = @("$dir/session.json","$dir/manifest.csv",$previousFile) + @($contextNames | ForEach-Object { "$old/$_" })
if ([IO.File]::Exists($duplicates)) { $inputs += $duplicates }
$hashes = @(foreach ($file in $inputs) { (Get-FileHash -LiteralPath (Get-PrivatePath $file) -Algorithm SHA256).Hash })
if ($Stage -eq 'Draft') {
    $review = for ($i=0; $i -lt $entries.Count; $i++) {
        $entry = $entries[$i]
        "ID w manifeście: $($captured[$i].source.id)"
        "===== $($entry.id) - $($entry.stratum) ====="
        $entry.offer.title
        $entry.offer.description
        $details = $entry.offer.Clone()
        $details.Remove('title')
        $details.Remove('description')
        ConvertTo-Json $details -Depth 100
        'Język / kompletność / dostępność / przydatność / powód / anonimizacja / duplikaty'
        ''
    }
    Write-Data $draft ([ordered]@{ schema=$schema; approvedLabels=$false; approvedAnonymized=$false; entries=$entries })
    Write-NewFile "$dir/review.txt" ($review -join [Environment]::NewLine)
    Write-Data "$dir/inputs.sha256.json" $hashes
    $entries | Group-Object -Property { $_.stratum } | Select-Object Name,Count
    return
}

if (!$ApproveLabels -or !$ApproveAnonymization -or !$ConfirmIndependence) { throw 'Brak jawnego zatwierdzenia.' }
if ((Read-Data "$dir/inputs.sha256.json") -join ',' -cne ($hashes -join ',')) { throw 'Zmienione wejście sesji.' }
$data = Read-Data $draft
if ($data.approvedLabels -isnot [bool] -or $data.approvedAnonymized -isnot [bool] -or
    $data.schema -cne $schema -or $data.entries.Count -ne $entries.Count -or
    $false -ne $data.approvedLabels -or $false -ne $data.approvedAnonymized) { throw 'Niepoprawny szkic.' }
$time = [DateTimeOffset]::UtcNow.ToString('o')
for ($i=0; $i -lt $entries.Count; $i++) {
    $e = $data.entries[$i]
    $o = $e.offer
    if ($e.id -cne $entries[$i].id -or $e.stratum -cne $entries[$i].stratum -or
        $e.acquisition -cne 'INDEPENDENT' -or $null -ne $e.historicalQueryRefs -or $null -ne $e.duplicateGroup -or
        $null -ne $o.provenance -or !$o.title.Trim() -or $o.title.Length -gt 500 -or
        !$o.description.Trim() -or $o.description.Length -gt 100000 -or
        $o.observedAt -cne $captured[$i].observedAt -or [DateTimeOffset]$o.observedAt -gt [DateTimeOffset]$time -or
        $e.language -cnotin 'PL','EN' -or $e.completeness -cnotin 'COMPLETE','PARTIAL' -or
        $e.labels.eligibility -cnotin 'ELIGIBLE','INELIGIBLE','REVIEW' -or
        $e.labels.usefulness -cnotin 'RELEVANT','IRRELEVANT','REVIEW' -or !$e.labels.reason) {
        throw "Sprawdź wpis $($entries[$i].id)."
    }
    if ((ConvertTo-Json $e -Depth 100) -match 'https?://|www\.|[\w.+-]+@[\w.-]+\.|"(boardKey|identityNamespace|statusId)"\s*:\s*(?!\s*null)') {
        throw "Sprawdź anonimizację $($e.id)."
    }
}
Assert-Unique $data.entries $baseline.entries
$data.approvedLabels = $true
$data.approvedAnonymized = $true
$files = [ordered]@{ 'observations-approved.json'=(ConvertTo-Json $data -Depth 100 -WarningAction Stop) }
foreach ($name in $contextNames) { $files[$name] = New-ContextCopy "$old/$name" $time }
$stageDir = "$dir/staging-$([guid]::NewGuid())"
[void][IO.Directory]::CreateDirectory($stageDir)
$checksums = foreach ($name in $files.Keys) {
    if ([Text.Encoding]::UTF8.GetByteCount($files[$name]) -gt 8MB) { throw 'Przekroczono limit 8 MiB.' }
    Write-NewFile "$stageDir/$name" $files[$name]
    "$((Get-FileHash -LiteralPath "$stageDir/$name" -Algorithm SHA256).Hash)  $name"
}
$savedDirectory = $env:WORKDONE_VALIDATION_DIRECTORY
Push-Location "$PSScriptRoot/../../backend"
try {
    $env:WORKDONE_VALIDATION_DIRECTORY = $stageDir
    $options = '--offline','--no-daemon','--no-configuration-cache','validateIndependentInputs'
    if ($UseLocalGradle) { gradle @options | Out-Host }
    elseif ($IsWindows) { & ./gradlew.bat @options | Out-Host }
    else { bash ./gradlew @options | Out-Host }
    if ($LASTEXITCODE -ne 0) { throw 'OfflineRealInputs odrzucił dane. Popraw szkic.' }
} finally {
    $env:WORKDONE_VALIDATION_DIRECTORY = $savedDirectory
    Pop-Location
}
Write-NewFile "$stageDir/SHA256SUMS" (($checksums -join "`n") + "`n")
[IO.Directory]::Move($stageDir, $destination)
$data.entries | Group-Object -Property { $_.stratum } | Select-Object Name,Count
Write-Host "ELIGIBLE + RELEVANT: $(@($data.entries | Where-Object {
    $_.labels.eligibility -eq 'ELIGIBLE' -and $_.labels.usefulness -eq 'RELEVANT'
}).Count)"
