# PostgreSQL 15 → 17 na QNAP TS-451

07A przygotował próbę logiczną. 07B zaliczono na QNAP 14.12.2026
w zakresie integralności danych i zasobów. [Pierwszy odbiór 07C.1](07C1-results.md)
zakończył się NO-GO. Po podziale zakresu próba PG17/V24 i backendu
na QNAP przeszła. [Rozliczenie 07C.1A](07C1A.md#warunki-zamknięcia)
obejmuje audyt konfiguracji, obserwację cyklu ingestion, udane odtworzenie
PG15.4/V18 z archiwum i scoring LEGACY z gotowych wektorów.
Po wykluczeniu aktywnych zależności biznesowych od wyszukiwania jego jakość
będzie oceniana osobno w 07C.1B. Produkcja od 15.12.2026 działa na
PG17.10/V24 z `be75e31`. [Raport 07C.2 — GO](07C2-results.md).
[07C.3 odebrano warunkowo](07C3-results.md). [Bieżące wdrożenie](../DEPLOYMENT.md)

## Zgodność

W czystej bazie z obrazu PostgreSQL 15.4 jest `plpgsql` 1.0.
Migracja V1 dodaje `uuid-ossp` 1.1 i `vector`. Po starcie backendu
z inicjalizacją magazynu wektorów Spring AI występuje także `hstore` 1.8.
Preflight dopuszcza zarówno obecność, jak i brak `hstore`. Sprawdza wersje
i schematy rozszerzeń oraz pliki i wersje domyślne w obrazie PG17.
Obsługiwane źródłowe wersje pgvector to 0.5.x, 0.6.x, 0.7.x i 0.8.0–0.8.2.
W przypadku innego rozszerzenia skrypt podaje jego nazwę, wersję i schemat.
Przed ponowieniem próby sprawdź jego zgodność z PG17 i sposób odtworzenia
na osobnej kopii. Zachowaj rozszerzenia źródła.

V1 tworzy indeks HNSW
`idx_offers_embedding` z `vector_cosine_ops` i wektorem 768D. V3 zmienia
go na 1024D, V6 dodaje cache 1024D, a V18 cache semantyczny 384D.
`pg_restore` odbudowuje indeksy pod PostgreSQL 17 z pgvector 0.8.2.
Skrypt sprawdza rozszerzenia, wymiary, gotowość indeksu i wykonuje zapytanie,
którego plan używa HNSW. Porównanie kopii obejmuje definicję indeksu oraz
treść zapisanych wektorów. Wpływ odbudowy HNSW na ranking i czas zapytań
sprawdź na tych samych wejściach podczas odbioru.

Aktualna migracja to V33. Flyway bierze wersję
źródłową z istniejącej historii, a migracje z wybranego obrazu backendu.
Po odtworzeniu sprawdza historię przed i po migracji, waliduje checksumy
i sprawdza, czy pozostały migracje do wykonania. Jeśli źródło jest na V1/V2
i zawiera wektory 768D, V3 wymaga osobnego sprawdzenia na kopii. Błąd migracji
oznacza wstrzymanie odbioru i zachowanie danych źródłowych oraz artefaktów.

Pełną regresję uruchom w istniejącym workflow **Verify and publish WorkDone**
przez **Run workflow → postgres → 17** albo `both`. Tryb 17 używa istniejących
fixture i testów pracy aplikacji. Celowana próba sprawdza przejście
z PostgreSQL 15.4/pgvector 0.5.1 na PostgreSQL 17/pgvector 0.8.2 oraz
Flyway od V24 do V33. Odbiór przypiętego obrazu `be75e31` nadal oczekuje V24.

## Próba przez SSH (07B)

### 1. Wejście na NAS i identyfikacja źródła

Otwórz sesję SSH na koncie administracyjnym NAS-a. Polecenia wymagają
POSIX `sh`, Docker Compose v2 oraz dostępu do Container Station przez
lokalne `unix:///var/run/docker.sock`. Ustaw `set -e` w sesji lub przerwij
po każdym błędzie. Ustal pełny SHA zatwierdzonego commitu na zaufanej
maszynie. Jeśli NAS ma `git`, sprawdź, czy checkout odpowiada temu SHA.

```sh
ssh TWOJE_KONTO@ADRES_QNAP
cd /bezwzgledna/sciezka/do/checkoutu-workdone
git rev-parse HEAD
```

Na QTS bez `git` pobierz zestaw plików z tego samego commitu do nowego,
prywatnego katalogu na zaufanym udziale. Podstaw zatwierdzony SHA
i ścieżkę istniejącego katalogu roboczego poza PGDATA. Uruchom polecenia
w sesji SSH na NAS-ie.

```sh
set -e
umask 077
COMMIT='pelny-40-znakowy-sha-zatwierdzonego-commitu'
case "$COMMIT" in ''|*[!0123456789abcdef]*) exit 1 ;; esac
test "${#COMMIT}" -eq 40
TOOLS_PARENT='/bezwzgledna/sciezka/do/prywatnego/katalogu'
TOOLS=$(mktemp -d "$TOOLS_PARENT/workdone-tools-XXXXXXXX")
mkdir -p "$TOOLS/infra/pg17"
for file in rehearse.sh compose.yml extensions.sql snapshot.sql validate.sql \
    vector-acceptance.sql vector-inventory.sql vector-sample.awk vector-compare.awk; do
  curl --fail --silent --show-error --proto '=https' \
    "https://raw.githubusercontent.com/Widlakolak/workdone/$COMMIT/infra/pg17/$file" \
    --output "$TOOLS/infra/pg17/$file"
  test -s "$TOOLS/infra/pg17/$file"
done
printf '%s\n' "$COMMIT" > "$TOOLS/commit"
sh -n "$TOOLS/infra/pg17/rehearse.sh"
cd "$TOOLS"
```

W razie błędu pobierania zacznij w nowym katalogu. Zapisz SHA razem
z raportem próby. Przed wyborem źródła wyświetl listę kontenerów.

```sh
docker ps --format '{{.Names}} {{.Image}}'
```

Wybierz kontener źródłowej bazy i odczytaj nazwę bazy oraz rolę z aktywnego
wdrożenia. Sprawdź mounty oraz faktyczne wartości po stronie serwera.
Polecenia nie wypisują środowiska kontenera ani hasła.

```sh
OLD_DB='rzeczywisty-kontener'
DB_NAME='rzeczywista-baza'
DB_ROLE='rzeczywista-rola'
docker inspect --format '{{.Id}} {{.Image}} {{range .Mounts}}{{println .Source .Destination}}{{end}}' "$OLD_DB"
docker exec "$OLD_DB" psql -X -U "$DB_ROLE" -d "$DB_NAME" -v ON_ERROR_STOP=1 \
  -c 'SHOW server_version' -c 'SHOW data_directory' \
  -c 'SELECT extname, extversion FROM pg_extension ORDER BY extname' \
  -c 'SELECT installed_rank, version, checksum, success FROM public.flyway_schema_history ORDER BY installed_rank'
```

### 2. Obrazy i preflight

Przygotuj prywatny katalog nadrzędny na udziale z odpowiednią ilością miejsca,
poza zweryfikowanym PGDATA. Użyj bezwzględnej ścieżki. Pobierz przypięty
obraz PG17 i przygotuj lokalny obraz backendu z zatwierdzonym kodem
według [instrukcji budowania obrazu](../PERSISTENCE.md#testy).
Możesz go zbudować na osobnej maszynie Linux/amd64, przenieść przez
`docker save` i załadować przez `docker load`. Zachowaj bieżące obrazy
źródłowe. Narzędzie używa lokalnych obrazów i zapisuje identyfikator obrazu
backendu w sesji.

Jeżeli QTS nie udostępnia `od` lub `mkfifo`, skrypt uruchamia brakujące
narzędzie z lokalnego, przypiętego obrazu PG17. Kontenery pomocnicze
działają bez sieci, z systemem plików tylko do odczytu i bez dodatkowych
uprawnień. `od` pobiera bajty z `/dev/urandom` bez montowania katalogów
hosta. `mkfifo` dostaje do zapisu wyłącznie nowy podkatalog sesji
i tworzy w nim potok z uprawnieniami `0600`. Na QNAP nie trzeba instalować
pakietów ani dodawać wrapperów do `PATH`.

```sh
umask 077
PARENT='/rzeczywisty/prywatny/katalog-na-probe'
BACKEND_IMAGE='dokladny-lokalny-obraz-backendu-z-zatwierdzonego-commitu'
PG17='pgvector/pgvector@sha256:feb68f4f15446397d8cac7f4fe48fe4586de83160d1fc48b46283312d1a33966'
docker pull "$PG17"
docker image inspect --format '{{.Id}} {{.Os}}/{{.Architecture}}' "$BACKEND_IMAGE"
RUN=$(sh infra/pg17/rehearse.sh prepare "$OLD_DB" "$DB_NAME" "$DB_ROLE" "$PARENT" "$BACKEND_IMAGE")
printf '%s\n' "$RUN"
cat "$RUN/preflight.log"
```

Porównaj wykryty mount z konfiguracją źródła i zapisz oczekiwany poziom
migracji z wybranego commitu. Preflight wymaga serwera z rodziny 15 i obrazu
17 dla Linux/amd64. Sprawdza wersję na dysku, wersję pgvector w obrazie,
historię Flyway i ustawienia libc. Wymaga około czterech rozmiarów bazy
plus 1 GiB wolnego miejsca w katalogu próby oraz 1280 MiB dostępnej pamięci.
Oceń przyrost WAL źródła, limity cgroups Container Station i zapas pamięci
NAS-a pod obciążeniem. Sprawdź też `df -Pk` dla lokalizacji magazynu Dockera
w raporcie. Po restore porównaj kodowanie i locale źródła oraz celu.
Różnicę wersji libc i kolacji odnotuj i zweryfikuj w zapytaniach.

Procedura obsługuje układ z bezpośrednim montowaniem PGDATA, schematem
`public`, standardowymi tablespace i lokalizacją libc dostępną w obrazie
docelowym. Kopia dotyczy jednej bazy. `--no-owner --no-acl` odtwarza obiekty
pod rolą próbną bez produkcyjnych haseł i ACL. Na podstawie inwentaryzacji
z preflight ustal sposób przeniesienia wymaganych właścicieli, ról,
uprawnień i ustawień poziomu klastra, bazy i roli przed przełączeniem.
W przypadku niestandardowej instalacji dostosuj plan i ponów próbę.

### 3. Kopia i odtworzenie

```sh
sh infra/pg17/rehearse.sh backup "$RUN"
sh infra/pg17/rehearse.sh verify "$RUN"
sh infra/pg17/rehearse.sh restore "$RUN"
cat "$RUN/restored.validation"
test -f "$RUN/restore.ok"
test ! -s "$RUN/restore.diff"
```

Backup używa `pg_dump -Fc` na źródle. Eksportowana migawka MVCC wiąże go
z raportem danych pomimo bieżących zapisów. Sekwencje są poza MVCC.
Jeśli zmienią się pomiędzy odczytem przez `pg_dump` i raportem, powtórz próbę
z uzgodnioną przerwą w zapisach. Obserwuj koszt utrzymywania migawki, bo może
opóźniać vacuum i zwiększać użycie miejsca. Skrypt sprawdza SHA-256 i spis
archiwum narzędziem PG17. Poprawność danych sprawdza odtworzenie w jednej
transakcji. Dane trafiają do świeżego PGDATA w losowym, oddzielnym projekcie.
Przed startem skrypt sprawdza tożsamość ścieżki, kontenera i mountu.
Próba nie używa produkcyjnego `.env`, sieci produkcji, portów hosta ani proxy.

`source.tsv` i `restored.tsv` mają być identyczne. Raport zawiera liczby
wierszy, hasze ich treści, wartości sekwencji, historię Flyway, stan indeksów
i rozkłady statusów. Obejmuje oferty, rewizje, profile i ich aktywne
wskaźniki, oceny, decyzje, konfigurację, wektory, budżety i próby AI,
cache, okna dostawców, importy, outbox, dzienniki odzyskiwania i operacje
w stanach `CLAIMED`, `SENDING`, `RESERVED`, `UNKNOWN` i `DEAD_LETTER`,
jeśli tabele istnieją w źródłowym schemacie. Szczegóły sprawdzaj lokalnie
przez `psql`. Traktuj archiwum, raporty i logi jak dane produkcji.
Przenieś zweryfikowaną kopię na osobny, zabezpieczony nośnik i sprawdź
tam ponownie checksumę.

### 4. Flyway, pomiary i odbiór

```sh
sh infra/pg17/rehearse.sh migrate "$RUN"
cat "$RUN/migrated.validation"
wc -l "$RUN/restore.diff" "$RUN/flyway.diff"
cat "$RUN"/backup.timing "$RUN"/restore.timing "$RUN"/flyway.timing
df -Pk "$RUN"
sh infra/pg17/rehearse.sh size "$RUN"
du -sk "$RUN/workdone.dump"
```

Zmierz PGDATA przed zatrzymaniem klastra. Polecenie `size` sprawdza
tożsamość kontenera i mountu, po czym wykonuje `du -sk` przez `docker exec`
w PG17 jako użytkownik `postgres`. Zachowaj uprawnienia katalogu.

Flyway używa migracji i zależności z obrazu backendu. Jego proces działa
bez uruchamiania aplikacji i ma dostęp tylko do pętli zwrotnej PG17.
Tym samym próba nie uruchamia harmonogramów, UI, AI, dostawców ofert,
Discorda ani dispatchera.

Odczytaj końcową wersję Flyway z `flyway.log` i potwierdź zgodność
z zatwierdzonym commitem. Przejrzyj `flyway.diff` w odniesieniu do migracji
pomiędzy dwiema zaobserwowanymi wersjami. Przykładowo dodanie tabeli w V24
i nowy wpis historii są oczekiwane przy V23 → V24. Zmiana kolumn może
zmienić hasze istniejącej tabeli. Dla każdej takiej tabeli porównaj klucze,
liczby wierszy i wartości wspólnych kolumn względem oryginalnej kopii.
Sprawdź powiązania rewizji, aktywność profilu i konfiguracji, stan decyzji
oraz salda AI. Dla nierozstrzygniętych prób sprawdź identyfikator, stan,
rezerwację lub lease, identyfikatory wysyłek i historię odzyskiwania.
Niepotwierdzone zmiany blokują odbiór. Plik `flyway.verified` potwierdza
kontrole techniczne i zapis porównania. Akceptację różnic zapisuje właściciel.

Pliki `*.timing` mierzą czas backupu z raportem źródłowym, startu i
odtworzenia klastra oraz działania Flyway. Zmierz również czas kontroli
po odtworzeniu, weryfikacji po Flyway i ręcznego odbioru. Pliki `*.samples`
zawierają próbki CPU i pamięci kontenerów, I/O blokowego, liczników CPU
hosta, dostępnej pamięci i swapu oraz wolnego miejsca. Zapisz najwyższe
zaobserwowane użycie CPU/RAM, najniższą dostępną pamięć i miejsce,
rozmiar archiwum, PGDATA i rozmiar bazy z raportu. Krótkie piki mogą
wypaść pomiędzy próbkami. Porównaj z zapasem potrzebnym źródłu i określ
czas okna serwisowego, łącznie z czasem kontroli i wycofania.

Po pomiarach zatrzymaj próbny klaster i zachowaj katalog sesji:

```sh
sh infra/pg17/rehearse.sh stop "$RUN"
```

Nowe podejście wykonaj w nowej sesji `prepare`. Po przerwaniu próby sprawdź
stan kontenerów i logi. Jeśli PGDATA powstał przed zapisaniem `target.id`,
odczytaj kontener po etykietach projektu i zweryfikuj jego mount przed
ręcznym zatrzymaniem. Jeżeli pozostała blokada `.lock`, upewnij się,
że proces skryptu i powiązany klient `psql` już nie działają, zanim ją
usuniesz. Zachowuj poprzednie PGDATA, obrazy, archiwa i raporty.

## Wyniki 07B z 14.12.2026

Próbę wykonano na QNAP TS-451 z Celeronem J1800 (2 rdzenie), 7,66 GiB RAM,
Dockerem 27.1.2-qnap8 i Compose 2.29.1-qnap2. PostgreSQL zaktualizowano
z 15.4 do 17.10, pgvector z 0.5.1 do 0.8.2, a Flyway z V18 do V24.
Wszystkie migracje zakończyły się poprawnie. Na QTS pliki pobrano przez
`curl` z konkretnego commitu, a brakujące `od` i `mkfifo` uruchomiono
przez lokalne wrappery używające przypiętego obrazu PG17.

| Pomiar | Wynik |
|---|---:|
| Archiwum backupu / czas backupu | 13 MiB / 16 s |
| Restore | 24 s |
| Flyway | 22 s |
| PGDATA klastra próbnego | 156 MiB |
| Najwyższe zaobserwowane użycie RAM PG15 podczas backupu | 85,32 MiB |
| Najwyższe zaobserwowane użycie RAM PG17 podczas restore | 94,12 MiB |
| Najwyższe zaobserwowane użycie RAM Flyway | 90,95 MiB |
| Najniższa dostępna pamięć hosta | 4 045 296 KiB |

W próbkach użycie swapu wyniosło zero. `restore.diff` miał 0 linii.
Zachowano 1091 ofert, 1408 rewizji, 4112 rekordów `vector_store`,
1975 rekordów `embedding_cache` i 67 rekordów `ai_analysis_cache`.
Pierwotne kolumny `offer_lifecycle` były identyczne po pominięciu nowej
kolumny `outbox_eligible`. Wszystkie 1091 ofert miało `outbox_eligible=false`.
Outbox i nowe próby AI miały po 0 rekordów. Klaster próbny zatrzymano,
a kopię i PGDATA zachowano. Produkcja działa na PG15.4 z Flyway V18.

### Historyczna próbka HNSW z 07B

Dokładne wyniki top 10 były identyczne w obu bazach. Porównanie HNSW
objęło pięć różnych wektorów po 10 wyników. Przy liczeniu zgodności
z dokładnym top 10 uwzględniono równoważne dystanse.

| Baza | `hnsw.ef_search=40` | `hnsw.ef_search=200` |
|---|---:|---:|
| PG15 | 30/50 | 47/50 |
| PG17 | 20/50 | 50/50 |

Pięć wektorów to mała próbka. Wyniki opisują jej zgodność z dokładnym
top 10. Czas oraz jakość zapytań aplikacji pod rzeczywistymi filtrami
i limitami nadal wymagają pomiaru.

## Odbiór zapytań wektorowych (07C.1B)

Odłożony do czasu przed aktywacją wyszukiwania. Bez zmian progów.

**NO-GO po odbiorze na TS-451 z 14.12.2026.** Potwierdzono brak
trafień i przekroczenia czasu. Pokrycie dodatnich przypadków z cache
pozostaje nierozstrzygnięte. [Wyniki, audyt, hipotezy i warianty deduplikacji](07C1-results.md)

### Zapytania w kodzie WorkDone

| Ścieżka | Tabela i warunki | Metryka i limit |
|---|---|---|
| `OfferDeduplicationService.isDuplicate` → `OfferVectorStore.findSimilarOfferIds(float[], …)` | Zwraca `metadata->>'offerId'` z `vector_store`, gdy `1 - (embedding <=> q) >= 0.95`. Brak filtrów źródła, statusu i metadanych. Serwis pomija brak wektora lub awaryjny lokalny embedding. | Odległość cosinusowa `<=>` rosnąco, `topK=1`. Zwrócenie wiersza oznacza duplikat. |
| `OfferVectorStore.findSimilarOfferIds(String, …)` → Spring AI 2.0.0-M4 | `vector_store`, filtr `embedding <=> q < 1 - threshold`. Kod nie przekazuje wyrażenia filtrującego metadane. | Odległość cosinusowa rosnąco, `topK` i próg przekazuje wywołujący. |
| Bieżące przyjmowanie ofert i scoring | Identyfikacja oferty po ID źródłowym lub URL. Odczyty cache po kluczach. `OfferProcessor` liczy cosinus w Javie, podobnie opcjonalny `SemanticService` z cache 384D. | Brak zapytania HNSW w tych ścieżkach. |

Po PR #42 żadna z obu metod wyszukiwania nie ma wywołania w bieżącym
potoku produkcyjnym. Odtwarzane jest SQL deduplikacji z parametrami
zdefiniowanymi w serwisie. Wariant tekstowy nie ma ustalonych parametrów.
Test techniczny `validate.sql` dotyczy `idx_offers_embedding` na `job_offers`.
Przedmiotem odbioru jest HNSW na `vector_store.embedding` (1024D).
Przed przełączeniem trzeba sprawdzić, czy wybrany obraz backendu zachowuje
te same ścieżki wyszukiwania.

### Kryteria przed pomiarem

| Obszar | Warunek GO |
|---|---|
| Dane i konfiguracja | Ten sam zweryfikowany dump V18 na obu kopiach, na PG17 migracja do V24. Zgodne liczby i hasze wierszy `vector_store` i `embedding_cache` w raportach 07B. Zgodne identyfikatory próbek, liczba wierszy przechodzących próg i minimalny dystans (tolerancja `1e-9`). PG17.10 / pgvector 0.8.2, w sesji `ef_search=200` i `iterative_scan=off`. |
| Pokrycie i plany | Po deduplikacji 16 wektorów z indeksowanej tabeli oraz co najmniej 32 z cache bez dokładnej kopii w tabeli, w tym przynajmniej 4 z wynikiem pod filtrem i 8 bez niego. We wszystkich planach wymuszonych operator korzysta z właściwego HNSW. W planach dokładnych brak HNSW. Dla zwykłego planera zapisać faktyczny wybór. |
| Jakość pod filtrem na PG17 | Recall@1 = 100% dla wejść, dla których dokładne SQL zwraca wiersz. We wszystkich trzech trybach liczba wyników zgodna z dokładnym SQL dla każdego wejścia, w tym 0 poniżej progu. Rozliczyć przypadki tuż przy progu i remisy. Każdy brak, nadmiar lub niezgodność blokuje odbiór. |
| Czas pod filtrem | W każdym z dwóch przebiegów PG17 i dla każdej grupy wejść p95 planowania plus wykonania ≤ 100 ms dla zwykłego planera oraz HNSW, maksimum ≤ 250 ms. Dla zwykłego planera dodatkowo p95 PG17 ≤ max(2 × p95 PG15, p95 PG15 + 15 ms). Jako p95 PG15 przyjmij wyższy wynik z dwóch prób dla danej grupy. |
| Zasoby i izolacja | Zero OOM, restartów, błędów i przekroczeń timeoutu. W próbkach host ma co najmniej 1280 MiB dostępnej pamięci, użycie swapu nie rośnie. Kontenery mieszczą się w 384 MiB i limicie 0,75 CPU. Brak incydentów produkcyjnych podczas próby. |

Kompletność pod filtrem odpowiada decyzji o duplikacie. Recall@1
dodatkowo ocenia ranking. Limity czasu dotyczą pojedynczego SQL na TS-451.
Poza pomiarem pozostają JDBC, pula połączeń i model. Do zmiany zakresu
odbioru wymagana jest osobna decyzja właściciela.

### Wykonanie na TS-451

[Diagnostyka krok po kroku](07C1-diagnostics.md) obejmuje wznowienie
sesji 07B, odtworzenie próbki, porównanie konfiguracji na obu wersjach
i dobór dodatkowych przypadków z cache. Pełny odbiór wymaga osobnego
uruchomienia po analizie wyników. Do nowej sesji stosuje się kroki
1-4 z [próby 07B](#próba-przez-ssh-07b) z aktualnym zestawem skryptów.

## Przełączenie produkcji (07C.2)

Przełączenie wykonano 14–15.12.2026 z PG15.4/V18 + `2a0ea0c`
na PG17.10/V24 + `be75e31`. [Raport wykonania](07C2-results.md).
Poniżej zachowana procedura referencyjna na osobno zatwierdzone okno.
Użyto [przypiętych obrazów](07C1A.md).
53 commity obejmują m.in. scoring, AI, powiadomienia i Discord.

1. Wymagaj zakończenia 07C.1A, pełnej regresji PG17 i osobnej zgody.
   Uzgodnij okno, zakres testów i limit przerwy. Zmierz czas odtworzenia
   i sprawdź, czy w oknie mieści się rollback. Zapisz wersje, digesty
   oraz ścieżki ze źródła, zatwierdź obraz backendu i przygotuj prywatną
   kopię konfiguracji Compose. Zapewnij możliwość odcięcia wszystkich
   piszących klientów, proxy i wejść Discorda. Przećwicz odtworzenie
   punktu sprzed przełączenia i obsługę zmian po przełączeniu.
2. Wstrzymaj wejścia, harmonogramy, integracje i przyjmowanie decyzji.
   Zaczekaj na zakończenie wysyłek i zapis ich wyników. Odnotuj
   lease i trwające operacje AI oraz wysyłki także poza bazą.
   Na V18 brak tabel V19-V24. Po migracji sprawdzaj dodatkowo AI
   `RESERVED/SENDING/UNKNOWN` i outbox `CLAIMED/SENDING/UNKNOWN/DEAD_LETTER`.
   Wyznacz osobę odpowiedzialną
   za rozliczenie operacji o nieznanym skutku. Zatrzymaj wszystkie procesy
   zapisujące, potwierdź brak ich sesji i wykonaj finalny backup oraz raport
   z nowej sesji. Zachowaj źródło PG15 odcięte od zapisów przez całe okno.
   Zachowaj nienaruszony PGDATA 15.4 i osobną kopię finalnego dumpa.
   Zweryfikuj SHA-256 po backupie i po przeniesieniu oraz TOC przez
   `pg_restore --list`. Zachowaj migawkę, UTC i LSN zamrożonego źródła.
3. Na świeżym PGDATA 17 powtórz restore i Flyway V19-V24 jak w 07B.
   Wymagaj pustego `restore.diff`, zgodnych sum Flyway, porównania
   liczebności, haszy, sekwencji i stanów, także cache i wektorów.
   Rozlicz zmiany V22 w `offer_lifecycle` po pierwotnych kolumnach i sprawdź
   `outbox_eligible=false` dla historii. Sprawdź struktury obu indeksów
   jak w 07C.1A. Zachowaj raporty. Każda niewyjaśniona różnica blokuje start.
   Potwierdź produkcyjne role, ACL i konfigurację bazy. Baza próby nazywa
   się `workdone_rehearsal` i ma losowe hasło. Jeśli używasz jej PGDATA,
   zmień nazwę bazy z połączenia do `postgres` oraz ustaw hasło przez
   `\password`, przy odciętym ruchu aplikacji. Możesz także przeprowadzić
   równoważny finalny restore pod właściwą nazwą i rolą. Samo ustawienie
   `POSTGRES_DB` i `POSTGRES_PASSWORD` w Compose nie zmieni klastra.
   Nie zmieniaj ustawień HNSW w ramach migracji.
4. Zatrzymaj kontener próbny przed podpięciem PGDATA do innego kontenera.
   Po zakończeniu odczytów źródła zatrzymaj też zweryfikowany kontener
   PG15. `deploy.sh --check` odrzuci działającą bazę ze starym mountem
   lub działający kontener legacy z obcego projektu.
   W prywatnej konfiguracji produkcyjnej wskaż **nowy** PGDATA, dokładny
   obraz PG17 i zatwierdzony backend. Sprawdź blokadę ruchu i zewnętrznych
   usług przed uruchomieniem backendu.
   Przed startem potwierdź w efektywnej konfiguracji blokadę zadań jak
   w 07C.1A (w tym dodatkowe źródło Spring z `NoOpTaskScheduler`),
   wyłącz dostawców, trasy, dispatcher, AI, semantykę i workera. Same
   crony `-` nie wystarczą. Zwykły Compose nie dodaje tego źródła.
   Przećwicz osobny override, zachowaj izolację od proxy i blokadę wyjścia.
   Jeśli nie można ich potwierdzić, zatrzymaj procedurę. Wykonaj
   `infra/deploy.sh --check` i sprawdź [warunki wdrożenia](../DEPLOYMENT.md#przełączenie-i-weryfikacja).
   Na QNAP 15.12.2026 `--check` nie przeszedł z powodu praw PGDATA.
   Nie zmieniano uprawnień; wykonano zastępcze kontrole przez Docker,
   w tym PG_VERSION, obraz, mount i izolację (patrz raport 07C.2).
   Nie uruchamiaj zwykłego deploy bez tych ograniczeń. Powtórz kontrole
   07C.1A przed otwarciem ruchu. Zweryfikuj też konfigurację z bazy,
   aktywny profil, tryb ocen i routing. Zachowaj stan po migracji.
5. Zapisz UTC pierwszego zapisu i pierwszego efektu zewnętrznego, w tym
   automatycznych. Po testach dopuść najpierw kontrolowane odczyty,
   potem zapisy. Włączając scheduler uwzględnij natychmiastowy digest
   profili i retencję cache. Wznawiaj kolejno dostawców, zatwierdzone
   integracje i dopiero po uzgodnieniu kolejki wysyłki. Nie włączaj nowych
   usług ani płatnego AI w ramach tej zmiany.

### Stabilizacja i odbiór produkcji (07C.3)

**[Odbiór warunkowy 16.12.2026](07C3-results.md).** [Lista kontroli i stan początkowy](07C2-results.md).
Porównaj z punktem zamrożenia przyrosty ofert, rewizji, stanów, scoringu,
cache, sald AI, lease, outbox i interakcji. Obserwuj co najmniej 24 h,
pełne cykle pobierania, rzeczywiste nowe dostawy, health, opóźnienia, błędy,
CPU, RAM, swap i restarty pozostałych aplikacji. Digest jest wyłączony w
aktualnej konfiguracji; nie aktywuj go wyłącznie na potrzeby odbioru.
Przy regresji wstrzymaj zapisy i wysyłki, wybierz właściwy wariant
poniżej. Zakończ po uzgodnieniu zmian i sprawdzeniu kolejnej kopii PG17.
Zachowaj stary klaster i raporty oraz zweryfikowaną kopię PG17 na QNAP.
Kopia poza QNAP nie jest warunkiem odbioru. 07C.1B pozostaje otwarty,
ale nie blokuje rozwoju funkcji wyszukiwania pracy. [Dalsza roadmapa](../ROADMAP.md).

### Rollback

Nie uruchamiaj `2a0ea0c` na V24 i nie zmieniaj historii Flyway.
W razie wątpliwości co do nowych zapisów stosuj drugi wariant.

**Przed wznowieniem zapisów i zewnętrznych efektów** odetnij nowy backend,
zatrzymaj jego usługi i przywróć konfigurację z dokładnymi obrazami oraz
ścieżką starego PGDATA. Uruchom poprzednie usługi i potwierdź wersję,
stan aplikacji i kolejki przed otwarciem wejść. Zachowaj klaster PG17
i wszystkie kopie. [Izolowana próba 07C.1A](07C1A.md#odtworzenie-rzeczywistego-archiwum-na-qnap)
potwierdza odtworzenie z dumpa do świeżego PG15.4 na QNAP. Przełączenie na
zachowany PGDATA zależy również od poprawnego montowania i konfiguracji
produkcyjnej. Czas przywrócenia archiwum mierzy osobną ścieżkę odzyskania.

**Po wznowieniu zapisów lub wysyłek** zamknij wejścia, zatrzymaj
piszących i wysyłających klientów, zabezpiecz osobną kopię aktualnego PG17,
raporty oraz logi operacji od czasu przełączenia. Wyznacz punkt
zamrożenia PG17 przez UTC, LSN i checksumę kopii. Stary PGDATA nie zawiera
tych zmian. Bezpośrednie odtworzenie dumpa z 17 do 15 nie stanowi ścieżki
wycofania. Preferuj naprawę na PG17 albo odtworzenie do kolejnego klastra
PG17 i odtworzenie zaakceptowanych zapisów do punktu zamrożenia. Jeżeli powrót na PG15 jest konieczny, przed przywróceniem
ruchu przeprowadź uzgodnienie i sprawdź je na kopii PG15 zgodnej z jego
wersją schematu.

Odtwórz finalną kopię źródła na osobnym PG15, a końcową kopię PG17
w odizolowanym klastrze PG17. Porównaj oba punkty według kluczy
głównych z jawnym mapowaniem V24 → V18. Raporty i samo LSN pomagają
ustalić granice operacji. Porównanie danych obejmuje dodania, zmiany,
usunięcia, zależności i wartości sekwencji. Uzgodnij importy, rewizje, decyzje,
profile, konfigurację, rozliczenia AI, okna dostawców, outbox i rejestr
interakcji. Przenieś zgodne zapisy kontrolowanymi, idempotentnymi operacjami,
zachowując powiązania. Dla danych bez odpowiednika w starym schemacie
uzgodnij sposób przechowania i dalszej obsługi. Rozlicz zewnętrzne skutki
według identyfikatorów wiadomości i potwierdzeń dostawców. Nie wysyłaj
ponownie operacji `UNKNOWN` ani `SENDING` tylko na podstawie stanu starej
bazy. Uzgodnij z właścicielem ewentualne świadome pominięcia i zapisz
decyzję. Otwórz ruch dopiero po uzgodnieniu danych, zabezpieczeniu przed
duplikatami i akceptacji wyniku przez właściciela. Celem jest zachowanie
wszystkich zaakceptowanych zapisów i rozliczenie wszystkich zewnętrznych
skutków. Jeśli nie da się tego wykazać na kopii, utrzymaj wstrzymanie zapisów
i napraw PG17 przed otwarciem ruchu.

#### Ćwiczenie uzgodnienia V18/V24

Na dwóch odizolowanych bazach z syntetycznymi danymi zachowaj wspólny
punkt V18, a jedną kopię zaktualizuj do V24. Użyj
[`current-offer-fixture.sql`](../test/current-offer-fixture.sql) jako punktu
wyjścia. Wyłącz harmonogramy i wszelkie połączenia zewnętrzne. W V24
utwórz nową ofertę z aliasem i pierwszą rewizją, dopisz rewizję istniejącej
oferty i zmień jej decyzję na `REJECTED`. Dodaj dwie syntetyczne pozycje
outbox z właściwymi powiązaniami do ofert i rewizji, jedną `SENT` z
identyfikatorem wiadomości i jedną `UNKNOWN`. Wykonaj wyłącznie operacje
w lokalnej bazie, bez uruchamiania wysyłki.

| Różnica po zamrożeniu V24 | Rozliczenie na próbnej kopii V18 |
|---|---|
| Nowa oferta, alias i pierwsza rewizja | Zachowaj UUID oferty, zweryfikuj alias i tożsamość dostawcy. Zapisz rodzica, alias, rewizję i lifecycle w jednej transakcji. |
| Nowa rewizja istniejącej oferty | Dopisz historię, zachowaj `(offer_id, content_hash)` wraz z kluczem rewizji źródłowej w ewidencji. Zweryfikuj bieżącą rewizję i sekwencje. W razie kolizji ID sporządź mapę źródło → cel. |
| Decyzja `REJECTED` | Zmień `offer_lifecycle.user_decision` przy zgodnym stanie wyjściowym i wyłącz `notifications_allowed`. Potwierdź zachowanie decyzji po starcie. |
| `SENT` z potwierdzonym skutkiem | Zachowaj osobno ID wiadomości i członkostwo w wysyłce. Po uzgodnieniu możesz odzwierciedlić `DELIVERED` z właściwym `delivered_at` w V18. Zablokuj ponowne kwalifikowanie oferty do wysyłki. |
| `UNKNOWN` | Zachowaj identyfikatory i stan w odrębnej ewidencji. Zablokuj wysyłkę do rozstrzygnięcia u dostawcy. Utrzymaj status nierozliczonego skutku. |
| Outbox, recovery, routing i rejestr Discord V22–V24 | Zachowaj dane na kopii PG17 wraz z decyzją o ich obsłudze. V18 ma tylko część informacji o skutku na poziomie oferty. |

Porównaj oba punkty po UUID, liczbie i haszach rewizji oraz decyzjach i
sprawdź brak osieroconych aliasów lub rewizji. Powtórz próbne przeniesienie
tych samych zdarzeń i wymagaj zera dodatkowych ofert, rewizji, zmian decyzji
i wysyłek. Przy nierozliczonym `UNKNOWN`, konflikcie tożsamości albo braku
decyzji o danych bez odpowiednika wynik symulacji ma wstrzymywać otwarcie
ruchu. Ćwiczenie rozlicza konkretne przykłady. Po rzeczywistym wznowieniu
zapisów bez dowodu pełnego uzgodnienia obowiązuje ścieżka odzyskania na PG17.

W lokalnym ćwiczeniu na syntetycznych schematach V18 i V24 zgodne były
projekcje nowej oferty, dopisanej rewizji, decyzji `REJECTED` i
potwierdzonego doręczenia. Powtórzenie zmian dało identyczną migawkę V18,
w tym stan sekwencji. `UNKNOWN` pozostało nierozliczone w V24 i wymaga
utrzymania blokady. Nie wykonano wysyłek.
