# Dostawcy i plan wyszukiwania

Cykl przypina aktywną konfigurację. Tryb legacy może użyć zapasowego
wyszukiwania Java/Polska. Po jawnej aktywacji `STRUCTURED_V1` planer
używa włączonych rewizji profili z efektywnymi słowami kluczowymi,
rynkami i zakresem zatrudnienia lub freelance. Profil bez kryteriów
lub rynków nie rozszerza planu. Pusty plan wstrzymuje pobrania i kolejkę.
Słowa wychodzące pochodzą z konfiguracji właściciela. Ocena lokalna może
użyć kilku profili dla jednej oferty. [Aktywacja planowania](MATCHING.md)

Plan rozpatruje do 64 obsługiwanych kryteriów na dostawcę. Na dostawcę przypadają najwyżej cztery
różne kombinacje parametrów wyszukiwania. Współdzielone zapytanie
zachowuje wszystkie przypisane kryteria. SOLID.Jobs wyznacza cztery
kombinacje po uwzględnieniu działów oraz parametrów wspólnej grupy.
Poprawne rekordy trafiają do trwałej obserwacji. Dotychczasowe filtry
dopasowania i sygnały lokalizacji działają w cyklu przetwarzania.
Aktywny profil kandydata nadal jest wymagany do pobrania zadań z kolejki.
Limit pobrania z kolejki pozostaje równy 32.

W trybie STRUCTURED_V1 dla zapytań zależnych od profilu pierwszeństwo ma
profil najdłużej oczekujący na próbę HTTP. Przy równym czasie rozstrzyga
priorytet od `MAIN` do `LOW`. Plan bierze po jednym kontekście z każdego
profilu w kolejności od najdawniej odpytywanego, a następnie przechodzi
do kolejnych kontekstów. SOLID.Jobs przeplata również działy. Jedno
wykonane zapytanie pokrywa wszystkie równoważne kryteria. Plan pominięty
przez limit HTTP, limit wyników lub okno odpytywania czeka na kolejne
uruchomienie. Próba HTTP z błędem transportu również zużywa budżet.

Migracja V26 dodaje historię prób do istniejącej tabeli okien dostawców.
Osobne miejsca dla profilu, rynku i wariantu zapytania mają stałą liczbę.
Odcisk kryteriów pozwala rozpoznać zmianę treści bez zapisu fraz do
historii. Wyłączenie profilu usuwa go z planu. Historia działa po restarcie,
a cykl LEGACY zachowuje dotychczasową kolejność.

