# Schemat i migracja V8

Flyway stosuje V8 podczas startu backendu. Migracja tworzy puste tabele w
jednej transakcji. V1–V7, identyfikatory ofert, wektory, wyniki, statusy i cache
pozostają w dotychczasowym schemacie. Nowe klucze obce wymagają krótkiej
blokady `job_offers`. Jeśli migracja nie uzyska blokady w ciągu 5 s, Flyway
zgłosi błąd, a PostgreSQL wycofa DDL. Uruchom migrację z jednym backendem po
zakończeniu zapisów. Koszt zależy od obciążenia bazy. V8 nie przelicza danych.
Brak historii Flyway w niepustym schemacie wymaga osobnego sprawdzenia kopii.

## Tabele i klucze

| Tabela | Dane i powiązania |
| --- | --- |
| `offer_lifecycle` | Jedna projekcja na `job_offers.id`. Przechowuje stan przetwarzania, pasmo, decyzję, stan powiadomienia i źródłowy status. Potwierdzona dostawa wymaga czasu dostawy. |
| `candidate_profile_version` | Dodatni numer wersji oraz obiekt JSONB na ustrukturyzowane fakty. Dane wejściowe w późniejszym etapie mają pomijać surowe dokumenty i ich pełny tekst. |
| `search_profile`, `search_profile_revision` | Stabilny UUID i unikalny klucz profilu. Dodatni numer rewizji jest unikalny w profilu. Ustawienia są obiektem JSONB w rewizji. |
| `configuration_revision`, `active_configuration` | Ustawienia według dodatniego numeru rewizji. Opcjonalny pojedynczy wiersz wskazuje istniejącą rewizję. Brak wiersza oznacza brak aktywacji. |
| `offer_assessment` | Osobny identyfikator oceny, FK do oferty i konkretnej rewizji profilu wyszukiwania. Opcjonalne FK do wersji kandydata i konfiguracji. Każdy zapis zawiera wersję algorytmu, czas, źródło (`AUTOMATED` lub `MANUAL`), pasmo, Match, Priority i obiekt JSONB z uzasadnieniem. |

Rewizje i oceny są dopisywane. Triggery blokują `UPDATE`, `DELETE` i
`TRUNCATE` na tych tabelach oraz na tożsamości profilu wyszukiwania.
Ręczne przeliczenie dopisze kolejną ocenę także dla tego samego zestawu
rewizji. Match i Priority przyjmują skończone wartości od 0 do 100 albo SQL
`NULL` dla wyniku nieznanego. Czas zdarzeń to `timestamptz`. Baza wymusza
istnienie powiązanych rewizji. Przydział numerów i aktywacja należą do
późniejszego kodu zapisującego. Indeks historii zaczyna się od ID oferty
i rewizji profilu.

## Granica ze starszym kodem

`job_offers.status` jest jedynym aktywnym źródłem statusu w 03A. Żaden
serwis ani harmonogram nie czyta i nie zapisuje nowych tabel. 03B ma w oknie
przełączenia zatrzymać starsze zapisy, zmapować bieżące wiersze z `job_offers`,
porównać liczbę i identyfikatory wierszy, a następnie przełączyć odczyty i
zapisy. Dane pochodzą ze stanu na dzień przełączenia, także gdy starszy
backend zmienił status już po V8.

Próba mapowania w `test/legacy-mapping.sql` utrwala dokładną politykę.
Każdy wiersz zachowuje oryginalny `legacy_status`, również nierozpoznany.
Wymiary bez podstawy do wnioskowania dostają `UNKNOWN`.

| Stary status | Wniosek |
| --- | --- |
| `NEW` | Przetwarzanie `PENDING`. |
| `ANALYZED` | Przetwarzanie `PROCESSED`, pasmo nieznane. |
| `APPLIED`, `REJECTED` | Taka sama decyzja użytkownika. |
| `SENT` | Tylko `LEGACY_SENT`, bez daty i bez potwierdzenia dostawy. |
| `ARCHIVED`, `GHOST_JOB` | Oryginalny znacznik archiwizacji lub podejrzenia ghost job. Pozostałe wymiary są nieznane. |
| Inna wartość | Oryginalna wartość, wszystkie wymiary nieznane. |

