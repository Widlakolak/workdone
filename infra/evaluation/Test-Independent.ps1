#requires -Version 7.5
param([switch]$UseLocalGradle)
. "$PSScriptRoot/Independent.ps1"
function Assert-True($Result) { if (!$Result) { throw 'Błąd testu' } }
function Assert-Rejected([scriptblock]$Command, [string]$Pattern) {
    try { & $Command | Out-Null } catch {
        if ($_.Exception.Message -notmatch $Pattern) { throw }
        return
    }
    throw "Nie odrzucono: $Pattern"
}
function Read-Host($Prompt) { return $answers.Dequeue() }
$opened = [Collections.Generic.List[string]]::new()
function Start-Process($FilePath,$ArgumentList) {
    if ($ArgumentList) { $opened.Add($ArgumentList) } else { $opened.Add($FilePath) }
}

$dir = [IO.Directory]::CreateTempSubdirectory().FullName
try {
    $old = [IO.Directory]::CreateDirectory("$dir/previous").FullName
    $prepare = "$PSScriptRoot/Prepare-Independent.ps1"
    $collect = "$PSScriptRoot/Collect-Independent.ps1"
    $paths = @{ Directory=$dir; Previous=$old; UseLocalGradle=$UseLocalGradle }
    $approve = @{ Stage='Freeze'; ApproveLabels=$true; ApproveAnonymization=$true; ConfirmIndependence=$true }
    Assert-Rejected { Get-PrivatePath "$PSScriptRoot/test" } 'repozytorium'
    $csv = @'
id,category,title,url
a-92,FREELANCE,Test A,https://example.invalid/a
skip,PROBLEMATIC,Test B,https://example.invalid/b
x,JAVA_BACKEND_FULL_STACK,Test C,https://example.invalid/c
'@
    Write-NewFile "$dir/manifest.csv" $csv
    Write-NewFile "$dir/bad.csv" ($csv.Replace('/b','/a#x'))
    Assert-Rejected { Read-Manifest "$dir/bad.csv" } 'Powtórzone'
    Write-NewFile "$dir/body" "Opis`npełny"
    Write-Data "$dir/meta" @{ sourceMetadata=@{ technologyInferred=$false }; techStack=@('Java') }
    $answers = [Collections.Generic.Queue[string]]::new()
    foreach ($answer in '',"$dir/body","$dir/meta",'q') { $answers.Enqueue($answer) }
    & $collect -Directory $dir
    Assert-True (($opened -join ',') -ceq 'https://example.invalid/a,https://example.invalid/b')
    Assert-True ((Read-Data "$dir/session.json").Count -eq 1)
    Write-NewFile "$dir/other" "Inny opis"
    foreach ($answer in 's','',"$dir/other",'') { $answers.Enqueue($answer) }
    & $collect -Directory $dir -NoBrowser
    Assert-True ($opened.Count -eq 2)
    $session = Read-Data "$dir/session.json"
    Assert-True ($session.Count -eq 3 -and $null -eq $session[1].offer)
    $base = @{ schema=$schema; approvedLabels=$true; approvedAnonymized=$true
        entries=@(@{ id='obs-0001'; offer=@{ title='TEST   a'; description='opis pełny'; location=$null } }) }
    Write-Data "$old/observations-approved.json" $base
    $context = [IO.File]::ReadAllText("$PSScriptRoot/synthetic-context.json")
    Write-NewFile "$old/context-approved.json" $context
    Write-NewFile "$old/context-enriched-approved.json" ($context.Replace('Private Test Organization','Test B'))
    Assert-Rejected { & $prepare @paths } 'Duplikat'
    Write-NewFile "$dir/duplicates.csv" "id,reason`na-92,obs-0001"
    & $prepare @paths
    Assert-True ((Read-Data "$dir/observations-draft.json").entries.Count -eq 1)
    foreach ($file in 'duplicates.csv','observations-draft.json','review.txt','inputs.sha256.json') {
        [IO.File]::Move("$dir/$file","$dir/$file.bak")
    }
    $base.entries[0].offer.title = 'Archiwum'
    $base.entries[0].offer.description = $null
    [IO.File]::WriteAllText("$old/observations-approved.json", (ConvertTo-Json $base -Depth 10))
    & $prepare @paths
    $draft = "$dir/observations-draft.json"
    $data = Read-Data $draft
    Assert-True (!$data.approvedLabels -and !$data.approvedAnonymized -and $data.entries.Count -eq 2)
    Assert-True ($data.entries[0].id -eq 'obs-0002' -and $null -eq $data.entries[1].offer.techStack)
    Assert-True ($data.entries[0].offer.sourceMetadata.technologyInferred -is [bool])
    Assert-True (![IO.File]::ReadAllText($draft).Contains('example.invalid'))
    Assert-Rejected { & $prepare @paths -Stage Freeze } 'zatwierdzenia'
    Assert-Rejected { & $prepare @paths @approve } 'Sprawdź wpis'
    foreach ($entry in $data.entries) {
        $entry.language='PL'
        $entry.completeness='PARTIAL'
        $entry.labels=@{ eligibility='REVIEW'; usefulness='RELEVANT'; reason='MISSING_DETAILS' }
    }
    function Save-Draft { [IO.File]::WriteAllText($draft, (ConvertTo-Json $data -Depth 100)) }
    $data.entries[0].offer.observedAt='2000-01-01T00:00:00Z'
    Save-Draft
    Assert-Rejected { & $prepare @paths @approve } 'Sprawdź wpis'
    $data.entries[0].offer.observedAt=$session[0].observedAt
    $data.entries[1].offer.description=$data.entries[0].offer.description
    $data.entries[1].offer.title='Test A'
    Save-Draft
    Assert-Rejected { & $prepare @paths @approve } 'Duplikat'
    $data.entries[1].offer.description='Inny opis'
    $data.entries[1].offer.title='www.example.invalid'
    Save-Draft
    Assert-Rejected { & $prepare @paths @approve } 'anonimizację'
    $data.entries[1].offer.title='Test C'
    Save-Draft
    [IO.File]::AppendAllText("$old/context-approved.json"," ")
    Assert-Rejected { & $prepare @paths @approve } 'Zmienione wejście'
    [IO.File]::WriteAllText("$old/context-approved.json",$context)
    & $prepare @paths @approve
    Assert-Rejected { & $prepare @paths @approve } 'zamrożony'
    $frozen = Read-Data "$dir/frozen/observations-approved.json"
    Assert-True ($frozen.approvedLabels -and $frozen.approvedAnonymized)
    Assert-True ($frozen.entries[0].offer.observedAt -ceq $session[0].observedAt)
    $time = (Read-Data "$dir/frozen/context-approved.json").evaluatedAt
    foreach ($name in 'context-approved.json','context-enriched-approved.json') {
        $expected = [IO.File]::ReadAllText("$old/$name").Replace('"evaluatedAt":"2024-12-01T12:00:00Z"',('"evaluatedAt":"' + $time + '"'))
        $actual = [IO.File]::ReadAllText("$dir/frozen/$name")
        Assert-True ($actual -ceq $expected)
    }
    foreach ($line in [IO.File]::ReadAllLines("$dir/frozen/SHA256SUMS")) {
        $sum,$file = $line -split '  '
        Assert-True ($sum -eq (Get-FileHash "$dir/frozen/$file").Hash)
    }
    Write-Host 'OK'
} finally { [IO.Directory]::Delete($dir,$true) }
