# 🚀 WorkDone – AI Agent Rekrutacyjny (Backend)

WorkDone to backendowy agent rekrutacyjny działający cyklicznie. Zbiera oferty pracy z wielu źródeł, filtruje je regułami i scoringiem semantycznym, a następnie wysyła powiadomienia na Discord.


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
- `POST /api/profile/rebuild` zwraca jedynie `{"refreshed":...}`. CV jest
  parsowane lokalnie i służy wyłącznie do lokalnego embeddingu w pamięci.
  Ekstrakcja metadanych z CV, zewnętrzny scoring i embeddingi oraz wektorowa
  deduplikacja są nieaktywne w standardowym uruchomieniu. Działa filtrowanie
  regułowe, lokalne porównanie wektorów i deduplikacja dokładna. Dotychczasowe
  dane i cache pozostają w bazie.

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
bash ./gradlew --no-daemon test bootJar
# Po pobraniu zależności ten sam zestaw działa z --offline.
```

`test` używa H2 i atrap. Osobne zadanie `liveTest` może połączyć się z
dostawcami ofert i nie jest uruchamiane w CI. PR uruchamia `test` oraz
`bootJar`. Publikacja obrazu z `main` wymaga udanego zadania testowego.

Do ręcznego smoke testu uruchom JAR na loopback z osobną bazą, syntetycznym
katalogiem profilu i wyłączonymi integracjami. Ustaw `WORKDONE_BASE_URL` na
adres testowanej instancji. Sprawdź anonimowe `GET /actuator/health` (tylko
`status`) oraz `GET /api/admin/config/status` (401). Następnie sprawdź status
jako właściciel, przekazując sekret na stdin i bez włączonego śledzenia powłoki:

```bash
printf 'X-WorkDone-Owner-Token: %s\n' "$WORKDONE_OWNER_TOKEN" |
  curl -fsS --header @- "$WORKDONE_BASE_URL/api/admin/config/status"
```

Tym samym nagłówkiem wykonaj `POST /api/profile/rebuild` i sprawdź, że
odpowiedź nie zawiera tekstu dokumentu. Niepodpisany POST do callbacku ma dać
401. Kryteria podpisów i dozwolonych akcji pokrywa test lokalny.

Jeśli podejrzany klucz Jooble z wcześniejszej konfiguracji był ważny, unieważnij
go u dostawcy, wprowadź nową wartość przez magazyn sekretów i zaktualizuj
powiązane konfiguracje. Samo usunięcie literału z bieżącej wersji nie usuwa
go z historii. W razie problemu wyłącz integracje i ogranicz dostęp sieciowy.
Wycofanie wersji wykonaj ręcznie na poprzednim znanym obrazie, zachowując bazę
i katalog CV. Przywrócenie starszej wersji wymaga wcześniejszego ograniczenia
tras administracyjnych i profilu do zaufanej sieci.

---

## ✅ Co jest najważniejsze teraz

1. **Multi-Location Policy** – możesz utrzymywać wiele polityk lokalizacji naraz (remote/hybrid/onsite + max dni w biurze).
2. **Dynamiczny panel Discord** – status i konfiguracja „w locie” bez restartu aplikacji.
3. **Fallback „najlepsza oferta po skanie”** – opcjonalny tryb: jeśli po skanie nie było żadnej oferty INSTANT, system może wysłać jedną najlepszą ofertę.
4. **Pending Queue** – oferty `ANALYZED` czekają na decyzję (`Aplikowano` / `Odrzuć`).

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

## ⚙️ Jak działa pipeline ofert

```plain
CV files -> local text extraction -> local embedding

Scheduler/manual trigger ->
  Ingestion (zbieranie ze wszystkich źródeł naraz) ->
  Pre-processing (Staging):
    - Must-Have filtering
    - Semantic Scoring (Cosine Similarity)
    - **Zapis wszystkich "Must-Have OK" do bazy (Status: NEW)**
  Selekcja TOP-N:
    - Sortowanie całego batcha po dopasowaniu semantycznym
    - Scoring lokalny i klasyfikacja. Ścieżka zewnętrznego AI jest domyślnie nieaktywna.
  Klasyfikacja & Notify:
    - INSTANT (wysyłane natychmiast)
    - Daily Digest (AI Blessed + Top 10 Best of Rest)
    - opcjonalnie: best-offer fallback, jeśli w skanie nie było INSTANT
