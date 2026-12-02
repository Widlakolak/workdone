# Zapis ofert i migracje

## Model

| Tabela | Rola |
| --- | --- |
| `job_offers` | Stabilny UUID i migawka zgodności. Dotychczasowe URL-e, fingerprinty, statusy, wyniki, metadane i wektory pozostają w tej tabeli. Dla nowych ofert unikalny klucz zgodności ma postać `offer:<UUID>`. |
| `offer_provider_identity` | Opcjonalna, unikalna para dostawca i ID z odpowiedzi dostawcy. Stare oferty nie dostają zgadywanych identyfikatorów. |
| `offer_url_alias` | Każdy oryginalny URL wskazuje jedną ofertę. Pozwala odczytać decyzję z wcześniej wygenerowanego przycisku Discord. Warianty kanoniczne służą do identyfikacji i mogą wskazywać różne historyczne UUID. |
| `offer_content_revision` | Niezmienne migawki treści, danych źródłowych, wynagrodzenia i publikacji. Klucz złożony zabezpiecza wybór bieżącej rewizji w cyklu życia. |
| `offer_lifecycle` | Bieżąca rewizja, aktualny URL, stan przetwarzania, pasmo, wyniki, decyzja użytkownika, stan powiadomienia i stan kolejki. Oryginalny status migracyjny pozostaje zapisany w `legacy_status`. |

`offer_lifecycle` jest źródłem prawdy od V9. `job_offers.status` jest
zamrożony. Nowy zapis starszym backendem bez cyklu życia i aliasu jest
odrzucany przy zatwierdzeniu transakcji. Aktualizacje starej tabeli są
blokowane. Tabele wersji profili i konfiguracji z V8 pozostają podstawą
03C. `offer_assessment` zostanie powiązane z konkretną
rewizją oferty przez `(offer_id, revision_id)` i z rewizją profilu w Stage 05.

## Tożsamość i treść

Dla dostawców przekazujących ID obowiązuje para dostawca i ID. Dla
pozostałych jest używany zachowawczy adres kanoniczny HTTP(S). Zmieniana
jest tylko wielkość liter schematu i hosta. Port, ścieżka, parametry i
fragment pozostają bez zmian. Nowe adresy mają limit 2000 bajtów.
Oryginalny URL służy do otwarcia ogłoszenia.
Sprzeczne identyfikatory oraz niejednoznaczne warianty kanoniczne dają
`CONFLICT`. Dokładny zapisany alias nadal wskazuje oryginalne UUID.
Fingerprint tytułu, firmy i lokalizacji jest wskazówką podobieństwa.

Krótka transakcja obserwacji rozstrzyga tożsamość pod blokadą doradczą
PostgreSQL. Unikalne klucze zabezpieczają aliasy i identyfikatory dostawcy.
Treść trafia do bazy jako rewizja przed dopasowaniem. Wynik obserwacji
zwraca zapisany UUID i rewizję. Niezmieniona obserwacja może dopisać alias
lub uaktualnić adres otwierany przez użytkownika.

Hash v1 to SHA-256 z uporządkowanej tablicy JSONB. `NULL` różni się od
pustej wartości. CRLF i CR są porównywane jak LF w tytule, firmie,
lokalizacji i opisie. Pozostałe białe znaki i kolejność technologii mają
znaczenie. Kolejność kluczy obiektu JSONB jest kanoniczna. Hash obejmuje
wynagrodzenie, dane czasu publikacji oraz platformę. Czas publikacji jest
porównywany w mikrosekundach UTC. URL, czas pobrania, fingerprint, stan i
oceny są poza hashem. A → B → A tworzy trzy rewizje. Rzeczywiste zmiany
widać w historii także po powrocie do wcześniejszej treści.

Przechowywany jest tekst wynagrodzenia dostawcy lub surowe pola Jobicy.
Brak daty daje SQL `NULL`. Daty z offsetem zachowują chwilę publikacji.
Daty Remotive bez offsetu są interpretowane jako UTC. `updated` z Jooble
jest przechowywane jako wartość źródłowa. Historyczne `timestamptz`
zachowują zapisane wartości.

## Przetwarzanie i powiadomienia

Jeden cykl pobiera do 32 pozycji według terminu i UUID, także przy zerowej
liczbie odpowiedzi od dostawców. `FOR UPDATE SKIP LOCKED` przydziela
pozycje krótką transakcją. Dzierżawa trwa 10 minut. Po błędzie kolejna
próba jest dostępna po 1 minucie, następna po 5 minutach. Trzecia próba
zamyka automatyczne ponawianie. Wygasła dzierżawa pozwala na przejęcie
pracy z nowym tokenem. Zapis wyniku wymaga aktualnego tokenu i rewizji.
Obliczenia, odczyt danych zewnętrznych i wysyłka odbywają się poza tymi
transakcjami. Wewnętrzny requeue udostępnia ponowne przetworzenie
konkretnej rewizji. Decyzje `APPLIED` i `REJECTED` mogą zmienić wyłącznie
jawne akcje użytkownika.

