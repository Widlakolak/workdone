# Dopasowanie wieloprofilowe

## Aktywacja

`LEGACY` jest trybem domyślnym, także w zapisanych wcześniej rewizjach.
Aby przełączyć tryb, trzeba zatwierdzić fakty kandydata i przygotować jawnie
włączone profile z kryteriami wyszukiwania oraz rynkami. Syntetyczny przykład
fragmentu konfiguracji profilu obejmuje słowo `Java`, kraj `PL`, tryb
`REMOTE` i profil `JAVA_BACKEND`.

1. Zapisać rewizje wybranych profili przez `POST /api/admin/config/profiles/{key}/revisions`.
2. Zapisać pełną rewizję przez `POST /api/admin/config/revisions` z
   `settings.matchingMode = "STRUCTURED_V1"`. Zachować mapę odwołań do
   wszystkich dziewięciu profili i wskazać nowe rewizje wybranych profili.
3. Aktywować rewizję przez `POST /api/admin/config/revisions/{revision}/activate`
   z aktualnym `expectedActivationVersion`.

Przed uruchomieniem obrazu sprzed etapu 05A należy przywrócić aktywną
rewizję zapisaną w formacie bez pola `matchingMode`. Starszy backend
odrzuca to pole przy odczycie konfiguracji. Zgodność schematu i procedurę
przywracania kopii opisuje [dokumentacja wdrożenia](DEPLOYMENT.md).

Każdy cykl przypina konfigurację, wybrane skuteczne preferencje, wersję
zatwierdzonych faktów i czas oceny. Aktualizacje obowiązują od następnego
cyklu. Przy pustym planie cykl czeka na konfigurację. Przy poprawnym planie
i braku faktów zatwierdzonych oferty trafiają do kolejki, a pobranie zadań
czeka na zatwierdzenie. Metryki są dostępne w
`GET /api/admin/test/ingestion-metrics`.

## Wymagania i dowody

Od wersji `pl-en-v5` fraza „Software Developer in Test” wskazuje `QA_AUTOMATION`, tak jak SDET.
Słownik grupuje pełne frazy po normalizacji Unicode, wielkości
liter, polskich znaków i łączników. Dłuższy alias ma pierwszeństwo. Typowe
pary to Developer i Programista oraz Software Engineer i Inżynier
oprogramowania. Java, JavaScript i wymagania dotyczące konkretnych wersji
Javy pozostają odrębnymi dowodami. Jawna relacja między technologiami lub
rolami ma mniejszą wagę niż równoważny alias.

