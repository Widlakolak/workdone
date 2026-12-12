# 05D.4f.1 - przygotowanie niezależnej walidacji

Punktem odniesienia jest `f06d9f5` z PR #29. Zamrażam `structured-v8`,
`pl-en-v4`, [ranking 05D.4e R2](../MATCHING-QUALITY.md#korekta-rankingu-05d4e-r2),
progi, routing, preferencje, rewizje konfiguracji i oba profile. Kursy pozostają
wyłączone (`exchangeRates = NONE`). W tym etapie nie otwieram HOLDOUT
i nie uruchamiam pomiarów rzeczywistych.

## Dobór i kryteria ustalone przed wynikami

| Koszyk | Plan |
| --- | ---: |
| JAVA_BACKEND_FULL_STACK | 15 |
| AI_AUTOMATION_INTEGRATION | 10 |
| SUPPORT_QA_PROJECT_SUPPORT | 10 |
| FREELANCE | 10 |
| PROBLEMATIC | 5 |
| Razem | 50 |

Przed zbiorem zapisuję prywatnie źródła, daty, zapytania, filtry, kolejność
wyników i regułę przypisania do koszyka. Dla PROBLEMATIC uwzględniam np.
sprzeczny tryb pracy lub niejasne warunki stawki. Biorę kolejne oferty
z niezależnego wyszukiwania. Pomijam powtórki i niedostępne ogłoszenia,
zapisuję przyczynę i uzupełniam z kolejnych wyników tego samego koszyka.
Nie korzystam z ocen WorkDone, wpisów w kolejce ani historycznych decyzji.
Zamykam dobór przed etykietowaniem. Nie dobieram ofert po poznaniu etykiet.

- Pełny plan wymaga 50 niezależnych pozycji w podanych proporcjach,
  ręcznej weryfikacji każdej z nich i co najmniej 10 par ELIGIBLE + RELEVANT.
  Przy brakach podaję odchylenia i wyniki opisowe. Odbiór jakości pozostaje
  nierozstrzygnięty. Nie poprawiam etykiet pod cel.
- Warunkiem odbioru technicznego są zgodne sumy, identyczne ID i etykiety
  w parze profili, cztery poprawne raporty, zachowany podział starego zbioru,
  właściwe wersje i czasy oraz brak zmiany konfiguracji. Niezgodność
  unieważnia porównanie. Żaden wynik nie służy do dalszej kalibracji.
- Przyjmuję konserwatywne kryterium porównania v2 z v1 na nowej próbie.
  Recall routingu, recall sekcji R2 przy K=5 i precyzja rozstrzygniętych
  w tych sekcjach nie mogą spaść. Liczby błędnych twardych włączeń
  i wykluczeń nie mogą wzrosnąć. Podaję też ich mianowniki. Wymagam
  zera ręcznie INELIGIBLE w sekcjach top 5 v2. Pusty mianownik wymaganej
  miary pozostawia porównanie nierozstrzygnięte. Spadek lub naruszenie
  warunku zapisuję jako niezaliczony. Osobno stosuję te same kontrole
  do HOLDOUT w zakresie mierzalnych metryk, ujawniam każdą regresję.
  Brak pozytywów w HOLDOUT nie rozstrzyga recall. To porównanie profili
  na dwóch małych próbach, bez wniosków o rynku ani zgody na wdrożenie.

## Sesja lokalna

Używam PowerShell 7.5+ (daty JSON pozostają tekstem), JDK 21 i przygotowanej
lokalnie pamięci Gradle 9.4.1. Uruchamiam z katalogu repozytorium.
W prywatnym katalogu dostępnym tylko dla mnie trzymam również notatki,
pełne teksty, URL, pliki tymczasowe i raporty. Na Unix ustawiam `umask 077`
przed startem pwsh. Nie używam dowiązań, synchronizacji schowka ani transkrypcji.
Nie uruchamiam dwóch sesji na tym samym katalogu.

```powershell
$old = Join-Path $HOME 'private/05d3'
$new = Join-Path $HOME 'private/05d4f1'
New-Item -ItemType Directory -Path $new
```

W `$old` zostawiam oryginalne `observations-approved.json`,
`context-approved.json` i `context-enriched-approved.json`. Sprawdzam ich
sumy z historycznym zapisem. Nie eksportuję danych ponownie. W `$new`
tworzę `manifest.csv` w UTF-8 z nagłówkiem `id,category,title,url`.
ID jest unikalnym tekstem, category pochodzi z tabeli, pola zawierające
przecinki ujmuję w cudzysłów. Używam sprawdzonych bezpośrednich adresów
HTTP(S) bez parametrów śledzących. Zostawiam parametry identyfikujące ofertę.

```powershell
./infra/evaluation/Collect-Independent.ps1 -Directory $new
```

- Otwieram kolejno ogłoszenia. Z opcją `-NoBrowser` otwieram je sam.
  Enter zapisuje czas obserwacji UTC i rozpoczyna wprowadzanie danych,
  `s` zapisuje pominięcie, `q` przerywa. Wklejam ścieżkę do pliku UTF-8
  z pełnym opisem albo kopiuję cały opis i naciskam Enter. Sprawdzam,
  czy skopiowałem właściwą ofertę. Skrypt nie pobiera strony.
- Podaję ścieżkę do osobnego pliku JSON z potwierdzonymi metadanymi lub
  Enter przy braku danych. Przykład syntetyczny poniżej. Dostępne są też
  `rawSalary` (mapa tekstów), `publishedAt` (ISO 8601 ze strefą), `sourceDate`
  (tekst) i pola [SourceMetadata](../../backend/src/main/java/com/workdone/backend/common/model/SourceMetadata.java).
  Nie przeliczam dat względnych ani stawek. Brak danych zostawiam jako
  `null`. Wartości `false`, zero i pustą listę wpisuję tylko po potwierdzeniu.

```json
{
  "location": "Polska",
  "salary": null,
  "techStack": ["Java"],
  "sourceMetadata": {"workMode": "REMOTE", "technologyInferred": false}
}
```

- Po każdej decyzji aktualizuje się prywatny `session.json`. Wznawiam
  tą samą komendą. Mogę dopisać rezerwę do CSV. Nie zmieniam zapisanych
  wierszy. Sprawdzam zgodność źródeł i URL także z prywatnymi notatkami
  starej próby. Zanonimizowane obserwacje nie zawierają URL.

## Przegląd i zamrożenie

```powershell
$params = @{ Directory=$new; Previous=$old }
./infra/evaluation/Prepare-Independent.ps1 @params -Stage Draft
```

Manifest odrzuca powtórzenia ID i URL (pomija fragment i końcowy ukośnik).
Przed i po redakcji porównuję tytuł, opis i lokalizację z całą poprzednią
próbą i wewnątrz nowej. Skrypt normalizuje Unicode NFKC, wielkość liter
i odstępy. Zgodność trzech pól blokuje zapis. Wspólny tytuł albo opis
daje ostrzeżenie. Ręcznie sprawdzam podobne teksty, tłumaczenia, różnice
anonimizacji i ponowne publikacje. Odkładam także warianty tej samej oferty.
Dla wykrytych powtórek tworzę w nowym katalogu `duplicates.csv` z kolumnami
`id,reason` (ID manifestu i uzasadnienie). Jeśli szkic już powstał, przenoszę
trzy pliki robocze do prywatnego archiwum, uzupełniam sesję i powtarzam Draft.

1. W `review.txt` czytam pełne opisy i metadane. Sprawdzam liczebności
   i zgodność z manifestem. Numery `obs-NNNN` są przydzielane poza starą
   pulą. `inputs.sha256.json` wiąże sesję, manifest, ewentualne wykluczenia
   i trzy stare pliki z przeglądem.
2. W `observations-draft.json` wpisuję `language` PL lub EN, `completeness`
   COMPLETE lub PARTIAL, osobno `labels.eligibility` ELIGIBLE, INELIGIBLE
   lub REVIEW i `labels.usefulness` RELEVANT, IRRELEVANT lub REVIEW.
   Wybieram `labels.reason` z [Reason](../../backend/src/test/java/com/workdone/backend/joboffer/matching/OfflineMatchingCorpus.java).
   Stosuję [dotychczasowe zasady](../MATCHING-QUALITY.md#próba-i-etykiety)
   raz dla obu profili. Nie zmieniam kolejności, ID, koszyka, observedAt,
   INDEPENDENT ani pustych provenance, historicalQueryRefs i duplicateGroup.
3. Usuwam z każdego pola również zagnieżdżonego firmy, osoby, kontakty,
   URL, identyfikatory źródeł, konta i sekrety. Zachowuję warunki oferty.
   Filtr typowych adresów i identyfikatorów pomaga, lecz ręcznie sprawdzam
   cały plik. Obie flagi pozostawiam `false`. Po potwierdzeniu wykonuję

```powershell
./infra/evaluation/Prepare-Independent.ps1 @params -Stage Freeze -ApproveLabels -ApproveAnonymization -ConfirmIndependence
```

Freeze uruchamia wyłącznie walidator `validateIndependentInputs` z klasami
`OfflineRealInputs` (1-150 obserwacji, do 8 MiB na plik). Domyślnie używa
wrappera. Opcja `-UseLocalGradle` wybiera gradle z PATH. Po błędzie sprawdzam
szkic i prywatny katalog staging, który nie jest wejściem do pomiaru.
Po sukcesie zabezpieczam `frozen` przed zapisem i odkładam kopię `SHA256SUMS`
oddzielnie. Skrypt nie nadpisuje tego katalogu.

Kopie obu kontekstów różnią się od odpowiednich oryginałów tylko
`evaluatedAt`. Używam wspólnego czasu UTC zatwierdzenia po zebraniu ofert.
Nie cofam `observedAt`. Późniejszy czas może zmienić świeżość i priorytet,
staż trwających projektów lub zatrudnienia, dostępność po terminie i routing.
Porównuję profile w obrębie próby. Między próbami zmieniają się i czas,
i skład ofert.

## Cztery końcowe pomiary - dopiero po zamrożeniu

Na jednej czystej rewizji zapisuję SHA kodu, JDK i Gradle. Sprawdzam
sumy starych wejść i nowych plików z odłożonymi kopiami. Używam nowego
katalogu raportów. Poniższe polecenia wykonuję dopiero w etapie pomiarowym.

```powershell
$ErrorActionPreference = 'Stop'
$frozen = Join-Path $new 'frozen'
foreach ($line in Get-Content -LiteralPath "$frozen/SHA256SUMS") {
    $sum,$file = $line -split '  '
    if ((Get-FileHash -LiteralPath "$frozen/$file" -Algorithm SHA256).Hash -ne $sum) { throw $file }
}
$reports = (New-Item -ItemType Directory -Path "$new/reports").FullName
function Measure-Sample($folder,$subset,$suffix,$name) {
    $env:WORKDONE_MATCHING_SUBSET = $subset
    $env:WORKDONE_MATCHING_REAL_OBSERVATIONS = "$folder/observations-approved.json"
    $env:WORKDONE_MATCHING_CONTEXT = "$folder/context$suffix-approved.json"
    $env:WORKDONE_MATCHING_REAL_REPORT = "$reports/$name.json"
    if ($IsWindows) { & ./gradlew.bat --offline --no-daemon offlineRealMatchingEvaluation }
    else { bash ./gradlew --offline --no-daemon offlineRealMatchingEvaluation }
    if ($LASTEXITCODE -ne 0) { throw $name }
}
Push-Location backend
try {
    Measure-Sample $old HOLDOUT '' holdout-v1
    Measure-Sample $old HOLDOUT '-enriched' holdout-v2
    Measure-Sample $frozen ALL '' independent-v1
    Measure-Sample $frozen ALL '-enriched' independent-v2
} finally {
    Pop-Location
    Remove-Item Env:WORKDONE_MATCHING_SUBSET,Env:WORKDONE_MATCHING_REAL_OBSERVATIONS,Env:WORKDONE_MATCHING_CONTEXT,Env:WORKDONE_MATCHING_REAL_REPORT -ErrorAction SilentlyContinue
}
Get-FileHash "$reports/*.json" -Algorithm SHA256
```

Tworzę osobne tabele HOLDOUT (15 z dotychczasowych 50) i ALL (nowa próba).
W każdej podaję v1 i v2, liczebności koszyków, liczniki, mianowniki i odsetki.
Przy ALL biorę wszystkie wiersze niezależnie od technicznego `rows[].subset`.
Nie łączę prób ani nie otwieram ponownie CALIBRATION.

Stosuję [te same mianowniki](../MATCHING-QUALITY.md#interpretacja-i-podział-przed-kalibracją).
Pokazuję zastosowanie i brak profilu, pokrycie oceny i dowodów, błędne
włączenia i wykluczenia, REVIEW_REQUIRED, ręczny REVIEW i reportable.
Recall routingu i widoczności liczę względem wszystkich ELIGIBLE + RELEVANT.
Przy zerowym mianowniku zapisuję `0/0, null, nierozstrzygalny`, również
w HOLDOUT. Oddzielam ranking po routingu (5, 10, bez limitu) od szerszej
prezentacji globalnej, kategorii i sekcji R2 (3, 5, 10, 20). Podaję
precyzję rozstrzygniętych i jej granice, REVIEW + RELEVANT, INELIGIBLE,
pierwszą stratę i pominięcia przez limit. Nie sumuję strat z różnych widoków.
Recall dostawcy pozostaje UNMEASURED.

## Test bez ofert rzeczywistych

`pwsh -NoProfile -File infra/evaluation/Test-Independent.ps1 -UseLocalGradle`
używa tymczasowych danych, bez przeglądarki i bez scoringu. Syntetyczny
kontekst pochodzi z `OfflineRealMatchingEvaluationTest.contextFile`
z datą testową przesuniętą na 2024 rok. Bez opcji skrypt korzysta z wrappera.
