# PostgreSQL 15 → 17 na QNAP TS-451

07A przygotował próbę logiczną. 07B zaliczono na QNAP 14.12.2026
w zakresie integralności danych i zasobów. 07C.1 przygotowuje odbiór
zapytań wektorowych. Przełączenie produkcji wymaga wyniku z QNAP,
osobnego okna i decyzji właściciela.
[Bieżące wdrożenie](../DEPLOYMENT.md)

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

W repozytorium na etapie 07A ostatnią migracją jest V24. Flyway bierze wersję
źródłową z istniejącej historii, a migracje z wybranego obrazu backendu.
Po odtworzeniu sprawdza historię przed i po migracji, waliduje checksumy
i sprawdza, czy pozostały migracje do wykonania. Jeśli źródło jest na V1/V2
i zawiera wektory 768D, V3 wymaga osobnego sprawdzenia na kopii. Błąd migracji
oznacza wstrzymanie odbioru i zachowanie danych źródłowych oraz artefaktów.

Pełną regresję uruchom w istniejącym workflow **Verify and publish WorkDone**
przez **Run workflow → postgres → 17** albo `both`. Tryb 17 używa istniejących
fixture i testów pracy aplikacji. Celowana próba sprawdza przejście
z PostgreSQL 15.4/pgvector 0.5.1 na PostgreSQL 17/pgvector 0.8.2 oraz
Flyway V23 → V24.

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
for file in rehearse.sh compose.yml extensions.sql snapshot.sql validate.sql vector-acceptance.sql; do
  curl --fail --silent --show-error --proto '=https' \
    "https://raw.githubusercontent.com/Widlakolak/workdone/$COMMIT/infra/pg17/$file" \
    --output "$TOOLS/infra/pg17/$file"
  test -s "$TOOLS/infra/pg17/$file"
done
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

### Odbiór HNSW przed przełączeniem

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

## Odbiór zapytań wektorowych (07C.1)

**Status: procedura do wykonania na QNAP.** Wynik 07B dla `job_offers`
i top 10 pozostaje pomiarem pomocniczym. Poniższe kryteria zatwierdza
właściciel przed uruchomieniem pomiarów na danych z NAS-a.

### Zapytania w kodzie WorkDone

| Ścieżka | Tabela i warunki | Metryka i limit |
|---|---|---|
| `OfferDeduplicationService.isDuplicate` → `OfferVectorStore.findSimilarOfferIds(float[], …)` | Zwraca `metadata->>'offerId'` z `vector_store`, gdy `1 - (embedding <=> q) >= 0.95`. Brak filtrów źródła, statusu i metadanych. Serwis pomija brak wektora lub awaryjny lokalny embedding. | Odległość cosinusowa `<=>` rosnąco, `topK=1`. Zwrócenie wiersza oznacza duplikat. |
| `OfferVectorStore.findSimilarOfferIds(String, …)` → Spring AI 2.0.0-M4 | `vector_store`, filtr `embedding <=> q < 1 - threshold`. Kod nie przekazuje wyrażenia filtrującego metadane. | Odległość cosinusowa rosnąco, `topK` i próg przekazuje wywołujący. |
| Bieżące przyjmowanie ofert i scoring | Identyfikacja oferty po ID źródłowym lub URL. Odczyty cache po kluczach. `OfferProcessor` liczy cosinus w Javie, podobnie opcjonalny `SemanticService` z cache 384D. | Brak zapytania HNSW w tych ścieżkach. |

Na `main` z PR #42 deduplikacja wektorowa oraz wariant tekstowy nie mają
wywołujących w kodzie produkcyjnym. Na tym wydaniu nie ma więc zapytania
HNSW obsługującego bieżący ruch. Do odbioru odtwarzamy istniejące SQL
deduplikacji z parametrami określonymi w serwisie i zapisujemy to
ograniczenie. Wariant tekstowy nie ma ustalonych parametrów aplikacji.
`idx_offers_embedding` z próby 07B należy do `job_offers`. W tym pomiarze
sprawdzamy osobny HNSW `vector_cosine_ops` na `vector_store.embedding` (1024D).
Powiąż obraz wybrany do przyszłego wdrożenia z przeanalizowanym commitem.
Jeżeli ma inne ścieżki wyszukiwania, uwzględnij ich SQL przed odbiorem.