```

```mermaid
flowchart LR

    %% ===== PROFILE =====
    A[CV Files] --> B[Merge Documents]
    B --> C[Local text extraction]
    C --> D[Local embedding]
    D --> E[Profile Vector]

    %% ===== TRIGGER =====
    T[Scheduler / Manual Trigger]

    %% ===== INGESTION =====
    T --> F[Ingestion<br/>Providers × Search Contexts]

    %% ===== PROCESSING =====
    F --> G[Enrich Data]
    G --> H[Deduplication]

    %% ===== MATCHING (FAZA 1) =====
    H --> I[Must-Have Filter]
    I --> J[Semantic Scoring<br/>Cosine Similarity]
    
    %% ===== STAGING =====
    J --> J1[(DB Staging<br/>Status: NEW)]
    
    %% ===== SELEKCJA (FAZA 2) =====
    J1 --> J2[Sort by Score<br/>& Select Top-N]

    %% ===== INTELIGENTNE AI =====
    J2 --> K{Deep AI Analysis? Off by default}
    K -- YES --> L1{AI Cache Hit?}
    L1 -- NO --> L2[Multi-Model LLM<br/>Scoring & Reasoning]
    L1 -- YES --> M
    L2 --> M[Final Score]
    K -- NO --> M

    %% ===== CLASSIFICATION =====
    M --> N[Classification<br/>INSTANT / DIGEST / ARCHIVE]

    %% ===== FINALIZACJA =====
    N --> O[(DB Update<br/>Status: ANALYZED)]
    O --> P[Discord Notify]

    %% ===== POWIĄZANIE PROFILU =====
    E -. used for .-> J
```
```mermaid
flowchart TD

    A[Offers Scored] --> B{Score Band}

    %% ===== CLASSIFICATION =====
    B -->|>= 90| C[INSTANT]
    B -->|60-89| D[DIGEST]
    B -->|40-59| E[STORE ONLY]
    B -->|< 40| F[ARCHIVE]

    %% ===== STORAGE =====
    C --> G[Save Offer]
    D --> G
    E --> G
    F --> G

    %% ===== GLOBAL CONTEXT =====
    G --> H[Batch Context<br/>All Offers in Run]

    %% ===== DECISION =====
    H --> I{Any INSTANT?}

    %% ===== INSTANT PATH =====
    I -->|YES| J[Send INSTANT alerts]

    %% ===== FALLBACK =====
    I -->|NO| K[Select BEST OFFER<br/>from ALL offers]
    K --> L[Send fallback notification]

    %% ===== DIGEST =====
    D --> M[Daily Digest Queue]
```

> Uwaga: fallback „najlepszej oferty” **nie zastępuje** INSTANTów. INSTANTy nadal idą normalnie.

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

## Ścieżka zewnętrznego scoringu (nieaktywna domyślnie)

System został zoptymalizowany pod kątem limitów API (np. Groq/OpenAI):
- **Batch Selection**: AI nie jest odpalane dla każdej oferty. System wybiera tylko 2-3 najlepsze oferty z danego runu.
- **AI Result Cache**: Wyniki analizy AI są zapisywane w bazie danych po `fingerprint`. Raz oceniona oferta nigdy nie zużyje tokenów ponownie.
- **Smart Rate Limiting**: System inteligentnie parsuje odpowiedzi 429 (Rate Limit) i blokuje dany model na dokładnie taki czas, o jaki prosi dostawca (obsługa h/m/s).
- **Staging Area**: Wszystkie oferty spełniające bazowe kryteria (Must-Have) trafiają do bazy przed analizą AI, budując bazę wiedzy.

---

## 🗺 Roadmapa
- [x] Multi-location
- [x] Discord control panel
- [x] Fallback najlepszej oferty po skanie (toggle)
- [ ] Dashboard webowy
- [ ] OCR dla CV obrazkowych
- [ ] Uczenie preferencji na podstawie decyzji użytkownika