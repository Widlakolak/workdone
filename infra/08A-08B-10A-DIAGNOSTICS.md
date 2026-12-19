# Diagnostyka 08A/08B/10A

## 1. Aktualny stan

Stan `main` po PR #86 używa osobnego workflow
`.github/workflows/copilot-setup-steps.yml` do uruchomienia kompilacji testów
klas backendu na JDK 21. Workflow nie zmienia konfiguracji aplikacji ani profili.

`STRUCTURED_V1` jest aktywnym trybem ocenianym w `OfferIngestionOrchestrator`.
Główny cykl pobiera oferty według `SearchPlanner`, zapisuje rewizje przez
`OfferStore`, przechodzi listę oczekujących rewizji przez `claimPending()` i
wykonuje `StructuredMatching.evaluate()` oraz `enrich()`. Wynik zapisuje
`finishStructured()` wraz z batchem w `offer_assessment`. Oznaczenie
`NO_APPLICABLE_PROFILE`, `EXCLUDED` lub `RECOMMENDATION` dotyczy batcha oceny,
a nie osobnego profilu.

Pipeline ma limit 32 rewizji na claim. Kolejne próby są limitowane do trzech.
Po 1. niepowodzeniu ponowienie następuje po 1 minucie, po 2. po 5 minutach,
a po 3. błąd kończy rewizję natychmiast jako `FAILED`. Jeżeli rewizja pozostanie
CLAIMED bez rezultatu, starszy niż 10 minut lease również przechodzi do
`FAILED` przy następnym claim. To nie oznacza trwale niskiej jakości oferty -
brakujące dane będą miały stan REVIEW_REQUIRED, a błąd przetwarzania może być
osobnym problemem zapisu.

## 2. Potwierdzone mechanizmy i problemy

### 08A - profile i zapytania

- Aktywne profile pochodzą z rekordu aktywnej konfiguracji i zatwierdzonych
  dokumentów kandydata. Kod nie odczytuje aktywnej konfiguracji z osobnego pliku
  repozytorium.
- `SearchPlanner.structured()` tworzy maksymalnie 64 kryteria: każdy aktywny
  profil x maksymalnie 12 rynków, potem limit 4 zapytania na provider.
- Rotacja jest zapisywana w bazie i dla providerów contextual/own-queries
  wybiera najstarszy profil, następnie rynek. `REQUESTS_OMITTED` rozlicza
  zapytania pominięte przez limit; `COOLDOWN_SKIPS` i `RATE_LIMIT_COOLDOWN`
  rozliczają osobne blokady.
- Rozpoznawanie ról w `MatchingVocabulary` i `RoleRecognition` obejmuje
  Java, backend, software engineer, full stack, integracje/API,
  automatyzację, QA, wsparcie techniczne i oceny AI. Obecne role PL i EN
  są jawnie zdefiniowane.
- Senority, lokalizacja i tryb pracy są oddzielone od nazwy roli. Eligibility
  rozróżnia POLSKĘ/REMOTE/HYBRID/ONSITE, limity dni biurowych i relocation.
- Java nie jest globalnie warunkiem obowiązkowym profilu:
  - w legacy oddzielna lista `must-have` może filtrować oferty;
  - w structured profile JAVA_BACKEND może być przypisany przez rozpoznanie
    role/tytułu i kryterium. `ProfileApplicability` nie dodaje Javy jako
    obowiązku do wszystkich profili.
  - konkretne wymogi Javy w tekście są obowiązkowe tylko wtedy, gdy
    ekstraktor oznaczy je jako REQUIRED i zostanie podana wycena.
Potwierdzenie aktywnej konfiguracji i kryteriów wymaga odczytu produkcyjnego;
sama konfiguracja z testu syntetycznego nie jest dowodem stanu produkcji.

### 08B - pełny pipeline i rozróżnienie stanu

`IngestionMetrics` i `/api/admin/test/status` rozdzielają:

- brak odpowiedzi/prowadzenia: `provider errors`, `EMPTY_RESPONSES`,
  `FAILED_REQUESTS`, `COOLDOWN_SKIPS`;
- twardy filtr legacy: `mustHaveFiltered`;
- duplikat: `duplicates` i `UNCHANGED`;
- nowa/zmieniona rewizja: `created`/`changed`;
- oczekująca rewizja: lifecycle `PENDING` i `CLAIMED`;
- brak profilu: `NO_APPLICABLE_PROFILE`;
- niska ocena: pasma `TRACKING`/`ARCHIVED`, ale tylko po ocenie i wypełnieniu
  profilu;
- EXCLUDED: co najmniej jeden/primary profil spełnia rolę, ale eligibility
  wyklucza albo qualification potwierdza niezgodność;
- ocena zaakceptowana: `RECOMMENDATION`, przypisane bandy i assessment history;
- z kolejki do Discord: `NotificationReporting` pokazuje QUEUED, CLAIMED,
  SENDING, RETRY_WAIT, SENT, DEAD_LETTER i CANCELLED.

W obecnym interfejsie statusu nie ma jednoznacznego osobnego licznika "oferta
została zaakceptowana, ale nie dostarczona". Wynika to z porównania:
`RECOMMENDATION` + route/restrictions + outbox state + lifecycle
`NOT_SENT`. To potwierdzony brak widocznego rozróżnienia w jednym raporcie,
nie potwierdzenie, że wystąpiła utrata dostawy.

Niekompletne opisy są rozpoznawane częściowo: `OfferText.requirements()` ma
24 000 znaków, 180 linii i limit 800 znaków na linię. Gdy limit zostaje
przekroczony, dodaje `DESCRIPTION_LENGTH`, `LINE_COUNT` lub `LINE_LENGTH`.
Ekstraktor oznacza wymagania jako niejednoznaczne. Nie oznacza wszystkich
incomplete opisów jako NO_APPLICABLE_PROFILE; jeśli role jest rozpoznana z
tytułu, assessment może zostać REVIEW_REQUIRED zamiast NO_APPLICABLE_PROFILE.

### 10A - warunki scoringu

`NO_APPLICABLE_PROFILE` występuje dokładnie, gdy wszystkie aplikowalne profile
nie będą wybrane. Przyczyny:
- brak dopasowania rozpoznanej role do ról aktywnych profili;
- profil wyłączony;
- sprzeczna forma zatrudnienia (employment/freelance);
- brak kryterium fallback dla danego profilu;
- kryteria profilu nie trafiają do tytułu ani technologii;
- oferta ma role, których parser nie rozpoznaje.

`EXCLUDED` występuje po dopasowaniu profilu, jeśli:
- eligibility jest EXCLUDED;
- qualification potwierdza hard incompatibility;
- zakaz lokalizacji/seniority/kontraktu/salary/employer availability/ghost
  listing spełnia twarde wykluczenie.

`RECOMMENDATION` oznacza, że jest co najmniej jeden assessment główny, a jego
eligibility nie jest EXCLUDED. Nie oznacza to automatycznie ELIGIBLE: status
takiego głównego assessmentu może być REVIEW_REQUIRED.

HTML i encje są normalizowane przez `OfferText`: usuwane tagi, słowne `br/p/li`,
dekodowanie encji i zachowanie nagłówków; istnieje osobna obsługa podwójnie
escape'owanego HTML. Wczytanie całości jest ograniczone, więc zbyt długa lub
dziwnie sformatowana oferta może zostać częściowo odcięta i oznaczona
niepewnością zamiast traktowania jako pełna wiedza.

Technologie i synonimy są zdefiniowane w `MatchingVocabulary` (Java, Spring,
REST, SQL i wiele alternatyw). Technologie są mapowane do relacji
Spring/JPA/SQL/REST/Docker/JS itp. Dodatkowo wymagania z listy są rozpoznawane
po sekcjach REQUIRED/PREFERRED. Zgodność z CV rozróżnia commercial,
professional, practical i production evidence.

