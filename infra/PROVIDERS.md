# Dostawcy i plan wyszukiwania

Cykl przypina aktywną konfigurację legacy. Dotychczasowy tryb może
użyć zapasowego wyszukiwania Java/Polska. Czysta funkcja
`SearchPlanner.structured` przyjmuje jawnie wybrane rewizje profili
i rynki. Pomija profile wyłączone oraz kryteria bez zapytania. Pusta
lista daje pusty plan. Dziewięć szablonów pozostaje wyłączonych.
Funkcja jest przygotowana do podłączenia w dalszym etapie. Aktualny cykl
pozostaje przy konfiguracji legacy. Kryteria wychodzące pochodzą z
konfiguracji właściciela.

Plan rozpatruje do 64 kryteriów i cztery różne zapytania na dostawcę.
Współdzielone zapytanie zachowuje wszystkie przypisane kryteria.
Adaptery przekazują poprawne rekordy do trwałej obserwacji. Filtry
treści i sygnały lokalizacji działają później podczas dopasowania.
Aktywny profil kandydata nadal jest wymagany do pobrania zadań z kolejki.
Limit pobrania z kolejki pozostaje równy 32.

| Źródło | Zapytanie i ograniczenia | Dokumentacja |
| --- | --- | --- |
| Jooble | POST do regionalnego endpointu z przypisanym kluczem. Wysyłane są `keywords`, `location`, `page` i `ResultOnPage`. Budżet aplikacji wynosi trzy strony na zapytanie, do 50 rekordów na stronę, sześć prób HTTP i 200 zwróconych ofert na cykl. Pusta lokalizacja pozostawia zakres regionalnej instancji Jooble. | [REST API](https://help.jooble.org/pl/support/solutions/articles/60001448238-dokumentacja-rest-api) · [Rejestracja i dostęp regionalny](https://help.jooble.org/en/support/solutions/articles/60000922689-how-to-connect-to-the-jooble-rest-api) |
| Jobicy | Publiczny REST bez klucza. Zachowano dotychczasową ścieżkę `/api/v2/remote-jobs`, zgodną z publicznym `/api/jobs`. Aplikacja pobiera jedną stronę na godzinę. `count` przyjmuje 1–100, `geo` i `industry` używają slugów z ruchomego słownika dostawcy, a `tag` jest jawnym zapytaniem właściciela. Feed ma siedmiodniowe okno i trzygodzinne opóźnienie. | [Oficjalna dokumentacja](https://jobicy.com/jobs-rss-feed) · [Repozytorium i OpenAPI](https://github.com/Jobicy/remote-jobs-api) |
| Remotive | Publiczny GET `/api/remote-jobs`. Dostępne są `category`, `search` i `limit`. Pusta kategoria umożliwia szerokie pobranie. Aplikacja wykonuje jedną próbę na sześć godzin, zgodnie z zaleceniem do czterech wywołań dziennie. Publiczne oferty są opóźnione o 24 godziny. Dokumentacja wskazuje blokadę po przekroczeniu dwóch wywołań na minutę oraz wymaga linku i oznaczenia źródła. | [Publiczne API](https://remotive.com/remote-jobs/api) · [Oficjalny kontrakt API](https://github.com/Remotive-com/remote-jobs-api) |
| We Work Remotely | Zachowano kategorię backendową. Można wskazać feed ogólny lub kategorię. Feed ogólny wyłącza pobrania nakładających się kategorii We Work Remotely w tym samym cyklu. | [Publiczne RSS](https://weworkremotely.com/remote-job-rss-feed) |
| Remote OK | Opcjonalny ogólny feed `https://remoteok.com/remote-jobs.rss`; wyłączony domyślnie. Po 410 URL jest wstrzymywany do restartu procesu. Dawny adres kategorii Java wymagał przeglądu po 410. | [FAQ](https://www.remoteok.com/faq) · [Poradnik RSS](https://remoteok.featurebase.app/help/articles/3140840-is-there-an-api-or-rssjson-feed-of-remote-jobs) |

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
Ocena uprawnień geograficznych, porównanie wynagrodzeń i rodzaj podatku
pozostają poza tym etapem.

## Raport właściciela

`GET /api/admin/test/ingestion-metrics` pokazuje zapytania zaplanowane,
zbędne i pominięte (`PLANNED_REQUESTS`, `DEDUPLICATED_REQUESTS`,
`REQUESTS_OMITTED`, `COOLDOWN_SKIPS`), faktyczne żądania HTTP,
wyniki HTTP i odczytane strony. Raport odróżnia wypisane w odpowiedzi
rekordy, rekordy niepoprawne i pominięte oraz oferty trafiające do
ingestii. Poprawna pusta tablica liczy się jako udana odpowiedź.
Dostępne kategorie obejmują `INVALID_RESPONSE`, `UNEXPECTED_CONTENT_TYPE`,
`RESPONSE_TOO_LARGE`, `TIMEOUT`, `HTTP_GONE` i `RATE_LIMITED`.
Raport zapisu obejmuje nowe i zmienione rewizje, duplikaty oraz konflikty
tożsamości. Logi używają nazw dostawców i kategorii błędów.

## Odroczony odbiór produkcyjny

- Ponownie przetworzyć osiem dokumentów parserem v2. Przejrzeć i osobno
  aktywować jawnie zatwierdzony profil.
- Sprawdzić rzeczywiste odpowiedzi Jooble oraz zasięg klucza regionalnego.
- Potwierdzić parametry Jobicy, okna odpytywania i zwracane metadane.
  Sprawdzić kategorie Remotive oraz świeżość publicznego feedu.
- Potwierdzić dostępność We Work Remotely oraz opcjonalnego Remote OK.
- Obserwować metryki, CPU i pamięć na QNAP. Potwierdzić stan kolejki
  przed zatwierdzeniem profilu i jej wznowienie po zatwierdzeniu.

Domyślne testy używają syntetycznych odpowiedzi i lokalnej bazy.
Testy z rzeczywistymi dostawcami są dostępne jako opcjonalny `liveTest`.
