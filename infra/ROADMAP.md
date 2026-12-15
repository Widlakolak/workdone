# Roadmapa — skuteczność wyszukiwania pracy

Cel: WorkDone ma regularnie dostarczać aktualne, możliwe do wykorzystania
oferty, które warto otworzyć i na które można aplikować. Liczba pobranych
rekordów, liczba modeli AI i szybkość indeksu nie są same w sobie sukcesem.
Najpierw mierzę użyteczność, potem poprawiam konkretny etap pipeline.

## 07C.3–07C.4 — domknięcie infrastruktury

- 07C.3: obserwacja produkcji przez co najmniej 24 h, automatyczne skany,
  rzeczywiste nowe dostawy (jeżeli pojawi się kwalifikująca oferta),
  uzgodnienie przyrostów danych, błędy i zasoby. Zweryfikowana kopia PG17
  na QNAP i zachowanie dotychczasowych materiałów migracji.
  [Lista kontroli](pg17/07C2-results.md#07c3--stabilizacja-otwarte).
- 07C.4: naprawić `deploy.sh --check` na QNAP bez osłabiania praw PGDATA,
  zachować sprawdzenie wersji, obrazu, mountu i wyłącznego dostępu;
  przestawić domyślną regresję na faktycznie używane PG17/V24 po zaliczeniu
  stabilizacji. PG15 pozostawić jako opcjonalny test zgodności, dopóki
  ma uzasadnienie. Jeżeli istniejące kopie lokalne nie są odświeżane,
  zapewnić prosty, sprawdzalny backup na QNAP bez dodatkowych usług.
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
- **09C — rozszerzenie według wyników.** Kolejne źródło dopiero po
  wykazaniu braku pokrycia. Odbiór każdego: realne poprawne odpowiedzi,
  test powtórnego pobrania, świeżość, brak istotnych regresji zasobów
  oraz nowe użyteczne oferty względem działających źródeł. Jeżeli
  próbka jest zbyt mała, nie ogłaszać sukcesu jakościowego.

## 10 — trafność dopasowania

### 10A — porównanie LEGACY i STRUCTURED_V1 na rzeczywistych ofertach

Produkcja pozostaje LEGACY. Dotychczasowy [odbiór jakości 05D](MATCHING-QUALITY.md)
nie uzasadnia automatycznego przełączenia: wcześniejsze HOLDOUT/Independent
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

### 10B — poprawa rzeczywistych przyczyn pominięć

Na podstawie błędów z 10A korygować słownik PL–EN, rozpoznanie ról,
wymagania, interpretację lokalizacji i wynagrodzeń, scoring oraz ranking.
Wykorzystać istniejące oceny kwalifikacji i dowodów. Nie obniżać
wszystkich progów dla uzyskania większej liczby powiadomień.
Wyjaśnić przy każdej rekomendacji 2–3 najważniejsze dopasowania,
braki i warunki do weryfikacji. Porównać zmianę na niezależnej próbie;
gdy wynik nie jest lepszy, pozostawić LEGACY i udokumentować przyczynę.

### 10C — ograniczony odbiór STRUCTURED_V1

Dopiero po zaliczeniu jakości aktywować jeden zatwierdzony profil pilotażowo,
z prywatnym przeglądem i kontrolowanym kanałem, bez jednoczesnego
podwajania powiadomień. Porównać rzeczywiste cykle, błędy i zasoby.
Zachować poprzednią rewizję konfiguracji, procedurę powrotu do LEGACY
oraz historię ocen i outbox. Kolejne profile dodawać pojedynczo.

## 11 — od rekomendacji do aplikacji

Najpierw wykorzystać istniejący panel Discord i zapis decyzji
[Aplikowano/Odrzuć](MANUAL-IMPORT.md#import-i-decyzje-w-discordzie).

- **11A — codzienna krótka lista.** Zaprojektować jeden użyteczny widok:
  aktualne najlepsze oferty, osobno warunki do sprawdzenia i ewentualne
  role awaryjne. INSTANT tylko dla naprawdę mocnych, zgodnych okazji;
  dzienny digest z limitem np. 5–10 nowych pozycji, do uzgodnienia po
  teście. Nie wysyłać w kółko tej samej oferty. Pokazać link, źródło,
  datę, lokalizację, wynagrodzenie (jeśli znane), krótkie uzasadnienie
  i przyciski decyzji. Nie włączać digestu przed jego odrębnym odbiorem.
- **11B — zamknięta pętla informacji zwrotnej.** Uzupełnić decyzje o prosty
  powód odrzucenia oraz stan rekrutacji, jeśli obecny model nie wystarcza.
  Rozdzielić odrzucenie przez użytkownika, brak odpowiedzi i odrzucenie
  przez pracodawcę. Zmiany preferencji proponować, nie uczyć ani aktywować
  automatycznie na podstawie małej próbki.
- **11C — wsparcie aplikowania.** Dla wybranej oferty porównanie z
  zatwierdzonymi faktami CV, lista braków i propozycja krótkiego tekstu
  aplikacyjnego. Bez wymyślania doświadczenia i bez automatycznego
  aplikowania. Najpierw przetestować czy oszczędza czas; osobny panel
  webowy tylko jeśli Discord faktycznie utrudnia pracę.

Cotygodniowy wynik: liczba unikalnych aktualnych ofert wartych aplikacji,
otwartych ofert, aplikacji, odpowiedzi i rozmów; czas od publikacji do
powiadomienia i udział odrzuceń z powodu błędnego dopasowania.
Docelowy efekt: więcej trafnych aplikacji przy mniejszej ilości ręcznego
przeszukiwania, nie gwarancja odpowiedzi pracodawców.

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

Kolejność 08 → 09 → 10 → 11 jest priorytetem, ale pomiary jakości i
zasięgu mogą być wykonywane równolegle. Każdy etap ma mały zakres,
mierzalny odbiór i osobny PR. Bez rozbudowy infrastruktury „na zapas”.
