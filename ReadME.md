# 🚀 WorkDone – AI Agent Rekrutacyjny (Backend)

WorkDone to backendowy agent rekrutacyjny działający cyklicznie. Zbiera oferty pracy z wielu źródeł, filtruje je regułami i scoringiem semantycznym, a następnie wysyła powiadomienia na Discord.


## Produkcja

[Instrukcja wdrożenia WorkDone na QNAP](infra/DEPLOYMENT.md) obejmuje
przygotowanie konfiguracji, zgodność PGDATA, kopię zapasową, przełączenie i
wycofanie. Stack WorkDone nie publikuje portów na hoście. Udostępnienie
callbacku wymaga istniejącego reverse proxy. Domyślna konfiguracja korzysta
z lokalnego scoringu, bez aktywnego profilu eksperymentalnego AI.

## Uruchomienie i dostęp

Wymagane są JDK 21 i PostgreSQL z pgvector. Podaj ustawienia bazy przez
`DB_HOST`, `DB_PORT`, `DB_NAME`, `DB_USERNAME` i `DB_PASSWORD`. Do lokalnej próby
użyj osobnej bazy i syntetycznych dokumentów w katalogu wskazanym przez
`WORKDONE_PROFILE_DIRECTORY`. Flyway uruchamia istniejące migracje przy starcie.

- `WORKDONE_OWNER_TOKEN` to losowy sekret o długości 32–128 znaków z alfabetu
  base64url, na przykład wygenerowany przez `openssl rand -hex 32`. Zapisz go w
  magazynie sekretów. Trasy `/api/admin/**`, `/api/profile/**`, OpenAPI, Swagger
  i dodatkowe endpointy Actuator wymagają nagłówka `X-WorkDone-Owner-Token`.
  Pusty lub nieprawidłowo skonfigurowany sekret blokuje dostęp właściciela.
  Używaj zaufanego TLS poza loopbackiem i pomiń nagłówek w logach pośredników.
- Publiczne są odczyt `/actuator/health` (sam status) i
  `POST /api/discord/interactions` (uwierzytelniany podpisem Ed25519).
  Brak poprawnego `DISCORD_PUBLIC_KEY` blokuje callback. Podpisany PING działa
  z samym kluczem. Akcje wymagają także `DISCORD_OWNER_ID`, `DISCORD_GUILD_ID`
  i `DISCORD_INTERACTION_CHANNEL_ID`. Prywatne wiadomości są poza tym zakresem.
- Powiadomienia i ręczne wysyłanie panelu są domyślnie wyłączone. Transport
  wymaga `DISCORD_TOKEN` i `DISCORD_CHANNEL_ID` albo właściwego
  `DISCORD_INSTANT_URL` lub `DISCORD_DIGEST_URL`. Włącz daną ścieżkę przez
  `DISCORD_INSTANT_ENABLED` lub `DISCORD_DIGEST_ENABLED`. Panel nie jest
  wysyłany przy starcie.
- Źródła ofert są domyślnie wyłączone. Flagi to `WORKDONE_RSS_ENABLED`,
  `WORKDONE_REMOTIVE_ENABLED`, `WORKDONE_JOBICY_ENABLED` i
  `WORKDONE_JOOBLE_ENABLED`. Jooble dodatkowo wymaga `JOOBLE_API_KEY`.
