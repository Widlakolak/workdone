# Roadmapa - skuteczność wyszukiwania pracy

Cel: WorkDone ma regularnie dostarczać aktualne, możliwe do wykorzystania
oferty, które warto otworzyć i na które można aplikować. Liczba pobranych
rekordów, liczba modeli AI i szybkość indeksu nie są same w sobie sukcesem.
Najpierw mierzę użyteczność, potem poprawiam konkretny etap pipeline.

## WorkDone 1.0.2 - plan poprawek importu Gmail

Najpierw poprawiam import aktualnych alertów i odczyt danych z wiadomości.
Przed zmianą limitu wysyłki chcę wiedzieć, ile ofert pasujących do profili
traci ważność w kolejce.

### Diagnostyka z 23.12.2026

Porównałem 88 wiadomości z 21-23 grudnia z wynikami importu dla używanych
wersji parserów. Brak wpisu oznacza, że w chwili odczytu nie było wyniku
dla danego klucza wiadomości i wersji parsera.

| Źródło | Wiadomości | PARSED | NO_LEADS | Brak wpisu | Zapisane bez daty odbioru |
|---|---:|---:|---:|---:|---:|
| No Fluff Jobs | 23 | 0 | 23 | 0 | 23 |
| Indeed | 22 | 0 | 0 | 22 | 0 |
| LinkedIn | 28 | 25 | 2 | 1 | 17 |
| JustJoinIT | 15 | 15 | 0 | 0 | 7 |
| Razem | 88 | 40 | 25 | 23 | 47 |

Braki daty dotyczą wpisów już policzonych w PARSED lub NO_LEADS.
Dla starszych wpisów bez `received_at` nie da się potwierdzić świeżości
na podstawie czasu importu. Samo znalezienie leada w bazie nie potwierdza
obserwacji w konkretnej wiadomości.

O 20:56 CET wszystkie 10 rezerwacji z ostatnich 24 godzin było zajętych.
Z 67 leadów spełniających wstępne warunki 48 godzin i braku konfliktu
57 nie miało rezerwacji, w tym 13 z Javą w tytule. To wynik przed doborem
profilu i sprawdzeniem pełnej oferty. Nie wiadomo, ile wysyłek zatrzymał
sam limit.

### Kolejność prac i odbiór

1. **P0 - No Fluff Jobs.** W żadnej z 23 wiadomości nie było
   `h1.posting-content__title` wymaganego przez v2. W HTML znalazłem
   344 linki do 127 różnych adresów ofert po usunięciu parametrów.
   15 adresów miało Javę w tytule. Część prowadziła do znanych już ofert.
   W v3 obsłużyć tytuł w `a[href]` i metadane w sąsiednim `.jo-dt`
   z `.jo-location`. Na zanonimizowanych przykładach sprawdzić stary
   i nowy format, walidację URL i jeden lead dla tytułu oraz linku
   Aplikuj. Ponowić w ograniczonym zakresie aktualne NO_LEADS z v2.
   Zachować historię, deduplikację i rzeczywistą datę odbioru.
2. **P0 - świeże wiadomości przy zaległościach.** Brakowało wszystkich
   18 alertów z `jobalert.indeed.com`. Import przetwarzał wtedy wiadomości
   z sierpnia. Sprawdzić zapytanie i wznowienie kursora. Przetestować
   nadejście nowego alertu podczas skanowania archiwum. Nowy alert ma
   trafić do importu przed końcem skanu, a zaległości mają nadal maleć.
   Zachować limity żądań, obsługę 429 i postęp po restarcie.
3. **P0 - LinkedIn.** Wszystkim 45 aktualnym leadom brakowało firmy
   i lokalizacji. W sprawdzonych wiadomościach oba pola były dostępne.
   Odczytać je z właściwej karty, również przy kilku ofertach w mailu.
   Pokazać je na Discordzie. Sam zapis remote nie potwierdza możliwości
   pracy z Polski. Brak danych nie powinien wykluczać oferty.
4. **P1 - drugi format Indeed.** Pozostałe 4 wiadomości przyszły
   z `donotreply@match.indeed.com`. Obecny parser przyjmuje
   `donotreply@jobalert.indeed.com`. Sprawdzić format, nadawcę
   i adresy ofert przed dodaniem obsługi. Przetestować powtórzenie
   tej samej oferty w obu formatach.
5. **P1 - wybór leadów do wysyłki.** Zmierzyć według źródła i priorytetu
   liczbę zakwalifikowanych leadów, czas do wysyłki i wygaśnięcia po 48 h
   bez rezerwacji. Porównać obecne 10 rezerwacji na 24 h z wariantem
   15 dla MAIN i 5 dla pozostałych, maksymalnie 5 na przebieg.
   Rozważyć podgląd niewysłanych leadów na Discordzie. Limity bez zmian
   do czasu porównania.
6. **P1 - Jooble Gmail (C05A).** W próbce poza etykietą WorkDone było
   12 alertów Jooble. Przed aktywacją sprawdzić etykietę i odczyt kart
   `/away/` na aktualnej wiadomości. Zachować rozdzielenie od Jooble API.
7. **P2 - kolejne źródła.** Po poprawkach aktywnych źródeł sprawdzić
   Pracuj.pl (7 wiadomości) i TheProtocol (8). Porównać unikalne oferty
   po deduplikacji. Bulldogjob (2), RocketJobs (2) i TalentGlade (1)
   zostawić do oceny po tym porównaniu.

## WorkDone 1.0.1

Wdrożone na QNAP 23.12.2026 po #106, schemat pozostał na V33.
Po restarcie w outboxie zachowały się 4 wiadomości DIGEST i 10 powiadomień
Gmail ze stanem SENT. Trafność nowych przypisań profili sprawdzę przy
kolejnych wysyłkach.

W podglądzie i powiadomieniach Gmail tytuł Java Developer trafia do JAVA_BACKEND,
a Java Full Stack Developer do FULL_STACK. Profil FREELANCE_DEVELOPER wymaga
w tytule informacji o freelance lub pracy projektowej. Samo B2B lub Contract nie wystarcza.

## WorkDone 1.0

Po #104 zakres 1.0 obejmuje jeden wspólny PR. Poniższe ustalenia
zastępują wcześniejszą kolejność pakietów. Zachowuję historię audytów.

### Implementacja sprawdzona lokalnie

- C22 i C23 - zapis wyboru CV z 11C.1 przy rezerwacji, INSTANT i DIGEST,
  decyzje powiązane z rewizją oraz czasem kliknięcia. Brak dokumentu
  lub błąd doboru nie wstrzymuje dostawy.
- C12-Lite - osobne leady z aktywnych źródeł Gmail, bez pełnego opisu,
  scoringu i CV. Ręczne przekazanie NFJ pozostaje dostępne.
- C20 - podgląd zaległości i jawny zapis oceny jednej aktualnej rewizji.
  Ocena nie zmienia stanu dostawy. Nie ma zbiorczego requeue.
- C06-C10 - regresje offline bez zmian wag, progów i preferencji.
  W syntetycznej próbce 22 przypadków STRUCTURED_V1 ma 0 błędnych
  twardych wykluczeń na 15 sprawdzonych. Do pierwszej piątki nie weszło
  7 z 11 trafnych ofert, w tym 3 przez limit raportu. To nie jest odbiór C21.

### Odbiór produkcyjny 1.0

- [x] 23.12.2026 po #105 wdrożono na QNAP migracje V29-V33.
  Przed aktualizacją sprawdzono odtworzenie kopii V28 w osobnej bazie.
- [x] Na Discord dotarły 4 wiadomości DIGEST z 7 ofertami. Dla każdej
  oferty zapisano wybór CV. Dotarło też 6 powiadomień Gmail z LinkedIn
  i 4 z JustJoinIT. Odbiór INSTANT, ponowień i decyzji pozostaje otwarty.
- [ ] Kolejne automatyczne cykle pobierają aktualne oferty z dostępnych,
  dozwolonych źródeł. W 08B widać nowe oferty, rewizje, duplikaty,
  pominięcia i błędy. Ponowny import tej samej oferty nie tworzy drugiej
  pozycji ani ponownej wysyłki.
- [ ] Import alertów Gmail wznawia pracę od zapisanego kursora.
  Przyrosty statystyk V30 zgadzają się z logami importu (GM-04/05).
  Lead pasujący do kilku profili występuje raz, z zachowaniem sygnałów
  dla każdego profilu. Na Discordzie widać źródło, tytuł, link do
  sprawdzenia i oznaczenie niepełnych danych. Lead nie trafia do
  rankingu pełnych ofert i nie dostaje rekomendacji CV.
- [ ] Podgląd C20 nie zmienia danych. Ponowna ocena zachowuje decyzje
  użytkownika i nie odblokowuje powiadomień.
- [ ] Numer i opis CV na Discordzie zgadzają się z rewizją dokumentu
  zapisaną w outboxie. Sprawdzono też dostawę bez dostępnego CV.
- [ ] Potwierdzono dostawę INSTANT i DIGEST na Discordzie oraz stan
  outbox po dostawie i ponowieniu po błędzie. Odrzuć i Aplikowano
  zapisują decyzję dla aktualnej rewizji. Stary przycisk nie zmienia
  nowszej rewizji. Po restarcie można odczytać decyzję, czas jej
  podjęcia i powiązanie z ofertą oraz rewizją na potrzeby 11B.
- [ ] Na QNAP kolejne cykle i wznowienie po restarcie mieszczą się
  w budżetach z 15F.9-11. Import i outbox nie gubią postępu,
  a zaległości po przerwie maleją. Odbiór obejmuje rzeczywiste
  pobranie, dopasowanie, dostawę i zapis decyzji.

### Po 1.0

- C21 pozostaje otwarte. Pełna kalibracja rankingu wymaga rzeczywistych ofert,
  niezależnych etykiet i porównania z wynikiem bazowym, także dla pominięć.
- Zablokowane kontrakty, rozszerzenia dostawców i nowe źródła wracają
  po potwierdzeniu zasad dostępu i jakości danych.
- Dodatkowe AI, ML, embeddingi, frontend i kolejne serwisy infrastrukturalne
  pozostają poza zakresem 1.0.

W 11B rozszerzyć zapisane decyzje o powody podane przez użytkownika.
Prowadzić historię rekrutacji i mierzyć skuteczność aplikacji oraz poszczególnych CV.
Rozróżniać CV polecone i faktycznie wysłane. Informację zwrotną
wykorzystać do personalizacji rankingu.

C12-C16 pozostają otwarte poza zakresem 1.0. Automatyczne pozyskiwanie
pełnych opisów wymaga potwierdzenia dozwolonego dostępu dla danego
źródła. Zachować kontrakt C12, pilotaż NFJ w C13 i zależności adapterów
C14-C16. C12-Lite nie realizuje kontraktu C12.

## 07C.3-07C.4 - domknięcie infrastruktury

- 07C.3 odebrano warunkowo 16.12.2026 po 46 h i próbie odtworzenia PG17.
  Brak ofert INSTANT pozostawia dostawę Discord bez weryfikacji.
  [Wyniki i ograniczenia](pg17/07C3-results.md).