Doświadczenie jest liczone z faktów CV i czasu pracy, z tolerancją profilu
oraz możliwością równoważnego doświadczenia lub substytucji stopnia.
Nieznane/zbyt ogólne dane zostają UNKNOWN, a brak obowiązkowego dowodu może
dać MANDATORY_QUALIFICATION_UNRESOLVED i REVIEW_REQUIRED.

CV: klasyfikacja i rekomendacja używają zatwierdzonych rewizji CV i faktów
kandydata. Stare dokumenty mogą mieć wymagane ponowne skanowanie/klasyfikację.
Jakość klasyfikacji produkcyjnych dokumentów nie może zostać potwierdzona
bez odczytu `/api/profile/documents/application` i rewizji dokumentów.

## 3. Potwierdzone problemy

1. Nie ma jednego raportowego stanu "zaakceptowana, ale nie dostarczona".
   Dane są rozproszone między lifecycle, assessment, restriction i outbox.
2. Nie ma produkcyjnego, aktualnego odczytu aktywnej konfiguracji w tym
   repozytorium. W szczególności nie można potwierdzić bezpiecznym odczytem
   lokalnym, czy Java jest wymaganiem Javy, wymaganiem danego profilu czy
   tylko kryterium wyszukiwania.
3. Dane historyczne 82 oceny, 78 NO_APPLICABLE_PROFILE, 4 EXCLUDED i 0
   RECOMMENDATION nie są aktualnym stanem. Służą jako punkt odniesienia, a nie
   dowód obecnego błędu.
4. Istniejący corpus 22 ofert jest syntetyczny i ma osobny status
   `NO_REAL_OFFER_MEASUREMENT`. Nie może służyć jako końcowy pomiar recall,
   precision@5 ani jakości bez realnych ofert.
5. Publiczny raport nie zapewnia bieżącego wieku najstarszej PENDING rewizji,
   starzenia się kolejki ani osobnego podsumowania provider-source.

## 4. Hipotezy wymagające danych produkcyjnych

- 78 NO_APPLICABLE_PROFILE mogło wynikać z niekompletnego HTML/description,
  zbyt małych/wyciętych opisów, błędnego rozpoznania tytułu, konfliktu profilu
  lub historycznych warunków konfiguracji.
- Stosunek NO_APPLICABLE_PROFILE może wynikać z realnego braku profilu dla
  przesłanych ról albo z nadmiernej restrykcyjności profilu.
- Java mogła być przypadkowo wymagane w legacy lub structured przez aktywny
  rekord konfiguracji. Nie jest to potwierdzone w kodzie bez odczytu bazy.
- Jooble i Remotive mogły mieć wcześniejsze problemy; obecnego stanu nie można
  potwierdzić bez aktualnego `/provider-metrics` i `/ingestion-metrics`.
- Część no-profile może być spowodowana ofertami pochodzącymi z lokalizacji,
  typu kontraktu, freelancer/employee mismatch albo brakującymi opisami.
- Rekomendacje CV mogą być niespójne z klasyfikacją starych dokumentów;
  wymagany jest odczyt listy rewizji i ich klasyfikacji.

## 5. Diagnostyczne polecenia na QNAP

Poniższe polecenia są read-only. Nie uruchamiają ręcznie providerów, nie
wysyłają na Discord i nie zmieniają konfiguracji. Nie pokazują pełnych CV,
opisów ofert ani sekretów.

Polecenia zakładają zalogowanie przez SSH, katalog z `docker-compose.yml`
i `.env` oraz działający projekt Compose `workdone`. Nie zakładają publikacji
portu backendu na hosta ani obecności `curl` w obrazie backendu. Jeśli URL
TLS jest dostępny z zaufanej sieci, preferowany jest wariant z komendą
`profile_api` opisany niżej.

