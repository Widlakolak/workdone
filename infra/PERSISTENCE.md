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

`standard` uruchamia produkcyjny obraz na czystej bazie z bieżącym
schematem. Sprawdza Flyway i pgvector, dostęp właściciela, izolację integracji,
podpisane akcje Discord oraz trwałość konfiguracji i kolejki po restarcie.
Sondy Java testują rzeczywiste repozytoria konfiguracji, profilu kandydata i ofert. Mała
syntetyczna fixture zawiera przypadki potrzebne do sprawdzenia wznowienia
historycznej kolejki i rozpoznawania tożsamości ofert.

`full` obejmuje te same kontrole, używając danych przepuszczonych przez
migracje V6 → V7 → V8 → V9 → V10 → V11. Dodatkowo sprawdza zachowanie danych
historycznych, zgodność obrazów z PR #5, #7 i #8 oraz odtworzenie kopii V8, V9 i V10.
Wywołanie skryptu bez `--mode` domyślnie wykonuje pełną regresję.

```sh
(cd backend && bash ./gradlew --no-daemon test bootJar postgresFixtures)
docker build --platform linux/amd64 -t workdone-local:smoke ./backend
sh infra/smoke-test.sh --mode standard workdone-local:smoke
sh infra/smoke-test.sh --mode full workdone-local:smoke \
  ankane/pgvector@sha256:d3a9d8ac27bb7e05e333ef25b634d2625adaa85336ab729954b9e94859bf6fa7 0.5.1
```

Pierwsze wywołanie używa przypiętego PostgreSQL 17 z pgvector 0.8.2, drugie
PostgreSQL 15.4 z pgvector 0.5.1. Oba tryby działają na obu wersjach. Pełny
tryb wymaga także dostępności przypiętych historycznych obrazów.

CI dobiera zakres z różnicy względem bazy PR lub początku aktualizacji
`main`. Zmiana infrastruktury, workflow, zależności, zasobów Springa,
migracji, fixtur, repozytoriów lub orkiestracji wymaga trybu pełnego.
Tryb standardowy obejmuje dokumentację, zwykłe testy i wskazane pakiety
aplikacji, m.in. dostawców, analizę i zabezpieczenia. Klasy persystencji
w tych pakietach oraz sondy PostgreSQL uruchamiają pełny tryb. Nieznane
ścieżki i brak wiarygodnej różnicy wybierają pełny tryb. Obie strony
przeniesionego pliku są brane pod uwagę. Szczegóły znajdują się w
[`ci-regression-mode.py`](ci-regression-mode.py).

Pełną regresję można uruchomić przez **Actions → Verify and publish
WorkDone → Run workflow**. Harmonogram tygodniowy również wykonuje pełną
regresję. Oba rodzaje uruchomień służą weryfikacji.

Gradle buduje JAR i sondy raz. Dwa zadania PostgreSQL pobierają ten sam
artefakt, sprawdzają ID obrazu, SHA commita i sumę JAR-a sond, a następnie
uruchamiają wybrany tryb równolegle. Dotychczasowa kontrola `test`
pozostaje wspólną bramką dla buildu i obu zadań PostgreSQL.

## Konfiguracja od V10

`search_profile` przechowuje niezmienne UUID, klucz i czas utworzenia.
Nazwa widoczna, stan włączenia, priorytet, role i preferencje są częścią
`search_profile_revision`. Kategorie priorytetu to `MAIN`, `HIGH`,
`MEDIUM` i `LOW`. V10 dodaje po jednej wyłączonej rewizji dla
każdego szablonu:

| Klucz | Nazwa |
| --- | --- |
| `JAVA_BACKEND` | Java Backend Developer |
| `FULL_STACK` | Full Stack Developer |
| `INTEGRATION_AUTOMATION` | Integration & Automation Specialist |
| `QA_TESTING` | Software Tester / QA |
| `DATA_ANALYST` | Data Analyst |
| `TECHNICAL_SUPPORT` | Technical Support / Implementation |
| `FREELANCE_DEVELOPER` | Freelance Developer |
| `AI_TRAINING_EVALUATION` | AI Training & Evaluation |
| `OTHER_INCOME` | Other income opportunities |