### Kryteria przed pomiarem

| Obszar | Warunek GO |
|---|---|
| Dane i konfiguracja | Ten sam zweryfikowany dump V18 na obu kopiach, na PG17 migracja do V24. Zgodne liczby i hasze wierszy `vector_store` i `embedding_cache` w raportach 07B. Zgodne identyfikatory próbek, liczba wierszy przechodzących próg i minimalny dystans (tolerancja `1e-9`). PG17.10 / pgvector 0.8.2, w sesji `ef_search=200` i `iterative_scan=off`. |
| Pokrycie i plany | Po deduplikacji 16 wektorów z indeksowanej tabeli oraz co najmniej 32 z cache bez dokładnej kopii w tabeli, w tym przynajmniej 4 z wynikiem pod filtrem i 8 bez niego. We wszystkich planach wymuszonych operator korzysta z właściwego HNSW. W planach dokładnych brak HNSW. Dla zwykłego planera zapisać faktyczny wybór. |
| Jakość pod filtrem na PG17 | Recall@1 = 100% dla wejść, dla których dokładne SQL zwraca wiersz. We wszystkich trzech trybach liczba wyników zgodna z dokładnym SQL dla każdego wejścia, w tym 0 poniżej progu. Rozliczyć przypadki tuż przy progu i remisy. Każdy brak, nadmiar lub niezgodność blokuje odbiór. |
| Czas pod filtrem | W każdym z dwóch przebiegów PG17 i dla każdej grupy wejść p95 planowania plus wykonania ≤ 100 ms dla zwykłego planera oraz HNSW, maksimum ≤ 250 ms. Dla zwykłego planera dodatkowo p95 PG17 ≤ max(2 × p95 PG15, p95 PG15 + 15 ms). Jako p95 PG15 przyjmij wyższy wynik z dwóch prób dla danej grupy. |
| Zasoby i izolacja | Zero OOM, restartów, błędów i przekroczeń timeoutu. W próbkach host ma co najmniej 1280 MiB dostępnej pamięci, użycie swapu nie rośnie. Kontenery mieszczą się w 384 MiB i limicie 0,75 CPU. Brak incydentów produkcyjnych podczas próby. |

Top 1 jest decyzją binarną, dlatego wymagamy pełnego pokrycia wyników
oraz Recall@1 równego 1. Limity czasu to budżet pojedynczego SQL na TS-451,
z niewielkim marginesem względnym dla krótkich zapytań. Czasy z bazy nie
obejmują JDBC, puli połączeń ani modelu. Jeśli zbiór wejść nie daje
wymaganego pokrycia, wynik jest nierozstrzygający. Zarchiwizowane wektory
mają wspólny wymiar, a kopia może zawierać dane z różnych wersji modelu.
Wnioski dotyczą zgodności między bazami na zachowanych danych, bez oceny
jakości modelu. Właściciel ustala dalszy sposób odbioru przy niedostatecznej
próbie lub niespójnej konfiguracji.

### Wykonanie na TS-451