### Wariant bez publikacji portu

Najpierw ustaw nazwy lokalnie, bez wpisywania sekretów do historii:

```sh
cd /sciezka/do/katalogu/workdone
BACKEND_SERVICE=$(docker compose ps -q backend-workdone)
DATABASE_CONTAINER=$(docker compose ps -q postgres-workdone)
test -n "$BACKEND_SERVICE"
test -n "$DATABASE_CONTAINER"
```

Komenda używa nazwy usługi Compose i uzyskuje jej bieżący identyfikator
kontenera. Backend ma wewnętrzną sieć z portem 8080, ale Compose nie
publikuje go na hoście. Obraz wykonuje healthcheck przez `wget`, dlatego
następne polecenia używają tego samego programu wewnątrz kontenera.

```sh
docker exec "$BACKEND_SERVICE" sh -ec '
  set -eu
  wget -q -Y off --header "X-WorkDone-Owner-Token: $WORKDONE_OWNER_TOKEN" -O - \
    http://127.0.0.1:8080/api/admin/test/status
'
```

```sh
docker exec "$BACKEND_SERVICE" sh -ec '
  wget -q -Y off --header "X-WorkDone-Owner-Token: $WORKDONE_OWNER_TOKEN" -O - \
    http://127.0.0.1:8080/api/admin/test/ingestion-metrics
'
```

```sh
docker exec "$BACKEND_SERVICE" sh -ec '
  wget -q -Y off --header "X-WorkDone-Owner-Token: $WORKDONE_OWNER_TOKEN" -O - \
    http://127.0.0.1:8080/api/admin/test/provider-metrics
'
```

Można też odczytać aktywną konfigurację i profil bez wykonywania skanu:

```sh
docker exec "$BACKEND_SERVICE" sh -ec '
  for path in \
    /api/admin/config/active \
    /api/profile/status \
    /api/profile/active \
    /api/profile/documents/application
  do
    echo "== $path"
    wget -q -Y off --header "X-WorkDone-Owner-Token: $WORKDONE_OWNER_TOKEN" -O - \
      "http://127.0.0.1:8080$path"
  done
'
```

Nie wykonuj `docker inspect` na zmiennej środowiskowej jako sposobu odczytu
sekretów i nie umieszczaj tokenu w historii poleceń.

### Wariant HTTPS z zaufanego endpointu

Jeżeli ten host ma dostęp do zaufanego adresu przez `curl` i TLS:

```sh
WORKDONE_BASE_URL='https://adres-workdone'
read -rsp 'WorkDone owner token: ' WORKDONE_OWNER_TOKEN
printf '\n'
wd_api() {
  printf 'X-WorkDone-Owner-Token: %s\n' "$WORKDONE_OWNER_TOKEN" |
    curl --proto '=https' -fsS --header @- "$WORKDONE_BASE_URL$1"
}
wd_api /api/admin/test/status
wd_api /api/admin/test/ingestion-metrics
wd_api /api/admin/test/provider-metrics
wd_api /api/admin/config/active
wd_api /api/profile/status
wd_api /api/profile/active
wd_api /api/profile/documents/application
unset WORKDONE_OWNER_TOKEN
```

Endpoint `/api/admin/config/active` zwraca pełną aktywną konfigurację.
`/api/profile/active` zwraca aktywną wersję faktów kandydata. Nie przesyłaj
jej ani jej kompletnej treści poza zaufany kanał. `/api/profile/documents/application`
zawiera nazwy plików i klasyfikacje, ale nie treści CV.

### Baza read-only

Najpierw sprawdź nazwę usługi lub kontenera z Compose:

```sh
docker compose ps
DATABASE_CONTAINER=$(docker compose ps -q postgres-workdone)
test -n "$DATABASE_CONTAINER"
docker exec -i "$DATABASE_CONTAINER" psql -v ON_ERROR_STOP=1 \
  -v db_name="$DB_NAME" -U "$DB_USERNAME" -d "$DB_NAME" \
  -f /dev/stdin < infra/08B-pipeline-diagnostics.sql
```