Rewizja konfiguracji ma wersję schematu `1`. Zawiera ustawienia globalne,
komplet dotychczasowych ustawień ingestii i odwołanie do dokładnie jednej
rewizji każdego profilu. Powiązania zapisuje `configuration_search_profile`.
Po zapisie rewizji jej powiązania są niezmienne. Klucze obce pilnują
istnienia wskazanych rewizji, a odczyt historii korzysta z zapisanych
numerów. Utworzenie rewizji profilu lub konfiguracji pozostawia aktywny
wskaźnik bez zmiany.

Preferencje lokalizacji rozdzielają tryb pracy i kraj dopuszczalny.
Limit dni w biurze można zapisać dla całej sekcji oraz osobno dla miasta.
Wynagrodzenie ma kwotę dziesiętną, walutę ISO, okres, podstawę i rodzaj
umowy. Przy porównywalnym minimum i celu kwota celu musi być co najmniej
równa minimum. Ustawienia doświadczenia opisują preferencje, a nie fakty
potwierdzone w CV. Kategorie źródeł i preferencje dostarczania wiadomości
nie zmieniają integracji, harmonogramu ani kanałów Discord.

Brak pola lub `null` w kryteriach profilu oznacza dziedziczenie tej listy
z konfiguracji globalnej. Pusta lista jawnie wyłącza odziedziczone wpisy.
Sekcje `location`, `remuneration`, `experience` i `operations` dziedziczą
w całości, gdy są pominięte. Podanie sekcji zastępuje ją jako całość, a
brak pola w takiej sekcji oznacza brak ustalenia. Wartość `UNKNOWN` jawnie
zapisuje nieznaną informację lub brak reguły dla nieznanej wartości.
Aktywowany `OTHER_INCOME` musi mieć kryterium pozytywne i wykluczenia po
uwzględnieniu dziedziczenia.

### Start, zapis i cofnięcie konfiguracji

Pierwszy start V10 tworzy aktywną konfigurację z obowiązujących wartości
`workdone.matching` i `workdone.search` oraz dotychczasowych wartości
startowych pozostałych pól. Szablony są już w bazie po migracji. Zmiany
trzymane wcześniej w pamięci trzeba porównać i odtworzyć przed wznowieniem
ingestii. Kolejny start odczytuje aktywną rewizję z PostgreSQL. Brak
wskaźnika przy istniejących rewizjach lub niepoprawne zapisane dane
zatrzymują start z krótkim komunikatem, bez ponownego użycia domyślnych.

Dotychczasowe aktualizacje REST i podpisane akcje Discord zapisują pełną
rewizję i przełączają wskaźnik w jednej transakcji. Krótka blokada
transakcyjna szereguje zapisy, przydziela kolejny numer konfiguracji lub
numer w obrębie profilu i pozwala zastosować starsze komendy do ostatniego
aktywnego stanu. Jawna aktywacja wymaga `expectedActivationVersion`.
Każde przełączenie zwiększa ten licznik, także przy powrocie do wcześniejszej
rewizji. Do cofnięcia konfiguracji używa się tego samego endpointu aktywacji
z numerem poprzedniej rewizji i aktualną wersją wskaźnika.

Ingestia przypina dotychczasowe ustawienia na czas jednego cyklu. Zmiana
w trakcie cyklu staje się widoczna przy następnym. Połączenie z bazą nie jest
trzymane podczas pobierania ofert, scoringu ani wysyłki. Ustawienia nowych
profili są przechowywane i wybierane przez konfigurację, a dostawcy i
scoring nadal używają bieżącego modelu legacy. Aktywacja nie modyfikuje
ofert, kolejki ani powiadomień.

### Prywatna konfiguracja przez REST

Wszystkie ścieżki poniżej mają prefiks `/api/admin/config` i wymagają
`X-WorkDone-Owner-Token`. Odpowiedzi mają `Cache-Control: no-store`. Treść
JSON ma limit 48 KiB i jest walidowana według schematu. `400` oznacza
niepoprawne dane, `404` brak rewizji, a `409` konflikt wersji. Brak
uprawnień jest obsługiwany przez istniejący filtr właściciela.