03B obejmie tożsamości, zapis rewizji, aktywne stany i wznawianie pracy.
03C wykorzysta wersje profilu kandydata, profili wyszukiwania i ustawień.
Oceny pojawią się wraz z matchingiem w 05. Potwierdzenia i outbox należą do
06. Mapowanie statusów nie tworzy historycznych ocen, potwierdzeń ani
zleceń wysyłki.

## Próba migracji i odtworzenia

Z katalogu głównego repozytorium po pobraniu zależności wykonaj:

```sh
(cd backend && bash ./gradlew --no-daemon --offline clean test bootJar)
docker build --platform linux/amd64 -t workdone-local:smoke ./backend
sh infra/smoke-test.sh workdone-local:smoke
sh infra/smoke-test.sh workdone-local:smoke \
  ankane/pgvector@sha256:d3a9d8ac27bb7e05e333ef25b634d2625adaa85336ab729954b9e94859bf6fa7 0.5.1
```

Pierwszy smoke test używa przypiętego PostgreSQL 17.10 z pgvector 0.8.2, drugi
PostgreSQL 15.4 z pgvector 0.5.1. Skrypt wymaga Dockera, Compose, OpenSSL
i Pythona 3. Uruchamia produkcyjny obraz na wewnętrznych sieciach i sprawdza
świeży start, V6 → V7 → V8, pełny zapis wierszy i historię Flyway. Ćwiczy
też podpisane zapisy zmiany statusu i odtworzenie kopii V7 do oddzielnego
klastra. Obraz PR #4 jest testowany z przypiętego digestu, z domyślną
walidacją Flyway. Obie wersje PostgreSQL są sprawdzane przed publikacją
obrazu z `main`.

## Przed wdrożeniem i rollback

Opublikowany obraz PR #4 (`sha-1b4e3abe9df05472814d5b69d59ecff50050725d`)
przeszedł walidację, health, uwierzytelnienie i zapis statusu na V8 w obu
wersjach PostgreSQL. Flyway ostrzegł o nowszej migracji i zostawił schemat
w wersji V8. Wynik dotyczy tego obrazu i kopii testowych.

1. Sprawdź `PG_VERSION`, wersję `vector`, historię Flyway, liczbę ofert według
   statusu oraz liczebność `ai_analysis_cache`, `embedding_cache` i opcjonalnego
   `vector_store`. Sprawdź wolne miejsce na kopię i osobny klaster.
2. Zapisz dotychczasowy digest backendu. Wstrzymaj zapisy WorkDone, wykonaj
   kopię `pg_dump -Fc` i odtwórz ją w pustym klastrze tej samej wersji
   PostgreSQL i pgvector. Porównaj stan i historię Flyway. Przećwicz migrację
   na odtworzonej kopii przed uruchomieniem V8 na właściwej bazie.
3. Użyj [procedury aktualizacji backendu](DEPLOYMENT.md#ręczna-aktualizacja-działającej-instalacji).
   Po starcie sprawdź V8 w historii, liczbę ofert i health. Wycofanie obrazu
   zostawia migrację w bazie. Przy niezgodności obrazu ze schematem zatrzymaj
   zapisy i zachowaj bieżący klaster. Wybierz naprawę do przodu albo
   odtworzenie kopii sprzed V8 do oddzielnego klastra.

Do odtworzenia użyj `pg_restore --exit-on-error --single-transaction`
z `--no-owner --no-acl`, jeśli właściciela i ACL odtworzysz oddzielnie.
Porównaj liczniki i statusy oraz uruchom poprzedni obraz z walidacją Flyway
na odtworzonej bazie przed przełączeniem. Zapisy wykonane po kopii wymagają
osobnego zachowania i uzgodnienia z odtworzoną bazą.