- `POST /api/profile/rebuild` przyjmuje zlecenie lokalnego skanu i zwraca
  `202` ze stanem zadania. Dokumenty pozostają w katalogu tylko do odczytu.
  Właściciel przegląda szkic i zatwierdza konkretną rewizję przez REST.
  Dopasowanie używa lokalnego wektora wyłącznie z zatwierdzonych faktów.
  Parser v2 rozpoznaje polskie i angielskie CV, w tym tabele DOCX,
  wielowierszowe wpisy zatrudnienia i tekstowe PDF. Istniejące pliki mogą
  otrzymać nową rewizję bez zmiany nazwy lub zawartości. Podsumowanie skanu
  pokazuje powody ograniczeń i liczbę propozycji do przeglądu.
  [Dokumenty, limity, przegląd i aktywacja](infra/PERSISTENCE.md#profil-kandydata-od-v11)

REST nie używa sesji, ciasteczek ani HTTP Basic. Nagłówek właściciela klient
wysyła jawnie. Callback Discorda ma własną weryfikację, a publiczny health
jest tylko do odczytu. Te granice pozwalają obsługiwać żądania bez tokenów CSRF.
Podpisy Discorda są ważne przez 5 minut z tolerancją 30 sekund w przyszłość.
Ochrona przed powtórzeniem przechowuje do 4096 identyfikatorów w pamięci przez
6 minut. Restart zeruje ten stan. Dłuższe akcje przyjmują jedno zadanie na raz
i potwierdzają je prywatną odpowiedzią przed rozpoczęciem pracy.

### Sprawdzenie i wycofanie

```bash
cd backend
bash ./gradlew --no-daemon test bootJar postgresFixtures
# Po pobraniu zależności ten sam zestaw działa z --offline.
```

`test` używa H2 i atrap. Połączenia z dostawcami są dostępne w osobnym
zadaniu opt-in `liveTest`. CI buduje jeden obraz i równolegle sprawdza go
na PostgreSQL 15.4 i 17 z pgvector. Zwykłe zmiany przechodzą regresję
standardową. Zmiany persystencji lub infrastruktury przechodzą również
migracje historyczne i odtwarzanie kopii. Pełny przebieg można też
uruchomić ręcznie w GitHub Actions. [Tryby i reguły CI](infra/PERSISTENCE.md#testy)

Aby powtórzyć test kontenerów, najpierw zbuduj JAR. Następnie z katalogu
głównego uruchom:

```sh
docker build --platform linux/amd64 -t workdone-local:smoke ./backend
sh infra/smoke-test.sh --mode standard workdone-local:smoke
```

Skrypt używa lokalnego Dockera, osobnego projektu Compose, syntetycznych
danych i sieci wewnętrznych. V9 włącza rozpoznawanie ofert po ID dostawcy
lub URL, zapis rewizji i kolejkę wznawianą po przerwaniu cyklu. Oferty
odrzucone lokalnie zachowują treść i oznaczenie `FILTERED`.
Po V9 stary backend nie może prowadzić zapisów. [Schemat, testy i rollback](infra/PERSISTENCE.md)

Do ręcznego smoke testu uruchom JAR na loopback z osobną bazą, syntetycznym
katalogiem profilu i wyłączonymi integracjami. Ustaw `WORKDONE_BASE_URL` na
adres testowanej instancji. Sprawdź anonimowe `GET /actuator/health` (tylko
`status`) oraz `GET /api/admin/config/status` (401). Następnie sprawdź status
jako właściciel, przekazując sekret na stdin i bez włączonego śledzenia powłoki:

```bash
printf 'X-WorkDone-Owner-Token: %s\n' "$WORKDONE_OWNER_TOKEN" |
  curl -fsS --header @- "$WORKDONE_BASE_URL/api/admin/config/status"
```

Tym samym nagłówkiem wywołaj `GET /api/profile/status`. Skan uruchom
przez `POST /api/profile/rebuild` i sprawdź postęp przez `GET /api/profile/scan`. Niepodpisany POST do callbacku ma dać
401. Kryteria podpisów i dozwolonych akcji pokrywa test lokalny.

Jeśli podejrzany klucz Jooble z wcześniejszej konfiguracji był ważny, unieważnij
go u dostawcy, wprowadź nową wartość przez magazyn sekretów i zaktualizuj
powiązane konfiguracje. Samo usunięcie literału z bieżącej wersji nie usuwa
go z historii. W razie problemu wyłącz integracje i ogranicz dostęp sieciowy.
Przed ręcznym wycofaniem sprawdź zgodność obrazu ze schematem. Zachowaj
bazę i katalog CV. Przywrócenie starszej wersji sprzed zabezpieczenia tras
administracyjnych i profilu wymaga ograniczenia ich do zaufanej sieci.

---

## ✅ Co jest najważniejsze teraz

1. **Multi-Location Policy** – możesz utrzymywać wiele polityk lokalizacji naraz (remote/hybrid/onsite + max dni w biurze).
2. **Dynamiczny panel Discord** – status i konfiguracja „w locie” bez restartu aplikacji.
3. **Fallback „najlepsza oferta po skanie”** – przy braku nowej oferty `INSTANT` cykl może wysłać najlepszą kwalifikującą się nową ofertę.
4. **Do decyzji** – panel może wysłać nowe, przetworzone oferty bez decyzji i bez wcześniejszej próby wysłania.

---

## 🎮 Sterowanie z Discorda

### Panel
Aby wysłać panel sterowania przy włączonym transporcie, użyj nagłówka właściciela:

```http
POST /api/admin/test/show-panel
```

### Najważniejsze akcje
- `config|status`
- `config|refresh_cv`
- `config|use_cv_skills`
- `config|run_ingestion`
- `config|best_offer_fallback|true` (włącz fallback najlepszej oferty)
- `config|best_offer_fallback|false` (wyłącz fallback)

---

## Źródła i diagnostyka

`WORKDONE_RSS_ENABLED=true` włącza RSS. We Work Remotely jest wtedy aktywne
domyślnie. `WORKDONE_RSS_WE_WORK_REMOTELY_ENABLED=false` wyłącza je osobno.
Stary adres Remote OK dla Javy zwracał HTTP 410. Ogólny adres z [poradnika
Remote OK](https://remoteok.featurebase.app/help/articles/3140840-is-there-an-api-or-rssjson-feed-of-remote-jobs)
jest zapisany jako opcjonalne źródło `WORKDONE_RSS_REMOTE_OK_ENABLED`.
Pozostaje wyłączony do potwierdzenia odpowiedzi RSS z miejsca uruchomienia.
Własne feedy można skonfigurować listą `workdone.providers.rss.sources`
z polami `name`, `url` i `enabled`.

RSS wymaga bezpośredniego adresu HTTPS i odpowiedzi XML feedu. Każde
pobranie ma domyślny limit 8 s i 2 MiB. Rozmiar i czas ustawia się przez
`WORKDONE_RSS_MAX_RESPONSE_BYTES` i `WORKDONE_RSS_REQUEST_TIMEOUT`.
Przekierowania i dokumenty XML z DTD są odrzucane. RSS i Jooble wykonują
po jednej próbie. Jobicy i Remotive mogą ponowić raz błąd transportu.
HTTP 429 wstrzymuje kolejne próby danego źródła zgodnie z ograniczonym
`Retry-After`.

Właściciel może odczytać ostatni raport przez
`GET /api/admin/test/ingestion-metrics`. Raport rozdziela dostawców i feedy.
`REQUESTS` to próby HTTP wraz z ponowieniami. `RECEIVED_OFFERS` obejmuje
rekordy z odpowiedzi przed filtrowaniem klienta, a `RETURNED_OFFERS`
oferty przekazane do ingestii. `PROCESSED` liczy zakończone dopasowania.
Liczniki `CREATED`, `CHANGED`,
`RESUMED` i `IDENTITY_CONFLICTS` rozróżniają zapis obserwacji od wznowienia
pracy i konfliktu tożsamości.
Raport pokazuje odrzucenia przed i po przekazaniu do ingestii oraz czas
pobrania, parsowania i filtrowania. Wstrzymane próby mają kategorię błędu
bez zwiększania licznika żądań. `/api/admin/test/provider-metrics` nadal
zwraca zbiorcze błędy od uruchomienia procesu. Raporty nie przeżywają restartu.

## Konfiguracja wyszukiwania

Ustawienia używane przez bieżącą ingestię są zapisywane jako niezmienne
rewizje w PostgreSQL. REST i podpisane akcje Discord używają tej samej
aktywnej rewizji. Każdy cykl przypina ustawienia na czas własnej pracy.
V10 przygotowuje dziewięć wyłączonych szablonów profili. Ich rewizje
można wybierać w konfiguracji, a dostawcy i scoring nadal korzystają z
bieżących ustawień legacy. [Endpointy, dziedziczenie i rollback](infra/PERSISTENCE.md#konfiguracja-od-v10)

## ⚙️ Jak działa pipeline ofert

Nowe i zmienione oferty są zapisywane jako rewizje przed dopasowaniem.
Cykl dopasowuje najwyżej 32 pozycje, również z kolejki po wcześniejszych
uruchomieniach. Jeden zatwierdzony profil kandydata dostarcza lokalny wektor
na cały cykl. Przy braku zatwierdzenia oferty są zbierane i zapisywane, a
kolejka czeka bez zużywania prób. Po zatwierdzeniu kolejny cykl wznawia pracę.
Odrzucone rewizje zachowują stan `FILTERED`. Po dopasowaniu zapisywane są
wyniki i pasmo bieżącej rewizji, z zachowaniem decyzji użytkownika.
Nowa oferta oczekująca na pierwsze przetworzenie zachowuje uprawnienie do
powiadomienia również w kolejnym cyklu i po restarcie aplikacji.

Skala dopasowania, priorytetu i progów to **0–100 pkt**. Dopasowanie z cosinusa
jest skalowane raz i wynosi zero dla brakujących, zerowych, ujemnych lub
nieskończonych wyników podobieństwa. Domyślne progi to dopasowanie 70,
INSTANT 90, DIGEST 60 i TRACKING 40. Ustawienie `archive` (w YAML
`archive-threshold`) to dolna granica TRACKING. Wartości poniżej niej są
archiwizowane. REST i panel Discorda odrzucają niepoprawne wartości i wymagają
`instant > digest > archive`. Stare ułamki, np. `0.8`, zastąp punktami, np.
`80`. Starszy panel Discorda wyślij ponownie, żeby zaktualizować przyciski.
Progi z docelowego planu będą ocenione po kalibracji lokalnego modelu w Stage 05.

```mermaid
flowchart TD
    A[Oferty od dostawców] --> B[Identyfikacja i zapis rewizji]
    B --> C[Kolejka bieżących rewizji]
    C --> D[Lokalne dopasowanie]
    D -->|Odrzucona| E[FILTERED]
    D -->|Zakończona| F[Wyniki i pasmo]
    D -->|Błąd| G[Ograniczone ponowienie]
    G --> C
    F -->|Nowa oferta spełnia warunki wysyłki| H[INSTANT lub kolejka digestu]
```

---

## ⏱ Harmonogram

Domyślnie:
- ingestion: co 2 godziny
- digest: raz dziennie

Konfiguracja w `application.yaml` (`workdone.scheduling.*`).

---

## 🛠 Stack technologiczny

- **Backend:** Java 21, Spring Boot 4.x
- **Dopasowanie:** lokalne embeddingi i reguły. Integracje modeli zewnętrznych poza standardowym uruchomieniem.
- **Storage:** PostgreSQL + pgvector
- **Integracje:** Discord Webhooks + Discord Interactions API

---

## 📂 Struktura

1. **ingestion/** – dostawcy ofert i budowa `SearchContext`
2. **analysis/** – filtrowanie, scoring, klasyfikacja, config runtime
3. **orchestration/** – pipeline end-to-end i harmonogram
4. **interaction/** – endpointy API i obsługa kliknięć Discord
5. **storage/** – zapis ofert + wektory

---

## Eksperymentalna ocena treści ofert

Standardowa konfiguracja wykonuje zero żądań AI. Profil `legacy-offer-ai` jest
nieaktywny. Lokalny model haszuje tokeny i działa bez usług zewnętrznych.
Porównywanie z historycznymi zdalnymi embeddingami pozostaje wyłączone.

Profil `offer-ai-experiment` jest przeznaczony do prób na syntetycznych ofertach
i atrapach HTTP. Sprawdza czytelność i techniczną treść ogłoszenia. Do klienta
trafia wyłącznie ograniczony tytuł i opis oferty. Wynik eksperymentu nie zmienia
punktacji kandydata, priorytetu, klasyfikacji, zapisu ani powiadomień. Status,
powód, dostawca, żądany model i wynik przekazywane są w bieżącym procesie.
Historyczny cache AI nie jest odczytywany ani modyfikowany.

Konfiguracja próby:

- Dodaj `offer-ai-experiment` do aktywnych profili. Ustaw
  `WORKDONE_OFFER_AI_MAX_ATTEMPTS` na liczbę od 1 do 10, np. 3. Domyślne
  `0` blokuje wszystkie żądania. Limit obejmuje każdą próbę, także błędy
  i fallback, i jest odnawiany na początku każdego skanu.
- Kolejność ustawia `WORKDONE_OFFER_AI_ORDER`, domyślnie
  `groq,openai,gemini`. Lista może zawierać podzbiór. Każdy dostawca jest
  osobno konfigurowany przez zmienne
  `WORKDONE_OFFER_AI_<PROVIDER>_ENABLED`,
  `WORKDONE_OFFER_AI_<PROVIDER>_NO_COST_CONFIRMED`,
  `WORKDONE_OFFER_AI_<PROVIDER>_BASE_URL`,
  `WORKDONE_OFFER_AI_<PROVIDER>_MODEL` oraz
  `WORKDONE_OFFER_AI_<PROVIDER>_API_KEY`.
  Podstaw `GROQ`, `OPENAI` lub `GEMINI` za `<PROVIDER>`. Brak pełnych
  ustawień lub potwierdzenia wyłącza dostawcę.
- Podaj bazowy URL z odpowiednim prefiksem wersji API. Groq i OpenAI
  dopisują `/chat/completions`, a Gemini `/models/{model}:generateContent`.
  Dla Gemini podaj sam identyfikator modelu. HTTP jest dozwolone na
  `127.0.0.1` dla atrap. Pozostałe adresy wymagają HTTPS.
- Przed jakąkolwiek próbą z prawdziwym dostawcą właściciel musi potwierdzić
  dostępność danego modelu w swoim bezpłatnym limicie oraz brak automatycznych
  płatnych przekroczeń. Limity aplikacji nie gwarantują zerowych kosztów.
  Produkcja powinna działać bez profilu eksperymentalnego do czasu wdrożenia
  kontraktu zanonimizowanego profilu. Zgodność z realnymi modelami i ceny
  pozostają do weryfikacji przez właściciela.

Pierwsza poprawna odpowiedź kończy fallback. Transport nie ponawia żądań ani
nie podąża za przekierowaniami. Każda próba ma limit 6 sekund. Dostawcę z błędem
konfiguracji, autoryzacji lub modelu odblokowuje restart po poprawieniu
ustawień. Przy 429 obsługiwany jest `Retry-After` z limitem 15 minut, a przy
braku poprawnej wartości obowiązuje 30 sekund. Błędy przejściowe i niepoprawne
odpowiedzi mają 10 sekund przerwy. W trakcie przerw skan może korzystać
z pozostałych dostawców i kontynuuje scoring lokalny. Stany te są w pamięci.

Wyłącz próbę przez usunięcie profilu lub ustawienie limitu na 0. Wycofanie
Stage 02B nie wymaga migracji bazy. Zmiany Compose i publikacja produkcyjna
pozostają poza tym etapem.

---

## 🗺 Roadmapa
- [x] Multi-location
- [x] Discord control panel
- [x] Fallback najlepszej oferty po skanie (toggle)
- [ ] Dashboard webowy
- [ ] OCR dla CV obrazkowych
- [ ] Uczenie preferencji na podstawie decyzji użytkownika