| Metoda i ścieżka | Zastosowanie |
| --- | --- |
| `GET /status`, `GET /active` | Stan legacy lub komplet aktywnej rewizji i wersja wskaźnika. |
| `POST /update` | Pola formularza `param`, `value` i opcjonalnie `expectedActivationVersion`. |
| `GET /profiles` | Ostatnia zapisana rewizja każdego profilu. Aktywny wybór znajduje się w `/active`. |
| `GET /profiles/{key}/revisions/{revision}` | Wskazana niezmienna rewizja profilu. |
| `POST /profiles/{key}/revisions` | Nowa rewizja z `expectedLatestRevision` i `settings`. |
| `GET /revisions?limit=20&before=4` | Historia uporządkowana od najnowszej. `before` jest wyłączny, a limit to 1–50. |
| `GET /revisions/{revision}` | Zapisana konfiguracja i numery rewizji profili. |
| `GET /revisions/{revision}/profiles/{key}` | Preferencje tego profilu po odziedziczeniu ustawień z wybranej konfiguracji. |
| `POST /revisions` | Nowa konfiguracja z `settings` i mapą `profiles` zawierającą wszystkie dziewięć kluczy. |
| `POST /revisions/{revision}/activate` | Aktywacja lub powrót do istniejącej rewizji z `expectedActivationVersion`. |

Dane przygotuj poza repozytorium i ogranicz dostęp do plików. Odczytaj
`/active`, zapisz kopię `revision.configuration`, a następnie zmień w
tej kopii ustawienia lub numery rewizji. Przykładowy plik żądania dla
`POST /profiles/JAVA_BACKEND/revisions`:

```json
{
  "expectedLatestRevision": 1,
  "settings": {
    "schemaVersion": 1,
    "displayName": "Profil testowy",
    "enabled": false,
    "priority": "MEDIUM",
    "roles": ["JAVA_BACKEND"],
    "criteria": { "keywords": [] }
  }
}
```

Prześlij plik po TLS i przekaż nagłówek przez stdin. Do utworzenia
konfiguracji użyj w ten sam sposób ścieżki `/revisions`. Po sprawdzeniu
odpowiedzi aktywuj wybrany numer z bieżącym `activationVersion`.

```sh
printf 'X-WorkDone-Owner-Token: %s\n' "$WORKDONE_OWNER_TOKEN" |
  curl -fsS --header @- -H 'Content-Type: application/json' \
    --data-binary "@$PRIVATE_CONFIGURATION_FILE" \
    "$WORKDONE_BASE_URL/api/admin/config/profiles/JAVA_BACKEND/revisions"
```

### Przełączenie V9 → V10

V10 dodaje powiązania konfiguracji, licznik aktywacji i wyłączone szablony.
V1–V9 i dane ofert pozostają w dotychczasowym schemacie. Obraz z PR #7
używa ustawień w pamięci, więc przywrócenie go zmienia zachowanie
konfiguracji nawet wtedy, gdy przechodzi health check. Po aktywacji
konfiguracji preferowana jest poprawka do przodu. Jeśli potrzebny jest
powrót przed V10, odtwórz kopię V9 w osobnym klastrze i uzgodnij nowe
zapisy ofert przed przełączeniem. Stare komendy konfiguracji nie przeniosą
zmian zapisanych przez V10 do pamięci starszego obrazu.

Przed wdrożeniem zapisz bieżące ustawienia legacy poza repozytorium,
przećwicz aktualizację na kopii V9 i porównaj stan ofert, decyzji, kolejki
oraz cache. Przed wznowieniem ingestii odczytaj `/status` i `/active`,
potwierdź dziewięć profili, wykonaj autoryzowany zapis próbny i sprawdź
jego trwałość po restarcie. Zakres kandydatów i obsługi dokumentów
pozostaje w 03C2.


## Profil kandydata od V11

Profil kandydata opisuje fakty i ich pochodzenie. Profile wyszukiwania
opisują oczekiwania wobec ofert. Aktywacja profilu kandydata nie aktualizuje
konfiguracji wyszukiwania, ofert ani wcześniej zapisanych ocen.

### Dokumenty i limity

