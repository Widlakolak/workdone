# Roadmapa — skuteczność wyszukiwania pracy

Cel: WorkDone ma regularnie dostarczać aktualne, możliwe do wykorzystania
oferty, które warto otworzyć i na które można aplikować. Liczba pobranych
rekordów, liczba modeli AI i szybkość indeksu nie są same w sobie sukcesem.
Najpierw mierzę użyteczność, potem poprawiam konkretny etap pipeline.

## 07C.3–07C.4 — domknięcie infrastruktury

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

## 08 — rzeczywisty zasięg ofert i stan bazowy

### 08A — profil, preferencje i zapytania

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

#### 08A.R1 - naprawa rotacji i budżetu zapytań (do wykonania)

Uzgodniono podział 50/50 budżetu wyszukiwania między aktywne profile MAIN
i pozostałe aktywne profile. Obecny SearchPlanner sortuje według ostatniej
próby, a priorytet jest dopiero kolejnym kryterium. Nie gwarantuje to
podziału budżetu. Rozszerzyć istniejącą rotację ważoną bez nowych usług
i bez zwiększania limitów providerów.

- Rozliczać osobno konteksty, logiczne zapytania i rzeczywiste żądania HTTP,
  w tym paginację Jooble. Podział dotyczy limitowanych wyszukiwań, nie RSS.
- Zachować rotację profili, rynków i wariantów, deduplikację, cooldown
  oraz historię prób. Obsłużyć nieparzyste limity, restart i brak jednej
  grupy bez zagłodzenia pozostałych profili.
- Zweryfikować długookresowy udział obu grup i regresję LEGACY oraz
  STRUCTURED_V1 na testach bez produkcyjnych wywołań providerów.
- Przed szerszą aktywacją profili potwierdzić przyczyny pominięć z 08B/10A.
  Nie zmieniać scoringu ani progów w ramach tej naprawy.

Osobny punkt naprawczy po 08A.R1: obsługa DevOps / Cloud. Obecny enum
SearchProfile.Key nie zawiera tej roli. Sprawdzić rozpoznawanie stanowisk,
klasyfikację CV, ograniczenia schematu i testy przed dodaniem profilu.
Nie zastępować tej roli przypadkowym istniejącym kluczem.

### 08B — pomiar od pobrania do rekomendacji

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

## 09 — więcej wartościowych źródeł

- **09A — odbiór już istniejących integracji.** Najpierw SOLID.Jobs,
  następnie wybrane tablice Greenhouse/Lever/Ashby rzeczywistych pracodawców
  pasujących do profili; Freelancehunt po potwierdzeniu dostępu, warunków
  i kosztów. Remote OK tylko jeśli daje nowe użyteczne wyniki.
  [Stan kontraktów i próby](PROVIDERS.md). Włączać pojedynczo, z limitami
  i deduplikacją; nie aktywować wszystkich na raz.
