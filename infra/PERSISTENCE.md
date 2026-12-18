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
transakcjami. Niezmieniona obserwacja liczy się jako duplikat, a gotowa
do wznowienia rewizja jest przydzielana niezależnie od wyniku obserwacji.
Po wyczerpaniu prób właściciel może użyć
`POST /api/admin/assessments/{offerId}/revisions/{offerRevision}/requeue`
dla aktualnej rewizji. Decyzje `APPLIED` i `REJECTED` mogą zmienić wyłącznie
jawne akcje użytkownika.

W `STRUCTURED_V1` transakcja kończąca zapisuje stan przetwarzania, partię
ocen, oceny poszczególnych profili, wskaźnik bieżącej partii oraz ewentualną
rezerwację INSTANT. Błąd na którymkolwiek z tych etapów wycofuje całą
transakcję kończącą. Osobna aktualizacja oznacza nieudaną próbę, a zapisana
wcześniej rewizja treści pozostaje dostępna w kolejce.

Pole `completed` w metrykach ingestion oznacza, że cykl dotarł do końca
bez przerwania lub nieobsłużonego wyjątku. Wynik zapisu poszczególnych
ofert pokazują `processed`, `writeFailures` oraz
`assessments.assessmentWriteFailures`. Ostrzeżenie o błędzie podaje etap,
typ wyjątku, typ przyczyny, metodę aplikacji oraz SQLSTATE, jeśli jest dostępny.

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

