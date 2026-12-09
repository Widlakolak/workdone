# Pomiar jakości dopasowania offline

Z katalogu głównego repozytorium, z JDK 21:

```sh
(cd backend && env -u WORKDONE_MATCHING_OBSERVATIONS bash ./gradlew --no-daemon offlineMatchingEvaluation)
(cd backend && bash ./gradlew --no-daemon test)
```

Zadanie zapisuje raport 05D.1 w `backend/build/reports/matching-quality-v1.json`
oraz diagnostykę 05D.2 w `backend/build/reports/opportunity-coverage-v1.json`.
Korpus [quality-v1.json](../backend/src/test/resources/matching/quality-v1.json)
zawiera 22 syntetyczne oferty PL i EN. Domyślna sekcja `local` ma status
`NO_REAL_OFFER_MEASUREMENT`. Rewizje i zachowane wyniki porównawcze są w
[sekcji odtworzenia bazy](#wersje-i-odtworzenie-bazy).

## Etykiety i wkład lokalny

Każdy wpis opisuje jedną okazję względem tego samego syntetycznego kandydata
i jego preferencji. `labels.eligibility` przyjmuje `ELIGIBLE`, `INELIGIBLE`
lub `REVIEW` i uwzględnia twarde ograniczenia oraz potwierdzoną niezgodność
z wymaganiami obowiązkowymi. `labels.usefulness` przyjmuje `RELEVANT`,
`IRRELEVANT` lub `REVIEW` i opisuje wartość oferty ze względu na rolę,
zakres i doświadczenie. `labels.reason` to jeden kod z zamkniętej listy
`Reason` w [schemacie korpusu](../backend/src/test/java/com/workdone/backend/joboffer/matching/OfflineMatchingCorpus.java).
Przykładowo oferta Java spoza akceptowanego obszaru ma etykiety
`INELIGIBLE`, `RELEVANT` i `GEO_OUTSIDE`. Sprzeczny zakres zdalności
uzasadnia `REVIEW` z kodem `SCOPE_CONFLICT`.

Wkład zatwierdzonych obserwacji wskazuje się ścieżką do pliku poza checkoutem:

```sh
(cd backend && WORKDONE_MATCHING_OBSERVATIONS=/tmp/approved-offer-observations.json \
  bash ./gradlew --no-daemon offlineMatchingEvaluation)
```

Plik ma ten sam schemat co fixture. Ustaw `approvedAnonymized: true` po
przeglądzie wszystkich wpisów, a identyfikatory nadaj jako `obs-0001`,
`obs-0002` itd. Usuń nazwy osób i firm, adresy URL, dane kontaktowe
i identyfikatory źródłowe. Zachowaj zanonimizowane fragmenty opisu i
metadane konieczne do oceny. Obowiązują koszyki `language` (`PL`, `EN`),
`kind` (`EMPLOYMENT`, `FREELANCE_PROJECT`), `role` (`JAVA`,
`ALTERNATIVE`, `FREELANCE`) i `completeness` (`COMPLETE`, `PARTIAL`).
`queryHits` odtwarza ustalone trafienia zapytań `JAVA`, `INTEGRATION`,
`QA`, `PROJECT` i `AI`. Pusta lista oznacza zaobserwowany brak
trafień. `body`, `scope`, `location`, `mode`, `contract` i `salary`
mogą być pominięte przy braku danych. Własne pola są odrzucane.

Wyniki wkładu są w `local.sample`. Pusta, zatwierdzona lista ma status
`EMPTY_APPROVED_INPUT`. Wejście inne niż poprawny, jawnie zatwierdzony
plik kończy bieg kodem błędu. Raport i komunikaty zadania zawierają
metryki, bezpieczne identyfikatory i ograniczone kody. Zatwierdzenie
anonimizacji należy do osoby dostarczającej wkład.

## Co odtwarza pomiar

- `quality-context-v1` przypina czas `2026-12-01T12:00:00Z`, konfigurację
  i pięć profili w rewizji 1 oraz wersję 1 faktów w stanie `ACCEPTED`.
  Fakty obejmują cztery lata komercyjnej Javy, Spring Boot i REST API,
  18 miesięcy projektowego SQL, praktykę oceny odpowiedzi i angielski B2.
  Polityka obejmuje pracę zdalną z Polski, jeden dzień biurowy w Warszawie,
  minimum 8000 PLN brutto dla zatrudnienia i 2500 PLN za projekt bez VAT.
  Profil QA ma wyłączone ścieżki powiadomień. Kursy walut mają wartość
  `NONE`.
- `AssessmentEngine` ocenia wersjonowane fakty bezpośrednio. Legacy
  używa `CandidateReview.matchingText` z tych samych faktów, lokalnego
  haszowania oraz `OfferProcessor.prepare/grade/band` z domyślnymi
  progami legacy i syntetyczną polityką lokalizacji. Oba tryby dostają
  te same pola oferty bez dat publikacji. Świeżość pozostaje nieznana,
  dzięki czemu systemowy zegar legacy nie wpływa na powtórzenie wyniku.
- `SearchPlanner` wykonuje plan na jednym syntetycznym dostawcy.
  Trafienia odtwarza fixture, a pięć kryteriów strukturalnych na
  syntetycznym rynku PL ćwiczy limit czterech zapytań na dostawcę.
  Pomiar legacy ogranicza się do ofert zatrudnienia. Sekcja
  `commonPlannedEmployment` ponownie liczy ranking na wspólnej liście ofert
  zatrudnienia objętych oboma planami przed kwalifikacją. Model nie mierzy
  skuteczności dostawców, działań kolejek ani dostarczenia powiadomień.

## Jak czytać raport

- Pozytywny wzorzec to `ELIGIBLE + RELEVANT`. `INELIGIBLE` lub
  `IRRELEVANT` daje wzorzec negatywny. Pozostałe kombinacje z `REVIEW`
  mogą zająć pozycję w rankingu. `precisionAtK` liczy trafienia wśród
  rozstrzygniętych pozycji w pierwszej piątce. `unjudgedInTopK` podaje
  liczbę zajętych miejsc, których nie można rozstrzygnąć.
- Pozycję wyznacza malejący priorytet, potem rosnący identyfikator.
  Strukturalna oferta może wejść do raportu, gdy plan ją objął i ocena
  główna dopuszcza `INSTANT` lub `DIGEST`. W legacy odpowiednie pasmo jest
  przybliżeniem tej możliwości. Wyliczona ocena, dostępność miejsca
  w rankingu i zajęta pozycja to osobne pola. `recommendationsComputed`
  uwzględnia także ocenę kontrolną ofert pominiętych w planowaniu.
- `firstOmission` wskazuje pierwszą przeszkodę w kolejności planowanie,
  zastosowanie profilu, kwalifikowalność lub wymagania, routing, limit
  raportu. `missedByStage` sumuje te przeszkody wśród przeoczonych
  relewantnych okazji. `bands`, `systemReview` i
  `noApplicableProfile` mają w mianowniku oferty objęte planem.
  `systemReview` sprawdza `REVIEW_REQUIRED` w `engineEligibility`.
  `wrongHardExclusions` sprawdza twarde wykluczenia wśród objętych planem
  ofert z etykietą `ELIGIBLE` lub `REVIEW`. Pokrycie dowodów jest
  średnią silnika po ocenach głównych z kwalifikacją.
- Przekroje `byDimension` grupują te same wyniki i pozycje globalnego
  top 5. Pusty mianownik daje `value: null`. W legacy metryki
  kwalifikowalności i pokrycia dowodów mają wartość `null`.

## Wynik 05D.1 na korpusie syntetycznym

| Miara | Strukturalny, 22 okazje | Legacy lokalny, 20 ofert zatrudnienia |
| --- | ---: | ---: |
| Objęte planem | 20/22 | 15/20 |
| Wyliczona rekomendacja lub punktacja | 16/22 | 13/20 |
| Możliwe do umieszczenia w raporcie po planowaniu | 11/20 | 0/15 |
| Precision@5 | 3/3, 2 pozycje do przeglądu | 0/0 |
| Przeoczone relewantne | 8/11 | 9/9 |
| Błędne twarde wykluczenia | 0/15 | — |
| `NO_APPLICABLE_PROFILE` | 1/20 | — |
| `REVIEW_REQUIRED` | 6/20 | — |
| Średnie pokrycie dowodów | 89,91%, 15 ocen | — |

Strukturalny traci dwie relewantne okazje w planowaniu, jedną przy
zastosowaniu profilu, jedną w routingu i cztery przez limit pięciu
pozycji. Wspólna próba obejmuje 15 ofert z obydwu planów. Strukturalny
przeoczył 2 z 5 relewantnych, a legacy 5 z 5. Pusta lista legacy
uniemożliwia porównanie precyzji. To próbka syntetyczna z celowo
dobranymi scenariuszami.

## Wersje i odtworzenie bazy

| Rewizja | Znaczenie |
| --- | --- |
| `dc57201fde623c091eca97728a510e8d795a9850` | `main` po 05B, na którym powstał audyt 05D.2. Jest tu benchmark semantyczny `local-v1`. Ewaluator jakości 05D.1 i `quality-v1.json` pojawiły się później. |
| `598cb9d6a601c053ea055948b43dcec46c575a7b` | Samodzielna implementacja 05D.1 z ewaluatorem, testami i korpusem. To rewizja odtworzonej bazy jakości. |
| `a2aa4ceb40e1f51d0288f53d836f43d0b3067639` | Audyt 05D.2 w dokumentacji. Rozszerzony pomiar pokrycia i wariantów rankingu opisano jako dalsze prace. |
| `962a7bfc848f6cc7b37cabbabeec988af2ebc143` | `main` po scaleniu obu etapów w [PR #20](https://github.com/Widlakolak/workdone/pull/20). |

Przed kontynuacją 05D.2 pobierz aktualne `main` i sprawdź obecność obu
commitów w wybranym checkoutcie. Upewnij się też, że ewaluator i korpus
nadal są dostępne, a pomiar syntetyczny działa.

```sh
git merge-base --is-ancestor 598cb9d6a601c053ea055948b43dcec46c575a7b HEAD
git merge-base --is-ancestor a2aa4ceb40e1f51d0288f53d836f43d0b3067639 HEAD
```

Do odtworzenia bazy użyj JDK 21 i Gradle 9.4.1 (wersji wrappera). W pełnym
klonie można wykonać pomiary obok bieżącej gałęzi. Po pobraniu zależności
można dodać `--offline`. Gdy pobranie dystrybucji przez wrapper jest
niedostępne, użyj lokalnego `gradle` 9.4.1 z tymi samymi argumentami.
Pomiar jakości korzysta z kontekstu `quality-context-v1`, schematu
`matching-quality-v1` i K=5 opisanego wyżej.

```sh
git worktree add --detach ../workdone-05d1 598cb9d6a601c053ea055948b43dcec46c575a7b
(cd ../workdone-05d1/backend && env -u WORKDONE_MATCHING_OBSERVATIONS \
  bash ./gradlew --no-daemon --rerun-tasks test offlineMatchingEvaluation)

git worktree add --detach ../workdone-05b dc57201fde623c091eca97728a510e8d795a9850
(cd ../workdone-05b/backend && bash ./gradlew --no-daemon --rerun-tasks test semanticHashBenchmark)
python3 ../workdone-05b/embedding-worker/benchmark.py \
  --corpus ../workdone-05b/backend/src/test/resources/matching/semantic-corpus-v1.json \
  --baseline ../workdone-05b/backend/build/reports/semantic-hash-v1.json
```

### Zapisane wyniki

- [Baza jakości 05D.1](benchmarks/05d1-matching-quality-v1.json) pochodzi z
  niezależnego pomiaru rewizji `598cb9d` na `quality-v1.json`.
  Zachowuje metryki ogólne, wspólny podzbiór ofert zatrudnienia, kolejność
  top 5 oraz ślady syntetycznych ofert w trybie strukturalnym. Pełny
  raport zawiera też przekroje i ślady legacy. Zachowane liczebności są
  zgodne z wynikami przekazanymi w audycie. Pełnego historycznego JSON nie
  można porównać, bo oryginał nie jest dostępny.
- [Baza semantyczna audytu 05D.2](benchmarks/05d2-semantic-local-v1.json)
  pochodzi z niezależnego pomiaru `local-v1` w rewizji `dc57201`, na
  `semantic-corpus-v1.json` z 40 zapytaniami, w tym 13 z trudnymi
  negatywnymi przykładami. Użyłem wywołania `benchmark.py` bez adresu
  workera, z raportem `semanticHashBenchmark`. Ta próba mierzy ranking
  podobieństwa tekstów na syntetycznych danych.
- Na scalonym `main` (`962a7bf`) oba zadania dały identyczne pełne pliki
  JSON jak pomiary na przypiętych rewizjach. To osobne sprawdzenie po
  scaleniu. Odtworzone wyniki powstały z Temurin 21.0.13, Gradle 9.4.1
  (`--offline --rerun-tasks --max-workers=2`) i Pythona 3.12.14 dla
  podsumowania semantyki. Zadanie `test` dało 343 zaliczone testy na
  `598cb9d` i `962a7bf` oraz 338 na `dc57201`, bez pominięć i błędów.

Porównanie z zapisanymi wynikami z katalogu głównego po wykonaniu komend
powyżej (`jq` służy wyłącznie do porównania raportów):

```sh
jq -S '.synthetic.structured |= del(.byDimension)
  | .synthetic.legacyEmployment |= del(.byDimension, .rows)
  | .local |= {status}' ../workdone-05d1/backend/build/reports/matching-quality-v1.json \
  | diff -u infra/benchmarks/05d1-matching-quality-v1.json -

python3 ../workdone-05b/embedding-worker/benchmark.py \
  --corpus ../workdone-05b/backend/src/test/resources/matching/semantic-corpus-v1.json \
  --baseline ../workdone-05b/backend/build/reports/semantic-hash-v1.json \
  | diff -u infra/benchmarks/05d2-semantic-local-v1.json -
```

W Git zapisuję tylko wyniki syntetyczne. Raporty z wkładu lokalnego
i pełne pliki z `backend/build/` pozostają poza historią repozytorium.

## Oddzielna diagnostyka semantyczna

```sh
(cd backend && bash ./gradlew --no-daemon semanticHashBenchmark)
python3 embedding-worker/benchmark.py \
  --corpus backend/src/test/resources/matching/semantic-corpus-v1.json \
  --baseline backend/build/reports/semantic-hash-v1.json
```

Osobny korpus 40 zapytań dał dla `local-v1` Recall@1 20%, Recall@3
52,5%, MRR 0,43875 i trafność par 54,69%. E5 nie zmierzono z powodu
braku lokalnych artefaktów przypiętego modelu. Osobną procedurę z
gotowym lokalnym modelem opisuje [EMBEDDINGS.md](EMBEDDINGS.md#pomiary).

## Audyt pokrycia i rankingu 05D.2

### Weryfikacja wersji bazowej

Pierwotny audyt 05D.2 dotyczył rewizji
`dc57201fde623c091eca97728a510e8d795a9850`, czyli stanu `main` po
scaleniu etapu 05B. W tamtej rewizji Gradle zgłaszał brak zadania
`offlineMatchingEvaluation`. Audyt odnotował wyniki przekazane z 05D.1.
Oryginalny plik raportu 05D.1 jest niedostępny w historii Git i artefaktach
CI dla PR #20. Korpus i ewaluator są w Git od rewizji `598cb9d`.

| Pomiar | Przekazany wynik 05D.1 | Wynik na `dc57201` |
| --- | --- | --- |
| Oferty i potwierdzona trafność | 22 oferty, 11 trafnych | Brak korpusu 05D.1 |
| Trafne oferty poza raportem K=5 | 8 z 11, w tym 2 w planowaniu, 1 bez profilu, 1 w routingu i 4 przez limit | Brak śladów poszczególnych ofert |
| Pierwsze pięć pozycji | 3 trafne i 2 do przeglądu, precyzja pozycji rozstrzygniętych 3/3 | Brak raportu |
| `REVIEW_REQUIRED`, `NO_APPLICABLE_PROFILE` | Odpowiednio 6/20 i 1/20 zaplanowanych | Brak raportu |
| Błędne twarde wykluczenia | 0/15 według raportu | Brak etykiet i definicji jego mianownika |
| Wspólny podzbiór ofert zatrudnienia | 15 ofert, 5 trafnych, strukturalne pominęło 2/5, legacy pominęło 5/5 i zwróciło pusty raport | Brak podzbioru 05D.1 |
| Testy backendu | 343 zaliczone | 338 zaliczonych, 0 pominiętych według audytu |
| `local-v1` | Recall@1 20%, Recall@3 52,5% | Odtworzone na 40 zapytaniach, MRR 0,43875 |

Z przekazanych liczebności wynika Recall@5 równy 3/11 i udział
potwierdzonych trafnych równy 3/5. Dwie pozycje o nierozstrzygniętych
etykietach dają przedział precyzji od 3/5 do 5/5. Precyzja pustego raportu
legacy jest niezdefiniowana, bo mianownik wynosi 0.

### Granice obecnego potoku

| Etap | Zachowanie w sprawdzonej wersji |
| --- | --- |
| Planowanie | Włączony profil musi mieć skuteczne słowa kluczowe, typ poszukiwanej oferty i rynek. `SearchPlanner` deduplikuje kryteria i ogranicza generyczny plan do czterech kluczy zapytań na dostawcę. Dostawcy planujący własne zapytania dostają grupę kryteriów. |
| Pobranie | Jooble przekazuje słowa kluczowe i lokalizację. Jobicy i Remotive używają parametrów źródła i obsługują konteksty zdalne. RSS pobiera skonfigurowane kanały. Syntetyczny test dopasowania frazy do zapytania może rozstrzygać pokrycie symulowanego planu. Do pomiaru pobrania potrzebne są znane odpowiedzi dostawcy. |
| Normalizacja i zapis | Adapter mapuje odpowiedź na ofertę. Orkiestrator przekazuje ją do `observe`, które rozróżnia zapis, aktualizację, duplikat, konflikt i niepoprawne dane. Zapisy mogą poprzedzać zatwierdzenie profilu kandydata. Ocena pobranych zadań na nie czeka. |
| Dobór profilu | Silnik sprawdza skuteczny typ oferty, rozpoznane role i kryteria profilu. Brak zgodności daje `NO_APPLICABLE_PROFILE` przed oceną kwalifikowalności. Słownik roli może pomóc przy ocenie, nawet jeśli dostawca używa innego zapytania. |
| Kwalifikowalność i dowody | Twarde wykluczenie zachowuje powód i pomija punktację. Ocena punktowana korzysta z zatwierdzonych faktów i oddzielnie zapisuje zgodność obowiązkowych wymagań, pokrycie dowodami, wynik dopasowania i priorytet. |
| Wybór i routing | Główna ocena jest wybierana dla jednej oferty według kwalifikowalności względem wykluczenia, dozwolonego pasma, P, M, pokrycia, priorytetu i klucza profilu. Zapis oceny i zezwolenie na wysyłkę są oddzielne. Szczegóły progów i składników są w [opisie dopasowania](MATCHING.md). |

Konfiguracja już pozwala łączyć role i dobierać słowa kluczowe, typy ofert,
priorytety i rynki. `INTEGRATION_AUTOMATION` obejmuje m.in. wdrożenia,
`TECHNICAL_SUPPORT` także role wsparcia aplikacji, a `FREELANCE_DEVELOPER`
może pasować przez rolę lub skonfigurowane kryterium. Przy dalszej analizie dwóch
pominięć w planowaniu i jednego braku profilu można użyć opisów,
etykiet i trafień z korpusu oraz konfiguracji scenariusza 05D.1.

#### Raport, zapis i późniejsza wysyłka

Raport 05D.1 wskazuje cztery relewantne pozycje pominięte przez K=5.
Szczegóły dalszej wysyłki zależą od oceny i stanu zapisu oferty. W obecnym kodzie SQL pobiera do
20 kandydatów na wysyłkę według malejącego priorytetu, a Discord ogranicza
treść podsumowania do 20 ofert. Limit zapytania nie rezerwuje wysyłki dla
pominiętych pozycji. Późniejsze podsumowanie może je wybrać, jeżeli ocena
nadal jest bieżąca, pozycja jest dozwolona na tej ścieżce i nie ma decyzji
ani wcześniejszej próby wysyłki. Nowe pozycje o wyższym priorytecie mogą
je ponownie przesunąć.

Akcja Discord dla oczekujących ofert uruchamia wysyłkę ścieżką `PENDING`.
W trybie strukturalnym obejmuje `INSTANT` z flagą `route_pending`, więc ma
inny zakres niż podsumowanie. API ocen pozwala odczytać zapisaną ocenę po ID
oferty, także ocenę do przeglądu. Analiza listy dostępnych rekomendacji
powinna używać istniejących ocen i stanu ofert, bez wywoływania wysyłki.
[Zapis i API ocen](MATCHING.md#api-i-historia)

#### Oferty do przeglądu

Ocena może otrzymać `REVIEW_REQUIRED` przez wątpliwość w kwalifikowalności
lub nierozstrzygnięte wymaganie obowiązkowe. W raporcie warto odczytać
`findings` kwalifikowalności, ustalenia `qualification` i `restrictions`.
Pozwalają odróżnić np. nieznany zasięg geograficzny, nieporównywalną stawkę,
brak zatwierdzonego dowodu i niejednoznaczne wymaganie. Nieznana stawka
zależy od polityki profilu. Samo pokrycie poniżej 70% ogranicza `INSTANT`.
`REVIEW_REQUIRED` może trafić do `DIGEST`, jeśli pasmo i polityka na to
zezwalają. Kody przyczyn dla 6 ofert można odczytać z odtworzonego raportu 05D.1.

### Diagnostyka i ranking 05D.2

Na bazie `8446ca0` odtworzyłem pomiar z rewizji `598cb9d` zgodnie z
[procedurą porównania](#wersje-i-odtworzenie-bazy). Projekcja raportu jest
identyczna z zapisem 05D.1. Zachowałem raport `matching-quality-v1` i
dodałem osobny schemat `opportunity-coverage-v1`. Oba używają tych samych
wyników `AssessmentEngine` i kolejności według priorytetu malejąco, a przy
remisie według ID rosnąco. Diagnostyka 05D.2 obejmuje syntetyczny
`STRUCTURED_V1`. Wkład lokalny nadal jest obsługiwany w raporcie 05D.1.

Ślad zawiera trafienia fixture, typ i rozpoznane role, wymagania obowiązkowe
oraz wszystkie zastosowane profile z ich kwalifikowalnością, wynikami
wymagań, pokryciem dowodów, M, P i flagami routingu. Główna ocena wyznacza
pozycję przed obcięciem. Status `CONTROL_ONLY` oznacza ocenę oferty poza
symulowanym planem. Plan pochodzi z `SearchPlanner` i zapisuje rynek,
zapytania wybrane i pominięte oraz skuteczne ustawienia profili w scenariuszu.
Symulacja zwraca ofertę, gdy fixture dopasuje ją do wybranego zapytania.
Normalizacja odpowiedzi, zapis, późniejsze miejsce w kolejce i doręczenie
mają status niezmierzony.

| Potwierdzona trafna oferta poza top 5 | Pierwsza przeszkoda |
| --- | --- |
| `syn-ai-plan-limit` | Trafienie `evaluation` na rynku PL. Zapytanie profilu AI wypadło poza limit czterech zapytań symulowanego dostawcy. |
| `syn-integration-en` | Brak trafień fixture. Ocena kontrolna dopasowała profil integracji, ale symulowane pobranie nie zwróciło oferty. |
| `syn-project-pl` | Zapytanie projektowe zwróciło ofertę. Opis raportów nie dostarczył rozpoznanej roli ani dopasowania lokalnego kryterium profilu freelance. |
| `syn-qa-project` | Profil QA przyjął dowody praktyczne i projektowe. Wyłączone ścieżki `INSTANT` i `DIGEST` zablokowały prezentację. |
| `syn-legacy-positive` | Limit raportu. Pozycja 6. |
| `syn-project-en` | Limit raportu. Pozycja 7. |
| `syn-java-only` | Limit raportu. Pozycja 10. |
| `syn-integration-pl` | Limit raportu. Pozycja 11. |

#### Mianowniki

| Miara | Wynik i populacja |
| --- | --- |
| Pokrycie planem | 20/22 wszystkich. Wśród trafnych 9/11. |
| Recall symulowanego pobrania | 9/11 trafnych. Warunkowo 9/9 trafnych objętych planem, bo w tym modelu trafienie wybranego zapytania oznacza zwrot. |
| Zastosowanie profilu | 19/20 przekazanych do silnika miało co najmniej jeden profil. |
| Punktowana ocena | 14/14 z profilem, których główna ocena nie zatrzymała na twardej przesłance. |
| Błędne twarde wykluczenia | 0/10 z profilem i etykietą kwalifikowalności `ELIGIBLE`. Historyczne 0/15 liczy zaplanowane z etykietą `ELIGIBLE` lub `REVIEW`. |
| Błędne twarde przepuszczenia | 0/5 z profilem i etykietą `INELIGIBLE`. Błędem jest główna ocena, która przepuszcza przez twardą bramkę, także do oceny z `REVIEW_REQUIRED`. |
| Recall routingu | 7/11 trafnych miało dostęp do raportu przed obcięciem. |
| `REVIEW_REQUIRED` i `NO_APPLICABLE_PROFILE` | Odpowiednio 6/20 i 1/20 przekazanych do silnika. |

Potwierdzona trafność oznacza `ELIGIBLE + RELEVANT` w etykietach.
Błędy twarde liczę na ofertach przekazanych do silnika z zastosowanym
profilem i rozstrzygniętą kwalifikowalnością. Każda oferta wnosi jeden
wynik. Każda przeoczona trafna oferta wnosi jeden pierwszy powód.
Raport pokazuje licznik, mianownik i wartość. Przy zerowym mianowniku
wartość wynosi `null`.

#### Limity prezentacji

| Limit | Zwrócono | Recall | Widoczność wśród 7 trafnych dopuszczonych | Dodatkowe trafne względem poprzedniego wiersza | Precyzja rozstrzygniętych | Udział nierozstrzygniętych | Granice precyzji |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | --- |
| 3 | 3 | 3/11 | 3/7 | — | 3/3 | 0/3 | 3/3–3/3 |
| 5 | 5 | 3/11 | 3/7 | 0 | 3/3 | 2/5 | 3/5–5/5 |
| 10 | 10 | 6/11 | 6/7 | 3 | 6/6 | 4/10 | 6/10–10/10 |
| Wszystkie | 11 | 7/11 | 7/7 | 1 | 7/7 | 4/11 | 7/11–11/11 |

Recall raportu liczę względem wszystkich 11 trafnych. Udział trafnych
wśród wszystkich zwróconych jest dolną granicą precyzji. Górna dodaje
zwrócone z nierozstrzygniętą etykietą. Precyzja rozstrzygniętych
pomija te pozycje w mianowniku. Cztery straty związane z limitem top 5
znikają po pokazaniu wszystkich 11 kandydatów do raportu. Pozostałe
cztery trafne oferty odpadają wcześniej.

#### Widoczność kategorii przy pięciu miejscach

Klasyfikuję zlecenia według typu oferty. Dla zatrudnienia główny profil
`JAVA_BACKEND` lub `FULL_STACK` oznacza preferowany rozwój oprogramowania.
Pozostałe profile oznaczają alternatywne IT. Przy braku głównego profilu
używam adnotacji roli z korpusu. `REVIEW_REQUIRED` jest dodatkową
przynależnością w pomiarze. W eksperymencie zajmuje jeden osobny koszyk
i ma pierwszeństwo przy przypisaniu pozycji do koszyka. Dla każdego
niepustego koszyka wybieram najwyżej sklasyfikowaną ofertę dopuszczoną
do raportu. Wolne miejsca wypełniam globalną kolejnością i wyświetlam
według tej kolejności. Etykiety trafności i kwalifikowalności służą
wyłącznie obliczeniom porównawczym.

| Kategoria | Globalnie, zwrócone / trafne | Z kategoriami, zwrócone / trafne | Recall globalny → z kategoriami |
| --- | ---: | ---: | ---: |
| Preferowane zatrudnienie | 5 / 3 | 3 / 2 | 3/5 → 2/5 |
| Alternatywne IT | 0 / 0 | 1 / 1 | 0/4 → 1/4 |
| Freelance | 0 / 0 | 1 / 1 | 0/2 → 1/2 |
| Do przeglądu | 2 / 0 | 1 / 0 | `null` → `null` |

Przegląd nakłada się na kategorię zatrudnienia lub zlecenia. W porównaniu
ogólnym każdą pozycję liczę raz. W tej próbie przy pięciu miejscach
wariant kategorii daje 4/11 recall, 4/5 potwierdzonych trafnych i 1/5
nierozstrzygniętych. Ranking globalny daje odpowiednio 3/11, 3/5 i 2/5.
Koszt poszerzenia widoczności to jedna potwierdzona trafna oferta z
preferowanego zatrudnienia.

#### Sześć ocen do przeglądu

| Oferta | Dostępne ustalenia |
| --- | --- |
| `syn-partial` | Niepełny opis. Nieznany tryb pracy i nieznany kontrakt pozostawiają otwartą kwalifikowalność. Brakuje też kwoty. |
| `syn-scope-conflict` | Sprzeczność między metadanymi wskazującymi Polskę i opisem pracy zdalnej tylko z Niemiec. |
| `syn-pay-crosses` | Zakres wynagrodzenia obejmuje obie strony minimum. |
| `syn-pay-fx` | Stawka jest w EUR, a przypięty kontekst nie zawiera kursu porównawczego. |
| `syn-mandatory-unknown` | Obowiązkowy Kubernetes ma stan `UNKNOWN`. Brakuje zatwierdzonego dowodu. |
| `syn-qa-commercial` | Dostępny jest projektowy SQL. Brakuje dowodu wymaganego stażu komercyjnego, więc umiejętność w tym kontekście i staż pozostają `UNKNOWN`. |

Stan silnika i rozstrzygnięcie etykiety są oddzielne. Na przykład
`syn-qa-commercial` ma stan `REVIEW_REQUIRED` i rozstrzygniętą negatywną
etykietę trafności. Brak danych i sprzeczne ustalenia zachowuję w śladzie.

#### Zapis porównania

[Zapis 05D.2](benchmarks/05d2-opportunity-coverage-v1.json) zawiera
kontekst, metryki, kolejność i skrót śladów pominięć oraz przeglądu.
Pełny raport syntetyczny odtworzyłem dwukrotnie z identycznym SHA-256.
Po uruchomieniu zadania z wyłączonym wkładem lokalnym zapis można
sprawdzić w Bashu z katalogu głównego.

```sh
jq -S '.diagnostics |= (
  .missedRelevant = [.traces[] | select(.labels.eligibility == "ELIGIBLE"
    and .labels.usefulness == "RELEVANT" and .firstOmission != null)
    | {id, planning, fixtureQueryHits, simulatedRetrieved, assessmentPath,
       primaryProfile, recognizedRoles, preTruncationRank, firstOmission}]
  | .reviewRequired = [.traces[] | select(.reviewReasons | length > 0) | {id, reviewReasons}]
  | del(.traces))' backend/build/reports/opportunity-coverage-v1.json \
  | diff -u <(jq -S .report infra/benchmarks/05d2-opportunity-coverage-v1.json) -
```

Dane syntetyczne uzasadniają dalsze porównanie prezentacji i sprawdzenie
konkretnych luk w zapytaniach oraz profilach na zatwierdzonych ofertach.
Decyzje o zmianie konfiguracji wyszukiwania, dopasowania, routingu lub
limitów produkcyjnych odkładam do pomiaru na rzeczywistych danych.

### Osobne dane i pomiary

[`structured-corpus-v1`](../backend/src/test/resources/matching/corpus-v1.json)
ma 35 regresji PL/EN z oczekiwanymi wynikami reguł. Obejmuje zatrudnienie,
przykłady integracji i wsparcia, zlecenia godzinowe i ryczałtowe, nieznane
wynagrodzenie, obowiązkowy dyplom i język, ograniczenie do USA, zbyt częstą
obecność w biurze, niepowiązane role i JavaScript jako trudny przypadek dla
Javy. `SyntheticCorpusTest` wywołuje silnik oceny bez etykiet trafności
i bez pomiaru planu, zwrotu dostawcy, zapisu czy wysyłki. Sam przypadek
odrzuconej hybrydy nie weryfikuje pokrycia zaakceptowanej hybrydy.

Benchmark semantyczny ustala kolejność pięciu tekstów dla każdego z 40
zapytań. Sprawdza podobieństwo tekstu, w tym odpowiedniki PL–EN i trudne
role pokrewne. W potoku E5 dopisuje diagnostykę po ocenie deterministycznej,
więc ten pomiar nie rozstrzyga pokrycia ofert ani skuteczności routingu.
Bez lokalnych artefaktów jakość E5 pozostaje niezmierzona. Worker raportuje
`MODEL_MISSING`, a niezgodne pliki dają `MODEL_INTEGRITY_FAILED`. Budżet to
512 MiB i 0,75 CPU. Wykonanie modelu i jego koszt na QNAP TS-451 wymagają
pomiaru na sprzęcie docelowym. [Protokół E5](EMBEDDINGS.md#pomiary)

W 05D.3 zacznę od 30–50 zatwierdzonych, zanonimizowanych rzeczywistych
ofert z preferowanego zatrudnienia, alternatyw i zleceń. Zapiszę źródło,
warunki wyszukiwania i ustalone trafienia zapytań. Uwzględnię oferty
znalezione niezależnie od WorkDone, aby zbadać pominięcia. Do oceny zachowam
rolę, tryb, lokalizację, wymagania i stawki oraz bezpieczny zestaw
zatwierdzonych faktów kandydata. Oznaczę trafne, nietrafne i
nierozstrzygnięte przypadki wraz z uzasadnieniem. Powtórzę porównanie
pokrycia i prezentacji przy równym budżecie i wydzielę zbiór sprawdzający
przed kalibracją.