1. Użyj [procedury 07B](#próba-przez-ssh-07b) z zatwierdzonego commitu
   07C.1. Na QTS pobierz również `vector-acceptance.sql` według instrukcji
   bez Git. Mechanizmy zastępujące `od` i `mkfifo` pozostają w `rehearse.sh`.
   Zacznij nową sesję. Przejdź `prepare`, `backup`, `verify`, `restore`,
   `migrate` i zatwierdź różnice po Flyway. Na źródle wykonuj wyłącznie
   odczyty przewidziane w 07B. Zweryfikuj miejsce na udziale i w magazynie
   Dockera. Wybierz godzinę przy typowym obciążeniu bez równoległych
   zadań administracyjnych i obserwuj produkcję.
2. Ustal wartość odniesienia `hnsw.ef_search` dla produkcyjnej roli i bazy PG15
   z konfiguracji wdrożenia lub w nowym połączeniu tej roli. Przed `SHOW`
   odczytaj operator, np. `SELECT '[1,0]'::vector <=> '[0,1]'::vector;`.
   Wartość domyślna w pgvector 0.5.1 to 40. Ustal, czy sesje aplikacji
   nadpisują ustawienie. Zapisz stwierdzoną wartość w protokole.
3. Uruchom dwa pomiary PG17. Zatrzymaj PG17 przed odtworzeniem kopii PG15.
   Uruchom dwa pomiary odniesienia. Podstaw ustaloną wartość `PG15_EF`.
   Skrypt zapisuje unikatowy katalog dla każdego podejścia.

   ```sh
   PG15_EF=40
   PG17_FIRST=$(sh infra/pg17/rehearse.sh vectors "$RUN")
   PG17_SECOND=$(sh infra/pg17/rehearse.sh vectors "$RUN")
   sh infra/pg17/rehearse.sh stop "$RUN"
   PG15_FIRST=$(sh infra/pg17/rehearse.sh vectors-reference "$RUN" "$PG15_EF")
   PG15_SECOND=$(sh infra/pg17/rehearse.sh vectors-reference "$RUN" "$PG15_EF")
   ```

   `vectors` sprawdza kontener, lokalny obraz, brak sieci i portów oraz
   mount z 07B. `vectors-reference` odtwarza ten sam dump w nowym kontenerze
   z obrazu źródła, bez sieci, na nowym anonimowym wolumenie. Przed pomiarem
   porównuje `restored.tsv` z `source.tsv`. Po zakończeniu usuwa własny
   kontener z wolumenem. Po twardym przerwaniu sprawdź nazwę projektu,
   etykietę `com.workdone.pg15.reference` i mount przed ręcznym usunięciem
   pozostałości. W obu przypadkach `ANALYZE` aktualizuje statystyki tylko
   na kopii. Same zapytania korzystają z jednej transakcji tylko do odczytu.
   Jej ustawienia wygasają z połączeniem.

   Do klastra PG17 dołącza wyłącznie Flyway z 07B. Pomiary wykonuje klient
   `psql` w kontenerze bazy. Nie uruchamiaj backendu, workera, proxy,
   harmonogramów, powiadomień ani usług AI. Nie podawaj produkcyjnego
   `.env`, sekretów integracji ani katalogu CV. W razie wzrostu swapu,
   spadku pamięci lub wpływu na produkcję przerwij próbę i sprawdź raport.
4. Odczytaj ustawienia, rozkład filtra, wyniki, plany i podsumowania.
   `measurement.ok` potwierdza zakończenie SQL. Wynik odbioru zapisz
   osobno. Katalogi raportów zawierają dane pochodzące z produkcji.
   Przechowuj je z ograniczonym dostępem i publikuj wyłącznie agregaty.

   ```sh
   for report in "$PG17_FIRST" "$PG17_SECOND" "$PG15_FIRST" "$PG15_SECOND"; do
     test -f "$report/measurement.ok"
     grep -E 'NOTICE:  (settings|corpus|summary) ' "$report/queries.log"
     cat "$report/postgres.timing"
   done
   ```

   `input` zawiera identyfikator wektora, liczbę kandydatów pod filtrem
   oraz dystans najbliższego. `result` pokazuje liczbę wyników i zgodność
   dla danego wejścia. Porównaj `input` między wersjami, z dopuszczalną
   tolerancją dystansu. `plan` to pierwszy z trzech
   `EXPLAIN (ANALYZE, BUFFERS, TIMING OFF, SETTINGS, FORMAT JSON)`
   po jednym wykonaniu rozgrzewającym na wejście i tryb. Sprawdź
   `Index Name`, `Rows Removed by Filter`, bloki odczytane i trafienia
   w bufor. Dla rozkładu czasu użyj `summary` oraz próbek zasobów
   w `postgres.samples`. W raporcie pokaż wiersze z zerową liczbą
   kandydatów, trafienia tuż przy progu i rozkład liczby wyników przed
   filtrem i po nim. Sprawdź liczbę pustych wektorów i brakujących
   identyfikatorów w `corpus`. Wyjaśnij anomalie przed akceptacją.

Próba wybiera wektory deterministycznie po skrócie z zapisanej reprezentacji.
Wektory z tabeli indeksowanej ćwiczą łatwe trafienia, także duplikaty
wektorów. Wektory z cache ćwiczą zapytania bez identycznego wektora
w indeksie. Zero i NULL nie wchodzą do próbki wejść. Filtr na tabeli
wyników pozostaje identyczny jak w kodzie, także dla historycznych wierszy.
Recall@1 liczymy na wejściach z dokładnym trafieniem. Dla remisu akceptujemy
inny identyfikator oferty, jeżeli jego odległość mieści się w `1e-9` od
dokładnego minimum i spełnia filtr. Puste wyniki podlegają kontroli
kompletności, a w podsumowaniu bez trafień Recall@1 ma wartość `null`.
Wariant bez filtra, z tym samym operatorem i limitem, służy wyłącznie
do oceny wpływu progu. Jest raportowany osobno.

Tryb `exact` wyłącza skany indeksowe. `planner` zachowuje ustawienia
planera klienta. `hnsw` wyłącza preferencję dla skanu sekwencyjnego
i sprawdza obecność HNSW w każdym planie. Jeżeli zwykły planer wybiera
inne skanowanie, odczytaj jego wyniki i czasy. W protokole odnotuj, kiedy
zachowanie HNSW potwierdza tylko przebieg wymuszony.

## Przełączenie produkcji (07C)

1. Zakończ [odbiór 07C.1 na QNAP](#odbiór-zapytań-wektorowych-07c1)
   i uzgodnij okno, zakres testów i limit przerwy. Zmierz czas odtworzenia
   i sprawdź, czy w oknie mieści się rollback. Zapisz wersje, digesty
   oraz ścieżki ze źródła, zatwierdź obraz backendu i przygotuj prywatną
   kopię konfiguracji Compose. Zapewnij możliwość odcięcia wszystkich
   piszących klientów, proxy i wejść Discorda. Przećwicz odtworzenie
   punktu sprzed przełączenia i obsługę zmian po przełączeniu.
2. Wstrzymaj wejścia, harmonogramy, integracje i przyjmowanie decyzji.
   Zaczekaj na zakończenie wysyłek i zapis ich wyników. Odnotuj
   aktywne lease, AI `RESERVED/SENDING/UNKNOWN` i outbox
   `CLAIMED/SENDING/UNKNOWN/DEAD_LETTER`. Przypisz odpowiedzialność
   za rozliczenie operacji o nieznanym skutku. Zatrzymaj wszystkie procesy
   zapisujące, potwierdź brak ich sesji i wykonaj finalny backup oraz raport
   z nowej sesji. Zachowaj źródło PG15 odcięte od zapisów przez całe okno.
   Oznacz finalne archiwum, checksumę i raport jako punkt porównania.
   Zapisz UTC oraz LSN zamrożonego źródła dla późniejszej diagnostyki.
3. Powtórz restore i Flyway na świeżym PGDATA 17. Zatwierdź oba porównania
   i zachowaj raporty jako punkt odniesienia do późniejszego uzgodnienia.
   Powtórz odbiór wektorowy na finalnej kopii pod nazwą `workdone_rehearsal`
   przed dopuszczeniem zapisów i zmianą nazwy bazy. Po zakończeniu
   pomiarów PG15 uruchom na czas konfiguracji ten sam odizolowany
   kontener PG17 po potwierdzeniu jego ID, mountu i braku sieci.
   Potwierdź produkcyjne role, ACL i konfigurację bazy. Baza próby nazywa
   się `workdone_rehearsal` i ma losowe hasło. Jeśli używasz jej PGDATA,
   zmień nazwę bazy z połączenia do `postgres` oraz ustaw hasło przez
   `\password`, przy odciętym ruchu aplikacji. Możesz także przeprowadzić
   równoważny finalny restore pod właściwą nazwą i rolą. Samo ustawienie
   `POSTGRES_DB` i `POSTGRES_PASSWORD` w Compose nie zmieni klastra.
   Na docelowej bazie PG17 skonfiguruj `hnsw.ef_search=200`
   i `hnsw.iterative_scan=off` w zakresie roli aplikacji i bazy
   poleceniami `ALTER ROLE rola IN DATABASE baza SET hnsw.ef_search = 200`
   oraz `ALTER ROLE rola IN DATABASE baza SET hnsw.iterative_scan = off`.
   Zweryfikuj oba ustawienia z nowego połączenia logującego się jako
   aplikacja. Odtwórz pulę połączeń. Zapisz wartości i plan testowego
   zapytania w protokole.
4. Zatrzymaj kontener próbny przed podpięciem PGDATA do innego kontenera.
   Po zakończeniu odczytów źródła zatrzymaj też zweryfikowany kontener
   PG15. `deploy.sh --check` odrzuci działającą bazę ze starym mountem
   lub działający kontener legacy z obcego projektu.
   W prywatnej konfiguracji produkcyjnej wskaż **nowy** PGDATA, dokładny
   obraz PG17 i zatwierdzony backend. Sprawdź blokadę ruchu i zewnętrznych
   usług przed uruchomieniem backendu.
   Ustaw harmonogramy na `-`, wyłącz dostawców, trasy i dispatcher
   Discorda, wyzeruj budżet AI oraz odłącz opcjonalnego workera. Uruchom
   `infra/deploy.sh --check` i postępuj według
   [wdrożenia](../DEPLOYMENT.md#przełączenie-i-weryfikacja).
   Sprawdź konfigurację efektywną, w tym ustawienia odczytane z bazy. Przy
   wyłączonym ruchu sprawdź health, walidację Flyway, role i ścieżki,
   kluczowe odczyty oraz zasoby. Jeśli wykonasz zapis lub wysyłkę testową,
   zapisz go w rejestrze przełączenia. Włącz wejścia oraz wysyłki stopniowo,
   po uzgodnieniu nierozstrzygniętych operacji. Zapisz godzinę UTC pierwszego
   dopuszczonego zapisu i pierwszego zewnętrznego skutku.

### Rollback

**Przed wznowieniem zapisów i zewnętrznych efektów** odetnij nowy backend,
zatrzymaj jego usługi i przywróć konfigurację z dokładnymi obrazami oraz
ścieżką starego PGDATA. Uruchom poprzednie usługi i potwierdź wersję,
stan aplikacji i kolejki przed otwarciem wejść. Zachowaj klaster PG17
i wszystkie kopie.

**Po wznowieniu zapisów lub wysyłek** zamknij wejścia, zatrzymaj
piszących i wysyłających klientów, zabezpiecz osobną kopię aktualnego PG17,
raporty oraz logi operacji od czasu przełączenia. Wyznacz punkt
zamrożenia PG17 przez UTC, LSN i checksumę kopii. Stary PGDATA nie zawiera
tych zmian. Bezpośrednie odtworzenie dumpa z 17 do 15 nie stanowi ścieżki
wycofania. Najpierw rozważ naprawę na PG17 albo odtworzenie do kolejnego
klastra PG17. Jeżeli powrót na PG15 jest konieczny, przed przywróceniem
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