- **09B — natywne alerty e-mail.** Sprawdzić dostępność alertów Just Join IT,
  No Fluff Jobs, Pracuj.pl, The Protocol, Bulldogjob, RocketJobs i alertów
  projektowych Useme/PeoplePerHour. To lista kandydatów, nie potwierdzenie
  aktualnych możliwości każdego serwisu. Wybrać najpierw 1–2 źródła,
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
  No Fluff Jobs i Just Join IT. Zapisano 471 leadów
  `UNVERIFIED_INCOMPLETE`.
  [Wyniki odbioru i ograniczenia](EMAIL-INGESTION.md#końcowy-odbiór-produkcyjny-czterech-źródeł-09b22).
  Zakres obejmuje pobranie alertów, zapis leadów i wznowienie. Automatyczne
  uzupełnianie opisów, ocena oraz dostawa Gmail → Discord pozostają otwarte.
  Kolejny etap: uzupełnianie treści z zatwierdzonych źródeł i istniejących
  integracji pracodawców przed oceną ofert.
- **09C — rozszerzenie według wyników.** Kolejne źródło dopiero po
  wykazaniu braku pokrycia. Odbiór każdego: realne poprawne odpowiedzi,
  test powtórnego pobrania, świeżość, brak istotnych regresji zasobów
  oraz nowe użyteczne oferty względem działających źródeł. Jeżeli
  próbka jest zbyt mała, nie ogłaszać sukcesu jakościowego.

## 10 — trafność dopasowania

### 10A — porównanie LEGACY i STRUCTURED_V1 na rzeczywistych ofertach

W [odbiorze PR #73](DEPLOYMENT.md#odbiór-produkcyjny-pr-73) potwierdzono
działanie automatycznego zapisu ocen w produkcyjnym cyklu `STRUCTURED_V1`.
Wcześniejszy [odbiór jakości 05D](MATCHING-QUALITY.md) pozostaje punktem
odniesienia do walidacji. Próby HOLDOUT/Independent
nie zawierały ELIGIBLE + RELEVANT, a Top 5 HOLDOUT v2 zawierało trzy
INELIGIBLE przy wymaganym zerze. Nie resetować tych wyników.

Zebrać nową etykietowaną próbę z 08–09 (cel początkowy: 80–120 realnych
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

### 10B — poprawa rzeczywistych przyczyn pominięć

Na podstawie błędów z 10A korygować słownik PL–EN, rozpoznanie ról,
wymagania, interpretację lokalizacji i wynagrodzeń, scoring oraz ranking.
Wykorzystać istniejące oceny kwalifikacji i dowodów. Nie obniżać
wszystkich progów dla uzyskania większej liczby powiadomień.
Wyjaśnić przy każdej rekomendacji 2–3 najważniejsze dopasowania,
braki i warunki do weryfikacji. Porównać zmianę na niezależnej próbie.
Jeśli wynik się nie poprawi, udokumentować przyczynę. Zalecenie pozostania
przy `LEGACY` w takim przypadku pochodzi z okresu, gdy był to aktywny
tryb produkcyjny. Na produkcji działa obecnie `STRUCTURED_V1`.
Odbiór techniczny PR #73 potwierdził zapis ocen, a walidacja jakości
nadal wymaga porównania z `LEGACY` w 10A.

### 10C — ograniczony odbiór STRUCTURED_V1

Dopiero po zaliczeniu jakości aktywować jeden zatwierdzony profil pilotażowo,
z prywatnym przeglądem i kontrolowanym kanałem, bez jednoczesnego
podwajania powiadomień. Porównać rzeczywiste cykle, błędy i zasoby.
Zachować poprzednią rewizję konfiguracji, procedurę powrotu do LEGACY
oraz historię ocen i outbox. Kolejne profile dodawać pojedynczo.

## 11 — od rekomendacji do aplikacji

Kolejność prac to 11C w tym tygodniu (14–20 grudnia 2026), następnie
Application Tracking i Recruitment Tracking w 11B. Codzienna krótka lista
z 11A pozostaje w planie, ale ma niższy priorytet.

### 11C - Application Assistance (w tym tygodniu)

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

- **11C.2 - wsparcie aplikowania przez Discord.** W prywatnym powiadomieniu
  Discord wskazać wybrane CV, zalecany język
  aplikacji i wersję językową CV oraz dodatkowe załączniki, jeśli odpowiadają
  na wymagania oferty (np. certyfikat kursu Java lub materiały z LinkedIn).
  Uzasadnić wybór, wskazać braki względem wymagań i podać krótkie wskazówki
  do aplikacji na podstawie zatwierdzonych faktów o kandydacie.
- **11C.3 - list motywacyjny na żądanie.** Po zaakceptowaniu oferty
  przez użytkownika wygenerować gotowy,
  spersonalizowany Cover Letter do rekrutera przez istniejący mechanizm
  Discord. Korzystać wyłącznie z zatwierdzonych faktów o kandydacie, bez
  dopisywania doświadczenia. Wykorzystać istniejące mechanizmy AI i kontroli
  kosztów. Wysyłka aplikacji pozostaje ręczna.
- Sprawdzić, czy wsparcie oszczędza czas. Osobny panel webowy rozważyć
  tylko wtedy, gdy Discord faktycznie utrudnia pracę.

### 11B - historia aplikacji i informacja zwrotna

1. **Application Tracking (kolejny wysoki priorytet).** Rozszerzyć istniejącą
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

### 11A - codzienna krótka lista

Zaprojektować jeden widok z najlepszymi aktualnymi ofertami, warunkami
do sprawdzenia i osobno wskazanymi rolami awaryjnymi.
Tryb INSTANT stosować tylko dla naprawdę mocnych, zgodnych okazji, a
dla dziennego digestu przyjąć limit 5–10 nowych pozycji jako punkt wyjścia do uzgodnienia po teście. Unikać ponownej wysyłki tej samej oferty. Pokazać link, źródło,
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

## 12 — opcjonalna semantyka i wyszukiwanie wektorowe

HNSW to indeks przybliżonego wyszukiwania najbliższych wektorów, nie model
embeddingów ani algorytm oceny dopasowania. W obecnym LEGACY
`OfferProcessor` liczy cosinus w Javie; deduplikacja ofert opiera się
na tożsamości i rewizjach. Opcjonalny E5 w STRUCTURED_V1 używa osobnego
cache 384D i podobieństwa w Javie. Audyt 07C.1A nie wykazał wywołań ANN
w aktywnych ścieżkach biznesowych. Indeksy zachować z uwagi na schemat
i start Spring AI; nie przebudowywać ich teraz. Sam HNSW nie poprawi
trafności rekomendacji ani nie obniży kosztu inferencji.

- **12A — jakość reprezentacji, tylko przy wykazanej luce.** Jeśli 10
  pokaże pomijanie parafraz, kompetencji pokrewnych lub ogłoszeń PL–EN,
  porównać deterministyczne reguły, local-v1 i istniejący E5 na tym samym
  korpusie. [Odbiór E5](EMBEDDINGS.md#odbiór-sprzętowy-i-aktywacja)
  obejmuje zgodność CPU TS-451, limit 512 MiB, p95 do 10 s, cykl do 90 s,
  Recall@3 >= 80% i MRR wyższy niż local-v1. Oprócz tego wymagać poprawy
  użytecznych rekomendacji w 10A. Zewnętrzny model lub reranker z 05B.1
  i AI 05C tylko po wykazaniu dodatkowej korzyści, zatwierdzeniu kosztów
  i zakresu danych; nie wysyłać pełnego profilu, nie włączać płatnych
  usług automatycznie. Jeśli reguły wystarczą, pominąć etap.
- **12B / 07C.1B — ewentualne wyszukiwanie wielu ofert po podobieństwie.**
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
  historycznego HNSW w ramach 08–11.

Najbliższe prace prowadzić według kolejności z etapu 11. Prace nad źródłami,
jakością danych i scoringiem zachowują kolejność 08 → 09 → 10, a pomiary
jakości i zasięgu mogą odbywać się równolegle. Każdy etap ma mały zakres,
mierzalny odbiór i osobny PR. Bez rozbudowy infrastruktury „na zapas”.
