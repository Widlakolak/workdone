# Wdrożenie WorkDone na QNAP

WorkDone działa jako osobny projekt Compose z backendem i PostgreSQL/pgvector.
PostgreSQL jest wyłącznie w wewnętrznej sieci projektu. Żadna usługa nie
publikuje portu na hoście. Opcjonalny plik `docker-compose.proxy.yml` dołącza
wyłącznie backend do istniejącej sieci reverse proxy i nadaje mu alias
`workdone-backend`. Istniejący proxy może kierować ruch na
`workdone-backend:8080`. Zmiany Nginx i Cloudflare wykonuje właściciel w
osobnym oknie. Kafka została usunięta, ponieważ aplikacja nie ma producenta,
konsumenta ani listenera Kafka.

## WorkDone 1.0 z V28 do V33

To instrukcja na okno wdrożeniowe. Testy lokalne na PG17 nie obejmują
skrzynki produkcyjnej ani rzeczywistej dostawy na Discord.

1. Zapisz digest działającego obrazu, kopię Compose i prywatną kopię
   `.env`. Sprawdź stan outboxu w `GET /api/admin/notifications`.
   Rozlicz próby UNKNOWN przed zmianą formatu wiadomości. Wstrzymaj
   harmonogramy, poczekaj na koniec importu i wysyłek, zatrzymaj backend.
   Wykonaj [backup i próbne odtworzenie](#kopia-zapasowa-przed-zmianą-usług).
   Skopiuj też katalog CV i cały `WORKDONE_GMAIL_HOST_CURSOR_DIR`.
   Zachowaj osobno token Gmail i dotychczasowy alias skrzynki.
2. Ustaw `WORKDONE_BACKEND_IMAGE` na opublikowany obraz z wybranego SHA.
   Zachowaj PGDATA, wersję PostgreSQL, ustawienia proxy i aktywne źródła.
   Na pierwszy start ustaw `WORKDONE_DISCORD_DISPATCHER_ENABLED=false`
   i `WORKDONE_GMAIL_LEADS_ENABLED=false`. Na czas kontroli można ustawić
   `WORKDONE_INGESTION_CRON`, `WORKDONE_DIGEST_CRON` i `WORKDONE_GMAIL_CRON`
   na `-`. Włączone trasy mogą nadal rezerwować wiadomości.
3. Dla Gmail zachowaj `WORKDONE_GMAIL_SOURCES`, `WORKDONE_GMAIL_MAILBOX_KEY`,
   `WORKDONE_GMAIL_HOST_TOKEN_FILE` i zapisywalny katalog kursorów.
   Ustaw w powłoce `export WORKDONE_USE_GMAIL=true` przed każdym wywołaniem
   skryptu. Zachowaj `WORKDONE_USE_PROXY=true`, jeśli instalacja używa proxy.
   Uruchom `sh infra/deploy.sh --check`, a po poprawnej kontroli
   `sh infra/deploy.sh --backend-only`. Uruchom tylko jeden backend.
4. Sprawdź health i historię Flyway. Oczekiwane kolejne migracje to V29
   (obserwacje), V30 (statystyki Gmail), V31 (wybór CV), V32 (data odbioru
   i dostawa leada) i V33 (decyzje Discord). Porównaj liczbę ofert, decyzje,
   aktywną konfigurację STRUCTURED_V1 i zatwierdzoną wersję kandydata z kopią.
   Sprawdź klasyfikację dokumentów w `GET /api/profile/documents/application`.
   Numer CV liczy pozycje tej listy od 1 w chwili wyboru. Po zmianie plików
   sprawdź rewizję w `cv_snapshot` przez `GET /api/admin/notifications/{id}`.
   Admin API wymaga `X-WorkDone-Owner-Token`.
5. Przywróć harmonogramy. Sprawdź dozwolone trasy profili, kanały i limity.
   Dla przycisków skonfiguruj bota, `DISCORD_TOKEN`, `DISCORD_CHANNEL_ID`,
   `DISCORD_PUBLIC_KEY`, `DISCORD_OWNER_ID`, `DISCORD_GUILD_ID`,
   `DISCORD_INTERACTION_CHANNEL_ID` i podpisany callback
   `POST /api/discord/interactions`. Włącz `DISCORD_INSTANT_ENABLED=true`
   i `DISCORD_DIGEST_ENABLED=true`. Sprawdź kolejkę przed włączeniem
   `WORKDONE_DISCORD_DISPATCHER_ENABLED=true`. Zmiany środowiska zastosuj
   ponownie przez `--check` i `--backend-only`.
6. Porównaj przyrosty `gmail_import_stats` z raportami importu. Sprawdź
   wznowienie każdego źródła po restarcie. Nie kasuj kursorów. Zakończony
   skan usuwa plik kursora, a zgodny starszy format obsługuje importer.
   Po potwierdzeniu importu włącz `WORKDONE_GMAIL_LEADS_ENABLED=true`
   i ponownie odtwórz backend. [Zasady selekcji](EMAIL-INGESTION.md#leady-gmail-na-discordzie).
7. Odbierz rzeczywiste INSTANT, DIGEST i osobny lead. Sprawdź link, CV,
   braki i numerację. Dla różnych ofert zapisz Aplikowano i Odrzuć.
   Po restarcie i kolejnym imporcie sprawdź SENT, brak duplikatów
   i zachowanie decyzji. Brak kwalifikującej się oferty pozostawia odbiór
   danej trasy otwarty. Nie obniżaj progów na potrzeby odbioru.

**Rollback.** Zatrzymaj backend i zabezpiecz bieżącą bazę oraz kursory.
Po migracji odtwórz V28 w osobnej bazie, przywróć zgodny obraz, konfigurację
i kursory z tej samej kopii. Nie cofaj wpisów Flyway ręcznie. Przed ponowną
aktywacją uzgodnij późniejsze decyzje i dostawy, także UNKNOWN. Kopia V28
nie zawiera zapisów po przełączeniu. Gdy nie można ich bezpiecznie uzgodnić,
pozostaw dispatcher wyłączony i przygotuj poprawkę na aktualnym schemacie.

### Ręczna ponowna ocena

- `GET /api/admin/assessments/review?limit=10` zwraca MISSING i STALE
  dla bieżących rewizji z opisem, bez decyzji i bez trwającego przetwarzania.
  Dodaj `includeCurrent=true`, żeby zobaczyć też CURRENT. Limit wynosi 1-20.
  Następna strona używa `before` z ostatnim numerem rewizji.
- `POST /api/admin/assessments/{offerId}/revisions/{offerRevision}/reassess`
  zapisuje jedną ocenę MANUAL na aktywnych wersjach. Zmiana rewizji,
  aktywacji lub gotowa aktualna ocena blokuje zapis (409).
  Wynik jest w historii i podglądzie. Wskaźnik oceny automatycznej,
  decyzja, blokady oraz outbox pozostają bez zmian. Nie trzeba wywoływać
  `requeue`. Podgląd nie sprawdza dostępności ogłoszenia na portalu.

## Przygotowanie i kontrola zgodności

1. Zweryfikuj Docker Compose v2 z obsługą `config --environment` i
   `up --wait`. Obrazy CI są budowane dla `linux/amd64`. Zgodność z
   Container Station, uprawnienia udziałów i działanie limitów cgroups
   sprawdź na swoim NAS-ie. Testy wykonano na odizolowanym środowisku Linux.
2. Przygotuj katalog konfiguracji z dwoma plikami Compose, skryptem
   `deploy.sh` i prywatnym `.env`. Skopiuj `.env.example` przy
   `umask 077` i ustaw prawa `0600`. Katalogi danych PostgreSQL i CV
   pozostają poza checkoutem. Podaj ich istniejące bezwzględne ścieżki.
   Pokazane ścieżki QNAP odpowiadają poprzedniemu plikowi Compose.
3. PostgreSQL nadal montuje katalog pod `/var/lib/postgresql/data`.
   Skrypt czyta `PG_VERSION` z katalogu hosta, a gdy nie może do niego
   wejść, korzysta z odczytu w istniejącym kontenerze WorkDone po
   potwierdzeniu etykiet i zgodności bind mountu. Nie zmieniaj praw PGDATA.
   Bez dostępu do katalogu i działającego kontenera kontrola jest blokowana;
   inicjalizacja wymaga dostępu z hosta.
   UID/GID backendu to `10001:10001`. Nadaj mu na QNAP prawa odczytu plików
   CV i przejścia przez katalogi za pomocą ACL. Montowanie jest tylko do
   odczytu, a symlinki do plików w katalogu CV są pomijane. Zachowaj
   właściciela i prawa katalogu PostgreSQL. Sekrety i CV pozostają poza
   kontekstem obrazu.
4. Sprawdź dokładne ścieżki, obraz, wersję PostgreSQL i rozszerzenia
   istniejącej instancji, używając nazwy jej kontenera zamiast zgadywać,
   czym był `latest`. Polecenia odczytują stan i nie wyświetlają
   środowiska kontenera:

   ```sh
   docker inspect --format '{{.Image}} {{range .Mounts}}{{println .Source .Destination}}{{end}}' "$OLD_DB"
   docker exec "$OLD_DB" postgres --version
   docker exec "$OLD_DB" psql -U "$DB_USERNAME" -d "$DB_NAME" -Atc \
     "SELECT extname, extversion FROM pg_extension WHERE extname IN ('vector', 'uuid-ossp');"
   docker exec "$OLD_DB" psql -U "$DB_USERNAME" -d "$DB_NAME" -Atc \
     'SELECT version, success FROM flyway_schema_history ORDER BY installed_rank;'
   ```

Ustaw `WORKDONE_POSTGRES_IMAGE` na digest **tego samego zgodnego obrazu**,
najlepiej już działającego na NAS-ie. Jeśli starego obrazu nie ma w rejestrze,
możesz wskazać jego lokalny identyfikator `sha256:…`. Zachowaj ten obraz lokalnie.
Skrypt porównuje major binariów z `PG_VERSION` przed zmianą usług. Major musi
być zgodny. Migracje wymagają `uuid-ossp` oraz pgvector z obsługą HNSW
(pgvector 0.5.0 lub nowszy). Test nowej instalacji używał PostgreSQL 17 z
pgvector 0.8.2, przypiętym digestem
`pgvector/pgvector@sha256:feb68f4f15446397d8cac7f4fe48fe4586de83160d1fc48b46283312d1a33966`.
Dla istniejącego klastra wybierz obraz zgodny z jego majorem. Test skryptu
obejmuje też PostgreSQL 15.4 z pgvector 0.5.1 oraz przejścia V6 → V7 → V8 → V9.
Przed wdrożeniem V9 sprawdź [warunki migracji i rollbacku](PERSISTENCE.md).
Przy braku historii Flyway albo starszych danych z niepustymi
wektorami 768D w V1/V2 najpierw sprawdź migrację na odtworzonej kopii. Profil
produkcyjny odrzuca schemat bez historii Flyway zamiast tworzyć w nim
automatyczny baseline.

## Ustawienia i sekrety

W `.env` wymagane są oba obrazy i katalogi, `DB_NAME`, `DB_USERNAME`,
`DB_PASSWORD` oraz `WORKDONE_OWNER_TOKEN`. Zachowaj nazwę bazy i rolę z
istniejącej instalacji. Wpisy `POSTGRES_*` mają skutek inicjalizacyjny tylko
dla świeżej bazy. Zmiana `DB_PASSWORD` w pliku sama nie zmienia hasła
istniejącej roli. Ponieważ poprzedni Compose zawierał jawne hasło bazy,
zmień je interaktywnie w PostgreSQL przed dopuszczeniem ruchu i zaktualizuj
plik `.env`. Przechowuj go poza współdzielonymi udziałami. Token właściciela
powinien być losowy i mieć 32–128 znaków base64url. Nie zapisuj tokenów ani
URL-i webhooków w historii poleceń, logach proxy lub zgłoszeniach.

Compose ustawia `DB_HOST=postgres-workdone`, `DB_PORT=5432` oraz stałą
ścieżkę `WORKDONE_PROFILE_DIRECTORY` wewnątrz kontenera. Zmienne Discorda i
dostawców ofert są opisane w [szablonie](.env.example). Domyślnie wysyłka
Discord i wszystkie źródła są wyłączone. Po włączeniu RSS można osobno
włączyć lub wyłączyć We Work Remotely i Remote OK. Zobacz
[ustawienia i diagnostykę](../ReadME.md#źródła-i-diagnostyka). Aby przyjmować akcje Discord,
skonfiguruj publiczny klucz aplikacji i identyfikatory właściciela, gildii
oraz kanału interakcji. Kanał wysyłki bota ma osobny identyfikator.
Przekaż callback przez TLS bez zmiany treści i nagłówków podpisu.
Import i decyzje edytują prywatną odpowiedź interakcji przez `discord.com`.
Panel z formularzem opisano w [instrukcji ręcznego importu](MANUAL-IMPORT.md#import-i-decyzje-w-discordzie).
Ruch do tras administracyjnych ogranicz do zaufanych klientów. Health ujawnia sam
status.

Freelancehunt wymaga `WORKDONE_FREELANCEHUNT_ENABLED=true`,
`WORKDONE_FREELANCEHUNT_ACCESS_CONFIRMED=true`, sekretu
`FREELANCEHUNT_API_TOKEN` i jawnego filtra `WORKDONE_FREELANCEHUNT_SKILL_IDS`
w trybie legacy. Potwierdzenie obejmuje uprawnienia konta, warunki
automatycznego użycia, koszty i retencję. [Konfiguracja Freelancehunt](PROVIDERS.md#freelancehunt)

Tablice pracodawców można skonfigurować w `WORKDONE_EMPLOYER_CAREERS_BOARDS`.
Pobieranie wymaga `WORKDONE_EMPLOYER_CAREERS_ENABLED=true` i jawnego
włączenia oraz potwierdzenia zasad dostępu i retencji dla każdej tablicy.
Domyślna konfiguracja zawiera pustą listę. [Ustawienia i limity tablic](PROVIDERS.md#tablice-pracodawców)

Compose używa profilu `production`, budżetu `WORKDONE_OFFER_AI_MAX_ATTEMPTS=0`
oraz wyłącza Groq, Gemini, OpenRouter i OpenAI. Klucze, URL-e i modele eksperymentu nie
są przekazywane z `.env`. Nazwy zmiennych eksperymentu 05C.4 są w
[README](../ReadME.md#eksperymentalna-ocena-treści-ofert). Produkcyjny backend
korzysta z lokalnego scoringu i embeddingów. Harmonogramy można wyłączyć przez
`WORKDONE_INGESTION_CRON=-` lub `WORKDONE_DIGEST_CRON=-`.

## Kopia zapasowa przed zmianą usług

Utwórz prywatny katalog kopii poza PGDATA. Zrób kopię logiczną i sprawdź,
czy narzędzie odczytuje jej spis. W oknie przełączenia zatrzymaj wcześniej
tylko stary backend WorkDone, aby finalna kopia obejmowała ostatnie zapisy.

```sh
umask 077
docker exec "$OLD_DB" pg_dump -Fc -U "$DB_USERNAME" -d "$DB_NAME" > "$BACKUP/workdone.dump"
test -s "$BACKUP/workdone.dump"
docker exec -i "$OLD_DB" pg_restore --list < "$BACKUP/workdone.dump" > /dev/null
```

Sprawdź odtworzenie w pustej, odizolowanej bazie zgodnej wersji przed
przełączeniem. Uruchom tam `pg_restore --exit-on-error --no-owner --no-acl`
z właściwą rolą testową, sprawdź liczbę ofert, statusy, cache, rozszerzenia
i historię Flyway. Jeżeli używasz dodatkowych ról lub ACL, zachowaj ich
definicje osobno. Spis archiwum potwierdza jego odczyt, a próba odtworzenia
potwierdza przydatność kopii. Opcjonalną migawkę plików PGDATA wykonuj przy
zatrzymanej bazie. Zachowaj kopię na osobnym nośniku.

## Przełączenie i weryfikacja

Te polecenia zmieniają stan produkcji. Po sprawdzeniu kopii zatrzymaj **tylko**
zweryfikowane kontenery WorkDone starego projektu. Stary harmonogram
wdrożeniowy powinien przestać je uruchamiać. Nie wykonuj operacji na całym
współdzielonym projekcie. Stare kontenery i ich obrazy można zachować na
czas wycofania.

Ustaw `WORKDONE_BACKEND_IMAGE` na digest zatwierdzonego obrazu lub
`ghcr.io/widlakolak/workdone/backend:sha-<pełny-commit>`. Załaduj przypięty
obraz PostgreSQL lokalnie. Sprawdź konfigurację i uruchom projekt:

```sh
sh infra/deploy.sh --check
sh infra/deploy.sh
```

Opcjonalny [import Gmail](EMAIL-INGESTION.md#odbiór-na-qnap) wymaga
`WORKDONE_USE_GMAIL=true` przy każdym wywołaniu skryptu, również z
`--check` i `--backend-only`. Domyślnie plik Compose dla Gmaila jest pomijany.

Jeśli korzystasz z proxy, wpisz `WORKDONE_PROXY_NETWORK` i ustaw
`WORKDONE_USE_PROXY=true` przy każdym wywołaniu skryptu. Ścieżki można
nadpisać przez `WORKDONE_PROJECT_DIR` i `WORKDONE_ENV_FILE`. `--check`
sprawdza konfigurację, przypięcie obrazów, major i zajętość PGDATA.
Wykonuje próbę wersji obrazu w krótkotrwałym kontenerze bez danych i sieci.
Normalny start wymaga `PG_VERSION`. Wyłącznie dla świadomie przygotowanego,
pustego katalogu użyj `sh infra/deploy.sh --init-db`.

Skrypt pobiera tylko wybrany backend, operuje na dwóch usługach projektu
`workdone` i wymaga zdrowego stanu. Po starcie sprawdź przez zaufane TLS
`GET /actuator/health` (sam `status`), anonimowe
`GET /api/admin/config/status` (401) oraz tę samą trasę z nagłówkiem
`X-WorkDone-Owner-Token` (200). Przekaż nagłówek przez stdin zgodnie z
[README](../ReadME.md#sprawdzenie-i-wycofanie). Niepodpisany callback Discord
ma zwrócić 401. Po weryfikacji aktywuj pojedyncze źródło ofert albo dostawę
Discord, ponownie sprawdź konfigurację i zaktualizuj backend przez
`--backend-only`. Potwierdź kolejny cykl w logach WorkDone. Domyślny skan jest
co dwie godziny, a digest o 18:00 w strefie Europe/Warsaw.

Wstępne limity to 1 CPU i 640 MiB dla backendu, w tym sterta JVM 320 MiB,
oraz 0,75 CPU i 384 MiB dla bazy. Hikari ma pulę maksymalnie 4 połączeń;
PostgreSQL dopuszcza 20 połączeń i 64 MiB `shared_buffers`. Sprawdź
`docker stats --no-stream` dla identyfikatorów obu usług pod obciążeniem,
w tym podczas startu i migracji. To parametry startowe. Zużycie na QNAP
nie zostało zmierzone.

## Ręczna aktualizacja działającej instalacji

Pierwszy start V9 wymaga okna serwisowego. Zatrzymaj kontener poprzedniego
backendu WorkDone, wykonaj i zweryfikuj kopię V8, a następnie uruchom nowy
obraz. [Warunki przełączenia i wycofania V9](PERSISTENCE.md#v9-i-okno-przełączenia)

Po udanym sprawdzeniu obu wersji PostgreSQL publikacja z pushu na `main`
wczytuje dokładnie ten sam artefakt i weryfikuje ID obrazu. Kolejkowane
zadanie publikuje `sha-<pełny-commit>`. Tag `latest` aktualizuje tylko
commit nadal wskazywany przez `main`. Wdrożenie jest ręczne.

Zapisz dotychczasowy digest backendu do wycofania. Skopiuj bieżące pliki
Compose i skrypt WorkDone na NAS. Zachowaj istniejący `.env`, obrazy bazy,
katalog PGDATA i katalog CV.
Jeśli chcesz użyć ruchomego tagu, ustaw w `.env`:

```dotenv
WORKDONE_BACKEND_IMAGE=ghcr.io/widlakolak/workdone/backend:latest
```

```sh
sh infra/deploy.sh --check
sh infra/deploy.sh --backend-only
```

Zachowaj `WORKDONE_USE_PROXY=true` przy obu poleceniach, jeśli instalacja
korzysta z pliku proxy. Skrypt pobierze wybrany backend i poczeka na health.
Po aktualizacji sprawdź health, uwierzytelnienie i raport po pierwszym
skanie. Tag SHA lub digest pozwala powtórzyć konkretną wersję.

## Przełączenie konfiguracji V10

Przed pierwszym startem V10 zweryfikuj kopię V9 i zapisz bieżące ustawienia
legacy. Po starcie porównaj `/api/admin/config/status` z zapisanym stanem
przed wznowieniem ingestii. Obraz z PR #7 może odpowiadać na health przy
V10, ale zapisuje konfigurację tylko w pamięci. [Bootstrap i granica zgodności](PERSISTENCE.md#przełączenie-v9--v10)

## Przełączenie profilu kandydata V11

Przed pierwszym startem wykonaj i zweryfikuj kopię V10. Po aktualizacji
sprawdź health i odczyt `/api/profile/status` jako właściciel. Uruchom
skan pięciu dokumentów DOCX w istniejącym katalogu. Sprawdź liczbę
źródeł, status ekstrakcji, powtórzone pliki i szkic. Uzupełnij fakty
z fragmentów wymagających ręcznej oceny i jawnie zatwierdź gotowy szkic.
Po restarcie sprawdź numer aktywnej wersji, a w kolejnym cyklu ingestii
numer użytego profilu i wznowienie kolejki. Zachowaj katalog tylko do
odczytu i dotychczasowe ACL. [Polecenia właściciela](PERSISTENCE.md#api-właściciela)

Obraz z PR #8 może uruchomić się na V11 i zbudować profil bez zatwierdzenia.
Powrót do samego obrazu omija model V11. Preferowana jest poprawka do
przodu. Jeżeli potrzebny jest powrót do V10, odtwórz zweryfikowaną kopię
w osobnym klastrze i uzgodnij zapisy od chwili jej wykonania przed
przełączeniem. Test historyczny obejmuje taki restore oraz zapis
autoryzowanej decyzji obrazem z PR #8. Cofnięcie samego profilu odbywa
się przez aktywację wcześniejszej wersji w V11.

## Wycofanie

Po V9 backend z PR #5 może odpowiadać na health i nadal odrzucać zapisy.
Powrót do tego obrazu wymaga bazy V8 z osobno odtworzonej kopii. Po nowych
zapisach preferowana jest poprawka do przodu.

Jeśli poprzedni backend jest zgodny ze schematem, wpisz jego digest i uruchom
`sh infra/deploy.sh --backend-only`, z tą samą konfiguracją proxy.
Procedura zostawia kontener PostgreSQL i mount PGDATA w spokoju. Sprawdź
health i uwierzytelnienie ponownie. Jeżeli cofasz system przez granicę
niekompatybilnego schematu, odtwórz sprawdzoną kopię
do **nowego** klastra i dopiero potem przełącz konfigurację. Ustal, jak
zachować dane zapisane po wykonaniu kopii. Pozostaw oryginalny katalog
do wyjaśnienia różnic. Powrót do starych usług po pierwszym przełączeniu
wymaga najpierw zatrzymania nowego backendu i bazy, aby nie uruchomić dwóch
procesów PostgreSQL na tym samym katalogu. Zabezpiecz port i trasy starego
stacka przed jego ponownym udostępnieniem.

Do zwykłego wdrożenia nie używaj `down -v`, `--remove-orphans`,
`docker system prune`, globalnego czyszczenia obrazów ani usuwania PGDATA.

## Przełączenie powiadomień V22

1. Wstrzymuję skany i digest. Zatrzymuję wszystkie stare procesy po zakończeniu
   wysyłek. Zapisuję stan decyzji i powiadomień oraz wykonuję sprawdzoną kopię.
   Nie stosuję aktualizacji kroczącej. V22 blokuje starą rezerwację w bazie,
   ale nie zatrzyma HTTP rozpoczętego przed migracją.
2. Uruchamiam jeden nowy backend z `WORKDONE_DISCORD_DISPATCHER_ENABLED=false`.
   Sprawdzam Flyway, zachowanie historii i pusty outbox przed nowymi skanami.
   Nie ma bezpośredniej wysyłki rekomendacji. Włączone trasy mogą zapisywać
   nowe zamiary także podczas pauzy. `DISCORD_INSTANT_ENABLED` obejmuje
   również panel oczekujących i awaryjną rekomendację, a `DISCORD_DIGEST_ENABLED`
   steruje digestem. Wyłączenie trasy przy działającym dispatcherze anuluje jej zadania.
3. Dopiero po odbiorze trasy, potwierdzeniu właściwego kanału i kontroli
   [stanu kolejki](PERSISTENCE.md#odzyskiwanie-pojedynczej-wiadomości)
   włączam dispatcher i odtwarzam kontener. Obserwuję zaległości, cooldown,
   błędy, pamięć i CPU. Na kopii bazy pozostawiam dispatcher wyłączony.
4. Aby wstrzymać wysyłkę, wyłączam dispatcher i odtwarzam kontener. Zachowuję
   bazę V22 i rozliczam niepewne próby. Nie uruchamiam równolegle starego
   obrazu. Przed powrotem do kopii sprzed V22 uzgadniam decyzje i dostawy
   zapisane po jej wykonaniu, aby nie wysłać ich drugi raz.

## Odbiór dostawców i migracji do V25

Przed przełączeniem zapisać kopię bazy i odnotować aktywną konfigurację,
wersję profilu oraz stan kolejki. Historyczny odbiór objął V18 → V24.
Zakres tego odbioru kończył się na V25.
V14 dodaje SOLID.Jobs, a V15 Freelancehunt do
trwałych okien odpytywania. V16 dodaje harmonogram tablic pracodawców
i blokady poszczególnych originów ATS. V17 zapisuje partie ocen
i przypina je do rewizji ofert. V18 dodaje cache semantyczny, a V19 tabele
budżetu AI. V20 dodaje cache oceny ogłoszeń, a V21 audyt zwolnienia blokad.
V22 dodaje outbox rekomendacji Discord, V23 routing profili, V24 rejestr
interakcji, a V25 trwałą deduplikację alertów e-mail. Podczas testów migracji
dostawcy pozostają wyłączeni.
Odrębny odbiór MVP obejmuje parser CV w wersji
2, import ręczny, kwalifikację, kolejkę, powiadomienia i zużycie zasobów.
Rzeczywisty dostęp do Freelancehunt oraz wybranych tablic pracodawców,
odpowiedzi i warunki retencji podlegają potwierdzeniu podczas odbioru MVP.

Domyślna regresja CI i integracje backendu używają PG17.10 z pgvector 0.8.2.
[Ręczny wybór wersji](PERSISTENCE.md#testy) umożliwia też regresję Compose
na PG15.4, na obu wersjach lub osobną próbę lokalnej inferencji LEGACY na PG17.
07A zakończono, a [07B zaliczono na QNAP](pg17/README.md#wyniki-07b-z-14122026).
Po [NO-GO pierwszego odbioru z 14.12.2026](pg17/07C1-results.md)
zatwierdzono podział. [07C.1A](pg17/07C1A.md#raport-07c1a-na-qnap)
potwierdził odbiór PG17/V24 i `be75e31` na rzeczywistych danych QNAP.
Odbiór rozlicza efektywną konfigurację LEGACY, obserwację jednego cyklu
ingestion i udane odtworzenie PG15.4/V18 z archiwum na QNAP.
Scoring z gotowych wektorów i lokalna inferencja LEGACY na syntetycznej
bazie PG17/V24 mają odrębne zaliczone próby. Zależności biznesowych od
wyszukiwania nie wykryto w sprawdzonym zakresie.
[07C.2 zakończono 15.12.2026](pg17/07C2-results.md): produkcję uruchomiono na
PG17.10, pgvector 0.8.2, V24 i `be75e31`, dispatcher jest włączony.
Zachowano stary PGDATA i obrazy. Obowiązuje [procedura odzyskiwania po
wznowieniu zapisów](pg17/README.md#rollback), bez bezpośredniego downgrade.
Podczas przełączenia zastosowano kontrole przez Docker bez zmiany
uprawnień klastra. Po [warunkowym odbiorze 07C.3](pg17/07C3-results.md)
[odbiór 07C.4 na QNAP](pg17/07C3-results.md#odbiór-07c4-na-qnap)
potwierdził odczyt `PG_VERSION` przez kontener przy braku dostępu SSH do PGDATA.

**Nie usuwaj aktywnego PGDATA ani jego katalogów nadrzędnych podczas
sprzątania po migracji.** Produkcyjny klaster działa w katalogu
`stage07c2-preparation-*/workdone-pg17-*/pgdata`.

07C.1B pozostaje odłożony z
[pełnymi wymaganiami HNSW](pg17/README.md#kryteria-przed-pomiarem)
przed ewentualną aktywacją.
[Lista prób na QNAP](PROVIDERS.md#odroczony-odbiór-produkcyjny)


## Odbiór produkcyjny PR #73

[PR #73](https://github.com/Widlakolak/workdone/pull/73) naprawił automatyczny
zapis ocen `STRUCTURED_V1`. Mapper Jackson używany przez `AssessmentHistory`
nie obsługiwał typu `Instant` w diagnostyce semantycznej. Poprawka dodaje
`JavaTimeModule`, zapis dat w ISO 8601, diagnostykę bez treści ofert i wartości
SQL oraz regresję PostgreSQL obejmującą zapis i ponowienie po błędzie.

Commit scalający to `b97af2c353e970eec312885f3de174937bde0d84`.
[Verify and publish WorkDone #238 (run ID 50122244278)](https://github.com/Widlakolak/workdone/actions/runs/50122244278)
zakończył się sukcesem.

### Wdrożenie 17 grudnia 2026

- Backend na QNAP uruchomiono z obrazu o digescie
  `sha256:6a9711754d6f1219328a7ea9cd0c7eaa589921f786ad023b20533c1510678fe3`.
- Kontener PostgreSQL nie został odtworzony ani zrestartowany. Potwierdzono
  poprawną migrację do Flyway V27 wprowadzoną przez [PR #72](https://github.com/Widlakolak/workdone/pull/72).
- Aktywna konfiguracja: revision 3, activation 4. Aktywny profil kandydata:
  version 1, activation 1. Health check zwrócił `UP`.

### Odzyskanie ofert 18 grudnia 2026

Błąd dotyczył 25 ofert Jobicy z rewizjami 1799-1823, pobranych 17 grudnia.
Istniejący mechanizm ponawiania automatycznie odzyskał 15 ofert. Dla 10,
które wyczerpały limit prób, użyto istniejącego endpointu
`POST /api/admin/assessments/{offerId}/revisions/{offerRevision}/requeue`.
Najpierw wznowiono jedną ofertę kontrolną, następnie pozostałe dziewięć.
Wszystkie żądania zwróciły HTTP 204. Powiadomienia dla odzyskiwanych ofert
pozostały wyłączone. Nie wykonywano ręcznych zmian danych w PostgreSQL.

Automatyczny cykl `STRUCTURED_V1` z 18 grudnia o 10:00 Europe/Warsaw
zakończył się o 09:00:07.736 UTC.

| Metryka | Wynik |
| --- | ---: |
| Odebrane | 96 |
| Zwrócone | 94 |
| Duplikaty | 94 |
| Nowe | 0 |
| Wznowione | 12 |
| Przetworzone | 12 |
| Błędy zapisu | 0 |
| Wywołania AI | 0 |
| INSTANT | 0 |

| Dostawca | Wynik cyklu |
| --- | --- |
| Jobicy | 50 ofert, 12 wznowionych i przetworzonych |
| We Work Remotely | 46 odebranych, 44 duplikaty, 2 pominięte |
| Jooble | 2 poprawne zapytania, 0 ofert |
| Remotive | Zapytanie pominięte z powodu `RATE_LIMIT_COOLDOWN` |

Końcowy odczyt PostgreSQL potwierdził odzyskanie 25/25 ofert. Każda miała
dokładnie jedną automatyczną ocenę i stan `FILTERED`. Wszystkie 10 ofert
poddanych requeue przetworzono przy pierwszej próbie po wznowieniu.
Nie stwierdzono powtórzonych automatycznych ocen dla tej samej kombinacji
oferty, rewizji, aktywacji konfiguracji, aktywacji profilu i wersji algorytmu.
Odzyskiwane oferty nie miały pozycji powiadomień, a notification outbox
był pusty.

| Stan `offer_lifecycle` | Liczba |
| --- | ---: |
| FILTERED | 839 |
| PROCESSED | 525 |
| UNKNOWN | 165 |
| Razem | 1529 |

Brak ofert `FAILED`, `PENDING` i `CLAIMED`. Historyczne oferty `UNKNOWN`
pozostawiono bez zmian.

### Regresja doboru CV 11C.1

| Oferta | Rewizja | assessmentId | Wynik | CV | Język CV |
| --- | ---: | ---: | --- | --- | --- |
| Tek Ninjas | 1702 | 1 | RECOMMENDED | `CV_PeterWied.pdf` | EN |
| PineQ | 1711 | 2 | RECOMMENDED | `CV_PeterWied.pdf` | EN |

Dwa zapytania dla PineQ zwróciły identyczną odpowiedź, z tym samym
identyfikatorem dokumentu i rewizją CV. Podczas regresji nie zmieniano
aktywnego profilu kandydata ani konfiguracji dopasowania.
Odbiór funkcjonalny 11C.1 pozostaje pozytywny.

### Pomiar zasobów QNAP 18 grudnia 2026

Trzy pomiary wykonano od 10:03:47 do 10:04:13 Europe/Warsaw na QNAP TS-451
z dwurdzeniowym Intel Celeron J1800, po zakończeniu ingestion.

| Wskaźnik | Odczyt |
| --- | --- |
| RAM ogółem | 7847 MiB |
| RAM w użyciu bez buforów i cache | 3349 MiB |
| RAM wolny po uwzględnieniu odzyskiwalnych buforów i cache | 4498 MiB |
| Użycie swap | 0 MiB |
| Load average | 1.41 / 1.58 / 1.61 |
| Backend WorkDone | Około 373 MiB przy limicie 640 MiB |
| PostgreSQL WorkDone | Około 54 MiB przy limicie 384 MiB |
| CPU backendu | Około 0,09% |

W tych pomiarach nie stwierdzono potrzeby zmiany limitów zasobów.

### Ograniczenia odbioru

- Nie potwierdzono wykonania logicznej kopii PostgreSQL bezpośrednio
  przed wdrożeniem PR #73.
- Brak automatycznych rekomendacji uniemożliwił produkcyjną weryfikację
  wysyłki powiadomienia dla zakwalifikowanej oferty.
- Pomiary wykonano po cyklu. Szczytowe obciążenie QNAP podczas ingestion
  pozostaje niezmierzone.
- Odbiór techniczny potwierdza działanie zapisu i ponawiania. Ocena jakości
  dopasowania pozostaje otwarta w [etapie 10A](ROADMAP.md#obserwacje-po-odbiorze-pr-73).

## Odbiór konfiguracji v4 19 grudnia 2026

Na QNAP potwierdzono PostgreSQL 17.10, Flyway V28 i aktywny profil
kandydata v2 (aktywacja 2). Konfigurację v4 zapisano o 13:54:49 UTC
bez aktywacji. Odczyt wszystkich dziewięciu efektywnych profili i
porównanie ustawień v3/v4 zaliczono. Następnie aktywowano v4
(aktywacja 5), bez restartu i wdrożenia obrazu. Osiem profili jest
włączonych, Other Income wyłączony. Tryb STRUCTURED_V1 i dotychczasowe
progi pozostały bez zmian. Szczegóły preferencji pozostają prywatne.

Ręczny cykl ofert i import Gmail uruchomiono z Discorda o 15:08
Europe/Warsaw. Ingestion zakończył się o 14:08:19 UTC.

| Dostawca | Odebrane | Duplikaty | Nowe |
|---|---:|---:|---:|
| RSS_AGGREGATOR | 44 | 42 | 0 |
| JOBICY | 50 | 50 | 0 |
| REMOTIVE | 0 | 0 | 0 |
| JOOBLE | 0 | 0 | 0 |

Łącznie 94 odebrane, 92 zwrócone i 92 duplikaty, zero błędów zapisu
i zero ocen AI. Remotive pominął próbę z powodu cooldown. Jooble wykonał
4 poprawne żądania, 48 pominięć i 4 deduplikacje zapytań. Rozkład
logicznych prób MAIN/MEDIUM wyniósł 1/3, bez Java Backend.
[Plan naprawy rotacji](ROADMAP.md#08ar1---naprawa-rotacji-i-budżetu-zapytań-do-wykonania).

Gmail: 23 nowe leady (LinkedIn 21, Indeed 2), 22 duplikaty, 2 konflikty
Indeed, 7 wiadomości bez leadów (5 Just Join IT, 2 LinkedIn).
Brak błędów pobierania. Leady nie są kompletnymi ofertami; konflikty
i wiadomości bez leadów wymagają analizy przed zmianą parsera.

| Pomiar RAM | Backend (limit 640 MiB) | PostgreSQL (limit 384 MiB) |
|---|---:|---:|
| Przed aktywacją (orientacyjnie) | 394 MiB | 110 MiB |
| Po aktywacji | 400,2 MiB | 111,3 MiB |
| Po ręcznym cyklu | 401 MiB | 114,6 MiB |

Health UP, oba kontenery healthy, brak pasujących WARN/ERROR/exception
w sprawdzonym wycinku logów od 13:59 UTC. CPU po cyklu: backend 0,08%,
PostgreSQL 0,37%. Pomiary nie obejmują szczytowego obciążenia.

Harmonogram produkcyjny: ingestion co 2 h, Gmail co 2 h z przesunięciem
15 minut, digest wyłączony, Freelancehunt interwał 120 minut.
Ostatni automatyczny cykl przed aktywacją zakończył się o 13:00 UTC.

Odbiór techniczny konfiguracji zaliczony. W chwili tego pomiaru automatyczny
cykl po aktywacji nie był jeszcze zweryfikowany. Późniejsze odczyty Jooble
oraz Jobicy potwierdziły automatyczne próby i 17 ocen w v4. Odbiór całego
harmonogramu, jakości i dostawy rekomendacji Discord pozostaje otwarty.
Nie ma podstaw do rollbacku na podstawie tych pomiarów. Rewizja v3
pozostaje dostępna do ponownej aktywacji w razie potrzeby.

### Diagnostyka odczytowa po aktywacji v4 (19 grudnia 2026)

Endpoint statusu potwierdził cykl MANUAL 14:08:15-14:08:19 UTC,
completed=true, konfigurację 4, profil kandydata 2, STRUCTURED_V1,
8 skonfigurowanych profili, brak oczekiwania na zatwierdzenie.
Nie oceniono żadnej oferty ani nie wykonano prób AI. Dispatcher aktywny,
wszystkie liczniki outbox 0, brak cooldown i potwierdzonych dostaw.
Od restartu odnotowano RATE_LIMIT_COOLDOWN: Jobicy 2, Remotive 9;
pozostałe liczniki tych dostawców 0. Nie jest to pomiar wyłącznie po v4.

Odczyt PostgreSQL w transakcjach READ ONLY: 1631 ofert (940 FILTERED,
526 PROCESSED, 165 UNKNOWN), 184 z przypisaną partią ocen, 1447 bez.
Historyczne partie v3/kandydat 1: 176 AUTOMATED NO_APPLICABLE_PROFILE,
7 EXCLUDED, 1 RECOMMENDATION oraz 2 MANUAL RECOMMENDATION.
Brak partii v4 w chwili pomiaru. Liczba partii nie jest miarą trafności.

| Dostawca aktualnej rewizji | Oferty | published_at | source_date | Publikacja 7 dni | Zapis rewizji 7 dni |
|---|---:|---:|---:|---:|---:|
| JOBICY | 845 | 845 | 845 | 540 | 540 |
| JOOBLE | 448 | 0 | 448 | 0 | 195 |
| UNKNOWN | 237 | 236 | 0 | 0 | 1 |
| RSS_AGGREGATOR | 84 | 84 | 0 | 5 | 5 |
| REMOTIVE | 17 | 2 | 17 | 0 | 4 |

Daty publikacji: job_offers 253/1631, aktualne rewizje 1167/1631.
Nie utożsamiać source_date z published_at bez sprawdzenia kontraktu.
545 ofert z datą publikacji w ostatnich 7 dniach: 363 bez partii
(357 FILTERED, 3 UNKNOWN, 3 PROCESSED), 175 NO_APPLICABLE_PROFILE,
6 EXCLUDED, 1 RECOMMENDATION. Próbka nie obejmuje Jooble bez dat publikacji
i nie potwierdza dostępności ogłoszeń.

Orientacyjne dopasowania tytułów w tej próbce: backend/Java 21,
full stack 11, integracja 4, support 7, QA 5, analityka 19,
AI training 1, freelance 1. Kategorie nakładają się.
Oznaczenia w tytułach: junior 5, mid 2, associate 15, senior/staff/principal/lead
188. Nie są to zweryfikowane poziomy doświadczenia. Przykłady fałszywych
dopasowań: Mid Market Account Executive, Associate Director,
Sr. Clinical Research Associate. Próbka tytułów i opisów Java zawiera
liczne stanowiska spoza docelowych ról. Full-Stack Engineer (Mid-Level)
jest kandydatem do kontrolowanego testu, nie potwierdzoną rekomendacją.

Do dalszej analizy: przyczyny FILTERED bez partii, stan UNKNOWN,
semantyka dat i wykorzystanie aktualnych rewizji przez pipeline.
Preferowany mały zestaw testów pozytywnych i negatywnych zamiast
masowego ponownego scoringu; zakres i wykonanie wymagają uzgodnienia.
Nie zmieniono danych, konfiguracji ani limitów AI.

### Diagnostyka leadów Gmail (19 grudnia 2026)

Wszystkie 763 leady mają stan UNVERIFIED_INCOMPLETE. Tabela leadów
nie zawiera daty publikacji ani pełnego opisu. Liczniki dopasowań
poniżej dotyczą wyłącznie tytułów, kategorie mogą się nakładać.

| Dostawca | Leady | Java | Backend | Full stack | Junior | Mid | Senior+ | Java Junior | Java Mid | Java bez Senior+ |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| LinkedIn | 280 | 118 | 39 | 10 | 44 | 6 | 26 | 17 | 4 | 95 |
| Indeed | 210 | 21 | 5 | 14 | 14 | 2 | 64 | 2 | 0 | 9 |
| No Fluff Jobs | 207 | 24 | 1 | 16 | 0 | 2 | 81 | 0 | 2 | 9 |
| Just Join IT | 66 | 25 | 1 | 9 | 10 | 1 | 3 | 4 | 0 | 23 |
| Razem | 763 | 188 | 46 | 49 | 68 | 11 | 174 | 23 | 6 | 136 |

Wszystkie leady mają niepusty tytuł. LinkedIn: 182/280 z firmą
i 182/280 z lokalizacją; pozostałe źródła mają komplet tych pól.
334 rekordy wiadomości: 192 PARSED, 142 NO_LEADS. 1303 wystąpienia
leadów: 763 wstawione, 520 duplikatów, 20 konfliktów. NO_LEADS
nie jest automatycznie błędem parsera. Jeden rekord nfj_lead_handoff
nie potwierdza jeszcze skutecznego wzbogacenia.

Wyniki uzasadniają analizę przyspieszenia 09B względem 10B.R,
z zachowaniem niezbędnych zależności ekstrakcji. LinkedIn ma największy
wolumen Java, Just Join IT największy udział Java bez oznaczeń Senior+
(23/25). NFJ jest kandydatem do pierwszej próby technicznej ze względu
na istniejący handoff. Kolejność implementacji pozostaje do uzgodnienia
po sprawdzeniu kontraktów i dostępności źródeł. Nie znamy wieku,
dostępności ani faktycznego dopasowania leadów; nie porównujemy ich
bezpośrednio z siedmiodniową próbką pełnych ofert. Brak oznaczenia
Senior+ nie potwierdza poziomu Junior/Mid.

### Przypadek regresyjny NFJ handoff i ekstrakcji wymagań

Jedyny rekord nfj_lead_handoff z 18 grudnia 2026, 14:16:43 UTC,
wiąże lead z ofertą Fullstack Developer (Java + Angular), rewizja 1902.
Aktualna rewizja: provenance PROVIDER, opis 1049 znaków, brak
ingestion_provider i published_at. Stan FILTERED. Ocena AUTOMATED
z 14:18:30 UTC, konfiguracja 3, kandydat 1, NO_APPLICABLE_PROFILE.
Rola FULL_STACK_DEVELOPER rozpoznana, profil Full Stack był nieaktywny.
Semantyka DISABLED. Nie wykonano ponownej oceny v4.

Porównanie zapisanego opisu z historycznym summary potwierdza braki
ekstrakcji: opis podaje Mid, minimum 5 lat tworzenia oprogramowania,
minimum rok w drugim obszarze backend/frontend, Java 8 lub 17,
Spring Boot, Angular 15, Nx, NgRx, mikrofrontendy, Bitbucket,
Jenkins, Sonar, Kubernetes, ELK i płynny angielski. Wymienia również
osobną listę technologii mile widzianych oraz obowiązki. Tech_stack
zawiera java, spring, spring boot, sql, kubernetes, angular.
Summary zawiera tylko wymagane JENKINS i KUBERNETES, seniority UNKNOWN,
puste experience, languages i responsibilities, cztery niejednoznaczne
linie. Nie jest to dowód konkretnej przyczyny w kodzie ani pełnej
poprawności pozyskania oryginalnego ogłoszenia.

Przypadek do testów 10B.R: zachowanie roli, jawnego Mid, zakresu
doświadczenia, alternatyw wersji Java, wymaganych i preferowanych
technologii oraz języka. Osobno sprawdzić interpretację hybrydy 80/20
i alternatywnych miast. Oczekiwany wynik dopasowania zależy od dowodów
kandydata; nie wymuszać rekomendacji na podstawie samego tytułu.
Handoff potwierdzony dla jednego rekordu, nie potwierdza automatycznego
wzbogacania całego zbioru ani dostawy Discord. Brak zmian produkcyjnych.

### 15E.1 - Deduplikacja i ponowna ocena (analiza wstępna)

Kod wdrożonej wersji 1b1c1940: OfferIngestionOrchestrator,
OfferStore i JdbcOfferStore. Identyczna obserwacja zwraca UNCHANGED,
a orchestrator zwiększa licznik duplikatów. Ta ścieżka nie kolejkuje
ponownie oceny. Structured pipeline pobiera pracę przez claimPending
(partia 32, work_due_at, limit prób). Istniejące requeue(offerId,
revisionId) obsługuje UNKNOWN, FAILED, FILTERED i PROCESSED dla
aktualnej rewizji; ustawia PENDING, UNCLASSIFIED, attempts=0,
work_due_at, notifications_allowed=FALSE i zeruje wyniki punktowe.

Do dalszej analizy: wywołania requeue, aktywacja konfiguracji i
kandydata, aktualność partii ocen, zachowanie historii i decyzji
użytkownika, wszystkie ścieżki powiadomień oraz koszt AI. Nie
potwierdzono jeszcze braku innych mechanizmów automatycznej ponownej
oceny. Proponowany odbiór: ograniczona próbka aktualnych ofert,
bez ponownego pobierania, z kontrolą wersji i kosztu oraz bez
niezamierzonych powiadomień. Nie uruchomiono requeue ani scoringu.

### 15E.1B - Aktualność ocen i istniejące API

Kod wdrożony 1b1c1940: AssessmentHistory.current zwraca NONE, CURRENT
lub STALE. Porównuje rewizję oferty, konfigurację i jej aktywację,
wersję kandydata i jego aktywację. JdbcConfigurationStore.activateLocked
oraz przełączenie wskaźnika w JdbcCandidateStore nie kolejkują ofert.
Nie stwierdzono automatycznego requeue w tych operacjach; nie jest to
pełny audyt wszystkich wywołań i triggerów.

AssessmentController udostępnia GET /api/admin/assessments/{offerId}
oraz pod /{offerId}/revisions/{offerRevision}: POST preview
(configurationRevision, candidateVersion, semantic=false domyślnie),
POST evaluate (zapis ręcznej partii, bez semantyki), POST requeue
(konkretna rewizja, 204 lub 409) i GET cv-recommendation
(assessmentId, wymaga statusu RECOMMENDATION). Preview nie zapisuje
partii oceny; nie potwierdzono jeszcze wszystkich skutków ubocznych
ani kosztów. CV korzysta z wersji kandydata przypisanej do oceny
i dokumentów aplikacyjnych. Wykorzystać istniejące API i logikę
w 11C.2 zamiast powielać rekomendację CV.

Propozycja: najpierw kontrolowana próbka preview v3/v1 i v4/v2
na tej samej rewizji, następnie projekt selekcji aktualnych ofert
STALE/NONE z limitami i ochroną decyzji użytkownika oraz dostaw
Discord. Nie wykonywać masowego requeue przy aktywacji. Kolejność
i automatyzacja do uzgodnienia po analizie ekstrakcji i routingu.
Nie wywołano żadnego POST na produkcji.

### 15E.1C - Koszt i bezpieczeństwo ponownej oceny

StructuredMatching.preview wywołuje deterministyczny AssessmentEngine.evaluate
(structured-v8): ekstrakcja, applicability, eligibility, qualification,
scoring. Nie wywołuje semantic.evaluate ani enrich. Kontekst preview
ma null dla aktywacji i kursów walut, używa bieżącego czasu. Nie jest
więc pełnym odpowiednikiem automatycznego cyklu, szczególnie przy
przeliczaniu walut. semantic=true uruchamia odrębną ścieżkę semantyczną
z budżetem manualnym. Nie testowano kosztów na produkcji.

finishStructured dopisuje partię i aktualizuje wskaźnik bieżącej oceny.
saveManual dopisuje historię osobno. requeue wyłącza notifications_allowed,
a finish zachowuje to ograniczenie przez AND. ROUTING_ALLOWED wymaga
aktualnych rewizji i aktywacji, AUTOMATED, RECOMMENDATION oraz zgodnej
trasy. lockForDelivery dodatkowo wiąże element z rewizją, oceną, URL
i aktywacją kandydata. Nie potwierdzono wszystkich ścieżek dostawy.
Ponowne udostępnienie wartościowej oferty po requeue wymaga osobnej
decyzji projektowej; nie usuwać zabezpieczeń w celu wymuszenia wysyłki.

Dodatkowe ustalenia: RECOMMENDATION nie oznacza automatycznie INSTANT.
Silnik stosuje progi INSTANT priority>=85, matching>=75, coverage>=70
i brak nierozstrzygniętych wymagań obowiązkowych; DIGEST priority>=65,
TRACKING>=45, inaczej ARCHIVED. Brak published_at daje freshness=50.
Uwzględnić te kontrakty w przyszłych testach 10A/C.

Proponowany odbiór: mała próbka preview bez semantyki, zachowanie
historii i decyzji, kontrola wersji, brak niezamierzonej dostawy,
osobny test walut i aktualności. Nie wykonywano POST ani zmian
produkcyjnych. Analiza kodu nie zastępuje testu integracyjnego.

### 15E.2A - Analiza ekstraktora PL/EN

Kod wdrożony 1b1c1940: OfferRequirements, RequirementSections,
RequirementEvidence, LanguageRequirements, MatchingVocabulary (pl-en-v5).
Parser deterministyczny rozpoznaje sekcje i ograniczone konstrukcje
gramatyczne. Dla przypadku Mindbox potwierdzono w kodzie:

- LEVEL_LABEL nie obejmuje deklaracji "Stanowisko Mid".
- JAVA_VERSION wymaga prefiksu Java/JDK przy każdej wersji.
  "Java 8 lub 17" nie daje dwóch rozpoznanych alternatyw.
- flatAlternative wymaga jednego trafienia na gałąź i odrzuca m.in.
  mieszane koniunkcje. groups==null powoduje continue przed zapisem
  doświadczenia i umiejętności; wymagany fragment trafia do ambiguous.
- Słownik nie obejmuje Angular, Nx, NgRx, Bitbucket, Sonar, ELK.
- LanguageRequirements obsługuje fluent/biegly, ale nie plynny.
- EXP obsługuje cyfry i ograniczone formy doświadczenia; nie obsługuje
  liczebników słownych ani konstrukcji "rokiem doświadczenia".
- Sekcja obowiązków i preferencji zależy od rozpoznania nagłówka;
  opis narracyjny nie jest równoważny jawnej sekcji.

Hipoteza do testu regresyjnego: złożony akapit z alternatywą Java
powoduje utratę niezależnych wymagań, w tym 60 miesięcy doświadczenia.
Nie odtworzono jeszcze wyniku wykonaniem testu. Nie usuwać ochrony
przed niejednoznacznymi alternatywami. Rozdzielić niezależne klauzule,
zachować AND/OR, zakres doświadczenia i siłę wymagania. Uzupełniać
słownik na podstawie rzeczywistych ofert, nie utożsamiać pokrewnych
technologii z potwierdzonymi kompetencjami. Testy PL/EN, Mindbox i
Logz.io; nie wymuszać pozytywnej rekomendacji. Dalsza analiza:
OfferText, źródła seniority, testy regresyjne i wpływ na qualification.
Nie zmieniono kodu ani danych produkcyjnych.

### 15E.2B-15E.6 - Dalsza analiza statyczna bez QNAP

Wersja kodu 1b1c1940. OfferText już dzieli zdania i średniki,
zachowuje nagłówki HTML, usuwa skrypty i stopki, łączy kontynuacje
alternatyw. Limity: 24000 znaków, 180 fragmentów, 800 znaków na
fragment (dłuższy pomijany), 24 grupy umiejętności, 8 doświadczeń,
8 języków, 4 stopnie. Naprawić segmentację klauzul, nie zastępować
normalizacji ani bezwarunkowo zwiększać limitów. Testować jawne
pominięcia, skróty, HTML, negacje, alternatywy i instrukcje w treści.
RequirementEvidence.roleLevel porównuje metadane, tytuł i jawne
etykiety/opcje w opisie. Nie skanuje dowolnych wzmianek o zespole.
Przyczyny 62 konfliktów wymagają próbki źródeł; hipoteza o zespole
nie jest potwierdzona. ProfileApplicability sprawdza enabled,
target zatrudnienia/freelance i rozpoznane role; fallback kryteriów
nie obejmuje JAVA_BACKEND, FULL_STACK i FREELANCE_DEVELOPER.
Samo dodanie słów kluczowych nie naprawi wszystkich pominięć.

Qualification: wagi skills 35, experience 25, role 20, seniority 10,
transfer 10. Pusta składowa daje 50, coverage liczone dla składowych
mających zastosowanie. Brak dowodu to UNKNOWN, nie negacja. Twarde
wykluczenie kwalifikacji dotyczy potwierdzonej sprzeczności wymaganej
umiejętności lub języka, nie samego niedoboru stażu czy stopnia.
Nierozstrzygnięte wymagania i ambiguous blokują INSTANT.
Nie zmieniać wag przed pomiarem jakości ekstrakcji.

15E.3: SearchPlanner ma limit 64 kontekstów przed rotacją i 4 grupy
na providera; sortowanie kluczem przed limitem może obciąć profile
przy wielu rynkach. Jooble ma 6 HTTP, 3 strony na grupę, 200 wyników,
50 na stronę. Paginacja wcześniejszej grupy może wyczerpać budżet.
Rotacja 50/50 powinna objąć także selekcję przed limitem kontekstów,
zachować historię, deduplikację i fallback. Nie potwierdzono przyczyny
zerowych wyników API. Test pojedynczej frazy vs lista pozostaje otwarty.

15E.4: LeadProfilePreview klasyfikuje tytuły PRELIMINARY_INTEREST,
NEEDS_INFORMATION, OTHER, bez pełnej kwalifikacji. NfjLeadHandoff
przyjmuje pełny opis, blokuje nadpisanie tożsamości źródła, wiąże
lead NFJ z ofertą PROVIDER, zapisuje hash żądania i wynik CREATED
lub EXISTING; powtórzenie tego samego żądania jest idempotentne,
zmieniona treść zwraca konflikt. Nie pobiera samodzielnie strony.
W 09B wykorzystać te mechanizmy, osobno pozyskanie i weryfikację
treści oraz scoring. Ustalić kontrakt aktualizacji treści po handoff.
Nie obchodzić ograniczeń dostępu do portali. Rozważyć równoległą
pracę nad pozyskaniem treści i ekstrakcją, odbiór scoringu po naprawie.

15E.5: JoobleMapper mapuje updated do sourceDate i metadanych,
nie do publishedAt; snippet jest rawDescription. Brak daty publikacji
nie jest błędem konwersji w tym mapperze. Nie kopiować updated jako
daty publikacji. RemotiveMapper mapuje publicationDate do sourceDate
i parsuje OffsetDateTime; niepoprawny format daje null. Przyczyna
15 braków wymaga odczytu rzeczywistych wartości. Rozróżnić daty
publikacji, aktualizacji, obserwacji i kompletność opisu.
Przyczyny historycznych FILTERED/NO_BATCH i UNKNOWN pozostają otwarte.

15E.6: CvRecommendation wybiera istniejące CV według języka, wymaganych
kompetencji, focus, doświadczenia i dowodów. Zwraca RECOMMENDED lub
UPDATE_CV, matches, gaps, classificationReview i do 3 załączników.
Dowody treści CV pochodzą z jego rewizji, nie zbiorczego profilu.
Załączniki wymagają zatwierdzonych faktów z konkretnego dokumentu.
Korzysta z OfferRequirements, więc zależy od 10B.R. Rekomendacja CV
nie jest potwierdzeniem pełnej kwalifikacji. 11C.2 powinien użyć
istniejącej usługi, zachować przypięte wersje i prywatność; nie
wysyłać plików ani aplikacji automatycznie. Integracja Discord,
retry, limity wiadomości i klasyfikacja DevOps wymagają testów.

Analiza statyczna, bez uruchamiania testów, API produkcyjnego i QNAP.
Nie jest pełnym audytem wszystkich klas ani odbiorem funkcjonalnym.

### 15F.2 - Pipeline, dostawa i granice bezpieczeństwa

Odczyt kodu 1b1c1940, bez wykonania testów. GmailImportScheduler ma
osobny worker, blokadę równoległego importu i cooldown Retry-After;
nie przenosić pobierania pełnych opisów na wspólny scheduler.
NotificationDispatcher co 5 s po zakończeniu poprzedniego wywołania
pobiera jedną rezerwację, begin, send z canSend, settle; bez zewnętrznej
transakcji. DiscordDelivery ma deadline 25 s, brak automatycznych retry
HTTP, nonce bota, fingerprint dokładnego payloadu i rewizji, wyłączone
mentions. 429 to RETRY_WAIT, niepewna dostawa UNKNOWN, sukces wymaga ID.
Nie omijać outbox przy 11C.2. Zmiana renderowania może zmienić fingerprint
istniejącej rezerwacji; testować retry starego payloadu po aktualizacji.

OfferContentBuilder ma limit 2000 znaków, digest dzielony per profil.
Instant skraca całość po dodaniu linku, więc rozbudowa treści może obciąć
URL. Przyszły format powinien rezerwować miejsce na link i najważniejsze
informacje, zachować przyciski i poprawne skracanie Unicode. Obecny tekst
instant opisuje tryb lokalny (tokeny), co nie wyjaśnia STRUCTURED_V1.
Zmienić opis w zakresie 11C.2, bez zmiany scoringu. Nie dodawać CV do
publicznego kanału; prywatność kanału wymaga osobnego potwierdzenia.

SecurityConfiguration: stateless, token OWNER porównywany MessageDigest,
produkcja wymaga tokenu 32-128 znaków, domyślna odmowa, publiczne health
GET/HEAD i POST Discord. DiscordInteractionController sprawdza Ed25519,
czas (5 min, 30 s przyszłość), body 64 KiB, użytkownika i guild/channel;
poza kanałem sterowania dopuszcza tylko decyzje związane z wiadomością.
Limit jednej akcji background i czterech deferred. Zachować te granice.
Nie potwierdzono konfiguracji kanałów, ekspozycji sieciowej ani pełnego
bezpieczeństwa wszystkich endpointów. Dalszy audyt SQL i AI otwarty.

### 15F.0 - Baseline offline (19 grudnia 2026)

Izolowany worktree main a64b240, Java 21. Polecenie
`gradlew.bat offlineMatchingEvaluation semanticHashBenchmark --no-daemon --console=plain`
zakończone BUILD SUCCESSFUL w 26 s, 7/7 zadań wykonanych.
Ostrzeżenia deprecated API w SemanticWorkerClient i JustJoinLeadPreviewTest,
oraz unchecked operations w drugim pliku. Bez zmian kodu.
Zgodność backendu z wdrożonym 1b1c1940 niepotwierdzona wynikiem git diff.

Raport matching-quality-v1: 22 syntetyczne przypadki, konfiguracja i
kandydat v1, pięć profili. TOP 5: cztery trafne, jeden niejednoznaczny.
Pominięto 7/11 wartościowych przypadków: trzy przez limit raportu,
dwa przez planowanie, jeden przez applicability, jeden przez routing.
Brak błędnych twardych wykluczeń (0/15), średnie coverage 73,2%.
Porównanie 15 ofert zatrudnienia: LEGACY 0/5 wartościowych,
STRUCTURED_V1 4/5; oba bez INSTANT. NO_REAL_OFFER_MEASUREMENT.
Nie utożsamiać wyniku z jakością produkcyjnej konfiguracji v4.
Macierz semantyczna: 40 przypadków po pięć wartości, zakres 0-0,6682.
Bez etykiet oczekiwanych dopasowań nie oceniać recall ani zmieniać progów.
Raport opportunity coverage i niezależna ewaluacja realnych ofert
pozostają do pełnego odczytu. Nie uruchamiano liveTest.
CI run 50520295956 zakończony sukcesem, w tym testy PG17 i próba
migracji; nie jest to wynik nowych zadań offline.

### 15F.3A - Stan źródeł przed rozszerzonym audytem

Punkt odniesienia: pomiary z 19 grudnia 2026, nie nowy pomiar.
Jooble: 448 zapisanych ofert, 195 obserwacji bieżących rewizji
w ostatnich 7 dniach, ostatni ręczny cykl 4 udane HTTP i 0 ofert.
Brak publishedAt nie dowodzi nieaktualności.
Jobicy: 845 ofert, 540 z publikacją w ostatnich 7 dniach.
RSS_AGGREGATOR: 84 oferty, 5 z publikacją w ostatnich 7 dniach.
Remotive: 17 ofert, 15 bez publishedAt, cooldown; przyczyna braków
dat i skuteczność pobierania wymagają dalszej diagnostyki.
Freelancehunt: brak wystarczającego pomiaru, nie stwierdzono awarii.

Gmail: 763 leady UNVERIFIED_INCOMPLETE, w tym LinkedIn 280
(Java w tytule 118), Indeed 210 (21), NFJ 207 (24), JJIT 66 (25).
Łącznie 188 z Java w tytule, 23 Junior, 6 Mid; dopasowania
tekstowe nie potwierdzają aktualności ani kwalifikacji.
NFJ: jeden potwierdzony handoff, nie dowód automatycznego wzbogacania.
Import leadów działa, pełna ścieżka do rekomendacji pozostaje
nieodebrana. Nie klasyfikować wszystkich integracji jako awarii.

Plan dalszej diagnostyki: ROADMAP.md, 15F.3A.1-15F.3A.10.
Nie wykonano nowych zapytań zewnętrznych ani zmian produkcyjnych.

### 15F.3A.1 - Jooble: kontrakt i analiza statyczna

Dokumentacja dostawcy (aktualizacja 11 listopada 2026):
https://help.jooble.org/pl/support/solutions/articles/60001448238-dokumentacja-rest-api
Klucz jest regionalny, jooble.org dotyczy USA, polski rynek wymaga
odpowiedniego klucza regionalnego. Bezpłatny limit 100 HTTP/dobę/klucz,
reset o północy UTC. Kod 1b1c1940: application.yaml i docker-compose.yml
domyślnie wskazują https://jooble.org/api. Rzeczywisty endpoint i region
rejestracji klucza niepotwierdzone. To priorytetowa hipoteza, nie dowód
przyczyny zerowych wyników. Nie zmieniać domeny bez weryfikacji klucza.

JoobleRequest zgodny z polami keywords, location, page, ResultOnPage.
Dokumentacja pokazuje listę fraz z przecinkiem, ale nie definiuje OR.
Location wymagane; pusty string dla global remote wymaga potwierdzenia.
Nie pomijać pola w próbie J5. JoobleMapper poprawnie traktuje updated
jako datę aktualizacji, snippet jako fragment, nie pełny opis.
ProviderJson wymaga HTTP 200, JSON i tablicy jobs; błędne elementy
oznacza null. totalCount odczytuje jako nieujemną liczbę całkowitą.
Pusta tablica jest poprawną odpowiedzią, nie błędem transportu.
JoobleApiIntegrationTest (live) używa domeny globalnej, Europe i
sprawdza tylko isNotNull; nie potwierdza uzyskania ofert.

Przy 12 cyklach na dobę i maks. 6 HTTP/cykl planowy górny limit
wynosi 72 HTTP, bez ręcznych uruchomień i innych klientów klucza.
Nie jest to gwarancja zachowania limitu dobowego. Sprawdzić faktyczny
budżet przed próbami, nie zwiększać limitów. Najpierw odczyt samego
hosta endpointu bez klucza, następnie potwierdzenie kraju rejestracji.
Dopiero po zgodzie i weryfikacji budżetu kontrolowane zapytania.
Nie uruchomiono liveTest, nie zmieniono konfiguracji ani kodu.

### 15F.3A.1.2-3 - Jooble: konfiguracja i historyczne lokalizacje

Odczyt QNAP: JOOBLE_HOST=jooble.org, integracja włączona, klucz obecny.
Mail rejestracyjny podaje limit 500 żądań bez okresu rozliczeniowego;
aktualny limit i region klucza niepotwierdzone. Nie zapisywać klucza.
Odczyt SQL w transakcji READ ONLY: TOP 20 lokalizacji wszystkich
rewizji JOOBLE obejmuje 303 rekordy: 252 lokalizacje USA, 23 Poland,
28 Remote bez ustalonego kraju. New York 37, Chicago 28, Plano 20.
Nie jest to rozkład wszystkich unikalnych ofert. Wynik mocno wspiera
hipotezę niewłaściwego rynku, nie dowodzi przyczyny zerowych wyników.
Następnie sprawdzić domeny URL bieżących rewizji i potwierdzić region
klucza u dostawcy. Nie zmieniono endpointu ani nie wykonano HTTP.

### 15F.3A.1.4-5 - Jooble: domeny i historia zapisów

Odczyt READ ONLY: wszystkie 448 bieżących rewizji JOOBLE mają
domenę source_url jooble.org. Domena linku nie potwierdza regionu klucza.
W dniach 4-17 grudnia zapisano 502 rewizje, w tym 23 z lokalizacją
zawierającą Poland/Polska (4,6%). Nie obejmuje to wszystkich polskich
miast. Dzienne liczby rewizji od 4 do 17 grudnia: 21, 12, 11, 10,
11, 8, 122, 65, 51, 22, 39, 50, 70, 10. Ostatni zapis 17 grudnia,
brak nowych rewizji 18-19 grudnia do chwili pomiaru. Przerwa zaczęła
się przed aktywacją v4. Nie utożsamiać braku zapisu z brakiem odpowiedzi
API: duplikaty nie tworzą nowych rewizji. Następnie porównać logi
providerów sprzed i po aktywacji. Bez zmian produkcyjnych.

### 15F.3A.1.6 - Jooble: potwierdzenie zerowych wyników

Logi 19 grudnia 01:00-21:00 UTC: 12 cykli, 34/34 udane HTTP,
0 received, returned, duplicates, failed requests i cooldown skips.
Przed v4: 7 cykli, 14 HTTP; po v4: 5 cykli (1 ręczny, 4 automatyczne),
20 HTTP. Problem poprzedza v4, nie wynika z deduplikacji ani filtracji
otrzymanych ofert w tym oknie. Brak dowodu konkretnej przyczyny.
Po v4 wszystkie 8 profili uczestniczyło w wyszukiwaniu: JAVA_BACKEND 2,
FULL_STACK 3, INTEGRATION_AUTOMATION 2, TECHNICAL_SUPPORT 3, QA_TESTING 3,
DATA_ANALYST 3, AI_TRAINING_EVALUATION 2, FREELANCE_DEVELOPER 2.
MAIN 5/20, MEDIUM 15/20; potwierdza potrzebę 08A.R1, nie zagłodzenie
profilu. Automatyczne cykle po aktywacji potwierdzone dla Jooble,
nie stanowi to odbioru całego pipeline ani dostawy Discord.
Następny krok: pojedyncze kontrolowane HTTP po zgodzie, bez ingestion,
zapisu, AI i ujawnienia klucza. 34 żądania widoczne w logach nie są
pełnym rozliczeniem limitu klucza. Bez zmian konfiguracji.

### 15F.3A.1.7-14 - Jooble: kontrolowany eksperyment API

Sześć zatwierdzonych żądań POST poza ingestion, bez zapisów w bazie,
AI i zmian konfiguracji. Wszystkie HTTP 200, page=1, ResultOnPage=10.

| Test | keywords | location | totalCount | Zwrócono |
|---|---|---|---:|---:|
| J1 | Java | Poland | 12 | 10 |
| J2 | Java Developer | Poland | 12 | 10 |
| J3 | Java Developer, Java Backend Developer | Poland | 4 | 4 |
| J4 | Java Developer | Łódź | 0 | 0 |
| J5 | Java Developer | pusty ciąg | 81617 | 10 |
| J6 | Java Developer, Java Backend Developer, Java Software Engineer, Programista Java | Poland | 4 | 4 |

J1/J2: identyczne 10 tytułów w różnej kolejności. J3/J6: identyczne
cztery tytuły, podzbiór J2; spadek totalCount o 66,7%.
J5: dziewięć lokalizacji USA, jedna Remote bez potwierdzenia dostępności
z Polski. Pusta lokalizacja nie jest filtrem pracy zdalnej.
Klucz działa dla Poland, ale regionalność i aktualny limit wymagają
potwierdzenia u dostawcy. Nie ustalono dokładnej semantyki przecinków.
J6 używa faktycznych keywords profilu JAVA_BACKEND z rewizji 4,
potwierdzonych przez API administracyjne, lecz nie odtwarza dokładnego
historycznego żądania (lokalizacja i rozmiar strony).
Nie wyjaśnia samodzielnie wszystkich produkcyjnych zerowych wyników.

Odczyt READ ONLY provider_poll_window: JOOBLE next_at=-infinity,
search_attempts to obiekt z kluczami profil/marketSlot/wariant oraz
signature i attemptedAt. Kod SearchPlanner wdrożonego commita
1b1c1940 potwierdza sygnaturę UUID z remoteOnly, target, location
i keywords; pełna treść żądania nie jest zapisana.

Wniosek: transport PASS, skuteczność wyszukiwania wymaga naprawy.
Propozycje i kryteria odbioru w ROADMAP.md, 15F.3A.1.
Budżet eksperymentu wyczerpany (6/6); dalsze żądania tylko po zgodzie.

### 15F.3A.2 - Remotive: audyt odczytowy 19 grudnia 2026

Kod wdrożony 1b1c1940: GLOBAL, remoteOnly, limit 1-100, stałe category
i search, executePolled z interwałem 6 h. Produkcja: enabled=true,
category=software-dev, limit=100, search pusty; base URL niepotwierdzony
w odczycie zmiennych. Brak dodatkowych żądań API.

- 17 aktualnych rewizji, wszystkie source_date bez offsetu, 15 published_at
  NULL, 2 znormalizowane (zapis 2 grudnia, przyczyna różnicy nieustalona).
  OffsetDateTime.parse w RemotiveMapper odrzuca format bez offsetu.
  Brak daty daje freshness=50, niezależnie od rzeczywistego wieku.
  Strefa źródła wymaga potwierdzenia przed naprawą historyczną.
- Logi 19 grudnia 01-21 UTC i ręczny cykl 14:08: 12 cykli, 3/3 udane
  żądania (05, 11, 19 UTC), 39 wystąpień ofert, 39 duplikatów,
  0 nowych/zmienionych, 9 pominięć, 0 nieudanych żądań.
  Deduplikacja zapytań po v4: 7 kontekstów pominiętych, jedno zapytanie.
- ProviderCallExecutor.reservePoll i ProviderPollStore.reserve zapisują
  next_at=statement_timestamp()+6h przed HTTP, atomowo. Planowe pominięcie
  i cooldown po 429 mają wspólną klasyfikację RATE_LIMIT_COOLDOWN.
  Odczyt 22:50:20 UTC: next_at=20 grudnia 01:00:03.912284 UTC.
  Różnica sekund względem crona może przesunąć pobranie o 2h;
  dokładna przyczyna konkretnego odstępu 8h niepotwierdzona.
- 15 FILTERED, 2 PROCESSED; 17 niepustych opisów, 6 ponad 24000 znaków
  przed normalizacją (ryzyko obcięcia, nie dowód). Brak Java i Junior/Mid
  w tytułach. 6 Worldwide, 3 lokalizacje obejmujące Europę, 8 amerykańskich.
  Dostępność z Polski i kwalifikacje niepotwierdzone.
- Kategorie: Software Development 4, Customer Service 3, Writing 2,
  brak 2, Finance/Marketing/All Others/Data and Analytics/Information
  Technology/Sales po 1. Wszystkie aktualne rewizje sprzed utworzenia
  obecnego kontenera 18 grudnia 21:56:36 UTC; najnowsza 13:00 UTC.
  Nie dowodzi to ignorowania aktualnego category przez API.
- Dedykowany RemotiveJobProviderTest ma tag live, asercje warunkowe
  dla niepustej listy. Nie potwierdza parametrów URI, dat ani cooldownu.
  Wspólne testy dostawców wymagają uwzględnienia przy implementacji.

Wniosek: źródło uzupełniające, transport sprawny w próbce, niska
przydatność dotychczasowych ofert. Plan napraw w ROADMAP.md.
Nie zmieniono kodu, konfiguracji ani danych; testów nie uruchamiano.

### 15F.3A.3 - Jobicy: audyt odczytowy 19 grudnia 2026

Kod wdrożony 1b1c1940: GLOBAL, tylko remoteOnly, jedno GET z count
ograniczonym przez limit kontekstu i konfigurację (maks. 100),
opcjonalne geo/industry/tag, klucz deduplikacji to URI, brak paginacji.
Słowa i lokalizacja kontekstu nie zmieniają filtrów zapytania.
executePolled rezerwuje okno 1 h. Produkcja: enabled=true, count=50,
geo=europe, industry i tag puste. Brak WORKDONE_JOBICY_BASE_URL/URL
w odczycie env; domyślne application.yaml wskazuje
https://jobicy.com/api/v2/remote-jobs. Nie przechwytywano rzeczywistego URI.

Logi 19 grudnia 01-21 UTC, w tym ręczny cykl 14:08: 12 cykli,
11/11 udanych żądań, 1 pominięcie cooldown o 15 UTC, 0 nieudanych.
550 wystąpień ofert, 482 duplikaty (87,6%), 67 nowych, 1 zmieniona,
67 processed. New/changed o 07 UTC: 49/1; o 09 UTC: 1/0; o 17 UTC:
17/0. Liczby processed po kolejnych cyklach 32, 18, 17 są zgodne
z możliwością opróżnienia kolejki, bez potwierdzenia tożsamości rewizji.
Wysoki udział duplikatów nie oznacza awarii deduplikacji.

Odczyty READ ONLY po cyklu 17 UTC: 862 bieżące rewizje, 549 z datą
publikacji w ostatnich 7 dniach. Wcześniejszy pomiar 845/540.
Rozkład nie jest próbką pojedynczej odpowiedzi API:

- Lokalizacje (łącznie/7d): UK 179/131, Europe 77/49, Germany 59/36,
  Poland 56/21, Anywhere 41/25, EMEA 32/14. Dla każdej oferty trzeba
  osobno ustalić warunki pracy z Polski; geo=europe nie oznacza Polski.
- Kategorie (przypisania mogą się nakładać): Software Engineering 119/89,
  Data Science & Analytics 47/25, DevOps & Infrastructure 28/23,
  QA & Testing 22/18, Technical Support 18/11; Sales 153/127,
  Marketing & Sales 52/38; brak kategorii 103/0.
- Wzmianki w tytule/opisie (łącznie/7d): Java 51/16, Spring 11/3,
  Spring Boot 6/2, SQL 132/51, TypeScript 96/40, React 67/27,
  Docker 47/25, PostgreSQL 39/16, Kafka 31/14, RabbitMQ 7/4.
  Wzmianka nie jest wymaganiem ani dowodem dopasowania stanowiska.
- Seniority źródłowe: Senior 328/235, Director 238/183, brak 281/122,
  Entry-Level, Junior 10/6, Midweight 5/3. Wszystkie 16 świeżych ofert
  ze wzmianką Java ma etykietę Senior (12) lub Director (4).
  Tytuły i opisy wymagają niezależnej oceny, brak etykiety nie jest Junior.
- Wynagrodzenia: 319/862 ma salary i raw_salary (37,0%); 317 min,
  315 max, 318 walutę, 319 okres. 313 pełnych zakresów, 6 jednostronnych,
  brak wykrytych niepoprawnych liczb, odwróconych i niedodatnich zakresów.
  293 yearly, 17 hourly, 7 monthly, 2 daily; jedna oferta bez waluty.
  Mapper zachowuje rawSalary i formatowany zakres. Brak podstawy
  gross/net w DTO; nie zgadywać jej ani porównywalności walut/okresów.

Automatyczne assessment batches dla bieżących rewizji:
- config 4/candidate 2: 16 NO_APPLICABLE_PROFILE, 1 EXCLUDED.
- config 3/candidate 1: 175 NO_APPLICABLE_PROFILE, 6 EXCLUDED,
  1 RECOMMENDATION.
- 663 NO_BATCH, w tym 350 świeżych. 199 powiązanych z batch, wszystkie
  świeże. Nie porównywać skuteczności v3/v4 na różnych próbkach.
  17 rekordów ocenionych przez v4 potwierdza automatyczną ocenę,
  nie jakość dopasowania, pokrycie całej bazy ani dostawę Discord.

Przypadki regresji do 10B.R i rozpoznawania roli (nie gotowe rekomendacje):
- 1997: L1/Frontline Support, etykieta Senior, wymagane min. 2 lata,
  eskalowanie trudniejszych spraw do senior support. TECHNICAL_SUPPORT,
  v4: tryb i geografia ELIGIBLE, SENIORITY_EXCLUDED, SALARY_INCOMPARABLE.
  Potencjalny konflikt seniority, wymaga oceny dowodów; nie znosić
  globalnie wykluczenia Senior i nie rekomendować automatycznie.
- 1883: Senior Backend Engineer (Python), JAVA_BACKEND w v3 mimo
  jawnej roli Python i braku Java/Spring w sprawdzonych wymaganiach.
- 1868: Technical Product Manager, INTEGRATION_AUTOMATION w v3;
  wymagania dotyczą product management, API/automatyzacja to kontekst.
  Oba przypadki to ryzyko niepoprawnego wyboru profilu, nie błędne
  rekomendacje (wykluczone); przyczynę ustalić w kodzie.
- 1846: Senior Backend Engineer (Poland), Kotlin/Java i 5+ lat
  backendu, JAVA_BACKEND w v3; kontrola negatywna dla reguły seniority.

Kontrakt sprawdzony 20 grudnia na stronach dokumentacji dostawcy:
https://jobicy.com/jobs-rss-feed i https://github.com/Jobicy/remote-jobs-api.
Publiczny REST bez klucza; dostawca deklaruje zgodność parametrów
dotychczasowego endpointu z /api/jobs, zalecanym dla nowych integracji.
Dostępne level/type, tag, wielowartościowe geo/industry, taksonomie,
sortowanie, nextCursor/hasMore i weryfikacja statusu po ID. Dokumentacja
REST podaje count 1-100 (starsze przykłady mówią o 200; pozostawić 100).
Feed obejmuje 7 dni z opóźnieniem publikacji 3 h; nieobecność w feed
nie dowodzi zamknięcia. Nowy przebieg synchronizacji najwyżej raz na
godzinę, kolejne strony sekwencyjnie w tym samym przebiegu, zalecane
omijanie minuty 00. Nie włączać płatnego dostępu ani nowych żądań
bez osobnego odbioru.

Testy w 1b1c1940:
- JobicyJobProviderTest oznaczony live sprawdza pola tylko przy niepustej
  liście. Może przejść przy 0 ofertach, nie potwierdza kontraktu.
- Wspólny JsonJobProviderTest ma już test offline URI z geo/industry/tag,
  limitu, mapowania lokalizacji, seniority, employmentTypes i rawSalary,
  równoważności kontekstów, jednego HTTP, cooldownu i pominiętych ofert.
  Rozszerzyć istniejący test zamiast go dublować; brak w nim m.in.
  dat Jobicy, błędnych odpowiedzi, nowych filtrów i paginacji.
- SearchPlannerTest sprawdza grupowanie wspólnych żądań i zachowanie
  kryteriów; zachować regresję dla GLOBAL.

Wniosek: transport i automatyczna ocena działają w badanej próbce,
jakość wyszukiwania Junior/Mid nieodebrana. Zawężenie zapytań i ocena
konfliktów metadanych to osobne problemy. Plan JOB-A/JOB-B w ROADMAP.md.
Bez nowych żądań API, testów live, zmian kodu, konfiguracji lub bazy.

### 15F.3A.4 - RSS: audyt odczytowy 19 grudnia 2026

- WWR backend aktywny, RemoteOK wyłączony, timeout 8 s, limit 2 MiB.
  W 16 przebiegach 16/16 HTTP poprawnych, 717 wystąpień, 32 pominięte
  duplikaty w feedzie, 685 zwróconych i wszystkie już w bazie.
  Brak nowych/zmienionych ofert i błędów. Po v4 licznik
  DEDUPLICATED_REQUESTS=55, jeden rzeczywisty HTTP na przebieg.
- Aktualne rewizje: WWR 112 (3 publikacje w ostatnich 7 dniach),
  RemoteOK 33 (0 świeżych). Wszystkie mają datę i opis. RemoteOK
  wyłącznie LEGACY_IMPORT; nie jest to pomiar aktualnego feedu.
- WWR: 28 aktualnych LEGACY_IMPORT i 84 PROVIDER. Wśród PROVIDER
  52 bez firmy i lokalizacji, 43 z wcześniejszymi wartościami obu
  pól (liczniki osobne). Próbka pięciu wcześniejszych rewizji
  zawierała nazwę portalu i Remote, nie potwierdzonego pracodawcę.
  Wszystkie 358 rewizji WWR: 306 z firmą WeWorkRemotely i 52 bez
  firmy; żadnej innej nazwy firmy; wszystkie tytuły z dwukropkiem.
  Nie przywracać automatycznie historycznych placeholderów.
- Osiem przykładów potwierdza format Firma: Stanowisko i HTML
  Headquarters. W 25 najczęstszych grupach Headquarters co najmniej
  9 ofert wskazuje Polskę (1 świeża). Headquarters nie dowodzi
  dostępności zatrudnienia z danego kraju. Zachować surowy dowód,
  rozdzielić siedzibę, tryb pracy i ograniczenia geograficzne.
- Wzmianki w tytule/opisie WWR: Java 45/112, Spring Boot 7/112,
  SQL 25, PostgreSQL 21, Docker 26, Kafka 19, RabbitMQ 12.
  RemoteOK historycznie Java 18/33, Spring Boot 10/33. Nie są to
  wymagania obowiązkowe ani porównywalny ranking skuteczności.
- Brak bieżących i historycznych batch strukturalnych dla wszystkich
  145 ofert. WWR FILTERED 79, PROCESSED 20, UNKNOWN 13; RemoteOK
  PROCESSED 3, UNKNOWN 30. Trzy świeże WWR: 1734 Senior Software
  Engineer z Java/Spring Boot, zapisany score 15.07 bez batch;
  1366 i 1367 Intermediate Backend Engineer bez wzmianki Java.
  Nie wykazano pominiętej świeżej oferty Java Junior/Mid.
- Kod wdrożony 1b1c1940c9dd3955dd106eaa1b10f177c8c8f494:
  RssJobProvider.toRecord kopiuje tytuł, opis, datę, URL i ID,
  ustawia REMOTE dla WWR/RemoteOK, nie ustawia companyName/location
  ani candidateLocation, techStack pusta lista. Brak ekstrakcji
  specyficznej dla WWR. Istnieją zabezpieczenia XML, HTTP, limitów,
  timeoutu, 429, deduplikacji; 410 zapamiętywane w pamięci procesu.
  RssJobProviderTest: 9 metod, w tym jedna parametryzowana; testy
  świadomie zachowują null dla nieznanych danych ogólnego feedu.
- OfferIdentity i JdbcOfferStore identyfikują ofertę przez alias URL
  i namespace/externalId, nie similarity fingerprint. Zmiana
  title/company/location zmienia hash treści i może zmienić
  similarity fingerprint, ale przy zgodnej tożsamości tworzy
  rewizję tej samej oferty. Materialna aktualizacja ustawia PENDING
  dla reprocessable, w przeciwnym razie UNKNOWN, zeruje wyniki
  i wyłącza notifications_allowed. Aktualizacja wyłącznie metadata
  może zmienić wskaźnik rewizji bez requeue; podczas claim może być
  pominięta. Nie omijać ochrony powiadomień. Sprawdzić regresję
  tożsamości, historii i powtórnego importu w testach PostgreSQL.

Wniosek: zachować RSS jako źródło uzupełniające; naprawić mapowanie
WWR i wykorzystać wspólną ponowną ocenę. Brak podstaw do masowego
requeue, reaktywacji RemoteOK lub rozszerzenia feedu bez osobnego
pomiaru. Audyt statyczny i SQL READ ONLY, bez nowych HTTP do źródeł,
bez zmian kodu, konfiguracji i danych; testów nie uruchamiano.

### 15F.3A.5 - Freelancehunt: audyt przed aktywacją

- Produkcja: ENABLED=false, ACCESS_CONFIRMED=false, MAX_PAGES=3,
  MAX_RESULTS=30, POLL_INTERVAL_MINUTES=120, SKILL_IDS puste.
  Nie sprawdzano wartości tokena ani dostępu zewnętrznego.
- SQL READ ONLY: 0 aktualnych projektów, 0 historycznych rewizji,
  0 rekordów provider_poll_window dla FREELANCEHUNT. Brak dowodów
  wcześniejszego wykorzystania w obecnej bazie, nie dowód awarii.
- Kod wdrożony 1b1c1940c9dd3955dd106eaa1b10f177c8c8f494:
  FreelancehuntProvider opt-in, GLOBAL, pomija EMPLOYMENT, wymaga
  potwierdzenia dostępu i poprawnego tokena. LEGACY wymaga skillIds,
  STRUCTURED dopuszcza pusty filtr. Stały HTTPS origin API v2,
  GET projects, Bearer, maks. 3 strony, 30 wyników, 2 MiB/odpowiedź,
  interwał minimum 60 min. Nie podąża za obcym URL next.
  Trwała rezerwacja, Retry-After, deduplikacja, pomijanie personal.
  Przy obecnych limitach teoretycznie 12 regularnych przebiegów,
  36 HTTP i 360 zwróconych projektów na dobę, nie pomiar obciążenia.
- FreelancehuntProject mapuje FREELANCE_PROJECT/MARKETPLACE_CLASSIFIED,
  budżet, walutę, status, daty, proposalCount, skills, Plus/personal,
  remoteReported. Brak szacowanych godzin i terminu realizacji.
  Opportunity.availabilityAt uwzględnia termin aplikowania;
  restrictsNotification ogranicza projekty niedostępne, Plus
  i nieznane flagi. AssessmentEngine uwzględnia tę ochronę dla INSTANT.
  Nie potwierdzono pełnego zachowania pozostałych tras dostawy.
- FreelancehuntProviderTest obejmuje opt-in, autoryzację, origin,
  mapowanie, limity, powtórzone strony, HTTP, Retry-After, prywatne
  projekty, ochronę tokena i planowanie projektów vs etatów.
  Analiza statyczna, testów nie uruchamiano.
- Status: przygotowany do przyszłego odbioru, nie aktywny.
  Aktualny kontrakt API, uprawnienia, taksonomia skills, rzeczywiste
  wyniki i skuteczność dopasowania niezweryfikowane. Bez nowych HTTP,
  zmian kodu, konfiguracji lub danych.

### 15F.3A.6 - LinkedIn i wspólny import Gmail

- Odczyt produkcyjny: 339 leadów, wszystkie UNVERIFIED_INCOMPLETE,
  137 Java w tytule, 122 bez firmy i 122 bez lokalizacji. Poprzednio
  280/118/98/98. Wszystkie 339 ID i URL unikalne, kanoniczny URL
  zgodny z ID, bez parametrów i fragmentów. Nie potwierdzono dostępności URL.
- Dopasowania tytułów (nie ProfileApplicability): backend/Java 151,
  integration 27, QA 22, support 18, full stack 10, analyst 7,
  freelance 2, AI 0. Nakładające się grupy.
  Java: 19 junior, 4 mid, 24 senior+, 90 nieokreślonych.
  Wszystkie 137 mają URL; 112 mają firmę, 112 lokalizację.
  Próbka wszystkich 23 Java junior/mid: 9 potencjalnie interesujących
  lokalizacji, 9 nieznanych, 3 zagraniczne, 2 jawnie stacjonarne
  poza Łodzią. Brak weryfikacji aktualności, wymagań i dostępności.
- Logi 18.12 22:46 - 19.12 23:15 UTC: 15 przebiegów, 67 pobrań
  treści, 36 PARSED, 31 NO_LEADS, 274 wystąpienia, 194 nowe,
  70 duplikatów, 10 konfliktów, 0 existingOffers, 0 fetchErrors,
  rejected i unsupportedMime. Body limit 13/15, scan limit 1/15.
  NO_LEADS nie jest miarą błędów parsera.
- Kod wdrożony 1b1c1940c9dd3955dd106eaa1b10f177c8c8f494:
  GmailAlertImporter PAGE_SIZE=25, MAX_PAGES=2, MAX_BODY_FETCHES=5,
  limity stałe. Cron co 2h, jeden worker. GmailImportPass zapisuje
  osobne kursory źródeł, blokada pliku, atomowy zapis, wznowienie
  strony lub następnej strony, reset po zakończeniu skanu,
  obsługa odrzuconego tokena i zmiany wersji parsera.
  Osiągnięcie limitu nie dowodzi utraty wiadomości.
- LinkedInJobAlertParser v3: metadane tylko przy jednym pasującym
  akapicie i dokładnie dwóch polach rozdzielonych kropką środkową.
  Inne struktury mogą dawać puste pola. Nie potwierdzono przyczyny
  wszystkich 122 braków. Sprzeczne wystąpienia ID w jednej wiadomości
  są odrzucane przed zapisem i nie zwiększają licznika konfliktów store.
- JdbcEmailAlertStore: DUPLICATE nie uzupełnia pustych metadanych,
  nawet jeśli kolejna obserwacja zawiera firmę/lokalizację.
  CONFLICT obejmuje kolizje tożsamości, zmianę tytułu lub różne
  niepuste metadane. Przyczyny 10 rzeczywistych konfliktów nieznane.
  Wspólny mechanizm wszystkich źródeł Gmail.
- SQL: email_alert_message nie przechowuje namespace, mailbox_key
  jest aliasem skrzynki. LinkedIn v2+ haszuje linkedin:ID, inne
  zachowują dotychczasowe hashe. Nie można odczytać namespace z hasha.
  email_alert_lead nie ma dat pierwszej/ostatniej obserwacji ani
  publikacji. Brak bezpośredniego powiązania tych dwóch tabel.
- Statyczny przegląd LinkedInJobAlertParserTest (9 metod),
  GmailAlertImportPostgresTest i GmailImportSchedulerTest:
  istnieją testy formatów, URL, limitów, kursora, migracji wersji,
  NO_LEADS, transakcji i 429. Nie uruchamiano testów.
- Bez nowych wywołań Gmail/LinkedIn, zmian kodu, konfiguracji lub bazy.
  Pozyskanie pełnych opisów wymaga osobnego odbioru 09B.

### 15F.3A.7 - JustJoinIT (audyt 19-20 grudnia 2026)

- 66 leadów UNVERIFIED_INCOMPLETE, 25 z Java w tytule, wszystkie z firmą i lokalizacją. 66 unikalnych ID i URL, bez parametrów i fragmentów; zgodność ścieżki ze slugiem sprawdzona na 5 przykładach.
- Dopasowania tytułów (nakładające się): Java/backend 25, QA 12, full stack 9, support 3, integration 3, pozostałe 0. Wśród Java 4 junior, 1 Medior, 2 senior, 18 bez jawnego poziomu. Warszawa 20, Kraków/Krakow 4, Poznań 1. Nie potwierdzono aktualności ani pełnych wymagań.
- 15 raportów od 18.12 22:46 do 19.12 23:15 UTC: 75 pobrań treści, 75 NO_LEADS, 0 PARSED, duplikatów, konfliktów i błędów pobierania; limit treści osiągnięty 15/15. Brak przyrostu leadów. Nie jest to dowód 75 unikalnych wiadomości ani awarii parsera.
- W Gmail ręcznie znaleziono 112 wiadomości z etykietą WorkDone/Oferty i dozwolonymi nadawcami, 24 wyniki wyszukiwania z ostatnich 7 dni bez filtra etykiety. Widoczne alerty ofertowe. Liczba zaległych wiadomości nieznana. Powtarzające się idsChecked 6/11/16/21/25 zgodne z możliwym przechodzeniem stron, nie dowodzą błędu kursora.
- Próbka EML z 18.12 zawiera 4 karty, bezpośrednie URL i klasy offer-title, company-name, company-city zgodne z warunkami parsera v1. Wszystkie 4 slugi istnieją w bazie; brak powiązania z konkretnym przetworzeniem wiadomości. Nie wykonano testu Jsoup. Dodatkowe pola: salary, offer-details (tryb, umowa, seniority), days-left. Przypadek tytułu Senior i metadanej Mid. Nie zakładać okresu wynagrodzenia ani netto/brutto.
- GmailReadOnlyClient pobiera format=full, sprawdza etykietę i nadawcę, dekoduje Base64 URL-safe i charset, wymaga pojedynczego HTML. EML ma quoted-printable; nie ustalono, czy Gmail API zwraca już zdekodowaną treść. Nie dodawać dekodowania bez dowodu. Parser v1 wymaga a[href]:has(p.offer-title), HTTPS justjoin.it/job-offer/slug, limit 100 kart i 256 Ki znaków HTML. Możliwa różnica DOM Jsoup lub innych szablonów; przyczyna otwarta.
- Zbiorcza historia Gmail: 18.12 204 rekordy (122 PARSED, 82 NO_LEADS), 19.12 197 (107 PARSED, 90 NO_LEADS). Wersja 1 współdzielona przez dostawców, brak przypisania historycznych wyników do JustJoinIT. Nie zwiększano limitów, nie wykonywano nowych wywołań API ani zmian produkcyjnych.

#### C01 - Diagnostyka JustJoinIT

20.12.2026, main po PR #89 (`7fc0b103984e4bee05ef60c9c015f7aa512b5414`).
Bez ponownego audytu produkcji.

- GmailReadOnlyClient sprawdza ID, etykietę i nadawcę przed parsowaniem.
  Wybiera pojedynczą część text/html bez załączników (max 12 poziomów
  MIME), dekoduje base64url i charset. Brak HTML, wiele części HTML,
  błędne dekodowanie lub przekroczenie limitu 256 Ki znaków daje
  UNSUPPORTED_MIME. Błędy HTTP/JSON i odrzucenie wiadomości są osobnymi
  wynikami. Limit odpowiedzi full: 4 MiB, body.data: 1 400 000 znaków.
- NO_LEADS powstaje po zaakceptowaniu wiadomości i odkodowaniu HTML,
  jeśli parser v1 zwróci pustą listę: brak `a[href]:has(p.offer-title)`,
  ponad 100 kart, brak jednoznacznego poprawnego tytułu, niedozwolony URL
  lub usunięcie wszystkich slugów przez konflikty w tej wiadomości.
  Niepoprawna firma/lokalizacja nie eliminuje poprawnego leadu.
  URL musi mieć HTTPS, dokładny host bez portu/userinfo, ścieżkę
  `/job-offer/slug` i maks. 2000 bajtów; query i fragment nie wchodzą
  do tożsamości. Identyczne karty są deduplikowane przed zapisem.
- JdbcEmailAlertStore zapisuje wynik parsera, nawet gdy wszystkie leady
  są już w bazie (PARSED + DUPLICATE/EXISTING_OFFER/CONFLICT, nie NO_LEADS).
  NO_LEADS jest zakończonym wynikiem dla klucza alias/hash ID/wersja.
  Kolejny import pomija taki klucz. Każdy namespace ma osobny kursor;
  po 5 pobraniach importer wznawia bieżącą lub następną stronę,
  pomijając zakończone klucze i odroczone próby na bieżącej stronie;
  skanuje maks. 2 strony po 25 ID na przebieg.
  Raporty nie zawierają ID; nie ustalono tożsamości 75 pobrań.
- EML zawiera pojedynczy text/html, UTF-8, quoted-printable. Po
  odkodowaniu MIME parser Java 21/Jsoup 1.22.1 zwraca PARSED, 4/4
  oczekiwane slugi i kompletne podstawowe metadane. Ten sam wynik
  na zanonimizowanej strukturze. Celowe przekazanie nieodkodowanego
  quoted-printable z EML bezpośrednio do parsera daje NO_LEADS (0/4).
  To kontrola hipotezy, nie dowód zachowania Gmail API.
  Test `GmailReadOnlyClientTest` używa
  czterech syntetycznych slugów, zachowanego układu tabel i mocka
  format=full z już odkodowanym HTML w base64url oraz nagłówkiem
  quoted-printable. Store jest atrapą zwracającą cztery duplikaty.
  Wynik: PARSED, 4 wystąpienia, 4 duplikaty, 0 NO_LEADS. To kontrola
  ścieżki importu, nie przechwycona odpowiedź Gmail.
- Lokalne testy Java 21: kompilacja main i test PASS; 39/45 testów
  parserów Gmail, klienta i schedulera zaliczonych za pierwszym razem.
  6 pozostałych zatrzymał błąd self-attach Mockito/Byte Buddy; ponowienie
  tylko tych 6 z lokalnym `-javaagent` zakończyło się PASS (6/6).
  Łącznie 45/45, bez zmian konfiguracji projektu. Pełna regresja w CI;
  brak zmian persystencji, więc bez lokalnych testów PG17.
- [Gmail Format](https://developers.google.com/workspace/gmail/api/reference/rest/v1/Format)
  rozróżnia parsed payload od raw, a [MessagePartBody](https://developers.google.com/workspace/gmail/api/reference/rest/v1/users.messages.attachments)
  opisuje base64url. Nie ustalono rzeczywistych bajtów body.data w
  potwierdzonym NO_LEADS. Sam nagłówek EML nie uzasadnia dodatkowego
  dekodowania quoted-printable. Nie zmieniono parsera ani MIME.

##### Zakończenie C01 na podstawie diagnostyki produkcyjnej

Ustalenia z 20.12.2026 dotyczą backendu `1b1c1940`. Analizę wykonano
na podstawie wyników diagnostyki produkcyjnej dostarczonych przez użytkownika.

- W analizowanym oknie było 12 automatycznych cykli Gmail JustJoinIT.
  Pobrano 21 wiadomości (11 PARSED, 10 NO_LEADS). Odnotowano 39 wystąpień
  ofert, 27 nowych leadów i 12 duplikatów. Liczniki `fetchErrors`,
  `unsupportedMime`, `rejected` i `conflicts` wyniosły po 0.
- Po zakończeniu skanu o 01:15 UTC wszystkie 11 później pobranych
  wiadomości miało wynik PARSED. Potwierdzono dojście do końca skanu
  i usunięcie kursora zgodnie z implementacją. Brak oznak zapętlenia
  w analizowanym oknie.
- Aktualny szablon EML z 19.12.2026 zawiera `p.offer-title` i bezpośrednie
  adresy HTTPS ze ścieżką `/job-offer/`. Historyczny EML z 07.10.2024
  zawiera `div.title` i linki Mandrill z lokalnie dekodowalnym adresem
  ze ścieżką `/offers/`.
- Dwie produkcyjne próbki NO_LEADS zawierały po 10 elementów
  `div.offer-title` i po 16 linków sklasyfikowanych jako `NON_HTTPS`.
  Wiek tych próbek i dokładny format URL pozostają nieustalone.
  Inna próbka nie zawierała rozpoznawalnych kart ofert.
- Próbki nie pozwalają przypisać jednej przyczyny wszystkim historycznym
  wynikom NO_LEADS. Brak podstaw do dodatkowego dekodowania quoted-printable.

C01 zakończone z udokumentowanymi ograniczeniami. C02 (JJ-02/JJ-03)
pozostaje warunkowe i może wrócić po potwierdzeniu problemu w aktualnych
alertach ofertowych. Priorytetem są oferty pracy, na które kandydat może
jeszcze aplikować. Obsługa historycznych szablonów wyłącznie w celu
odzyskania starych ogłoszeń jest poza bieżącym zakresem. C15 ma własne
warunki dostępu i zależności C12-C13 opisane w [ROADMAP.md](ROADMAP.md).

Po potwierdzeniu problemu w aktualnych alertach wymagany jest osobny
test regresyjny przed zmianą i odbiór zgodny z 15F.9-11. Zmiana zapisu
lub kursora wymaga także izolowanego testu PG17.
C01 nie wymaga wdrożenia. Po ewentualnej naprawie C02 i osobnej zgodzie
na wdrożenie sprawdzić naturalny cykl Gmail: wynik dla reprodukcji,
PARSED/NO_LEADS, wpisy/duplikaty/konflikty, błędy i postęp kursora JJIT,
brak regresji innych źródeł oraz health i zasoby QNAP. W razie regresji
wstrzymać dodatkową pracę, zachować historię i kursor; rollback obrazu
wymaga sprawdzenia zgodności jego parsera z zapisanym kursorem.

### 15F.3A.8 - No Fluff Jobs (audyt 19-20 grudnia 2026)

- 207 leadów UNVERIFIED_INCOMPLETE, 24 Java w tytule, 0 braków firmy i lokalizacji. 207 unikalnych ID i URL, bez parametrów i fragmentów; zgodność ścieżki z ID w 5 przykładach.
- Dopasowania tytułów (nakładające się): QA 26, Java/backend 24, integration 20, full stack 16, analyst 4, support 1, pozostałe 0. Java: 0 junior, 2 mid, 16 senior+ według niezależnych filtrów; Mid/Senior może należeć do obu grup. Nie jest to pomiar ProfileApplicability.
- Logi 18.12 22:46 - 19.12 23:15 UTC: 15 przebiegów, 10 pobrań treści, 10 PARSED, 0 NO_LEADS, 85 wystąpień, 47 nowych, 38 duplikatów, 0 konfliktów i błędów pobierania. Body limit 2/15, scan limit 4/15. Późniejsze naprzemienne 50/9 sprawdzonych ID, wszystkie wcześniej przetworzone, zgodne z kontynuacją skanu. Nie dowodzi to pełnego pokrycia skrzynki.
- Parser v2 obsługuje bezpośrednie i trackingowe URL, lokalne dekodowanie i kanonizację. Próbka EML z 19.12 zawiera 10 kart, wszystkie 10 slugów odnaleziono w bazie. Nie potwierdzono powiązania z konkretnym przetworzeniem ani nie uruchamiano testu Java.
- W próbce 9/10 kart ma kwotę PLN w span.salary-label (8 przedziałów, 1 pojedyncza kwota), jedna informację o zarobkach na pierwszej rozmowie. 8/10 ma Java w tytule, 2/10 jawnie dopuszczają remote. Brak osobnego pola technologii, umowy, okresu, netto/brutto, publikacji i ważności. Kryteria subskrypcji nie są wymaganiami oferty. Parser wykorzystuje salary-tech-container strukturalnie, nie zapisuje wynagrodzenia.
- nfj_lead_handoff: 1 CREATED, 1 oferta, 18.12 14:16:43 UTC; brak przyrostu. Stosunek 1/207 nie jest miarą kompletności wszystkich ofert w systemie. Istniejący przypadek Mindbox pozostaje regresją ekstrakcji 10B.R.
- Wniosek: zachować importer i limity, rozwijać 09B i wspólne metadane Gmail. Bez nowych HTTP, zmian kodu, konfiguracji lub bazy. Nie przechowywać surowego EML, prywatnych identyfikatorów ani linków trackingowych w repozytorium.

### 15F.3A.9 - Indeed: próbka rzeczywistego alertu

EML z 19 grudnia: 19 kart, wszystkie z tytułem, firmą, lokalizacją
Warszawa, identyfikatorem i względnym wiekiem ogłoszenia. Cztery
z wynagrodzeniem, w tym stawki godzinowe i miesięczne PLN.
Alert zastrzega możliwość szacunków portalu. Nie potwierdzono umowy,
podstawy brutto/netto ani trybu pracy. Wiek względem daty wiadomości
to obserwacja przybliżona, nie dokładna data publikacji.
Obecny import podstawowych leadów nie zachowuje tych dodatkowych pól.
Przykład Java Developer - Backup Mastermind (14-18 tys. PLN/mies.)
jest kandydatem do weryfikacji pełnego opisu, nie rekomendacją.
Analiza HTML jednej wiadomości, bez uruchomienia parsera Jsoup.
Nie potwierdzono dozwolonego automatycznego dostępu do pełnych opisów.
Nie publikowano surowej wiadomości ani prywatnych identyfikatorów.

### 15F.3A.10 - Porównanie źródeł i wnioski

Audyt podstawowy wszystkich dziewięciu grup źródeł zakończony
(w tym WWR i RemoteOK osobno); porównanie oparte na wcześniejszych
odczytach, nie na jednym zsynchronizowanym pomiarze.

- JustJoinIT: wcześniejsze okno z 75 NO_LEADS na 75 pobrań. Wynik
  późniejszej diagnostyki i jej ograniczenia opisano w [C01](#c01---diagnostyka-justjoinit).
- Jooble: kontrolowana próba 12 wyników dla jednej frazy i 4 dla
  wielofrazowej, brak dowodu konkretnej semantyki Boolean; P0 zapytań.
- NFJ: 207 leadów, 24 Java, jeden handoff; punkt startowy 09B.
- LinkedIn: 339 leadów, 137 Java, 122 braki firmy/lokalizacji;
  potencjał ilościowy, nie potwierdzone dopasowanie.
- JustJoinIT: 66 leadów, 25 Java; 4 slugi próbki EML już w bazie.
- Indeed: dodatkowe dane wieku i pensji w próbce 19 kart.
- Jobicy: 11/11 HTTP, 67 nowych, 482 duplikaty; wszystkie 16 świeżych
  ofert ze wzmianką Java oznaczone Senior/Director.
- Remotive: 3/3 HTTP, 39 duplikatów, 15/17 bez published_at.
- WWR: 16/16 HTTP, 685 zwróconych duplikatów; 52 aktualne rewizje
  PROVIDER bez firmy i lokalizacji. RemoteOK wyłączony.
- Freelancehunt: wyłączony, brak historii projektów.

Migawki 740 i 763 leadów oraz późniejszy odczyt 339 leadów LinkedIn
pochodzą z różnych momentów. Nie sumować ich jako jednego aktualnego
stanu ani utożsamiać stanu UNVERIFIED_INCOMPLETE z liczbą zadań do wykonania.
Jeden handoff NFJ nie potwierdza dostawy Discord.

Nie porównywać leadów z pełnymi ofertami, wzmianek w opisach
z tytułami ani liczby HTTP z liczbą unikalnych ofert. Brak wspólnej
próbki z etykietami trafności i aktualności uniemożliwia ranking
precision/recall. Nie wykazano konieczności dodawania kolejnych portali.
Główne zależności: 08A.R1, 10B.R, 09B, bezpieczna ponowna ocena,
10A/10C i 11C.2. Kolejność proponowana w ROADMAP.md.
Nie wykonywano dodatkowych żądań API, testów, zmian kodu ani QNAP
w ramach podsumowania.

## Ponowne potwierdzenie dostępu AI

Wersją potwierdzenia jest `NO_COST_VERIFIED_AT` z dokładnością do sekundy UTC.
Starsze konfiguracje z samym `NO_COST_CONFIRMED=true` nie dopuszczają odczytu
cache ani wysyłki. Nie wstawiam dat przy starcie i nie odnawiam ich w skrypcie.

1. Wyłączam eksperyment na wszystkich instancjach i czekam na zakończenie
   prób. Sprawdzam zegar UTC oraz `accessBlock`, historię, nierozstrzygnięte
   wysyłki i cooldown w [API](AI-API.md). Blokada konta obowiązuje wszystkie
   jego modele. Przy blokadzie modelu sprawdzam konkretny model i endpoint.
2. Wyjaśniam przyczynę w panelu. Ponownie sprawdzam [warunki taryfy](AI-PROVIDERS.md),
   uprawnienia, brak płatnych przekroczeń i limity. Utrzymuję rzeczywisty zakres
   konta. Nie obchodzę blokady przez zmianę aliasu. Nie wybieram modelu zastępczego
   automatycznie.
3. Po potwierdzeniu ustawiam komplet [pól klienta](../ReadME.md#konfiguracja-próby).
   Czas weryfikacji musi być późniejszy niż `blockedAt` i nie może wyprzedzać
   zegara aplikacji. Ustawiam koniec ważności najdalej za 30 dni od weryfikacji.
   Po zmianie konfiguracji restartuję instancje. Kontroluję status, obowiązujące
   przerwy i liczniki. Sam restart z poprzednimi wartościami nie wystarczy.
4. Nie edytuję prób, cache ani historii Flyway. Zwolnienie blokady wysyłki
   w V21 nie usuwa blokady rozliczeniowej. W razie braku potwierdzenia pozostawiam
   dostawcę wyłączonego. Procedura nie odblokowuje OpenRouter w produkcji.

## Odbiór 05C na QNAP

To procedura przyszłego odbioru. Nie wykonałem wdrożenia ani próby
z rzeczywistym dostawcą. Bazowy Compose wymusza profil `production`,
zerowy limit i wyłączonych klientów. Sam wpis w `.env` nie aktywuje AI.

1. Przed zmianami wstrzymuję skany. Zapisuję wersję obrazu, stan Flyway,
   konfiguracji, profilu i kolejki. Wykonuję kopię logiczną PostgreSQL,
   zabezpieczam ją i sprawdzam odtworzenie w osobnym klastrze. Nie uruchamiam
   eksperymentu na starszej kopii bez uzgodnienia limitów z dostawcą.
2. Przy wyłączonych dostawcach uruchamiam zatwierdzony obraz. Sprawdzam
   health, poprawne migracje do V22, historię Flyway bez błędów, obecność
   tabel budżetu, cache i audytu oraz zgodność danych sprzed migracji.
   Po restarcie sprawdzam, że V22 nie wykonała się drugi raz.
3. Na [trasach AI](AI-API.md) sprawdzam 401 bez tokenu, dostęp właściciela
   i `Cache-Control: no-store`. Odczytuję status, budżety, cache, próby
   i blokady. Porównuję stan kont i prób przed i po odczytach. Sprawdzam
   brak zapytań zewnętrznych. Przy nierozstrzygniętej wysyłce najpierw
   ustalam jej stan. Nie zwalniam blokad w ramach testu.
4. W panelu dostawcy sprawdzam dla konkretnego konta i modelu bezpłatną
   taryfę, wyłączenie płatnych przekroczeń i automatycznych doładowań,
   RPM, RPD, TPM, TPD, tryb MODEL lub ACCOUNT, inne aplikacje i terminy
   resetów. Zapisuję datę i wynik weryfikacji bez kluczy. Jeśli nie potrafię
   potwierdzić blokady opłat i wolnego limitu, kończę próbę z wyłączonym AI.
5. Dopiero po jawnej zgodzie na jeden model przygotowuję osobną, tymczasową
   konfigurację odbiorową z izolowaną bazą i syntetycznym wejściem.
   Wyłączam harmonogramy, źródła zewnętrzne i powiadomienia. Zachowuję
   `production` i dodaję `offer-ai-experiment`. Przekazuję bezpiecznie
   [konfigurację klienta](../ReadME.md#konfiguracja-próby), w tym zatwierdzony
   model, zakres konta i potwierdzenie taryfy. Tylko ten klient jest włączony
   i tylko on znajduje się w kolejności. Ustawiam limit przebiegu, RPM,
   RPD i limit ręczny na 1, automatyczny na 0. Ustalam bezpieczne limity
   tokenów mieszczące jedno żądanie. Sprawdzam status i budżet przed skanem.
6. Przy zatwierdzonym syntetycznym profilu i jednej kwalifikującej się
   ofercie w kolejce legacy uruchamiam jeden ręczny skan. Sprawdzam raport,
   UUID próby, rozliczenie, stan cache i licznik w panelu dostawcy. Przy
   błędzie lub niejednoznacznym wyniku zatrzymuję próbę. Nie ponawiam POST.
7. Po sukcesie restartuję backend z tą samą bazą i ustawieniami. Sprawdzam
   zachowanie UUID, obciążenia dobowego, ważnego wyniku i ewentualnej
   przerwy. Liczniki procesu zaczynają nowy okres. Wprowadzam do kolejki
   inną syntetyczną ofertę o tej samej znormalizowanej treści żądania.
   Sprawdzam `aiCached=1`, `aiAttempts=0`, przyrost `CACHE_HIT` i brak
   kolejnego żądania w panelu dostawcy. Zwykły duplikat może zostać
   odrzucony jeszcze przed analizą.
8. Także po niepowodzeniu usuwam tymczasową konfigurację i dostęp do klucza,
   przywracam bazowy Compose oraz restartuję wszystkie instancje.
   Kontroluję wyłączony profil eksperymentu, klientów i zerowy limit.
   Nie kasuję historii, blokad ani cooldownów. Wznawiam zwykły harmonogram
   po sprawdzeniu działania lokalnego. W protokole zapisuję faktyczny
   wynik i otwarte warunki odbioru.

## Opcjonalny worker semantyczny

Podstawowy Compose uruchamia backend i PostgreSQL. V18 przygotowuje
osobną tabelę cache. Worker korzysta z nakładki `docker-compose.semantic.yml`
i profilu `semantic`. Wymaga ręcznie przygotowanych artefaktów w katalogu
dostępnym do odczytu dla UID 10001. Bieżące ustawienia backendu i bazy
zachowują dotychczasowe limity.

Do czasu odbioru sprzętowego `WORKDONE_SEMANTIC_ENABLED` ma wartość `false`.
Procedura dokumentuje uruchomienie na środowisku testowym oraz kryteria
aktywacji przez właściciela. [Przygotowanie i odbiór](EMBEDDINGS.md)

## 15G.1 - Diagnostyka produkcji 20 grudnia 2026

Odczyt SSH/SQL READ ONLY i status admin, bez nowych żądań dostawców.
Okno od 19.12 14:00 UTC (15:00 CET), po aktywacji v4, do odczytów
20.12 około 01:34 CET i kolejnych kroków. Nie jest to pomiar długoterminowy.

- Health UP, backend healthy 27 h, PostgreSQL healthy 2 dni.
  RAM 404,9/640 MiB i 109,9/384 MiB, CPU 0,17% i 0,01%.
  Migawka spoczynkowa, nie pomiar szczytu.
- Aktywacja 5, konfiguracja 4, STRUCTURED_V1, przypisane rewizje
  bez zmian; ostatni cykl raportuje osiem aktywnych profili i kandydata v2.
- Sześć zakończonych cykli. 36/36 HTTP udanych, 527 wystąpień,
  515 zwróconych, 498 duplikatów, 17 nowych, 0 zmian.
  WWR: 6 HTTP, 264/252, 252 duplikaty, 12 pominiętych.
  Jobicy: 5 HTTP, 250/250, 233 duplikaty, 17 nowych, 1 cooldown.
  Remotive: 1 HTTP, 13 duplikatów, 5 cooldownów.
  Jooble: 24 HTTP, 0 ofert. Dwa ostatnie cykle po 4 zapytania,
  1 MAIN i 3 dodatkowe w każdym, wszystkie osiem profili łącznie.
- SQL: 17 nowych ofert i 17 rewizji Jobicy w oknie.
  17 automatycznych batchy v4: 16 NO_APPLICABLE_PROFILE, 1 EXCLUDED.
  Jedna ocena profilowa, bez matching/priority score. Brak tras
  instant/pending/digest. Nie ma podstaw do zmiany progów scoringu.
- Rewizja 1997 Databento: TECHNICAL_SUPPORT, MODE_ALLOWED,
  SCOPE_ALLOWED, SENIORITY_EXCLUDED CONFIRMED, SALARY_INCOMPARABLE.
  Metadane Senior, REMOTE, EMEA, Full-Time; opis L1, eskalacja do
  senior support/engineering, minimum 2 lata support/QA/engineering.
  Potencjalnie nadmierne wykluczenie, nie dowód poziomu Junior/Mid.
  C08: przypadek regresyjny, rozważyć REVIEW_REQUIRED przy
  niejednoznaczności źródeł, bez automatycznego obniżania seniority.
- Rewizja 1992 Newsweek: React/Next.js/TypeScript, frontend,
  integracja REST/GraphQL i współpraca z backendem; kontrola
  negatywna dla Full Stack. Pozostałe tytuły i wybrane słowa
  sugerują uzasadnione pominięcia, nie niezależne etykiety pełnych opisów.
  Rewizje 1989 i 2000: Senior w tytule, Director w metadanych.
- Ostatni cykl: AI wyłączone, 0 prób, budżetów i cache; OpenRouter
  INVALID_ROUTING/FREE_ROUTING_UNVERIFIED do 15G.8. Nie ustalono
  historycznego kosztu. Outbox pusty.
- SQL lifecycle: 1385 NOT_SENT, 166 UNKNOWN, 97 LEGACY_SENT,
  razem 1648, wszystkie delivered_at NULL. Brak dostawy w oknie.
  LEGACY_SENT nie jest dowodem potwierdzonej dostawy nowym mechanizmem.
  Brak tras v4 wyjaśnia brak nowych powiadomień, nie potwierdza
  sprawności transportu Discord.

Wniosek: priorytet skuteczności źródeł i pełnych opisów, następnie
rozpoznawania wymagań i ról. Leady Gmail poza tym pomiarem.
Bez zmiany kodu, konfiguracji, limitów, testów aplikacji i produkcji.

### 15G.2-5 - Zbiorcza diagnostyka dostawców (20.12.2026)

Jooble: dokumentacja regionalnych kluczy wskazuje osobny rynek PL.
Użytkownik wysłał zapytanie do dostawcy 20.12 o limit, odnawianie,
keywords, SearchMode i europejskie oferty remote. Rozbieżność
informacji o limitach pozostaje otwarta; bez dodatkowych prób API.

SQL READ ONLY: 847 leadów, 210 z Java w tytule. Indeed 235/24,
JustJoinIT 66/25, LinkedIn 339/137, NFJ 207/24. LinkedIn ma
122 brakujące firmy i 122 brakujące lokalizacje (nie ustalono
sumy unikalnych rekordów z dowolnym brakiem). Handoff NFJ: 1 CREATED.
Ostatnie 24 h: 197 rekordów wiadomości, 107 PARSED, 90 NO_LEADS,
607 wystąpień, 275 nowych, 317 duplikatów, 15 konfliktów.
Wersja parsera nie identyfikuje jednoznacznie źródła.

Cztery cykle 19.12 17:15-23:15 UTC: LinkedIn 12 pobrań,
9 PARSED, 3 NO_LEADS, 49 nowych; Indeed 20/20 PARSED, 16 nowych,
2 konflikty; JustJoinIT 20/20 NO_LEADS; NFJ 0 pobrań, wszystkie
sprawdzone ID już przetworzone. Brak fetchErrors i unsupportedMime.
Okno zawiera się w poprzednim pomiarze, nie sumować ponownie.
Późniejszy wynik diagnostyki JustJoinIT i jej ograniczenia opisano
w [C01](#c01---diagnostyka-justjoinit).

Remotive: osiem aktualnych rewizji ma source_date bez offsetu
(np. 2026-12-17T08:53:56) i published_at NULL. Potwierdza
niezgodność z OffsetDateTime.parse; strefa źródła niepotwierdzona.
Nie dopisywać Z bez kontraktu. Pełne opisy Gmail nadal wymagają
wdrożenia i weryfikacji dostępu do poszczególnych źródeł.

### 15G.6-12 - Zamknięcie odczytów C/D (20.12.2026)

SQL READ ONLY: 1648 lifecycle, 1447 bez wskaźnika batch,
184 z config3/candidate1, 17 z config4/candidate2. Sama zgodność
wersji nie dowodzi zgodności wszystkich rewizji i aktywacji.
Historyczne oceny profilowe: v3 AUTOMATED DIGEST 1 (67,5/76,3),
UNKNOWN 7 bez punktacji; MANUAL TRACKING 2 (średnio 50/55);
v4 AUTOMATED UNKNOWN 1 bez punktacji. Tylko 3 oceny punktowane.
FILTERED 957, PROCESSED 526, UNKNOWN 165, brak PENDING/FAILED.
Nie kalibrować progów ani masowo ponawiać ocen. Niezależne etykiety,
kontrolowane preview, CV i dostawa pozostają warunkami odbioru.

QNAP: MemTotal 8035448 KiB, MemAvailable 4511636 KiB,
SwapTotal 24009972 KiB, SwapFree 24006356 KiB,
loadavg 1,14/1,56/1,63. Backend 405/640 MiB, CPU 0,09%,
1 CPU limit, UID 10001:10001; PG 109,6/384 MiB, CPU 8,29%,
0,75 CPU limit, Config.User pusty (nie dowodzi UID procesu).
Oba RestartCount=0, OOMKilled=false. Docker ps: backend 8080/tcp
bez host mapping, PG bez publikacji. Nie jest to audyt sieci.
Baza 76 MB; vector_store 41 MB, embedding_cache 13 MB,
offer_content_revision 8176 kB, job_offers 2184 kB.
Bez potrzeby usuwania danych lub zwiększania limitów na podstawie
migawki. Pomiar szczytu podczas naturalnego cyklu, Cloudflare,
ACL/sekrety i pełne testy bezpieczeństwa pozostają otwarte.
Nie uruchomiono nowych testów aplikacji ani AI, nie zmieniono
produkcji. Wcześniejszy baseline offline pozostaje syntetyczny.