W trybie LEGACY digest wybiera uprawnione, przetworzone oferty z pasma `DIGEST`. Panel
oczekujących obejmuje również pasma `INSTANT` i `TRACKING`. W STRUCTURED_V1
panel wymaga INSTANT i zgody na PENDING, a digest dopuszcza także INSTANT
ze zgodą na DIGEST. [Warunki i oznaczenia](MATCHING.md#routing-i-prezentacja-05d4e)

### V22 - trwała kolejka rekomendacji

W V22 tylko nowy zapis oferty może ustawić `outbox_eligible`. Istniejące
wiersze, również `PENDING` i niewysłane `NOT_SENT`, pozostają poza kolejką.
Migracja zachowuje historię dostaw i decyzje. `notification_item.offer_id`
jest kluczem głównym wspólnym dla wszystkich tras. Zużycie uprawnienia
i zapis wiadomości z odwołaniem do rewizji następują w jednej transakcji.
Dla `INSTANT` jest to transakcja kończąca ocenę, również przy zapisie partii
ocen. Wybór `LEGACY_FALLBACK` pozostaje na końcu przebiegu. `PENDING`
wywołuje podpisana akcja panelu, a `DIGEST` dotychczasowy harmonogram.

Każda część digestu dostaje własny wpis w `notification_outbox`. Wybieram
do 20 ofert według priorytetu i UUID. Zachowuję kolejność i oznaczenia
„Do weryfikacji” oraz „Tryb awaryjny”. Część zawiera nagłówek i pełne pozycje.
Dla zbyt długiej pozycji skracam tekst bez rozcinania pary surogatów.
Pomijam link, jeśli nie mieści się razem ze skróconą pozycją. Po zmianie
decyzji pomijam tylko wycofaną ofertę. Pusta część przechodzi w `CANCELLED`.
Kolejna część czeka na zakończenie automatycznych prób poprzedniej.

1. Co 5 sekund po zakończeniu poprzedniego wywołania dispatcher pobiera
   najwyżej jedną gotową wiadomość (`QUEUED` lub `RETRY_WAIT`).
   Krótka blokada `notification_control`, `SKIP LOCKED` i częściowy indeks
   unikalny ograniczają obciążenie do jednej aktywnej rezerwacji w bazie.
2. Przed przejściem z `CLAIMED` do `SENDING` sprawdzam token dzierżawy,
   bieżącą rewizję i URL, stan przetwarzania, decyzję, zgodę na trasę,
   aktywację profilu, dostępność i termin. Dla ocen strukturalnych
   sprawdzam też powiązanie z aktualną partią, konfiguracją i kandydatem.
   Zapisuję skład części i próbę w bazie, po czym zwalniam transakcję.
   Tuż przed HTTP ponownie sprawdzam w bazie token, czas pozostały na
   wysyłkę i cooldown. Budżet 25 sekund obejmuje nawiązanie połączenia
   i odbiór całej odpowiedzi. Po jego upływie anuluję żądanie.
   Decyzja podjęta już podczas HTTP może minąć się z wysyłką.
3. Dzierżawa trwa 60 sekund od rezerwacji i kolejne 60 od przejścia do
   `SENDING`. Po wygaśnięciu `CLAIMED` odzyskuję zadanie. Po wygaśnięciu
   `SENDING` ustawiam `UNKNOWN` i zachowuję token rozpoczętej próby.
   Spóźnioną odpowiedź zapisuję tylko dla tej próby i generacji. Potwierdzone
   429 aktualizuje wspólny cooldown także po zmianie generacji.
4. Tylko potwierdzenie z ID ustawia `SENT` i `DELIVERED` na powiązanych
   ofertach. Szczegółowy stan prób przechowuje outbox. Pole
   `offer_lifecycle.notification_state` po rozpoczęciu próby ma wartość
   `UNKNOWN` do potwierdzenia. Rozliczenie nie zmienia decyzji użytkownika.
5. Przy błędzie nawiązania połączenia lub 429 ponawiam do czterech prób
   łącznie, z przerwami co najmniej 5, 10 i 20 sekund. Przy 429 biorę
   większy z `Retry-After` i `retry_after`, zaokrąglam w górę do sekund,
   a bez poprawnej wartości przyjmuję 60 sekund. Wspólny cooldown
   rekomendacji pozostaje w PostgreSQL także po ostatniej próbie i restarcie.
   Błąd trwały lub wyczerpanie prób daje `DEAD_LETTER`. Timeout odpowiedzi,
   zerwanie połączenia, 408, 5xx i brak poprawnego ID dają `UNKNOWN`.
   Żaden z tych dwóch stanów nie uruchamia automatycznej wysyłki.

#### Kontrakt Discorda

[Create Message](https://docs.discord.com/developers/resources/message#create-message)
dopuszcza do 2000 znaków treści i 25 znaków `nonce`. Dla Bot API koduję
trwały UUID wiadomości w 22 znakach Base64 URL i ustawiam `enforce_nonce=true`.
Discord sprawdza ten sam identyfikator u tego samego autora tylko przez kilka
minut. Nie ma gwarancji exactly-once. [Execute Webhook](https://docs.discord.com/developers/resources/webhook#execute-webhook)
wywołuję z `wait=true`, żeby dostać obiekt wiadomości. Wybieram webhook
tylko przy braku kompletnej konfiguracji bota. Po próbie nie zmieniam
transportu. Zwykły webhook bez powiązania z aplikacją nie obsługuje
interaktywnych przycisków. Nowe przyciski `applied` i `reject` zawierają UUID i numer rewizji oferty w limicie
[100 znaków custom_id](https://docs.discord.com/developers/components/reference#custom-id).
[Rate limits](https://docs.discord.com/developers/topics/rate-limits#exceeding-a-rate-limit)
określają czas oczekiwania w sekundach, również ułamkowych.

#### Odzyskiwanie pojedynczej wiadomości

Z nagłówkiem `X-WorkDone-Owner-Token` odczytuję
`GET /api/admin/notifications?after=0`. Wynik zawiera flagę dispatchera,
liczniki stanów, cooldown i do 20 nierozstrzygniętych lub odrzuconych
wiadomości. Kolejną stronę pobieram po ostatnim ID.
`GET /api/admin/notifications/{id}` pokazuje powiązania z ofertami, wynik
i do 20 ostatnich decyzji. Odczyty nie uruchamiają wysyłki.

Przed odzyskaniem sprawdzam kanał i przyczynę błędu. Wywołuję
`POST /api/admin/notifications/{id}/recover` z bieżącą generacją i stanem.
Przykład potwierdzenia dostawy z ID odczytanym w Discordzie

```json
{"expectedState":"UNKNOWN","generation":0,"action":"CONFIRM_SENT","messageId":"123456789012345678"}
```

- `CONFIRM_SENT` dotyczy tylko `UNKNOWN`. Zapisuje potwierdzenie bez HTTP.
- `CANCEL` zamyka `UNKNOWN` lub `DEAD_LETTER` bez ponowienia.
- `RETRY` przywraca jedną wiadomość do kolejki z nowym budżetem prób.
  Dla `UNKNOWN` wymaga `"acknowledgeDuplicateRisk":true`. Może powstać
  duplikat. Przy ponowieniu `UNKNOWN` zachowuję nonce i porównuję skrót
  treści, celu wysyłki i uporządkowanego składu. Jeśli oferta wypadnie albo
  wiadomość się zmieni, wpis wraca do `UNKNOWN` bez wysyłki. Pierwotny
  skład pozostaje dostępny do potwierdzenia. Przy zmianie treści po
  jednoznacznym niepowodzeniu używam nowego nonce. Nadal obowiązują
  kwalifikacja, kontrola transportu i cooldown.

Sukces zwraca 204, błędna decyzja 400, a niezgodność ID, stanu lub generacji
409. W tej samej transakcji zapisuję autora, czas, poprzedni stan, błąd,
liczbę prób i decyzję w nieedytowalnym `notification_recovery`.
Nie zapisuję treści HTTP, tokenów ani adresów webhooków w outboxie.

### V23 - powiadomienia dla profili wyszukiwania

Pole `settings.notifications` jest opcjonalne w rewizji profilu. Brak pola
lub `null` dziedziczy dotychczasowe ustawienia globalne Discorda i globalny
harmonogram digestu. `{"enabled":false}` wyłącza dostawy dla profilu.
Ustawienia profilu dotyczą aktualnych ocen strukturalnych. W trybie LEGACY
obowiązuje globalny routing.

Utwórz rewizję przez `POST /api/admin/config/profiles/{key}/revisions` z
`expectedLatestRevision` oraz pełnym obiektem `settings`. Przykładowe
`settings.notifications` dla digestu wygląda tak.

```json
{
  "enabled": true,
  "channelId": "123456789012345678",
  "mode": "DIGEST",
  "schedule": {"days": ["MONDAY", "FRIDAY"], "time": "18:00"},
  "maxOffers": 10
}
```

Wskaż rewizję profilu w nowej rewizji konfiguracji i aktywuj ją przez
dotychczasowe API. `GET /api/admin/config/revisions/{revision}/profiles/{key}`
pokazuje ustawienia zapisane dla danego profilu. Kanał jest identyfikatorem
kanału Discord używanym przez Bot API. Token bota pochodzi z bieżących
ustawień środowiskowych. Kilka profili może podać ten sam kanał.

- `INSTANT` rezerwuje oferty z istniejącą zgodą na trasę natychmiastową.
  Limit `maxOffers` od 1 do 20 dotyczy rezerwacji w dobie warszawskiej i
  obejmuje także trasę `PENDING` z panelu. Limit pozostaje w bazie po
  restarcie i zmianie rewizji. Pomiń `schedule` dla `INSTANT`.
- `DIGEST` zbiera do `maxOffers` ofert z istniejącą zgodą na digest,
  według priorytetu i UUID. Wymaga jednego czasu `HH:mm` oraz listy od
  jednego do siedmiu różnych dni tygodnia. Obie wartości odnoszą się do
  `Europe/Warsaw`. Brakująca przy wiosennej zmianie czasu godzina
  przesuwa się o długość przerwy. Jesienią obowiązuje pierwsze wystąpienie
  powtórzonej godziny.
- Scheduler co minutę sprawdza ostatni należny termin każdego profilu,
  także po restarcie. Bierze pod uwagę oferty ocenione do czasu tego
  terminu. Starszych cykli po dłuższej przerwie nie odtwarza. Klucz cyklu
  to profil i lokalna data. Zapis cyklu, także pustego, oraz rezerwacje
  jego ofert zatwierdzają się razem. Kolejna aktywacja konfiguracji tego
  samego dnia nie uruchamia drugi raz zakończonego cyklu profilu.

Oferta trafia wyłącznie do profilu głównego z bieżącej zapisanej oceny.
Wspólny klucz oferty w `notification_item` chroni przed ponowną rezerwacją
na innej trasie i po zmianie profilu. Wiadomości zawierają klucz profilu.
Digest dziedziczony wybiera łącznie do 20 ofert, a części przypisuje
poszczególnym profilom, również gdy współdzielą kanał. Ponowienie części
digestu profilowego zachowuje kolejność w obrębie tego profilu. Wspólny
cooldown po odpowiedzi 429 obowiązuje dla wszystkich tras.

Nowe wpisy outboxa zapisują wersję aktywacji konfiguracji, rewizję profilu,
logiczny cel (`PROFILE_CHANNEL`, `GLOBAL_INSTANT` lub `GLOBAL_DIGEST`) i
skrót adresu dostawy. Zmiana aktywacji unieważnia stary wpis strukturalny
przed kolejną próbą zgodnie z kontrolą bieżącej oceny z 06A. Zmiana
globalnego adresu blokuje wysyłkę oczekującego wpisu ze skrótem poprzedniego
adresu. Rozpoczęte żądanie używa przypiętego adresu. Wpisy V22 zachowują
stan i skład. Jeżeli podjęły już próbę, ponowienie wymaga zgodności
oryginalnego skrótu żądania.

Diagnostyka `GET /api/admin/notifications` pokazuje ostatnie cykle
profili w `profileDigestCycles`. W tym widoku i w szczegółach wpisu
`GET /api/admin/notifications/{id}` widać wersje konfiguracji, profil
i cel dostawy. Adresy webhooków i tokeny pozostają w środowisku aplikacji.

### V24 - idempotencja interakcji Discord

Tabela `discord_offer_interaction` przechowuje identyfikatory odebranych
interakcji zapisu przez 15 minut. Rejestracja i mutacja importu lub decyzji
zatwierdzają się razem. Kolejny zapis usuwa wygasłe identyfikatory. Treść
formularza i token odpowiedzi nie są częścią tego rejestru.

Nowe karty zawierają UUID i rewizję. Decyzja sprawdza aktualną rewizję pod
blokadą wiersza oferty, korzysta z `user_decision` i wyłącza dalsze
powiadomienia dla tej oferty. Przy ponawianiu dostaw rozpoczętych przed
aktualizacją outbox może odtworzyć starszy format przycisków, o ile cały
odcisk wiadomości się zgadza. [Zachowanie przycisków](MANUAL-IMPORT.md#import-i-decyzje-w-discordzie).

### V25 - deduplikacja alertów e-mail

`email_alert_message` zapisuje wynik i liczniki dla aliasu skrzynki, skrótu
SHA-256 ID Gmail i wersji parsera. `email_alert_lead` przechowuje kanoniczny
URL, tożsamość portal/ID i wybrane metadane niepełnej oferty. Zapis jest
atomowy i używa tej samej blokady co pełne oferty. Szczegóły kontraktu i
ponownego przetwarzania opisują [Alerty e-mail](EMAIL-INGESTION.md#trwała-deduplikacja-09b9).

### V28 - przekazanie leada No Fluff Jobs

V25 zapisuje historię alertu i tożsamość leada. V28 dodaje tabelę
`nfj_lead_handoff`, aby zapamiętać skrót znormalizowanego żądania i wynik
przekazania. Klucze obce wiążą wpis z leadem oraz konkretną rewizją jego
oferty. Migracja zachowuje wszystkie wiersze V25 i ich stan. Import Gmail
nadal zapisuje `UNVERIFIED_INCOMPLETE` jako stan danych z alertu.

Wspólna blokada tożsamości serializuje przekazania i obserwacje ofert.
Powiązanie oraz zapis oferty, jej tożsamości, rewizji i cyklu życia są w tej
samej transakcji. Po jej zatwierdzeniu pipeline może podjąć nową rewizję
źródłową (`PROVIDER`). Ocena i ewentualny zapis w outboxie podlegają zwykłym
regułom. Powtórzenie zwraca zapisaną rewizję również po zmianie bieżącej
rewizji oferty. [API i odbiór](EMAIL-INGESTION.md#pilotaż-przekazania-jednej-oferty-no-fluff-jobs).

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
Sondy Java testują rzeczywiste repozytoria konfiguracji, profilu kandydata, ofert i alertów e-mail. Mała
syntetyczna fixture zawiera przypadki potrzebne do sprawdzenia wznowienia
historycznej kolejki i rozpoznawania tożsamości ofert.

`full` obejmuje te same kontrole, używając danych przepuszczonych przez
migracje V6 → V7 → V8 → V9 → V10 → V11 → V12 → V13 → V14 → V15 → V16 → V17 → V18 → V19 → V20 → V21 → V22 → V23 → V24 → V25. Sprawdza stan
historyczny, obrazy z PR #5, #7, #8 i #10 oraz kopie V8, V9, V10, V11 i V12.
Kopie V11 i V12 są odtwarzane w osobnych klastrach i migrowane do V25.
Wywołanie skryptu bez `--mode` domyślnie wykonuje pełną regresję.

```sh
(cd backend && bash ./gradlew --no-daemon test bootJar postgresFixtures)
docker build --platform linux/amd64 -t workdone-local:smoke ./backend
sh infra/smoke-test.sh --mode standard workdone-local:smoke
sh infra/smoke-test.sh --mode full workdone-local:smoke \
  ankane/pgvector@sha256:d3a9d8ac27bb7e05e333ef25b634d2625adaa85336ab729954b9e94859bf6fa7 0.5.1
```

Pierwszy przykład używa domyślnego PG17.10 z pgvector 0.8.2. Drugi sprawdza
zgodność z PG15.4 i pgvector 0.5.1. Dla pełnego testu PG17 pomiń oba
argumenty po nazwie backendu. Na obu wersjach tryb full wymaga przypiętych
obrazów backendu V8-V12 i odtwarza kopie na tej samej wersji PostgreSQL.
W CI tylko pełna regresja PG17 obejmuje też [próbę migracji logicznej 07A](pg17/README.md).
PG15 jest w niej źródłem migracji. Tryb standard pomija tę próbę.

CI dobiera zakres z różnicy względem bazy PR lub początku aktualizacji
`main`. Zmiana infrastruktury, workflow, zależności, zasobów Springa,
migracji, fixtur, repozytoriów lub orkiestracji wymaga trybu pełnego.
Tryb standardowy obejmuje dokumentację, zwykłe testy i wskazane pakiety
aplikacji, m.in. dostawców, analizę i zabezpieczenia. Klasy persystencji
w tych pakietach oraz sondy PostgreSQL uruchamiają pełny tryb. Nieznane
ścieżki i brak wiarygodnej różnicy wybierają pełny tryb. Obie strony
przeniesionego pliku są brane pod uwagę. Szczegóły znajdują się w
[`ci-regression-mode.py`](ci-regression-mode.py).

Pull requesty, push do `main` i harmonogram wybierają regresję PostgreSQL
17. Harmonogram wybiera pełny zakres. Aby uruchomić pełną regresję
ręcznie, wybrać **Actions → Verify and publish WorkDone → Run workflow**.
Pole `postgres` ma opcje `17` (domyślna), `15.4` i `both`.
Osobny wariant `17-legacy-cache` ogranicza regresję do próby LEGACY bez 07A.
Ręczne i tygodniowe przebiegi kończą się na weryfikacji.

W każdym przebiegu zadanie `build` uruchamia również `aiBudgetPostgresTest`, `notificationPostgresTest` i `gmailIndeedPostgresTest`
na osobnym kontenerze PostgreSQL 17.10 z pgvector 0.8.2. Testy tworzą własną
bazę i korzystają z lokalnych atrap HTTP. Wybór wersji w macierzy dotyczy
regresji Compose. Nie wyłącza testów budżetu, cache i outboxa. Błąd startu kontenera lub
jednego z tych testów przerywa build i blokuje pozytywny wynik kontroli `test`.

Gradle buduje JAR i sondy raz. Każde wybrane zadanie PostgreSQL pobiera
ten sam artefakt i sprawdza ID obrazu, SHA commita oraz sumę JAR-a sond.
Kontrola `test` wymaga sukcesu buildu i wszystkich wybranych zadań.
Publikacja po pushu do `main` używa tego samego przetestowanego obrazu.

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


## Obserwacje dostawców od V12

V12 dodaje opcjonalne `source_metadata` do niezmiennych rewizji ofert
oraz tabelę `provider_poll_window` dla Jobicy i Remotive. Migracja
pozostawia istniejące rekordy i nie zleca przeliczenia ofert.
Rewizje bez nowych metadanych zachowują dotychczasowy algorytm skrótu.
Dla nowych metadanych skrót obejmuje też obiekt danych źródłowych.

Zmiana samych metadanych może utworzyć rewizję bez zmiany decyzji,
wyniku dopasowania, liczby prób i uprawnień do powiadomienia. Gdy
oferta ma aktywne zgłoszenie przetwarzania, aktualizacja samych
metadanych może zostać odnotowana przy następnej obserwacji. Zmiana
głównej treści nadal przechodzi dotychczasową ścieżkę rewizji.
[Kontrakty i ograniczenia dostawców](PROVIDERS.md)

## Podgląd kwalifikacji Stage 04B

Podgląd czyta dokładną rewizję z `offer_content_revision` oraz istniejące
rewizje konfiguracji i profili. Używa metadanych V12. Odpowiedź nie jest
zapisywana w `offer_assessment`. Zmiany preferencji trafiają do nowych
rewizji JSONB z tym samym numerem schematu. Schemat bazy i migracje
V1–V12 zachowano bez zmian.
[Zasady dziedziczenia i podglądu](ELIGIBILITY.md)

## Ręczny import ofert od V13

V13 dopuszcza rewizje z pochodzeniem `MANUAL` i pustym `source_url`.
Oferty bez URL używają mapowania `manual_offer_text_identity` na UUID
`job_offers`. Rewizja i stan przetwarzania pozostają w istniejących tabelach.
Odroczony trigger wymaga rewizji ręcznej i mapowania tożsamości w tej samej
transakcji. Oferty z URL nadal wymagają aliasu. `manual_offer_import` zawiera
trwałe szkice i potwierdzenia zakończenia, z opcjonalnym odwołaniem do
niezmiennej rewizji. Zapis szkicu i rozstrzyganie tożsamości korzystają z tej
samej blokady transakcyjnej co obserwacje dostawców. Istniejące wiersze,
historia V1–V12, tempo pracy kolejki i okna odpytywania pozostają bez zapisów
migracyjnych. [Zasady importu i odbiór](MANUAL-IMPORT.md)

## Okno SOLID.Jobs od V14

V14 rozszerza ograniczenie `provider_poll_window` o `SOLID_JOBS`.
Okno godzinne jest rezerwowane przed pierwszym żądaniem z grupy i
trwa po restarcie. Pola listingu SOLID.Jobs stanowią opcjonalną część
istniejącego `source_metadata`, w tym listę niezależnych alternatyw
wynagrodzenia. Migracja zmienia wyłącznie ograniczenie tabeli okien.
[Kontrakt i zasady tożsamości](PROVIDERS.md#solidjobs)

## Projekty freelance od V15

V15 dodaje `FREELANCEHUNT` do istniejącego ograniczenia
`provider_poll_window`. Rezerwacja obowiązuje wszystkie procesy korzystające
z bazy. `Retry-After` może wydłużyć zapisane okno przed kolejną sesją.
Migracja zachowuje dotychczasowe dane i historię Flyway.

Typ oferty, pochodzenie klasyfikacji i dane projektu są opcjonalną częścią
`source_metadata` w rewizji. Brak typu oznacza `UNKNOWN`. Publiczny URL
i identyfikator projektu w przestrzeni Freelancehunt wskazują ten sam UUID.
Zmiana budżetu lub statusu dopisuje rewizję. Przy uboższej obserwacji
zachowywane są wcześniejszy opis i umiejętności. Jeśli URL należy już do
ręcznej oferty, obserwacja dostawcy ma własną rewizję pod tym samym UUID,
a aktywna treść i kolejka pozostają ręczne.

Zniknięcie projektu z listy pozostawia ostatni znany stan. Jawne zamknięcie
oraz ograniczenia lub niewiadome dotyczące dostępu blokują nowe
powiadomienia z cyklu. Zapis zachowuje wcześniejsze próby powiadomień,
decyzje właściciela i dotychczasowe rewizje.

## Tablice pracodawców od V16

`employer_board_poll_window` przechowuje termin ponownego pobrania,
czas ostatniej próby, czas zakończonego pobrania i pozycję rotacji.
Rezerwację rozstrzyga atomowo PostgreSQL. Klucz tablicy w bazie wynika
z typu ATS, regionu Lever i nazwy tablicy. `employer_origin_poll_window`
przechowuje termin blokady originu na podstawie `Retry-After`.

Greenhouse i Lever zapisują identyfikator ogłoszenia w przestrzeni
tablicy, niezależnej od nazwy źródła prezentowanej użytkownikowi. Ashby
używa kanonicznego `jobUrl`. Konflikt z przestrzenią innego źródła jest
raportowany. Obserwacja ATS tego samego URL może dopisać odrębną rewizję
pod UUID ręcznej oferty, z zachowaniem jej aktywnej treści i kolejki.
Przy brakującym opisie kolejna obserwacja tej samej tożsamości zachowuje
wcześniejszą treść.

Metadane i składniki wynagrodzenia trafiają do `source_metadata`
w istniejących rewizjach. Jawne `isListed=false` z Ashby może dopisać
rewizję dostępności tylko do znanej oferty z tej samej tablicy
i wyłączyć nowe powiadomienia. Zapis zachowuje wcześniejszy opis,
wynagrodzenie, decyzję i próby wysyłki.

## Oceny wieloprofilowe od V17

`offer_assessment_batch` grupuje niezmienne oceny tej samej rewizji
treści i zapisuje wybór główny albo brak pasującego profilu. V17 uzupełnia
`offer_assessment` o powiązanie z partią, rewizją oferty i wersją słownika.
Klucz obcy sprawdza właściciela rewizji. Dotychczasowe wpisy bez
identyfikatora treści są czytelne jako historia legacy.

Warunkowe zakończenie zadania, zapis partii i ustawienie wskaźnika
w `offer_lifecycle` są atomowe. Rezerwacja powiadomienia sprawdza ten
wskaźnik razem z aktualną treścią i aktywacjami. Zmiana treści może
pozostawić wcześniejszy wskaźnik oznaczony jako `STALE`. Jawny zapis
ręczny dodaje historię bez aktualizacji wskaźnika. Tryb dopasowania
należy do `settings.matchingMode` w niezmiennej konfiguracji.
[API i procedura aktywacji](MATCHING.md)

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
| Wynik ekstrakcji | 32 000 jednostek UTF-16 na dokument, 128 000 na skan. Wiersze powyżej 1000 jednostek są pomijane z oznaczeniem częściowej ekstrakcji |
| Proces ekstrakcji | Jeden naraz, 64 MiB sterty, 16 MiB pamięci bezpośredniej i jeden aktywny procesor JVM |
| Czas procesu | 7 s dla DOCX, TXT i Markdown. PDF domyślnie 20 s, zakres 15–25 s przez `WORKDONE_PROFILE_PDF_TIMEOUT_SECONDS` |
| Budżet skanu parsera | 60 s łącznie, w tym uruchomienia JVM. Ostatni proces dostaje najwyżej pozostały czas. Zakończenie procesu i zapis skanu mogą wydłużyć odpowiedź |
| DOCX i PDF | 128 części i 12 MiB po dekompresji DOCX, 30 stron PDF |
| Propozycje i szkic | Do 96 propozycji na dokument, 64 wpisy szkicu, 12 dowodów na wpis i 192 KiB treści żądania |

Parser DOCX czyta akapity, tabulatory, podziały wiersza, listy i tabele
w kolejności zapisanej w głównej części dokumentu. Sąsiadujące fragmenty
tego samego wiersza zachowują odstępy zapisane w XML. Tabele użyte jako
kolumny są czytane komórkami. Obsługiwane są pola tekstowe z `w:txbxContent`.
Jeśli alternatywny wariant w Wordzie zawiera odczytany tekst, zastępczy
wariant nie jest dopisywany drugi raz. Kolejność z pliku może się różnić
od układu wizualnego pływających elementów. Parser nie odczytuje osobnych
nagłówków, stopek, obrazów ani załączników. DTD i odwołania zewnętrzne
są blokowane. PDF jest czytany z warstwy tekstowej w kolejności pozycji.
Skomplikowane układy PDF mogą wymagać przeglądu. OCR i zewnętrzne AI
nie są używane.

Parser i słownik w wersji 2 rozpoznają polskie i angielskie sekcje
zatrudnienia, umiejętności, projektów, edukacji, szkoleń i języków.
Przykład wielowierszowego wpisu:

```text
Doświadczenie zawodowe
Programista Java
Firma: Studio Przykład
03.2020 – obecnie
Umowa o pracę

Umiejętności techniczne
Java 21, Spring Boot, PostgreSQL, Docker Compose

Edukacja i szkolenia
Uniwersytet Przykład
Kierunek: Informatyka (nieukończone)

Języki
Angielski: B2
Niemiecki
```

W zatrudnieniu można użyć też zapisu `stanowisko at firma` lub osobnych
etykiet stanowiska i firmy. Daty zachowują precyzję roku, miesiąca lub dnia.
Obsługiwane są między innymi `2024-03`, `03/2024`, `03.2024`, `Mar 2024`
i jawne oznaczenia trwającego zatrudnienia. Zapis z separatorem `|`
pozostaje dostępny. Rozpoznawanie języków odczytuje jawne poziomy CEFR
i oznaczenia języka ojczystego. Brak danych pozostawia poziom `UNKNOWN`.

Wzmianki w sekcjach umiejętności i podsumowania są zapisywane jako
`SELF_REPORTED`. Sekcje oznaczone jako projekty własne, kursy lub edukacja
nadają odpowiednio kontekst `PERSONAL_PROJECT`, `COURSE` lub `EDUCATION`.
Wzmianki w opisach zatrudnienia i ogólnego portfolio trafiają do `UNKNOWN`.
Sam zapis technologii nie potwierdza doświadczenia komercyjnego, czasu
używania ani poziomu zaawansowania. Parser proponuje status ukończenia
edukacji i zachowuje pole kierunku, gdy da się je odczytać bez przypisywania
stopnia naukowego.

#### Diagnostyka skanu

Po ukończeniu `GET /api/profile/scan` zwraca maksymalnie 16 podsumowań
dokumentów. Każde może zawierać ścieżkę względną, identyfikator dokładnej
rewizji, stan, liczbę propozycji i kody z ostatniego skanu. Podsumowanie
jest dostępne dla właściciela i przechowywane w pamięci do następnego skanu
lub restartu. Szczegóły dokumentu dostępne po restarcie mają zapisany
stan i wersję parsera.

| Kody | Znaczenie |
| --- | --- |
| `FACTS_RECOGNIZED`, `NO_RECOGNIZED_FACTS`, `PARTIAL_EXTRACTION`, `UNRECOGNIZED_SECTIONS` | Wynik rozpoznawania faktów, niekompletne wpisy lub nierozpoznane fragmenty |
| `NO_EXTRACTABLE_TEXT`, `UNSUPPORTED_LAYOUT`, `MALFORMED_DOCUMENT` | Brak tekstu, nieobsługiwana część lub układ DOCX albo błąd formatu |
| `FILE_SIZE`, `ZIP_ENTRIES`, `ZIP_EXPANSION`, `PDF_PAGES`, `PDF_ENCRYPTED`, `OUTPUT_LIMIT`, `WORKER_MEMORY`, `WORKER_DIRECT_MEMORY` | Limit danego dokumentu lub procesu. Gdy plik da się odczytać w limicie wejścia, wynik może być zapisany jako rewizja |
| `SOURCE_NOT_READY`, `SCAN_BYTES`, `SCAN_TEXT`, `SCAN_TIME` | Plik jeszcze się zmienia lub zabrakło budżetu tego skanu |
| `WORKER_TIMEOUT`, `WORKER_UNAVAILABLE` | Nieudana próba procesu. Kolejny skan uruchomiony przez właściciela może ponowić próbę |
| `PROPOSAL_LIMIT` | Dokument przekroczył limit propozycji. Fakty strukturalne trafiają na listę przed technologiami |
| `CACHED_REVISION` | Wykorzystano zapisaną rewizję. Szczegółowy kod pierwotnej próby był dostępny w podsumowaniu skanu, który ją utworzył |

W jednym skanie przetwarzanie jest wykonywane najwyżej raz dla danego
SHA-256, również przy błędzie przejściowym. Ponowna próba wymaga kolejnego
ręcznego skanu. Błąd przejściowy nie zajmuje pary SHA-256 i wersja parsera,
więc późniejsze powodzenie nie wymaga zmiany pliku.

### Pochodzenie, przegląd i zatwierdzenie

`candidate_document_revision` przechowuje SHA-256, format, wersję parsera,
czas wykrycia, pierwszą ścieżkę względną i stan ekstrakcji. Bieżące ścieżki i ich dostępność
są przechowywane oddzielnie. Identyczne bajty zachowują tę samą rewizję
w ramach wersji parsera pod różnymi nazwami. Pierwszy skan wersją 2 tworzy
nową rewizję dla niezmienionego dokumentu z wersji 1 i zachowuje jego
identyfikator również po zmianie nazwy. Rewizja 1 oraz związane z nią
dowody pozostają dostępne. Znana ścieżka ze zmienioną zawartością otrzymuje
nową rewizję. Usunięcie pliku oznacza źródło jako niedostępne. Wersja 2
korzysta ze schematu V11 i nie wymaga migracji bazy.

Wpis szkicu zawiera typowany fakt, decyzję `PROPOSED`, `ACCEPTED` lub
`REJECTED` oraz dowód `DOCUMENT` ze wskazaniem dokładnej rewizji albo
`OWNER` jako deklarację właściciela. Powtórzone technologie są łączone
w obrębie tego samego kontekstu. Zgodne stanowisko, organizacja i
okres zatrudnienia mogą mieć wspólny wpis z wieloma dowodami. Nakładające
się niezgodne okresy tego samego stanowiska i sprzeczne kwalifikacje
są widoczne w szkicu. Rozstrzygnięcie polega na poprawieniu dowodu,
ponownym połączeniu wpisów lub odrzuceniu sprzecznej propozycji. Skan
zachowuje obecne wpisy szkicu. Wolne miejsca uzupełnia najpierw nowymi
faktami strukturalnymi, potem wzmiankami o technologiach. Podsumowanie
pokazuje `omittedDraftEntries` i `omittedEvidence`, gdy zabraknie miejsca.
Propozycje źródłowe pozostają w rewizji dokumentu, więc po zwolnieniu miejsca
kolejny skan może je dodać z tej rewizji.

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

### Wykorzystanie zatwierdzonych faktów w 05D.4d

W ocenie wskazuję numer wersji kandydata i indeksy `candidateEntries`
liczone od 1 w przekazanej liście. Na tej podstawie mogę odszukać fakt
i jego dowody `DOCUMENT` lub `OWNER` w konkretnej wersji. Pomijam
`PROPOSED` i `REJECTED` bez przesuwania indeksów. Raport prywatny
zachowuje tylko liczbę wskazanych wpisów przy ustaleniu.

`Project` dokumentuje zadania i technologie. Nie ma dat i nie potwierdza
zatrudnienia. Czas używania konkretnej technologii odczytuję z
`Skill.documentedMonths` w odpowiednim kontekście. Opisy, nazwy repozytoriów,
daty ukończenia kursów oraz historia Git nie służą do wyliczania miesięcy.
Reguły dotyczą wyłącznie odczytu. Schemat faktów, przegląd, aktywacje,
historia ocen i baza pozostają bez zmian.
[Sposób oceny dowodów](MATCHING.md#kwalifikacje-05d4d)

### Odbiór istniejących plików po zmianie parsera

1. Zapisać kopię bazy według procedury wdrożeniowej oraz odnotować aktywny
   profil i numer aktywacji z `GET /api/profile/status`. Pozostawić pliki w
   tym samym katalogu tylko do odczytu.
2. Uruchomić pojedynczy skan z nagłówkiem właściciela i odczytać
   `GET /api/profile/scan` po stanie `COMPLETE`. Sprawdzić oczekiwaną
   liczbę znalezionych plików, kody diagnostyczne, liczbę propozycji, czas
   skanu i zużycie pamięci kontenera.
3. Porównać wersje na `GET /api/profile/documents` i zachowane identyfikatory
   z `GET /api/profile/documents/revisions/{id}`. Dla odczytanych dokumentów
   sprawdzić rewizję v2 oraz dostępność wcześniejszej rewizji v1. W przypadku
   przejściowego wyniku ponowić ręcznie po ustaniu przyczyny. Przy powtarzalnym
   limicie ocenić kod i uzupełnić brakujące fakty dowodem `OWNER`.
4. Przejrzeć `GET /api/profile/draft`, zweryfikować fakty z dokumentami i
   rozstrzygnąć konflikty. Porównać numer aktywacji przed i po skanie. Gdy
   właściciel zakończy przegląd, może osobno zatwierdzić szkic.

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


## Cache diagnostyki semantycznej od V18

`semantic_embedding_cache` przechowuje wektory `vector(384)`, znaczniki czasu
i metadane tokenizacji. Klucz główny obejmuje SHA-256 pełnej tożsamości
reprezentacji, SHA-256 wejścia i cel prefiksu. Dla kandydata skrót wejścia
uwzględnia numer zatwierdzonej wersji. Trafienie dla zmienionej rewizji oferty
wymaga identycznego wejścia po wyodrębnieniu wymagań. Wektory są prywatnymi
danymi pochodnymi, a treść wejścia pozostaje poza tabelą.

Insert i ewentualne usunięcie najstarszego wpisu są jedną transakcją.
Blokada transakcyjna szereguje zapis i utrzymuje limit 10 000 wpisów.
Porównanie odbywa się w Javie na zweryfikowanych wektorach, bez indeksu ANN.
Tabela historycznych embeddingów 1024D i klucze `local-v1` zachowują swój format.

Diagnoza jest opcjonalną częścią istniejącego `offer_assessment_batch.summary`
w polu `semantic`. Zapis korzysta z dotychczasowej transakcji zakończenia
przetwarzania i kontroli dzierżawy. Usunięcie danych pochodnych w cache
nie usuwa oceny ani jej skrótów. Starsze oceny zachowują oryginalny JSON.

## Budżet AI od V19

Migracja dodaje dwie tabele. Nie przepisuje ofert, wektorów, profili ani
historycznego cache AI. W `offer_ai_account` kluczem jest dostawca i stały
alias konta. Pierwsze użycie ustala tryb puli. W trybie `MODEL` liczę
osobno każdy model, w `ACCOUNT` sumuję wszystkie modele i stosuję wspólny
cooldown. Sprzeczny tryb blokuje wywołania. Wszystkie instancje muszą
używać tej samej bazy, zsynchronizowanych zegarów, tych samych aliasów
i limitów dla wspólnej puli. Zmiana aliasu tworzy nową pulę. Nie używaj
klucza API ani danych osobowych jako aliasu.

W `offer_ai_attempt` zapisuję UUID, dostawcę, alias, model, rodzaj skanu,
czasy, stan, kod błędu, liczbę tokenów i termin końca przerwy.
Nie zapisuję treści żądania ani odpowiedzi. Każda krótka transakcja
blokuje wiersz konta przez `FOR UPDATE`. Przy izolacji `READ COMMITTED`
kolejny odczyt widzi rezerwacje zatwierdzone podczas oczekiwania na blokadę.

1. W jednej transakcji sprawdzam cooldown, limity i zapisuję `RESERVED`.
   Liczę również próby w toku. Ruchome okna mają 60 i 86400 sekund.
   Dokładnie na dolnej granicy próba wypada z okna. Północ i restart
   nie zerują liczników. Limit przebiegu jest dodatkowy i pozostaje w pamięci.
2. Przed POST ponownie sprawdzam przerwę i zmieniam stan na `SENDING`.
   Okno liczę od tego momentu, a do tego czasu od rezerwacji.
   Wysyłka następuje dopiero po zatwierdzeniu. Próba w otwartej transakcji
   aplikacji jest odrzucana. Nie utrzymuję blokady ani transakcji podczas HTTP.
3. Po odpowiedzi zapisuję `SUCCESS` albo `ERROR` i termin przerwy.
   Timeout, zerwane połączenie lub przerwanie dają `UNKNOWN`. Przy kolejnej
   rezerwacji na koncie odzyskuję porzucone próby pod tą samą blokadą.
   Dla `RESERVED` odmierzam 30 s od `reserved_at`, dla `SENDING` pełne
   30 s od `sent_at`. Jeśli wysyłka zaczęła się 29 s po rezerwacji,
   próbę można uznać za porzuconą dopiero w 59. sekundzie. Odzyskanie
   zmienia stan na `UNKNOWN` i zachowuje poprzedni stan w polu `failure`.
4. Nierozstrzygnięta próba nadal obciąża oba okna. Nie ponawiam wysyłki.
   Tylko wpis z `sent_at` może przyjąć spóźniony wynik. Pierwszy rozstrzygający
   wynik ustala stan i rozliczenie tokenów. Kolejne rozliczenie tego samego
   UUID może jedynie wydłużyć przerwę. Zapis wyniku i aktualizacja terminu
   przerwy należą do jednej transakcji.

Jeżeli proces zakończy się przed zapisem odpowiedzi lub zawiedzie zapis
w bazie, pozostaje pełne obciążenie. Nie da się wtedy odtworzyć nagłówków,
które były dostępne tylko w pamięci procesu.

Rezerwuję po jednym tokenie na bajt UTF-8 całego JSON, 128 na narzut
szablonu i 256 na maksymalną odpowiedź. To zachowawczy szacunek.
Dodatnia całkowita wartość `usage.total_tokens` (Groq, OpenRouter, OpenAI) lub
`usageMetadata.totalTokenCount` (Gemini) zastępuje szacunek w obu oknach,
również gdy jest większa. Bez wiarygodnej wartości zostaje rezerwacja.
Nie sumuję szacunku i rzeczywistego zużycia tej samej próby. Przekroczenie
szacunku obciąża następne decyzje. Nie mogę cofnąć wysłanych żądań ani
kontrolować innych aplikacji korzystających z konta.

Wygaśnięcie okna nie usuwa wpisów. Nie ma automatycznego czyszczenia historii.
Przed zmianą trybu puli wyłącz eksperyment we wszystkich instancjach,
odczekaj pełną dobę od ostatniej próby i sprawdź, czy minęły wszystkie
przerwy. Zmianę `pooling` w wierszu konta uzgodnij z konfiguracją instancji.
Po odtworzeniu starszej kopii bazy pozostaw AI wyłączone do potwierdzenia
pozostałych limitów i resetów u dostawcy.

### Lokalny test budżetu

Z katalogu głównego uruchom jednorazową bazę na wolnym porcie 55439.
Zadanie tworzy losową bazę testową, migruje do V18, dodaje syntetyczne
wiersze i sprawdza ich zachowanie oraz historię Flyway po V21.
Drugi zestaw zaczyna od V19 z historycznym wpisem cache i rezerwacją
budżetu. Sprawdza migrację, współbieżność, restart, wygaśnięcie, retencję
i awarię tabeli. Trzeci zestaw
sprawdza migrację V20 do V21 z blokadą w bazie, API właściciela i wyścig
decyzji z rozliczeniem i retencją. Każdy zestaw ma obowiązkowy w CI tag
`ai-postgres` i usuwa po testach swoją bazę. Atrapa HTTP nasłuchuje na localhost.

```sh
docker run --rm -d --name workdone-budget-test -p 127.0.0.1:55439:5432 \
  -e POSTGRES_PASSWORD=fixture \
  pgvector/pgvector@sha256:feb68f4f15446397d8cac7f4fe48fe4586de83160d1fc48b46283312d1a33966
docker exec workdone-budget-test pg_isready -U postgres -h 127.0.0.1
# Gdy serwer przyjmuje połączenia
(cd backend && bash gradlew build aiBudgetPostgresTest)
docker stop workdone-budget-test
```

### Blokady dostępu od 05C.4

W 05C.4 wykorzystuję `failure` i `finished_at` rozliczonych prób
`ERROR` z V19. Wśród błędów od `NO_COST_VERIFIED_AT` włącznie sprawdzam
`BILLING_BLOCKED`, `QUOTA_EXHAUSTED` i `AUTHENTICATION_FAILED` dla dostawcy
i konta oraz `MODEL_UNAVAILABLE` dla tego samego modelu. Blokada konta ma
pierwszeństwo. Nie ograniczam odczytu do ruchomej doby. Wcześniejszy,
ogólny kod `PERMANENT` nie identyfikuje przyczyny, więc nie zmieniam jego
znaczenia wstecz. Przy przejściu na 05C.4 wymagam pełnego potwierdzenia.

Sprawdzam blokadę przed cache, pod blokadą wiersza konta przy rezerwacji
i zmianie na `SENDING` oraz przed rozpoczęciem HTTP. [Ponowne potwierdzenie](DEPLOYMENT.md#ponowne-potwierdzenie-dostępu-ai)
zmienia wersję konfiguracji. Poprzednia wersja nadal widzi blokadę.
Nie usuwam błędów, tokenów ani cooldownów. Zakładam zgodny czas UTC instancji
i zachowanie historii. Po awarii zapisu błędu znam tylko ostatni zatwierdzony
stan, więc przywracam dostęp dopiero po uzgodnieniu z panelem dostawcy.

## Cache oceny ogłoszenia od V20

Rozwijam `AiAnalysisCacheStore` i jego implementację JDBC. Wpisy V5
w `ai_analysis_cache` mają fingerprint oferty bez pełnego kontraktu żądania.
Zachowuję ich schemat i treść. Nie odczytuję ich w eksperymencie i nie
przepisuję do `offer_ai_cache`. Cache wektorów i historia ocen pozostają osobne.

Klucz jest skrótem SHA-256 z dostawcy, aliasu konta, dokładnej nazwy modelu,
skrótu docelowego URI, zadania, wersji promptu, normalizacji i minimalizacji
oraz schematu odpowiedzi, skrótu JSON ogłoszenia i skrótu ciała POST.
Ten sam JSON ogłoszenia trafia do pola użytkownika. Sortuję klucze map
w żądaniu. Dzięki temu zmiana instrukcji lub parametrów generacji powoduje
chybienie również przy niezmienionej nazwie modelu. Przy zmianie reguł
aktualizuję wersje w `OfferAiContract` i `OfferAiInput`. Rotacja klucza API
nie wymaga zmiany aliasu. Nagłówki uwierzytelniające nie wchodzą do klucza.
Dwie oferty z różnych źródeł mogą współdzielić ocenę, jeśli po przygotowaniu
model otrzymuje te same dane. Zmiana poza obciętym fragmentem, która nie
zmienia wejścia ani flagi obcięcia, nie wymusza powtórki.

Przy przejściu z `listing-nfkc-v1` na `listing-nfkc-v2` zmienia się klucz.
Dla tego samego ciała POST sprawdzam też klucz v1, wyłącznie w celu wykrycia
aktywnej lub nierozstrzygniętej próby. Nie używam oceny z innej wersji.
Od 05C.4 `transport-v2` uwzględnia też wersję routingu, wykonawcę
i oczekiwaną nazwę w odpowiedzi. Parametry rozumowania, schemat i limity
wchodzą do skrótu ciała POST. Sprawdzam oba dawne klucze dla aktywnych
rezerwacji. W obrębie jednego dostawcy nadal sprawdzam zgodność wejścia,
endpointu, konta i modelu przy przejmowaniu klucza.

Osobno, przed sprawdzeniem uprawnień do wyniku, wykonuję jeden odczyt
`pendingDispatch` dla każdego rozważanego klienta. Łączę rezerwację w
`offer_ai_cache` z próbą po UUID. Porównuję `input_sha256` i nazwę zadania
z pierwszej części `contract`, niezależnie od dostawcy i wersji kontraktu.
Uwzględniam tylko wysłane próby `SENDING` i `UNKNOWN`. Odczyt nie pobiera
`score`, nie zakłada rezerwacji i nie zmienia budżetu. Spóźnione rozliczenie
zmienia stan próby, a decyzja właściciela z V21 usuwa powiązaną rezerwację.
Obie operacje kończą ochronę tej konkretnej wysyłki. Pozostałe blokady,
uprawnienia do wyniku i limity nadal obowiązują.

Przy aktualizacji wyłączam stare instancje przed uruchomieniem nowych.
Starszy kod nie sprawdza blokad nowej wersji.

W tabeli zapisuję skróty, wersje, terminy i UUID próby 05C.1, z której
wynikają dostawca, konto i model. Jedynym polem wyniku jest liczba `score`.
Nie utrwalam treści oferty, promptu, odpowiedzi ani uzasadnienia w cache.

1. Krótka transakcja zakłada wiersz z UUID właściciela albo sprawdza istniejący
   pod blokadą wiersza. Czas wyznacza PostgreSQL. Rezerwacja przygotowania
   trwa 30 s. Kolejny skan pomija zajęty klucz bez czekania na HTTP.
   Po wygaśnięciu mogę przejąć rezerwację, jeśli nie doszło do wysyłki.
   Dotyczy to również `UNKNOWN` z pustym `sent_at`, gdy mechanizm 05C.1
   odzyskał porzuconą próbę `RESERVED`.
2. W tej samej krótkiej transakcji, w której 05C.1 sprawdza przerwę i ustawia
   `SENDING`, przypisuję UUID próby do wciąż ważnej rezerwacji i przedłużam
   ją do 2 minut. Wysyłam dopiero po zatwierdzeniu. Podczas HTTP nie trzymam
   transakcji ani blokady wiersza.
3. Dwie minuty wyznaczają czas na zapis wyniku przez właściciela.
   Po tym czasie sprawdzam stan powiązanej próby w `offer_ai_attempt`.
   Wysłana próba (`sent_at` ustawione) w stanie `SENDING` lub `UNKNOWN`
   nadal blokuje przejęcie, zwolnienie i usunięcie klucza. Ochrona działa
   też po restarcie i po wyjściu próby z obu okien budżetu. Nie ma ponowienia
   ani przejścia do kolejnego dostawcy. Zapis oceny wymaga ważnej rezerwacji,
   zgodnego UUID właściciela i stanu `SUCCESS`. Spóźniona odpowiedź rozlicza
   tylko próbę 05C.1. Po rozstrzygnięciu (`SUCCESS` lub `ERROR`) wygasły klucz
   można ponownie zarezerwować. Kolejny POST wymaga pełnej kontroli budżetu.
4. Domyślna ważność wynosi 168 h od zapisu. Tydzień obejmuje powtórne
   publikacje i skany z kilku dni, a ogranicza czas użycia oceny po zmianie
   modelu pod tym samym identyfikatorem. Po 336 h od zapisu wpis kwalifikuje
   się do usunięcia. Drugi tydzień pozwala odróżnić wygaśnięcie od pierwszego
   odczytu. Ponowne przejęcie klucza zastępuje stary wynik wcześniej.
   Porzucone rezerwacje bez wysyłki i rozstrzygnięte próby bez wyniku
   w cache kwalifikują się do usunięcia po godzinie od przejęcia klucza.
   Co godzinę usuwam do 1000 wierszy z pominięciem zablokowanych, także przy
   wyłączonym eksperymencie. Zaległości po przerwie mogą wymagać kilku cykli.
   Czyszczenie nie usuwa prób, rozliczeń, historii ofert ani ocen.

Jeżeli wysyłka pozostanie nierozstrzygnięta, blokada nie wygaśnie sama.

## Audyt decyzji od V21

[Odczyty administracyjne](AI-API.md) używają transakcji tylko do odczytu
z izolacją `REPEATABLE READ`. Widok budżetu korzysta z tych samych agregatów
i reguł odmowy co rezerwacja. Nie tworzy wiersza konta, nie blokuje go
i nie odzyskuje porzuconych prób. V21 dodaje indeksy do historii i wysyłek
oraz tabelę `offer_ai_release`. Nie zmieniam danych V19 ani V20 przy migracji.

Przed [decyzją](AI-API.md#zwolnienie-jednej-blokady) sprawdzam stan u dostawcy.
W krótkiej transakcji `READ COMMITTED` blokuję konto, wiersz cache dla
potwierdzonego klucza i UUID, a następnie próbę. Po oczekiwaniu na konto
odczytuję aktualny stan. Rozliczenie, które wygrało wyścig, wyklucza zwolnienie.
Wymagam wygaśnięcia rezerwacji cache i upływu co najmniej 30 s od `sent_at`.
Porzucone `SENDING` przechodzi w `UNKNOWN` z kodem `SENDING`, tak jak przy
odzyskiwaniu w 05C.1. Istniejące `UNKNOWN` pozostaje bez zmian.

Zapisuję UUID próby jako klucz główny, skrót klucza cache, UUID właściciela
rezerwacji, poprzedni stan, czas, rolę `owner` i uzasadnienie. W tej samej
transakcji usuwam wyłącznie powiązaną blokadę, ponownie sprawdzając UUID
próby, klucz i właściciela. Po błędzie transakcja wycofuje także audyt
i odzyskanie. Powtórzenie nie zmienia historii. Decyzja nie zwraca budżetu
i nie skraca przerwy. Spóźniony wynik może nadal rozliczyć tę próbę.
Nie uprawnia do zapisu w cache po przejęciu klucza. Kolejny niezależny
skan podlega normalnej kontroli budżetu.

## Przyszłe jednostki budżetu

W 05B.1 rozszerzę rezerwację próby o pozycje z jednostką, zakresem puli,
oknem, ilością zarezerwowaną i rozliczoną. Jedno UUID powiąże żądanie,
liczbę wejść w batchu, tokeny wejściowe, wyjściowe z rozumowaniem i ewentualne
Neurons. Każda pozycja będzie mieć własny limit i regułę resetu. Miesiąc
rozliczeniowy wymaga strefy, daty początku i końca. Nie zastąpi go ruchome
30 dni. Dla Cloudflare potrzebna jest doba od 00:00 UTC i wersjonowany,
konserwatywny przelicznik z zaokrągleniem w górę.

Pod tą samą blokadą konta sprawdzę wszystkie jednostki przed zapisaniem
całego batcha. Brak jednej puli odrzuci całą rezerwację. Uwzględnię tylko
unikalne chybienia cache. Po częściowej odpowiedzi rozliczę znane pozycje
jeden raz, zachowam szacunki dla pozostałych i wstrzymam powtórkę niepewnych
wejść. Bez wiarygodnej górnej granicy kosztu odrzucę wysyłkę. Nie sumuję
różnych jednostek w jednym liczniku. W 05C.4 pozostają dotychczasowe
okna i łączny licznik tokenów.