Skan obejmuje DOCX, PDF z warstwą tekstową, TXT i Markdown w UTF-8.
Rozszerzenia są rozpoznawane bez względu na wielkość liter. Skan
uruchamia się ręcznie przez REST lub podpisane polecenie Discord
`refresh_cv`. Następny skan porównuje zawartość ze stanem zapisanym
w bazie. Katalog jest montowany tylko do odczytu. Do zapisania nowego
pliku w katalogu użyj tymczasowej nazwy i zmień ją po zakończeniu kopiowania.
Obraz Alpine skanuje wyłącznie pliki bezpośrednio w katalogu montowania.
Pliki modyfikowane w ostatnich 3 sekundach oraz pliki zmienione podczas
odczytu są odraczane. Linki symboliczne, ukryte wpisy oraz nazwy
rozpoczynające się od `~` lub `@` są pomijane.

| Zakres | Limit |
| --- | --- |
| Skan | Jeden na instancję, maksymalnie 128 wpisów, 16 dokumentów i dwa poziomy podkatalogów |
| Odczyt | 4 MiB na dokument, 20 MiB na skan |
| Wynik ekstrakcji | 32 000 jednostek UTF-16 na dokument, 128 000 na skan |
| Proces ekstrakcji | Jeden naraz, max 64 MiB sterty, 16 MiB pamięci bezpośredniej i 7 s na dokument |
| Budżet skanu parsera | Kolejny proces nie startuje po 60 s |
| DOCX i PDF | 128 części i 12 MiB po dekompresji DOCX, 30 stron PDF, tekst z treści dokumentu |
| Szkic i API | 64 wpisy, do 12 źródeł na wpis i 192 KiB treści żądania |

Ekstrakcja korzysta ze znanych nagłówków po polsku i angielsku oraz
ograniczonego słownika technologii. Wpisy rozdzielone znakiem `|`
umożliwiają proponowanie faktów z danymi stanowiska, edukacji, projektu
i kursu. Przykład syntetyczny:

```text
Doświadczenie
Studio Przykład | Programista | 2021-01 - 2022-05 | umowa o pracę
Umiejętności
Java, Postgres
Edukacja
Instytut Przykład | Informatyka | 2020 - 2021 | nieukończone
Języki
English
```

Niepasujące fragmenty wymagają ręcznego przeglądu. Sama wzmianka
o technologii trafia do kontekstu `SELF_REPORTED`. Staż zawodowy, poziomy
umiejętności, dyplomy i poziomy języka wymagają konkretnych danych.
Daty zachowują precyzję roku, miesiąca lub dnia. Okresy zatrudnienia
nie są sumowane. Skan PDF nie używa OCR, a parser DOCX czyta zwykły tekst
głównego dokumentu.

### Pochodzenie, przegląd i zatwierdzenie

`candidate_document_revision` przechowuje SHA-256, format, wersję parsera,
czas wykrycia, pierwszą ścieżkę względną i stan ekstrakcji. Bieżące ścieżki i ich dostępność
są przechowywane oddzielnie. Identyczne bajty zachowują tę samą rewizję pod
różnymi nazwami. Znana ścieżka ze zmienioną zawartością otrzymuje nową
rewizję. Usunięcie pliku oznacza źródło jako niedostępne i zachowuje
dowód w już zatwierdzonej wersji.

Wpis szkicu zawiera typowany fakt, decyzję `PROPOSED`, `ACCEPTED` lub
`REJECTED` oraz dowód `DOCUMENT` ze wskazaniem dokładnej rewizji albo
`OWNER` jako deklarację właściciela. Powtórzone technologie są łączone
w obrębie tego samego kontekstu. Zgodne stanowisko, organizacja i
okres zatrudnienia mogą mieć wspólny wpis z wieloma dowodami. Nakładające
się niezgodne okresy tego samego stanowiska i sprzeczne kwalifikacje
są widoczne w szkicu. Rozstrzygnięcie polega na poprawieniu dowodu,
ponownym połączeniu wpisów lub odrzuceniu sprzecznej propozycji.

Skan zmienia szkic i nigdy nie przełącza aktywnego profilu. Zatwierdzenie
wymaga ukończonego przeglądu i aktualnych numerów szkicu i aktywacji.
Transakcja zapisuje niezmienny profil z dowodami oraz przełącza pojedynczy
wskaźnik `active_candidate_profile`. Zatwierdzenie identycznej treści
ponownie wybiera istniejącą wersję. Cofnięcie profilu przełącza wskaźnik
na wcześniejszą zatwierdzoną wersję. Wcześniejsze rekordy tabeli
`candidate_profile_version` nie otrzymują zatwierdzenia przy migracji.

