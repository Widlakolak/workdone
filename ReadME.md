# WorkDone 1.0

WorkDone cyklicznie pobiera oferty z włączonych źródeł i ocenia je lokalnie
w trybie `STRUCTURED_V1`. Na Discord trafiają zakwalifikowane oferty INSTANT
i DIGEST. Wiadomość pokazuje wynik, warunki, potwierdzone dopasowania, braki
i propozycję istniejącego CV. Wybór zapisuje się przy rezerwacji wysyłki.
Brak CV nie blokuje oferty. Dokumenty pozostają lokalnie.

- Przycisk **Otwórz ofertę** w wiadomości bota prowadzi do ogłoszenia.
  Webhook przekazuje link w treści. Gdy URL nie przechodzi walidacji lub
  nie mieści się w wiadomości bez przycisku, pojawia się informacja o braku dostępu.
  **Aplikowano** i **Odrzuć**
  zapisują decyzję dla wskazanej rewizji. W DIGEST numery przycisków
  odpowiadają pozycjom na liście. Aplikację wysyłam samodzielnie.
- **Gmail - do sprawdzenia** to osobna, domyślnie wyłączona dostawa.
  Tytuł wskazuje pasujące profile. Lead nie dostaje punktów ani CV.
  [Selekcja alertów Gmail](infra/EMAIL-INGESTION.md#leady-gmail-na-discordzie).
- [Uruchomienie na QNAP z V28, odbiór i rollback](infra/DEPLOYMENT.md#workdone-10-z-v28-do-v33)
  obejmuje też ręczną ponowną ocenę. Implementacja została sprawdzona
  lokalnie. Odbiór produkcyjny pozostaje otwarty.

## Produkcja

Ostatni opisany stan QNAP TS-451 obejmuje PostgreSQL 17.10, pgvector 0.8.2 i Flyway V28.
Backend po PR #73 działa od 17.12.2026. Aktywny tryb produkcyjny to
`STRUCTURED_V1` (revision 4 / activation 5), z profilem kandydata
version 2 / activation 2. Wcześniejszy odbiór z 18.12.2026 potwierdził automatyczny
zapis ocen, odzyskanie 25 ofert Jobicy i działanie doboru CV z etapu 11C.1.
[Odbiór produkcyjny PR #73](infra/DEPLOYMENT.md#odbiór-produkcyjny-pr-73).
19.12.2026 aktywowano osiem profili bez restartu. Ręczny cykl i import
Gmail zakończyły się poprawnie. Późniejsze odczyty potwierdziły 17 ocen Jobicy
w v4 i automatyczne próby Jooble. Odbiór jakości, całego harmonogramu
oraz dostawy Discord pozostaje otwarty. [Odbiór konfiguracji v4](infra/DEPLOYMENT.md#odbiór-konfiguracji-v4-19-grudnia-2026).

[Raport przełączenia 07C.2 z 15.12.2026](infra/pg17/07C2-results.md)
dokumentuje start na Flyway V24 w trybie LEGACY, integralność danych,
uruchomienie dispatchera i odpowiedź Status w Discordzie.
[07C.3 odebrano warunkowo](infra/pg17/07C3-results.md). Dostawa Discord
czeka na ofertę INSTANT. Odbiór jakości HNSW pozostaje odłożony.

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
  `WORKDONE_REMOTIVE_ENABLED`, `WORKDONE_JOBICY_ENABLED`,
  `WORKDONE_SOLID_JOBS_ENABLED` i `WORKDONE_JOOBLE_ENABLED`. Jooble dodatkowo wymaga `JOOBLE_API_KEY`.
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

### Ręczny import ofert

Właściciel może dodać ofertę z URL i opisem albo polami strukturalnymi,
zapisać sam URL jako szkic lub zaimportować opis zlecenia bez publicznego
odnośnika. Kompletna oferta trafia do istniejącej kolejki. Bieżące metadane
można sprawdzić w podglądzie kwalifikowalności. Importowane oferty mają
wyłączone automatyczne powiadomienia i są przetwarzane dopiero przez
zwykły cykl po zatwierdzeniu profilu. [Kontrakt API i przykłady](infra/MANUAL-IMPORT.md)

### Sprawdzenie i wycofanie

```bash
cd backend
bash ./gradlew --no-daemon test bootJar postgresFixtures
# Po pobraniu zależności ten sam zestaw działa z --offline.
```

`test` używa H2 i atrap. Połączenia z dostawcami są dostępne w osobnym
zadaniu opt-in `liveTest`. CI buduje jeden obraz. Pull requesty, push do
`main` i harmonogram sprawdzają PostgreSQL 17.10 z pgvector 0.8.2.
Każdy build w CI obejmuje [testy budżetu, cache i administracji AI](infra/PERSISTENCE.md#lokalny-test-budżetu)
na izolowanym PostgreSQL 17.10. Zakres regresji Compose zależy od zmian. W GitHub Actions opcja
`postgres` w `Run workflow` pozwala ręcznie wybrać pełną regresję na 15.4, 17
albo na obu wersjach. Ręczne uruchomienia służą weryfikacji. [Tryby i reguły CI](infra/PERSISTENCE.md#testy)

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

Od V22 rekomendacje trafiają do [outboxa w PostgreSQL](infra/PERSISTENCE.md#v22---trwała-kolejka-rekomendacji).
Dispatcher jest domyślnie wyłączony. [Przełączenie i odbiór](infra/DEPLOYMENT.md#przełączenie-powiadomień-v22)
obejmują osobną kontrolę stanu kolejki. Panel i alerty systemowe pozostają poza nią.
Ustawienia powiadomień profilu, w tym kanał i harmonogram, zapisuje się w rewizjach
profilu. [Konfiguracja i zachowanie dostawy](infra/PERSISTENCE.md#v23---powiadomienia-dla-profili-wyszukiwania).

### Panel
Aby wysłać panel sterowania przy włączonym transporcie, użyj nagłówka właściciela:

```http
POST /api/admin/test/show-panel
```

### Raport Status

**Status** pokazuje właścicielowi w prywatnej odpowiedzi ostatni skan, wyniki
dostawców i dostępne oceny profili, cykle digestu, kolejkę oraz diagnostykę AI.
Pełny odczyt zwraca `GET /api/admin/test/status` z nagłówkiem
`X-WorkDone-Owner-Token`. Raport nie uruchamia skanu, wysyłki ani wywołań AI.

- `lastScan` i `lastGlobalDigest` opisują ostatnie wykonania w bieżącym
  procesie, także nieukończony skan lub błąd digestu. `null` oznacza brak
  przebiegu od startu procesu. Wybrane oferty digestu mogą zostać pominięte
  przy rezerwacji.
- `outbox` zlicza aktualne stany w zachowanej kolejce w podziale na trasy
  i profile. Historyczne dostawy obejmują wiadomości `SENT` i ich
  nieanulowane oferty, także po potwierdzeniu przez właściciela. `null`
  w `cooldownUntil` oznacza brak aktywnej blokady.
- `outbox.latestProfileDigests` pokazuje ostatni trwały znacznik cyklu
  dla każdego profilu, także cyklu bez wiadomości. `dueAt` to termin
  harmonogramu. `finishedAt` jest dostępne, gdy bieżący proces zapisał
  ten cykl. Pusta lista oznacza brak zapisanych cykli profili.
- `providerErrorsSinceRestart` obejmuje błędy z bieżącego procesu.
  `ai` zawiera ustawienia, budżety, cache i blokady z istniejącej
  [diagnostyki AI](infra/AI-API.md).

### Import i decyzje właściciela

Wybierz **Importuj ofertę** i wklej URL oraz treść. Brak treści przy poprawnym
URL pozwala zapisać szkic. Wróć do zapisanych ofert przez **Ręczne do decyzji**.
**Do decyzji** w panelu nadal rezerwuje powiadomienia o ofertach dostawców.
[Szczegóły importu, oceny i obsługi starszych przycisków](infra/MANUAL-IMPORT.md#import-i-decyzje-w-discordzie).

**Leady Just Join IT** pokazuje do 5 tytułów z wstępnym sygnałem dopasowania.
Akcja czyta próbkę do 100 zapisanych leadów `UNVERIFIED_INCOMPLETE`,
uporządkowanych rosnąco po `external_id`, i używa profili przypiętych do
aktywnej konfiguracji. Każdy tytuł otwiera kanoniczny link. Lista nie zawiera
pełnego opisu i nie weryfikuje aktualności ogłoszenia.

### Najważniejsze akcje
- `config|status`
- `config|refresh_cv`
- `config|use_cv_skills`
- `config|run_ingestion`
- `config|best_offer_fallback|true` (włącz fallback najlepszej oferty)
- `config|best_offer_fallback|false` (wyłącz fallback)

---

## Źródła i diagnostyka

Obsługiwane źródła obejmują Jooble, Jobicy, Remotive, SOLID.Jobs oraz
kanały RSS We Work Remotely i Remote OK. Projekty freelance udostępnia
Freelancehunt przez REST API v2. Integracja jest domyślnie wyłączona.
Wymaga tokenu konta, potwierdzenia warunków dostępu przez właściciela
i jawnych identyfikatorów umiejętności w trybie legacy.

Oferty pracodawców można pobierać z wybranych tablic Greenhouse, Lever
i Ashby. Każda tablica wymaga jawnego włączenia i potwierdzenia dostępu
oraz retencji. PostgreSQL przechowuje okno kolejnego pobrania i pozycję
rotacji. [Konfiguracja tablic pracodawców](infra/PROVIDERS.md#tablice-pracodawców)

Konfiguracja przypięta na początku cyklu steruje jego przebiegiem. Planer grupuje
kryteria prowadzące do tego samego zapytania. Adaptery zachowują poprawne
oferty do trwałej obserwacji, także przy nieznanej kwalifikowalności
geograficznej. Dopasowanie następuje po zapisaniu obserwacji.

Raport właściciela `GET /api/admin/test/ingestion-metrics` pokazuje plan,
deduplikację, faktyczne próby HTTP, wstrzymania, strony, rekordy i wyniki
zapisu. [Konfiguracja źródeł, limity i odbiór](infra/PROVIDERS.md)

## Konfiguracja wyszukiwania

Ustawienia używane przez bieżącą ingestię są zapisywane jako niezmienne
rewizje w PostgreSQL. REST i podpisane akcje Discord używają tej samej
aktywnej rewizji. Każdy cykl przypina ustawienia na czas własnej pracy.
V10 udostępnia dziewięć wyłączonych szablonów. Domyślnym trybem
konfiguracji jest `LEGACY`. Tryb `STRUCTURED_V1` można włączyć, zapisując
i aktywując rewizję z wybranymi profilami, kryteriami i rynkami.
[Aktywacja i reguły dopasowania](infra/MATCHING.md)

## Kwalifikacja ofert i wynagrodzenia

Właściciel może podejrzeć kwalifikację zapisanej rewizji oferty dla
włączonych profili z aktywnej lub wskazanej rewizji konfiguracji.
Podgląd uwzględnia tryb pracy, zasięg geograficzny, biuro, seniority
i reguły wynagrodzeń. Zwraca wynik, kody przyczyn i ograniczone dowody.
Typ oferty jest niezależny od umowy, więc umowa B2B może dotyczyć
zatrudnienia. Podgląd pokazuje budżet ogłoszenia Freelancehunt z walutą,
dostępność projektu i ograniczenia Plus. Termin składania ofert jest osobny
od terminu wykonania. Budżet źródłowy zachowuje nieznany okres i podstawę
rozliczenia. W [imporcie ręcznym](infra/MANUAL-IMPORT.md) można określić
zakres prac, godziny, oba terminy i sposób rozliczenia.

W trybie strukturalnym kwalifikowalność poprzedza ocenę dowodów dla
każdego zastosowanego profilu. W 05D.4a ogólny tytuł programistyczny
można doprecyzować na podstawie stosu i zakresu pracy. Profil freelance
obsługuje też techniczne zlecenia opisane jako zadanie. W 05D.4b parser
PL/EN porządkuje HTML i tekst, rozpoznaje sekcje oraz zapisuje staż,
wykształcenie i języki z poziomami CEFR. Złożone warunki, których nie
da się jednoznacznie zapisać, kieruję do przeglądu. W 05D.4c sprawdzam
wymagany kraj kandydata niezależnie od trybu pracy i oceniam jawne warianty
obecności w biurze, wynagrodzenia i poziomu stanowiska według efektywnych
preferencji profilu. W 05D.4d rozróżniam rolę zawodową, pracę projektową
i zadania przydatne w innej roli. Sama lista technologii przy zatrudnieniu
nie potwierdza miesięcy ich używania. Wynik dopasowania, priorytet
i pokrycie dowodami mają osobne pola. Podgląd i historia są
dostępne właścicielowi według konkretnej rewizji oferty.
[Reguły, API i historia ocen](infra/MATCHING.md) · [Kwalifikowalność](infra/ELIGIBILITY.md)

## ⚙️ Jak działa pipeline ofert

Nowe i zmienione oferty są zapisywane jako rewizje przed dopasowaniem.
Cykl dopasowuje najwyżej 32 pozycje, również z kolejki po wcześniejszych
uruchomieniach. Legacy używa lokalnego wektora, a tryb strukturalny
zatwierdzonych faktów przypiętych do cyklu. Przy braku zatwierdzenia
oferty są zbierane i zapisywane, a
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

W V20 wynik z cache ma status `CACHE`, a nowa ocena ma status `AI`.
Zmienne `WORKDONE_OFFER_AI_CACHE_TTL_HOURS` (domyślnie 168) i
`WORKDONE_OFFER_AI_CACHE_RETENTION_HOURS` (336) wyznaczają ważność i termin
sprzątania od zapisu. Podaj całkowite godziny od 1 do 2160. Retencja musi
być co najmniej tak długa jak ważność. Zmiana dotyczy nowych zapisów.
Przy błędnych ustawieniach pozostaję przy ocenie lokalnej. Terminy ważności
i retencji nie zwalniają klucza po nierozstrzygniętej wysyłce. Również ręczny skan pomija
identyczne żądanie do rozliczenia próby lub jawnej decyzji o zwolnieniu blokady.
[Zasady przechowywania](infra/PERSISTENCE.md#cache-oceny-ogłoszenia-od-v20)

### Diagnostyka AI

[API właściciela](infra/AI-API.md) pod `/api/admin/ai` działa również bez profilu
eksperymentalnego. Sprawdzam konfigurację, budżety, cache, historię prób
i blokady bez wysyłania zapytań do dostawców. Rozliczone tokeny i rezerwacje
pokazuję oddzielnie. Koszt finansowy pozostaje nieznany. V21 zapisuje decyzję
o zwolnieniu pojedynczej blokady. Nie ponawia wysyłki.
[Procedura odbioru 05C na QNAP](infra/DEPLOYMENT.md#odbiór-05c-na-qnap)

### Konfiguracja próby

- Dodaj `offer-ai-experiment` do aktywnych profili. Ustaw
  `WORKDONE_OFFER_AI_MAX_ATTEMPTS` na liczbę od 1 do 10, np. 3. Domyślne
  `0` blokuje żądania i odczyt cache. Limit obejmuje każdą próbę, także błędy
  i fallback, i jest odnawiany na początku każdego skanu.
- Kolejność ustawia `WORKDONE_OFFER_AI_ORDER`, domyślnie
  `groq,gemini,openrouter,openai`. Jawna lista zachowuje kolejność i może zawierać podzbiór. Każdy dostawca jest
  osobno konfigurowany przez zmienne
  `WORKDONE_OFFER_AI_<PROVIDER>_ENABLED`,
  `WORKDONE_OFFER_AI_<PROVIDER>_NO_COST_CONFIRMED`,
  `WORKDONE_OFFER_AI_<PROVIDER>_BASE_URL`,
  `WORKDONE_OFFER_AI_<PROVIDER>_MODEL` oraz
  `WORKDONE_OFFER_AI_<PROVIDER>_API_KEY`.
  Podstaw `GROQ`, `GEMINI`, `OPENROUTER` lub `OPENAI` za `<PROVIDER>`. Brak pełnych
  ustawień lub potwierdzenia wyłącza dostawcę.
- Akceptuję wyłącznie `https://api.groq.com/openai/v1`,
  `https://generativelanguage.googleapis.com/v1beta` i `https://api.openai.com/v1`
  dla właściwego dostawcy. Nie dopisuj portu, końcowego ukośnika, klucza
  ani ścieżki metody. Klient dodaje `/chat/completions` albo dla Gemini
  `/models/{model}:generateContent`. HTTP na loopback działa tylko w testach.
  OpenRouter pozostaje zablokowany poza atrapami. OpenAI pozostawiam wyłączone.
  [Audyt taryf i routingu](infra/AI-PROVIDERS.md)
- Dla każdego dostawcy ustaw też poniższe zmienne z tym samym prefiksem
  `WORKDONE_OFFER_AI_<PROVIDER>_`. W YAML odpowiadają im pola pod
  `workdone.ai.offer-analysis.<provider>`, np. `automatic-daily`.

| Sufiks | Znaczenie |
| --- | --- |
| `CONFIRMED_MODEL` | Dokładny identyfikator modelu zweryfikowanego jako bezpłatny. Musi być równy `MODEL`. |
| `NO_COST_VERIFIED_AT`, `NO_COST_VALID_UNTIL` | Czas sprawdzenia i wyłączny koniec ważności w UTC, np. `2026-01-01T00:00:00Z`. Maksymalnie 30 dni. |
| `PAID_OVERAGES_BLOCKED` | `true` dopiero po sprawdzeniu technicznej blokady płatnych przekroczeń. |
| `ROUTING_POLICY` | Dla połączeń bezpośrednich `direct-v1`. Zasady OpenRouter opisuje audyt. |
| `NO_COST_BINDING` | Dokładne powiązanie z konfiguracją według wzoru poniżej. |
| `ACCOUNT_SCOPE` | Stały, niesekretny alias konta lub organizacji, np. `lab-1`. Małe litery ASCII, cyfry, kropki, myślniki i podkreślenia, pierwszy znak alfanumeryczny, do 96 znaków. Zachowaj go przy rotacji klucza. |
| `POOLING` | `MODEL` dla potwierdzonych osobnych pul albo `ACCOUNT` dla jednej puli wszystkich modeli konta u dostawcy. |
| `RPM`, `RPD` | Wspólny limit żądań w ostatniej minucie i dobie. |
| `AUTOMATIC_DAILY`, `MANUAL_DAILY` | Dodatkowe limity dobowe dla harmonogramu i skanów uruchomionych przez użytkownika. |
| `TPM`, `TPD` | Wspólny limit tokenów w ostatniej minucie i dobie. |

W `NO_COST_BINDING` wpisuję kolejno nazwę dostawcy wielkimi literami,
alias konta, model, bazowy URL i wersję routingu, oddzielone znakiem `|`.
Przykład składni to `GROQ|lab-1|openai/gpt-oss-20b|https://api.groq.com/openai/v1|direct-v1`.
Dla OpenRouter na końcu dopisuję `|EXECUTOR|RESPONSE_PROVIDER` z wartościami
obu pól. Nie wyliczam potwierdzenia automatycznie z bieżących ustawień.
Zmiana któregokolwiek elementu wymaga ponownego sprawdzenia. Po błędzie
stosuję [procedurę ponownego potwierdzenia](infra/DEPLOYMENT.md#ponowne-potwierdzenie-dostępu-ai).

Wszystkie sześć limitów wymaga liczby całkowitej od 0 do 2147483647.
Zero blokuje korzystanie z danej puli. Puste lub błędne pole wyłącza
dostawcę. Propozycja dla Groq to 8 RPM, 80 RPD, 60 automatycznych i 20
ręcznych dziennie na model. Nie potwierdziłem tych limitów ani dostępnego
budżetu tokenów. Nie wpisuję ich jako wartości domyślnych.

Przed ustawieniem `ENABLED=true` i `NO_COST_CONFIRMED=true` sprawdź w panelu
dostawcy model, zakres współdzielenia, dostępne limity i blokadę płatnych
przekroczeń. Sam klucz nie potwierdza bezpłatnego dostępu. Przy wątpliwościach
pozostaw profil wyłączony. Produkcyjny Compose nie włącza eksperymentu.

Pierwsza poprawna odpowiedź lub trafienie cache kończy próby. Każdy POST
wymaga własnej rezerwacji. [Przebieg analizy i przerwy](infra/MATCHING.md#etap-05c)
oraz [zapis i test PostgreSQL](infra/PERSISTENCE.md#budżet-ai-od-v19)
opisują zachowanie po błędach i restarcie.

Aby wyłączyć zewnętrzne AI, usuń profil `offer-ai-experiment` lub ustaw
`WORKDONE_OFFER_AI_MAX_ATTEMPTS=0` i zrestartuj wszystkie instancje.
Dla jednego dostawcy ustaw jego `ENABLED=false`. Nie usuwaj rezerwacji.
Wyłączenie nie anuluje żądań już przyjętych przez dostawcę.

---

## 🗺 Roadmapa

Zasady pracy i weryfikacji poprzednich etapów są w [AGENTS.md](AGENTS.md).
W etapach z opisanym statusem wskazuję osobno stan implementacji i PR
(w przeglądzie lub scalony) oraz odbiór produkcyjny. Prace przyszłe mają
status planowanych albo zablokowanych, jeśli brakuje warunku wstępnego.

- [x] Multi-location
- [x] Discord control panel
- [x] Fallback najlepszej oferty po skanie (toggle)
- [ ] Dashboard webowy — tylko jeśli Discord ogranicza codzienną pracę (11C).
- [ ] OCR dla CV obrazkowych — tylko gdy potrzebny dokument nie daje się odczytać.
- [ ] Informacja zwrotna z decyzji użytkownika — 11B, bez automatycznych zmian preferencji.

- [x] **04D** SOLID.Jobs oraz domyślna regresja PostgreSQL 15.4.
  [Kontrakt, budżety i stan polskich źródeł](infra/PROVIDERS.md#solidjobs)
- [x] **04E** Freelancehunt i ręczny import projektów z oceną wynagrodzeń.
  [Konfiguracja i próby odbiorowe](infra/PROVIDERS.md#freelancehunt)
- [x] **04F** Greenhouse, Lever i Ashby z konfigurowalnymi tablicami,
  trwałym odpytywaniem i zachowaniem historii ofert.
- [x] **05A** Jawnie aktywowane dopasowanie wieloprofilowe, słownik PL–EN,
  punktacja oparta na zatwierdzonych dowodach i niezmienna historia ocen.
  [Reguły, API i korpus](infra/MATCHING.md)
- [x] **05B** Lokalna diagnostyka wielojęzyczna na E5-small INT8,
  opcjonalny worker, osobny cache i dwujęzyczny korpus syntetyczny.
  Aktywacja pozostaje związana z pomiarem jakości i odbiorem na QNAP.
  [Konfiguracja, pomiary i ograniczenia](infra/EMBEDDINGS.md)
- [ ] **05B.1 - External semantic providers and comparative benchmark.**
  [Plan porównania PL/EN](infra/EMBEDDINGS.md#05b1---external-semantic-providers-and-comparative-benchmark).
  Osobny etap, niezależny od 06A.
- [ ] **05C - zmiany scalone, odbiór produkcyjny otwarty.** Budżety i diagnostyka AI. Opcjonalni bezpłatni dostawcy AI, jawne budżety zapytań
  i ograniczone dane wejściowe. [Wymagania budżetów AI](infra/MATCHING.md#etap-05c)
  - **05C.1 - scalone w PR #32.** Trwały budżet, kontrola częstotliwości i rozliczenia w PostgreSQL. Odbiór produkcyjny pozostaje otwarty.
  - **05C.2 - scalone w [PR #33](https://github.com/Widlakolak/workdone/pull/33).** Wersjonowany cache, minimalizacja wejścia i diagnostyka wewnętrzna.
  - **05C.3 - scalone w [PR #34](https://github.com/Widlakolak/workdone/pull/34).** [Diagnostyka i decyzje właściciela](infra/AI-API.md),
    raport przebiegu i regresja techniczna. Bez wdrożenia na QNAP.
  - **05C.4 - scalone w [PR #35](https://github.com/Widlakolak/workdone/pull/35).** [Zgodność dostawców i bezpieczeństwo rozliczeń](infra/AI-PROVIDERS.md).
    OpenRouter działa tylko z atrapą. Bez aktywacji dostawców i wdrożenia.
  - Po niezależnej walidacji jakości zaplanuję [ekstrakcję niejednoznacznych wymagań](infra/MATCHING.md#przyszła-ekstrakcja-wymagań).
- [x] **05D - prace zakończone.** Pełna walidacja jakości pozostaje nierozstrzygnięta. Odbiór produkcyjny `STRUCTURED_V1` pozostaje otwarty.
  - **05D.1 — zaimplementowane i scalone w [PR #20](https://github.com/Widlakolak/workdone/pull/20).** Ewaluator offline i 22 etykietowane oferty syntetyczne. [Wyniki i odtworzenie](infra/MATCHING-QUALITY.md#wersje-i-odtworzenie-bazy).
  - **05D.2 — diagnostyka offline scalona w [PR #22](https://github.com/Widlakolak/workdone/pull/22).** Audyt scalony w PR #20. Odtworzyłem bazę 05D.1, opisałem osiem pominięć i porównałem limity oraz kategorie na tym samym korpusie syntetycznym. [Wyniki 05D.2](infra/MATCHING-QUALITY.md#diagnostyka-i-ranking-05d2).
  - **05D.3b — lokalny pomiar bazowy zakończony.** Z 35 ofert `CALIBRATION` profil zastosował się do 12. Do raportu nie weszła żadna oferta. Podział 35/15 i zatwierdzone dane są zamrożone do dalszych porównań. [Wyniki i ograniczenia](infra/MATCHING-QUALITY.md#wynik-bazowy-05d3b).
  - **05D.4a - scalone i zweryfikowane na `CALIBRATION`.** Profil zastosowano dla 21/35 ofert wobec 12/35 wcześniej i dla wszystkich 8 ofert przydatnych wobec 3/8 wcześniej. Recall routingu wyniósł 0/1 w obu pomiarach. [Wynik 05D.4a](infra/MATCHING-QUALITY.md#odbiór-05d4a).
  - **05D.4b - scalone w PR #25, lokalny odbiór zakończony.** W końcowym `CALIBRATION` profil zastosowano dla 22/35 ofert, w tym 8/8 przydatnych. Do raportu dopuszczono 1/35 ofert, recall routingu wyniósł 0/1, a parser zgłosił 103 niejednoznaczne fragmenty. [Końcowy pomiar 05D.4b](infra/MATCHING-QUALITY.md#końcowy-pomiar-calibration-05d4b)
  - **05D.4c - PR #26 i #27 scalone, lokalny odbiór zakończony.** W drugim pomiarze `CALIBRATION` profil otrzymały 22/35 ofert, w tym 8/8 przydatnych. Do przeglądu trafiło 19/35, silnik wykluczył 3/35, a liczba błędnych twardych włączeń spadła z 6/7 do 4/7. Do raportu zakwalifikowała się 1/35 ofert. Recall routingu pozostał na poziomie 0/1. [Drugi pomiar 05D.4c](infra/MATCHING-QUALITY.md#drugi-lokalny-pomiar-calibration)
  - **05D.4d - scalone w [PR #28](https://github.com/Widlakolak/workdone/pull/28), lokalny odbiór zakończony.** W dwóch pomiarach 35 ofert CALIBRATION rozszerzenie opisów projektów zwiększyło pokrycie z 64,51% do 86,30%. W obu przypadkach do raportu weszły 2 oferty wymagające przeglądu. [Oba pomiary](infra/MATCHING-QUALITY.md#odbiór-05d4d)
  - **05D.4e - scalone w [PR #29](https://github.com/Widlakolak/workdone/pull/29).** Porównałem trzy widoki offline i oznaczyłem w digescie oferty do weryfikacji. Progi i uprawnienia do wysyłki pozostały bez zmian. Po pierwszych pomiarach CALIBRATION obu profili oddzieliłem wybór ofert od grupowania w sekcje. [Korekta R2](infra/MATCHING-QUALITY.md#korekta-rankingu-05d4e-r2) została objęta końcowymi pomiarami offline. [Wyniki i procedura](infra/MATCHING-QUALITY.md#routing-i-ranking-05d4e)
  - **05D.4f.1 - scalone w [PR #30](https://github.com/Widlakolak/workdone/pull/30).** Dodałem [narzędzia i protokół niezależnej walidacji](infra/evaluation/INDEPENDENT.md). Sprawdziłem je na danych syntetycznych.
  - **05D.4f.5 - [podsumowanie walidacji](infra/MATCHING-QUALITY.md#podsumowanie-walidacji-05d4f5).** Porównałem profile v1 i v2 na HOLDOUT (15 ofert) i Independent (42 z planowanych 50). W obu próbach zabrakło ofert `ELIGIBLE + RELEVANT`. W sekcjach R2 Top 5 dla HOLDOUT v2 znalazły się 3 oferty `INELIGIBLE` przy wymaganym zerze.
- [x] **06A - Durable notification outbox.** Scalony w PR #37.
  [Kolejka, rozliczenia i odzyskiwanie wiadomości](infra/PERSISTENCE.md#v22---trwała-kolejka-rekomendacji).
  Dispatcher uruchomiony na QNAP w 07C.2.
- [x] **06B.** Kanały i harmonogramy Discord dla poszczególnych profili. Scalony w PR #38.
- [x] **06C** Interfejs ręcznego importu i decyzji właściciela w Discordzie.
- [x] **06D** [Raportowanie powiadomień i dostawców](#raport-status).
- [x] **07A - Przygotowanie migracji PostgreSQL 15.4 → 17.**
  [Narzędzia, instrukcja SSH, przełączenie i rollback](infra/pg17/README.md).
- [x] **07B - Migracja próbna na QNAP.** Integralność danych, Flyway V18 → V24
  i zasoby zaakceptowane na TS-451 14.12.2026.
  [Wyniki 07B](infra/pg17/README.md#wyniki-07b-z-14122026).
- [x] **07C.1A - Odbiór infrastruktury i backendu na QNAP.** Po
  [NO-GO z 14.12.2026](infra/pg17/07C1-results.md) zatwierdzono podział zakresu.
  [Próba PG17/V24 i backendu na rzeczywistych danych](infra/pg17/07C1A.md#raport-07c1a-na-qnap)
  zaliczona. Audyt potwierdził LEGACY i zakończony cykl ingestion.
  Odtworzenie PG15.4/V18 z archiwum na QNAP zaliczone. Scoring LEGACY z cache
  zaliczony lokalnie i w CI PG17/V24. Podczas prób nie zauważyłem problemów
  z pozostałymi aplikacjami. Odbiór techniczny zatwierdzony 14.12.2026.
  [Rozliczenie scoringu z cache i granice odbioru](infra/pg17/07C1A.md#warunki-zamknięcia).
- [x] **07C.2 - Przełączenie produkcji.** Zakończone 15.12.2026 na QNAP.
  [Raport PG17/V24 i odbioru Discord](infra/pg17/07C2-results.md).
  Stary PGDATA i kopie zachowane. Po wznowieniu zapisów obowiązuje
  [odzyskiwanie na PG17](infra/pg17/README.md#rollback), nie prosty downgrade.
- **07C.3 - [Odbiór warunkowy](infra/pg17/07C3-results.md).** 46 h pracy,
  23 ukończone cykle i odtworzona kopia PG17. Brak ofert INSTANT.
- [x] **07C.4 - [Odbiór `deploy.sh --check` na QNAP](infra/pg17/07C3-results.md#odbiór-07c4-na-qnap).**
  PASS 16.12.2026. Wynik dotyczy kontroli produkcyjnej. CI ma domyślnie PG17 i opcjonalnie PG15.

### Następne etapy — znalezienie pracy

[Pełny plan, kolejność i kryteria odbioru](infra/ROADMAP.md).
Priorytetem są aktualne oferty warte aplikacji, nie liczba pobrań ani modeli AI.
[Przygotowanie implementacji 15F](infra/ROADMAP.md#15f---przygotowanie-implementacji-analiza-bez-zmian-kodu)
oddziela wyniki audytu od projektów napraw i otwartych decyzji.

- [ ] **08 - Zasięg i stan bazowy.** 08A: konfiguracja v4 aktywna, odbiór techniczny zaliczony;
  odbiór funkcjonalny otwarty. 08A.R1: rotacja zapytań 50/50. 08B: raporty rzeczywistych skanów,
  pominiętych ofert i przyczyn odrzucenia; tygodniowy pomiar użyteczności.
- [ ] **09 - Źródła ofert.** 09A: odbiór istniejących integracji, w tym
  SOLID.Jobs i wybranych tablic pracodawców. 09B: import alertów Indeed, LinkedIn,
  No Fluff Jobs i Just Join IT odebrany; do wykonania uzupełnianie pełnych opisów
  i przepływ do rekomendacji. Dalsze alerty i n8n tylko w razie potrzeby.
  09C: kolejne źródła według luk.
- [ ] **10 - Trafność.** 10A: LEGACY vs STRUCTURED_V1 na niezależnej próbie
  rzeczywistych ofert. 10B: korekta konkretnych błędów kwalifikacji, scoringu
  i rankingu. 10C: odbiór jakości aktywnego STRUCTURED_V1.
- [ ] **11 - Od rekomendacji do aplikacji.** Dobór CV (11C.1) odebrany.
  W planie pozostają wsparcie aplikowania w Discordzie (11C.2), list motywacyjny
  na żądanie (11C.3), śledzenie aplikacji i rekrutacji (11B) oraz krótka lista (11A).
  Mierzyć trafne oferty, aplikacje, odpowiedzi i rozmowy.
- [ ] **12 - Opcjonalna semantyka.** 12A: E5 lub inne modele tylko po wykazaniu
  luki jakościowej. 12B / **07C.1B**: HNSW tylko dla uzasadnionego wyszukiwania
  wektorowego, gdy dokładne zapytania nie wystarczą. Historyczny odbiór HNSW
  pozostaje NO-GO; [kryteria](infra/pg17/README.md#kryteria-przed-pomiarem)
  pozostają w mocy. Nie blokuje to etapów 08–11.