- 07C.4 - [odbiór na QNAP](pg17/07C3-results.md#odbiór-07c4-na-qnap)
  zakończony 16.12.2026 (PASS). Potwierdzono odczyt `PG_VERSION` przez
  kontener bez zmiany praw PGDATA. Zachowano lokalne kopie. Konfiguracja
  CI przewiduje domyślnie PG17 i opcjonalną regresję PG15.
- Nie przenosić teraz katalogów PGDATA, nie dodawać osobnego monitoringu,
  orkiestratora ani infrastruktury kopii poza QNAP. Ta ostatnia nie jest
  wymaganiem właściciela; lokalne kopie nie chronią przed utratą całego NAS.
  Nie usuwać starego klastra i kopii migracyjnych w ramach tego etapu.

## 08 - rzeczywisty zasięg ofert i stan bazowy

### Kolejność prac (plan historyczny sprzed 1.0)

1. **08A/08B + wstępna diagnostyka 10A** - konfiguracja aktywna,
   dokończyć odbiór automatycznego cyklu i pomiar rzeczywistych ofert.
2. **08A.R1** - rotacja 50/50 po pomiarze Jooble z 19 grudnia.
3. **10B.R** - naprawa ekstrakcji wymagań PL/EN.
4. **09B** - Gmail -> uzupełnienie opisu -> scoring -> Discord. Projekt
   i niezależne przygotowanie pozyskania treści można prowadzić równolegle;
   odbiór scoringu wymaga 10B.R.
5. **10A/10C** - niezależny pomiar i odbiór jakości produkcyjnej.
6. **11C.2** - rekomendacja istniejącego CV na Discordzie.
7. **09A/09C** - rozszerzenie źródeł po wykazaniu braków w 08B.

Generowanie listów motywacyjnych, historia aplikowania, dzienne zestawienia,
ML, reranking, HNSW, agenci AI i frontend pozostają odłożone. Nie oznacza się
nadrzędnego priorytetu jako ukończonego bez danych produkcyjnych i odbioru.

### 08A - profil, preferencje i zapytania

Przejrzeć zatwierdzony profil kandydata, aktywną konfigurację oraz zapytania
faktycznie wysyłane do dostawców. Nie przebudowywać zatwierdzonego profilu
bez konkretnej potrzeby; nie dopisywać doświadczenia, którego nie ma
w dowodach. Uzgodnić prywatnie warunki twarde, preferencje i tryb awaryjny,
w tym zakres geograficzny, pracę zdalną/hybrydową, wynagrodzenie, umowę,
dostępność, język i poziom stanowiska. Kwoty i szczegóły CV pozostają
w konfiguracji prywatnej, nie w repozytorium.

Pierwsza kolejność obszarów do potwierdzenia: Java/backend i full stack
z przewagą backendu; integracje, API i automatyzacja (także AI); QA,
wsparcie techniczne lub role pokrewne; osobno wykonalne zlecenia freelance.
Nie wymagać Javy w każdym profilu. Sprawdzić zapytania po polsku i angielsku,
synonimy tytułów, pracę dla kandydatów z Polski oraz czy limity zapytań
nie eliminują całych obszarów. Wyłączyć zbędne zapytania dopiero na podstawie
pomiaru. Nie zmieniać na ślepo progów produkcyjnych.

#### Ustalenia konfiguracji z 19 grudnia 2026

Profil kandydata v2 (aktywacja 2, szkic 6) zatwierdzony na QNAP.
Konfiguracja v4 (aktywacja 5) aktywna na QNAP po odbiorze ustawień.
Odbiór techniczny zaliczony, odbiór jakości i harmonogramu pozostaje otwarty.
[Wyniki produkcyjne](DEPLOYMENT.md#odbiór-konfiguracji-v4-19-grudnia-2026).

- MAIN: Java Backend i Full Stack. Dodatkowe: Integration & Automation,
  Technical Support / Implementation, QA / Testing, Data Analyst,
  AI Training & Evaluation, Freelance Developer oraz przyszły DevOps / Cloud.
  Other Income pozostaje wyłączony. Sześć dodatkowych profili ma priorytet MEDIUM. Osiem profili aktywowano
  jednocześnie; DevOps / Cloud pozostaje w planie.
- Rewizja konfiguracji v4 zawiera alternatywne frazy PL/EN per profil,
  preferowane kompetencje na podstawie zatwierdzonych CV, osobno faktyczne
  wymagania obowiązkowe. Nie wymagać wszystkich technologii z CV.
  Sprawdzić semantykę zapytań każdego providera, nie zakładać operatora OR.
- Preferencje uzgodniono prywatnie. Oferty bez wynagrodzenia pozostają
  dopuszczalne; minimum dla freelance nie zostało ustalone. Zmiany wymagają
  zatwierdzenia przed aktywacją.
- Zweryfikować wpływ LEGACY mustHaveKeywords na fallback; nie usuwać
  globalnych reguł bez testu regresji. Porównanie v3 i v4 potwierdziło
  brak zmian ustawień poza globalnymi preferencjami i wybranymi rewizjami.
- Po dodaniu lub zmianie CV proponować aktualizację faktów i kryteriów
  do zatwierdzenia, bez automatycznej zmiany aktywnej konfiguracji.

Osobno sprawdzić routing ofert bez wynagrodzenia: obecny filtr może zwrócić
`ELIGIBLE` przy braku kwoty. Zachować dopuszczalność ofert, a ewentualne
oznaczenie do weryfikacji uzgodnić i przetestować w 10B.

#### 08A.R1 - naprawa rotacji i budżetu zapytań

C04: SearchPlanner rozdziela konteksty obsługiwane przez providera
przed limitem 64, a następnie przeplata unikalne zapytania obu pul.
Pierwszy kontekst wspólnego klucza wskazuje pulę rozliczaną za próbę.
Wpis `@lastPool` w `provider_poll_window.search_attempts` zapisuje ją
razem z pokrytymi kontekstami. Kolejny cykl zaczyna druga pula.
Bez historii pierwszy jest MAIN i nie ma gwarancji wyrównania między
cyklami. Kolejność stron i frazy Jooble pozostają w C05.

W raporcie `/api/admin/test/ingestion-metrics` w `total.counts` providera
plan po deduplikacji pokazują `PLANNED_SEARCHES_MAIN` i `PLANNED_SEARCHES_OTHER`,
a wykonanie `ATTEMPTED_SEARCHES_MAIN` i `ATTEMPTED_SEARCHES_OTHER`.
Wspólny klucz liczy się raz, nawet gdy `attemptedProfiles` pokazuje
pokrycie kilku profili. Kolejne strony nie zwiększają liczby prób.

Dodatkowy test po 15E.3: limit 64 kontekstów przed rotacją nie może
wycinać całych profili według klucza. Zachować reprezentację obu grup
przed limitem i przed paginacją, bez zwiększania budżetu.

Uzgodniono podział 50/50 budżetu wyszukiwania między aktywne profile MAIN
i pozostałe aktywne profile. Obecny SearchPlanner sortuje według ostatniej
próby, a priorytet jest dopiero kolejnym kryterium. Nie gwarantuje to
podziału budżetu. Rozszerzyć istniejącą rotację ważoną bez nowych usług
i bez zwiększania limitów providerów.

Pomiar ręczny 19.12.2026: Jooble wykonał 4 logiczne wyszukiwania i 4
żądania HTTP, wszystkie udane, bez ofert. MAIN 1/4 (Full Stack), MEDIUM
3/4 (Technical Support, QA, Data Analyst), Java Backend 0/4. Raport zawiera
48 pominięć i 4 deduplikacje zapytań. To wynik jednego cyklu, nie dowód
trwałego zagłodzenia ani przyczyny zerowej liczby ofert.

- Rozliczać osobno konteksty, logiczne zapytania i rzeczywiste żądania HTTP,
  w tym paginację Jooble. Podział dotyczy limitowanych wyszukiwań, nie RSS.
- Zachować rotację profili, rynków i wariantów, deduplikację, cooldown
  oraz historię prób. Obsłużyć nieparzyste limity, restart i brak jednej
  grupy bez zagłodzenia pozostałych profili.
- Zweryfikować długookresowy udział obu grup i regresję LEGACY oraz
  STRUCTURED_V1 na testach bez produkcyjnych wywołań providerów.
- Przyjąć logiczne wyszukiwania jako jednostkę podziału 50/50; osobno
  kontrolować HTTP i paginację. Jooble ma limit 4 grup planera, 6 żądań
  HTTP, 3 stron na wyszukiwanie i 200 wyników na cykl. Paginacja nie może
  zużyć całego budżetu przed pierwszą próbą drugiej grupy.
- Proponowany algorytm: najpierw podział miejsc między grupy MAIN i
  pozostałe, następnie istniejąca kolejność najstarszych prób wewnątrz
  grupy. Przy 4 miejscach i dostępnych obu grupach po 2 miejsca.
  Nieparzyste limity wyrównywać w kolejnych cyklach na podstawie trwałej
  historii; wolne miejsca przekazywać drugiej grupie. Uwzględnić
  deduplikację i zapytania współdzielone, nie liczyć ich podwójnie.
- Testy: 2 MAIN + 6 MEDIUM, wielocyklowa rotacja, limit 1 i 3, restart,
  brak jednej grupy, wspólny requestKey, cooldown, błąd zapisu historii,
  paginacja i limit wyników. Zachować zachowanie RSS i LEGACY.
- Osobno zbadać zerowe wyniki Jooble: obecnie frazy są łączone przecinkiem,
  bez gwarancji OR. Porównać pojedyncze frazy z listą na kontrolowanej
  próbie, bez zwiększania limitów i bez logowania klucza API.
- Nie zmieniać scoringu ani progów w ramach tej naprawy. Wszystkie osiem
  profili pozostaje aktywnych; obserwować kolejne cykle.

Osobny punkt naprawczy po 08A.R1: obsługa DevOps / Cloud. Obecny enum
SearchProfile.Key nie zawiera tej roli. Sprawdzić rozpoznawanie stanowisk,
klasyfikację CV, ograniczenia schematu i testy przed dodaniem profilu.
Nie zastępować tej roli przypadkowym istniejącym kluczem.

### 08B - pomiar od pobrania do rekomendacji

Wykorzystać istniejące raporty `/api/admin/test/status`,
`/api/admin/test/ingestion-metrics`, zapisane rewizje, oceny i decyzje.
Sprawdzić obecnie aktywnych Jooble, Jobicy, Remotive i We Work Remotely
w rzeczywistych cyklach. Dla źródła zliczać poprawne odpowiedzi, nowe
unikalne oferty, aktualne oferty warte aplikacji, duplikaty, wiek ogłoszeń
i błędy. Rozdzielić brak pobrania, odrzucenie twardą regułą, brak profilu,
niską ocenę, limit kolejki i blokadę wysyłki. Zmierzyć wiek najstarszej
oczekującej rewizji: limit 32 pozycji na cykl może wymagać korekty, ale
tylko jeśli zalegają świeże, użyteczne oferty i pozwalają na to zasoby QNAP.

Przez pierwszy tydzień prowadzić mały prywatny rejestr ręcznie znalezionych
ofert i decyzji. Obejmuje zarówno oferty trafne, jak i nieprzydatne,
w tym odrzucone przez system. Porównać, czy system je pobrał, poprawnie
rozpoznał i pokazał. Nie traktować braku ofert jako dowodu jakości filtra.
Odbiór 08: ustalone preferencje, raport bazowy i konkretne przyczyny
pominięć, wskazana kolejność integracji. Nie wymaga nowego panelu webowego.

W cyklu z 18 grudnia o 10:00 Europe/Warsaw Jooble zwrócił zero ofert z dwóch
poprawnych zapytań, a Remotive pominął zapytanie z powodu `RATE_LIMIT_COOLDOWN`.
Oba źródła wymagają dalszej diagnostyki.
[Wyniki dostawców w odbiorze PR #73](DEPLOYMENT.md#odzyskanie-ofert-18-grudnia-2026).

#### Pomiar produkcyjny z 19 grudnia 2026

184 automatyczne oceny konfiguracji 3 i profilu kandydata 1:
176 NO_APPLICABLE_PROFILE, 7 EXCLUDED, 1 RECOMMENDATION.
Jobicy odpowiada za 182 oceny; Remotive za jedną, jedna bez providera.
Brak oczekujących i nieudanych zadań w badanym stanie, outbox pusty.
W cyklu o 12:00 czasu polskiego 105 zwróconych ofert było duplikatami,
Jooble zwrócił zero z dwóch poprawnych zapytań.
Sprawdzić jedyną rekomendację, routing i blokady dostawy. Nie utożsamiać
rekomendacji z powiadomieniem. Powtórzyć pomiar dla nowych rewizji,
oddzielając historię od bieżącego stanu. Wspólny rejestr 08B/10A ma
rozdzielać kalibrację i niezależną walidację według tożsamości oferty.

## 09 - więcej wartościowych źródeł

- **09A - odbiór już istniejących integracji.** Najpierw SOLID.Jobs,
  następnie wybrane tablice Greenhouse/Lever/Ashby rzeczywistych pracodawców
  pasujących do profili; Freelancehunt po potwierdzeniu dostępu, warunków
  i kosztów. Remote OK tylko jeśli daje nowe użyteczne wyniki.
  [Stan kontraktów i próby](PROVIDERS.md). Włączać pojedynczo, z limitami
  i deduplikacją; nie aktywować wszystkich na raz.
- **09B - natywne alerty e-mail.** Sprawdzić dostępność alertów Just Join IT,
  No Fluff Jobs, Pracuj.pl, The Protocol, Bulldogjob, RocketJobs i alertów
  projektowych Useme/PeoplePerHour. To lista kandydatów, nie potwierdzenie
  aktualnych możliwości każdego serwisu. Wybrać najpierw 1-2 źródła,
  które uzupełniają luki z 08. Użyć oficjalnego API lub zatwierdzonych
  alertów, zgodnie z warunkami dostępu, bez obchodzenia blokad.
  Przepływ: dedykowana skrzynka/etykieta → rozpoznanie wiadomości i ofert
  → normalizacja linku i metadanych → istniejący pipeline WorkDone.
  Powtórzenie maila nie tworzy duplikatów. Niepełna treść to jawny stan
  do uzupełnienia/przeglądu, nie zmyślone wymagania. W razie braku API
  zachować ręczny import. Nowy kanał zaufanego ingestu dostawcy nie może
  omijać zasad ręcznego importu i uprawnień powiadomień.
  n8n jest opcjonalnym adapterem, jeśli upraszcza odczyt/obsługę poczty
  i jego koszt zasobów jest akceptowalny. Nie przenosić scoringu ani
  stanu biznesowego do workflow i nie uruchamiać n8n jako osobnego celu.
  09B.9 dodaje trwałą deduplikację wiadomości Gmail i niepełnych leadów Indeed.
  [Zakres i kontrakt zapisu](EMAIL-INGESTION.md#trwała-deduplikacja-09b9).
  09B.21 zamknięty. Odebrano 162 leady z 61 wiadomości dla 8 profili.
  09B.22 odebrany produkcyjnie na QNAP dla Indeed, LinkedIn,
  No Fluff Jobs i Just Join IT. W historycznej migawce odbioru zapisano 471 leadów
  `UNVERIFIED_INCOMPLETE`.
  [Wyniki odbioru i ograniczenia](EMAIL-INGESTION.md#końcowy-odbiór-produkcyjny-czterech-źródeł-09b22).
  Zakres obejmuje pobranie alertów, zapis leadów i wznowienie. Automatyczne
  uzupełnianie opisów, ocena oraz dostawa Gmail → Discord pozostają otwarte.
  Kolejny etap: uzupełnianie treści z zatwierdzonych źródeł i istniejących
  integracji pracodawców przed oceną ofert.
- **09C - rozszerzenie według wyników.** Kolejne źródło dopiero po
  wykazaniu braku pokrycia. Odbiór każdego: realne poprawne odpowiedzi,
  test powtórnego pobrania, świeżość, brak istotnych regresji zasobów
  oraz nowe użyteczne oferty względem działających źródeł. Jeżeli
  próbka jest zbyt mała, nie ogłaszać sukcesu jakościowego.

### 09B - dalsze wykorzystanie zapisanych leadów

Migawka po kolejnym imporcie 19 grudnia: 763 niepełne leady,
188 z Java w tytule, 136 z Java bez jawnego seniority senior+.
To sygnały tytułowe, nie potwierdzone aktualne oferty. Wykorzystać
LeadProfilePreview i NfjLeadHandoff; pozyskanie treści można projektować
niezależnie od 10B.R, odbiór scoringu po naprawie ekstrakcji.
W 1.0 selekcję bez pobierania treści obejmuje C12-Lite.
Handoff wymaga pełnego opisu i jest idempotentny;
zmiana treści po handoff wymaga osobnego kontraktu. Nie obchodzić
ograniczeń dostępu do źródeł.


Wcześniejszy pomiar 19 grudnia: 740 leadów UNVERIFIED_INCOMPLETE (Indeed 208,
Just Join IT 66, LinkedIn 259, No Fluff Jobs 207). Frazy w tytułach
wskazują 218 leadów Java/backend/full stack i 152 dla dodatkowych
profili; grupy mogą się pokrywać, nie są to unikalne zweryfikowane oferty.
Próbka 24 tytułów zawiera stanowiska Junior Java i Associate Fullstack,
także w Łodzi. Priorytet przed dodawaniem kolejnych źródeł.

- Wstępnie porządkować kolejkę uzupełniania według aktywnych profili,
  świeżości i dostępnych metadanych, bez twardego odrzucania po tytule.
- Weryfikować aktualność, link, firmę, lokalizację i pełny opis przez
  dozwolone źródła; brak dostępu pozostawić jawny, z ręcznym importem.
- Sprawdzić potencjalne duplikaty w jednym portalu i między portalami
  (np. Link Group i GFT), wykorzystując istniejące tożsamości i rewizje.
- Uzupełniać małymi partiami z limitami, cooldown, wznowieniem i kontrolą
  zasobów QNAP. Nie pobierać masowo wszystkich historycznych leadów.
- Odebrać pełny przepływ Gmail -> weryfikacja -> istniejący scoring ->
  routing -> prywatny Discord, bez podwójnych powiadomień.
  Zmierzyć liczbę świeżych unikalnych ofert i faktycznych dostaw.

## 10 - trafność dopasowania

### 10A - porównanie LEGACY i STRUCTURED_V1 na rzeczywistych ofertach

W [odbiorze PR #73](DEPLOYMENT.md#odbiór-produkcyjny-pr-73) potwierdzono
działanie automatycznego zapisu ocen w produkcyjnym cyklu `STRUCTURED_V1`.
Wcześniejszy [odbiór jakości 05D](MATCHING-QUALITY.md) pozostaje punktem
odniesienia do walidacji. Próby HOLDOUT/Independent
nie zawierały ELIGIBLE + RELEVANT, a Top 5 HOLDOUT v2 zawierało trzy
INELIGIBLE przy wymaganym zerze. Nie resetować tych wyników.

Zebrać nową etykietowaną próbę z 08-09 (cel początkowy: 80-120 realnych
ofert z kilku obszarów, minimum 20 ELIGIBLE + RELEVANT; gdy ich brakuje,
najpierw poprawić zasięg). Uwzględnić PL/EN, brak wynagrodzenia,
niejasną zdalność, poziom stanowiska, wymagania obowiązkowe, transfer
kompetencji i trudne negatywy. Oddzielić próbę kalibracji od zamrożonej
niezależnej próby, deduplikować między nimi. Etykiety potwierdza użytkownik,
nie sam model. Nie eksportować CV ani prywatnych danych.

Użyć istniejącego ewaluatora i porównania identycznych rewizji. Tryb
równoległy tylko na kopii lub jako odczyt bez dostaw; nie nadpisywać ocen
produkcyjnych. Rozdzielić trafność, kwalifikowalność, routing i rzeczywistą
dostawę. Wysoka punktacja nie może przełamać potwierdzonego twardego
wykluczenia. Brak danych nie jest ani automatycznym spełnieniem, ani
automatycznym odrzuceniem.

Proponowane kryteria nowej próby do zatwierdzenia przed pomiarem:
zero twardo wykluczonych w listach rekomendowanych do aplikacji; Recall
kwalifikujących się trafnych ofert co najmniej 80% (w tym osobno dla
pobrania i selekcji, z jawnym mianownikiem); Precision@5 co najmniej 60%
dla grup z dostateczną liczbą kandydatów i nie gorzej niż LEGACY, z podaniem
liczby grup oraz trafień. Przy braku dodatnich przypadków metryka jest
nierozstrzygnięta. Przegląd ręczny i pomiary per obszar są obowiązkowe;
wartości progów nie są deklaracją obecnej skuteczności.

Przy prywatnym podglądzie leadów rozważyć przyciski „Otworzyłbym” i
„Pominąłbym”. Zapis decyzji powinien zawierać tożsamość leada, czas oraz
wersję reguł i przypiętego profilu, które zdecydowały o pokazaniu pozycji.
Przy pominięciu można dodać opcjonalny powód, np. rola, seniority,
lokalizacja, wygaśnięcie albo za mało danych. Brak kliknięcia oznacza brak
sygnału, nie odrzucenie; użytkownik powinien móc wycofać decyzję.

Takie decyzje mierzą, czy lista wskazuje oferty warte otwarcia. Nie są
etykietami rzeczywistej aplikacji ani wyniku rekrutacji - te dane należy
rejestrować osobno. Najpierw ocenić jakość rankingu na zebranej próbce.
Ewentualne uczenie rozważyć dopiero przy odpowiedniej liczbie decyzji i
walidacji na odrębnej próbce; nie wprowadzać automatycznych zmian preferencji
ani reguł na podstawie pojedynczych kliknięć.

#### Obserwacje po odbiorze PR #73

W chwili odbioru 18 grudnia 2026 zapisane były 82 automatyczne oceny.
`NO_APPLICABLE_PROFILE` wystąpiło 78 razy (95,1%), `EXCLUDED` 4 razy (4,9%),
a `RECOMMENDATION` ani razu. Przyczyny wysokiego udziału
`NO_APPLICABLE_PROFILE` wymagają analizy kodu i danych.

- Sprawdzić kompletność opisów ofert oraz normalizację HTML i encji HTML.
- Sprawdzić rozpoznawanie Java, Spring Boot, REST i SQL oraz stanowisk
  Java Developer i Java Engineer.
- Zweryfikować klasyfikację seniority, lokalizacji i trybu pracy.
- Sprawdzić deduplikację między źródłami i dostępność ofert z polskiego rynku.
- Ocenić kompletność danych pozyskiwanych z dokumentów kandydata,
  klasyfikację dokumentu CV DevOps Data Engineer i trafność rankingu CV.

### 10B - poprawa rzeczywistych przyczyn pominięć

Na podstawie błędów z 10A korygować słownik PL-EN, rozpoznanie ról,
wymagania, interpretację lokalizacji i wynagrodzeń, scoring oraz ranking.
Wykorzystać istniejące oceny kwalifikacji i dowodów. Nie obniżać
wszystkich progów dla uzyskania większej liczby powiadomień.
Wyjaśnić przy każdej rekomendacji 2-3 najważniejsze dopasowania,
braki i warunki do weryfikacji. Porównać zmianę na niezależnej próbie.
Jeśli wynik się nie poprawi, udokumentować przyczynę. Zalecenie pozostania
przy `LEGACY` w takim przypadku pochodzi z okresu, gdy był to aktywny
tryb produkcyjny. Na produkcji działa obecnie `STRUCTURED_V1`.
Odbiór techniczny PR #73 potwierdził zapis ocen, a walidacja jakości
nadal wymaga porównania z `LEGACY` w 10A.

#### 10B.R - naprawa ekstrakcji wymagań PL/EN

W 184 automatycznych ocenach konfiguracji 3 i profilu 1: 109 UNKNOWN
seniority, 62 konflikty seniority, 178 pustych list doświadczenia,
174 pustych list umiejętności i 172 pustych list języków. To liczby
diagnostyczne, nie odsetek błędów parsera.

Dwa potwierdzone przypadki regresyjne: Logz.io Full-Stack Engineer
(Mid-Level), batch 34, i Mindbox Fullstack Developer (Java + Angular),
batch 106. Obie role rozpoznano jako FULL_STACK_DEVELOPER, ale profil
Full Stack był nieaktywny. W opisach są wymagania pominięte w ekstrakcji.
Logz.io wymaga 4+ lat komercyjnego full stack, Mindbox minimum 5 lat,
Java 8 lub 17, Spring Boot i Angular. Nie traktować tych ofert jako
potwierdzonych trafnych rekomendacji.

- 10B.R1: sekcje wymagań PL/EN, w tym What We Look For; sprawdzić HTML.
- 10B.R2: staż, doświadczenie komercyjne i wymagania per obszar.
- 10B.R3: seniority stanowiska, nie osób w zespole; sprawdzić konflikt.
- 10B.R4: wiele wymagań w akapicie, alternatywy wersji i technologii.
- 10B.R5: wymagania językowe PL/EN bez wymyślania poziomu CEFR.
- 10B.R6: oddzielić obowiązki, wymagania i technologie mile widziane.
- Dodać testy regresji obu przypadków i negatywne przypadki kontrolne,
  bez kopiowania prywatnych CV. Potwierdzić przyczyny w kodzie przed
  zmianami; nie obniżać progów. Sprawdzić stan wyłączonej semantyki,
  ale nie włączać jej bez pomiaru korzyści w 12A.

#### 10B.R-A - C06, wynik testów offline

Przed poprawką 8 z 79 testów OfferRequirementsTest nie przeszło.
Zanonimizowane przykłady odtwarzają konstrukcje z opisów 15E.

- TXT-01-05. Znaczniki zużywają limit 24 000 znaków przed normalizacją.
  W teście 1850 pustych par span wystarczyło, żeby pominąć końcowy
  element listy. Limity pozostają bez zmian. OfferText łączy fragmenty
  w nawiasach i rozdziela wypunktowania. Pominięcia widać w limits
  i po odwołaniach w ambiguous, bez zapisu treści w logach.
- VOC-01-05. Słownik pl-en-v6 rozpoznaje m.in. Angular, Vaadin, Nx,
  NgRx, PL/SQL i React Native. Java 8 lub 17 oraz Java 8/11/17 tworzą
  płaskie grupy OR. JDK 21 wymaga dowodu wersji 21. Java 17+ i zakresy
  wymagają weryfikacji. Model nie przechowuje operatora zakresu.
  Nowe oceny korzystają z nowych aliasów także przy odczycie faktów
  i CV. Bez migracji, zmian zapisanych faktów i przeliczania historii.
- REQ-01-05. Parser rozdziela niezależne klauzule, uwzględnia lokalne
  negacje i preferencje. Złożone OR, nasycenie limitu 96 trafień
  w wymaganiu i pominięcie grupy po 24 trafiają do weryfikacji.
  Regresje obejmują Qualification, blokadę INSTANT i dobór CV.
- Mindbox - 60 miesięcy tworzenia oprogramowania, alternatywa Java,
  Spring Boot, Angular i pozostałe technologie z przykładu. Płynny
  angielski bez ustalonego CEFR. Logz.io - 48 miesięcy komercyjnego
  full stack pod nagłówkiem What We Look For. Bez oceny produkcyjnej.

#### 10B.R-B - C07, wynik testów offline

Na main 2d74058 nie przeszło 11 z 12 wybranych przypadków regresyjnych.
Nowe oceny używają structured-v9 i pl-en-v7. Bez zmiany wag, progów,
experienceShortfallMonths i degreeSubstitution. Opcjonalne pola wymagań
językowych i wykształcenia mają test odczytu wcześniejszego JSON.
Bez migracji, zmian aktywnego profilu i przeliczania historii.

- EXP-01-06. Parser rozpoznaje liczby słowne, ułamki, zakresy i staż
  podany po opisie doświadczenia. Rok to 12 miesięcy. Dla niepełnego
  miesiąca w ofercie minimum zaokrąglamy w górę, maksimum w dół.
  Po stronie kandydata liczą się pełne miesiące po scaleniu okresów
  do asOf. Staż technologiczny z okresu pracy ma tylko górną granicę.
  Deklaracja miesięcy bez roli nie potwierdza stażu w konkretnej roli.
  Projekt bez udokumentowanego czasu nie daje miesięcy.
- Mindbox - 60 miesięcy tworzenia oprogramowania i osobno 12 miesięcy
  w drugim obszarze backend/frontend. Bez wskazania głównego obszaru
  drugi wymóg pozostaje UNKNOWN. Zachowana alternatywa Java 8 lub 17.
  Logz.io - 48 miesięcy komercyjnego full stack.
- LNG-01-03. Jawne CEFR, native, opis, zakres i brak minimum mają odrębne
  znaczenie. Alternatywy języków oceniamy razem, także przy doborze CV.
  Opis bez CEFR nie wystarcza do wykluczenia. Nierozstrzygnięte wymaganie
  obowiązkowe blokuje INSTANT. Limit obejmuje osiem języków łącznie
  z wariantami alternatyw.
- EDU-01-03. Sprawdzamy ukończenie, poziom, wskazany kierunek i jawny
  tytuł inżyniera. Sam BACHELOR nie potwierdza tego tytułu. Kierunek
  pokrewny bez kryteriów i ogólna równoważność wymagają weryfikacji.
  Konkretny zamiennik stażowy podlega dotychczasowej polityce.
  Pominięcie obowiązkowego wymagania po czterech stopniach trafia
  do ambiguous.
- Lokalnie 316/316 testów oceny i ekstrakcji. W testach profilu 11/13.
  Na Windows dwa testy skanowania dokumentów wymagają uprawnień
  do dowiązań i dostępu do /proc/self/mountinfo. Do sprawdzenia w CI.
  Pomiar 15F.0 na 22 przykładach syntetycznych bez zmian po zaokrągleniu.
  TOP 5 zawiera cztery trafne oferty i jedną bez oceny. Pominięto 7/11
  wartościowych ofert (limit 3, planowanie 2, applicability 1, routing 1).
  Błędne twarde wykluczenia 0/15, coverage 73,2%. semanticHashBenchmark
  dał 40 x 5 wyników w zakresie 0-0,6682. Bez odbioru produkcyjnego.

C08 - 10B.R-C wykonano offline na podstawie 15G. Nowe oceny używają
structured-v10 i pl-en-v8. Bez przeliczania historii i zmian profilu v4.
C09 wykorzystuje normalizację do geografii, a C10 do wynagrodzenia.

#### 10B.R - kryteria techniczne po analizie statycznej 15E

Szczegóły: [diagnostyka 15E](DEPLOYMENT.md#15e2b-15e6---dalsza-analiza-statyczna-bez-qnap).
Przed implementacją odtworzyć przypadki na istniejących testach.
Rozszerzyć 10B.R1-R6 o następujące kryteria:

- Zachować normalizację OfferText i limity; jawnie raportować pominięte
  fragmenty, testować HTML, skróty, długie akapity i negacje.
- Mindbox: MID, 60 miesięcy tworzenia oprogramowania, osobny wymóg
  doświadczenia w drugim obszarze, Java 8 LUB 17, Spring Boot i Angular,
  pozostałe wymagane technologie oraz preferencje i język. Nie wymuszać
  rekomendacji. Logz.io: 4+ lat komercyjnego full stack i seniority roli.
- Zachować niejednoznaczność tam, gdzie nie można bezpiecznie rozdzielić
  alternatyw. Nie zamieniać braku dowodu w potwierdzony brak kompetencji.
- Sprawdzić ProfileApplicability, w tym ogólne tytuły developer/engineer,
  nie-Java backend, role pokrewne i zatrudnienie vs freelance.
- Nie zmieniać wag 35/25/20/10/10 ani progów przed niezależnym pomiarem.

#### Ponowna ocena zapisanych ofert i jakość dat (propozycja do uzgodnienia)

Wykorzystać AssessmentHistory CURRENT/STALE/NONE, preview bez semantyki,
evaluate i requeue. Nie uruchamiać masowej ponownej oceny przy aktywacji.
Najpierw próbka identycznych rewizji v3/v1 i v4/v2, następnie selekcja
aktualnych ofert z limitami, zachowaniem historii, decyzji i dostaw.
Preview nie jest pełnym cyklem (m.in. brak kursów walut i aktywacji).
Requeue wyłącza notifications_allowed; osobno zaprojektować bezpieczne
dopuszczenie wartościowej oferty do dostawy, bez usuwania zabezpieczeń.
Testy: restart, zmiana aktywacji podczas pracy, brak powtórnej dostawy,
historia, limit partii i koszt AI. Nie zatwierdzono automatyzacji.

Jooble updated nie jest publishedAt; snippet nie gwarantuje pełnego
opisu. Remotive wymaga sprawdzenia formatów publicationDate.
Rozróżnić datę publikacji, aktualizacji i obserwacji. Brak daty daje
freshness=50, nie jest dowodem aktualności. Nie uzupełniać dat na ślepo.
Zbadać historyczne FILTERED/NO_BATCH i UNKNOWN przed zmianą stanów.

### 10C - ograniczony odbiór STRUCTURED_V1

STRUCTURED_V1 i osiem profili v4 są już aktywne. Dopiero po zaliczeniu
jakości przeprowadzić kontrolowany odbiór dostawy dla jednego
zatwierdzonego profilu, z prywatnym przeglądem i kontrolowanym kanałem,
bez podwajania powiadomień. Nie wyłączać pozostałych profili ani nie zmieniać
aktywnej konfiguracji w ramach przygotowania tego pilotażu. Porównać
rzeczywiste cykle, błędy i zasoby. Zachować poprzednią rewizję konfiguracji,
procedurę powrotu do LEGACY oraz historię ocen i outbox. Rozszerzenie
odbioru na pozostałe profile po zaliczeniu pilotażu.

## 11 - od rekomendacji do aplikacji

Priorytet etapu 11 to dobór istniejącego CV (11C.1 i 11C.2). List motywacyjny, historia aplikacji i rekrutacji, codzienna lista, ML oraz agent pozostają w planie odłożonym, bez ustalonego terminu.

### 11C - Application Assistance

- **11C.1 - dobór CV.** Dla zapisanej oceny
  wyselekcjonowanej oferty prywatny endpoint
  `GET /api/admin/assessments/{offerId}/revisions/{offerRevision}/cv-recommendation?assessmentId=…`
  wskazuje dostępną rewizję CV albo potrzebę aktualizacji dokumentu. Dobór
  wykorzystuje profil i język CV, wymagania oferty oraz fakty wyodrębnione
  z tej rewizji dokumentu. Dodatkowe dokumenty wymagają zatwierdzonego
  dowodu z konkretnego źródła. Dobór jest lokalny i nie zmienia oceny oferty.
  Skan profilu uzupełnia metadane także dla starszych dokumentów. Endpoint
  `GET /api/profile/documents/application` pokazuje klasyfikację i pozycje do
  sprawdzenia. Właściciel potwierdza typ konkretnej rewizji przez
  `PUT /api/profile/documents/revisions/{id}/classification?classification=CV`
  lub `classification=OTHER`.

  Pierwotny odbiór [PR #72](https://github.com/Widlakolak/workdone/pull/72)
  na QNAP z 17 grudnia 2026:

  | Obszar | Wynik |
  | --- | --- |
  | Wdrożenie i migracje do V27 | PASS |
  | Skanowanie i klasyfikacja dokumentów | PASS |
  | Ręczne rekomendacje CV | PASS |
  | Powtarzalność rekomendacji | PASS |
  | Odporność na restart QNAP | PASS |
  | Automatyczne przetwarzanie ofert w `STRUCTURED_V1` | FAIL - naprawione w PR #73 |

  [Odbiór PR #73](DEPLOYMENT.md#odbiór-produkcyjny-pr-73) z 18 grudnia
  potwierdził automatyczny zapis ocen. [Regresja doboru CV](DEPLOYMENT.md#regresja-doboru-cv-11c1)
  utrzymała pozytywny wynik odbioru funkcjonalnego 11C.1.

- Dalszy odbiór 11C.1: sprawdzić ranking istniejących siedmiu CV dla
  Java, Full Stack, integracji, supportu, QA, analityki i przyszłego
  DevOps. Zweryfikować klasyfikację CV DevOps Data Engineer (obecnie
  backend) i CLOUDATUS. CV może pasować do wielu profili; dobór nie
  zmienia scoringu i nie wymaga tworzenia nowego dokumentu.

- **11C.2 - wsparcie aplikowania przez Discord.** Wykorzystać istniejące
  CvRecommendation i przypięte rewizje dokumentów; nie powielać rankingu.
  Obsłużyć RECOMMENDED, UPDATE_CV, braki i klasyfikację do weryfikacji.
  Testować prywatność, retry, limity wiadomości i brak duplikatów.
  Nie wysyłać automatycznie plików ani aplikacji. W prywatnym powiadomieniu
  Discord wskazać wybrane CV, zalecany język
  aplikacji i wersję językową CV oraz dodatkowe załączniki, jeśli odpowiadają
  na wymagania oferty (np. certyfikat kursu Java lub materiały z LinkedIn).
  Uzasadnić wybór, wskazać braki względem wymagań i podać krótkie wskazówki
  do aplikacji na podstawie zatwierdzonych faktów o kandydacie.
- **11C.3 - list motywacyjny na żądanie (odłożone).** Po zaakceptowaniu oferty
  przez użytkownika wygenerować gotowy,
  spersonalizowany Cover Letter do rekrutera przez istniejący mechanizm
  Discord. Korzystać wyłącznie z zatwierdzonych faktów o kandydacie, bez
  dopisywania doświadczenia. Wykorzystać istniejące mechanizmy AI i kontroli
  kosztów. Wysyłka aplikacji pozostaje ręczna.
- Sprawdzić, czy wsparcie oszczędza czas. Osobny panel webowy rozważyć
  tylko wtedy, gdy Discord faktycznie utrudnia pracę.

### 11B - historia aplikacji i informacja zwrotna (odłożone)

1. **Application Tracking (odłożone).** Rozszerzyć istniejącą
   decyzję [Aplikowano](MANUAL-IMPORT.md#import-i-decyzje-w-discordzie)
   o trwałą historię aplikacji z datą wysłania, firmą, stanowiskiem,
   powiązaną ofertą oraz faktycznie wykorzystanym CV i Cover Letter.
   Ostrzegać przed ponownym aplikowaniem na tę samą rekrutację, również
   gdy oferta pochodzi z innego źródła. Rejestrować statusy procesu
   rekrutacyjnego i zliczać wysłane aplikacje. W razie potrzeby uzupełnić
   istniejące decyzje o prosty powód odrzucenia oferty przez użytkownika.
2. **Recruitment Tracking.** Wykorzystać istniejącą integrację Gmail do
   rozpoznawania odpowiedzi pracodawców, w tym odrzuceń, zaproszeń na
   rozmowy i informacji o kolejnych etapach. Powiązać odpowiedzi z historią
   aplikacji i odpowiadającymi im statusami. Rozróżniać odrzucenie oferty
   przez użytkownika, brak odpowiedzi i odrzucenie aplikacji przez pracodawcę.

### 11A - codzienna krótka lista (odłożone)

Zaprojektować jeden widok z najlepszymi aktualnymi ofertami, warunkami
do sprawdzenia i osobno wskazanymi rolami awaryjnymi.
Tryb INSTANT stosować tylko dla naprawdę mocnych, zgodnych okazji, a
dla dziennego digestu przyjąć limit 5-10 nowych pozycji jako punkt wyjścia do uzgodnienia po teście. Unikać ponownej wysyłki tej samej oferty. Pokazać link, źródło,
datę, lokalizację, wynagrodzenie (jeśli znane), krótkie uzasadnienie
i przyciski decyzji. Nie włączać digestu przed jego odrębnym odbiorem.

Cotygodniowy wynik: liczba unikalnych aktualnych ofert wartych aplikacji,
otwartych ofert, aplikacji, odpowiedzi i rozmów; czas od publikacji do
powiadomienia i udział odrzuceń z powodu błędnego dopasowania.
Docelowy efekt: więcej trafnych aplikacji przy mniejszej ilości ręcznego
przeszukiwania, nie gwarancja odpowiedzi pracodawców.

### Dalszy rozwój etapu 11

- **Recruitment Analytics i ML (po uruchomieniu historii i śledzenia rekrutacji).**
  Analizować skuteczność CV, profili wyszukiwania, źródeł ofert i Cover Letter
  na podstawie rzeczywistych wyników rekrutacji. Wykorzystać te wyniki jako
  dane do przyszłego uczenia modeli. Brak odpowiedzi pozostawić jako odrębny
  wynik bez automatycznego wniosku o niedopasowaniu kandydata. Proponować
  zmiany preferencji do zatwierdzenia przez użytkownika. Automatyczne uczenie
  rozważyć dopiero przy odpowiedniej próbce i po walidacji.
- **Application Agent (odległa przyszłość).** Rozważyć dopiero po stabilnym
  działaniu pozostałych funkcji. Do automatycznego wypełniania formularzy
  użyć Playwright for Java, bez Selenium. Wysyłać aplikację wyłącznie po
  zatwierdzeniu jej przez użytkownika.

## 12 - opcjonalna semantyka i wyszukiwanie wektorowe

HNSW to indeks przybliżonego wyszukiwania najbliższych wektorów, nie model
embeddingów ani algorytm oceny dopasowania. W obecnym LEGACY
`OfferProcessor` liczy cosinus w Javie; deduplikacja ofert opiera się
na tożsamości i rewizjach. Opcjonalny E5 w STRUCTURED_V1 używa osobnego
cache 384D i podobieństwa w Javie. Audyt 07C.1A nie wykazał wywołań ANN
w aktywnych ścieżkach biznesowych. Indeksy zachować z uwagi na schemat
i start Spring AI; nie przebudowywać ich teraz. Sam HNSW nie poprawi
trafności rekomendacji ani nie obniży kosztu inferencji.

- **12A - jakość reprezentacji, tylko przy wykazanej luce.** Jeśli 10
  pokaże pomijanie parafraz, kompetencji pokrewnych lub ogłoszeń PL-EN,
  porównać deterministyczne reguły, local-v1 i istniejący E5 na tym samym
  korpusie. [Odbiór E5](EMBEDDINGS.md#odbiór-sprzętowy-i-aktywacja)
  obejmuje zgodność CPU TS-451, limit 512 MiB, p95 do 10 s, cykl do 90 s,
  Recall@3 >= 80% i MRR wyższy niż local-v1. Oprócz tego wymagać poprawy
  użytecznych rekomendacji w 10A. Zewnętrzny model lub reranker z 05B.1
  i AI 05C tylko po wykazaniu dodatkowej korzyści, zatwierdzeniu kosztów
  i zakresu danych; nie wysyłać pełnego profilu, nie włączać płatnych
  usług automatycznie. Jeśli reguły wystarczą, pominąć etap.
- **12B / 07C.1B - ewentualne wyszukiwanie wielu ofert po podobieństwie.**
  Przykłady: „pokaż podobne oferty do tej, na którą aplikowałem”,
  wyszukiwanie semantyczne w archiwum, dodatkowy kandydat do deduplikacji
  treści. Nie zakładać, że którakolwiek funkcja jest już potrzebna.
  Najpierw ocenić dokładne wyszukiwanie na małym, wersjonowanym korpusie
  aktywnych ofert. Dopiero gdy faktyczna latencja lub skala uzasadni ANN,
  rozważyć HNSW. Porównać recall względem dokładnej odpowiedzi, p95,
  RAM i koszt aktualizacji; dla twardych decyzji zachować dokładną
  weryfikację, przy potrzebie kompletności również po pustym wyniku.
  Nowy indeks tylko dla jednorodnej wersjonowanej przestrzeni modelu,
  powiązanej z aktualną rewizją. Historycznych wektorów o nieznanym
  pochodzeniu nie mieszać, nie usuwać i nie przeliczać bez osobnej decyzji.
  [07C.1B i kryteria](pg17/README.md#kryteria-przed-pomiarem) pozostają
  NO-GO dla obecnych danych; nie obniżać kryteriów i nie aktywować
  historycznego HNSW w ramach 08-11.

Najbliższe prace: odbiór funkcjonalny 08A i pomiar 08B/10A, rotacja 08A.R1, naprawa ekstrakcji 10B.R, uzupełnianie Gmail 09B, odbiór jakości 10A/10C i dobór CV w Discord 11C.2. DevOps oraz nowe źródła po sprawdzeniu pokrycia. Zadania niezależne mogą przebiegać równolegle. Każdy etap ma mały zakres, mierzalny odbiór i osobny PR. Bez rozbudowy infrastruktury na zapas.

## 15F - przygotowanie implementacji (analiza, bez zmian kodu)

Punkt odniesienia: wdrożony commit 1b1c1940. Przed każdym PR porównać
z aktualnym main. Nie powtarzać zaliczonych kontroli bez zmiany kodu.
Audyt nazw metod testowych nie jest wykonaniem testów ani pomiarem pokrycia.

### 15F.1 - istniejące testy i kolejka implementacji

1. 08A.R1: SearchPlannerTest, JoobleJobProviderTest. Istnieje test rotacji
   przy wyczerpaniu HTTP przez paginację. Rozszerzyć o podział MAIN/MEDIUM,
   limit 64, wspólne klucze, restart i nieparzyste budżety. Nie powielać
   testów paginacji, limitów, błędów i deduplikacji zapytań.
2. 10B.R: OfferRequirementsTest, RoleRecognitionTest, QualificationTest,
   ProfileApplicabilityTest, AssessmentEngineTest. Istnieją testy HTML,
   alternatyw, długich klauzul, doświadczenia, języków i instrukcji w treści.
   Najpierw odtworzyć Mindbox i Logz.io, następnie minimalne poprawki R1-R6.
3. 09B: GmailAlertImportPostgresTest, GmailLeadPreviewPostgresTest,
   parsery czterech portali, NfjLeadHandoffPostgresTest. Handoff ma testy
   restartu, współbieżności, konfliktów, rollbacku i walidacji opisu.
   Nie budować nowego importu; ustalić dozwolone źródło pełnej treści.
4. 10B/10A: daty i ponowna ocena po zatwierdzeniu kontraktu. Wykorzystać
   PostgresMatchingProbe, PostgresOfferProbe, istniejące preview oraz
   offlineMatchingEvaluation i offlineRealMatchingEvaluation. Bez
   masowego requeue i bez prywatnych danych w repozytorium.
5. 11C.2: CvRecommendationTest, NotificationPostgresTest,
   DiscordOfferPostgresTest. Istnieją testy przypiętej rewizji CV,
   języka, załączników i braku zapisu oceny. Outbox ma testy aktywacji,
   retry, restartu, decyzji, wygaśnięcia i niepewnej dostawy. Rozszerzyć
   o format rekomendacji CV, prywatność, UPDATE_CV i brak duplikatów.

### Bramki przed kodowaniem i odbiorem

Gradle (backend, Java 21): test wyklucza live i trzy tagi PostgreSQL;
celowane testy przez ./gradlew test --tests '*NazwaTestu'. CI wykonuje
 test aiBudgetPostgresTest notificationPostgresTest gmailIndeedPostgresTest
 bootJar postgresFixtures oraz smoke-test PG17, kontrole skryptów i worker.
Testy PostgreSQL wymagają izolowanej bazy fixture. Nie używać produkcyjnej.
Nie uruchamiać liveTest ani zadań Gmail bez osobnej zgody i kontroli danych.
Pełną regresję pozostawić CI zgodnie z AGENTS.md. Workflow publikuje obraz
na push main, nie na PR ani workflow_dispatch. Nie scalać ani wdrażać.

15F.2-15F.13: dalszy audyt pipeline, kontrakty rotacji, ekstrakcji, Gmail,
ponownej oceny, scoringu, Discord, SQL, bezpieczeństwa, AI, dokumentacji
oraz pakiety Codex. Nie oznaczać jako ukończone bez odczytu implementacji
 i dowodów. Każdy pakiet: problem, dowód, zakres, testy, kryteria, zależności,
 ograniczenia i rollback. Otwarte decyzje oddzielić od zatwierdzonych.

### 15F.0 - Wynik bazowy

[Baseline offline](DEPLOYMENT.md#15f0---baseline-offline-19-grudnia-2026):
wykonanie PASS, jakość wymaga dalszej pracy. Zachować identyczny korpus
i osobno raportować straty przez limit TOP 5, planowanie, applicability
i routing. Nie obniżać progów ani nie zmieniać modelu na podstawie
syntetycznej próbki. Odbiór realnych ofert pozostaje otwarty.

### 15F.3 - Kontrakt rotacji 08A.R1 (projekt do implementacji)

Zatwierdzony cel: 50% logicznych prób wyszukiwania MAIN, 50% pozostałych
aktywnych profili. Nie jest to podział liczby wyników ani gwarancja ofert.
Proponowany kontrakt techniczny:

1. Zachować istniejące filtry dostępności providera, cooldown, requestKey,
   historię prób i deduplikację. Rozdzielić kwalifikujące się konteksty
   na dwie pule przed limitem 64; nie dopuścić do obcięcia całej puli.
2. W każdej puli wybierać najdawniej próbowane konteksty/profil,
   zachowując istniejące rozstrzyganie remisów. Przy czterech slotach
   wybrać dwa z każdej puli. Przy nieparzystym budżecie wyrównywać
   przydział w kolejnych cyklach na podstawie trwałej historii.
3. Wspólny requestKey wykonać raz, zapisać pokryte profile, ale zaliczyć
   jedną próbę budżetową do puli, która wybrała zapytanie. Jeśli pula
   nie ma kolejnego unikalnego zapytania, oddać wolny slot drugiej.
4. Jooble: najpierw pierwsze strony wybranych grup, potem paginacja
   w pozostałym budżecie. Zachować maks. 4 grupy, 6 HTTP, 3 strony na
   grupę i 200 wyników. Nie zwiększać limitów ani ponawiać błędów
   wbrew istniejącej polityce. RSS i LEGACY bez zmian.
5. Osobno raportować planowane sloty, faktyczne próby pierwszej strony,
   HTTP paginacji, pokryte profile, deduplikację, niewykorzystane sloty,
   cooldown i błędy. Bez kluczy API i prywatnych kryteriów w logach.

Testy odbiorowe: 2 MAIN i 6 pozostałych, budżet 4 daje 2+2 przy
dostępnych unikalnych zapytaniach; budżety 1 i 3 wyrównują się przez
kolejne cykle, także po restarcie. Sprawdzić brak jednej puli,
wspólny requestKey, ponad 64 konteksty, pełne strony, limit wyników,
cooldown, błąd historii, wyłączony profil i zmianę konfiguracji.
Nie zaliczać niewykonanych zapytań jako prób. Przy niedostępnej historii
nie deklarować gwarancji długookresowej; zachować bezpieczny fallback.
Sprawdzić istniejące SearchPlannerTest i JoobleJobProviderTest przed
dodaniem testów. Oddzielny eksperyment pojedyncza fraza vs lista
w Jooble wymaga zgody na rzeczywiste zapytania; zero wyników nie
potwierdza błędu składni.

Odbiór produkcyjny po wdrożeniu: kilka naturalnych cykli, udział prób
obu pul i pokrycie wszystkich dostępnych profili, bez wzrostu limitów,
błędów i niekontrolowanego obciążenia. Dokładny sposób trwałego
rozliczania nieparzystych slotów wymaga sprawdzenia modelu historii
przed implementacją. Nie zatwierdzono zmiany schematu ani dodatkowych
wywołań API. Wycofanie: poprzedni obraz i zachowana historia prób.

### 15F.3A - Audyt wszystkich źródeł przed implementacją

Rozszerzenie diagnostyki zatwierdzone 19 grudnia 2026. Najpierw
wykorzystać istniejące integracje, bez dodawania nowych portali.
Rozróżniać dostępność transportu, skuteczność zapytań, kompletność
treści, aktualność, deduplikację, ocenę i dostawę rekomendacji.

| Etap | Zakres |
| --- | --- |
| 15F.3A.1 | Jooble: kontrakt API, frazy pojedyncze i listy, lokalizacja, totalCount, mapowanie odpowiedzi |
| 15F.3A.2 | Remotive: cooldown, limity, format dat publikacji |
| 15F.3A.3 | Jobicy: parametry wyszukiwania i pokrycie Junior/Mid |
| 15F.3A.4 | RSS: każdy skonfigurowany kanał, w tym RemoteOK, jeśli aktywny |
| 15F.3A.5 | Freelancehunt: harmonogram, dostępność, zapytania i wyniki |
| 15F.3A.6 | LinkedIn: kompletność leadów i dozwolone pozyskanie opisów |
| 15F.3A.7 | Just Join IT: kompletność leadów i dozwolone pozyskanie opisów |
| 15F.3A.8 | No Fluff Jobs: parser, handoff i automatyzacja pełnej treści |
| 15F.3A.9 | Indeed: kompletność leadów i dozwolone pozyskanie opisów |
| 15F.3A.10 | Porównanie źródeł i decyzje o kolejności napraw |

Dla każdego źródła zapisać wersję kodu, konfigurację bez sekretów,
okno obserwacji, próby, odpowiedzi, błędy, cooldown, liczbę wyników,
unikalne oferty, kompletność treści i dat oraz wyniki oceny.
Brak pomiaru oznaczać jako niezweryfikowany, nie jako zero.
Oddzielać brak nowych ofert od braku wyników i od duplikatów.

Jooble: proponowana próba kontrolowana J1 Java/Poland, J2 Java
Developer/Poland, J3 Java Developer, Java Backend Developer/Poland,
J4 Java Developer/Łódź, J5 Java Developer bez lokalizacji (jeżeli
kontrakt dopuszcza), J6 rzeczywiste zapytanie aplikacji. Najpierw
sprawdzić kontrakt i kod. Porównać status HTTP, totalCount, liczbę
elementów i czas, zmieniając jeden parametr względem odpowiedniej
próby bazowej. Maksymalnie sześć żądań po osobnej zgodzie, w ramach
dostępnego limitu; przerwać przy błędzie lub cooldown. Bez zapisu
ofert, AI, ingestion i ujawniania klucza. Nie zakładać, że przecinek
oznacza OR ani że brak wyników dowodzi błędu API.

Najpierw analiza statyczna wszystkich źródeł, potem potrzebne
kontrolowane pomiary. Wyniki w DEPLOYMENT.md. Nie zmieniać kodu,
konfiguracji produkcyjnej ani harmonogramów w fazie diagnostyki.

#### 15F.3A.1 - Jooble: wynik audytu i pakiet naprawczy

Diagnostyka transportu i eksperyment J1-J6 zakończone. Wyniki w DEPLOYMENT.md.
Regionalność klucza i przyczyna wszystkich historycznych zerowych odpowiedzi
pozostają otwarte. Nie zmieniono produkcji.

Proponowany zakres dla Codex po akceptacji:

- P0: potwierdzić u Jooble rynek klucza, limit i możliwość dostępu do polskiego
  indeksu; porównać wyniki po osobnej zgodzie na testy. Nie wymieniać klucza
  ani endpointu bez potwierdzenia.
- P0: pojedyncze frazy jako rotowane warianty Jooble STRUCTURED_V1 zamiast
  jednej listy przecinkowej. Zachować LEGACY i pozostałych dostawców.
- P1: oddzielić rynek geograficzny od remoteOnly; rozważyć zapytania krajowe
  i lokalne filtrowanie miast. Nie uznawać pustej lokalizacji za remote.
- P1: połączyć rotację fraz z 08A.R1 (50/50 MAIN i pozostałe profile),
  zachować trwałą historię, deduplikację i istniejące limity HTTP/wyników.
- P1: rozróżnić poprawną pustą tablicę jobs od błędu odpowiedzi; raportować
  totalCount, liczbę zwróconych ofert, wariant, rynek i serie zerowych wyników.
  Diagnostyka bez klucza API, URL z kluczem i danych kandydata.

Odbiór: testy offline pojedynczych fraz, rotacji wielocyklowej i restartu,
limitów, deduplikacji, pustych odpowiedzi, błędów i cooldown; brak regresji
LEGACY. Kontrolowany test dostawcy po zgodzie, porównanie unikalnych ofert
z dostępnością dla Polski i Junior/Mid przy tym samym budżecie HTTP.
Nie wymagać gwarantowanej liczby ofert od zewnętrznego API. Sam HTTP 200
nie stanowi odbioru jakości. Zależność: 08A.R1 i późniejsza ocena 10A/C.
Kolejny audyt: 15F.3A.2 Remotive, początkowo tylko odczyt.

#### 15F.3A.2 - Remotive: wynik audytu i pakiet naprawczy

Wyniki audytu są w DEPLOYMENT.md. C03/C19 po testach offline.

- REM-01 - zachowujemy source_date. Tylko data z offsetem daje published_at.
  Raport rozróżnia DATE_WITH_OFFSET, DATE_ZONE_UNKNOWN, DATE_MISSING
  i DATE_INVALID. Przykład publication_date w dokumentacji Remotive
  nie zawiera offsetu. Strefa pozostaje niepotwierdzona. Bez published_at
  freshness nadal wynosi 50. Normalizacja dat lokalnych, naprawa historii
  i ponowna ocena pozostają otwarte do potwierdzenia strefy.
- REM-02/03 - tryReservePoll rezerwuje okno 6 h. Przed next_at planowe
  pominięcie zwiększa COOLDOWN_SKIPS bez błędu. Od next_at można ponowić
  rezerwację. Wcześniejszy cykl czeka do kolejnego uruchomienia.
  HTTP 429 daje RATE_LIMITED, aktywna blokada po 429 daje RATE_LIMIT_COOLDOWN.
  Retry-After może wydłużyć okno. Po restarcie baza zachowuje termin,
  ale nie przyczynę blokady. Błędy transportu pozostają osobno.
- REM-04/06 - GLOBAL i deduplikacja po URI bez zmian. Testy sprawdzają
  /api/remote-jobs, category=software-dev, pominięcie pustego search,
  kodowanie wyszukiwania i limit zapytania oraz odpowiedzi.
- REM-05 - w raporcie dostawcy są CREATED, CHANGED i DUPLICATES.
  RUNS_WITHOUT_NEW_OFFERS=1 oznacza udany przebieg bez nowych ofert
  (pusta lista, zmiany lub duplikaty). Kolejne takie przebiegi można
  odczytać z logów. Pominięcie ani błąd HTTP nie zwiększają licznika.
- REM-07 - test opisu HTML ponad 24 000 znaków sprawdza zachowanie
  pełnego wymagania po normalizacji, oznaczenie DESCRIPTION_LENGTH
  i pominięcie urwanego bloku. Treść za limitem nadal może wypaść.
- REM-08 - testy offline z atrapą HTTP i zegarem, regresja dostawców
  oraz izolowany PostgreSQL 17 z migracjami do V30. Sprawdzono równoległą
  rezerwację, nowe instancje magazynu, granicę okna i długi Retry-After.

Odbiór produkcyjny otwarty. W zwykłych cyklach sprawdzić odstępy pobrań,
pominięcia i serie bez nowych ofert. Porównać kategorie nowych odpowiedzi,
pokrycie profili i dostępność z Polski. Test URI nie potwierdza filtrowania
po stronie API. Bez rozszerzania kategorii, budżetu HTTP i planera.

#### 15F.3A.3 - Jobicy: wynik audytu i plan napraw

Audyt podstawowy zakończony, pomiary w DEPLOYMENT.md. Transport PASS
w próbce, źródło daje nowe oferty i automatyczne oceny v4. Pokrycie
Junior/Mid słabe, nie potwierdzono poprawności wszystkich wykluczeń.
Nie usuwać Jobicy i nie zmieniać ustawień produkcji w ramach audytu.

JOB-A - lepsze wyszukiwanie na aktualnym endpointcie (pierwszy etap):

- JOB-01 - C17. Punktem odniesienia jest skonfigurowany feed
  (domyślnie geo=europe). Dla europe sprawdzamy też ten sam tag bez
  geo, żeby nie zgubić ofert spoza europe z możliwością pracy z Polski.
  Europe i Worldwide to etykiety źródłowe. Ograniczenia nadal oceniamy
  lokalnie. Brak potwierdzonego sluga Polski w wykorzystanych przykładach
  [REST Jobicy](https://github.com/Jobicy/remote-jobs-api).
- JOB-02 - C17. Na zmianę próba profilowa i wspólny feed. Połowa prób
  profilowych dla MAIN, połowa dla pozostałych zgodnie z 08A.R1.
  Przy jednej puli wykorzystujemy ją w całości. Wspólny feed nie zmienia
  kolejności pul. Najpierw najdawniej używane warianty, jeden tag z
  keywords lub industry dla jawnego engineering lub data science.
  Stały tag z konfiguracji ma pierwszeństwo. Bez użytecznych kryteriów
  zostaje feed. GLOBAL, maks. 1 HTTP na przebieg, 50 wyników w rotacji,
  wspólne okno 1 h. LEGACY zachowuje parametry konfiguracji.
  Plan przed rezerwacją, zapis próby dopiero przy HTTP w search_attempts.
- JOB-03 - C17. W raporcie JOBICY porównać FEED i warianty TAG/INDUSTRY
  według profilu i filtra geo. Sprawdzić CREATED i CHANGED na udane HTTP,
  udział DUPLICATES w sumie CREATED, CHANGED i DUPLICATES oraz coverage
  dla etykiet lokalizacji i ról z tytułu. Jedna oferta może mieć kilka ról.
  Osobno EMPTY_RESPONSES, COOLDOWN_SKIPS i FAILED_REQUESTS.
  Testy offline i PG17 obejmują mechanizm rotacji i historię. Otwarty
  pomiar po wdrożeniu na porównywalnych oknach dla świeżych ofert
  z potwierdzoną możliwością pracy z Polski.
- JOB-04 (P0 dla jakości, w ramach 10B.R): przypadek 1997 jako test
  konfliktu etykiety źródłowej z tytułem, stażem i opisem roli.
  Wiarygodne sprzeczne dowody mają prowadzić do review, bez
  automatycznego INSTANT lub rekomendacji przy nierozstrzygniętej
  eligibility. Zachować wykluczenie przy potwierdzonym seniority
  (1846 jako kontrola). Przypadki 1883 i 1868 do regresji role
  recognition/applicability: odróżnić rolę od wzmianki o technologii.
  Nie tworzyć osobnego silnika tylko dla Jobicy.
- JOB-05 (P1): zachować mapowanie salary i rawSalary; ocenić
  porównywalność okresów, walut i podstawy wynagrodzenia w istniejącym
  mechanizmie. Brak informacji ma pozostać nieporównywalny, nie
  automatycznie zgodny. Nie zmieniać progów z tego pomiaru.
- JOB-06 (P1): uzupełnić JsonJobProviderTest o daty z offsetem, błędne
  daty, poprawną pustą odpowiedź, błędy JSON/HTTP, brakujące metadane,
  jednostronne wynagrodzenia, walidację limitów i filtrów. Wspólne
  testy rezerwacji i restartu rozszerzać tylko w brakujących miejscach.
  Test live nie zastępuje offline.

JOB-B - osobna ocena kontraktu API i pokrycia (po JOB-A):

- JOB-07: dokumentacja deklaruje te same parametry REST na
  /api/v2/remote-jobs i /api/jobs. Przed zmianą endpointu zweryfikować
  kompatybilność DTO i metryk na fixture; próbę publicznego API
  przeprowadzić dopiero po uzgodnieniu budżetu. Nie zakładać, że
  sama zmiana URL poprawi wyniki. Nie używać dostępu Commercial.
- JOB-08: rozważyć level/type i sortowanie jako warianty wyszukiwania,
  nie twardy filtr wszystkich przebiegów. Pozostawić wariant bez
  level dla Any, braków i sprzecznych etykiet. Pozyskiwać taksonomie
  tylko w uzgodnionym budżecie; nie odpytywać ich dla każdej oferty.
- JOB-09: jeżeli pomiar potwierdzi utratę wartościowych ofert przez
  pierwszą stronę, zaprojektować ograniczoną paginację w istniejącym
  executorze. Nie omijać rezerwacji ani circuit breaker; ograniczyć
  całkowite HTTP i wyniki, zachować niezmienne filtry kursora, obsłużyć
  hasMore/nextCursor, pętlę i wygaśnięcie kursora, 429 i restart.
  Jeden przebieg na godzinę maksymalnie, strony sekwencyjne.
  Ustalić osobny limit dla dodatkowych stron przed implementacją.
  Na etapie JOB-A pozostawić najwyżej 1 HTTP/przebieg i count=50.
- JOB-10: rozważyć odrębną weryfikację statusu po ID w uzgodnionym
  budżecie. Nie oznaczać ofert closed z powodu wieku lub braku
  w 7-dniowym feed; oddzielić active, closed, unknown i błąd HTTP.
  Bez usuwania historii czy zapisanych ofert. Wdrożenie tylko po
  potwierdzeniu potrzeby i osobnym odbiorze.

Odbiór: deterministyczne testy offline aktualnego kontraktu,
regresja LEGACY i innych źródeł, porównanie dostępnych z Polski
unikalnych ofert Junior/Mid i pokrycia profili przy takim samym
budżecie HTTP, potem kontrolowany eksperyment tylko po zgodzie.
Osobna ocena jakości roli, seniority, salary i rekomendacji; nie
wymagać od zewnętrznego API gwarantowanej liczby wyników. Odbiór
techniczny automatycznych batch nie zamyka odbioru jakości 10A/10C.
Kolejny audyt: 15F.3A.4 RSS.

#### 15F.3A.4 - RSS: wynik audytu i plan napraw

Audyt podstawowy zakończony, pomiary w DEPLOYMENT.md. WWR transport
i deduplikacja PASS w próbce; brak prawidłowej firmy w zapisanych
rewizjach, niewykorzystane dane Headquarters, mało świeżych ofert.
RemoteOK wyłączony, próbka wyłącznie historyczna. Brak batch dla RSS
nie dowodzi awarii scoringu.

- RSS-01 (C18, gotowe) - WWR rozdziela firmę i stanowisko przy
  jednoznacznym prefiksie. Surowy tytuł zostaje w source_metadata.wwr.
  Przy braku lub niejednoznacznym prefiksie firma zostaje null.
- RSS-02 (C18, gotowe) - Headquarters z HTML trafia do employerLocation.
  Mapper normalizuje aliasy krajów i zachowuje wiele lokalizacji.
  Sprzeczne pola pozostają w surowym HTML bez wyboru jednej siedziby.
  Tryb REMOTE i siedziba nie rozstrzygają dostępności z Polski.
- RSS-03 i RSS-04 (C18, gotowe) - testy RSS i geografii oraz regresja
  na izolowanym PostgreSQL 17. Zmiana firmy i tytułu tworzy rewizję
  tej samej oferty. Sprawdzone również zapis samych metadanych, claim,
  ponowny import, konflikt ID, decyzje i blokada ponownej wysyłki.
- RSS-05 (P1, otwarte w C20) - wspólny mechanizm kontrolowanej ponownej oceny
  (15E.1/15F.6), nie osobny scoring RSS. Rozdzielić preview,
  zapis oceny i dostawę; najpierw aktualne oferty, bez masowego
  requeue i bez automatycznego odblokowania powiadomień.
- RSS-06 (C18, gotowe) - coverage per feed liczy firmę, siedzibę,
  dowody zakresu geograficznego kandydata i datę wśród RETURNED_OFFERS.
  Wiek publikacji w chwili pobrania ma osobne liczniki dla dat przyszłych,
  poniżej 24 h, od 24 h do poniżej 7 dni oraz od 7 dni. CREATED i CHANGED
  dotyczą zapisu, DUPLICATES obejmuje też powtórzenia ID lub URL w feedzie.
  PAGES_FETCHED i błędy transportu pozwalają odróżnić poprawne pobranie
  bez nowych ofert od awarii.
- RSS-07 (P2): porównać feed backend z szerszym zakresem kategorii
  dopiero po naprawie mapowania i osobnej zgodzie na próbę.
  Istniejąca deduplikacja pomija kategorie przy ogólnym feedzie,
  wspólny limit wyników 100 może ograniczać późniejsze źródła.
  Nie zwiększać limitów bez pomiaru.
- RSS-08 (P2): ocenić aktualny kontrakt i dostępność RemoteOK
  przed ewentualną reaktywacją. Historyczne 33 oferty nie dowodzą
  bieżącej jakości. Nie włączać w ramach audytu.

Odbiór: poprawne mapowanie fixture, zachowanie nieznanej eligibility
bez zgadywania, stabilna tożsamość i idempotencja, brak regresji
bezpieczeństwa i powiadomień, porównanie świeżych unikalnych ofert
i pokrycia profili przy uzgodnionym budżecie. Priorytety są propozycją,
nie zgodą na wdrożenie. Kolejny audyt: 15F.3A.5 Freelancehunt.

#### 15F.3A.5 - Freelancehunt: przygotowanie odbioru

Audyt statyczny i odczytowy zakończony. Dostawca wyłączony, brak
historii projektów i rezerwacji. Nie traktować jako awarii.

- FH-01 (P1 przed aktywacją): potwierdzić aktualny kontrakt API v2,
  uprawnienia konta, warunki dostępu i limity; token wyłącznie
  w istniejącym mechanizmie sekretów. Osobna zgoda na próbę HTTP.
- FH-02 (P1): potwierdzić taksonomię skillIds i dobrać wariant
  Java/backend, integracje/automatyzacja, SQL i QA. Nie zgadywać ID,
  nie odpytywać taksonomii dla każdego projektu. Zachować GLOBAL,
  LEGACY i istniejące limity; nie tworzyć zapytań per profil bez pomiaru.
- FH-03 (P1): zweryfikować istniejące testy offline oraz regresję
  budżetu projektu, dostępności, wygaśnięcia, Plus/personal,
  nieznanych flag, deduplikacji, restartu i Retry-After.
  Sprawdzić wszystkie trasy powiadomień, także ponowną ocenę
  i dostawę po upływie terminu. Nie obchodzić ograniczeń dostępu.
- FH-04 (P1): uzgodnić odrębne kryteria ekonomiczne projektu
  (budżet, zakres, szacowany nakład pracy, koszty, waluta).
  Nie stosować minimum pensji etatowej do budżetu projektu,
  nie wyliczać stawki godzinowej bez wiarygodnych godzin.
  ProposalCount jako informacja, nie automatyczne wykluczenie.
- FH-05 (P2): po spełnieniu powyższych warunków i osobnej zgodzie
  wykonać ograniczony odbiór API, następnie kontrolowany import
  i ocenę. Zacząć od jednej strony i maks. 10 projektów jako
  proponowanego budżetu próby; nie zwiększać obecnych limitów.
  Mierzyć unikalne dostępne projekty, kompletność, dopasowanie
  i zasoby QNAP. W razie problemu pozostawić dostawcę wyłączonego.

Odbiór: potwierdzony dostęp, poprawne mapowanie i izolacja od etatów,
brak ujawnienia sekretów, brak dostawy niedostępnych projektów,
testy offline i kontrolowany pomiar produkcyjny. Bez automatycznego
składania ofert. Priorytety i budżet próby są propozycją.
Kolejny audyt: 15F.3A.6 LinkedIn.

#### 15F.3A.6 - LinkedIn i wspólne mechanizmy Gmail

Audyt odczytowy i statyczny: 339 leadów, 137 Java, 23 Java junior/mid.
Wysoki potencjał 09B, bez potwierdzenia aktualności i pełnych wymagań.
Kanonizacja i tożsamość 339/339 poprawne strukturalnie. Zachować
istniejące limity, kursory i klucze deduplikacji.

- LI-01 (P1, 09B): zweryfikować dozwolony dostęp do pełnych opisów
  i wykorzystać istniejący wzorzec handoff NFJ. Nie zakładać
  dostępności API ani automatycznego pobierania stron LinkedIn.
  Odbiór: kontrolowana próbka z pełnym opisem, pochodzeniem,
  zachowaną tożsamością i oceną; brak obejścia ograniczeń dostępu.
- LI-02 (P1, 09B): kolejka weryfikacji junior/mid, nieokreślony
  seniority, senior+; uwzględnić aktualność, geografię i wszystkie
  aktywne profile. Nie odrzucać nieznanej lokalizacji. Podział
  budżetu enrichment wymaga osobnego uzgodnienia.
- LI-03/04 (P1, 10B.R/09B): regresje polskich oznaczeń remote/hybrid,
  krajowego remote vs EU/EOG/EMEA, trybu nieznanego i onsite.
  Reuse Geography, nie tworzyć osobnego silnika LinkedIn.
- LI-05 (P1): na zanonimizowanych fixture HTML potwierdzić przyczyny
  braków metadanych i NO_LEADS. Rozszerzyć selektory tylko dla
  potwierdzonych formatów; zachować walidację nadawcy, URL i limity.
  Nie zakładać, że wszystkie braki są odzyskiwalne.
- GM-01 (C11A): przy zgodnym ID i URL import uzupełnia brakującą
  firmę i lokalizację. Zachowuje tytuł i wcześniej zapisane wartości.
- GM-02 (C11A): osobne liczniki kolizji ID/URL, zmian tytułu,
  sprzeczności firmy i lokalizacji oraz odrzuconych grup kart.
  Kilka sprzeczności jednego leada daje jeden konflikt w bilansie.
- GM-03 (C11A): V29 wiąże obserwację z leadem i kluczem wiadomości.
  Pierwszy i ostatni czas obserwacji dotyczą importu. Historyczne daty
  pozostają nieznane. Sama obserwacja nie potwierdza dostępności oferty.
- GM-04 (P2): trwałe statystyki per namespace i wersja parsera,
  bez zmiany istniejących hashy i bez zapisywania prywatnych
  treści wiadomości. Historyczne nieprzypisane rekordy pozostawić
  nieznane. Porównać liczniki z logami.
- GM-05 (P2): zmierzyć zaległości, czas pełnego skanu, NO_LEADS
  według potwierdzonych formatów, limity i koszt API. Dopiero
  potem rozważyć konfigurowalność limitów. Zachować pojedynczy
  worker, osobne kursory, Retry-After i istniejące testy.

Priorytety proponowane. Szczegóły schematu, dostęp zewnętrzny,
budżet prób i polityka zmian metadanych do osobnej akceptacji.
C11A obejmuje migrację V29. C11B (GM-04, GM-05) zaimplementowane offline.
V30 zapisuje namespace i format NO_LEADS dla nowych wyników. Widok
gmail_import_stats grupuje wiadomości według namespace, wersji parsera,
wyniku i formatu. Nie przypisujemy źródła historycznym wpisom.
Raport pokazuje koszt HTTP, limity, stan bieżącej strony, szacunek
pozostałych wyników i czas pełnego skanu razem z przerwami między wznowieniami.
Do odbioru po wdrożeniu pozostaje porównanie przyrostów z logami
i pomiar na rzeczywistej kolejce. Limity bez zmian. Szczegóły w EMAIL-INGESTION.md.
Kolejny audyt: 15F.3A.7 JustJoinIT.
 
#### 15F.3A.7 - JustJoinIT

66 leadów, 25 Java, kompletne podstawowe metadane. 75 pobrań
NO_LEADS w 15 przebiegach, brak nowych leadów. Próbka EML zawiera
4 oferty zgodne strukturalnie z parserem v1, wszystkie obecne w bazie.
Ten odczyt poprzedza wynik C01 z 20.12.2026.

- JJ-01 (C01) zakończone z udokumentowanymi ograniczeniami. Kontrola
  parsera i ścieżki Gmail format=full zwróciła cztery oczekiwane slugi
  na zanonimizowanym materiale. Skan produkcyjny doszedł do końca
  i usunął kursor. Wszystkie 11 wiadomości pobranych po zakończeniu skanu
  miało wynik PARSED. Przyczyny historycznych NO_LEADS nie ustalono
  dla wszystkich przypadków. [Wynik C01](DEPLOYMENT.md#c01---diagnostyka-justjoinit).
- JJ-02 (P1, warunkowe): wznowić po potwierdzeniu problemu w aktualnych
  alertach ofertowych. Naprawić wyłącznie potwierdzony problem,
  zachować walidację URL, nadawcy, limity i obsługę starszych formatów.
- JJ-03 (P1, warunkowe): po naprawie zaplanować wersjonowanie parsera,
  odzyskanie NO_LEADS, zgodność kursora i idempotencję; zachować historię,
  nie usuwać rekordów ani nie zwiększać limitów bez pomiaru GM-05.
  Priorytetem są aktualne oferty pracy, na które kandydat może jeszcze
  aplikować. Obsługa historycznych szablonów wyłącznie w celu odzyskania
  starych ogłoszeń jest poza bieżącym zakresem.
- JJ-04 (P1, 09B): pełne opisy przez potwierdzony dozwolony dostęp,
  reuse wzorca handoff NFJ; zachować tożsamość slugów.
- JJ-05 (P1, 10B.R): regresje Medior, konflikt Senior w tytule/Mid
  w metadanych, języki w tytule, Krakow/Kraków; najpierw sprawdzić
  istniejące mechanizmy, nie zakładać braków bez testu.
- JJ-06 (P1, 09B): rozważyć dodatkowe metadane alertu (salary, waluta,
  tryb, umowa, seniority, days-left, kategoria slug) jako obserwacje
  do priorytetyzacji. Nie utożsamiać preferencji alertu z ofertą,
  nie wymyślać okresu/podstawy wynagrodzenia ani daty publikacji.
  Test braku pensji, sprzecznego seniority, powtórzenia i aktualizacji
  obserwacji, zachować UNVERIFIED_INCOMPLETE do pełnej weryfikacji.
  Wspólny model z GM-01/03, bez osobnego silnika dopasowania.

Priorytety proponowane. Nie zatwierdzono migracji, zmian limitów ani
naprawy dekodowania. Kolejny audyt: 15F.3A.8 No Fluff Jobs.

#### 15F.3A.8 - No Fluff Jobs

Audyt odczytowy zakończony. 207 leadów, 10/10 pobranych wiadomości
PARSED, 10/10 slugów rzeczywistego alertu w bazie. Jeden handoff.
Brak podstaw do przebudowy importera lub zwiększenia limitów.

- NFJ-01 (P1, 09B): rozwijać istniejący NfjLeadHandoff po potwierdzeniu
  dozwolonego dostępu do pełnych opisów. Zachować tożsamość, pochodzenie,
  idempotencję, historię i ochronę powiadomień. Najpierw kontrolowana próbka,
  bez masowego importu i bez obejścia ograniczeń dostępu.
- NFJ-02 (P1, 09B, JJ-06, GM-01/03): wspólne opcjonalne metadane alertów,
  salary-label jako surowa obserwacja i zwalidowana kwota/waluta.
  Obsłużyć przedział, pojedynczą kwotę i nieujawnione zarobki.
  Nie zakładać umowy, okresu ani netto/brutto; nie porównywać
  nieporównywalnych kwot z minimum UoP. Zachować UNVERIFIED_INCOMPLETE.
- NFJ-03 (P1, 10B.R/09B): wiele miast, aliasy, available remotely,
  and also remotely; nie utożsamiać miasta z trybem pracy ani
  dostępnością geograficzną. Reuse Geography.
- NFJ-04 (P1, 10B.R): regresja Mid/Senior jako alternatywnego poziomu,
  nie automatycznego wykluczenia; sprawdzić istniejący mechanizm przed
  zmianą. Zachować regresję Mindbox i niezależną ocenę roli.
- NFJ-05 (P1): zanonimizowane fixture HTML z 10 kartami, tracking/direct,
  kwotami, brakiem pensji, wieloma miastami, remote, powtórzeniami
  i konfliktem. Zachować testy v1->v2, kursora i walidacji URL.
  Nie publikować surowych wiadomości ani prywatnych identyfikatorów.
- NFJ-06 (P2, GM-04/05): mierzyć unikalne leady, kompletność metadanych,
  pokrycie pełnymi opisami, aktualność, ocenę i dostawę osobno.
  Nie traktować PARSED jako potwierdzenia dopasowania.

Odbiór: testy offline, stabilne ID, poprawne opcjonalne metadane,
brak regresji importu i powiadomień, kontrolowana próbka 09B po zgodzie.
Priorytety proponowane; bez zatwierdzenia migracji lub zmian limitów.
Kolejny audyt: 15F.3A.9 Indeed.

#### 15F.3A.9 - Indeed

- IND-01 (P1, 09B): opcjonalne wynagrodzenie z walutą, jednostką,
  surowym dowodem i informacją o możliwym szacunku portalu.
  Nie zakładać umowy ani brutto/netto. Reuse NFJ-02/JJ-06/GM-03.
- IND-02 (P1): względny wiek ogłoszenia względem daty alertu,
  nie dokładna data publikacji. Test wartości chwilowych, dni,
  braków i powtórnych obserwacji.
- IND-03 (P1, 09B): dozwolony dostęp do pełnych opisów, reuse handoff,
  stabilna tożsamość i pochodzenie, kontrolowana próbka po zgodzie.
- IND-04 (P2): diagnoza NO_LEADS na rzeczywistych formatach,
  bez utożsamiania licznika z błędami parsera.
- IND-05 (P2): zanonimizowane fixture 19 kart i innych potwierdzonych
  formatów, wynagrodzenia, daty względne, braki, duplikaty i konflikty.
  GM-01/02 wspólne, bez osobnej implementacji dla Indeed.

#### 15F.3A.10 - Kolejność pakietów po audycie źródeł

Audyt podstawowy 15F.3A.1-10 zakończony. Odbiór jakości i implementacja
pozostają otwarte. Poniżej historyczna propozycja z audytu.
Aktualną kolejność określa plan [WorkDone 1.0](#workdone-10).

1. Kontrakt regionalny Jooble i daty REM-01. Diagnostyka JJ-01 zakończona.
   Nie blokować całej ścieżki 09B przez oczekiwanie na Remotive.
2. 08A.R1 i Jooble: podział 50/50, pojedyncze frazy, wspólne limity,
   deduplikacja i testy wielocyklowe. Zachować GLOBAL/RSS/LEGACY.
3. 10B.R: ekstrakcja wymagań, roli, seniority, geografii, języków,
   alternatyw i wynagrodzenia. Regresje Mindbox, Jobicy, JJIT/NFJ.
4. 09B równolegle z 2-3: NFJ jako pierwszy odbiór handoff,
   następnie LinkedIn, JustJoinIT i Indeed. Kolejność
   zależy od potwierdzonego dostępu, nie od samej liczby leadów.
   GM-01/02/03 i wspólne opcjonalne metadane; bez osobnych silników.
5. JOB-A, RSS-05 w C20 i naprawy Remotive w niezależnych małych PR.
   JOB-B, szersze feedy, RemoteOK i Freelancehunt dopiero po pomiarze
   oraz osobnym uzgodnieniu dostępu i budżetu.
6. 15F.6: kontrolowana ponowna ocena aktualnych ofert, preview przed
   zapisem, bez masowego requeue i odblokowywania powiadomień.
7. 10A/10C: wspólna etykietowana próbka, pomiar całego lejka,
   rozdzielenie wyników MAIN i pozostałych profili. 11C.2: CV
   i Discord po potwierdzeniu jakości oraz bezpieczeństwa dostawy.

Odbiór każdego pakietu: deterministyczne testy offline, regresja
istniejących kontraktów i historii, CI, następnie osobno zatwierdzona
próba produkcyjna. Mierzyć unikalne oferty, kompletność, świeżość,
dostępność z Polski, pokrycie profili, poprawność oceny, dostawę,
HTTP i zasoby QNAP. Dla Gmail dodatkowo lead -> pełny opis ->
ocena -> dostawa; dla API puste odpowiedzi, duplikaty, planowe
pominięcia i awarie oddzielnie. Nie gwarantować liczby ofert.
Nie zwiększać limitów ani dodawać portali bez wykazanej luki.
P0 źródła oznacza pilność diagnozy/naprawy w jego zakresie,
nie bezwzględną kolejność biznesową. Brak wspólnej etykietowanej
próbki uniemożliwia ranking skuteczności dostawców.

Następny etap analizy: 15F.4 - projekt napraw ekstrakcji wymagań,
z wykorzystaniem dowodów 15E i audytu źródeł. Bez programowania.

#### 15F.4.1-2 - Normalizacja tekstu i słownik technologii (projekt 10B.R)

Analiza statyczna wdrożonego commitu 1b1c1940. Bez wykonania testów.
OfferText ogranicza surowy opis do 24000 znaków, 180 fragmentów,
800 znaków na fragment; pomija urwane bloki i zachowuje znaczniki
limitów. OfferRequirements oznacza pominięcia w sekcji obowiązkowej
jako niejednoznaczne; ograniczenia blokują fallback roli z treści.
- TXT-01 (P1): zmierzyć wpływ HTML na limit surowego opisu.
- TXT-02/03 (P0): bezpieczna segmentacja niezależnych wymagań,
  zachować zakres alternatyw, negacji, nawiasów i nagłówków.
  Nie promować urwanego tekstu do wymagania.
- TXT-04 (P1): diagnostyka pominięć bez logowania pełnych opisów.
- TXT-05 (P0): regresja limitów, HTML/plain text, instrukcji w treści
  i redakcji w istniejących ścieżkach zewnętrznych. Bez zwiększania
  limitów lub dodatkowych wywołań AI bez pomiaru.

MatchingVocabulary pl-en-v5: brak osobnych identyfikatorów Angular,
Vaadin, Nx, NgRx, Oracle, PL/SQL, Bitbucket, SonarQube, ELK, IBM MQ,
Liquibase, Feign, AWS, Azure, GCP, Terraform, LLM, ChatGPT, Gemini.
Słownik wyszukiwania profili nie jest słownikiem oceny.
JAVA_VERSION wymaga prefiksu java/jdk dla każdej wersji, nie zachowuje
semantyki plusa. Przewidywania statyczne, nie wyniki testów.
- VOC-01 (P0): dodać aliasy potwierdzone ofertami Mindbox i profilami
  Java/Full Stack/Integration, rozszerzać pozostałe na podstawie
  dowodów, nie masowo. Test granic słów i najdłuższych aliasów.
- VOC-02 (P0): Java 8 or 17, Java 8/11/17, Java 17+, JDK 21,
  zakresy i niejednoznaczne zapisy; nie redukować do pierwszej wersji.
  Ustalić reprezentację i zgodność oceny CV przed implementacją.
- VOC-03 (P0): zachować rozróżnienie exactSkill i relatedSkill.
  Pokrewieństwo nie dowodzi spełnienia wymagania obowiązkowego.
  Nie zakładać zgodności wersji bez jawnej reguły i dowodu.
- VOC-04 (P1): wersjonowanie słownika i regresja ekstrakcji ofert,
  faktów kandydata, rekomendacji CV i historycznych ocen.
  Nie nadpisywać historii ani aktywować ponownej oceny automatycznie.
- VOC-05 (P1): negatywne testy Java/JavaScript, SQL/PL/SQL,
  React/React Native, krótkich aliasów JS/TS, wersji i kontekstu.
  Zmierzyć wpływ limitu 96 trafień przed zmianą.

Odbiór: rozszerzenie istniejących testów OfferRequirementsTest
i testów dopasowania; niezależne wymagania zachowane nawet przy
nierozpoznanej części zdania, niejednoznaczność jawna, brak nowych
fałszywych hard exclusions. Bez nowego silnika i bibliotek.
Następny krok 15F.4.3: obowiązkowe, preferowane i alternatywne
wymagania, w tym przypadek groups == null z oferty Mindbox.

#### 15F.4.3 - Obowiązkowość, alternatywy i niezależne wymagania

Analiza statyczna OfferRequirements z wdrożonego 1b1c1940.
Model Skill.alternatives reprezentuje koniunkcję płaskich grup OR,
nie dowolne zagnieżdżone wyrażenia. groups == null przerywa
przetwarzanie klauzuli przed zapisem doświadczenia i stopnia
wykształcenia; języki są przetwarzane wcześniej. Podobne wczesne
continue występują przy niejednoznaczności języka i lokalnych
modyfikatorach. Nie przenosić zapisu przed continue mechanicznie:
najpierw ustalić niezależność dowodów i zakres alternatywy.
- REQ-01 (P0): zachować niezależne, jednoznaczne wymagania mimo
  nieobsługiwanej części klauzuli; regresja Mindbox, TXT-02/03,
  VOC-02. Nie zamieniać gałęzi OR na obowiązkowe AND.
- REQ-02 (P0): zachować REQUIRED/PREFERRED/UNSPECIFIED,
  obowiązki i kontekst projektu oddzielnie. Nie promować samej
  listy technologii ani poziomu technologii do hard gate.
- REQ-03 (P0): zakres negacji i lokalnych modyfikatorów commercial,
  professional, practical, production, advanced. Zachować
  niejednoznaczność sprzecznych dowodów; nie usuwać niezależnych faktów.
- REQ-04 (P1): kanonizacja grup OR, deduplikacja powtórzeń i
  pierwszeństwo jawnego wymagania nad preferencją. Sprawdzić limit
  24 grup: addSkill pomija nowe grupy po limicie bez jawnego sygnału
  w tym miejscu. Raportować niekompletność obowiązkowych wymagań.
- REQ-05 (P1): nie rozszerzać modelu na dowolne drzewa logiczne
  bez potwierdzonych przypadków i osobnej decyzji. Złożone alternatywy
  nierozstrzygnięte, bez hard exclusion na podstawie pojedynczej gałęzi.

Odbiór offline: Java AND Spring Boot; Kafka OR RabbitMQ;
Java or Kotlin, and Spring Boot; Java and (Kafka or RabbitMQ);
(Java and Spring Boot) or (Python and Django); Java 8 or 17
z niezależnym doświadczeniem i językiem; required vs nice-to-have;
negacja, powtórzone listing rows, lokalne modyfikatory, 25 grup.
Sprawdzić nie tylko ekstrakcję, lecz Qualification, routing INSTANT
i rekomendację CV. Nierozpoznana obowiązkowa część pozostaje review,
nie dowodem niespełnienia. Zachować istniejące testy i historię.
Nie wykonano testów ani zmian aplikacji. Priorytety proponowane.

#### 15F.4.4 - Doświadczenie zawodowe i technologiczne

Analiza statyczna RequirementEvidence, OfferRequirements, Qualification
i ApprovedEvidence z wdrożonego 1b1c1940. Zachować zaakceptowane fakty,
scalanie nakładających się okresów, przedziały niepewności dat,
ograniczenie do asOf i niesumowanie niedatowanych deklaracji z
okresami zatrudnienia. Sam okres pracy z wymienioną technologią
wyznacza górną granicę możliwej ekspozycji, nie potwierdzony staż.
- EXP-01 (P0): rozszerzyć PL/EN formy czasu: liczby słowne, rok/roku,
  ułamki, odwrócona kolejność i working with. Nie zaokrąglać w górę
  dowodu kandydata; jawnie ustalić konwersję wymagań na miesiące.
- EXP-02 (P0): zachować niezależny staż przy złożonych klauzulach
  (REQ-01, Mindbox), zakres technologii i roli, alternatywy vs AND.
  ApprovedEvidence.duration dla technologii obecnie pomija requestedRoles;
  nie przypisywać stażu z innej roli bez dowodu.
- EXP-03 (P1): rozróżnić commercial/professional/project/educational/
  transferable/unspecified oraz practical/hands-on (obecnie mapowane
  na TRANSFERABLE). Ustalić semantykę bez automatycznego uznawania
  projektów lub kursów za komercyjne doświadczenie.
- EXP-04 (P1): projektowy staż wyłącznie z zaakceptowanego dowodu
  czasu i zakresu; obecnie Project daje praktyczne skills bez miesięcy.
  Nie wyprowadzać stażu z dat repozytorium lub całego czasu projektu.
  Nie zmieniać aktywnego profilu kandydata w ramach analizy.
- EXP-05 (P1): zweryfikować politykę experienceShortfallMonths:
  obecnie zmienia reason, nie stan ani score; niedobór obowiązkowy
  blokuje INSTANT, ale sam nie jest hard exclusion. Ustalić oczekiwania
  przed zmianą. Maksimum wymagania obecnie nie jest używane w ocenie;
  nie interpretować typowego zakresu jako zakazu większego stażu.
- EXP-06 (P1): testy okresów nakładających się, dat częściowych,
  ongoing, przyszłych dat, nieznanego czasu technologii, alternatyw,
  równoważności, jawnego niedoboru i braku dowodu. Zachować
  SUPPORTED/UNKNOWN/CONTRADICTED i odnośniki do faktów.

Odbiór: 3 lata = 36 miesięcy, 2-4 lata = 24-48, 1,5 roku = 18,
6 miesięcy komercyjnych, 3 lata pracy nie dowodzą 3 lat Java,
18+12 z 6 miesiącami wspólnymi = 24; brak dowodu nie oznacza zera.
Weryfikacja ekstrakcji, Qualification, INSTANT i CV na istniejących
testach i zanonimizowanych fixture. Bez zmian wag scoringu, schematu,
profilu i historii w ramach tego projektu analitycznego.
Nie uruchomiono testów; priorytety i polityki są propozycją.

#### 15F.4.5 - Seniority

Analiza statyczna RequirementEvidence.roleLevel z wdrozonego 1b1c1940.
Dowody: metadane, tytul, jawne etykiety LEVEL_LABEL i LEVEL_OPTIONS.
Nie skanuje dowolnych wzmianek o poziomie czlonkow zespolu.
Zachowac rozroznienie jawnych alternatyw i sprzecznych dowodow.
Wczesniejsza probka 184 ocen: 109 UNKNOWN, 62 konflikty; liczniki
nie sa miara bledow parsera, moga sie nakladac.
- SEN-01 (P0): odczytowa probka konfliktow i UNKNOWN z zachowaniem
  rewizji, zrodla, tytulu, metadanych i jawnych etykiet. Nie przypisywac
  przyczyny bez dowodu. Bez masowej ponownej oceny.
- SEN-02 (P0): kontekstowe rozpoznanie Medior, Stanowisko: Mid,
  polskich odmian i etykiet potwierdzonych w ofertach. SSR,
  Semi-Senior i Associate wymagaja dowodow znaczenia; bez globalnego
  mapowania Associate na Junior. Test Mid Market Account Executive,
  Associate Director, Senior Clinical Research Associate.
- SEN-03 (P0): jawne Junior/Mid i Mid/Senior vs sprzecznosc
  metadanych z tytulem. Zachowac REVIEW_REQUIRED dla konfliktu,
  nie wybierac automatycznie wygodniejszego zrodla.
- SEN-04 (P1): oddzielic poziom roli od stazu, technologii i poziomu
  znajomosci umiejetnosci; nie wnioskowac seniority tylko z lat.
- SEN-05 (P1): regresja aktywnej polityki v4: Junior/Mid accepted,
  unknown ELIGIBLE, jawna alternatywa z Mid dopuszczona,
  potwierdzony Senior EXCLUDED, konflikt REVIEW_REQUIRED.
  Sprawdzic Qualification i routing INSTANT bez zmiany polityki.

Przypadki rzeczywiste: Mindbox z etykieta Mid, JJIT Medior,
NFJ Mid/Senior, Jobicy Databento L1 z metadanymi Senior i 2 latami
(nie dowodzi konfliktu ani poziomu Junior), Indeed SSR.
Odbior: testy PL/EN, negatywne konteksty, jawne alternatywy,
sprzeczne zrodla, brak danych; zachowac historie i wersjonowanie.
C08 - SEN-01-05. Wykorzystano ustalenia 15G bez ponownego odczytu.
Medior i Stanowisko: Mid dają MID. Mid Market, Semi-Senior, SSR
i Associate same nie wskazują poziomu. Junior/Mid i Mid/Senior
pozostają alternatywami. Szersza lista nie usuwa konfliktu tytułu
z metadanymi. Testy obejmują politykę v4, Qualification i blokadę
INSTANT przy konflikcie lub wykluczeniu.

#### 15F.4.6 - Języki i wykształcenie

Analiza statyczna LanguageRequirements, CandidateFact, Qualification,
RequirementEvidence i OfferRequirements z wdrożonego 1b1c1940.
Parser języków obsługuje PL/EN/DE; fluent/biegły mapuje na C1,
a płynny nie ma jawnego aliasu. Qualification.language może wykluczyć
przy potwierdzonym niższym poziomie obowiązkowym. Model UNKNOWN
oznacza również brak określonego minimum, co nie jest tym samym
co nierozpoznany poziom. Native jest obecnie uporządkowany ponad C2.
- LNG-01 (P0): zachować jawne CEFR, opisową biegłość i brak poziomu
  jako odrębne dowody; nie przypisywać fluent automatycznie C1.
  Ustalić reprezentację i zgodność historii przed implementacją.
- LNG-02 (P0): lokalne przypisanie języka i poziomu, alternatywy,
  zakresy B2/C1, niezależne wymagania mimo niejednoznaczności
  (REQ-01). Nie zamieniać OR na AND ani poziomu na hard gate
  bez potwierdzonego znaczenia.
- LNG-03 (P1): aliasy PL/EN i dodatkowe języki według ofert,
  spójność normalizacji faktów kandydata i CV; odróżnić native
  od certyfikowanego C2. Test sprzecznych faktów i limitu 8 języków.
- EDU-01 (P0): rozpoznanie jawnego degree or equivalent experience
  oraz konkretnego stażu zastępczego, negacji i preferencji.
  Zachować politykę degreeSubstitution i nie uznawać automatycznie
  projektu, kursu lub nieukończonych studiów za dyplom.
- EDU-02 (P1): Qualification.degree sprawdza ukończenie i rangę,
  nie kierunek; rozpoznać wymagany kierunek, dziedziny pokrewne
  tylko na podstawie jawnego dowodu, tytuł inżyniera i odpowiedniki.
  Nie tworzyć hard exclusion za sam brak dyplomu.
- EDU-03 (P1): testy ukończone/nieukończone/w trakcie/unknown,
  jawny zamiennik 3 lat, ogólna równoważność bez kryteriów,
  różne kierunki, limit 4 stopni, sprzeczności i historia.

Odbiór: English B2, fluent English, płynny angielski, German B2,
English B2 or German B2, B2/C1, native vs C2, brak i konflikt
dowodów; Mindbox fluent English; degree preferred/required,
no degree required, degree or 3 years software development,
Computer Science degree. Sprawdzić ekstrakcję, Qualification,
routing INSTANT i CV. Nie zmieniać aktywnych faktów kandydata,
wag scoringu, polityki ani schematu w ramach analizy.
Testy niewykonane; priorytety i reprezentacja opisowej biegłości
pozostają propozycją. Następny etap 15F.4.7 - rozpoznawanie roli.

#### 15F.4.7 - Rozpoznawanie roli i stosowalność profilu

Analiza statyczna RoleRecognition i ProfileApplicability z 1b1c1940.
Rozpoznanie roli korzysta z tytułu, wymagań, obowiązków i metadanych.
Zachować rozróżnienie testów sprzętu i software, kontekstu klienta
frontendowego, treningu modeli i integracji AI, tekstu niezwiązanego
z rolą oraz ochronę przed instrukcjami w treści.
176 NO_APPLICABLE_PROFILE z wcześniejszej próbki config3/candidate1
nie jest liczbą błędów rozpoznania; aktywność profili była inna.
- ROLE-01 (P0): regresja ogólnych tytułów Software Developer,
  Java Software Engineer i Application Support & Modernisation.
  Doprecyzowanie na podstawie dowodów obowiązków i technologii,
  nie pojedynczej wzmianki Java. Powiązać z TXT/VOC/REQ.
- ROLE-02 (P0): odróżnić backend wyłącznie innego stacku od jawnej
  alternatywy Java lub inny stack i wymagań łączonych. Obecne
  OTHER_BACKEND jest zbiorem wzorców, nie pełnym modelem alternatyw;
  Python bez nazwy frameworka nie jest osobnym wzorcem tego zbioru.
  Nie uznawać samego Java w kontekście za dowód roli Java.
- ROLE-03 (P1): zweryfikować fallback dodatkowych profili:
  pojedyncze dopasowanie keywords/required/preferred może wystarczyć
  do applicability przy nierozpoznanej roli. Test SQL, API, CRM
  w obcych rolach. Nie usuwać zabezpieczenia braku fallbacku
  JAVA_BACKEND/FULL_STACK/FREELANCE_DEVELOPER.
- ROLE-04 (P1): uzgodnić zakres FULL_STACK (obecnie obejmuje
  FRONTEND_DEVELOPER), rozdzielić Java full stack od samego frontendu.
  Nie zmieniać mapowania ani konfiguracji bez decyzji.
- ROLE-05 (P1): testy wieloról, Implementation Specialist w dwóch
  profilach, AI Engineer vs AI Evaluation vs Integration/Automation,
  QA software vs hardware, freelance vs employment. Zachować
  możliwość wielu ocen i odrębne dopasowanie kompetencji.
- ROLE-06 (P1): diagnostyka przyczyn NO_APPLICABLE_PROFILE:
  brak roli, wyłączony profil, target, inny backend, brak fallbacku.
  Kontrolowana próbka z wcześniejszych ocen i nowych leadów dopiero
  po pełnym opisie; bez masowego requeue i nowych wywołań AI.

Odbiór: rozszerzyć RoleRecognitionTest i testy AssessmentEngine
oraz CV; przypadki Mindbox Java Angular, GitLab Senior Python,
Databento L1, techniczny product manager, Junior Java Software
Engineer, Application Support & Modernisation. Oczekiwania dla
niepełnych leadów pozostają hipotezami do weryfikacji pełnego opisu.
C08 - ROLE-01-06. Przy wsparciu aplikacji do rozpoznania backendu
potrzebny jest dowód pracy nad nim. Testy API i sama znajomość Javy
nie wystarczą. Backend wymagający wyłącznie Pythona pomija JAVA_BACKEND.
Testy rozróżniają alternatywę i łączne wymaganie Javy i Pythona.

Przy nierozpoznanej roli dodatkowy profil może dopasować pełny,
wielowyrazowy tytuł z keywords bez rozpoznanej technologii.
Samo SQL, API lub CRM nie wystarczy. Reguły OTHER_INCOME bez zmian.
Newsweek 1992 zachowuje rolę FRONTEND_DEVELOPER w profilu FULL_STACK.
Test CV sprawdza pierwszeństwo CV frontendowego przy zgodnych kompetencjach.

NO_APPLICABLE_PROFILE może wynikać z braku dowodów roli, wyłączonego
profilu, typu zlecenia, innego stacku lub braku dopasowania po tytule.
Przypadki sprawdzono offline. Bez przypisywania przyczyn historycznym
ocenom na podstawie samego statusu.
Priorytety proponowane. Następny etap 15F.4.8 - geografia i tryb pracy.

#### 15F.4.8 - Geografia i tryb pracy

C09 - 10B.R-D wykonano offline na podstawie 15F.4.8 i 15G.
Nowe oceny używają structured-v11 i pl-en-v8. Profil v4, progi,
format JSON i historia ocen pozostają bez zmian.

- Zgodne zakresy kandydata Europe i Poland dają Poland. Rozłączne
  lub częściowo pokrywające się listy krajów wymagają weryfikacji.
- Jobicy i Remotive przekazują zakres kandydata. Headquarters w RSS
  opisuje firmę. Lokalizacja z karty NFJ w Gmailu służy do prezentacji
  oferty. Sama nie potwierdza kraju kandydata ani adresu biura.
- Limity dotyczą dni. Wizyty mają osobną jednostkę. Proporcja 80/20
  wymaga kierunku i jawnej liczby dni w tygodniu lub miesiącu.
  Bez pełnych dni parser nie zaokrągla wyniku.
- Opcjonalne spotkanie nie usuwa obowiązkowych dni. Początkowy
  onsite nadal podlega ocenie według v4. Tryb docelowy pozostaje
  w faktach oferty. Konflikt fully remote z obowiązkowymi dniami
  blokuje INSTANT.
- Not fully remote i not 100% remote wykluczają pełną zdalność.
  Przy ogólnym REMOTE hybrydę potwierdza jawna deklaracja hybrydy
  lub obowiązek pracy w biurze. Bez takiego dowodu tryb pozostaje
  UNKNOWN. No office attendance required nie wymusza hybrydy.

Ustalenia diagnostyki przed C09

Analiza statyczna Geography z wdrożonego 1b1c1940. Zachować osobne
employerLocation, candidateLocation, officeLocation, zakresy ISO/EU/
EEA/Europe/EMEA, negacje, alternatywy trybów, jednostki DAYS/VISITS,
limity miast i jawne REVIEW_REQUIRED. Konfiguracja v4 bez zmian.
- GEO-01 (P0): rozróżnić zgodne zawężenie zakresu od sprzeczności.
  evaluateScope traktuje różne kompletne zbiory jako konflikt,
  także Europe i Poland. Ustalić semantykę źródeł i koniunkcji;
  nie zastępować automatycznie wszystkich konfliktów przecięciem.
- GEO-02 (P0): zachować pochodzenie lokalizacji w mapperach i 09B.
  Siedziba firmy nie jest miejscem pracy kandydata. Regresja
  Jobicy/Remotive, RSS Headquarters i leadów Gmail.
- GEO-03 (P0): obsługa jawnego maksimum dni (up to/do), minimum,
  zakresów i proporcji 80/20 tylko z określonym kierunkiem i podstawą.
  Nie zakładać pięciodniowego tygodnia bez dowodu. Mindbox jako
  przypadek regresyjny. Zachować nieporównywalność wizyt i dni.
- GEO-04 (P1): lokalny zakres optional/not required i obowiązkowych
  warunków; attendance obecnie odrzuca całą linię z OPTIONAL.
  Rozdzielić warunki wariantu hybrydowego i wspólne warunki.
- GEO-05 (P1): zachować osobno początkowy onsite, docelowy tryb,
  relokację, podróże i wymagania strefy czasowej. Obecnie initial
  wymusza ONSITE, strefa czasowa daje review. Nie zmieniać polityki
  akceptacji bez uzgodnienia.
- GEO-06 (P1): testy granic limitu tygodniowego, zakresu 2-4 dni,
  miesięcznych dni/wizyt, wielu biur i aliasów miast, sprzecznych
  źródeł, braku danych, pracy zdalnej z PL i wykluczenia PL.
  Łódź bez limitu nie oznacza automatycznej akceptacji braku danych.

Odbiór: Worldwide/EU/EMEA z PL, US only, Europe excluding Poland,
Europe + Poland jako zgodne zawężenie przy potwierdzonym zakresie,
Warsaw 3 dni vs 4 dni, 2-4 dni review, Łódź bez limitu,
nieznana obecność, opcjonalne spotkanie i obowiązkowe dni w jednej
klauzuli, 80/20 z i bez kierunku, remote z obowiązkowym biurem.
Zachować istniejące zabezpieczenia i testy eligibility oraz routing.
Nie wykonano testów ani zmian aplikacji, konfiguracji i produkcji.
Priorytety proponowane; semantyka zawężenia i proporcji do uzgodnienia.
Następny etap 15F.4.9 - wynagrodzenie.

#### 15F.4.9 - Wynagrodzenie

C10 - 10B.R-E wykonano offline na podstawie 15F.4.9 i 15G.
Nowe oceny używają structured-v12 i pl-en-v8. Profil v4, progi,
wagi i historia ocen pozostają bez zmian.

- SAL-01. Parser odróżnia pola dostawcy, deklarację pracodawcy,
  tekst i budżet projektu. Niepełne dane ATS pozwalają sprawdzić
  kolejne źródła. Uzupełnienie wymaga zgodnej kwoty i zgodnych
  warunków. Premie i udziały nie są pensją.
- SAL-02. W zapisie 10-15k przyrostek dotyczy obu granic.
  Parser obsługuje od/do i from/to. Sam znak dolara nie określa
  waluty. Szacunek nie potwierdza minimum.
- SAL-03. Kwotę roczną dzielimy przez 12. Stawka godzinowa lub
  dzienna wymaga jawnej liczby godzin lub dni w regule, a część
  etatu także zgodnej proporcji. WEEKLY pozostaje bez przeliczenia.
- SAL-04. Dla porównywalnej kwoty maksimum poniżej minimum daje
  EXCLUDED, zakres przecinający minimum REVIEW_REQUIRED, a dolna
  granica od minimum ELIGIBLE. Brak kwoty pozostaje ELIGIBLE
  z nieznanym dowodem. Minimum UoP dotyczy tylko tej umowy.
- SAL-05. Budżet Freelancehunt pozostaje osobną kwotą projektu.
  Parser nie wylicza z niego stawki godzinowej.
- SAL-06. Regresje offline obejmują 09B, mappery, Jobicy, ATS,
  NFJ, Indeed, alternatywy UoP/B2B, VAT, kursy, niepełny etat,
  Eligibility, INSTANT i odczyt historycznego JSON.

Ustalenia diagnostyki przed C10

Analiza statyczna RemunerationParser i SalaryEligibility z 1b1c1940.
Zachować rozróżnienie contract/basis/VAT/period/currency/workload,
alternatywy, pochodzenie kwoty, kurs i datę kursu. Brak wynagrodzenia
pozostaje ELIGIBLE zgodnie z aktywną polityką; nie oznacza spełnienia
minimum. Nie zmieniać progów ani preferencji.
- SAL-01 (P0): zweryfikować pierwszeństwo źródeł. listingRemuneration
  tworzy Range bez basis/VAT; niepuste employerPosting.compensation
  zwraca MISSING przed analizą innych pól. Nie uzupełniać braków
  niezgodną kwotą ani zgadywać brutto/netto. Testy 09B i mapperów.
- SAL-02 (P0): formaty PL/EN, 10-15k (obecnie różne przyrostki
  odrzucane), widełki, od/do, alternatywy UoP/B2B, szacunki,
  sprzeczności i limity klauzul. Sam symbol dolara nie dowodzi USD.
- SAL-03 (P1): zachować porównywalność okresów; annual /12,
  hourly/daily tylko przy jawnej podstawie czasu. WEEKLY obecnie
  nieprzeliczany na MONTHLY. Ustalić konwencję przed rozszerzeniem.
  Nie zakładać 160 godzin ani pełnego etatu bez polityki.
- SAL-04 (P0): regresja minimum, widełek przecinających próg,
  nieznanych granic, braku reguły dla kontraktu i wielu alternatyw.
  Brak reguły nie jest dowodem spełnienia minimum UoP.
  Rozróżnić MISSING/PARTIAL/INVALID i estimated w diagnostyce.
- SAL-05 (P1): freelance budget oddzielnie od pensji; bez
  przeliczenia na stawkę godzinową bez potwierdzonego nakładu,
  podstawy i waluty. Nie ustalać minimum B2B/freelance bez decyzji.
- SAL-06 (P1): test kursów brakujących, przyszłych i przeterminowanych,
  części etatu, VAT, alternatyw i routing INSTANT. Bez nowych usług
  kursowych ani wywołań AI w ramach naprawy ekstrakcji.

Odbiór: porównywalna kwota poniżej minimum EXCLUDED, zakres
przecinający minimum REVIEW_REQUIRED, dolna granica spełniająca
minimum ELIGIBLE; brak kwoty ELIGIBLE z nieznanym dowodem.
Testy NFJ/Indeed (szacunki i brak podstawy), Jobicy, projekty
Freelancehunt, dane strukturalne i tekst. Bez zmian produkcji.
Następny etap 15F.4.10 - testy regresyjne.

Uzupełnienie 15F.4.8 (GEO-06): FULLY_REMOTE wykrywa konflikt
z obowiązkowymi dniami, lecz sam nie dodaje REMOTE; test jawnej
deklaracji fully remote w środku zdania, negacji i kontekstu.

#### 15F.4.10 - Macierz regresji i odbiór napraw ekstrakcji

Inwentaryzacja metod testowych wdrożonego 1b1c1940:
AssessmentEngineTest 29, OfferRequirementsTest 28,
EligibilityEvaluatorTest 23, QualificationTest 15,
SalaryEligibilityTest 12, ProfileApplicabilityTest 12,
RoleRecognitionTest 9, ApprovedEvidenceTest 8.
Razem 136 metod oznaczonych adnotacjami testowymi w ośmiu klasach,
w tym parametryzowane; nie pomiar coverage, liczba wywołań ani wynik wykonania.
Rozszerzać istniejące testy, nie dublować ich bez potrzeby.

- REG-01 (P0): TXT/VOC/REQ/EXP/LNG/EDU w OfferRequirementsTest,
  QualificationTest i ApprovedEvidenceTest. Zachować istniejące
  AND/OR, negacje, limity, ochronę instrukcji, scalanie okresów
  i niepewność dat. Dodać niezależne fakty w złożonej klauzuli.
- REG-02 (P0): SEN/GEO w EligibilityEvaluatorTest; SAL w
  SalaryEligibilityTest i FreelanceEligibilityTest. Granice,
  brak danych, sprzeczności, alternatywy, pochodzenie i jednostki.
- REG-03 (P0): ROLE w RoleRecognitionTest i ProfileApplicabilityTest.
  Aktywne/wyłączone profile, target, Java vs inny stack, wielorole,
  słabe sygnały i fallback. Nie zmieniać polityki bez uzgodnienia.
- REG-04 (P0): AssessmentEngineTest: pełny przepływ dowodów,
  applicability, eligibility, qualification, scoring i routing.
  Brak dowodu nie jest potwierdzeniem ani automatycznym odrzuceniem.
  Nie promować nierozstrzygniętego obowiązkowego wymagania przez
  semantic score. Zachować blokady ręczne i emergency.
- REG-05 (P0): przypadki regresji Mindbox, Databento L1, GitLab
  Python, Logz.io Java/Kotlin, JJIT Medior, WWR Headquarters,
  Indeed estimated, Freelancehunt budget. Zanonimizowane fixture,
  jawne oczekiwane fakty i niepewność; nie przypisywać etykiety
  trafności na podstawie samego tytułu. Bez live API.
- REG-06 (P1): CvRecommendationTest i notificationPostgresTest:
  zgodność dowodu z konkretną rewizją CV, brak wymyślonych faktów,
  aktualność oceny i zachowanie blokad dostarczenia. Bez wysyłki.
- REG-07 (P0): odtworzyć regresję na aktualnym main przed poprawką,
  lokalnie uruchomić testy adekwatne do zmienionego kodu i potrzebne
  kontrole kompilacji. Przy zmianach persystencji, migracji lub
  współbieżności odpowiednie testy izolowanej PG17. Zadania
  aiBudgetPostgresTest, notificationPostgresTest, gmailIndeedPostgresTest,
  bootJar i postgresFixtures stosować zgodnie z zakresem; pełny test
  i standardowy build Docker w CI. Nie powtarzać zaliczonych kontroli
  bez zmiany kodu. offlineMatchingEvaluation i semanticHashBenchmark
  porównać z baseline 15F.0 przy identycznym corpus/config/asOf,
  w zakresie zmiany lub odbioru zintegrowanego; nie traktować syntetycznej
  próbki jako pomiaru realnej trafności. Osobno offlineRealMatchingEvaluation
  po przygotowaniu niezależnych danych i validateIndependentInputs.
- REG-08 (P0): kryterium odbioru każdej paczki: istniejące testy
  przechodzą, nowe testy potwierdzają oczekiwane fakty i wynik,
  brak nowych błędnych hard exclusions w uzgodnionych fixture,
  brak utraty niezależnych obowiązkowych wymagań, brak dodatkowych
  wywołań AI, brak zmian historii i polityki bez zgody.
  Raportować różnice wyników, nie wymagać identycznych score dla
  naprawionych przypadków. Testy integracyjne na izolowanej PG17.

Nie uruchomiono testów w tym etapie. Inwentaryzacja nazw metod
nie potwierdza pełnego pokrycia asercjami; Codex ma przeczytać
istniejące testy przed rozszerzeniem. Priorytety proponowane.
Bez kodowania, migracji, requeue, zmian produkcji i powiadomień.
Następny etap 15F.4.11 - konsolidacja dokumentacji.

#### 15F.4.11 - Konsolidacja pakietów wykonawczych 10B.R

Projekt ekstrakcji 15F.4.1-10 zakończony. Szczegóły i przypadki
odbioru pozostają w tych sekcjach; poniższa kolejka przypisuje
zadania do pakietów, nie tworzy drugiej listy napraw. Status:
do implementacji po uzgodnieniu; brak zmian w kodzie i aktywnej
konfiguracji. Punkt odniesienia 1b1c1940, przed pracą sprawdzić main
i istniejące PR, aby nie powielać już wykonanych zmian.

| Pakiet | Identyfikatory | Cel i zależności |
| --- | --- | --- |
| 10B.R-A | TXT-01-05, VOC-01-05, REQ-01-05 (R1/R4/R6) | Normalizacja, słownik i niezależność klauzul; fundament B/C. Najpierw odtworzyć Mindbox. |
| 10B.R-B | EXP-01-06, LNG-01-03, EDU-01-03 (R2/R5) | Wykonano offline w C07. Zakres stażu, języki i wykształcenie bez zmiany polityki kwalifikacji. |
| 10B.R-C | SEN-01-05, ROLE-01-06 (R3) | Wykonano offline w C08 z regresją C06-C07. |
| 10B.R-D | GEO-01-06 | Wykonano offline w C09. Lokalizacja kandydata, tryb pracy i obecność w biurze. |
| 10B.R-E | SAL-01-06 | Wykonano offline w C10. Źródła kwoty, porównywalność i alternatywy wynagrodzenia. |

Kolejność A -> B/C -> D/E jest proponowana; D/E mogą być niezależne
po uzgodnieniu wspólnego kontraktu tekstu i metadanych. Wydzielić
mniejsze PR, jeżeli zadanie łączy zmianę reprezentacji danych
z oceną lub dotyczy kilku mapperów. Nie rozpoczynać kilku zmian
tego samego parsera równocześnie. REG-01-08 są wspólnymi kryteriami
każdego pakietu, a nie osobnym dużym PR z powielonymi testami.
SEN-01 i ROLE-06 wykorzystują ustalenia 15G. GEO-02 i SAL-01 uzgodnić z 09B
oraz mapperami dostawców, bez osobnego mechanizmu dla portali.
GEO-06 obejmuje również przypadek FULLY_REMOTE z 15F.4.9.

Minimalny zakres lokalnej regresji (z katalogu backend, Gradle
wrapper; nazwy klas potwierdzone w 1b1c1940):

- A: OfferRequirementsTest, QualificationTest, RoleRecognitionTest,
  AssessmentEngineTest; wspólne testy zgodności słownika z CV
  i faktami kandydata, jeśli zmienia się ich normalizacja.
- B: OfferRequirementsTest, QualificationTest, ApprovedEvidenceTest,
  AssessmentEngineTest, CvRecommendationTest.
- C: RoleRecognitionTest, ProfileApplicabilityTest, EligibilityEvaluatorTest,
  AssessmentEngineTest, CvRecommendationTest.
- D: EligibilityEvaluatorTest, FreelanceEligibilityTest,
  AssessmentEngineTest i testy zmienionych mapperów.
- E: SalaryEligibilityTest, FreelanceEligibilityTest,
  AssessmentEngineTest i testy zmienionych mapperów.

Przykład selekcji dla A:
`./gradlew test --tests '*OfferRequirementsTest' --tests '*QualificationTest' --tests '*RoleRecognitionTest' --tests '*AssessmentEngineTest'`.
Dopasować listę do faktycznego diffu. Nazwy zadań offline i PG
potwierdzone w backend/build.gradle.kts: REG-07. Nie uruchamiać
liveTest ani importów Gmail jako regresji parsera. Pełny test i build
Docker w CI; po zmianach danych odpowiednie izolowane testy PG17.
Nie czekać na CI w pętli. Nie scalać ani nie wdrażać bez polecenia.

Przed zmianą zachowania:

- Od C10 zapis `8-12k PLN` daje 8000-12000 PLN i status PARTIAL.
  Umowa, podstawa i okres pozostają nieznane. Konwencja WEEKLY
  oraz nakład pracy freelance pozostają do uzgodnienia.
- Ogólny tytuł Software Developer i pojedyncza wzmianka Java nie
  dowodzą roli backend; ROLE-01 ma wymagać dodatkowego dowodu,
  a ROLE-04 nie zmieniać obecnego zakresu FULL_STACK bez decyzji.
- Jawny mierzalny zamiennik dyplomu (np. 3 lata doświadczenia)
  ma już regresję. EDU-01 rozszerza przypadki ekstrakcji i nie
  znosi ochrony przed nieudokumentowanym stażem.
- VOC-02, LNG-01 i EXP-03: uzgodnić reprezentację wersji, opisowej
  biegłości i praktycznego doświadczenia z Qualification oraz
  zatwierdzonymi faktami, bez automatycznych zmian historii.
- EXP-05: tolerancja niedoboru stażu pozostaje decyzją o polityce,
  nie naprawą parsera. Nie zmieniać bramek i wag scoringu.
- GEO-01: przecięcie zakresów tylko dla dowodów opisujących
  kompatybilne ograniczenia; GEO-03: brak automatycznego przeliczenia
  80/20 bez potwierdzonego kierunku i podstawy czasu.
- Brak danych, nierozpoznana treść i potwierdzona sprzeczność pozostają
  różnymi stanami. Nie zmieniać decyzji o powiadomieniach ani domyślnie
  odblokowywać ofert do INSTANT.

Odbiór zintegrowany:

1. Fixture z REG-05 służą do reprodukcji błędów, nie są niezależną
   próbą jakości. Dla każdej wskazać źródło dowodu, oczekiwane fakty,
   niepewność, applicability, eligibility i qualification.
2. Porównać baseline 15F.0 na identycznych danych, osobno mierzyć
   utracone wymagania, błędne wykluczenia, brak stosowalnego profilu,
   rekomendacje i routing. Zachować rozdzielenie MAIN i pozostałych.
3. Niezależny odbiór 10A/10C wymaga nowych, etykietowanych, aktualnych
   pełnych opisów, nie samych tytułów i nie fixture użytych do naprawy.
   15F.6: preview ponownej oceny z różnicami przed osobną zgodą na zapis.
4. 09B można projektować równolegle; odbiór scoringu pełnych opisów
   po ich pozyskaniu i naprawie ekstrakcji. 11C.2 pozostaje osobnym
   odbiorem rekomendacji CV i dostawy.

Nie wykonano testów aplikacji ani pomiarów produkcyjnych. Ponownie
policzono adnotacje testowe ośmiu klas: 136, nie 135; poprawiono
inwentaryzację 15F.4.10 oraz REG-07 zgodnie z AGENTS.md.
Kolejny etap analizy 15F.5 - pozyskiwanie pełnych treści ofert
z leadów Gmail w ramach 09B. Bez obchodzenia ograniczeń dostępu,
bez masowego pobierania i bez zmian produkcji.

#### 15F.5.1 - Istniejący handoff i stan kolejki 09B

Analiza statyczna wersji 1b1c1940 oraz zapisanych wyników 19 grudnia.
Flyway V28 potwierdzono wcześniej na QNAP. Nie wykonano teraz odczytu
produkcji, żądań do portali ani testów aplikacji.

V25: email_alert_lead ma klucz (provider_namespace, external_id),
unikalny canonical_url, tytuł, firmę, lokalizację i stały stan
UNVERIFIED_INCOMPLETE. Brak dat, relacji do konkretnej wiadomości,
pełnego opisu i statusu dostępności. processed_at wiadomości nie jest
datą publikacji ani datą obserwacji konkretnego leada. JdbcEmailAlertStore
pod blokadą tożsamości rozpoznaje konflikt, istniejącą ofertę i duplikat;
nie aktualizuje metadanych istniejącego leada, nie wiąże go z rewizją
i nie potwierdza kompletności opisu. Licznik EXISTING_OFFER nie oznacza
pełnej treści. Zachować historię V25, deduplikację i wersje parserów.

V28: nfj_lead_handoff jest osobnym potwierdzeniem (namespace, ID,
request_sha256, offer_id, offer_revision, CREATED/EXISTING, created_at).
NFJ zachowuje stan leada nawet po handoff. GmailLeadPreview (lokalny
entry point w test sources) grupuje tytuły przez LeadProfilePreview
i aktywne profile albo prywatny plik. Nie uruchamia scoringu.
Czyta wszystkie UNVERIFIED_INCOMPLETE, bez wyłączenia potwierdzeń
handoff, nie sortuje po świeżości; ContentBlock wynika z dostawcy,
nie z próby na ogłoszeniu. Nie traktować podglądu jako kolejki pracy.

Historyczna próbka: 763 wiersze V25 (LinkedIn 280, Indeed 210,
NFJ 207, JJIT 66), 188 z Java w tytule, 136 bez jawnego Senior+.
Jeden zapis V28 (Mindbox, NFJ) powiązany z ocenioną rewizją; nie jest
to miara automatycznego pokrycia. Nie zakładać, że 762 pozostałe
wiersze nie mają odpowiednika w ofertach. Nie znamy wieku ani
aktualności leadów i nie mamy etykiety ich trafności.

Istniejąca ścieżka NFJ:

1. Użytkownik potwierdza publikację i przekazuje opis do
   POST /api/admin/offers/gmail/nofluffjobs/{externalId}/handoff.
   Owner token, no-store, limit JSON 64 KiB; sourceUrl/sourcePlatform
   nie mogą być nadpisane, tożsamość z V25.
2. ManualOfferRequest normalizuje opis (limit 24000 znaków wejścia);
   hasFullDescription wymaga 48 liter lub cyfr. To próg techniczny,
   nie dowód pełności, aktualności ani zgodności opisu z publikacją.
3. NfjLeadHandoff pod transakcyjną blokadą tożsamości tworzy
   JobOfferRecord z provenance PROVIDER; korzysta z TechStackExtractor,
   OfferEnricher i JdbcOfferStore.observeVerifiedLead. Domyślna
   lokalizacja oferty może pochodzić z leada, ale nie jest tym samym
   co jawne employerLocation lub candidateLocation w SourceMetadata.
4. CREATED tworzy PENDING z możliwością zwykłego routingu. EXISTING
   wiąże bieżącą rewizję przy tym samym opisie i zgodnej tożsamości,
   bez zmiany jej pozostałych pól, oceny i dostawy. Inna treść,
   również uzupełnienie pustego opisu, daje konflikt. Ten sam
   znormalizowany request odtwarza receipt po restarcie; zmiana
   requestu nie tworzy kolejnej rewizji.
5. Ocena przez zwykły claimPending/STRUCTURED_V1 i istniejący outbox.
   Handoff nie jest wywołaniem scoringu w HTTP ani gwarancją Discord.
   Zapis nowej oferty może uruchomić normalne powiadomienia; nie
   traktować produkcyjnego POST jako niewinnego preview.
   Zwykły manual import ma odrębną provenance i blokadę dostawy.

NfjLeadHandoffPostgresTest (tag gmail-postgres) obejmuje restart,
współbieżność, konflikt tożsamości, zmieniony replay, rollback,
walidację opisu i zachowanie ścieżki manual. Nie wykonano tych
testów ponownie. Mindbox potwierdza zapis i ocenę v3, nie odbiór
v4, dostawy ani jakości ekstrakcji (REG-05/10B.R).

- HAND-01 (P0, GM-04/NFJ-01): najpierw metryka rzeczywistej kolejki
  read-only: rozłączne klasy receipt / istniejąca zgodna tożsamość
  bez receipt / konflikt / brak odpowiednika. W receipt rozróżnić
  bieżącą i historyczną rewizję, status oceny i pełność niezależnie.
  Nie zmieniać stanu V25 ani automatycznie kolejkować.
- HAND-02 (P0, 09B): wspólny kontrakt przekazania zweryfikowanej
  treści dla czterech źródeł, per-namespace walidacja ID/URL.
  Zachować kompatybilny endpoint NFJ i receipt V28; ewentualna
  migracja po projekcie, bez niszczenia historii. Nie rozszerzać
  ogólnego regex NFJ na inne namespace.
- HAND-03 (P0, 10B.R/GM-03): potwierdzenie pełnej, aktualnej
  publikacji i dozwolonego pochodzenia opisu poza progiem długości.
  Zachować brak danych, osobną geografię, daty i metadane; nie
  uzupełniać opisem ze snippet ani generować wymagań przez AI.
  Sprawdzić kolejność ustawienia tytułu i ekstrakcji technologii
  (obecnie toOffer wywołane przed zastosowaniem fallbacku tytułu).
- HAND-04 (P0): projekt jawnego przekazania poprawionego opisu
  lub uzupełnienia istniejącej rewizji (osobny kontrakt od replay).
  Przypięcie expectedRevision, walidacja tożsamości, nowa rewizja
  tylko dla zmiany, zachowanie historii, decyzji i blokad. Nie
  usuwać zabezpieczenia konfliktu z obecnego handoff.
- HAND-05 (P0, REG-06): testy istniejącego kontraktu, nowej ścieżki,
  prywatności, braku dodatkowej oceny przy replay i braku drugiego
  powiadomienia, także przy historycznej lub już ocenionej rewizji.
  Izolowana PG17, gmailIndeedPostgresTest i notificationPostgresTest
  zgodnie z diffem. Bez wysyłki do produkcyjnego Discord.

#### 15F.5.2 - Dozwolone źródło treści i tożsamość publikacji

Punkt odniesienia: EMAIL-INGESTION.md 09B.23-26, wcześniejszy audyt
źródeł 15F.3A i kod EmployerCareersProvider/EmployerBoardClient.
Nie przeprowadzono nowej weryfikacji warunków dostępu w tym etapie.
Zgodnie z istniejącym kontraktem GmailLeadPreview blokuje automatyczne
pozyskiwanie dla wszystkich czterech portali; najpierw potwierdzić
aktualne uprawnienia. Sam publiczny URL, robots.txt lub dostępność
odpowiedzi HTTP nie ustanawiają zgody na systematyczne pobieranie.
Nie używać sesji zalogowanej, obchodzenia CAPTCHA, proxy ani
nieudokumentowanych endpointów do obejścia ograniczeń.

Dwie ścieżki do dalszego projektu:

- Ręczne sprawdzenie konkretnego leada i przekazanie dozwolonego,
  pełnego opisu z zachowaniem tożsamości. NFJ stanowi istniejący
  wzorzec, dostęp do pozostałych źródeł ocenić osobno. Bez ręcznego
  kopiowania masowych zbiorów.
- Zatwierdzona tablica karier pracodawcy (Greenhouse, Lever, Ashby)
  lub oficjalna integracja partnerska w jej dozwolonym zakresie.
  Reuse klienta, parserów, rejestru tablic i limitów. Automatyczna
  korelacja dopiero po uzyskaniu jednoznacznego powiązania lead-ATS.

W próbie 09B.24 dwa boardy Greenhouse zwróciły 66 publikacji, ale
nie potwierdzono ani jednej zgodności tożsamości z 162 leadami.
Jedna para miała zgodną firmę i tytuł (także kraj); pozostała
niejednoznaczna. Nie rejestrować aliasu ani wstawiać opisu wyłącznie
na podstawie podobieństwa tytułu, firmy, miasta czy embeddingu.
Nie utożsamiać niezależnego importu ofert pracodawcy z odzyskaniem
leadów. ID i URL ATS oraz portalu mają różne przestrzenie nazw.

EmployerCareersProvider wymaga włączonego dostawcy i gotowej
tablicy z accessConfirmed, stosuje rezerwację okna poll oraz
istniejący budżet do 6 tablic, 12 żądań i 150 wyników na przebieg.
EmployerBoardClient buduje URI ze stałych origin ATS, maksymalna
odpowiedź 4 MiB. Nie przenosić hosta ani URL z Gmail do klienta.
Wzbogacanie leadów nie powinno dublować odpytywania tablic ani
omijać ich cooldown. Nie aktywować dostawcy ani zmieniać limitów.

- ACCESS-01 (P0, 09B): dla każdego źródła i tablicy udokumentować
  zakres dostępu, dozwolone przechowywanie, jednoznaczny ID/URL,
  źródło zgody i sposób wycofania. Brak potwierdzenia = brak HTTP.
  Integracje partnerskie wymagają osobnego uzgodnienia.
- ACCESS-02 (P0): jawne powiązanie konkretnego leada z publikacją
  ATS po dowodzie (np. potwierdzony link rekrutacyjny lub mapowanie
  dostarczone przez pracodawcę); nie przypisywać ID ATS bez dowodu.
  Zgodność słaba to propozycja do ręcznej weryfikacji, nie zapis.
  Osobno zachować tożsamości źródeł i pochodzenie treści, nie
  scalać sprzecznych właścicieli URL. Reuse OfferIdentity i
  istniejące mechanizmy rewizji/aliasów po sprawdzeniu kontraktu.
- ACCESS-03 (P1): rozróżnić aktywną publikację, jawnie zamkniętą,
  niedostępną treść, brak uprawnień, przejściowy błąd i nieustaloną
  tożsamość. Brak wyniku przy niepełnej liście lub limitach nie
  dowodzi zamknięcia oferty. Zachować cooldown i ograniczenia
  pobierania, bez nieskończonych retry i bez logowania opisów.
- ACCESS-04 (P1): offline fixture dla prawidłowej pary, zbieżnych
  tytułów, innych miast/ID, zamknięcia, niepełnej listy, niedostępu,
  konfliktów i zmiany opisu. Bez prawdziwych tokenów i prywatnych
  wiadomości w Git.

Priorytet proponowany: NFJ jako odbiór istniejącej ścieżki,
pozostałe portale dopiero po potwierdzonym dostępie i tożsamości.
Nie wymuszać pełnej automatyzacji kosztem ograniczeń źródeł.
HAND/ACCESS rozwijają GM-04, NFJ-01, IND-03 i 09B, nie zastępują
zadań parserów i nie wymagają nowego systemu matching.

Kolejny etap 15F.5.3 - projekt kolejki pozyskania i pilotażu.
Ustalić liczebność po deduplikacji, świeżość lub jej brak,
priorytet aktywnych profili, budżety, wznawianie, obserwowalność
i warunki odbioru bez zmian produkcyjnych.

#### 15F.5.3 - Kolejka pozyskania, budżety i pilotaż 09B

Analiza statyczna wersji 1b1c1940. Nie wykonano nowych pomiarów QNAP.
Dotyczy pracy nad leadami, nie harmonogramu pobierania Gmail ani
kolejki oceny ofert. Nie wprowadzać brokera, osobnego procesu ani
nowego silnika scoringu w tym zakresie.

Rozdzielenie pracy na trzy etapy:

1. Podgląd odczytowy i selekcja (HAND-01). Dla ustalonej migawki
   policzyć unikalne leady po kluczu namespace/ID, rozłączne klasy
   tożsamości, dostęp i podstawę priorytetu. Nie pobierać opisów,
   nie wywoływać scoringu ani aktualizować stanu w podglądzie.
2. Pozyskanie tylko z zatwierdzonego źródła oraz potwierdzenie
   treści, aktualności i powiązania (ACCESS-01-04, HAND-03).
   Na początku ręcznie; automatyczna kolejka dopiero po pilotażu
   i uzgodnieniu kontraktu. Nie przetwarzać całej bazy historycznej.
3. Handoff pod istniejącą blokadą tożsamości (HAND-02/04/05).
   Do istniejącego pipeline trafia dopiero zweryfikowany opis.
   Ocena i dostawa są niezależnymi etapami z własnymi limitami.

- QUE-01 (P0): read-only raport rozłącznych klas:
  RECEIPT_PRESENT, IDENTITY_CONFLICT, EXISTING_WITHOUT_RECEIPT,
  NO_KNOWN_OFFER. Przy receipt osobno sygnalizować konflikt
  aktualnego właściciela, rewizję historyczną i brak aktualnej oceny;
  nie zliczać ponownie tego samego leada w klasach głównych.
  Sprawdzać zarówno offer_provider_identity (namespace/ID), jak
  i wszystkie offer_url_alias z canonical_url, także starsze aliasy.
  JdbcOfferStore.inspectIdentity woła current z FOR UPDATE;
  nie używać tej metody w transakcji READ ONLY ani nie brać blokady
  zapisu w raporcie. Współdzielić reguły rozstrzygania tożsamości
  (w tym provenance MANUAL i namespace pracodawcy), ale oddzielić
  odczyt migawki od weryfikacji pod blokadą przed handoff.
  Samo złączenie na URL nie wystarcza do ustalenia zgodności.
  Użyć REPEATABLE READ READ ONLY jak GmailLeadPreview, paginacji
  z deterministycznym kluczem, agregatów bez opisów. Podsumowanie
  musi się sumować do liczby leadów w tej samej migawce. Nie
  zakładać aktualności wyniku przy kolejnym zapisie.
- QUE-02 (P0, GM-03): przechowywać osobno datę pierwszej/ostatniej
  obserwacji leada i datę publikacji tylko gdy znana, pochodzenie
  oraz precyzję. Wymaga projektu rozszerzenia persystencji importu.
  Nie nadawać historycznym wierszom daty migracji, processed_at
  wiadomości ani nowego czasu jako daty publikacji. Duplikat
  potwierdza obserwację, nie zmianę opisu; nie zmieniać historii V25.
  Jawne braki i daty względne (IND-02) pozostają niepewne. Dopóki
  nie ma pomiaru dat, nie nazywać rankingu kolejką najświeższych.
- QUE-03 (P0): priorytet zainteresowania bez scoringu na leadzie.
  Reuse LeadProfilePreview (TITLE_SIGNAL, NO_ENABLED_PROFILE,
  TITLE_EXCLUDED, DIFFERENT_ROLE, INSUFFICIENT_TITLE_EVIDENCE)
  i effective settings aktywnych profili. Uwzględnić wszystkie
  wyniki roli, nie tylko dopasowanie Java. PRELIMINARY_INTEREST
  nie oznacza eligibility ani rekomendacji. Jeśli lead ma sygnał
  dla MAIN i dodatkowego profilu, jest jedną pozycją; przypisać
  do MAIN na potrzeby planu i zachować oba profile w podglądzie.
  Proponowany podział miejsc 50/50 między MAIN i pozostałe
  zainteresowania inspirowany 08A.R1, nie jest dotychczasową
  decyzją dla 09B. Wewnątrz puli rotacja profili i dostawców,
  jawna świeżość przed nieznaną tylko przy porównywalnym dowodzie,
  najstarsza gotowa próba i stabilny klucz. Wolne miejsca mogą
  przejść do drugiej puli; przy nieparzystym budżecie wyrównywać
  udział kolejnych przebiegów. Dodatkowo mała osobna kontrola
  NEEDS_INFORMATION/OTHER, by ocenić utracone szanse, nie usuwać
  tych leadów na podstawie tytułu. Przeplanować niepodjęte pozycje
  po zmianie aktywacji konfiguracji; nie liczyć ponownie
  zakończonych receipt i nie zmieniać oceny z historii.
- QUE-04 (P0): dostęp, tożsamość i gotowość są osobnymi wymiarami
  od priorytetu. Do próby automatycznej tylko po potwierdzonym
  dostępie i powiązaniu, bez aktywnego cooldown i bez konfliktu.
  Brak dostępu/powiązania lub aktualności kieruje do ręcznej
  weryfikacji, nie retry HTTP. Potwierdzone zamknięcie wyłącza
  z bieżącej pracy, ale nie usuwa leada ani historii. Przejściowy
  błąd zapisuje reason i następne dopuszczalne okno. Nie zamieniać
  braku z niepełnej listy w potwierdzone zamknięcie. Nowa
  obserwacja nie odblokowuje automatycznie konfliktu, zakazu
  dostępu ani wcześniejszych decyzji użytkownika.
- QUE-05 (P1, dopiero automatyzacja): minimalna trwała ewidencja
  pracy per lead (klucz, status próby, reason, attempts, next_at,
  reservation token/expiry, wersja planu i odniesienie do dowodu)
  po osobnym uzgodnieniu schematu. Nie przebudowywać stałego stanu
  V25 i nie powielać receipt V28 ani tabel kolejki ofert.
  Atomowa rezerwacja, krótka transakcja, HTTP poza transakcją,
  zakończenie tylko dla aktualnego tokena i ponowna walidacja
  dostępu/tożsamości. Wznowienie po awarii bez podwójnego zapisu;
  po wygaśnięciu lease sprawdzić receipt przed ponowieniem.
  Nie obiecywać exactly-once HTTP przy awarii i nie liczyć
  ponownych prób jako nowych leadów. Reuse wzorca claimPending
  i trwałego poll window, nie wywoływać claimPending dla leadów.
  Nie trzymać nieograniczonej kolejki w pamięci ani zwiększać
  liczby workerów na QNAP bez pomiarów.

Budżety i odpowiedzialność:

- GmailAlertImporter: 25 ID na stronę, do 2 stron i 5 prób FULL
  na źródło/przebieg. GmailImportScheduler ma jeden worker,
  chroni równoległe tick/manual i obsługuje Retry-After (retryAt
  w pamięci). To limity odczytu wiadomości, nie opisów ofert.
  Nie zwiększać ich w ramach 09B. Nie przenosić cooldown wyłącznie
  w pamięci do nowej trwałej kolejki.
- EmployerBoardPollStore już rezerwuje okna tablic, zapisuje
  rotation_offset, respektuje blokadę origin i trwałe Retry-After.
  EmployerCareersProvider: do 6 tablic, 12 żądań, 150 wyników
  na przebieg. Wspólna rezerwacja i licznik HTTP dla normalnego
  odkrywania i wzbogacania. Jedno pobranie tablicy może obsłużyć
  wiele potwierdzonych relacji; nie odpytywać jej per lead.
  Nie rozliczać jednego HTTP jako wielu żądań ani nie uważać
  jednego zapytania z wieloma leadami za wiele rezerwacji.
  Nie dokładać 12 żądań z kolejki do 12 żądań dostawcy.
- Pierwsza próba automatyczna, wyłącznie po osobnej zgodzie:
  proponowany limit do 2 zatwierdzonych tablic i 2 rzeczywistych
  żądań HTTP łącznie, jeden wykonawca, bez dodatkowego retry
  w tym przebiegu, nie więcej niż 5 leadów do weryfikacji treści.
  To limity pilotażu, nie zmiana konfiguracji ani gwarancja liczby
  wyników. Rezerwacje wspólne z providerem; przy braku
  potwierdzonych relacji lub prawa dostępu limit rzeczywisty 0.
  Priorytet respektowania Retry-After nad lokalnym harmonogramem.
  Przy 401/403 wstrzymać źródło do wyjaśnienia, przy 429 odroczyć
  origin; obsługa transport/5xx z ograniczoną liczbą prób
  (propozycja maks. 3 łącznie, warunki do zatwierdzenia), bez
  permanentnych błędów w pętli. Nie używać ogólnego 15-minutowego
  cap circuit breaker do skrócenia jawnego Retry-After.
- Ocena: istniejący claimPending ma partię 32, do 3 prób i
  10-minutową rezerwację w 1b1c1940, własne ograniczenia dostawy.
  Nie zwiększać partii, nie omijać limitów AI, nie uruchamiać
  osobnego scoringu podczas pozyskania ani blokować istniejącej
  kolejki oczekujących pełnych ofert. Gdy rośnie zaległość ocen
  lub stan zasobów nie jest bezpieczny, odroczyć nowe handoff.
  Konkretne progi zaległości i zużycia zasobów dopiero z pomiaru.
- Nie włączać kolejnego harmonogramu produkcyjnego na tym etapie.
  Najpierw ręczny kontrolowany przebieg, istniejące statusy,
  pomiar czasu i zasobów. Praca nie może blokować wspólnego
  schedulera ani trzymać połączenia do bazy podczas HTTP.

- QUE-06 (P0): mierzyć oddzielnie stan kolejki i lejek dla
  określonej kohorty unikalnych leadów (snapshot/asOf, źródło,
  aktywacja konfiguracji). Liczba receipt, odpowiadające aktualne
  rewizje, konflikty, brak odpowiednika; brak dostępu, ręczna
  weryfikacja, znana/nieznana świeżość. Dalej: zaplanowane,
  podjęte unikalne leady, próby HTTP, błędy/kody/cooldown,
  zweryfikowane aktualne pełne opisy, CREATED/EXISTING/replay,
  unikalne rewizje, CURRENT/STALE/NONE ocen, wynik i faktyczne
  dostawy. Rozdzielić lead, lead-próbę, żądanie, ofertę, rewizję
  i wiadomość; receipt EXISTING/replay nie jest nową ofertą.
  Przy mierzeniu trafności denominator to niezależnie ocenione
  pełne opisy, nie wszystkie tytuły. Raportować MAIN i pozostałe,
  udział leadów bez danych i bez dostępu, nie liczyć ich jako
  błędów scoringu. Bez treści, prywatnych URL, tokenów i danych
  aplikacyjnych w logach. Zmierzyć AI requests/cache, czas, CPU,
  RAM i zaległość ocen przed, podczas i po próbie; nie przedstawiać
  pomiaru punktowego jako maksimum.

#### 15F.5.4 - Kolejność odbioru 09B i bramki

Projekt do uzgodnienia, żadnego zapisu produkcyjnego w 15F.5.
W C12-Lite wykorzystać tylko odczyt i selekcję. Odbiór pozyskiwania
opisów dotyczy C12-C16 po 1.0.

1. Odczytowa inwentaryzacja aktualnej bazy i migawki v4 (QUE-01),
   bez HTTP i zmian. Sprawdzić również receipt historyczne,
   brak opisu w istniejących ofertach i aktualność partii ocen.
   Dopiero wtedy podać liczbę pozycji oczekujących na wzbogacenie.
2. Proponowana próbka do 10 leadów: do 5 MAIN i do 5 pozostałych
   zainteresowań, z aktywnych profili i bez potwierdzonej kompletnej
   rewizji, plus osobna kontrola do 2 tytułów niejednoznacznych.
   Najpierw sam podgląd; zapisać powód wyboru, nie wykonywać
   HTTP automatycznie. NFJ technicznie pierwszy ze względu na
   istniejący endpoint; trafność na podstawie pełnej treści.
   Bez wymuszania równych pul, jeżeli brak kandydatów.
3. Offline: odtworzyć pełny opis NFJ na zanonimizowanej fixture,
   walidacja, CREATED, replay po restarcie i EXISTING, konflikt,
   rollback, brak powtórnej oceny/dostawy. Nie duplikować testów
   NfjLeadHandoffPostgresTest. Rozszerzyć GmailLeadPreviewTest,
   GmailLeadPreviewPostgresTest o klasy tożsamości bez zapisu,
   aktualną konfigurację, daty i priorytety; dla automatyzacji
   wykorzystać GmailImportSchedulerTest jako wzorzec równoległych
   wywołań i EmployerCareersProviderTest dla limitów, rotacji,
   częściowych odpowiedzi i dostępu. Testy lease, restartu,
   współbieżności, replay, konfliktów i wspólnego poll/HTTP
   dopiero jeśli powstaje trwała kolejka. REG-07 i izolowana PG17.
4. Po zgodzie: jedna rzeczywista, dostępna publikacja NFJ bez
   receipt i zgodnej pełnej oferty, z ręcznie potwierdzonym opisem.
   Najpierw preview bez zapisu, ocenić kompletność i wersję
   konfiguracji; scoring odbierać po 10B.R. Przed POST wyjaśnić,
   że CREATED może uruchomić zwykłą dostawę Discord; jeśli nie
   ma zgody na taką dostawę, pozostać przy offline/preview.
   Po zapisie sprawdzić rewizję, status oceny i replay. Oczekiwane
   201 CREATED i 200 replay z tymi samymi identyfikatorami, bez
   dodatkowej rewizji. Jeśli 200 EXISTING nie liczyć nowej oferty.
   Nie wymuszać INSTANT, nie zmieniać progów.
5. Odbiór dostawy tylko gdy ocena kwalifikuje się do zwykłej trasy:
   właściwe powiązanie outbox/item, SENT i wiadomość Discord.
   Przy braku kwalifikacji zapisać powód; odbiór dostawy otwarty.
   Nie wznawiać historycznych ocen, nie odblokowywać powiadomień.
6. Pozostałe źródła i automatyzacja po ACCESS-01/02 oraz dowodzie
   skuteczności i bezpiecznego budżetu; brak potwierdzonego dostępu
   lub jednoznacznego powiązania zatrzymuje automatyzację danego
   źródła. Nie blokuje ręcznego odbioru innych dozwolonych źródeł.
   Nie wdrażać nowych usług ani limitów na podstawie samej liczby
   leadów. Po próbie porównać rzeczywistą nową użyteczną treść
   i zmierzone koszty, zdecydować osobno o dalszym zakresie.

Warunek odbioru technicznego: rozliczalna kohorta, brak konfliktów
scalonych automatycznie, niezmieniona historia Gmail, brak drugiej
rewizji/oceny/dostawy po replay, brak dodatkowego HTTP poza
dozwolonym budżetem i brak niezamierzonych powiadomień. Odbiór
biznesowy: aktualne pełne opisy, ocena w kontekście aktywnych
profili, niezależna weryfikacja trafności i dostawy; bez
minimalnej gwarantowanej liczby ofert.

15F.5 zakończony jako projekt; QUE/HAND/ACCESS pozostają do
implementacji i odbioru 09B, zakres trwałej persystencji, proporcje
kolejki i limity pilotażu wymagają zatwierdzenia. Nie wykonano
testów, HTTP, migracji, requeue ani zmian produkcji.
Kolejny etap 15F.6 - projekt kontrolowanej ponownej oceny
aktualnych zapisanych ofert z istniejącymi rewizjami, preview,
kosztem i blokadami dostawy. Nie wymaga masowego pobierania.

#### 15F.6 - Kontrolowana ponowna ocena zapisanych ofert

Projekt na podstawie audytu 15D/15E wersji 1b1c1940. Nie jest
zgodą na requeue ani uruchomienie oceny produkcyjnej.

- REASSESS-01 (P0): migawka READ ONLY z aktualną rewizją oferty,
  konfiguracji i kandydata oraz aktywacjami. Rozłączne klasy
  NONE/CURRENT/STALE zgodnie z AssessmentHistory, osobno wersja
  algorytmu i słownika, status lifecycle, decyzja użytkownika,
  dostawa, źródło, kompletność i znana data publikacji. Brak
  partii nie dowodzi braku historycznej oceny. Nie utożsamiać
  daty importu z publikacją ani świeżości z aktywnością.
- REASSESS-02 (P0): proponowana próbka do 20 unikalnych aktualnych
  rewizji, do 10 MAIN i 10 pozostałych zainteresowań, z kontrolą
  przypadków NONE/STALE, wcześniejszych wykluczeń, braków danych
  i poprawnych ocen. Zachować powód selekcji i niezależną etykietę
  oczekiwanego wyniku; nie wybierać wyłącznie łatwych pozytywów.
  Nie wymuszać kwot przy braku odpowiednich ofert. Próbka celowa
  nie jest reprezentatywną miarą trafności całej bazy.
- REASSESS-03 (P0, 10B.R): najpierw offline na utrwalonych
  zanonimizowanych fixture, następnie po zgodzie preview z
  semantic=false, bez evaluate/requeue. Przypiąć wersje danych,
  czas odniesienia, algorytm, słownik i warunki kursowe; preview
  wdrożonej wersji korzysta z clock.instant i kontekstu bez
  aktywacji/kursów, więc nie jest identyczne z automatycznym
  przebiegiem. Porównanie przed/po na tych samych wejściach,
  osobno wpływ konfiguracji i zmian ekstrakcji. Nie zapisywać
  ocen ani uruchamiać AI w pilotażu preview. Zmiana rewizji
  podczas próby wymaga ponownego podglądu, nie zapisu starej.
- REASSESS-04 (P0): evaluate zapisuje manualną historię, nie
  zastępuje wskaźnika aktualnej automatycznej partii. Requeue
  resetuje stan i próby, blokuje notifications_allowed, ale
  nie usuwa decyzji ani automatycznie nie czyści wszystkich
  wskaźników. Nie używać go jako mechanizmu ponownej wysyłki.
  Po odbiorze offline i preview osobna zgoda na małą partię
  requeue, proponowane maks. 5 ofert, bez zwiększania claimPending
  (32), bez dodatkowego harmonogramu. Zwykły pipeline może
  uruchomić semantykę; zerowy koszt AI dla preview nie gwarantuje
  zerowego kosztu requeue. Przed próbą potwierdzić budżet AI,
  brak zaległości i stan zasobów. Bez zgody pozostać przy preview.
- REASSESS-05 (P0): zachować historię, decyzje, blokady dostawy
  i identyfikatory. Oddzielny przyszły kontrakt odzyskanej
  rekomendacji, dopiero po uzgodnieniu polityki powiadomień.
  Nie odblokowywać notifications_allowed, nie resetować SENT,
  nie usuwać outbox i nie wysyłać ręcznie z pominięciem routingu.
  Ponowna ocena nie dowodzi aktualności ogłoszenia.
- REASSESS-06 (P0): testy izolowane PG17: NONE/STALE/CURRENT,
  zmiana aktywacji w trakcie, nowa rewizja, konflikt requeue,
  zachowanie decyzji i historii, równoległy claim, restart,
  brak drugiej dostawy, brak zapisu preview. Porównać liczbę
  ocen, wyników, wykluczeń i przyczyn review, band, pokrycie
  dowodów, AI requests/cache, czas, CPU/RAM i backlog.
  Raportować różnicę między odzyskaną rekomendacją a faktyczną
  dostawą; nie uznawać wzrostu liczby rekomendacji za poprawę
  trafności bez niezależnej oceny.

Bramki: naprawy 10B.R i testy regresji -> porównanie offline ->
zatwierdzony preview -> osobno zatwierdzona ograniczona ponowna
ocena -> odbiór jakości 10A/C -> decyzja o dostawie odzyskanych
ofert. 09B uzupełnia brakujące opisy niezależnie; nie wymagać
ponownego pobrania kompletnej rewizji. Nie planować masowego
requeue 1631 ofert z historycznej migawki. Limity prób i polityka
dostawy są propozycjami, nie ustawieniami produkcji.

#### 15F.7 - Scoring, ranking i odbiór jakości 10A/C

Analiza statyczna AssessmentEngine, AssessmentBatch i Qualification
w 1b1c1940 (structured-v8). Zachować deterministyczny silnik.
Matching: skills 35%, experience 25%, role 20%, seniority 10%,
transferable 10%. Języki i stopnie w komponencie skills. Wymagania
obowiązkowe mają wagę 2, preferowane 1; redundantna alternatywa
może mieć wagę 0, ale zachowuje finding i ograniczenia.
Priority: matching 50%, location 20%, salary 15%, profile 10%,
freshness 5%. MAIN=100, HIGH=85, MEDIUM=65, LOW=40.
INSTANT: priority>=85, matching>=75, coverage>=70, eligibility
i route/source pozwalają, brak mandatoryUncertainty. DIGEST
priority>=65, TRACKING>=45, inaczej ARCHIVED. Band nie gwarantuje
dostawy. RECOMMENDATION obejmuje także ARCHIVED i review.
Semantyka enrich dopisuje diagnostykę, nie zmienia tych ocen.

- SCORE-01 (P0, 10B.R): oddzielić pokrycie rozpoznanych wymagań
  od kompletności ekstrakcji. Pusty komponent ma score=50,
  applicable=false, coverage=0; całkowite coverage dzieli przez
  sumę wag komponentów applicable. Jedyna rozpoznana rola z
  dowodem może dać coverage=100 przy braku skills/experience.
  Przykład syntetyczny: role=100, pozostałe=50 daje matching=60,
  przy remote=100, salary=50, MAIN=100, freshness=100 priority=72.5
  i DIGEST, jeśli brak innych ograniczeń. Nie interpretować 100
  coverage jako kompletności opisu. Wprowadzić jawne wskaźniki
  braków/limitów ekstrakcji i testy opisów częściowych; nie
  zwiększać score przez pominięcie trudnego wymagania.
- SCORE-02 (P0): zachować rozróżnienie UNKNOWN i CONTRADICTED.
  Brak dowodu nie jest brakiem umiejętności. Tylko potwierdzona
  sprzeczność obowiązkowej umiejętności/języka jest hard exclusion
  w Qualification; doświadczenie/stopień pozostają review.
  Nie usuwać mandatoryUncertainty ani nie traktować częściowego
  doświadczenia jako spełnienia. Sprawdzić nieznane wynagrodzenie
  i seniority zgodnie z polityką v4; nie zmieniać jej bez zgody.
- SCORE-03 (P1): rozdzielić atrakcyjność od priorytetu profilu.
  Przy identycznych pozostałych danych MAIN ma +3.5 pkt priority
  względem MEDIUM. Przykład matching=90, remote=100, salary=75,
  freshness=100: MAIN=91.25, MEDIUM=87.75; oba mogą być INSTANT
  tylko po spełnieniu bramek. Nie wymuszać 50/50 w scoringu;
  dotychczas zatwierdzono proporcję zapytań, nie wyników.
  Primary comparator: non-excluded, permitted band, priority,
  matching, coverage, profile priority, key. REVIEW_REQUIRED
  nie ma osobnego pierwszeństwa względem ELIGIBLE poza bandem.
  Zweryfikować przypadek review DIGEST vs eligible DIGEST oraz
  DIGEST z wyłączoną trasą vs TRACKING. Nie zmieniać kolejności
  przed porównaniem na etykietach.
- SCORE-04 (P1): wynagrodzenie: 100 tylko porównywalny zakres
  z targetMet, 75 zakres z appliedMinimum, 50 brak/niepełne,
  0 poniżej minimum; max po porównaniach. Sprawdzić wielokontraktowe
  oferty, zgodność kontraktu z eligibility i brak targetu v4.
  Location 100 potwierdzony remote, 85 dozwolony hybrid, 70
  pozostałe potwierdzone, 50 brak/review, 25 emergency.
  Freshness 100 do 24h, 85 do 3d, 60 do 7d, 30 do 14d, 10
  starsze, 50 brak/przyszłość. Nie nadawać daty importu jako
  publikacji. Nie zmieniać wag przed naprawą źródeł i pomiarem.
- SCORE-05 (P0): raport osobno applicability, eligibility,
  qualification, band, dozwolone trasy, primary i rzeczywista
  dostawa. Nie liczyć RECOMMENDATION jako trafnego polecenia.
  Niezależne etykiety pełnych opisów, stała konfiguracja,
  kandydat, czas i kursy; porównanie na identycznych wejściach.
  Precision@k, recall@k w oznaczonej kohorcie, błędne wykluczenia,
  nieuzasadnione INSTANT, udział review/unknown, pokrycie MAIN
  i pozostałych, wyniki per źródło; nie liczyć nieoznaczonych
  jako negatywnych. Baseline syntetyczny 15F.0 nie jest pomiarem
  produkcji. Oddzielić straty retrieval od scoring/routing.
- SCORE-06 (P1): porównać obecny ranking z wariantem prezentacji
  kategorii (MAIN, pozostałe zatrudnienie, projekty) bez zmiany
  kwalifikacji i bez duplikatów ofert. Eksperyment syntetyczny
  opportunity-coverage-v1 top5 4->5 trafnych nie jest dowodem
  skuteczności produkcyjnej. Nie promować review do INSTANT
  ani wymuszać minimalnej liczby rekomendacji. Wagi/progi,
  kolejność primary i ewentualne limity prezentacji zatwierdzić
  osobno po pomiarze. Testy granic 45/65/85, 75/70, remisy,
  wyłączone trasy, manual, brak danych, wieloprofilowość,
  seniority conflict i obowiązkowe wymagania; zachować wersję
  algorytmu i historię po zmianie.

Kolejność: 10B.R i naprawy danych -> baseline z niezależnymi
etykietami -> REASSESS preview -> porównanie wariantów ->
zatwierdzenie ewentualnych zmian -> odbiór 10A/C -> 11C.2.
Nie zmieniono wag, progów, kodu ani produkcji. Przykłady liczbowe
są obliczeniami z kodu, nie wynikami rzeczywistych ofert.

#### 15F.8 - Discord i rekomendacja CV (11C.2)

Audyt OfferContentBuilder, CvRecommendation, AssessmentController
i NotificationDispatcher w 1b1c1940. Istniejący GET
/api/admin/assessments/{offerId}/revisions/{offerRevision}/cv-recommendation
wymaga assessmentId i statusu RECOMMENDATION (nie gwarantuje band
INSTANT ani aktualności). Używa wersji kandydata z oceny, aktualnej
listy applicationDocuments, daty oceny i bieżącej ekstrakcji.
Nie jest odtworzeniem historycznego wyboru CV. Dispatcher co 5 s
claim/begin/send/settle, bez transakcji obejmującej HTTP.

- CV-01 (P0): wykorzystać CvRecommendation jako lokalny mechanizm,
  bez nowego AI, kontenera i wewnętrznego HTTP do admin API.
  Ranking: zgodność języka, liczba spełnionych REQUIRED, focus,
  doświadczenie, dowody praktyczne, PREFERRED, UNSPECIFIED,
  stabilny relativeRef i revisionId. RECOMMENDED nie oznacza
  spełnienia wszystkich wymagań: suitable dopuszcza co najmniej
  jeden dopasowany obowiązkowy warunek techniczny i pozostałe
  luki. Pokazywać luki, UPDATE_CV i classificationReview,
  nie generować fikcyjnych kwalifikacji. Dowody CV pochodzą z
  proposals konkretnego dokumentu, nie z sumy profilu kandydata.
  Zweryfikować klasyfikację dokumentów, w tym DevOps, bez
  automatycznego zmieniania ich treści.
- CV-02 (P0): przypiąć ofertę, assessmentId, wersję kandydata,
  rewizję dokumentu, wersję ekstrakcji i moment wyboru.
  Ustalić kontrakt snapshotu przed utworzeniem outbox; zmiana
  dokumentów po zapisie nie może zmieniać payload retry.
  Historyczny endpoint nie jest dowodem historycznej rekomendacji.
  Brak CV lub błąd rekomendacji nie powinien blokować poprawnej
  oferty; jawny status niedostępności, bez zgadywania. Nie
  wysyłać plików CV ani certyfikatów automatycznie.
- DIS-01 (P0): krótka wiadomość po polsku: tytuł, firma, profil,
  matching/priority jako punkty, wynagrodzenie z walutą, okresem,
  podstawą i kontraktem tylko gdy potwierdzone, tryb i geografia,
  2-3 dowody dopasowania, najważniejsze luki, rekomendowane CV
  lub UPDATE_CV, źródło i data publikacji lub brak danych, link.
  Nie używać ocena lokalna (tokeny) dla STRUCTURED_V1.
  Rozróżnić review i potwierdzone dane, nie prezentować
  coverage jako kompletności opisu. Bez pełnego opisu i danych
  osobowych. Proponowana makieta nie zatwierdza nowych akcji.
- DIS-02 (P0): limit MESSAGE_LIMIT=2000; obecny instant builder
  dopisuje URL bez rezerwacji miejsca, digestLine może usunąć
  za długi link. Sprawdzić końcowy payload i zachować pełny
  zweryfikowany URL; skracać najpierw treść opcjonalną, bez
  przecięcia surrogate pair, markdown i linku. Jeżeli nie da
  się zmieścić bezpiecznego linku, jawny błąd/stan do odbioru,
  nie fałszywy link. Zachować allowed_mentions i walidację URL.
  Nazwa CV wyłącznie bezpieczna etykieta, nie ścieżka relativeRef,
  bez UUID, tokenów, pełnych faktów i danych kontaktowych.
- DIS-03 (P0): nie omijać outbox, lease, canSend, aktywacji,
  decyzji użytkownika, nonce i fingerprint. Retry tego samego
  zdarzenia zachowuje payload; 429 respektuje Retry-After,
  niepewna dostawa pozostaje UNKNOWN. Nie resetować SENT ani
  wznawiać historycznych ofert bez osobnej polityki REASSESS.
  Zmiana szablonu nie jest powodem ponownej wysyłki.
- DIS-04 (P1): zachować istniejące akcje decyzji i autoryzację;
  ewentualne szczegóły tylko dla uprawnionego użytkownika,
  powiązane z wiadomością i rewizją. Nie dodawać automatycznej
  aplikacji, cover letter ani nowego digestu bez zgody.
  Dodatkowe dokumenty (maks. 3 w obecnym API) tylko jako
  opcjonalna informacja w szczegółach, nie automatyczne pliki.
- DIS-05 (P0): testy offline CvRecommendation i formatowania:
  język PL/EN/UNKNOWN, brak CV, niepełna ekstrakcja, brak
  wymaganego stacku, luki mimo RECOMMENDED, dokument zmieniony
  po ocenie, classificationReview, brak salary/date, długi URL,
  emoji/Unicode, markdown/mentions, limit 2000, brak wycieku.
  Testy PG17 outbox: retry identycznego payload, zmiana aktywacji,
  decyzja przed wysyłką, UNKNOWN/429, restart, brak duplikatu.
  Odbiór najpierw lokalny payload bez HTTP, potem osobno
  zatwierdzona pojedyncza wiadomość testowa i kontrola dostawy.
  Nie włączać digestu ani wysyłać testu na produkcję w analizie.

Zależności: 10B.R, 10A/C, aktualna klasyfikacja CV i odbiór
routingu. Format, zakres szczegółów i polityka snapshotu są
propozycjami do zatwierdzenia. Bez zmian kodu, produkcji,
dokumentów CV i bez wysyłki Discord w 15F.8.

#### 15F.9 - Wydajność QNAP i odbiór zasobów

Audyt 1b1c1940: infra/docker-compose.yml, nakładki gmail i semantic,
backend/Dockerfile, application-production.yaml i application.yaml.
Backend 1 CPU/640 MiB, JVM Xms64m/Xmx320m/ActiveProcessorCount=1,
ExitOnOutOfMemoryError, tmpfs 64 MiB. Hikari max4/min1/timeout5s,
Tomcat max24/min2. PG 0.75 CPU/384 MiB, max_connections20,
shared_buffers64MB, work_mem4MB, maintenance_work_mem32MB.
Logi 5m x3 na kontener. Limity nie są pomiarem zużycia.
Migawka 19.12 po cyklu v4: backend 401/640 MiB, PG 114.6/384 MiB,
łącznie 515.6 MiB, CPU 0.08% i 0.37%. Brak pomiaru szczytu,
całego hosta i równoczesnej pracy innych aplikacji.

- PERF-01 (P0): przed wdrożeniem pakietów zebrać baseline hosta
  i kontenerów w spoczynku oraz przez pełne naturalne cykle
  ingestion/Gmail. Odczyty co 10-15 s w ograniczonym oknie,
  bez nowych agentów i bez wymuszania ingestion. CPU, RAM,
  MemAvailable, swap in/out (nie tylko zajętość), I/O, load,
  restarty/OOM, health, czasy etapów, liczba ofert i backlog.
  Zweryfikować faktyczne limity cgroup, nie zakładać zgodności
  wszystkich ustawień repo z runtime. Nie eksportować env.
- PERF-02 (P0): 08A.R1 bez zwiększania limitów HTTP; 10B.R
  zachować ograniczenia tekstu i deterministyczne przetwarzanie;
  09B jeden worker i małe partie, bez trzymania transakcji
  podczas HTTP. REASSESS preview do 20, requeue do 5 wyłącznie
  po zgodzie. CV/Discord bez dodatkowego LLM. Nie zwiększać
  claimPending32, puli Hikari, liczby wątków ani częstotliwości
  harmonogramów bez pomiaru. Sprawdzić nakładanie ingestion
  o pełnej godzinie i Gmail 15 min później, manualnych akcji,
  importu dokumentów i dispatchera; przesunięcie cron nie
  gwarantuje braku nakładania. Zachować blokady i lease.
- PERF-03 (P0): testy offline na PC/CI, PG17 izolowany.
  Pomiar przed/po na identycznych fixture i liczbie ofert,
  osobno parsowanie, SQL, ocena, CV, formatowanie, HTTP.
  Raportować medianę/p95/max przy podanej liczbie prób,
  przepustowość, szczyt pamięci, błędy i przyrost backlogu.
  Analiza planów SQL na izolowanej bazie; nie uruchamiać
  EXPLAIN ANALYZE ciężkich zapytań ani masowych operacji
  na produkcji bez zgody. Indeksy dopiero po dowodzie.
- PERF-04 (P0): proponowane progi ostrzegawcze 80% limitu
  pamięci (backend512 MiB, PG307.2 MiB), wstrzymanie pilotażu
  przy utrzymującym się >=90% (576/345.6 MiB), OOM, restarcie,
  utracie health, timeoutach puli lub narastającym backlogu.
  To bramki operacyjne do zatwierdzenia, nie nowe limity ani
  automatyka. Krótki skok CPU sam nie jest awarią. Sprawdzić
  presję CPU i I/O hosta oraz wpływ na inne usługi. Przy
  problemie przerwać dodatkową pracę, zachować dane, diagnoza
  i rollback zgodnie z DEPLOYMENT po osobnej zgodzie.
- PERF-05 (P1): semantic overlay jest opcjonalny, domyślnie
  disabled, worker 0.75 CPU/512 MiB, memswap512 MiB, pids32,
  max8 inferencji/run i 90s. Z workerem suma limitów WorkDone
  2.5 CPU i 1536 MiB vs 1.75 CPU i 1024 MiB bez niego.
  Na dwurdzeniowym J1800 oznacza możliwość konkurencji o CPU,
  nie gwarantowane zużycie. Nie włączać przed pomiarem jakości
  15F.11, zgodności modelu i zasobów. Bez Kafka/RabbitMQ,
  dodatkowej bazy, Prometheus/Grafana i nowych kontenerów
  dla obecnego zakresu.
- PERF-06 (P1): obserwować rozmiary tabel/rewizji, indeksów,
  WAL, backupów i wolne miejsce, bez usuwania historii.
  work_mem jest per operacja, Xmx nie obejmuje całego RSS.
  Nie zmieniać autovacuum, retencji, swap ani parametrów
  JVM/PG bez diagnozy. Odbiór po każdym pakiecie: zdrowie,
  brak regresji dostawy, stabilny backlog, brak OOM i
  porównanie zasobów z baseline; nie deklarować pojemności
  na podstawie pojedynczej migawki.

Nie wykonano nowych pomiarów QNAP, testów obciążeniowych ani
zmian produkcji. Progi i okno próbkowania wymagają zatwierdzenia.

#### 15F.10 - Bezpieczeństwo i prywatność

Audyt statyczny 1b1c1940: SecurityConfiguration, proxy overlay,
RestClientConfig, EmployerBoardClient/Registry, DiscordInteractionController
i GmailReadOnlyClient; uzupełnienie 15F.2. Nie jest audytem
penetracyjnym ani potwierdzeniem konfiguracji sieci produkcyjnej.

- SEC-01 (P0): zachować deny-by-default, stateless OWNER,
  publiczny GET/HEAD health bez szczegółów i podpisany POST
  Discord. Token 32-128 znaków, porównanie MessageDigest.isEqual;
  format nie gwarantuje entropii. Zweryfikować losowość i procedurę
  rotacji bez ujawniania wartości. Obecny jawny no-store w filtrze
  dotyczy /api/admin/ai/; sprawdzić efektywne nagłówki Spring
  Security i proxy dla wszystkich prywatnych odpowiedzi.
  Testy bez tokenu, błędny token, poprawny token, metody,
  nieznana ścieżka, brak cache prywatnych danych.
- SEC-02 (P0): Compose nie publikuje portów backendu ani PG,
  database jest internal, proxy overlay dołącza backend do
  zewnętrznej sieci reverse-proxy. Zweryfikować faktyczne
  porty, sieci, reguły nginx/Cloudflare, TLS, cache i dostęp
  z LAN oraz Internetu osobno po zgodzie. Publiczny callback
  nie może wymagać interaktywnego logowania Cloudflare Access.
  Nie udostępniać admin/profile przez publiczny proxy, jeśli
  nie jest to potrzebne; health i callback według kontraktu.
  Bez zmian tunelu, firewall i DNS podczas analizy.
- SEC-03 (P0, 09B): EmployerBoardClient buduje URI z czterech
  stałych HTTPS originów, slug ograniczony regex, testOrigin
  tylko loopback HTTP; registry max24, jawne accessConfirmed,
  odrzuca duplikaty, nieznane pola i niepoprawne wartości.
  Provider HTTP: brak redirect/retry/cookies, pula4/2,
  connect5s/socket10s/response10s, body ATS max4MiB.
  Zachować ten wzorzec, nie pobierać dowolnego URL z maila,
  opisu, przekierowania ani odpowiedzi AI. Dla przyszłego
  adaptera sprawdzić origin, port, userinfo, ścieżkę, DNS/IP,
  adresy prywatne/link-local/loopback/metadata, DNS rebinding,
  limit dekompresji, czas i rozmiar. Testy izolowane, bez
  prób dostępu do realnych usług wewnętrznych. URL do
  wyświetlenia nie jest automatycznie URL do pobrania.
- SEC-04 (P0): GmailReadOnlyClient wymaga deklaracji jednego
  scope gmail.readonly, stały token endpoint i Gmail API,
  sprawdza typ/scope odpowiedzi refresh (scope jeśli obecny),
  label WorkDone/Oferty i sender, ogranicza token file16KiB,
  message response4MiB i HTML256Ki znaków. Label/sender
  ograniczają aplikację, nie zakres uprawnień OAuth ani
  nie dowodzą autentyczności nadawcy. Nie rozszerzać scope,
  nie pobierać załączników ani obrazów z maili. Zweryfikować
  uprawnienia pliku tokenu i cursor, faktyczny grant OAuth,
  brak tokenów/treści maili w logach, backupach i fixture.
- SEC-05 (P0): Discord Ed25519 przed JSON, limit64KiB,
  wiek5min/future30s, owner/guild/channel, dedup i powiązanie
  decyzji z wiadomością poza kanałem kontrolnym. Zachować
  limity background1/deferred4, ephemeral i allowed_mentions.
  Testy podpisu, replay, obcy użytkownik/kanał, zmieniona
  rewizja, za duży payload, brak wycieku tokenu i CV.
  Zweryfikować limity wejścia proxy i odporność na wolne
  żądania; nie wykonywać testów zalewowych na produkcji.
- SEC-06 (P0): profil i token Gmail montowane read-only,
  backend non-root UID10001, read-only rootfs, cap_drop ALL,
  no-new-privileges. Zweryfikować faktyczne ACL hosta,
  ścieżki/symlinki dokumentów, izolację plików i backupów,
  dostęp do Docker socket, repo i logów. Nie kopiować CV,
  tokenów, env, pełnych maili ani prywatnych danych do PR.
  Fixture syntetyczne lub zanonimizowane. Sprawdzić
  skan zależności/obrazów w CI przed zmianą wersji.
- SEC-07 (P0, 10B.R/15F.11): opis oferty, HTML, mail i wynik
  modelu to niezaufane dane. Zachować limity i usuwanie
  aktywnej treści OfferText; wykrywanie footerAgentInstruction
  nie jest pełną ochroną prompt injection. Model nie może
  zmieniać konfiguracji, uruchamiać narzędzi, wysyłać CV,
  wybierać URL do pobrania ani omijać eligibility/outbox.
  Walidacja struktury odpowiedzi, minimalizacja danych,
  brak sekretów i pełnych CV w promptach. Testy instrukcji
  w opisie, fałszywych wymagań, HTML i markdown, nadmiarowych
  pól, błędnego JSON; fail closed dla akcji, nie automatyczne
  wykluczenie oferty tylko za podejrzany tekst.
- SEC-08 (P1): procedura incydentu i odbioru: zatrzymanie
  dodatkowej pracy, zachowanie historii, ograniczenie
  dostępu, rotacja/revocation po zgodzie, weryfikacja
  backup/restore i logów bez sekretów. Odbiór izolowany
  OwnerAccessTest, ManualOfferControllerTest, testy
  Discord/Gmail/ATS i nowe regresje 09B/11C.2.
  Nie deklarować braku podatności na podstawie statycznego
  przeglądu. Aktualne ACL, Cloudflare, granty i zależności
  pozostają do weryfikacji.

Bez zmian aplikacji, produkcji, tokenów i uprawnień; bez
nowych żądań do dostawców i bez testów penetracyjnych.

#### 15F.11 - AI, modele i koszty

Audyt statyczny 1b1c1940: OfferAiProperties, Access, Budget,
Capabilities, Contract, Client, Input, Release, AdminController
i SemanticService. Nie potwierdzono aktualnych taryf ani grantów
kont dostawców. Nie wykonano żądań AI.

- AI-01 (P0): rozdzielić trzy ścieżki: structured-v8 (Java,
  kwalifikacja i routing), listing-clarity (zewnętrzny LLM
  ocenia jasność i techniczną szczegółowość publicznej oferty,
  nie dopasowanie kandydata) oraz lokalna diagnostyka semantyczna.
  Nie używać clarity jako matching ani automatycznie podnosić
  band na podstawie cosine. CV, rotacja, dedup i formatowanie
  pozostają deterministyczne. Najpierw 10B.R i 10A/C.
- AI-02 (P0): domyślna kolejność groq/gemini/openrouter/openai,
  maxAttempts=0. Capabilities opt-in dla groq openai/gpt-oss-20b
  (low, JSON schema), gemini-2.5-flash (thinkingBudget=0,
  schema), OpenRouter free-only (konkretny executor, brak
  fallback, max_price=0, bez web/tools). Nie jest to lista
  aktywnych modeli ani potwierdzenie dostępności. Wymagać
  potwierdzenia konta/modelu/origin/routing, blokady overages
  i ważności maks.30 dni. Flaga operatora nie dowodzi taryfy.
  Nie aktywować płatnego fallback ani zmieniać modelu bez zgody.
- AI-03 (P0): trwały ledger PostgreSQL z blokadą account,
  pooling MODEL/ACCOUNT (OpenRouter ACCOUNT), RPM/RPD,
  automatic/manual daily, TPM/TPD, limit prób per run.
  Okna kroczące 60s/24h, nie reset kalendarzowy dostawcy.
  Rezerwacja tokenów = bajty UTF8 body +128+256, nie
  tokenizer; rozliczenie actual_tokens gdy dostępne,
  inaczej rezerwacja. Timeout 6s, recovery 30s, odpowiedź
  max64KiB, żądany limit output 256 tokenów (nie pomiar zużycia). Zachować UNKNOWN i cooldown,
  blokady billing/auth/quota/model, brak HTTP w transakcji.
  Nie zerować ledger ani obchodzić limitów zmianą modelu.
  Release tylko jawna decyzja po weryfikacji konkretnej
  wygasłej blokady, nie zwrot zużytego budżetu.
- AI-04 (P0): cache klucz obejmuje provider/account/model,
  endpoint, task/prompt/normalization/schema/transport,
  routing i hash rzeczywistego body. Pending dispatch
  sprawdzany między dostawcami; brak powtórnego POST przy
  niepewnej dostawie. Cache hit również wymaga ważnej
  autoryzacji i włączonego run. Testy restart, concurrency,
  timeout/late response, 429, expiry, cache failure,
  zmiana kontraktu, brak płatnego fallback.
- AI-05 (P0): OfferAiInput tylko title/rawDescription,
  limit wejścia100000 znaków, po czyszczeniu title256/
  description4000, NFKC, usuwanie aktywnej/ukrytej treści,
  maskowanie URL/email/telefon/sekret przed skróceniem.
  Redakcja heurystyczna, nie anonimizacja. Brak CV/profilu
  w promptach clarity. JSON score/explanation, niezaufany
  tekst, bez wykonywania instrukcji. Sprawdzić politykę
  danych dostawcy przed zgodą; testy SEC-07.
- AI-06 (P1): SemanticService domyślnie disabled,
  kompatybilność modelu i representation, jeden slot,
  max8 inferencji/run i90s, deadline20s/inference,
  cooldown5min, cache wg identity/hash/purpose.
  Preview readOnly nie zapisuje cache, ale może wykonać
  inferencję przy semantic=true; nie mylić z semantic=false.
  Wynik max cosine względem reprezentacji kandydata,
  nie prawdopodobieństwo trafności. Wykluczone i brak
  profilu pomijane, ARCHIVED pomijane w auto poza review.
  Benchmark hash 15F.0 bez etykiet nie dowodzi jakości.
  Najpierw niezależny korpus i porównanie Java vs Java+
  diagnostyka semantyczna, pomiar PERF-05, bez aktywacji
  workera na QNAP przed zgodą. Nie mieszać legacy Cohere/
  hash embedding z lokalnym kontraktem structured.
- AI-07 (P0): przed decyzją odczyt OWNER GET /api/admin/ai/
  status, budgets, cache, attempts, unresolved (bez POST
  release). Raport tylko zredagowane agregaty: stan,
  model, ważność potwierdzenia, wykorzystanie, cache hit,
  UNKNOWN, powody skip, koszt z panelu dostawcy.
  Odczyt nie oznacza potwierdzenia rzeczywistego billing.
  Proponowany budżet dodatkowy dla bieżących napraw:
  0 zewnętrznych wywołań. Ewentualny późniejszy pilotaż
  clarity tylko po zgodzie, do 5 prób łącznie, z osobnym
  limitem tokenów i potwierdzonym zerowym kosztem.
  Nie ustalać nowych cen ani limitów kont z pamięci.
  Testy aiBudgetPostgresTest i regresje offline; odbiór
  jakości, kosztów i prywatności osobno.

Bez zmian konfiguracji, dostawców, modeli, budżetów, kodu
i produkcji. Nie uruchomiono testów ani nowych inferencji.

#### 15F.12 - Spójność dokumentacji i granice odbioru

Przegląd ReadME, DEPLOYMENT i ROADMAP na PR #89. Stan odniesienia:
19.12.2026, obraz 1b1c1940, PostgreSQL 17.10, Flyway V28,
STRUCTURED_V1, konfiguracja v4/aktywacja 5 i kandydat v2/aktywacja 2.
Osiem aktywnych profili (2 MAIN, 6 MEDIUM), Other Income wyłączony,
DevOps / Cloud w planie. Nie jest to nowy odczyt produkcji.

| Obszar | Potwierdzono | Nadal otwarte |
|---|---|---|
| Konfiguracja | Odbiór techniczny v4, automatyczne próby Jooble i 17 ocen Jobicy | Pokrycie, jakość, cały harmonogram i dostawa Discord |
| Jooble | 6/6 kontrolowanych HTTP 200; produkcyjne zerowe wyniki w badanym oknie | Regionalność klucza, kontrakt fraz, rotacja 08A.R1 |
| Remotive / Jobicy | Udane odpowiedzi w badanych cyklach | Daty i kategorie Remotive, selekcja Jobicy i trafność |
| RSS / Freelancehunt | WWR ma głównie historyczne wyniki; RemoteOK i Freelancehunt wyłączone w badanym stanie | Kompletność i aktualność WWR, odbiór pozostałych tylko po decyzji |
| Gmail | Import czterech źródeł, migawki 740 i 763 leadów, osobny późniejszy odczyt LinkedIn 339, jeden receipt NFJ | Pełna treść, dostęp, kolejka, scoring i dostawa; nie sumować migawek |
| Testy | Baseline offline 15F.0 na main a64b240: 7/7 zadań Gradle, 26 s, 22 syntetyczne przypadki; inwentaryzacja 136 metod w 8 klasach | Realna próba v4, etykiety, regresja po implementacji; inwentaryzacja nie jest testem |
| Zasoby / AI | Migawka RAM po cyklu i statyczny audyt limitów | Szczytowe obciążenie, aktualny stan kont i taryf; brak nowych inferencji |

Nie utożsamiać receipt, RECOMMENDATION i dostawy. Rozdzielać daty
publikacji, aktualizacji i obserwacji. Priorytety P0/P1 wewnątrz pakietów
nie zmieniają kolejności etapów 08-11. Pozostawić aktywne ustawienia,
progi i dostawców bez zmian; projekty 15F.3-15F.11 nie są implementacją.
Odbiór jakości wg 10A/10C, niezależnie od technicznego PASS.

Kontrola dokumentacji: porównanie PR z main a64b240 wykazało wyłącznie
trzy pliki dokumentacji; stan ROADMAP przed 15F.6 zachowany w całości
przed korektami 15F.12 (porównanie z 89c070d). Korekty dotyczą statusów,
chronologii, zakresu pilotażu i rozróżnienia dowodu od propozycji.
Bez nowych testów aplikacji, żądań dostawców, zmian kodu i produkcji.
Kolejny krok: 15F.13, uporządkowanie osobnych pakietów dla Codex.

#### 15F.13 - Kolejka implementacji i organizacja Codex

Jeden pakiet = nowy czat Codex, osobna gałąź od aktualnego main
i jeden PR. Poprawki po review w tym samym czacie Codex i PR.
Niezależne review w osobnym czacie ChatGPT w projekcie WorkDone;
czat koordynacyjny zachowuje kolejność i decyzje. Nie rozpoczynać
pakietu zależnego przed odbiorem i merge poprzednika. Wdrożenie
osobno po zgodzie. Najpierw odbiór i merge dokumentacyjnego PR #89.

Każdy prompt zawiera identyfikator pakietu, sekcje ROADMAP, cel,
zakres, zakazy, testy i kryteria odbioru. Codex czyta AGENTS.md
i tylko właściwe fragmenty dokumentacji oraz powiązany kod.
Nie powtarza całego audytu. Jeśli dowody nie odpowiadają aktualnemu
kodowi lub decyzja jest otwarta, raportuje blocker zamiast zgadywać.
Domyślnie bez nowych zależności, refaktoryzacji poza zakresem,
zmian produkcji, płatnych API i automatycznego merge.
Testy ukierunkowane lokalnie, pełne wymagane bramki CI przed merge.
Nie odpytywać CI w pętli. Raport: zakres, pliki, testy i ich wynik,
ograniczenia, link PR, commit SHA, instrukcja odbioru/rollback.

Zakres i zależności pakietów według numerów. Kolejność realizacji
określa sekcja [WorkDone 1.0](#workdone-10). Próby zewnętrzne
wymagają osobnej zgody.

| Pakiet | Zakres i sekcja odniesienia | Zależność / odbiór | Wysiłek startowy |
|---|---|---|---|
| C01 | JJ01 diagnoza parsera i Gmail full, 15F.3A | Zakończone 20.12.2026 z udokumentowanymi ograniczeniami | Średni |
| C02 | JJ02/JJ03 warunkowa naprawa | Potwierdzony problem w aktualnych alertach ofertowych, regresja, zachowanie historii i kursora | Średni |
| C03 | REM01 data publikacji i kontrakt źródła | Daty przetestowane offline. Strefa i naprawa historii otwarte | Średni |
| C04 | 08A.R1 planowanie 50/50 i cap64 | Testy wielocyklowe, restart, nieparzyste limity, dedup | Wysoki |
| C05 | Jooble pojedyncze frazy i kolejność pierwszych stron | C04, potwierdzony kontrakt; limity HTTP bez zmian | Średni |
| C05A | Jooble Gmail - opcjonalne leady z ostatnich 7 dni | Odbiór kart /away/ i przygotowanie do 09B, niezależnie od C05 | Wysoki |
| C06 | 10B.R-A normalizacja, słownik, wymagania i alternatywy | Wykonano offline, zakres i ograniczenia w 10B.R-A | Wysoki |
| C07 | 10B.R-B doświadczenie, język, edukacja | Wykonano offline, zakres i ograniczenia w 10B.R-B | Średni |
| C08 | 10B.R-C seniority, role i applicability | Wykonano offline. Regresje C06-C07, konflikty i role spoza profilu. | Wysoki |
| C09 | 10B.R-D geografia | Wykonano offline. Regresje C06-C08, 09B, eligibility i INSTANT. | Średni |
| C10 | 10B.R-E wynagrodzenie | Wykonano offline. Regresje C06-C09, 09B, mapperów, Eligibility i INSTANT. | Wysoki |
| C11A | GM-01 do GM-03 - jakość leadów Gmail | V29, uzupełnianie metadanych, konflikty i historia | Wysoki |
| C11B | GM-04 i GM-05 - statystyki i pomiar importu Gmail | V30 i testy offline. Odbiór produkcyjny otwarty | Wysoki |
| C12-Lite | 09B selekcja niepełnych leadów Gmail | C11A/B, odczyt HAND-01 i QUE-01, QUE-03, bez scoringu | Średni |
| C12 | 09B wspólny kontrakt pozyskania pełnych opisów po 1.0 | C11; jawna zgoda dostępu, bezpieczny URL, trwały postęp | Wysoki |
| C13 | 09B pilotaż NFJ | C12; istniejący handoff, idempotencja, bez automatycznej wysyłki | Średni |
| C14 | 09B LinkedIn | C12-C13; tylko potwierdzona ścieżka dostępu | Średni |
| C15 | 09B JustJoinIT | C12-C13 i potwierdzony dostęp | Średni |
| C16 | 09B Indeed | C12-C13; potwierdzony dostęp, pochodzenie salary | Średni |
| C17 | JOB-A selekcja Jobicy | JOB-01-03 sprawdzone offline, historia PG17. Otwarty pomiar jakości | Średni |
| C18 | RSS-01-04 i RSS-06 - normalizacja WWR | Zachowanie identity, regresja rewizji, brak ponownej wysyłki | Średni |
| C19 | REM02-REM08 obserwowalność i selekcja Remotive | Testy offline zaliczone. Odbiór produkcyjny otwarty | Średni |
| C20 | REASSESS01-06 kontrolowana ponowna ocena | C06-C10; PG17, preview bez zapisu, zachowanie decyzji | Wysoki |
| C21 | 10A/C jakość i ranking | Po 1.0. Pełne oferty, niezależne etykiety i porównanie z wynikiem bazowym | Wysoki |
| C22 | 11C.2 CV i snapshot rekomendacji | W 1.0 niezależnie od C21. Dowody konkretnego CV i luki | Wysoki |
| C23 | 11C.2 Discord INSTANT i DIGEST, leady do sprawdzenia, decyzje i odbiór outbox | C22, C12-Lite, limit 2000, URL, retry, prywatność, PG17 | Średni |

Bramki przekrojowe PERF/SEC/AI z 15F.9-11 obowiązują każdy
pakiet, nie oznaczają nowych usług. Baseline zasobów przed
pilotażem; regionalność Jooble i dostęp źródeł wyjaśnić osobno.
JOB-B, RemoteOK, Freelancehunt, DevOps/Cloud i dalsze funkcje
pozostają warunkowe, poza powyższą kolejką. C15 może rozwijać obsługę
aktualnych ofert JustJoinIT po spełnieniu swoich warunków dostępu
i zależności C12-C13. C02 pozostaje warunkowe.
Zatwierdzona kolejność 1.0 pozwala dzielić duże pakiety na mniejsze PR.

Model: domyślnie GPT-6.2 Sol (jeżeli dostępny w Codex), średni
wysiłek; lekki dla małych, jednoznacznych poprawek i dokumentacji,
wysoki dla współbieżności, migracji, bezpieczeństwa, scoringu
i wieloznacznej ekstrakcji. Ultra tylko po wykazaniu potrzeby.
Nazwy i dostępność modeli zależą od aktualnego menu; brak
potwierdzonego przelicznika tokenów między modelami. Oszczędzać
kontekst przez małe zadania, konkretne testy, brak powtórnego
audytu i poprawki w oryginalnym czacie. Review niezależne,
nie powtarzać całego review po małej poprawce: sprawdzić nowy
diff, wpływ na wcześniejsze ustalenia i aktualne CI.

15F.13 kończy planowanie, nie odbiór funkcjonalny v4.
Bez zmian aplikacji, testów i produkcji w tym etapie.

### 15G - Uzupełniająca diagnostyka przed implementacją

Checklista dotyczy wykonanych odczytów SQL READ ONLY.

- [x] A (15G.1) - stan produkcji v4, źródła, oceny i Discord.
- [x] B (15G.2-5) - Jooble, JustJoinIT, Remotive i Gmail.
- [x] C (15G.6-8) - dostępne dane o ocenach, CV i AI.
- [x] D (15G.9-12) - QNAP, bezpieczeństwo, testy offline i kolejka Codex.

15G.1 potwierdza 24/24 HTTP Jooble bez ofert, 17 nowych Jobicy,
0 rekomendacji. C04/C05, C12-C16 i C17 mają wysokie znaczenie;
kolejność pakietów pozostaje bez zmian do 15G.12.
C08: regresja Databento 1997 (Senior z metadanych, L1 i minimum
2 lata w opisie, nie dowód Mid), kontrola Newsweek 1992
(frontend nie jest Full Stack). C21: bez zmiany progów na podstawie
tej próbki. C23: transport nadal nieodebrany, brak tras v4.

#### 15G - Warunki odbioru przeniesione do pakietów

Kontrakty źródeł i pełnych opisów przypisano do pakietów źródłowych
i C12-C16. Preview i niezależne etykiety pozostają w C20-C21,
trafność CV w C22. Pomiary QNAP, Cloudflare/ACL, budżety AI i testy
offline obowiązują w odpowiednich pakietach zgodnie z 15F.9-13.
Nie powtarzać odczytów bez nowej przesłanki. Dodatkowe płatne żądania,
ponowne przetwarzanie i testowe powiadomienia wymagają osobnej zgody.

#### 15G - Wynik i propozycja krótszej kolejki

Odczyty A-D zakończone. Nie oznacza to pełnego odbioru 15G.6-11:
rzeczywiste etykiety i preview, CV, budżety AI, pomiar szczytowy,
Cloudflare/ACL oraz niezależne testy pozostają otwarte. Włączyć
je jako bramki odpowiednich pakietów, nie powtarzać audytu statycznego.
Bez zmiany progów, masowego requeue, aktywacji AI i nowych usług.

Historyczna propozycja grupowania C01-C23 z 15G. Po PR #100
obowiązuje plan [WorkDone 1.0](#workdone-10).

1. C01 zakończone. C02 wymaga potwierdzenia problemu w aktualnych
   alertach ofertowych JustJoinIT.
2. C03/C19 - Remotive po testach offline. Do potwierdzenia strefa i odbiór produkcyjny.
3. C04-C05: planowanie 50/50 i Jooble; kontrakt dostawcy przed pilotem.
4. C06-C07: normalizacja, wymagania, doświadczenie, języki, edukacja.
5. C08-C10: role, seniority, geografia, wynagrodzenie; rozdzielić
   niezależne zmiany jeśli potrzebne.
6. C11-C12: jakość leadów i wspólny kontrakt pełnego opisu.
7. C13-C16: adaptery pełnych opisów kolejno NFJ, LinkedIn, JJIT,
   Indeed; osobne odbiory dostępu i regresji, nie jeden duży PR.
8. C17-C18: Jobicy i RSS; niezależne testy dostawców.
9. C20-C21: kontrolowana ponowna ocena i jakość rankingu;
   najpierw niezależne etykiety i preview, bez masowego requeue.
10. C22-C23: CV i Discord; snapshot, prywatność, PG17 i odbiór dostawy.

To 10 bloków organizacyjnych, nie obietnica 10 PR ani zgoda na
pominięcie kryteriów C01-C23. Każdy zachowuje wcześniejsze
zależności i bramki PERF/SEC/AI. Jooble i Remotive mają otwarte
warunki zewnętrzne; nie blokować niezależnych prac.