Dokumenty i surowy tekst nie są zapisywane w PostgreSQL. Rewizje zachowują
metadane źródeł i ograniczone propozycje, a zatwierdzone wersje fakty oraz
powiązania z dowodami. Są to dane prywatne, również w kopiach bazy. Ogranicz
dostęp do bazy i backupów. Usuń dane kontaktowe i zbędne szczegóły z opisów
przed zatwierdzeniem. Wektor lokalny ma 1024 wymiary, powstaje z zatwierdzonych
faktów w ustalonej kolejności, z zachowaniem kontekstu doświadczenia.
Aplikacja oblicza go w razie potrzeby i buforuje według numeru wersji.
Tekst dopasowania, wektor i dowody nie trafiają do dostawców ani do AI.

### API właściciela

Wszystkie ścieżki mają prefiks `/api/profile`. Odpowiedzi są prywatne z
`Cache-Control: no-store`. `400` oznacza nieprawidłowe dane, `404` brak
rekordu, `409` konflikt rewizji lub skan w toku.

| Metoda i ścieżka | Zastosowanie |
| --- | --- |
| `POST /scan`, `POST /rebuild` | Zleca skan i zwraca `202`. |
| `GET /status`, `GET /scan` | Aktywna wersja, stan szkicu i ostatni skan bieżącego procesu. |
| `GET /documents?limit=20&offset=0` | Inwentarz dokumentów z ograniczoną paginacją. |
| `GET /documents/revisions/{id}` | Metadane dokładnej rewizji dowodu. |
| `GET /draft` | Wpisy, decyzje i konflikty szkicu. |
| `POST /draft` | Zastępuje listę wpisów z `expectedRevision`. Początkowa wartość to `0`. |
| `POST /draft/approve` | Zatwierdza `expectedRevision` przy `expectedActivationVersion`. Pierwsza aktywacja ma oczekiwaną wartość `0`. |
| `GET /active`, `GET /versions?limit=20&before=4` | Aktywny profil lub ograniczona historia, od najnowszych. |
| `GET /versions/{version}` | Odczyt zatwierdzonej wersji. |
| `POST /versions/{version}/activate` | Przełączenie na zatwierdzoną wersję przy `expectedActivationVersion`. |

Polecenia poniżej zakładają zaufany endpoint TLS, token w środowisku
i pliki prywatne poza repozytorium. Zapisz szkic, przygotuj
`draft-edit.json` z numerem rewizji i pełną listą `entries`, uzupełnij
decyzje i rozstrzygnij konflikty. Fakt dodany ręcznie wymaga dowodu
`{"origin":"OWNER","documentRevision":null}`.

```sh
umask 077
profile_api() {
  printf 'X-WorkDone-Owner-Token: %s\n' "$WORKDONE_OWNER_TOKEN" |
    curl -fsS --header @- "$@"
}
profile_api -X POST "$WORKDONE_BASE_URL/api/profile/scan"
profile_api "$WORKDONE_BASE_URL/api/profile/scan"
profile_api "$WORKDONE_BASE_URL/api/profile/draft" > draft-review.json
profile_api -H 'Content-Type: application/json' --data-binary @draft-edit.json \
  "$WORKDONE_BASE_URL/api/profile/draft"
```

Odczytaj `/status` po zapisie. W prywatnym pliku `approval.json`
umieść `expectedRevision` z zapisanego szkicu i bieżące
`expectedActivationVersion`. Dla pierwszego zatwierdzenia jest to `0`.

```sh
profile_api -H 'Content-Type: application/json' --data-binary @approval.json \
  "$WORKDONE_BASE_URL/api/profile/draft/approve"
profile_api "$WORKDONE_BASE_URL/api/profile/active"
```

Podczas oczekiwania na pierwszy profil cykl raportuje
`waitingForCandidateApproval`. Dostawcy i obserwacja ofert działają,
a kolejka zachowuje próby i uprawnienia do powiadomień. Po aktywacji
następny cykl przypina wersję profilu i podejmuje najwyżej 32 pozycje.