Rozpoznanie roli korzysta z tytułu, potwierdzającego go zakresu pracy,
jawnych wymagań oraz strukturalnych umiejętności z listingu. Ogólny tytuł
programistyczny wymaga kontekstu backendowego lub pełnego stosu. Zlecenie
freelance może mieć rolę rozpoznaną z tytułu zadania lub zakresu projektu.
Wersja algorytmu zapisanej oceny to `structured-v8`. Wartość
`STRUCTURED_V1` pozostaje identyfikatorem istniejącego trybu konfiguracji.
[Zakres reguł i odbiór 05D.4a](MATCHING-QUALITY.md#odbiór-05d4a)

Ekstrakcja analizuje do 24 000 znaków wejścia i 180 jednostek tekstu po
normalizacji, po maksymalnie 800 znaków każda. Jednostką jest nagłówek,
pozycja listy, wiersz tabeli lub zdanie. HTML zachowuje granice bloków,
nagłówków i komórek. Komentarze oraz treść skryptów, szablonów i stylów
są pomijane. Limit surowego wejścia i pominięte jednostki są widoczne w
`textLimits` raportu offline. Nadmiarowo długi fragment nie jest
interpretowany na podstawie urwanego początku.

Nagłówki PL/EN określają siłę wymagań i zamykają poprzednią sekcję.
Rozpoznawanie uwzględnia końcową interpunkcję, w tym wielokropek.
Rozpoznane nagłówki modelu pracy, lokalizacji biura, zakresu projektu,
benefitów i informacji o ofercie zamykają wcześniejsze wymagania.
Polskie warianty obejmują `Zakres realizowanych usług`, `Zakres
świadczonych usług`, `Model współpracy` i `Co oferujemy w ramach
współpracy`. Samodzielne poziomy technologii, np. `Junior` lub `Regular`, są etykietami
listingu. Zakres pracy oraz jawny stos technologiczny mogą dostarczyć
kontekstu roli.
Umiejętności z listingu z poziomem typu `advanced` mają znaczenie
kontekstowe, a etykieta `NiceToHave` oznacza preferencję. Wymóg językowy
może mieć poziom z tej samej komórki lub następnego wiersza. Powtórzenie
języka z takim samym lub słabszym poziomem i siłą scala się z mocniejszym
wymaganiem. Metadane oznaczone jako wywnioskowane są pomijane przy
wydobywaniu umiejętności i języków z listingu.

Koniunkcja jest listą oddzielnych wymagań. W pojedynczej grupie `OR` lub
`AND/OR` wystarcza dowolny wariant. Jawne `plus` wydziela niezależną
koniunkcję, np. `Python and/or TypeScript, plus SQL`. Przecinek ze
spójnikiem `and` lub `oraz` wydziela osobny warunek po kompletnej,
płaskiej alternatywie. Zapis `Python and/or C#, and solid engineering
practices (Git, testing, CI/CD)` daje alternatywę Python lub C# oraz
oddzielne wymagania Git i CI/CD. Mieszane `OR` i `AND` o niepewnym grupowaniu, ukośnik o nieustalonym znaczeniu oraz
nierozpoznany wariant obowiązkowy trafiają do `ambiguous` jako odwołanie
do jednostki tekstu. Płaski wiersz technologii powtarzający gałąź jawnej
obowiązkowej alternatywy nie staje się osobnym wymaganiem. Jawne
niezależne wymagania pozostają w ocenie. Złożone preferencje są
pomijane, gdy płaski model nie pozwala zachować ich znaczenia.

Staż przechowuje dolną i górną granicę oraz kontekst komercyjny,
zawodowy, projektowy, edukacyjny, przenoszalny lub nieokreślony. Parser
może powiązać jedno wymaganie stażu z bezpośrednio następującą, jawną
deklaracją równoważności w tej samej sekcji. Sformułowanie `typically`
pozostawia siłę stażu nieokreśloną przy braku jawnego minimum.
Warunek zastępczy bez mierzalnego kryterium pozostaje do weryfikacji,
jeżeli nie da się potwierdzić podstawowego wariantu.

Pole `Role:`, `Job title:` lub `Stanowisko:` na początku opisu może
rozstrzygnąć ogólny tytuł ogłoszenia lub doprecyzować ogólną rolę
programistyczną. Polskie sformułowanie rekrutacyjne, np. `poszukujemy
specjalisty ds. automatyzacji`, może dostarczyć jawnej roli przy ogólnym
tytule. Sprzeczne pola i instrukcje dla agentów blokują ten sygnał.
[Weryfikacja 05D.4b](MATCHING-QUALITY.md#odbiór-05d4b)

## Kwalifikacje 05D.4d

W `ApprovedEvidence` używam tylko wpisów `ACCEPTED` z przypiętej wersji.
Każdy wynik wskazuje wymaganie, powód, stan, punkty i numery wpisów
`candidateEntries`. [Pochodzenie faktów](PERSISTENCE.md#wykorzystanie-zatwierdzonych-faktów-w-05d4d)
można sprawdzić bez kopiowania tekstu CV do oceny.

### Rola i zakres pracy

Rozpoznanie roli w ogłoszeniu i wybór profilu poprzedzają ocenę kandydata.
`WorkActivities` łączy opis, odpowiedzialności i stos w obrębie jednego
wpisu. Zatrudnienie może potwierdzić rolę zawodową. Zadania wykonane
w innej roli mogą stanowić dowód przenoszalny. Projekt własny ma osobny
kod `ROLE_PROJECT`. Nazwa projektu i adres repozytorium nie uczestniczą
w rozpoznawaniu. W pierwszej kolejności wybieram zgodną rolę zawodową,
potem zgodną praktykę, rolę pokrewną i udokumentowane zadania przenoszalne.

- Budowa usług lub REST API potwierdza backend. Jednoznaczny opis projektu
  REST API może też mieć potwierdzenie w stosie Java i Spring Boot. Do pełnego
  stosu szukam wykonania części serwerowej i klienckiej. Samo React w stosie
  nie potwierdza budowy interfejsu.
- Integracja zewnętrznych API i automatyzacja procesu dają odrębne sygnały.
  Wdrożenie wyszukiwania semantycznego z modelem językowym i embeddings
  jest dowodem integracji. Nie wywodzę roli ML z użycia modelu, DevOps
  z Dockera ani data science z Pythona.
- Testowanie API i regresja wspierają QA. Automatyzacja wymaga osobnego
  dowodu. Testy API nie potwierdzają budowy backendu. Do wdrożeń szukam
  konfiguracji i wdrożenia systemu, do analityki łączę SQL, raportowanie
  i analizę danych. Sama nazwa stanowiska wsparcia nie wystarcza do transferu.
- Przy braku powiązania zapisuję `ROLE_UNKNOWN` i `UNKNOWN`. Wcześniejsze
  `ROLE_UNRELATED` przypisywało sprzeczność także przy niepełnym profilu.

### Technologia i obowiązkowe zadania

Zatrudnienie i kontrakt z dowodem dokumentowym potwierdzają kontekst
komercyjny. Staż zawodowy obejmuje także praktyki i zatwierdzone
zatrudnienie bez dokumentu. Przy `Skill` z kontekstem `COMMERCIAL`
wymagam dokumentu lub jawnej liczby miesięcy. Pozostałe takie deklaracje
traktuję jako `SELF_REPORTED`. Zatwierdzenie wpisu potwierdza jego treść
w granicach podanego kontekstu.

Dla zwykłego wymogu technologicznego potrzebna jest praktyka. Deklaracja,
kurs lub edukacja dają częściowe punkty, ale pozostawiają obowiązkowy
warunek w stanie `UNKNOWN`. Dla preferencji dopuszczam je jako słabsze
dowody. Jawne `professional` wymaga praktyki zawodowej lub komercyjnej,
a `commercial` wymaga komercyjnej. Poziom zaawansowany i użycie produkcyjne
sprawdzam po jednoznacznym oznaczeniu w `documentedProficiency` wpisu
praktycznego lub zawodowego. Nie ustalam poziomu na podstawie stażu.
Niejednoznaczne przypisanie różnych określeń do kilku technologii
pozostawiam do przeglądu.

W każdej gałęzi alternatywy wybieram najpierw adekwatność, potem punkty.
Wystarczy jeden potwierdzony wariant. Do twardego wykluczenia potrzebuję
jawnego zaprzeczenia wszystkich wariantów obowiązkowych. Sprzeczne
dowody zachowują indeksy obu stron i stan `UNKNOWN`. Java 17 potwierdza
ogólną Javę, a zaprzeczenie dotyczące wyłącznie wersji 17 nie wyklucza
innych wersji. Ogólnego czasu użycia Javy nie przepisuję na wersje
odczytane z `sourceLabels`.

Jawne obowiązkowe zadania, np. testowanie API, zachowują wymagany kontekst
w `requiredTransfers`. Podobne zadanie może dać częściowe punkty. Samo
podobieństwo nie rozstrzyga warunku obowiązkowego.

### Staż, języki i stopnie

- Dla roli scalam osobno przedziały pewne i możliwe z pasujących wpisów
  zatrudnienia, do dnia oceny w UTC. Zachowuję precyzję roku, miesiąca
  lub dnia. Tylko rola potwierdzona w stanowisku dostarcza dat. Zadania
  przenoszalne ze wsparcia nie dostarczają miesięcy pracy w QA.
- Dla technologii okres zatrudnienia z wpisem o jej użyciu wyznacza
  wyłącznie możliwą górną granicę. Bez jawnego czasu użycia dolna granica
  pozostaje `null`. Wybieram największą udokumentowaną liczbę miesięcy
  z właściwego kontekstu. Nie dodaję jej do zatrudnienia ani innych
  niedatowanych liczb. Same deklaracje, data kursu i projekt bez dat
  nie potwierdzają czasu praktyki.
- Wymóg wspólny dla Java i Spring Boot oceniam dla obu technologii.
  Decyduje krótszy potwierdzony czas. Przy braku jednego dowodu nie
  potwierdzam całości. Nie stwierdzam na tej podstawie równoczesnego użycia.
  W płaskiej alternatywie wystarczy jeden wariant. Niejasne grupowanie
  pozostaje w `ambiguous`.
- Niedobór potwierdzonego stażu pozostaje widoczny, także w granicach
  `experienceShortfallMonths`. Kod `EXPERIENCE_SHORTFALL_TOLERATED`
  opisuje preferencję użytkownika. Przy obowiązkowym stażu nadal ustawiam
  `mandatoryUncertainty`. Jeżeli próg leży wewnątrz przedziału, zapisuję
  `EXPERIENCE_PRECISION_REVIEW`.
- Wymagam potwierdzonego ukończenia i rozpoznanego stopnia. Niepełne
  studia pozostają nierozstrzygnięte. Gdy wszystkie udokumentowane
  stopnie są niższe od wymaganego, zapisuję `DEGREE_LEVEL_INSUFFICIENT`
  bez twardego wykluczenia. Przy wyraźnym wyjątku, np. dyplom lub dwa
  lata praktyki z Javą, sprawdzam zakres i czas wariantu zastępczego
  oraz `degreeSubstitution`. Nie przenoszę osobnego wymogu stażu na
  ogólną klauzulę równoważności. Przy nieokreślonych kryteriach potrzebna
  jest weryfikacja.
- Bez progu językowego wystarczy zatwierdzony fakt znajomości języka.
  Dla jawnego minimum porównuję CEFR. Potwierdzony niższy poziom
  obowiązkowego języka wyklucza ofertę, a brak poziomu lub sprzeczne
  poziomy wymagają przeglądu.

Reguły PL/EN są ograniczone do rozpoznanych sformułowań. Nie rozstrzygają
dowolnych opisów, odpowiedzialności podzielonej między osoby, wszystkich
negacji, wielokrotnie zagnieżdżonych alternatyw ani równoważności
bez kryteriów pracodawcy.

## Oceny i rekomendacje

Kwalifikowalność jest oceniana dla każdego pasującego aktywnego profilu
przed oceną dowodów. Twarde wykluczenie daje wynik `EXCLUDED` bez
punktacji. Niezależnie zachowywane są `REVIEW_REQUIRED`,
`EMERGENCY_ONLY` i `ELIGIBLE`.

W 05D.4c warunek dotyczący kraju kandydata jest oceniany także przy
nieznanym trybie pracy. Zakres pracy zdalnej i warunki biurowe są
przypisane do odpowiednich wariantów. Składnik lokalizacji korzysta
z wariantu wybranego w kwalifikowalności. Dostępność projektu jest
sprawdzana względem czasu oceny, także przy powtórzeniu pomiaru offline.
[Szczegóły reguł i ograniczeń](ELIGIBILITY.md)

`M = (35 × kompetencje + 25 × doświadczenie + 20 × rola + 10 × poziom + 10 × kompetencje przenoszalne) / 100`

`P = (50 × M + 20 × lokalizacja + 15 × wynagrodzenie + 10 × priorytet profilu + 5 × świeżość) / 100`

| Składnik | Punkty |
| --- | --- |
| Kompetencje | 100 za właściwe użycie zawodowe lub komercyjne, 90 za praktykę, 70 za deklarację, 60 za kurs lub edukację, 50 za związek pośredni, brak dowodu lub niepotwierdzony wymagany kontekst, 0 za potwierdzoną niezgodność. W tym składniku oceniam też stopnie i języki. |
| Doświadczenie | 100 po potwierdzeniu minimum. Poniżej progu liczę udział potwierdzonych miesięcy w wymaganym minimum. Brak porównywalnego czasu lub nierozstrzygnięta równoważność daje 50. |
| Rola i poziom | Rola zawodowa 100, zgodna projektowa lub inna praktyka 90, pokrewna 75, kompetencje przenoszalne 65, brak dowodu 50. Poziom stanowiska odzwierciedla preferencje użytkownika - preferowany 100, zaakceptowany 80, warunkowy lub nieznany 50. |
| Kompetencje przenoszalne | 100 za zadanie potwierdzone oddzielnym wpisem, 75 za częściowy związek, 50 za brak dowodu. Powtórnie użyty wpis może potwierdzić warunek bez dodatkowych punktów. |
| Lokalizacja | 100 za potwierdzoną zgodną pracę zdalną, 85 za preferowaną hybrydę, 70 za inną akceptowaną formę, 50 za brak pewności, 25 za tryb awaryjny. |
| Wynagrodzenie | 100 za zakres powyżej celu, 75 za zakres spełniający minimum, 50 za zakres obejmujący minimum, brak kwoty lub brak porównywalności, 0 przy całym zakresie poniżej minimum. |
| Priorytet i świeżość | Profil MAIN/HIGH/MEDIUM/LOW daje 100/85/65/40. Publikacja do 24 h, 3, 7 i 14 dni daje odpowiednio 100/85/60/30. Starsza publikacja daje 10, a nieznana lub przyszła 50. |

Wagi pozostają stałe. Brak wymagania daje neutralne 50 i
`applicable=false`. Przy całkowitym braku dowodów dla istniejącego wymogu
też przyznaję 50, ale uwzględniam `UNKNOWN` w mianowniku pokrycia.
Wymaganie obowiązkowe ma dwukrotną wagę preferencji w średniej składnika.
Niespełniona preferencja może obniżyć średnią bez blokowania kwalifikacji.
Alternatywę wynikającą już z silniejszego wymogu pojedynczego zachowuję
w ustaleniach bez ponownego wkładu do średniej i pokrycia. Jeden wpis
może dokumentować różne rzeczy, np. rolę i konkretne technologie.
W składniku przenoszalnym pomijam wykorzystane wpisy.

Pokrycie mierzy rozstrzygalność ocenianych pozycji. W każdym składniku
liczę `(supported + contradicted) / (supported + contradicted + unknown)`.
Ważę te udziały wagami M tylko wśród składników z ocenianymi pozycjami.
Przy braku pozycji wynik to 0%. Przykładowo jawnie niższy poziom języka
może dać 100% pokrycia i 0 punktów. Pokrycie nie mierzy kompletności
ekstrakcji tekstu ani odsetka spełnionych wymagań. Osobno sprawdzam
`mandatoryUncertainty`, również dla nierozpoznanych fragmentów
obowiązkowych w `ambiguous`.

`INSTANT` wymaga P ≥ 85, M ≥ 75, pokrycia ≥ 70%, rozstrzygniętych
warunków obowiązkowych, kwalifikowalności i uprawnienia do ścieżki
natychmiastowej. `DIGEST` zaczyna się od P = 65, `TRACKING` od P = 45,
a niższe wyniki mają pasmo `ARCHIVED`. Zapis pasma i zezwolenie na
wysłanie są osobne. Tryb awaryjny może wystąpić w dozwolonym podsumowaniu
z oznaczeniem. Wybór główny porównuje kolejno wykluczenie, dozwolone pasmo,
P, M, pokrycie, priorytet profilu i klucz profilu.

Rezerwacja powiadomienia sprawdza aktualną rewizję oferty, wybraną ocenę,
obie wersje aktywacji, decyzję, ścieżkę i poprzednie próby. Import ręczny
i ręcznie zapisana ocena zachowują blokadę wysyłki. Fallback w legacy
obejmuje pasma INSTANT i DIGEST i jest oznaczony jako awaryjny. Fallback w
trybie STRUCTURED_V1 jest odłożony do etapu outbox.

### Routing i prezentacja 05D.4e

Pasmo dotyczy oceny głównej. Dla każdej oferty zachowuję wszystkie
pasujące profile. Priorytet profilu działa już w P (różnica MAIN - LOW
to maksymalnie 6 punktów P), a seniority w M. Nie doliczam ich drugi raz
w rankingu. Tryb pracy i wynagrodzenie wpływają na P po ocenie warunków
profilu. Twarde wykluczenie kończy ocenę przed naliczeniem punktów.

| Ścieżka w STRUCTURED_V1 | Warunki |
| --- | --- |
| INSTANT | Progi P, M i pokrycia podane wyżej, ELIGIBLE, zgoda Eligibility, rozstrzygnięte wymagania obowiązkowe, zgoda źródła i profilu. Brak zgody na INSTANT ogranicza najwyższe osiągalne pasmo do DIGEST. |
| PENDING | Wymaga pasma INSTANT i dodatkowej zgody na PENDING. Panel nie podnosi pasma. |
| DIGEST | Wymaga pasma DIGEST lub INSTANT, zgody źródła i ścieżki DIGEST. Może zawierać REVIEW_REQUIRED z oznaczeniem `[Do weryfikacji]` oraz EMERGENCY_ONLY z oznaczeniem `[Tryb awaryjny]`. |

Brak listy tras oznacza domyślną zgodę, pusta lista wyłącza wszystkie
trasy. Ręczny import, niedostępna publicznie oferta pracodawcy i ograniczony
dostęp do projektu marketplace blokują powiadomienia. Dla marketplace
sprawdzam otwarcie, termin, Plus i dostęp osobisty w chwili oceny.
`reportable` w ewaluacji oznacza zgodę na INSTANT lub DIGEST po wcześniejszych
etapach. Nie mierzy dostawy. Stan oferty, historia prób, decyzja użytkownika,
aktywacje, rewizja, rezerwacja i włączenie transportu nadal ograniczają wysyłkę.
SQL pobiera do 20 pozycji według P i ID. Nowy ranking służy do przeglądu
offline i nie zmienia tej kolejki.

W raportach `presentation` porównuję trzy widoki przy jednakowym limicie.
Uwzględniam ocenione oferty z pasm INSTANT i DIGEST, również przy wyłączonej
wysyłce. TRACKING wymaga M powyżej neutralnych 50. Pomijam oceny kontrolne
spoza planu, brak profilu, EXCLUDED, ARCHIVED i projekty marketplace
z nieustalonym lub ograniczonym dostępem. Przyczyny pozostają w ocenie.

- `global` porządkuje według malejącego P, następnie M i rosnącego ID.
- `categories` wybiera najpierw po jednym przedstawicielu obszaru.
  Rozróżniam programowanie Java i full stack, integracje i automatyzację,
  QA i wsparcie, pozostałe zatrudnienie oraz freelance. Typ zlecenia
  ma pierwszeństwo przed kluczem profilu głównego.
- `sectioned` w R2 chroni dwie pierwsze oferty globalne dla K >= 3.
  Przy K równym 1 lub 2 chroni lidera. Ochrona dotyczy obecności w wyniku.
  Po wyborze grupuję wpisy w kolejności ELIGIBLE, REVIEW_REQUIRED,
  EMERGENCY_ONLY. Wewnątrz sekcji stosuję ten sam porządek P, M i ID.
  Rodzaj weryfikacji nie wyprzedza punktacji w sortowaniu.

W obu wariantach z kategoriami wykorzystuję wybór z 05D.2. Po uwzględnieniu
chronionych pozycji daję po jednym miejscu jeszcze niereprezentowanym
obszarom według kolejności globalnej. Przedstawiciel wymaga M > 50
i pasma co najmniej DIGEST. Pomijam w tej fazie tryb awaryjny i konflikty.
Przy nierozstrzygniętym wymogu obowiązkowym wymagam do rezerwacji M >= 75.
Chroniona pozycja spełniająca te warunki reprezentuje już swój obszar.
Pozostałe miejsca uzupełniam globalnie, bez kwot minimalnych. Wszystkie
sekcje dzielą jeden limit. Zgoda na powiadomienia nie daje dodatkowego
pierwszeństwa. Miejsce w widoku nie zmienia uprawnień do wysyłki.

`TERMS` obejmuje m.in. brak kwoty, stawkę bez porównywalnego okresu lub
kursu, nieznany zasięg pracy zdalnej i niejasne dni w biurze. Dokładne
kody znajdują się w `eligibilityFindings`. Przy `MANDATORY_EVIDENCE`
sprawdzam ustalenia Qualification, np. brak technologii lub potwierdzenia
czasu komercyjnego. `INCOMPLETE_DESCRIPTION` wykorzystuje ręczną adnotację
PARTIAL wyłącznie do opisu wybranej pozycji. Nie zakładam dostępności
tej adnotacji w produkcji. `CONFLICT` obejmuje sprzeczne ustalenia Eligibility lub
sprzeczność dowodów technologii. Grupa wskazuje powód kontroli.
Nie potwierdza żadnego brakującego warunku.

## API i historia

Trasy pod `/api/admin/assessments` wymagają tokenu właściciela, a odpowiedzi
mają `Cache-Control: no-store`.

| Metoda i ścieżka względna | Zastosowanie |
| --- | --- |
| `GET /{offerId}` | Bieżąca rewizja i stan oceny `CURRENT`, `STALE` albo `NONE` |
| `GET /{offerId}/revisions/{offerRevision}?limit=10&before={batchId}` | Historia wskazanej rewizji, do 20 partii na stronę |
| `GET /{offerId}/legacy?limit=10&before={assessmentId}` | Metadane ocen sprzed powiązania z rewizją oferty |
| `POST /{offerId}/revisions/{offerRevision}/preview?configurationRevision={revision}&candidateVersion={version}` | Obliczenie podglądu z wybranych wersji bez zapisu |
| `POST /{offerId}/revisions/{offerRevision}/evaluate?configurationRevision={revision}&candidateVersion={version}` | Jawny zapis oceny ręcznej, również dla starszej treści |
| `POST /{offerId}/revisions/{offerRevision}/requeue` | Ponowna ocena aktualnej rewizji we wspólnej kolejce. Wysyłka pozostaje wyłączona dla wznowienia |

Automatyczna partia ocen i ukończenie zadania są zapisywane w jednej
transakcji. Stara ocena pozostaje w historii po zmianie treści, konfiguracji
lub aktywacji kandydata. Baza odrzuca modyfikację zapisanych partii i
ocen. W kolejce obowiązuje limit 32 zadań oraz dotychczasowe dzierżawy
i ponowienia.

## Zakres odbioru

Dwujęzyczne przypadki testowe są w
[`corpus-v1.json`](../backend/src/test/resources/matching/corpus-v1.json).
Korpus mierzy zgodność reguł regresji. Ocena strukturalna jest lokalna.
Porównanie jakości rekomendacji uruchamia się zgodnie z
[instrukcją pomiaru offline](MATCHING-QUALITY.md).
Etap 05B dodaje opcjonalną diagnostykę wielojęzyczną. Słownik PL–EN nadal
rozpoznaje znane aliasy. E5 pozwala porównywać także parafrazy spoza słownika.
Rozszerzenie dopisuje wynik po ocenie deterministycznej. Porównanie korzysta
wyłącznie z zatwierdzonej wersji kandydata i treści ocenianej rewizji oferty.
Limit wynosi osiem nowych inferencji i 90 sekund na cykl. Przy niedostępnym
workerze zapisywana jest zwykła ocena z powodem niedostępności diagnostyki.

Podgląd z parametrem `semantic=true` korzysta z tych samych limitów i jest
tylko do odczytu. Właściciel może sprawdzić gotowość i zajętość cache przez
`GET /api/admin/assessments/semantic`. Wyniki automatycznych ocen są w
`summary.semantic`. [Protokół i odbiór](EMBEDDINGS.md)

Odbiór po MVP obejmuje ponowne przetworzenie ośmiu dokumentów parserem v2,
akceptację faktów, aktywację docelowych profili oraz sprawdzenie polskich
i angielskich ofert, stażu zawodowego i projektowego, wynagrodzeń,
geografii, pokrycia, wyboru głównego, kolejek, powiadomień i zasobów QNAP.

## Etap 05C

Według powiadomienia GroqCloud przekazanego przez właściciela od
14 grudnia 2026 r. Free tier przewiduje do 10 żądań na minutę i 100 na
dzień na model. Przekroczenie zwraca HTTP 429. Dotychczasowe klucze
zachowują ważność. Limity organizacji wymagają potwierdzenia przed
aktywacją.

Proponowany budżet WorkDone na model to 8 żądań na minutę i 80 dziennie,
w tym maksymalnie 60 automatycznych i 20 ręcznych we wspólnej puli.

### 05C.1 - kontrola wywołań

W skanie legacy `OfferAnalysisFacade` korzysta z opcjonalnego
`OfferScoringService`. Harmonogram rozpoczyna przebieg automatyczny, a panel
REST i Discord ręczny. Liczy się sposób rozpoczęcia skanu, niezależnie od
źródła ogłoszenia. Sam import oferty nie wysyła żądania AI. Wynik oceny
czytelności ogłoszenia nie zmienia lokalnego dopasowania ani powiadomień.
Ścieżka `STRUCTURED_V1` pozostaje bez zmian.

Groq, OpenRouter i OpenAI korzystają z chat completions, Gemini z generateContent.
Wszystkie ścieżki wysyłają POST przez `OfferAiClient`. Klient przesyła
tytuł do 256 i opis do 4000 jednostek UTF-16. Nie dołącza profilu ani CV.
Embeddingi oferty i profilu korzystają z lokalnego haszowania. Historyczny
adapter Cohere wymaga nieobecnego beana klienta, a modele Spring AI chat
i embedding są wyłączone. Opcjonalny lokalny worker semantyczny pozostaje
poza eksperymentem.

Każdy POST wymaga wolnego miejsca w limicie przebiegu i rezerwacji
w [PostgreSQL](PERSISTENCE.md#budżet-ai-od-v19). Brak środków pozwala
sprawdzić kolejnego jawnie zatwierdzonego dostawcę. Awaria zapisu kończy
próby dla oferty. Zachowuję wynik lokalny. Transport nie ponawia POST
i nie podąża za przekierowaniami. Na uzyskanie połączenia i połączenie
z serwerem przypada po 2 s, na odpowiedź 4 s, na całe HTTP 6 s.
Rozmiar odpowiedzi ograniczam do 64 KiB.

Po HTTP 429 przyjmuję `Retry-After` w sekundach lub jako datę HTTP.
Bez poprawnej wartości stosuję 30 s. Nie ma limitu 15 minut. Uwzględniam
najpóźniejszy termin wynikający z przerwy i resetów. Obsługuję
`RateLimit-Limit/Remaining/Reset` oraz `x-ratelimit-{limit,remaining,reset}-{requests,tokens}`.
Reset może być liczbą sekund, datą HTTP lub czasem typu `1m2.5s`.
Na odpowiedzi innej niż 429 zerowa pula żądań lub liczba tokenów poniżej
ostatniej rezerwacji uruchamia przerwę do resetu, domyślnie 60 s.
Nagłówki są wskazówką i nigdy nie zwiększają lokalnych limitów.
Termin przerwy odczytuję przed treścią. Po przekroczeniu czasu, błędzie
odczytu lub anulowaniu zachowuję późniejszy z terminów wynikających
z nagłówków i domyślnej przerwy. Spóźniona odpowiedź może uzupełnić
rozliczenie próby, ale nie zmienia zwróconego już wyniku lokalnego.
Błąd przejściowy lub wadliwa odpowiedź powoduje co najmniej 10 s przerwy.
Błąd trwały wyłącza klienta w procesie. Dodatkowe blokady od 05C.4
obowiązują także po restarcie. Skan nie czeka na reset.

`OfferAiClient.snapshot()` udostępnia liczniki, wolne limity, tokeny
rozliczone i nadal zarezerwowane oraz koniec przerwy. `OfferScoringResult`
zwraca powód pominięcia lub błąd ostatniej próby. Stan puli sprawdzam w [API właściciela](AI-API.md). [Konfiguracja i wyłączenie](../ReadME.md#eksperymentalna-ocena-treści-ofert)
pozostają oddzielone od ustawień rankingu.

### 05C.2 - wejście i cache oceny ogłoszenia

W skanie legacy pozostawiam jedną ścieżkę od `OfferAnalysisFacade` przez
`OfferScoringService` do `OfferAiClient`. Wybieram klientów w skonfigurowanej
kolejności. Brak profilu eksperymentalnego, zerowy lub błędny limit przebiegu,
brak potwierdzenia dostawcy lub modelu i kwarantanna klienta blokują też
odczyt jego cache. Nie szukam trafienia u kolejnego dostawcy przed
rozpatrzeniem pierwszego. Wynik nadal dotyczy tylko czytelności i konkretności
technicznej. Nie zmieniam structured-v8, pl-en-v4, R2 ani warunków powiadomień.

`OfferAiInput` pobiera tylko tytuł i opis. Każde pole może mieć do 100 000
jednostek UTF-16 przed przetworzeniem. Większe pola, błędy kodowania,
rozpoznany blok klucza prywatnego lub brak treści kończą próbę lokalnie.
Parser jsoup działa na fragmencie w pamięci, bez wykonywania kodu i pobierania
zasobów. Usuwam m.in. skrypty, komentarze, formularze i nawigację. Normalizuję
Unicode do NFKC i odstępy. Zachowuję wielkość liter, znaki i cyfry w nazwach
takich jak C++, C#, .NET 8 czy Spring Boot 3.2.1.

W `listing-nfkc-v2` najpierw maskuję jawne URL-e i adresy e-mail.
Przy niejednoznacznym zapisie rozpoznaję rdzenie pakietów Java i przestrzeni
nazw .NET. Dzięki temu zachowuję np. `java.net`, `javax.net.ssl.SSLContext`
i `System.IO.File` bez katalogu poszczególnych klas. Protokół, prefiks
`www.`, port, ścieżka, parametry lub fragment URL mają pierwszeństwo.
Sam napis `java.net` bez takich wskazówek traktuję jako nazwę pakietu.

Maskuję rozpoznane adresy e-mail, telefony, URL-e i typowe sekrety przed
skróceniem tekstu. Tytuł ma do 256, a opis do 4000 jednostek UTF-16.
Nie przecinam pary surogatów. Pole `truncated` jest częścią danych wejściowych.
Reguły mogą pominąć nietypowy zapis lub zakryć fragment techniczny. Nie dają
pełnej anonimizacji. Nie dołączam CV, profilu, historii decyzji, identyfikatorów,
adresu źródła ani klucza API do treści dla modelu. Instrukcja systemowa
traktuje wszystkie pola JSON użytkownika jako niezaufane dane. Rozdzielenie
ról ogranicza ryzyko prompt injection, ale nie gwarantuje zachowania modelu.

Przed odczytem oceny każdy rozważany klient sprawdza nierozstrzygnięte wysyłki
dla tego samego zadania i skrótu znormalizowanej treści u wszystkich dostawców.
Jeśli Groq wysłał ofertę A i nie otrzymał rozstrzygnięcia, Gemini nie przejmie A
nawet po zmianie kolejności, kwarantannie Groq, blokadzie opłat lub wygaśnięciu
potwierdzenia. Inne wejścia nadal mogą skorzystać z Gemini. Błąd sprawdzenia
zatrzymuje próby dla tej oferty.

Dopiero po potwierdzeniu uprawnień klienta sprawdzam wynik w [cache V20](PERSISTENCE.md#cache-oceny-ogłoszenia-od-v20).
Trafienie kończy analizę ze statusem `CACHE`, bez HTTP, rezerwacji i zużycia
próby, również po wykorzystaniu dodatniego limitu przebiegu. Gdy nie ma wyniku,
tylko właściciel rezerwacji klucza może wystąpić o budżet 05C.1.
Brak budżetu pozwala sprawdzić kolejnego klienta. Zajęty klucz, awaria cache,
niebezpieczne wejście lub niepewny stan wysyłki zatrzymują kolejne próby.
Przy aktywnej rezerwacji zwracam `CACHE_IN_FLIGHT`. Po jej wygaśnięciu
`CACHE_UNRESOLVED` oznacza wysyłkę bez rozstrzygnięcia w rejestrze 05C.1.
Zachowuję ocenę lokalną bez nowej rezerwacji budżetu, również w skanie ręcznym.
Po poprawnym HTTP zwracam `AI` dopiero po rozliczeniu i zapisie oceny.
Sprawdzam format JSON, zakończenie generacji, jeśli dostawca je podaje,
liczbę od 0 do 100 i niepuste uzasadnienie do 300 znaków. Odrzucam uzasadnienie
po walidacji.

W procesie liczę osobno dla każdego klienta `CACHE_HIT`, `CACHE_MISS`,
`CACHE_EXPIRED` (odświeżenie przeterminowanego wyniku), `CACHE_IN_FLIGHT`,
`CACHE_UNRESOLVED`, `CACHE_ERROR`, `INPUT_REJECTED`, obcięcia i udane zapisy. Do unikniętych
wywołań HTTP zaliczam tylko trafienia. Restart zeruje te liczniki.

### 05C.3 - diagnostyka przebiegu

W `GET /api/admin/test/ingestion-metrics` pozostawiam ostatni raport w pamięci.
Pole `scanType` wskazuje `AUTOMATIC` lub `MANUAL`. W ścieżce legacy po lokalnym
zapisie i ustaleniu powiadomień liczę końcowy wynik analizy każdej przetworzonej
oferty. `localOnly` oznacza ścieżkę bez eksperymentu, `aiSuccesses` nowe oceny,
a `aiCached` oceny z cache. Pominięcia grupuję w `aiSkipReasons`, błędy
w `aiErrorReasons`. Zachowuję sumy `aiSkips` i `aiFailures`. Błąd obsłużony
przejściem do kolejnego dostawcy widać w historii prób, nawet jeśli ostatecznie
otrzymałem ocenę. `aiAttempts` pokazuje wykorzystanie limitu przebiegu. Jedna
oferta może zużyć kilka prób. Trafienie nie zużywa kolejnej.

[API diagnostyczne](AI-API.md) pokazuje też kwarantannę bieżącego procesu
i przerwy zapisane w bazie. Dostępność rzeczywistego API pozostaje
niezweryfikowana. Wskaźnik trafień liczę jako `HIT / (HIT + MISS + EXPIRED)`.
Pominięcia, odrzucenia przed odczytem i osobne liczniki błędów nie zwiększają
mianownika. Gdy nie ma obserwacji, zwracam `null`.

### 05C.4 - zgodność dostawców

[Warunki taryf i źródła](AI-PROVIDERS.md) sprawdzam przed konfiguracją.
Przed cache i wysyłką klient odczytuje czas z `Clock`. Wymaga ważnego
potwierdzenia i braku blokady w rejestrze. Adres bazowy musi być identyczny
z adresem kontraktu. Przy nawiązywaniu połączenia odrzucam prywatne
i lokalne adresy DNS. Klucz trafia tylko do nagłówka. Nie wysyłam narzędzi.

W `OfferAiCapabilities` dodatkowe opcje włączam wyłącznie dla jawnej pary
dostawcy i modelu. Dla Groq GPT-OSS 20B obniżam wysiłek rozumowania,
dla Gemini 2.5 Flash wyłączam myślenie. Dla obu opisuję dwa wymagane pola
w schemacie. Budżet wyjścia 256 obejmuje także rozumowanie. Walidacja Javy
pozostaje obowiązkowa. Nie ponawiam żądania z uproszczonym schematem,
innymi opcjami ani innym modelem. Kolejny klient wymaga własnej rezerwacji.
Nierozstrzygnięta wysyłka nadal zatrzymuje fallback.

| Sygnał | Decyzja |
| --- | --- |
| 402, kod blokady rozliczeń, budżet 403 OpenRouter w `error.metadata.limit_source`, `BILLING_DISABLED` Google | `BILLING_BLOCKED` dla konta. Ostrożnie blokuję też 402 z czasowym limitem wydatków. |
| `insufficient_quota` w kodzie lub typie, `RESOURCE_QUOTA_EXCEEDED` Google | `QUOTA_EXHAUSTED` dla konta, do ponownego sprawdzenia. |
| Inne 429 | `RATE_LIMITED` z przerwą. Samo `RESOURCE_EXHAUSTED` nie rozstrzyga rodzaju limitu. Dla OpenRouter odczytuję też `X-RateLimit-Reset` jako milisekundy od epoki Unix. |
| 401, pozostałe 403, nieważny klucz | `AUTHENTICATION_FAILED`. Zachowawczo blokuję konto również przy niejednoznacznym 403. |
| `model_not_found`, `model_decommissioned`, brak akceptacji warunków lub uprawnień do modelu Groq, 404 z `NOT_FOUND` Gemini lub niezgodna tożsamość w OpenRouter | `MODEL_UNAVAILABLE` dla modelu. Samo 503 może oznaczać czasowy brak trasy. |
| 400, 422, nieprawidłowy wynik | `INVALID_PAYLOAD`. Pozostałe nierozpoznane trwałe błędy 4xx dają `PERMANENT` i kwarantannę procesu. |
| 408, awaria transportu, 5xx lub przerwanie | `TRANSIENT` albo `INTERRUPTED`. Dla 408 i niepewnej wysyłki zachowuję rezerwację i blokadę powtórki. |

Przy odrzuceniu 4xx poza 408 czytam najwyżej 8192 bajty i jeden bajt
kontrolny. Przy większym lub uszkodzonym ciele korzystam z kodu HTTP.
Nie klasyfikuję po tekście komunikatu. Nagłówki obsługuję przed parsowaniem.
W bazie pozostają wyłącznie kody lokalne i rozliczenia.
[Przyczyny błędów Google](https://github.com/googleapis/googleapis/blob/master/google/api/error_reason.proto)

## Przyszła ekstrakcja wymagań

Po niezależnej walidacji jakości wydzielę osobny etap. Limit AI przeznaczę
przede wszystkim na niejednoznaczne wymagania w wartościowych ofertach.
Ocena czytelności każdego ogłoszenia nie jest celem. Ekstrakcja ma zwracać
rolę, wymagania obowiązkowe, wymagany staż z kontekstem, warunki pracy
zdalnej i biurowej, wynagrodzenie oraz odniesienia do fragmentów źródłowych.
Brak dowodu pozostawia pole nierozstrzygnięte. Java sprawdzi fragmenty,
zakwalifikuje ofertę, obliczy punkty i podejmie decyzję. W 05C.4 nie zmieniam
rankingu R2, profili, progów ani sposobu kwalifikacji.
