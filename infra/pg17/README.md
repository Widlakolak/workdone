# PostgreSQL 15 → 17 na QNAP TS-451

07A przygotowuje próbę logiczną. 07B obejmuje odtworzenie i odbiór na QNAP.
Przełączenie produkcji wymaga osobnego okna i decyzji właściciela.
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

Otwórz sesję SSH na koncie administracyjnym NAS-a. Użyj zatwierdzonego
checkoutu z 07A. Polecenia wymagają POSIX `sh`, Docker Compose v2 oraz
dostępu do Container Station przez lokalne `unix:///var/run/docker.sock`.
Ustaw `set -e` w sesji lub przerwij po każdym błędzie.

```sh
ssh TWOJE_KONTO@ADRES_QNAP
cd /bezwzgledna/sciezka/do/checkoutu-workdone
git rev-parse HEAD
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
obraz PG17 i przygotuj lokalny obraz backendu z zatwierdzonym kodem 07A
według [instrukcji budowania obrazu](../PERSISTENCE.md#testy).
Możesz go zbudować na osobnej maszynie Linux/amd64, przenieść przez
`docker save` i załadować przez `docker load`. Zachowaj bieżące obrazy
źródłowe. Narzędzie używa lokalnych obrazów i zapisuje identyfikator obrazu
backendu w sesji.

```sh
umask 077
PARENT='/rzeczywisty/prywatny/katalog-na-probe'
BACKEND_IMAGE='dokladny-lokalny-obraz-backendu-z-07a'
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
du -sk "$RUN/pgdata" "$RUN/workdone.dump"
```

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

## Przełączenie produkcji po pozytywnym 07B

1. Uzgodnij okno, zakres testów i limit przerwy. Zapisz wersje, digesty oraz
   ścieżki ze źródła, zatwierdź dokładny obraz backendu i przygotuj prywatną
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
3. Powtórz restore i Flyway na świeżym PGDATA 17. Zatwierdź oba porównania
   i zachowaj raporty jako punkt odniesienia do późniejszego uzgodnienia.
   Potwierdź produkcyjne role, ACL i konfigurację bazy. Baza próby nazywa
   się `workdone_rehearsal` i ma losowe hasło. Jeśli używasz jej PGDATA,
   zmień nazwę bazy z połączenia do `postgres` oraz ustaw hasło przez
   `\password`, przy odciętym ruchu aplikacji. Możesz także przeprowadzić
   równoważny finalny restore pod właściwą nazwą i rolą. Samo ustawienie
   `POSTGRES_DB` i `POSTGRES_PASSWORD` w Compose nie zmieni klastra.
4. Zatrzymaj kontener próbny przed podpięciem PGDATA do innego kontenera.
   W prywatnej konfiguracji produkcyjnej wskaż **nowy** PGDATA, dokładny
   obraz PG17 i zatwierdzony backend. Sprawdź `infra/deploy.sh --check`
   i postępuj według [wdrożenia](../DEPLOYMENT.md#przełączenie-i-weryfikacja).
   Przy wyłączonym ruchu sprawdź health, walidację Flyway, role i ścieżki,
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
raporty oraz logi operacji od czasu przełączenia. Stary PGDATA nie zawiera
tych zmian. Bezpośrednie odtworzenie dumpa z 17 do 15 nie stanowi ścieżki
wycofania. Najpierw rozważ naprawę na PG17 albo odtworzenie do kolejnego
klastra PG17. Jeżeli powrót na PG15 jest konieczny, przed przywróceniem
ruchu przeprowadź uzgodnienie i sprawdź je na kopii PG15 zgodnej z jego
wersją schematu.

Ustal wszystkie dodane, zmienione i usunięte rekordy od finalnego backupu,
zależności i wartości sekwencji. Uzgodnij importy, rewizje, decyzje,
profile, konfigurację, rozliczenia AI, okna dostawców, outbox i rejestr
interakcji. Przenieś zgodne zapisy kontrolowanymi, idempotentnymi operacjami,
zachowując powiązania. Dla danych bez odpowiednika w starym schemacie
uzgodnij sposób przechowania i dalszej obsługi. Rozlicz zewnętrzne skutki
według identyfikatorów wiadomości i potwierdzeń dostawców. Nie wysyłaj
ponownie operacji `UNKNOWN` ani `SENDING` tylko na podstawie stanu starej
bazy. Uzgodnij z właścicielem ewentualne świadome pominięcia i zapisz
decyzję. Otwórz ruch dopiero po uzgodnieniu danych, zabezpieczeniu przed
duplikatami i akceptacji wyniku przez właściciela.