| Źródło | Zapytanie i ograniczenia | Dokumentacja |
| --- | --- | --- |
| Jooble | POST do regionalnego endpointu z przypisanym kluczem. Wysyłane są `keywords`, `location`, `page` i `ResultOnPage`. Budżet aplikacji wynosi trzy strony na zapytanie, do 50 rekordów na stronę, sześć prób HTTP i 200 zwróconych ofert na cykl. Pusta lokalizacja pozostawia zakres regionalnej instancji Jooble. | [REST API](https://help.jooble.org/pl/support/solutions/articles/60001448238-dokumentacja-rest-api) · [Rejestracja i dostęp regionalny](https://help.jooble.org/en/support/solutions/articles/60000922689-how-to-connect-to-the-jooble-rest-api) |
| Jobicy | Publiczny REST bez klucza. Zachowano dotychczasową ścieżkę `/api/v2/remote-jobs`, zgodną z publicznym `/api/jobs`. Aplikacja pobiera jedną stronę na godzinę. `count` przyjmuje 1–100, `geo` i `industry` używają slugów z ruchomego słownika dostawcy, a `tag` jest jawnym zapytaniem właściciela. Feed ma siedmiodniowe okno i trzygodzinne opóźnienie. | [Oficjalna dokumentacja](https://jobicy.com/jobs-rss-feed) · [Repozytorium i OpenAPI](https://github.com/Jobicy/remote-jobs-api) |
| Remotive | Publiczny GET `/api/remote-jobs`. Dostępne są `category`, `search` i `limit`. Pusta kategoria umożliwia szerokie pobranie. Aplikacja wykonuje jedną próbę na sześć godzin, zgodnie z zaleceniem do czterech wywołań dziennie. Publiczne oferty są opóźnione o 24 godziny. Dokumentacja wskazuje blokadę po przekroczeniu dwóch wywołań na minutę oraz wymaga linku i oznaczenia źródła. | [Publiczne API](https://remotive.com/remote-jobs/api) · [Oficjalny kontrakt API](https://github.com/Remotive-com/remote-jobs-api) |
| We Work Remotely | Zachowano kategorię backendową. Można wskazać feed ogólny lub kategorię. Feed ogólny wyłącza pobrania nakładających się kategorii We Work Remotely w tym samym cyklu. | [Publiczne RSS](https://weworkremotely.com/remote-job-rss-feed) |
| Remote OK | Opcjonalny ogólny feed `https://remoteok.com/remote-jobs.rss`; wyłączony domyślnie. Po 410 URL jest wstrzymywany do restartu procesu. Dawny adres kategorii Java wymagał przeglądu po 410. | [FAQ](https://www.remoteok.com/faq) · [Poradnik RSS](https://remoteok.featurebase.app/help/articles/3140840-is-there-an-api-or-rssjson-feed-of-remote-jobs) |
| SOLID.Jobs | Publiczny REST `GET /public-api/offers/{division}`, wersja `1.0`, parametr `campaign`. Paginacja od zera, pełne frazy, miasta i poziomy doświadczenia. | [API ofert](https://solid.jobs/api-ofert-pracy) · [Oficjalny kontrakt i klienci](https://github.com/solid-company/solid-jobs-client/blob/521c92e7260311a4dccda2f0cf34dce5bace7691/README.pl.md) |
| Freelancehunt | REST v2 `GET /projects` z tokenem konta, opcjonalnym filtrem `filter[skill_id]` i stronicowaniem od 1. Integracja włączana przez właściciela. | [Dokumentacja API](https://apidocs.freelancehunt.com/) · [Token konta](https://freelancehunt.com/my/api2) |

Jooble pokazuje w kontrakcie frazy oddzielone przecinkiem. W STRUCTURED_V1
wysyłamy taki format, zachowując frazy wielowyrazowe i ich kolejność.
Dokumentacja nie określa zachowania operatorów AND lub OR. LEGACY nadal
łączy słowa spacją. [Kontrakt Jooble](https://help.jooble.org/en/support/solutions/articles/60001448238-rest-api-documentation)

Sprawdzono kontrakty publicznych repozytoriów Jobicy i Remotive. Proxy
środowiska zablokowało bezpośrednie strony dokumentacji dostawców.
Format paginacji Jooble, bieżące limity regionalne i dostępność RSS z
QNAP wymagają potwierdzenia. Historycznej przyczyny `INVALID_RESPONSE`
Jooble nie ustalono.

## Konfiguracja i zachowanie

- `WORKDONE_JOOBLE_URL` oraz `JOOBLE_API_KEY` tworzą parę regionalną.
  Kolejna strona jest pomijana po pustej lub powtórzonej odpowiedzi,
  osiągnięciu limitu albo zgłoszonej liczby wyników. Błąd późniejszej
  strony zachowuje poprawne wyniki z poprzednich stron.
- `WORKDONE_JOBICY_COUNT`, `WORKDONE_JOBICY_GEO`, `WORKDONE_JOBICY_INDUSTRY`
  i `WORKDONE_JOBICY_TAG` sterują zapytaniem. Domyślne wartości to 50
  i `europe`. Puste opcjonalne wartości są pomijane. Do zaplanowania
  synchronizacji użyć minuty innej niż 00, zgodnie z zaleceniem Jobicy.
- `WORKDONE_REMOTIVE_CATEGORY`, `WORKDONE_REMOTIVE_SEARCH` i
  `WORKDONE_REMOTIVE_LIMIT` sterują kwerendą. Domyślna kategoria pozostaje
  `software-dev`. Pole daty bez przesunięcia strefy zachowuje wartość
  źródłową bez konwersji do czasu UTC.
- `WORKDONE_RSS_WWR_URL` zmienia domyślny kanał. Lista
  `workdone.providers.rss.sources` może zawierać do ośmiu feedów.
  RSS odczytuje RSS i Atom, zachowuje link i stabilne ID, gdy feed
  udostępnia identyfikator niezależny od URL. Brak danych o pracodawcy
  lub kandydacie pozostaje brakiem danych. Limity domyślne to 2 MiB i 8 s
  na feed oraz do 100 ofert na cykl. DTD, encje zewnętrzne, nadmierne
  zagnieżdżenie i przekierowania są odrzucane.
- Transport JSON ogranicza odpowiedź do 4 MiB, 100 000 tokenów i 12 s
  na próbę. Łączenie ma limit 5 s i timeout odpowiedzi 10 s. Dostawcy
  wykonują żądania sekwencyjnie, bez automatycznych ponowień i bez
  przekierowań. HTTP 429 używa `Retry-After` z zakresem 1 s–15 min
  i domyślnym okresem jednej minuty dla błędnej lub brakującej wartości.
  Okna Jobicy i Remotive są rezerwowane w bazie przed próbą, także
  dla wywołań ręcznych. Krótsze wstrzymania po awariach i RSS 410
  są przechowywane w pamięci procesu.

Metadane od V12 zachowują zgłoszony obszar uprawnionych kandydatów,
rodzaj pracy zdalnej wynikający z kontraktu feedu, typ zatrudnienia,
poziom, kategorię i surowy czas aktualizacji Jooble. Wartość lokalizacji
legacy pozostaje dostępna. Wynagrodzenie Jobicy zachowuje źródłową kwotę
minimalną i maksymalną, walutę oraz okres. Remotive zachowuje pole tekstowe.
Uprawnienia geograficzne i porównanie wynagrodzeń można sprawdzić w
prywatnym podglądzie kwalifikowalności dla zapisanej rewizji.

## SOLID.Jobs

Kontrakt potwierdzono w oficjalnym repozytorium dla integratorów. Dokumentacja
wskazuje 300 żądań na minutę z jednego IP i kolejkę 10 żądań. Przykładowy
klient i słowniki potwierdzają osobne obiekty `salary` i `secondarySalary`.
Dokumentacja opisuje cache do godziny dla statystyk rynku. Adapter ofert
stosuje godzinne okno w bazie przed pierwszym żądaniem, także dla ręcznie
uruchamianych cykli. Bezpośrednie próby z Cloud kończą się blokadą proxy
przed połączeniem z dostawcą. [Słowniki oficjalnego API](https://github.com/solid-company/solid-jobs-client/blob/521c92e7260311a4dccda2f0cf34dce5bace7691/DICTIONARIES.pl.md)

- `WORKDONE_SOLID_JOBS_ENABLED` domyślnie ma wartość `false`.
- `WORKDONE_SOLID_JOBS_CAMPAIGN` domyślnie ma wartość `workdone`.
  Identyfikator analityczny zawiera od 1 do 64 małych liter ASCII,
  cyfr lub myślników.
- `WORKDONE_SOLID_JOBS_DIVISIONS` to lista do czterech działów po
  przecinku. Domyślna wartość to `IT`. Obsługiwane są też `Engineering`,
  `Marketing`, `Sales`, `HR`, `Logistics`, `Finances` i `Other`.
- `WORKDONE_SOLID_JOBS_SEARCH_TERMS` zastępuje frazy aktywnego kontekstu,
  gdy lista jest niepusta. Przykład to `analityk danych,qa automation,integracje`.
  Do 10 fraz po 80 znaków jest wysyłanych jako osobne wartości.
- `WORKDONE_SOLID_JOBS_EXPERIENCES` przyjmuje listę wartości `None`, `Intern`,
  `Junior`, `Regular` i `Senior`. Pusta lista pomija ten filtr.

SOLID.Jobs pobiera sekwencyjnie najwyżej cztery kombinacje działu, miast
i fraz oraz dwie strony po maksymalnie 25 ofert na kombinację. Limit to
osiem prób HTTP, 120 zwróconych ofert na cykl, 1 MiB i 12 s na odpowiedź.
Krajowe wartości PL, Polska i Poland pomijają parametr miasta. Nazwy miast
nadal trafiają do `search.cities`. Łączenie korzysta ze wspólnego limitu 5 s. Operacje obejmują wyłącznie
listę ofert. Po 429 wspólny transport używa ograniczonego `Retry-After`,
a trwałe okno blokuje kolejną sesję pobrań. Błąd późniejszej strony
zachowuje wcześniej zwrócone oferty. Powtórzenie strony albo niezgodność
indeksu kończy paginację. Lokalne filtrowanie odróżnia pełne frazy i
granice wyrazów, np. Java i JavaScript. W trybie zdalnym pomijane są
oferty z jawnym wykluczeniem pełnej pracy zdalnej. Przy maksymalnej
konfiguracji wszystkich adapterów cykl wykonuje do 39 prób HTTP
i przekazuje do 800 ofert do obserwacji. Budżet składa się z ośmiu prób
RSS, sześciu Jooble, po jednej Jobicy i Remotive, ośmiu SOLID.Jobs,
trzech Freelancehunt i dwunastu dla tablic pracodawców. Sam transport ATS
może zająć do 144 s. Suma limitów HTTP wszystkich źródeł to 436 s przy
domyślnych 8 s dla RSS albo 852 s przy maksymalnych 60 s dla RSS, plus
przerwy między ponowieniami Jooble. Osobno wykonywane są mapowanie,
zapis i przetwarzanie kolejki.

Oferty mają źródło i dostawcę SOLID.Jobs, oryginalny link oraz
`jobOfferKey` w oddzielnej przestrzeni tożsamości. Zachowywane są m.in.
dział, kategoria, deklarowane miasta, tryb, poziom, wymiar pracy,
technologie z poziomami umiejętności oraz dostępne daty. Lista miast
nie określa obszaru uprawnionych kandydatów. Zakres podany w opisie może
odczytać istniejący evaluator. Dwa zakresy wynagrodzenia pozostają osobne,
z okresem, walutą i rodzajem umowy. Podstawa podatkowa i VAT pozostają
nieznane. Surowe `Fixed` pozostaje w metadanych, a okres porównania
pozostaje nieznany przy braku jednostki rozliczenia.

Tożsamość rozstrzyga publiczny URL lub stabilny klucz SOLID.Jobs. Przy
konflikcie z przestrzenią innego dostawcy zachowywana jest istniejąca
rewizja i raportowany jest konflikt. Obserwacja bez opisu zachowuje bieżącą
ręczną rewizję. Pełniejsza obserwacja dostawcy może dopisać własną rewizję
pod tym samym UUID, pozostawiając ręczną historię i decyzję. Nowych
powiadomień używa się zgodnie z dotychczasową kwalifikacją kolejki.

## Freelancehunt

Adapter wysyła `GET /projects` do `https://api.freelancehunt.com/v2` z
`Authorization: Bearer`, `Accept: application/json` i `Accept-Language: en`.
Korzysta wyłącznie z listy projektów. Identyfikatory umiejętności można
ustalić poza aplikacją przy użyciu operacji `GET /skills` opisanej
w kontrakcie dostawcy. [Dokumentacja API](https://apidocs.freelancehunt.com/)

| Zmienna | Domyślna wartość i zastosowanie |
| --- | --- |
| `WORKDONE_FREELANCEHUNT_ENABLED` | `false`. Włączenie adaptera |
| `WORKDONE_FREELANCEHUNT_ACCESS_CONFIRMED` | `false`. Potwierdzenie uprawnień, automatycznego użycia, kosztu i retencji przez właściciela |
| `FREELANCEHUNT_API_TOKEN` | Pusta. Token konta, przekazywany jako sekret |
| `WORKDONE_FREELANCEHUNT_SKILL_IDS` | Pusta. Lista po przecinku, do 20 różnych dodatnich identyfikatorów całkowitych do `2147483647` |
| `WORKDONE_FREELANCEHUNT_MAX_PAGES` | `3`. Zakres 1–3 |
| `WORKDONE_FREELANCEHUNT_MAX_RESULTS` | `30`. Zakres 1–30 |
| `WORKDONE_FREELANCEHUNT_POLL_INTERVAL_MINUTES` | `120`. Minimum 60 minut |

Tryb legacy wymaga jawnego filtra `filter[skill_id]`. Planer strukturalny pozwala
na pojedyncze pobranie dla aktywnego profilu `FREELANCE_DEVELOPER` lub
profilu z dopuszczonymi projektami freelance. Kryteria dotyczące wyłącznie
zatrudnienia pomijają to źródło. Frazy po polsku i angielsku pozostają
danymi planera do lokalnego dopasowania. Do API trafiają wyłącznie numer
strony i skonfigurowane identyfikatory umiejętności.

Przed żądaniem aplikacja rezerwuje trwałe okno odpytywania w PostgreSQL.
Blokada obejmuje harmonogram, ręczny cykl i restart. Żądania są sekwencyjne.
Limit połączenia to 5 s, żądania 12 s, a treści odpowiedzi 2 MiB. Kolejną
stronę wyznacza lokalny licznik, jeśli odpowiedź sygnalizuje `links.next`.
Pusta lub powtórzona strona, osiągnięcie limitu, wyczerpanie limitu API lub
błąd kończą sesję. Udane wcześniejsze strony trafiają do zapisu. Każda
strona jest pobierana raz w danej sesji. Prawidłowy `Retry-After`
i nagłówki wskazujące wyczerpanie limitu mogą wydłużyć okno. Limity w
tabeli są limitami aplikacji.

Zapisywane są stabilny identyfikator, publiczny link dostawcy, tytuł,
tekst opisu, umiejętności, budżet z walutą, daty publikacji i wygaśnięcia,
status, liczba zgłoszeń, lokalizacja ogłoszenia oraz deklaracje zdalności
i Plus. Wygasanie ogłoszenia dotyczy składania ofert. Geografia kandydatów,
termin realizacji, podstawa i okres rozliczenia pozostają nieznane przy
braku danych. `is_remote_job=false` pozostawia nieznany tryb pracy.
Projekty prywatne są pomijane. Projekty Plus oraz o nieustalonym statusie
lub dostępie trafiają do przeglądu z blokadą nowych powiadomień.

## Tablice pracodawców

`WORKDONE_EMPLOYER_CAREERS_ENABLED` domyślnie ma wartość `false`.
`WORKDONE_EMPLOYER_CAREERS_BOARDS` przyjmuje tablicę JSON, domyślnie
`[]`. Każdy wpis wymaga własnego `enabled: true` i
`accessConfirmed: true`. Właściciel potwierdza zasady automatycznego
dostępu oraz retencji dla konkretnej tablicy. Publiczne operacje listowania
korzystają z GET bez poświadczeń.

```dotenv
WORKDONE_EMPLOYER_CAREERS_ENABLED=false
WORKDONE_EMPLOYER_CAREERS_BOARDS='[{"key":"demo-eu","ats":"LEVER","employer":"Pracodawca demonstracyjny","slug":"synthetic-board","region":"EU","enabled":false,"accessConfirmed":false,"pollIntervalMinutes":120,"maxResults":30}]'
```

Rejestr obsługuje maksymalnie 24 wpisy. `key` to unikalny klucz złożony
z małych liter ASCII, cyfr, łączników i podkreśleń, do 48 znaków.
`slug` przyjmuje litery ASCII, cyfry, łączniki i podkreślenia, do 64
znaków. Oba identyfikatory zaczynają się literą lub cyfrą. `employer`
ma limit 120 znaków. Oba wpisy z powtórzonym kluczem lub wskazujące tę
samą tablicę są pomijane. `region` dotyczy Lever i domyślnie ma wartość
`GLOBAL`. `pollIntervalMinutes` przyjmuje co najmniej 120 minut i
domyślnie wynosi 120. `maxResults` przyjmuje 1–50, domyślnie 50.

| ATS | Origin i żądanie | Mapowanie |
| --- | --- | --- |
| Greenhouse | `https://boards-api.greenhouse.io/v1/boards/{slug}/jobs?content=true` | `id`, `absolute_url`, opis HTML, lokalizacja, działy i biura. `updated_at` oznacza aktualizację. [Job Board API](https://docs.greenhouse.io/job-board.html) |
| Lever | `https://api.lever.co` lub `https://api.eu.lever.co`, ścieżka `/v0/postings/{slug}?mode=json&skip=0&limit=50` | `id`, `hostedUrl`, opis z dodatkowymi sekcjami, zespół, wymiar i tryb pracy. Następna strona używa `skip=50`. [Postings API](https://github.com/lever/postings-api) |
| Ashby | `https://api.ashbyhq.com/posting-api/job-board/{slug}?includeCompensation=true` | `jobUrl`, publikacja, lokalizacja, dział, zespół, tryb, wymiar i składniki wynagrodzenia. Nowa oferta wymaga jawnego `isListed=true`. [Job Postings API](https://developers.ashbyhq.com/docs/public-job-posting-api) |

Każdy cykl wybiera do 6 tablic, zaczynając od tablic bez prób, potem od
najstarszej próby. Remis rozstrzyga klucz tablicy. Rezerwacja w bazie
poprzedza każde rozpoczęcie odpytywania tablicy. `429` wstrzymuje
konkretny origin, w tym osobno Lever GLOBAL i EU. Prawidłowy `Retry-After`
obowiązuje także po restarcie i przy ręcznym cyklu. Przy braku użytecznego
nagłówka po `429` przyjmowane jest 120 minut.

Żądania są sekwencyjne. Cykl ma najwyżej 12 prób HTTP i 150 pozycji
obejmujących oferty i sygnały jawnego wycofania. Limity to 4 MiB na
odpowiedź, 5 s na połączenie i 12 s na żądanie. Greenhouse i Ashby mają
po jednej próbie na tablicę, Lever do dwóch. Po błędzie drugiej strony
Lever zachowuje ogłoszenia z pierwszej.

Pozycja w liście jest zapisywana w bazie, żeby dalsze ogłoszenia
trafiały do kolejnych porcji. Zmiany listy po stronie pracodawcy mogą
przesunąć kolejność. Lever obejmuje najwyżej pierwsze 100 wpisów.
Kryteria polskie i angielskie porządkują wybrany fragment lokalnie
i nie zmieniają adresu zapytania. Kryteria dotyczące wyłącznie freelance
pomijają tablice. Odpowiedź ponad limitem jest odrzucana, a brak oferty
w odpowiedzi nie zmienia jej dostępności.

Oferty korzystają ze wspólnej kolejki WorkDone i lokalnej analizy.

Pełny etat jest informacją o wymiarze pracy. Jawnie podane składniki
wynagrodzenia są zachowywane oddzielnie. Podgląd porównuje kwoty pensji
i stawek godzinowych z rozpoznanym okresem i walutą, gdy są dostępne
pozostałe dane wymagane przez regułę. Premia i udziały pozostają osobnymi
danymi źródłowymi. Tryb zdalny i siedziba nie określają geografii
kandydatów, a sprzeczne informacje o trybie trafiają do przeglądu.

## Odroczone źródła projektów

| Źródło | Plan |
| --- | --- |
| Useme | Natywne alerty e-mail w przyszłym etapie. Rozpoznane API dotyczy rozliczeń, a dostęp do listy projektów pozostaje niepotwierdzony |
| PeoplePerHour | Alerty e-mail zapisanych wyszukiwań w przyszłym etapie |
| Upwork | GraphQL wymaga autoryzacji oraz osobnego rozwiązania ograniczeń buforowania i zapisu historii |
| Freelancer.com | REST wymaga strategii retencji i odświeżania danych lub odpowiedniej autoryzacji |
| Guru i Contra | Ręczny import w MVP |

## Pozostałe źródła polskie

| Źródło | Status i ustalenie |
| --- | --- |
| SOLID.Jobs | Zaimplementowano według zweryfikowanego publicznego kontraktu. Próby transportu korzystały z odpowiedzi syntetycznych. [Klient dostawcy](https://github.com/solid-company/solid-jobs-client) |
| Just Join IT | Odroczono. Publiczny punkt dokumentacji MCP pozostawał poza dostępem Cloud. Tryb pracy bez nadzoru, schemat narzędzi i limity wymagają weryfikacji. [MCP dostawcy](https://mcp.justjoin.it/) |
| Is It Fair? | Niezweryfikowane obecne wymagania dostępu i zasady automatycznego odpytywania. Status integracji źródeł agregowanych wymaga osobnego sprawdzenia. [Dokumentacja API](https://isitfair.pl/api) |
| No Fluff Jobs | Kontrakt odpowiedni do cyklicznego pobierania niepotwierdzony. [Serwis](https://nofluffjobs.com/pl) |
| Pracuj.pl | Kontrakt odpowiedni do cyklicznego pobierania niepotwierdzony. [Serwis](https://www.pracuj.pl/) |
| Bulldogjob | Kontrakt odpowiedni do cyklicznego pobierania niepotwierdzony. [Serwis](https://bulldogjob.pl/) |
| The Protocol | Kontrakt odpowiedni do cyklicznego pobierania niepotwierdzony. [Serwis](https://theprotocol.it/) |
| RocketJobs | Kontrakt odpowiedni do cyklicznego pobierania niepotwierdzony. [Serwis](https://rocketjobs.pl/) |
| ePraca / CBOP | Instrukcja CBOP przewiduje autoryzację podmiotu i ograniczone okno wywołań. Aktualna procedura autoryzacji wymaga potwierdzenia u operatora. [Informacja dla integratorów](https://oferty.praca.gov.pl/portal/index.cbop#/dlaInt) |

Dla tych źródeł dostępny jest [import ręczny](MANUAL-IMPORT.md). Integrację
pocztową natywnych alertów można ocenić w przyszłym etapie.

## Raport właściciela

`GET /api/admin/test/ingestion-metrics` pokazuje zapytania zaplanowane,
zbędne i pominięte (`PLANNED_REQUESTS`, `DEDUPLICATED_REQUESTS`,
`REQUESTS_OMITTED`, `COOLDOWN_SKIPS`), faktyczne żądania HTTP,
wyniki HTTP i odczytane strony. `ATTEMPTED_SEARCHES` liczy zapytania
kontekstowe STRUCTURED_V1 z co najmniej jedną próbą HTTP, a `attemptedProfiles`
wskazuje pokryte profile bez zapisywania treści zapytań. Raport odróżnia wypisane w odpowiedzi
rekordy, rekordy niepoprawne i pominięte oraz oferty trafiające do
ingestii. Poprawna pusta tablica liczy się jako udana odpowiedź. SOLID.Jobs
rejestruje ją także osobno w `EMPTY_RESPONSES`.
Dostępne kategorie obejmują `INVALID_RESPONSE`, `UNEXPECTED_CONTENT_TYPE`,
`RESPONSE_TOO_LARGE`, `TIMEOUT`, `HTTP_GONE` i `RATE_LIMITED`.
Raport zapisu obejmuje nowe i zmienione rewizje, duplikaty oraz konflikty
tożsamości. Freelancehunt dodatkowo raportuje `ACCESS_RESTRICTED`,
`ACCESS_UNCONFIRMED`, `MISSING_AUTHORIZATION`, `HTTP_UNAUTHORIZED`,
`HTTP_FORBIDDEN` i `HTTP_NOT_FOUND`. Logi używają nazw dostawców i kategorii
błędów.

Raport dotyczy ostatniego skanu zakończonego w bieżącym procesie. Pole
`completed` mówi, czy skan ukończył pracę, a `startedAt` i `finishedAt`
wyznaczają jego czas. Bez zapisanego przebiegu endpoint zwraca HTTP 204.
`GET /api/admin/test/status` zwraca ten sam raport jako `lastScan` oraz
sumy błędów dostawców od startu procesu jako `providerErrorsSinceRestart`.

`storedBands` zlicza oferty z zapisaną kategorią rekomendacji. W trybie
strukturalnym zapis liczy wyłącznie kategorię głównego profilu, a
`assessments.profiles` zlicza wyniki kwalifikacji i kategorie wszystkich
wykonanych ocen, także ocen, których później nie zapisano. Jedna oferta może
mieć kilka ocen, a zaległa rewizja może zostać przetworzona bez pobrania w tym
skanie. W legacy przekrój kwalifikacji według profilu nie jest dostępny.
Wyników pobrania nie przypisuje się do profili, ponieważ zapytania mogą być
współdzielone.

Raport `EMPLOYER_CAREERS` pokazuje tablice skonfigurowane, włączone,
wyłączone, błędne i oczekujące na potwierdzenie. Zlicza tablice gotowe,
wybrane, wstrzymane i pominięte przez budżet. Rozróżnia pełne
i częściowe odpowiedzi zbiorcze oraz ogłoszenia wyłączone lub pominięte.

## Odroczony odbiór produkcyjny

- Ponownie przetworzyć osiem dokumentów parserem v2. Przejrzeć i osobno
  aktywować jawnie zatwierdzony profil.
- Sprawdzić rzeczywiste odpowiedzi Jooble oraz zasięg klucza regionalnego.
- Potwierdzić parametry Jobicy, okna odpytywania i zwracane metadane.
  Sprawdzić kategorie Remotive oraz świeżość publicznego feedu.
- Potwierdzić dostępność We Work Remotely oraz opcjonalnego Remote OK.
- Potwierdzić dostępność SOLID.Jobs, zgodność kontraktu i atrybucję,
  paginację, odnowienie trwałego okna oraz duplikaty z innymi źródłami.
  Sprawdzić przykłady UoP i B2B, zakres dla kandydatów z Polski i wyniki
  wyszukiwań bez Javy.
- Uzupełnić [próby ręcznego importu](MANUAL-IMPORT.md#odbiór-produkcyjny).
- Potwierdzić dostęp konta, dozwolone użycie, koszty i retencję Freelancehunt.
  Utworzyć token konta i włączyć adapter jawnie podczas odbioru MVP.
  Sprawdzić rzeczywiste odpowiedzi, paginację, filtr umiejętności, waluty
  i budżety, kwalifikację geograficzną oraz projekty z ograniczeniami.
  Zweryfikować trwałe okno, duplikaty, import projektów, kolejkę i powiadomienia.
- Obserwować metryki, CPU i pamięć na QNAP. Potwierdzić stan kolejki
  przed zatwierdzeniem profilu i jej wznowienie po zatwierdzeniu.
- Potwierdzić zasady pobierania i retencji wybranych tablic pracodawców.
  Sprawdzić rzeczywiste odpowiedzi Greenhouse, Lever i Ashby,
  wynagrodzenia, metadane, rotację, cykle częściowe i duplikaty
  z agregatorami. Na QNAP sprawdzić budżet żądań, zużycie zasobów,
  podgląd kwalifikowalności, wspólną kolejkę i powiadomienia.

Domyślne testy używają syntetycznych odpowiedzi i lokalnej bazy.
Istniejąca opcja `liveTest` obejmuje wcześniejsze publiczne źródła.
Freelancehunt został sprawdzony z odpowiedziami syntetycznymi. Weryfikacja
rzeczywistego dostępu, ceny i retencji pozostaje częścią odbioru.