`DB_USERNAME` i `DB_NAME` należy pobrać z wartościami z lokalnego `.env`,
bez wykonywania `export` i bez wypisywania sekretów. Jeśli zmienne środowiskowe
nie są dostępne w aktualnej powłoce, odczytaj nazwy z `.env` w procesie
dozwolonym przez operatora; nie używaj hasła w argumentach wiersza polecenia.

W kontenerze PostgreSQL uruchamia się również:

```sh
docker exec "$DATABASE_CONTAINER" psql -v ON_ERROR_STOP=1 \
  -U "$DB_USERNAME" -d "$DB_NAME" -c \
  "SELECT version, success FROM flyway_schema_history ORDER BY installed_rank;"
```

### Aktywne profile i kryteria

Z odpowiednim tokenem wykonaj tylko odczyty:

```sh
wd_api /api/admin/config/status
wd_api /api/admin/config/active
wd_api /api/admin/config/profiles
wd_api /api/profile/status
wd_api /api/profile/active
wd_api /api/profile/documents/application
```

`/api/admin/config/active` identyfikuje aktywną rewizję konfiguracji i jej
aktywną wersję profili. `/api/admin/config/revisions/{revision}` pokazuje
zapisane powiązania rewizji; `/api/admin/config/revisions/{revision}/profiles/{key}`
pokazuje profil po zastosowaniu globalnych ustawień. Wartość `{revision}` i
`{key}` należy odczytać z `/active`, a nie zgadywać.

Przypisanie kryteriów do konkretnego providera nie ma osobnego widoku
administracyjnego. Można je odtworzyć z `/api/admin/test/ingestion-metrics`,
który zwraca zaplanowane, zduplikowane i pominięte zapytania oraz
`attemptedProfiles`, oraz z `provider_poll_window.search_attempts`. To dane
faktycznej rotacji, nie pełne kopie wysłanych treści zapytań.

Dokładny odczyt listy aktywnych profili i ich preferencji można uzyskać przez:

```sh
CONFIG_ACTIVE_JSON=$(mktemp)
wd_api /api/admin/config/active > "$CONFIG_ACTIVE_JSON"
jq '{revision: .revision, activationVersion: .activationVersion,
     mode: .revision.configuration.settings.matchingMode,
     profiles: .revision.configuration.profiles}' "$CONFIG_ACTIVE_JSON"
rm -f "$CONFIG_ACTIVE_JSON"
```

Nie wykonuj skanu ani automatycznej klasyfikacji CV. `/api/profile/documents/application`
pokazuje typ wykryty, stan klasyfikacji i rewizję bez zwracania treści dokumentu.
Jeżeli ten endpoint nie pokazuje klasyfikacji, nie można potwierdzić CV przez
samą nazwę pliku i trzeba pozostawić wynik jako nieweryfikowany.

## 6. Wspólny pomiar jakości

08B i 10A używają jednego korpusu i tych samych rewizji. Nie budować osobnych
rejestrów i paneli.

- Cel początkowy: 80-120 realnych ofert.
- W zbiorze walidacyjnym minimum 20 niezależnych pozytywnych etykiet
  `ELIGIBLE + RELEVANT`.
- Polski i angielski, odpowiednie i nieodpowiednie, twarde negatywy,
  niepełny opis, seniority, zdalność i kontrakt.
- Pierwsza połowa: zbiór kalibracyjny. Druga połowa: zamrożony zbiór
  walidacyjny. Deduplikacja między zbiorami odbywa się według tożsamości
  oferty i obejmuje rewizje oraz duplikaty między providerami.