Oferty odrzucone przez lokalny filtr pozostają zapisane ze stanem
`FILTERED`. Zmiana treści może ponownie umieścić przetworzoną lub odfiltrowaną ofertę
w kolejce. Historyczne stany nieznane, archiwalne, ghost i `LEGACY_SENT`
wymagają jawnego przydzielenia pracy także po zapisaniu nowej rewizji. Dopisanie
rewizji zwiększa rozmiar bazy wraz z liczbą nowych ofert, także odrzuconych,
oraz kopii zmienionych opisów. Na fixture 13 ofert tabela cyklu życia,
tabela rewizji i tabela aliasów zajęły po 48 KiB z indeksami na obu
wersjach PostgreSQL. Retencja jest poza tym etapem. Cache
embeddingów jest kluczowany tekstem przekazywanym do lokalnego modelu.
Ocena eksperymentalna pomija stary cache oparty o fingerprint. Istniejące
wpisy cache pozostają dostępne do analizy.

Nowa oferta otrzymuje `notifications_allowed` przy zapisie i zachowuje je
do pierwszej próby przetwarzania, także po przekroczeniu limitu partii lub
po restarcie. Licznik `RESUMED` obejmuje także takie oferty pobrane
z kolejki w późniejszym cyklu. Uprawnienie jest wygaszane po zmianie
treści, jawnym ponownym dodaniu do kolejki, odfiltrowaniu, decyzji
użytkownika lub ponowieniu przerwanego albo nieudanego przetwarzania.
Dane historyczne startują bez uprawnienia. Wiersze zapisane przez wcześniejszy
backend zachowują zapisaną wartość. Sam stan kolejki nie pozwala odróżnić
wcześniej odłożonych ofert od ofert jawnie dodanych ponownie do przetworzenia.

Digest wybiera uprawnione, przetworzone oferty z pasma `DIGEST`. Panel
oczekujących obejmuje również pasma `INSTANT` i `TRACKING`. Bezpośrednio
przed wysyłką ponownie sprawdzana jest bieżąca decyzja i rewizja.
Rezerwacja zapisuje jedną próbę i zmienia wynik dostawy na `UNKNOWN`.
Pomiędzy rezerwacją a wysyłką pozostaje krótkie okno na zmianę decyzji.
Awaria po rezerwacji może pominąć wiadomość. Przyciski nadal zawierają URL
i podlegają limitowi długości `custom_id` Discorda. Ponowienia, pełne
rozliczanie digestu, krótkie identyfikatory i outbox należą do Stage 06.

## V9 i okno przełączenia

V1–V8 są zachowane. Podczas V9 zostaje dodana jedna migawka
`LEGACY_IMPORT` i jeden wiersz cyklu życia na każdą ofertę. Stare decyzje
są odczytywane po zatrzymaniu poprzedniego backendu. Migracja działa w
jednej transakcji z limitem oczekiwania na blokadę 5 s. Zostawia oryginalne
kolumny, indeksy, wektory i cache. Nie powstają historyczne oceny ani
potwierdzenia wysyłki.

| Status przed V9 | Stan po V9 |
| --- | --- |
| `NEW` | `PENDING`, ograniczone wznowienie w zwykłym cyklu. |
| `ANALYZED` | `PROCESSED`, pasmo `UNKNOWN`. |
| `APPLIED`, `REJECTED` | Zachowana decyzja użytkownika. |
| `SENT` | `LEGACY_SENT`, bez daty potwierdzenia. |
| `GHOST_JOB` | Znacznik `ghost_job` i zachowany status. |
| `ARCHIVED`, inna wartość | Oryginalny status i wymiary `UNKNOWN`. |

Przed przełączeniem sprawdź wersje, historię Flyway, liczniki ofert i
cache oraz wolne miejsce. Zatrzymaj poprzedni backend przed finalnym
`pg_dump -Fc`. Sprawdź odtworzenie i V9 w osobnym klastrze. Start
`--backend-only` oczekuje na health i nie uruchamia poprzedniego obrazu
w razie błędu. [Instrukcja wdrożenia](DEPLOYMENT.md)

Do czasu zatwierdzenia V9 można wznowić poprzedni obraz z bazą V8.
Po zatwierdzeniu V9 sam powrót obrazu jest niezgodny z aktywnym modelem
zapisu, nawet jeśli health odpowiada. Przed pierwszymi nowymi zapisami
można przełączyć się na zweryfikowaną kopię V8 w osobnym klastrze i obraz
z PR #5. Po nowych zapisach preferowana jest poprawka do przodu. Odtworzenie
V8 wymaga zachowania bazy po migracji i uzgodnienia zmian wykonanych po
kopii. Polecenia `pg_restore --exit-on-error --single-transaction` i
`--no-owner --no-acl` zakładają oddzielne odtworzenie wymaganego właściciela
i ACL.

## Testy

```sh
(cd backend && bash ./gradlew --no-daemon --offline clean test bootJar postgresFixtures)
docker build --platform linux/amd64 -t workdone-local:smoke ./backend
sh infra/smoke-test.sh workdone-local:smoke
sh infra/smoke-test.sh workdone-local:smoke \
  ankane/pgvector@sha256:d3a9d8ac27bb7e05e333ef25b634d2625adaa85336ab729954b9e94859bf6fa7 0.5.1
```

Smoke test obejmuje PostgreSQL 17 z pgvector 0.8.2 oraz PostgreSQL 15.4 z
pgvector 0.5.1. Używa produkcyjnego obrazu, rzeczywistych skryptów Flyway,
repozytorium JDBC i podpisanych akcji na danych syntetycznych. Publikacja
obrazu jest uruchamiana po przejściu obu zestawów.