- Zbiór kalibracyjny i walidacyjny należy zamrażać osobno. Oferta może
  pojawić się w obu zbiorach tylko jako odrębna rewizja lub duplikat po
  deduplikacji; wszystkie rewizje tej samej logicznej oferty powinny mieć
  identyczną końcową etykietę.
- `ELIGIBLE/INELIGIBLE/REVIEW` i `RELEVANT/IRRELEVANT/REVIEW` są
  niezależnymi etykietami. `REVIEW` nie jest automatyczną pozytywną ani
  negatywną odpowiedzią.
- Do pozycji rankingowej lub miary recall używać tylko zatwierdzonych etykiet
  `ELIGIBLE/INELIGIBLE` i `RELEVANT/IRRELEVANT`. Ofery `REVIEW` pozostają
  osobnym slice'em i nie zmniejszają mianownika pozytywnego zestawu bez
  decyzji użytkownika.
- Walidacja nie może być uznana za wystarczającą, jeśli zbiór walidacyjny ma
  mniej niż 20 pozytywnych `ELIGIBLE + RELEVANT`, mniej niż 80 całkowitych
  ofert albo mniej pozytywnych przypadków, niż wymaga stabilna analiza błędów.
- Etykiety ostateczne zatwierdza użytkownik. Prosty sposób bez panelu:
  `infra/evaluation/export.sql` eksportuje rekordy i tekst; import JSON do
  offline ewaluatora; ręczne oznaczenia w lokalnym prywatnym pliku poza Git.
- Porównanie LEGACY i STRUCTURED_V1 odbywa się przez `/preview` na tej samej
  rewizji i tej samej konfiguracji/candidate version. Historia ocen nie jest
  nadpisywana. `evaluate/save` nie może być użyte do odtworzenia produkcyjnej
  oceny bez osobnej decyzji i audytu.

Wymiary wynikowe:
- uzysk nowych unikalnych ofert = unikalne nowe aktywne oferty / odpowiedzi
  providerów w tym samym oknie;
- recall pozyskiwania = realne trafne oferty znalezione przez WorkDone /
  realne trafne oferty z niezależnego zbioru operatora;
- recall selekcji = trafne oferty zachowane po filtrowaniu i wyborze profilu /
  wszystkie zatwierdzone trafne oferty WorkDone;
- recall dopasowania = trafne oferty uzyskujące ocenę pozwalającą na ranking /
  wszystkie trafne oferty przechodzące selekcję;
- end-to-end recall = trafne oferty dostarczone lub pokazane użytkownikowi /
  wszystkie trafne oferty z niezależnego zbioru;
- precision@5 = trafne i eligible pozycje w top 5 /
  rozstrzygnięte pozycje top 5;
- błędnie odrzucone = oferty zatwierdzone jako ELIGIBLE + RELEVANT,
  ale odrzucone przez filtr, brak profilu lub twarde wykluczenie;
- naruszenie obowiązkowych warunków = rekomendowane oferty
  RECOMMENDATION/INSTANT/DIGEST z niespełnionym twardym
  obowiązkowym wymaganiem.

Mianownikiem recall pozyskiwania nie są oferty znalezione wyłącznie przez
WorkDone. Niezależny zbiór musi być zebrany osobno i dopiero deduplikowany.
Nie publikować precision@5, recall ani end-to-end metryk jako zatwierdzonych,
gdy zbiór nie spełnia minimum walidacyjnego lub pozytywne przypadki są
nierozstrzygnięte.

## 7. Kolejny konkretny implementacyjny zakres

Najpierw dodać jeden raport 08B na bazie istniejących danych:
`NO_APPLICABLE_PROFILE`, `EXCLUDED`, `REVIEW_REQUIRED`, `PENDING`, `FAILED`,
age oldest pending, outbox states i provider counters. Bez zmian scoringu.
Zakres ma dać jednoznaczne rozróżnienie przypadków i wykazać realne blokery.
Po tym 09B uzupełnia brakujące opisy, a dopiero 10A zbiera i zatwierdza
realny korpus.
