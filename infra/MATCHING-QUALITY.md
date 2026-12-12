# Pomiar jakości dopasowania offline

Z katalogu głównego repozytorium, z JDK 21:

```sh
(cd backend && env -u WORKDONE_MATCHING_OBSERVATIONS bash ./gradlew --no-daemon offlineMatchingEvaluation)
(cd backend && bash ./gradlew --no-daemon test)
```

Zadanie zapisuje raport 05D.1 w `backend/build/reports/matching-quality-v1.json`
oraz diagnostykę 05D.2 w `backend/build/reports/opportunity-coverage-v1.json`.
Po uruchomieniu zadania sprawdzam obie sumy SHA-256 i skrót wyników przez
`bash infra/evaluation/check-synthetic.sh` (Bash, jq, diff i sha256sum).
[Bieżące porównanie 05D.4d](#kwalifikacje-i-punktacja-05d4d) zachowuje
osobne pliki bazowe 05D.1 i 05D.2.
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

Tryb zgodności `WORKDONE_MATCHING_OBSERVATIONS` korzysta z kontekstu
syntetycznego. Służy do lokalnego porównania fixture w formacie 05D.1,
w którym `queryHits` oznacza trafienia symulowanego dostawcy. Dla realnych
ofert i zatwierdzonego profilu używam [procedury 05D.3](#realne-oferty-05d3).

## Co odtwarza pomiar

- `quality-context-v1` przypina czas `2026-12-01T12:00:00Z`, konfigurację
  i pięć profili w rewizji 1 oraz wersję 1 faktów w stanie `ACCEPTED`.
  Fakty obejmują cztery lata zatrudnienia na stanowisku Java Backend
  Developer z listą Java, Spring Boot i REST API, 18 miesięcy projektowego
  SQL, praktykę oceny odpowiedzi i angielski B2. Wpis zatrudnienia
  nie podaje osobnej liczby miesięcy używania Javy.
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

Audyt jest w PR #20, a diagnostyka i zapis rankingu są na `main` po
[PR #22](https://github.com/Widlakolak/workdone/pull/22), od rewizji
`56b5ccb10ec7408f77524c019f6050f8430201f9`.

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
`STRUCTURED_V1`. Wkład w formacie 05D.1 nadal korzysta z kontekstu syntetycznego.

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

## Realne oferty 05D.3

Przygotowałem pomiar deterministycznego `STRUCTURED_V1` na własnych
zatwierdzonych faktach, profilach i ofertach. W 05D.3b wykonałem lokalny
pomiar bazowy na 50 rzeczywistych ofertach i dziewięciu profilach.
Testy backendu w CI porównują pełne raporty syntetyczne po
SHA-256. Zapisane projekcje mogę sprawdzić przez `bash infra/evaluation/check-synthetic.sh`
po uruchomieniu `offlineMatchingEvaluation`.

### Wynik bazowy 05D.3b

Punkt odniesienia to `2a0ea0c38411b25f1ca2550e8fc6cf4f02e399d3`,
`structured-v1` i `pl-en-v1`. Podział obejmuje 35 ofert `CALIBRATION`
i 15 `HOLDOUT`. Poniższe wyniki dotyczą wyłącznie `CALIBRATION`.

| Miara | CALIBRATION |
| --- | ---: |
| Liczba ocenianych ofert | 35 |
| Zastosowano profil | 12/35 |
| `NO_APPLICABLE_PROFILE` | 23/35 |
| `REVIEW_REQUIRED` | 11/35 |
| `EXCLUDED` | 1/35 |
| Dopuszczone do raportu | 0/35 |
| Recall routingu (`ELIGIBLE + RELEVANT`) | 0/1 |
| Zadeklarowana przydatność `RELEVANT` | 8/35 |
| Przydatne oferty pominięte przed oceną | 5/8 |
| Błędne twarde włączenia według ewaluatora | 5/6 |
| Błędne twarde wykluczenia według ewaluatora | 0/0, niezdefiniowane |
| Precyzja | niezdefiniowana przy pustym rankingu |

To próba diagnostyczna. Jej dobór i liczebność ograniczają wnioski do
analizowanych ofert. Baza wskazała, że ogólna rola `SOFTWARE_DEVELOPER`
może zatrzymać ofertę dotyczącą aplikacji Java przed oceną kwalifikacji.
Zamrożone dane, etykiety, profil i pełne raporty trzymam lokalnie poza Gitem.

### Odbiór 05D.4a

Rozpoznanie roli poprzedza zastosowanie profilu. Dla ogólnego stanowiska
programistycznego łączę sygnały z tytułu, jawnych wymagań, obowiązków
i strukturalnego listingu. Java z sygnałem pracy backendowej może dać
`BACKEND_DEVELOPER`, a zakres po stronie serwera i klienta może dać również
`FULL_STACK_DEVELOPER`. Jawny backend z innym głównym stosem zachowuje
swoją rolę. Warianty PL–EN korzystają ze wspólnego słownika z oceną roli
kandydata. Ogólny `AI Engineer`, `GTM AI Engineer` i niejednoznaczny
`Test Engineer` wymagają potwierdzenia zakresem pracy lub, dla testowania,
dowodem kontekstu oprogramowania. Zatwierdzony zakres pracy kandydata może
potwierdzić taką rolę w ocenie roli. Pomiar stażu nadal korzysta z osobnych
dowodów i dotychczasowych reguł.

W projekcie jawny zakres integracji, automatyzacji lub budowy aplikacji
może wystarczyć do rozpoznania technicznego zlecenia. Typ okazji i cel
`SearchPlanner.target` nadal ograniczają ocenę. Kryteria wyszukiwania
nie nadpisują rozpoznanej roli. Profil `OTHER_INCOME` zachowuje swoje
jawne reguły kryteriów. Dodałem nagłówki zakresu prac i innych ofert oraz
ograniczoną analizę fraz opisujących obowiązki. Sygnały roli nie stają
się wymaganiami obowiązkowymi, dowodami o kandydacie ani potwierdzeniem
dostępności projektu. Dokładniejsze rozpoznanie sekcji i wymagań
`REQUIRED`/`PREFERRED` zostawiam do 05D.4b. Dalsze decyzje o kwalifikacji,
punktacji i routingu opieram na kolejnych wynikach `CALIBRATION`.

Nowe oceny zapisują `structured-v2` i `pl-en-v2`. Schematy wejścia
`real-matching-context-v1` i `real-matching-observations-v1` oraz raportu
`real-opportunity-evaluation-v1` pozostają zgodne. Aby odtworzyć pomiar
na JDK 21, uruchamiam tylko `CALIBRATION`. Używam tych samych zatwierdzonych
plików, etykiet, profili i przypiętego `evaluatedAt`. `eval_dir` wskazuje
istniejący katalog prywatny z bezwzględną ścieżką poza checkoutem.
Raport zapisuję pod nową nazwą.

```bash
umask 077
(cd backend && \
  WORKDONE_MATCHING_CONTEXT="$eval_dir/context.json" \
  WORKDONE_MATCHING_REAL_OBSERVATIONS="$eval_dir/observations-approved.json" \
  WORKDONE_MATCHING_REAL_REPORT="$eval_dir/report-05d4a-calibration.json" \
  WORKDONE_MATCHING_SUBSET=CALIBRATION \
  bash ./gradlew --no-daemon offlineRealMatchingEvaluation)
```

Porównuję zastosowanie profili, pierwszą przyczynę pominięcia,
kwalifikację, błędy twardych reguł i routing z raportem bazowym dla tych
samych 35 ofert. Lokalny pomiar `CALIBRATION` został wykonany i zaakceptowany
w zakresie 05D.4a. `HOLDOUT` pozostaje zamrożony do końca kalibracji.

Na `quality-v1` z kontekstem `quality-context-v1` oba raporty syntetyczne
mają ten sam SHA-256 co na `2a0ea0c`. Zastosowanie profilu wynosi 19/20,
recall routingu 7/11, a do raportu można dopuścić 11/20 okazji objętych
planem. Przypadek ręcznego scalania zestawień pozostaje bez profilu
technicznego. Nowe scenariusze obejmują tytuły ogólne, dowody z listingu,
zakresy technicznych zleceń i przypadki błędnego przypisania. Na bazowej
rewizji 57 z 90 tych przypadków kończy się błędem asercji. Po zmianie
przechodzi wszystkich 90 oraz test zgodności formatu `CALIBRATION`.

Wynik zamrożonego `CALIBRATION` dla 35 ofert, przekazany po weryfikacji
05D.4a. Podstawy porównania to `2a0ea0c` i `2239f97` (scalenie PR #24).

| Miara | Przed 05D.4a | Po 05D.4a |
| --- | ---: | ---: |
| Zastosowano profil | 12/35 | 21/35 |
| `NO_APPLICABLE_PROFILE` | 23/35 | 14/35 |
| Profil zastosowany wśród `RELEVANT` | 3/8 | 8/8 |
| `REVIEW_REQUIRED` | 11/35 | 20/35 |
| `EXCLUDED` | 1 | 1 |
| Dopuszczone do raportu | 0 | 1 |
| Recall routingu (`ELIGIBLE + RELEVANT`) | 0/1 | 0/1 |
| Błędne twarde włączenia | 5/6 | 6/7 |
| Błędne twarde wykluczenia | 0/0 | 0/1 |

Więcej przydatnych ofert dotarło do oceny kwalifikacji.
W 17/35 ofert dotychczasowe `textLimits` sygnalizowało co najmniej
jedno ograniczenie ekstrakcji. Pełne raporty pozostają w katalogu prywatnym.

### Odbiór 05D.4b

Na `2239f97` konwersja HTML liczyła otwarcia i zamknięcia elementów jako
oddzielne wiersze. Limit 800 znaków działał przed podziałem na zdania,
a parser stażu miał niezależne obcięcie do 400 znaków. Nierozpoznane
nagłówki utrzymywały poprzednią sekcję. Parser umiejętności grupował
wyłącznie technologie bezpośrednio rozdzielone przez `or`, `lub` lub
`albo`. Mógł więc zapisać `React or Python and XML` jako dwie wymagane
pozycje o innym znaczeniu. Normalizacja usuwała łącznik z zakresu stażu,
a poziom języka w następnym wierszu stawał się osobnym sygnałem.

05D.4b używa wspólnej normalizacji opisu w ekstrakcji wymagań i
diagnostyce limitów. Zachowuje granice sekcji, niezależne koniunkcje,
proste alternatywy, niejednoznaczność złożonych wymagań i poziom języka
z sąsiedniego wiersza. Pola listingu mogą uzupełnić kontekst i preferencje.
`structured-v3` identyfikuje reguły pierwszej wersji PR #25.
`pl-en-v3` identyfikuje słownik z dodatkowymi aliasami technologii i ról. Schematy wejścia, podział próbki i
format raportu offline pozostają zgodne. Opcjonalne pole
`equivalentExperienceAccepted` pojawia się przy stażu wyłącznie wtedy,
gdy opis jawnie przewiduje alternatywną ścieżkę.

Na JDK 21 (Temurin 21.0.13) z Gradle 9.4.1 polecenie
`gradle --offline --no-daemon -p backend --rerun-tasks test offlineMatchingEvaluation`
przeszło z wynikiem 481 testów i bez błędów. Wykonałem również
`bash infra/evaluation/check-synthetic.sh` oraz porównanie pełnych
raportów ze stanem po PR #24. Na `quality-v1` z kontekstem
`quality-context-v1` oba pliki są identyczne bajtowo.

| Raport | SHA-256 przed i po 05D.4b |
| --- | --- |
| `matching-quality-v1.json` | `da85c8a315bcc4350ce318e6c46a7e461b67584a50037d33b75c6413ebc05bd4` |
| `opportunity-coverage-v1.json` | `707ced5284d2d21520dc6935fb0fd7a3171e7af248db62d0beae014e8f4a3ddb` |

W korpusie syntetycznym profil zastosowano dla 19/20 okazji, recall
routingu wyniósł 7/11, a do raportu można dopuścić 11/20 okazji objętych
planem. Nowe scenariusze sprawdzają konstrukcje spoza tego korpusu,
w tym urwane alternatywy, zakresy stażu, poziomy w osobnych wierszach,
powtórzenia i fałszywe pola roli.

#### Lokalny pomiar pierwszej wersji PR #25

Na tych samych 35 ofertach `CALIBRATION` porównałem `2239f97`
(`structured-v2`, `pl-en-v2`) z `f2a0e15` (`structured-v3`,
`pl-en-v3`). Kontekst, etykiety, podział i czas oceny były przypięte.

| Miara | Po 05D.4a | Pierwsza wersja 05D.4b |
| --- | ---: | ---: |
| Zastosowano profil | 21/35 | 22/35 |
| Profil zastosowany wśród `RELEVANT` | 8/8 | 8/8 |
| `NO_APPLICABLE_PROFILE` | 14/35 | 13/35 |
| Oferty z przekroczonymi limitami tekstu | 17/35 | 2/35 |
| Oferty z niejednoznacznymi wymaganiami | 18/35 | 15/35 |
| Niejednoznaczne fragmenty | 129 | 112 |
| Dopuszczone do raportu | 1/35 | 1/35 |
| Recall routingu (`ELIGIBLE + RELEVANT`) | 0/1 | 0/1 |

`textLimits` ma w obu wersjach inną metodę liczenia jednostek. Te liczby
opisują sygnały diagnostyczne, więc nie mierzą bezpośrednio ilości
pominiętego tekstu. Sprawdziłem poprawne rozpoznanie `Python and/or
TypeScript, plus SQL`, przedziałów stażu, poziomów językowych i polskich
odmian nazw stanowisk. Pełne raporty pozostają w katalogu prywatnym.

#### Poprawki i powtórny pomiar 05D.4b

`structured-v4` rozpoznaje nagłówki z interpunkcją, np. `And nice to
have...`, i dodatkowe granice sekcji opisowych. Samodzielne etykiety
poziomów i treść stopek HTML nie tworzą wymagań. Jawne alternatywy mają
pierwszeństwo nad płaskimi powtórzeniami ich gałęzi w listingu. Jawne
niezależne warunki nadal są oceniane. Nierozstrzygnięte alternatywy
obowiązkowe pozostają w raporcie.

Parser rozpoznaje zapis `4+ years of software engineering experience`.
Deklaracja o równoważnym doświadczeniu może uzupełnić jedno wymaganie
stażu, jeśli następuje bezpośrednio po nim w tej samej sekcji. Taka
deklaracja określa dopuszczalny wariant, którego spełnienie nadal wymaga
dowodów. Przy rozpoznawaniu granic polegam na znanych etykietach i
formatowaniu nagłówków. Nieopisane stopki w spłaszczonym tekście i
warunki rozproszone po kilku akapitach mogą nadal wymagać przeglądu.
`ROLE_UNRELATED` oraz uznawanie doświadczenia projektowego w punktacji
pozostają do 05D.4d. Raport używa istniejącego schematu i słownika
`pl-en-v3`.

Ponownie wykonałem `gradle --offline --no-daemon -p backend --rerun-tasks test offlineMatchingEvaluation`
na JDK 21. Przeszło 501 testów, w tym 20 nowych przypadków regresji.
`bash infra/evaluation/check-synthetic.sh` przeszło, a oba raporty
syntetyczne zachowały podane wyżej sumy SHA-256.

#### Drugi pomiar CALIBRATION

Wykonałem lokalny pomiar `report-calibration-05d4b-r2.json` na
`5a85f071758a6263be76f1944ba31a89b5e4de70` (`structured-v4`, `pl-en-v3`),
na tych samych 35 ofertach.

| Miara | Drugi pomiar 05D.4b |
| --- | ---: |
| Zastosowano profil | 22/35 |
| Profil zastosowany wśród `RELEVANT` | 8/8 |
| Dopuszczone do raportu | 1/35 |
| Recall routingu (`ELIGIBLE + RELEVANT`) | 0/1 |
| Niejednoznaczne fragmenty | 112 |
| Oferty z przekroczonymi limitami tekstu | 2/35 |

Decyzje o kwalifikowalności, zastosowaniu profili i routingu były
identyczne jak w pierwszym pomiarze 05D.4b. Sprawdziłem rozpoznawanie
opcjonalnych technologii, usuwanie powtórzonych gałęzi alternatyw
oraz równoważne doświadczenie praktyczne.

#### Granice sekcji i alternatyw po drugim pomiarze

`structured-v5` rozpoznaje polskie nagłówki zakresu realizowanych i
świadczonych usług, modelu współpracy i oferty w ramach współpracy.
Rozpoznaje również zwrot `w testowaniu API` jako sygnał testowania API.

Po kompletnej, płaskiej alternatywie zakończonej nazwą technologii
przecinek ze spójnikiem może wydzielić niezależny warunek. Przy zapisie
`Python and/or C#, and solid engineering practices (Git, testing, CI/CD)`
tylko Python i C# tworzą gałęzie alternatywy. Git i CI/CD są osobnymi
wymaganiami. Konstrukcje z niejasnym grupowaniem pozostają
nierozstrzygnięte. Słownik `pl-en-v3` i format raportu pozostają zgodne
z poprzednim pomiarem.

Na JDK 21 wykonałem `gradle --offline --no-daemon -p backend --rerun-tasks test offlineMatchingEvaluation`.
Przeszło 514 testów, w tym 13 nowych przypadków regresji. Kontrola
`bash infra/evaluation/check-synthetic.sh` przeszła, a oba raporty
syntetyczne zachowały podane wyżej sumy SHA-256.

#### Końcowy pomiar CALIBRATION 05D.4b

Lokalny odbiór zakończyłem na
`ab5e9c7694f72e933eaf541bc13d3b1728a092e7` (`structured-v5`, `pl-en-v3`).
Ten commit jest częścią scalenia PR #25 na `main` (`e1022bd`).

| Miara | Końcowy CALIBRATION 05D.4b |
| --- | ---: |
| Liczba ofert | 35 |
| Zastosowano profil | 22/35 |
| Profil zastosowany wśród `RELEVANT` | 8/8 |
| `NO_APPLICABLE_PROFILE` | 13/35 |
| `REVIEW_REQUIRED` | 21/35 |
| `EXCLUDED` | 1/35 |
| Dopuszczone do raportu | 1/35 |
| Recall routingu (`ELIGIBLE + RELEVANT`) | 0/1 |
| Błędne twarde włączenia | 6/7 |
| Błędne twarde wykluczenia | 0/1 |
| Niejednoznaczne fragmenty wymagań | 103 |
| Oferty z przekroczonymi limitami tekstu | 2/35 |
| Średnie pokrycie dowodów | 88,8% |

Przed 05D.4b raport pokazywał 129 niejednoznacznych fragmentów i 17/35
ofert z przekroczonymi limitami. Zmiana liczenia jednostek tekstu w 05D.4b
ogranicza bezpośrednie porównanie diagnostyki limitów.

Na koniec 05D.4b w 20 ofertach wystąpiło `GEOGRAPHICAL_UNCERTAINTY`,
a w 6 `COMPENSATION_UNCERTAINTY`. W głównych profilach było 15 przypadków
`SALARY_MISSING`, 5 `SALARY_INVALID` i 2 `SALARY_INCOMPARABLE`.
Cztery oferty ręcznie odrzucone ze względu na geografię pozostały
w `REVIEW_REQUIRED`. Dane i pełne raporty pozostają prywatne.

### Odbiór 05D.4c

Punktem odniesienia jest `e1022bd`. Wcześniejsza reguła pomijała ocenę
kraju kandydata, gdy tryb pracy był nieznany. Separator przed nazwą
umowy mógł zamienić poprawny przedział wynagrodzenia w `SALARY_INVALID`.
W 05D.4c sprawdzam niezależne warunki geograficzne, zakresy pracy zdalnej
i biura, alternatywy wynagrodzeń oraz dostępność projektu względem
przypiętego czasu. Algorytm to `structured-v6`, a słownik to `pl-en-v3`.
[Reguły i ograniczenia](ELIGIBILITY.md)

Wizyty bez tygodniowego limitu, zasięg wyrażony niejednoznacznie,
brak podstawy lub VAT oraz brak porównywalnego kursu mogą nadal wymagać
przeglądu. Zamrożony format obserwacji nie zawiera identyfikatora platformy.
Jeśli w takiej obserwacji pozostała tylko ogólna lista krajów, potrzebny
jest jawny kontekst tekstowy lub pole zasięgu w zachowanych metadanych.

#### Regresja syntetyczna

Na Temurin 21.0.13 i Gradle 9.4.1 wykonałem
`gradle --offline --no-daemon -p backend --rerun-tasks test offlineMatchingEvaluation`
oraz `bash infra/evaluation/check-synthetic.sh`. Przeszło 570 testów
bez błędów i pominięć. Test zgodności prywatnego
formatu używa wyłącznie danych syntetycznych. Potwierdza istniejący schemat
raportu `CALIBRATION` i wersje `structured-v6` oraz `pl-en-v3`.
Tę samą parę wersji sprawdza asercja w `infra/smoke-test.sh`.

Na `quality-v1` z kontekstem `quality-context-v1` oba raporty
przed i po zmianie są identyczne bajtowo.

| Miara | `e1022bd` | `structured-v6` |
| --- | ---: | ---: |
| Zastosowano profil wśród zaplanowanych | 19/20 | 19/20 |
| Dopuszczone do raportu wśród zaplanowanych | 11/20 | 11/20 |
| Recall routingu | 7/11 | 7/11 |
| Błędne twarde włączenia w diagnostyce pokrycia | 0/5 | 0/5 |
| Błędne twarde wykluczenia w diagnostyce pokrycia | 0/10 | 0/10 |

| Raport | SHA-256 przed i po 05D.4c |
| --- | --- |
| `matching-quality-v1.json` | `da85c8a315bcc4350ce318e6c46a7e461b67584a50037d33b75c6413ebc05bd4` |
| `opportunity-coverage-v1.json` | `707ced5284d2d21520dc6935fb0fd7a3171e7af248db62d0beae014e8f4a3ddb` |

Nowe testy jednostkowe i pełnego przepływu sprawdzają także przypadki
spoza korpusu regresji, w tym wykluczenie przy nieznanym trybie,
wybór zgodnego wariantu biura i wynagrodzenia, granicę wieku kursu
oraz wygaśnięcie zgłoszeń w marketplace.

#### Pierwszy pomiar CALIBRATION 05D.4c

Pierwszy lokalny pomiar 05D.4c (`report-calibration-05d4c.json`) wykonałem
na regułach z PR #26 (`structured-v6`, `pl-en-v3`), na tych samych
35 ofertach `CALIBRATION`. Pliki zatwierdzone, etykiety, czas oceny i brak
migawki kursowej pozostały przypięte.

| Miara | `structured-v5` | `structured-v6` |
| --- | ---: | ---: |
| Zastosowano profil | 22/35 | 22/35 |
| Profil zastosowany wśród `RELEVANT` | 8/8 | 8/8 |
| `REVIEW_REQUIRED` | 21 | 20 |
| `GEOGRAPHICAL_UNCERTAINTY` | 20 | 19 |
| `COMPENSATION_UNCERTAINTY` | 6 | 2 |
| `SALARY_INVALID` | 5 | 1 |
| `EXCLUDED` | 1 | 2 |
| Błędne twarde włączenia | 6/7 | 6/7 |
| Błędne twarde wykluczenia | 0/1 | 0/1 |
| Dopuszczone do raportu | 1/35 | 1/35 |
| Recall routingu | 0/1 | 0/1 |

Pomiar potwierdził poprawną interpretację wynagrodzeń UoP i B2B,
alternatywnych poziomów seniority oraz nieznanej dostępności marketplace.
Cztery wcześniej zidentyfikowane ręczne wykluczenia geograficzne dalej
miały wynik `REVIEW_REQUIRED`. Dane i pełny raport pozostają prywatne.

#### Uzupełnienie reguł po pierwszym pomiarze

Na `e0d4fcd` (scalenie PR #26) rozszerzyłem rozpoznawanie wymogów
zamieszkania i odwołań do wyznaczonych państw z listingu. Pole `location`
wiążę z zakresem tylko przy odpowiednim kontrakcie źródła lub jawnym
odwołaniu w treści. Preferencja rekrutacyjna i lista biur bez dowodu
zasięgu pozostawiają `SCOPE_UNKNOWN`. Wizyty odróżniam od pełnych dni
pracy. Przy występujących osobno spotkaniach ustalenie kraju biura wymaga
dowodu o miejscu obecności. Szacowane budżety pod nagłówkiem
`Budżet` oraz oznaczenie `Do negocjacji` mogą współistnieć.

Algorytm ma wersję `structured-v7`, a słownik `pl-en-v3`.
Wyniki drugiego lokalnego pomiaru podaję poniżej. Agregaty nie rozstrzygają
indywidualnych decyzji dla czterech ręcznie oznaczonych ofert.

Na Temurin 21.0.13 i Gradle 9.4.1 polecenie
`gradle --offline --no-daemon -p backend --rerun-tasks test offlineMatchingEvaluation`
zakończyło się wynikiem 598 testów bez błędów i pominięć.
`bash infra/evaluation/check-synthetic.sh` przeszło, a pełne raporty
zachowały sumy SHA-256 z powyższej tabeli. W korpusie `quality-v1`
profil nadal zastosował się do 19/20 zaplanowanych ofert i do raportu
można dopuścić 11/20. Recall routingu wyniósł 7/11. Parę wersji
sprawdzają test formatu `CALIBRATION` i asercja `infra/smoke-test.sh`.

#### Drugi lokalny pomiar CALIBRATION

Zakończyłem odbiór 05D.4c na
`378a3730abc1743b2a1f0e5753e3692a8ab90e68` (`structured-v7`, `pl-en-v3`).
PR #27 został scalony na `main` jako `e1c1e97`. Poniżej zapisuję przekazane
wyniki lokalnego pomiaru `report-calibration-05d4c-r2.json` na zamrożonym
zbiorze. Pełny raport, obserwacje i kontekst pozostają prywatne.

| Miara | Końcowy CALIBRATION 05D.4c |
| --- | ---: |
| Liczba ofert | 35 |
| Zastosowano profil | 22/35 |
| Zastosowano profil wśród `RELEVANT` | 8/8 |
| `NO_APPLICABLE_PROFILE` | 13/35 |
| `REVIEW_REQUIRED` | 19/35 |
| `EXCLUDED` | 3/35 |
| Błędne twarde włączenia | 4/7 |
| Błędne twarde wykluczenia | 0/1 |
| `GEOGRAPHICAL_UNCERTAINTY` | 18 |
| `COMPENSATION_UNCERTAINTY` | 2 |
| `SALARY_INVALID` | 0 |
| Średnie pokrycie dowodów | 90,21% |
| `UNRESOLVED_MANDATORY_REQUIREMENTS` | 10 |
| Dopuszczone do raportu | 1/35 |
| Recall routingu | 0/1 |

Wśród 19 ocen kwalifikacji wystąpiło 13 przypadków `ROLE_UNRELATED`,
3 `ROLE_TRANSFERABLE` i 3 `ROLE_EXACT`. Wszystkie osiem przydatnych ofert
wymagało przeglądu. Jedyna oferta z etykietą `ELIGIBLE + RELEVANT`
została pominięta na etapie `QUALIFICATION`. Przy jednym przypadku
pozytywnym nie da się wiarygodnie dobrać progów.

### Kwalifikacje i punktacja 05D.4d

Podstawą jest `e1c1e97f77a94141aedf29a942e397e512c17142` po PR #27.
Implementację `8b00fbbd6374cd46ce2ba741c0de5e6434396a2e` oznaczam jako
`structured-v8` i `pl-en-v4`. Poprzednie reguły pomijały role projektowe,
traktowały nieznaną rolę jak sprzeczność i zaliczały cały okres zatrudnienia
dla wymienionej technologii. Tolerowany niedobór stażu mógł usunąć
obowiązkową weryfikację. [Zasady kwalifikacji i składniki M](MATCHING.md#kwalifikacje-05d4d)
opisują zmiany. Wagi 35/25/20/10/10, progi, reguły powiadomień i oba
warianty rankingu pozostały bez zmian.

#### Porównanie syntetyczne

Na JDK 21 (Temurin 21.0.13+9) i Gradle 9.4.1 odtworzyłem bazę po PR #27.
Obie sumy były zgodne z 05D.4c. Na tej samej wersji `quality-v1`
(22 oferty, `quality-context-v1`, K=5) wykonałem po zmianach z katalogu
głównego następujące polecenia.

```bash
env -u WORKDONE_MATCHING_OBSERVATIONS gradle --offline --max-workers=2 -p backend --no-daemon --rerun-tasks test offlineMatchingEvaluation
bash infra/evaluation/check-synthetic.sh
```

Przeszło 645 testów bez błędów i pominięć. Oba pełne pliki z kolejnych
wykonań są identyczne bajtowo. Kontrola skryptem przeszła.
[Osobny wynik 05D.4d](benchmarks/05d4d-qualification-v1.json) obejmuje
wersje, sumy SHA-256, miary i punktację ocen głównych. Zachowałem etykiety,
dane kandydata, historyczne wyniki 05D.1 i 05D.2 oraz poprzednie pomiary.
Porównania historycznych projekcji z wcześniejszych sekcji dotyczą
wskazanych tam rewizji.

| Miara | 05D.4c | 05D.4d |
| --- | ---: | ---: |
| Plan | 20/22 | 20/22 |
| Profil wśród zaplanowanych | 19/20 | 19/20 |
| Błędne twarde włączenia | 0/5 | 0/5 |
| Błędne twarde wykluczenia | 0/10 | 0/10 |
| `REVIEW_REQUIRED` | 6/20 | 9/20 |
| Średnie pokrycie dowodów w 15 ocenach | 89,91% | 73,23% |
| Pasmo `INSTANT` | 4/20 | 0/20 |
| Pasmo `DIGEST` | 8/20 | 13/20 |
| Pasmo `TRACKING` | 2/20 | 1/20 |
| Dopuszczone do raportu | 11/20 | 11/20 |
| Recall routingu | 7/11 | 7/11 |
| Recall globalnego top 5 | 3/11 | 4/11 |
| Precyzja rozstrzygniętych w top 5 | 3/3 | 4/4 |
| Recall z kategoriami przy K=5 | 4/11 | 5/11 |

- Dla ofert Java z wymaganiem 36 miesięcy potwierdzam użycie komercyjne,
  a 48 miesięcy zatrudnienia traktuję jako możliwą górną granicę.
  M spadło z 92,5 do 79. Do spadku przyczyniło się też usunięcie podwójnego
  wkładu `Kotlin or Java` przy silniejszym wymogu Javy. Trzy oferty
  przeszły z `ELIGIBLE` do przeglądu. Trzy inne już wymagały przeglądu.
  Spadek pokrycia wynika m.in. z ponownej oceny czasu i niepotwierdzonych
  ról. Zmieniło się też to, które pozycje wchodzą do mianownika.
- W ofertach integracyjnych M spadło z 75 do 67,5. Stanowisko backendowe
  i testowanie API nie dowodzą realizacji integracji. Bez dodatkowego
  punktowania wykorzystanego już wpisu `syn-legacy-positive` spadło
  z 83 do 80,5. Priorytet wyniósł 84, co wyjaśnia czwarte przejście
  z `INSTANT` do `DIGEST`.
- Testy API dają częściową zgodność roli QA. Dla projektu SQL są też
  odrębne dowody 18 miesięcy praktyki i testów regresji. M wzrosło
  z 79 do 84,5. W wariancie komercyjnym M wzrosło z 50 do 53, P wyniosło
  65. Wymóg pozostaje nierozstrzygnięty. Pasmo `DIGEST` nie daje
  uprawnienia do wysyłki przy wyłączonych ścieżkach profilu QA.
- Zmiana kolejności w top 5 wynika z nowych wartości M i P. Do pierwszej
  piątki weszło zlecenie freelance. Nie przybyło trafień w routingu.
  Ten korpus nie mierzy jakości na rzeczywistych ofertach.

Dodatkowe testy pełnego przepływu obejmują Java backend, pełny stos,
wsparcie, manualne QA, automatyzację testów, integracje i automatyzację
AI, zlecenie freelance, seniora oraz kontrolę z niepowiązaną praktyką.
W porównaniu tej samej oferty z różnymi warunkami geograficznymi
M = 95 współistnieje z `REVIEW_REQUIRED`. Wariant wykluczony geograficznie
kończy ocenę przed naliczeniem M. Testy zgodności z
`offlineRealMatchingEvaluation` korzystają wyłącznie z syntetycznych danych
i zachowują schematy wejść oraz `real-opportunity-evaluation-v1`.
Dodatkowe pola opisują rozpoznane warunki i zadania. Nie zawierają
surowej treści ani identyfikatorów dokumentów.

### Odbiór 05D.4d

Lokalny odbiór zakończyłem na `472fa206c21ff7f27cd086b5aaae44d9e140b1a8`.
PR #28 scalono jako `5826eae`. Oba przekazane pomiary dotyczą tych samych
35 ofert CALIBRATION, etykiet i wersji `structured-v8` oraz `pl-en-v4`.
W prywatnym kontekście v2 dopisałem 25 zatwierdzonych opisów zadań do
pięciu istniejących faktów Project. Liczba faktów, technologie, staż
i preferencje są takie same. Nie aktywowałem v2 na produkcji.

| Miara | v1 | v2 |
| --- | ---: | ---: |
| Oferty z profilem | 22/35 | 22/35 |
| Wartościowe oferty z profilem | 8/8 | 8/8 |
| REVIEW_REQUIRED | 19 | 19 |
| EXCLUDED | 3 | 3 |
| ROLE_PROJECT | 0 | 12 |
| ROLE_UNKNOWN | 7 | 0 |
| ROLE_TRANSFERABLE | 9 | 4 |
| ROLE_EXACT | 3 | 3 |
| Średnie pokrycie dowodami | 64,51% | 86,30% |
| Reportable | 2 | 2 |
| Recall routingu | 1/1 | 1/1 |
| Błędne twarde włączenia | 4/7 | 4/7 |
| Błędne twarde wykluczenia | 0/1 | 0/1 |

Zmieniło się 12 ocen, pozostałe 23 były identyczne. W v2 naliczyłem
17 TRACKING, 2 DIGEST i 0 INSTANT. Obie raportowane oferty mają
REVIEW_REQUIRED. Ręczne pary etykiet to ELIGIBLE + RELEVANT i REVIEW + REVIEW.
Dodatkowe opisy pozwoliły rozpoznać role projektowe. Nie zmieniły liczby
raportowanych ofert. Jeden przypadek pozytywny nie wystarcza do oceny
skuteczności na rynku. Cztery błędne włączenia pozostają otwarte.

### Routing i ranking 05D.4e

Poniższy opis i wyniki dotyczą pierwszej wersji przed [korektą R2](#korekta-rankingu-05d4e-r2).

Na bazie `5826eae` odtworzyłem obie sumy 05D.4d. W implementacji
`e9c5935` zachowałem algorytm i słownik. Próg INSTANT jest osiągalny.
W teście Java z dowodem 48 miesięcy przy wymaganych 36 miesiącach
otrzymałem M=95, P=90 i pokrycie 100%. Dodanie nierozstrzygniętego
obowiązkowego warunku blokuje INSTANT i PENDING nawet przy pokryciu 100%.
Pokrycie dotyczy rozpoznanych pozycji. Może być wysokie przy niewielu
wymaganiach i nie jest prawdopodobieństwem dopasowania.

[Zasady prezentacji i routingu](MATCHING.md#routing-i-prezentacja-05d4e)
oddzielają widoczność od wysyłki. Stary ranking obejmuje wyłącznie
`reportable`. Zachowuję go wraz z porównaniem 05D.2 i dotychczasową
atrybucją pierwszej straty. Nowe pole `diagnostics.presentation`
(w raporcie realnym `presentation`) korzysta z szerszej puli. Wszystkie
warianty korzystają z tych samych ID. Pełne oceny profili pozostają
w `traces` lub `rows`. Etykiety przydatności i kwalifikowalności służą
wyłącznie do pomiaru.

| Miara na quality-v1 | 05D.4c | 05D.4d | 05D.4e |
| --- | ---: | ---: | ---: |
| Plan / zastosowany profil | 20/22 i 19/20 | 20/22 i 19/20 | 20/22 i 19/20 |
| REVIEW_REQUIRED | 6/20 | 9/20 | 9/20 |
| INSTANT / DIGEST / TRACKING | 4 / 8 / 2 | 0 / 13 / 1 | 0 / 13 / 1 |
| Pokrycie | 89,91% | 73,23% | 73,23% |
| Reportable | 11/20 | 11/20 | 11/20 |
| Recall routingu | 7/11 | 7/11 | 7/11 |
| Recall globalny top 5 po routingu | 3/11 | 4/11 | 4/11 |
| Recall z kategoriami 05D.2 top 5 po routingu | 4/11 | 5/11 | 5/11 |
| Precyzja rozstrzygniętych globalnie w top 5 | 3/3 | 4/4 | 4/4 |

W nowej puli jest 14 ofert. W tabeli recall oznacza udział widocznych
ELIGIBLE + RELEVANT wśród wszystkich 11 takich etykiet. Osobno liczę
widoczność REVIEW + RELEVANT. W każdym wierszu udział INELIGIBLE wynosi 0.
Liczba nierozstrzygniętych dotyczy ręcznych ocen według dotychczasowego
`judged()`. Precyzję liczę wśród rozstrzygniętych, a granice wśród
wszystkich pokazanych, raz bez zaliczenia i raz z zaliczeniem wszystkich
nierozstrzygniętych. Pusty mianownik daje null.

| K i widok | Recall | REVIEW + RELEVANT | Nierozstrzygnięte | Precyzja | Granice | Poza limitem |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| 3, każdy | 3/11 | 0/3 | 0 | 3/3 | 3/3 - 3/3 | 11 |
| 5, globalny | 4/11 | 0/3 | 1 | 4/4 | 4/5 - 5/5 | 9 |
| 5, kategorie lub sekcje | 5/11 | 0/3 | 0 | 5/5 | 5/5 - 5/5 | 9 |
| 10, globalny lub kategorie | 7/11 | 2/3 | 3 | 7/7 | 7/10 - 10/10 | 4 |
| 10, sekcje | 8/11 | 1/3 | 2 | 8/8 | 8/10 - 10/10 | 4 |
| 20, każdy | 8/11 | 3/3 | 5 | 8/9 | 8/14 - 13/14 | 0 |

- Dwie oferty mają pierwszą stratę ROUTING (`routingOmissions`).
  Wymóg obowiązkowy blokujący raport może wcześniej dać QUALIFICATION.
  Przy K=5 sześć z jedenastu raportowanych ofert wypada przez limit
  (`routedBeyondLimit`), w tym trzy pozytywne. W szerszej puli
  `omittedByLimit` to 14 minus liczba pokazanych. `outsideRouting` liczy
  widoczne pozycje bez zgody na raport. Tych strat nie sumuję.
- Do przeglądu wybieram sekcje. W top 5 widać cztery różne obszary
  ELIGIBLE oraz jedną ofertę Java do weryfikacji. QA ma wyłączone trasy.
  Wspólny wynik 5/11 z historycznym wariantem kategorii dotyczy innego
  zestawu ofert. Z siedmiu pozytywnych dopuszczonych do raportu widać
  cztery. Przy K=10 sekcje pokazują o jedną więcej pozytywną ofertę
  kosztem jednej REVIEW + RELEVANT.
- W próbie bez warunku M >= 75 dla rezerwacji miejsca przy braku
  obowiązkowego dowodu oferta z M=53 i P=65 wypierała jedną pozycję
  REVIEW + RELEVANT z top 10 sekcji. Widoczność tej grupy wynosiła 0/3,
  a precyzja rozstrzygniętych 8/9. Ograniczam wyłącznie rezerwację.
  Oferta pozostaje w pełnej puli. Próg wykorzystuje poziom M z INSTANT.
  To hipoteza do lokalnej oceny, bez zmiany progów pasm.

#### Kontrola regresji

Na Temurin 21.0.13+9 i Gradle 9.4.1 wykonałem z katalogu głównego

```bash
env -u WORKDONE_MATCHING_OBSERVATIONS gradle --offline --max-workers=2 -p backend --no-daemon --rerun-tasks test offlineMatchingEvaluation
bash infra/evaluation/check-synthetic.sh
bash -n infra/smoke-test.sh
```

Przeszło 651 testów, bez błędów i pominięć. Kolejne wykonania wygenerowały
identyczne bajtowo pliki. [Wynik 05D.4e](benchmarks/05d4e-routing-v1.json)
zawiera sumy obu plików. `matching-quality-v1.json` jest identyczny
z 05D.4d. Po usunięciu nowego pola `diagnostics.presentation` porównanie
JSON drugiego raportu nie wykazało różnic. Skrypt nadal sprawdza poprzednie
miary względem 05D.4d. Historia pozostała w Git.

Sprawdziłem składnię i asercje wersji smoke testu z kodem, bez uruchamiania
instancji. Dodatkowo wykonałem zadanie `offlineRealMatchingEvaluation`
na jednej syntetycznej obserwacji CALIBRATION z dwoma syntetycznymi
kontekstami różniącymi się opisami zadań w pięciu projektach. Powtórzenie
dla każdego kontekstu dało identyczne bajty. Nie mierzyłem dostaw,
danych prywatnych ani skuteczności na rynku.

#### Pierwszy lokalny pomiar 05D.4e

Oba pomiary CALIBRATION wykonano na `b01cfae5e114012380e5d7214b3b16d209015b2f`
w PR #29. Porównanie całych raportów z 05D.4d potwierdziło identyczność
wszystkich wcześniejszych pól JSON. Doszło wyłącznie `presentation`.

| Miara | v1 | v2 |
| --- | ---: | ---: |
| Samples | 35 | 35 |
| Reportable | 2 | 2 |
| Recall routingu | 1/1 | 1/1 |
| Widoczne przed limitem | 13 | 16 |
| Widoczne RELEVANT | 7/8 | 7/8 |
| Widoczne INELIGIBLE | 2 | 4 |
| Pierwsza strata ROUTING | 9 | 9 |

W obu tabelach lokalnych RELEVANT oznacza samo `usefulness = RELEVANT`
niezależnie od ręcznej kwalifikowalności. Recall w ewaluatorze nadal
dotyczy ELIGIBLE + RELEVANT. W widocznej puli nie było EXCLUDED.
Cztery ręczne INELIGIBLE w v2 silnik skierował do REVIEW_REQUIRED.
Wartościowe zlecenie freelance pozostało poza pulą z powodu
PROJECT_ACCESS_UNKNOWN. Zachowuję to ograniczenie.

| K dla v2 | Globalny RELEVANT | Sekcje RELEVANT | Globalny INELIGIBLE | Sekcje INELIGIBLE |
| --- | ---: | ---: | ---: | ---: |
| 3 | 1 | 1 | 0 | 2 |
| 5 | 1 | 3 | 1 | 2 |
| 10 | 2 | 4 | 4 | 3 |
| 20 | 7 | 7 | 4 | 4 |

W pierwszej wersji porządek sekcji i rodzaj kontroli decydowały już
o zajęciu miejsca. W v2 oferta M=77,29 i P=72,40 z MANDATORY_EVIDENCE
była piąta, za ofertami TERMS z P=59,50 i 59,33. W v1 jedyna oferta
ELIGIBLE + RELEVANT wypadała z pierwszej trójki i piątki sekcji.

#### Korekta rankingu 05D.4e R2

Porównałem pierwszy wynik z ochroną lidera i ochroną dwóch pierwszych
ofert globalnych. W obu próbach najpierw wybieram oferty, dopiero potem
grupuję je według oceny. [Reguły wyboru](MATCHING.md#routing-i-prezentacja-05d4e)
są wspólne dla obu ewaluatorów offline. Ręczne etykiety i adnotacja
kompletności nie rozstrzygają o miejscu. Wartość PARTIAL może zmienić
opis kontroli, ale nie jest automatycznie dostępna w produkcji.

| quality-v1, sekcje | Pierwsza wersja | Ochrona 1 | Ochrona 2 (R2) |
| --- | ---: | ---: | ---: |
| Recall K=3 | 3/11 | 3/11 | 3/11 |
| Obszary K=3 | 3 | 3 | 2 |
| Recall K=5 | 5/11 | 5/11 | 5/11 |
| Obszary K=5 | 4 | 4 | 4 |
| Recall K=10 | 8/11 | 7/11 | 7/11 |
| REVIEW + RELEVANT K=10 | 1/3 | 2/3 | 2/3 |
| Recall K=20 | 8/11 | 8/11 | 8/11 |

Wybrałem ochronę dwóch miejsc od K=3. Przy dominacji jednego obszaru
zachowuję dwie najmocniejsze oferty, a trzecie miejsce może przypaść
innemu obszarowi. W próbie z dziesięcioma równymi ocenami programistycznymi
o wyborze dwóch pierwszych decyduje ID, a trzecia pozycja w wyborze trafia
do freelance. Ochrona jednej oferty dawała więcej różnych obszarów przy
K=3, ale pozwalała pominąć drugą globalnie. Osobny przywilej dla
`reportable` uzależniałby widoczność od włączenia tras. W R2 zgoda na
wysyłkę pozostaje informacją przy ofercie.

Przy K=10 oferta z P=79,5 do weryfikacji zajęła miejsce ELIGIBLE z P=78,75.
Precyzja rozstrzygniętych zmieniła się z 8/8 na 7/7, granice z 8/10 - 10/10
na 7/10 - 10/10. Przy K=20 zmieniła się kolejność wewnątrz przeglądu.
To koszt i efekt innego wyboru na syntetycznej próbie. Wpływ na obie
serie prywatne pozostaje do sprawdzenia.

Na Temurin 21.0.13+9 i Gradle 9.4.1 powtórzyłem polecenia
`env -u WORKDONE_MATCHING_OBSERVATIONS gradle --offline --max-workers=2 -p backend --no-daemon --rerun-tasks test offlineMatchingEvaluation`
i `bash infra/evaluation/check-synthetic.sh`. Przeszły 654 testy bez błędów
i pominięć oraz obie kontrole SHA-256. Powtórzenie diagnostyki dało
identyczne bajty. Względem [pierwszego wyniku](benchmarks/05d4e-routing-v1.json)
w [R2](benchmarks/05d4e-routing-r2.json) raport jakości pozostał identyczny.
W diagnostyce zmieniły się wyłącznie `sections` i `sectioned` w budżetach
`presentation`. Wariant ochrony lidera można odtworzyć na `fd58a01`,
ustawiając w `OfflinePresentation.sectioned` wartość `protectedCount`
na `Math.min(k, 1)` i uruchamiając samo `offlineMatchingEvaluation`.

#### Następny lokalny pomiar 05D.4e R2

Poza repozytorium ustawiam bezwzględny `eval_dir` na katalog prywatny.
Zachowuję zamrożone obserwacje, czas oceny, etykiety, przypisania,
`exchangeRates = NONE` i oba zatwierdzone konteksty. Każdą serię
porównuję z jej pierwszym pomiarem 05D.4e. Nie uruchamiam HOLDOUT ani ALL.

```bash
(
  set -eu
  umask 077
  cd backend
  export WORKDONE_MATCHING_SUBSET=CALIBRATION
  export WORKDONE_MATCHING_REAL_OBSERVATIONS="$eval_dir/observations-approved.json"
  for suffix in "" "-enriched"; do
    export WORKDONE_MATCHING_CONTEXT="$eval_dir/context${suffix}-approved.json"
    export WORKDONE_MATCHING_REAL_REPORT="$eval_dir/report-calibration-05d4e-r2${suffix}.json"
    bash ./gradlew --no-daemon offlineRealMatchingEvaluation
  done
)
```

Powstaną `report-calibration-05d4e-r2.json` i `report-calibration-05d4e-r2-enriched.json`.
Przed oceną widoczności sprawdzę zgodność poprzednich pól dla tych samych
35 ID. Oddzielnie przejrzę osiem wartościowych ofert, błędne włączenia,
powody kontroli i straty przy kolejnych limitach.

### Niezależna walidacja 05D.4f.1

[Instrukcja zebrania próby i protokół czterech pomiarów](evaluation/INDEPENDENT.md)
dotyczą końcowej walidacji po zamrożeniu decyzji. Dotychczasowy podział
35/15 pozostaje bez zmian. W tym etapie sprawdziłem wyłącznie dane syntetyczne.

### Podsumowanie walidacji 05D.4f.5

Zakończyłem prace 05D. **Pełna walidacja jakości pozostaje nierozstrzygnięta.**
HOLDOUT v2 nie spełnia warunku zera ofert `INELIGIBLE` w sekcjach Top 5.
Wyniki nie dają podstaw do wdrożenia `STRUCTURED_V1`. Następny etap to
05C - budżety i koszty AI.

#### Warunki czterech pomiarów offline

Punktem odniesienia jest `main` po PR #30
(`491119ba89be2576181e45af573b6a30be0d66c8`). Porównuję profile v1 i v2
osobno w każdej próbie. Zachowuję podział 35/15 i
[kryteria ustalone przed pomiarami](evaluation/INDEPENDENT.md#dobór-i-kryteria-ustalone-przed-wynikami).
Ani HOLDOUT, ani Independent nie służą do kalibracji silnika.

- Wersje silnika i słownika to `structured-v8` i `pl-en-v4`, ranking R2.
- W obu wariantach obowiązują `LOCAL_STRUCTURED`, rewizja konfiguracji 1,
  rewizja każdego profilu 1 i `exchangeRates=NONE`.
- HOLDOUT v1 i v2 mają `evaluatedAt=2026-12-10T19:35:53.080Z`.
- Independent v1 i v2 mają `evaluatedAt=2026-12-12T02:17:46.960508300Z`.
- [Procedura czterech pomiarów](evaluation/INDEPENDENT.md#cztery-końcowe-pomiary---dopiero-po-zamrożeniu)
  opisuje wybór HOLDOUT i ALL (Independent) oraz uruchomienie
  `bash ./gradlew --offline --no-daemon offlineRealMatchingEvaluation`.

#### HOLDOUT - 15 ofert

| Miara | v1 | v2 |
| --- | ---: | ---: |
| Zastosowano profil | 8/15 (53,33%) | 8/15 (53,33%) |
| Pokrycie oceną | 7/7 (100%) | 7/7 (100%) |
| Średnie pokrycie dowodami (7 ocen) | 53,0168% | 76,5016% |
| REVIEW_REQUIRED | 7/15 (46,67%) | 7/15 (46,67%) |
| EXCLUDED | 1/15 (6,67%) | 1/15 (6,67%) |
| Brak pasującego profilu | 7/15 (46,67%) | 7/15 (46,67%) |
| Dopuszczone do raportu (reportable) | 0/15 (0%) | 1/15 (6,67%) |
| Błędne twarde włączenia | 4/5 (80%) | 4/5 (80%) |
| Błędne twarde wykluczenia | 0/0 | 0/0 |
| Recall routingu | 0/0 | 0/0 |
| Pula widoczna w R2 | 5/15 (33,33%) | 6/15 (40%) |

Jedyna oferta dopuszczona do raportu w v2 ma ręczną etykietę
`REVIEW + RELEVANT`.

#### Independent - 42 oferty

| Koszyk | Plan | Zebrano |
| --- | ---: | ---: |
| JAVA_BACKEND_FULL_STACK | 15 | 12 |
| AI_AUTOMATION_INTEGRATION | 10 | 10 |
| SUPPORT_QA_PROJECT_SUPPORT | 10 | 6 |
| FREELANCE | 10 | 10 |
| PROBLEMATIC | 5 | 4 |
| Razem | 50 | 42 |

Ręczne etykiety obejmują 27 ofert do przeglądu (12 `REVIEW + RELEVANT`,
9 `REVIEW + REVIEW`, 6 `REVIEW + IRRELEVANT`) i 15 `INELIGIBLE + IRRELEVANT`.
Wymagane minimum 10 par `ELIGIBLE + RELEVANT` nie zostało osiągnięte.

| Miara | v1 | v2 |
| --- | ---: | ---: |
| Zastosowano profil | 25/42 (59,52%) | 25/42 (59,52%) |
| Pokrycie oceną | 18/18 (100%) | 18/18 (100%) |
| Średnie pokrycie dowodami (18 ocen) | 59,6869% | 88,4963% |
| REVIEW_REQUIRED | 18/42 (42,86%) | 18/42 (42,86%) |
| EXCLUDED | 7/42 (16,67%) | 7/42 (16,67%) |
| Brak pasującego profilu | 17/42 (40,48%) | 17/42 (40,48%) |
| Dopuszczone do raportu (wszystkie DIGEST) | 7/42 (16,67%) | 13/42 (30,95%) |
| Wśród dopuszczonych - REVIEW + RELEVANT | 4/7 (57,14%) | 5/13 (38,46%) |
| Wśród dopuszczonych - INELIGIBLE | 1/7 (14,29%) | 3/13 (23,08%) |
| Błędne twarde włączenia | 5/9 (55,56%) | 5/9 (55,56%) |
| Błędne twarde wykluczenia | 0/0 | 0/0 |
| Recall routingu | 0/0 | 0/0 |
| Pula widoczna w R2 | 14/42 (33,33%) | 15/42 (35,71%) |
| Pominięcia przez routing w R2 | 3 | 2 |

#### Widoczność w sekcjach R2

Dla `REVIEW + RELEVANT` podaję liczbę widocznych ofert względem wszystkich
z tą etykietą w danej próbie. Dla `INELIGIBLE` podaję liczbę widocznych ofert.

| Próba i etykieta | Profil | K=3 | K=5 | K=10 | K=20 |
| --- | --- | ---: | ---: | ---: | ---: |
| HOLDOUT - REVIEW + RELEVANT | v1 | 2/4 | 2/4 | 2/4 | 2/4 |
| HOLDOUT - REVIEW + RELEVANT | v2 | 2/4 | 2/4 | 2/4 | 2/4 |
| HOLDOUT - INELIGIBLE | v1 | 1 | 3 | 3 | 3 |
| HOLDOUT - INELIGIBLE | v2 | 1 | 3 | 4 | 4 |
| Independent - REVIEW + RELEVANT | v1 | 1/12 | 3/12 | 4/12 | 4/12 |
| Independent - REVIEW + RELEVANT | v2 | 1/12 | 3/12 | 4/12 | 5/12 |
| Independent - INELIGIBLE | v1 | 0 | 0 | 2 | 5 |
| Independent - INELIGIBLE | v2 | 0 | 0 | 2 | 5 |

- HOLDOUT ma po 3 oferty `INELIGIBLE` w Top 5 obu profili. Przy K=10 i K=20
  w v2 widać o jedną taką ofertę więcej niż w v1.
- Independent v2 spełnia warunek zera `INELIGIBLE` w sekcjach Top 5.
  W globalnym Top 5 v2 jest jedna taka oferta. W sekcjach obu profili
  5/5 pozycji pozostaje nierozstrzygniętych. Precyzja dla rozstrzygniętych
  przy K=5 jest niezdefiniowana, a jej granice wynoszą 0-100%.

#### Wnioski i ograniczenia

W obu próbach brakuje `ELIGIBLE + RELEVANT`. Recall routingu i recall
widoczności w sekcjach R2 przy K=5 są więc niezdefiniowane dla obu profili.
Każdy wynik 0/0 oznacza brak mianownika (`null`), również dla błędnych
twardych wykluczeń. Widoczność ofert do przeglądu nie zastępuje recall.
Recall dostawcy pozostaje `UNMEASURED`.

Pokrycie dowodami wzrosło w obu próbach, ale nie dowodzi to poprawy
trafności. Liczba błędnych twardych włączeń pozostała bez zmian.
W Independent do raportu w v2 trafiło więcej ofert zarówno z etykietą
`REVIEW + RELEVANT`, jak i z etykietą `INELIGIBLE`.

Nadal występują błędy rozpoznawania trybu pracy i lokalizacji oraz stanowisk
low-code i AI automation. Widoczność zleceń freelance pozostaje ograniczona.
Część wymagań dotyczących doświadczenia komercyjnego pozostaje niepotwierdzona.

#### SHA-256 prywatnych raportów

| Raport | SHA-256 |
| --- | --- |
| holdout-v1 | `11d5ea5f4309a954a3ecdf939f78087b7c74a2f58c5f6399b885e399dfc8c6c3` |
| holdout-v2 | `8109d3cedf9e56941f3cca7e488d18334c67e37b6e247ee457c4ce8608ab62c7` |
| independent-v1 | `670c01d8a2f3c7f4f0f3ca67a24725baa35eff215bd4f1485c79e3fa31cb6590` |
| independent-v2 | `89520893059a8863c8a68b1c18388cd9a767621d014fe4496b39922a735ad9f0` |

### Odczyt QNAP

Na komputerze lokalnym, w Bashu i z katalogu głównego repozytorium,
wpisuję używany login i adres SSH. Pliki, w tym odpowiedzi API, trzymam
w prywatnym katalogu poza Gitem, bez synchronizacji z usługami zewnętrznymi.
SSH przekazuje SQL do klienta `psql` w uruchomionej usłudze
`workdone/postgres-workdone`, także w wariancie z proxy.

```bash
umask 077
eval_dir=$(mktemp -d "$HOME/workdone-05d3.XXXXXX")
QNAP='login@adres-qnap'
wd_qnap_sql() {
  ssh "$QNAP" 'set -eu
    ids=$(docker ps --filter label=com.docker.compose.project=workdone \
      --filter label=com.docker.compose.service=postgres-workdone --format "{{.ID}}")
    set -- $ids
    if [ "$#" -ne 1 ]; then
      echo "Expected exactly one running WorkDone PostgreSQL container" >&2
      exit 1
    fi
    exec docker exec -i "$1" sh -eu -c '"'"'
      export PGPASSWORD="$POSTGRES_PASSWORD"
      exec psql -X -w -qAt -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d "$POSTGRES_DB"
    '"'"''
}
wd_qnap_sql < infra/evaluation/inspect.sql > "$eval_dir/schema.txt"
cat "$eval_dir/schema.txt"
```

Sprawdzam wersję PostgreSQL, `transaction_read_only` = `on`, ostatnie
udane wpisy Flyway i kolumny w `public`. Porównuję liczbę ofert,
liczbę rewizji bieżących, typy, źródła i stany. Starszy schemat pokazuje
tylko dostępne grupy. Jeśli etykiety Compose starej instalacji się różnią,
najpierw identyfikuję kontener zgodnie z [wdrożeniem](DEPLOYMENT.md#przygotowanie-i-kontrola-zgodności).
Kopię danych analizuję dopiero po ustaleniu zgodności schematu.

```bash
wd_qnap_sql < infra/evaluation/export.sql > "$eval_dir/raw.jsonl.part" &&
  mv "$eval_dir/raw.jsonl.part" "$eval_dir/raw.jsonl"
```

Skrypt obsługuje standardowe V1–V18. Od V9 wybiera rewizję
`offer_lifecycle.current_revision_id`, od V12 dodaje metadane źródłowe,
a od V17 odczytuje status głównej oceny podpiętej do tej samej rewizji
oferty. Ocena może pochodzić ze starszego kontekstu. W V1–V8 korzysta z
`job_offers` i kolumn dostępnych w danej wersji. Brak lub niespójność
Flyway, wersja spoza zakresu, brak wymaganej kolumny lub przekroczenie
limitu czasu przerywa eksport. Przy błędzie zachowuję plik `.part` poza
wejściem ewaluatora i wyjaśniam różnicę na podstawie inspekcji.

Oba skrypty używają transakcji `REPEATABLE READ READ ONLY`, limitów
15–20 s na zapytanie i 2 s na blokadę. Inspekcja liczy agregaty w bazie.
Eksport rozkłada maksymalnie 80 rekordów z puli 3000 ostatnio zapisanych
ofert według koszyka i cech próby. Opis jest pobierany w całości dopiero
dla wybranych pozycji. Hasło jest używane wewnątrz kontenera przez
`psql`. W eksporcie nie ma kolumn z URL-ami, identyfikatorów dostawców,
wektorów, treści starych rewizji ani pełnych ocen. Surowe opisy i zapisane
metadane nadal mogą zawierać dane prywatne. `observedAt` oznacza moment
zapisu rewizji, w tym moment migracji historycznej w V9. `publishedAt`
to niezależna data publikacji. GET ocen wymaga znanego ID oferty, a API
importów obejmuje importy ręczne. SQL daje zbiorczy przekrój istniejących
ofert bez dodawania endpointu.

### Próba i etykiety

```bash
python3 infra/evaluation/prepare-sample.py "$eval_dir/raw.jsonl" \
  "$eval_dir/observations-draft.json" "$eval_dir/reserve.json"
```

Cel to około 50 pozycji. Z puli WorkDone biorę 12 Java/backend/full
stack, 8 AI/automatyzacja/integracja, 8 wsparcie/QA/wsparcie projektów,
8 freelance i 4 problematyczne. Pozostałe 3/2/2/2/1 wyszukuję niezależnie,
zapisując prywatnie źródło, datę, filtr i zakres dostępnych wyników.
Reguły tytułu i typu w eksporcie dają wstępne koszyki. Koryguję je po
lekturze i używam rezerwy przy brakach. Koszyk `PROBLEMATIC` wymaga
sprawdzenia. Może zawierać okazje spoza wstępnych wzorców tytułów.

SQL porządkuje rekordy w przekrojach po stałym haszu ID, z przeplotem
grup obejmujących m.in. stany `FILTERED`, `ARCHIVED`, zapisane oceny do
przeglądu, krótkie opisy, hybrydy i poziomy priorytetu. Zachowuję też
trafne i nietrafne oferty, zdalne zatrudnienie, akceptowalne hybrydy,
role pokrewne oraz różne rodzaje stawek. Wersje przed V17 mogą nie mieć
zapisanego sygnału przeglądu. Zapisuję uzyskane liczby i braki w prywatnej
notatce, wraz z datą eksportu, wersją Flyway i zmianami względem planu.
To celowa próba diagnostyczna, ograniczona przez zapisane dane i ramę
niezależnego wyszukiwania. Odsetki dotyczą tej próby.

Skrypt buduje szkic z bezpiecznymi ID `obs-0001` i pustymi etykietami.
Usuwa techniczne identyfikatory źródłowe z pól używanych w modelu oraz
maskuje częste formy kontaktu. Szkic i rezerwa nadal wymagają ręcznego
przejrzenia. Na potrzeby doboru rekordów surowy plik zawiera punkty,
pasma oraz historyczne decyzje. Wstępną ocenę wykonuję na szkicu i
rezerwie, przy zamkniętym surowym eksporcie i bez podglądu ocen
WorkDone. Decyzje `APPLIED` i `REJECTED` nie nadają etykiety.

W kopii `observations-draft.json` uzupełniam:

- `language` jako `PL` lub `EN`, `completeness` jako `COMPLETE` lub
  `PARTIAL` oraz po sprawdzeniu ewentualnie poprawiam `stratum`.
- `labels.eligibility` jako `ELIGIBLE`, `INELIGIBLE` lub `REVIEW` i osobno
  `labels.usefulness` jako `RELEVANT`, `IRRELEVANT` lub `REVIEW`.
  Oferta może mi odpowiadać zawodowo i być niedostępna geograficznie.
  Dobieram `labels.reason` z listy [Reason](../backend/src/test/java/com/workdone/backend/joboffer/matching/OfflineMatchingCorpus.java),
  np. `GEO_OUTSIDE`, `ROLE_TRANSFER`, `PREFERENCE_MISMATCH` albo
  `INSUFFICIENT_EVIDENCE`. Materiał do decyzji zapisuję w prywatnej notatce.
- Dla pozycji niezależnych kopiuję kształt wpisu, nadaję kolejne wolne
  identyfikatory poza pulą szkicu i rezerwy, ustawiam `acquisition` na
  `INDEPENDENT` i zostawiam `offer.provenance` jako `null`.
  Zapisuję fakty w `offer`, wraz z `sourceMetadata`, datami ISO 8601
  i opisem. W danych źródłowych zachowuję nieznane wartości jako `null`.
- `historicalQueryRefs` pozostaje `null` przy braku wiarygodnego śladu.
  Przy udokumentowanym zwrocie konkretnego zapytania przez dostawcę
  zapisuję aliasy w rodzaju `["qry-0001"]` i ich mapowanie trzymam
  w prywatnej notatce. Tabele tożsamości i rewizji kodują dostawcę i
  pochodzenie, a repozytorium nie zapisuje powiązania oferta–zapytanie.
  Słowa z opisu i symulacja 05D.2 nie są dowodami historycznego zwrotu.

Usuwam nazwiska, nazwy firm, identyfikatory, adresy URL, kontakty,
dane kont i sekrety z opisu i wszystkich zagnieżdżonych pól. Zachowuję
rolę, wymagania, odpowiedzialność, technologie, seniority, formę umowy,
zasięg zdalności, miejsce, tryb, kwotę, okres i podstawę stawki, zakres
zlecenia i terminy. Jeżeli nie da się zachować warunku bez ujawnienia
danych, rozpatruję ten przypadek ręcznie jako częściowy lub uzupełniam
próbę z rezerwy. Porównuję opisy, tytuły i lokalizacje w obu źródłach
oraz odkładam powtórki. Walidator odrzuca zduplikowane ID i
identyczną znormalizowaną kombinację tytułu, opisu i lokalizacji.

### Przypięty kontekst

Kontekst zawiera zatwierdzoną wersję faktów `ACCEPTED` i pełne rewizje
ustawień. Zachowuję fakty o stażu komercyjnym, projektowym i językach
w oryginalnym modelu, wraz z rodzajem dowodu. Ukrywam nazwy i odsyłacze
do źródeł, które nie są potrzebne do oceny. Dla różnych pracodawców
używam różnych pseudonimów. Dowody `DOCUMENT` zachowują ten rodzaj,
a ich identyfikatory można zamienić na spójne prywatne UUID. Wystarczą
zatwierdzone fakty. Jeżeli nie ma zatwierdzonej wersji, najpierw
uzupełniam i rozstrzygam fakty w istniejącym [przeglądzie profilu](PERSISTENCE.md#pochodzenie-przegląd-i-zatwierdzenie).
Ocena ofert korzysta z polityk lokalizacji oraz wynagrodzeń po
odziedziczeniu ustawień globalnych. Akceptuję tryby, kraje, obszar
hybrydy, rodzaje umów, minima, okres i podstawę stawki w wybranych
profilach. Nieznane wynagrodzenie wymaga świadomej polityki profilu.

Odczytuję dane przez istniejące GET, używając zaufanego URL HTTPS i
własnego tokenu. Polecenia dotyczą plików prywatnych.

```bash
WORKDONE_BASE_URL='https://adres-workdone'
set +x
read -rsp 'WorkDone owner token: ' workdone_eval_token
printf '\n'
wd_api() {
  printf 'X-WorkDone-Owner-Token: %s\n' "$workdone_eval_token" |
    curl --proto '=https' -fsS --header @- "$WORKDONE_BASE_URL$1"
}
wd_api /api/profile/active > "$eval_dir/candidate-api.json"
wd_api /api/admin/config/active > "$eval_dir/config-active.json"
jq -e '.profile.entries | length > 0' "$eval_dir/candidate-api.json"
jq '.revision | {revision, mode: (.configuration.settings.matchingMode // "LEGACY")}' \
  "$eval_dir/config-active.json"
```

Wybieram jeden wariant. `ACTIVE_STRUCTURED` przypina aktywną konfigurację
strukturalną. Jeśli produkcja używa `LEGACY` lub innej konfiguracji,
jawnie wybieram zapisaną rewizję `SAVED_STRUCTURED` albo przygotowuję
`LOCAL_STRUCTURED` z prywatnej kopii ustawień. W wariancie lokalnym numery
rewizji identyfikują źródła kopii. Raport zapisuje rodzaj wyboru i stan
aktywnej konfiguracji z odczytu. Zmiany lokalne opisuję w prywatnej
notatce razem z kompletem przypiętych plików. Wszystkie kroki w tej
sekcji używają GET i lokalnych zapisów.

```bash
selection=ACTIVE_STRUCTURED
jq -e '.revision' "$eval_dir/config-active.json" > "$eval_dir/config-selected.json"
# Dla zapisanej rewizji zamiast poprzednich dwóch poleceń:
# selection=SAVED_STRUCTURED
# wd_api /api/admin/config/revisions/<numer> > "$eval_dir/config-selected.json"
# Dla kopii lokalnej: selection=LOCAL_STRUCTURED i jawny przegląd zmian poniżej.
jq -er '.configuration.profiles | to_entries[] | "\(.key) \(.value)"' \
  "$eval_dir/config-selected.json" > "$eval_dir/profile-refs.txt"
while read -r key revision; do
  wd_api "/api/admin/config/profiles/$key/revisions/$revision" \
    > "$eval_dir/profile-$key.json" || break
done < "$eval_dir/profile-refs.txt"
unset workdone_eval_token
jq -es 'if length == 9 then . else error("Expected nine profile revisions") end' \
  "$eval_dir"/profile-*.json > "$eval_dir/profiles.json"

jq -n --arg at "$(date -u +%Y-%m-%dT%H:%M:%SZ)" --arg selection "$selection" \
  --slurpfile candidate "$eval_dir/candidate-api.json" \
  --slurpfile active "$eval_dir/config-active.json" \
  --slurpfile selected "$eval_dir/config-selected.json" \
  --slurpfile profiles "$eval_dir/profiles.json" '
    $active[0] as $a | $candidate[0] as $c |
    {schema:"real-matching-context-v1", approvedContext:false, evaluatedAt:$at, selection:$selection,
     activeConfiguration:{revision:$a.revision.revision, activationVersion:$a.activationVersion,
       mode:($a.revision.configuration.settings.matchingMode // "LEGACY")},
     configuration:$selected[0], profiles:$profiles[0],
     candidate:$c.profile, candidateActivationVersion:$c.activationVersion}
  ' > "$eval_dir/context.json"
```

Dla `LOCAL_STRUCTURED` edytuję `context.json`. Ustawiam
`configuration.configuration.settings.matchingMode` na `STRUCTURED_V1`
oraz wpisuję jawnie zaakceptowane ustawienia i włączone profile, w tym
role pokrewne i freelance według własnych preferencji. Pole `legacy`
zachowuję jako część istniejącego modelu danych. W `SAVED_STRUCTURED`
ustawienia zostają zgodne z pobraną rewizją. W każdym wariancie przypinam
`evaluatedAt` po datach wersji i obserwacji, a potem zachowuję ten sam
czas dla porównań. Silnik nie używa kursów walut, jak w bieżącym
`StructuredMatching`.

### Zatwierdzenie i uruchomienie

- [ ] Sprawdziłem źródła, ograniczenia i brakujące koszyki, odłożyłem kopie
  ofert i zamroziłem ostateczne identyfikatory.
- [ ] Ręcznie sprawdziłem wszystkie pola pod kątem prywatności i zachowania
  warunków oceny. Dopiero teraz ustawiam `approvedAnonymized: true`.
- [ ] Ustaliłem obie etykiety bez punktów i prognoz WorkDone. Dopiero teraz
  ustawiam `approvedLabels: true`.
- [ ] Wybrałem rzeczywistą wersję zatwierdzonych faktów, kontekst
  strukturalny, profile, preferencje i datę. Dopiero teraz ustawiam
  `approvedContext: true`.

Na lokalnym JDK 21 uruchamiam zadanie z repozytorium i pozostawiam raport
w katalogu prywatnym. Zadanie wymaga trzech ścieżek poza checkoutem i
tworzy nowy plik wynikowy.

```bash
cp "$eval_dir/observations-draft.json" "$eval_dir/observations-approved.json"
# Edytuję observations-approved.json i context.json zgodnie z listą powyżej.
(cd backend && \
  WORKDONE_MATCHING_CONTEXT="$eval_dir/context.json" \
  WORKDONE_MATCHING_REAL_OBSERVATIONS="$eval_dir/observations-approved.json" \
  WORKDONE_MATCHING_REAL_REPORT="$eval_dir/report-all.json" \
  WORKDONE_MATCHING_SUBSET=ALL \
  bash ./gradlew --no-daemon offlineRealMatchingEvaluation)
```

Raport zachowuje wyłącznie identyfikatory próbki, wersje, etykiety,
kody, znormalizowane wymagania i wyniki. `textLimits` używa tych samych
granic co parser opisu. `DESCRIPTION_LENGTH` sygnalizuje ograniczenie
surowego opisu do 24 000 znaków, `LINE_COUNT` pominięcie jednostek po
180. jednostce znormalizowanego tekstu, a `LINE_LENGTH` pominiętą
jednostkę powyżej 800 znaków. Limity liczby wymagań według typu
obowiązują osobno. Surowe opisy pozostają całe. Wejście ma limit
150 wpisów, 8 MiB na plik i 100 tys. znaków na opis. Przy odmowie
sprawdzam schemat, flagi, daty, mapę wersji i dozwolone wartości.
Komunikat celowo pomija prywatną treść.

### Interpretacja i podział przed kalibracją

Każdą pozycję z wybranego zbioru oceniam niezależnie od śladu zwrotu.
`retrieval` liczy oferty z obserwowanym zwrotem dostawcy z potwierdzonym
zapytaniem lub bez niego, importy legacy, importy ręczne i znaleziska
niezależne. Efekt planu, symulowana zgodność i recall dostawcy w tym
raporcie mają status `UNMEASURED`. Znalezisko niezależne jest tropem do
sprawdzenia pokrycia po porównaniu źródła, czasu i możliwości konkretnego
dostawcy. Stan produkcyjnego zapisu, kolejka i dostarczenie powiadomienia
pozostają poza pomiarem.

Oceny pokazują zastosowane profile, kwalifikację, obowiązkowe wymagania,
pokrycie dowodów, M, P i flagi routingu. Wynik M jest punktacją
dopasowania. P ustala kolejność prezentacji. Błędne twarde wykluczenia
liczę wśród ofert z zastosowanym profilem i etykietą `ELIGIBLE`, a błędne
włączenia wśród ofert z profilem i etykietą `INELIGIBLE`. Udział
`REVIEW_REQUIRED` i brak profilu mają w mianowniku całą ocenianą próbę.
Średnie pokrycie uwzględnia główne oceny z wynikiem kwalifikacji.
`assessmentCoverage` ma w mianowniku pozycje z profilem dopuszczone
do punktacji. Zestawienie błędów i pominięć oddziela kwalifikację od
routingu i limitu prezentacji.

Rankingi globalny i z kategoriami korzystają z tych samych ocen i limitów
5, 10 oraz wszystkich dopuszczonych ofert (`k: null`). Eksperyment
kategorii stosuje koszyki 05D.2 i uwzględnia przegląd. Koszyki próby
(`stratum`) pozostają niezależne. Recall w próbie ma w mianowniku wszystkie
`ELIGIBLE + RELEVANT`. Odmiana wśród dopuszczonych do raportu używa
wyłącznie dopuszczonych trafnych. Precyzja rozstrzygniętych ma w mianowniku
rozstrzygnięte pozycje widoczne w danym budżecie. Granice precyzji mają
w mianowniku wszystkie widoczne pozycje. Każdy ułamek podaje licznik i
mianownik, a zero w mianowniku daje `null`.

Przed 05D.4 zamrażam użyty plik i podział. Do grup powiązanych wariantów,
które warto zachować, wpisuję wspólne `duplicateGroup` w formacie
`group-0001`. Zwykłe powtórki usuwam. Podział używa stałego haszu grupy
lub ID próbki. W każdym koszyku odkłada około 30% grup (minimum jedną
przy co najmniej dwóch); pojedyncza grupa zostaje w kalibracji. Dla grupy
przekraczającej koszyki stosuje koszyk najmniejszego ID. W 05D.4 do decyzji
używam raportu `CALIBRATION`; `HOLDOUT` otwieram po zamrożeniu decyzji.
Aby uzyskać te pliki, używam tej samej komendy z odpowiednią wartością
`WORKDONE_MATCHING_SUBSET` i osobnymi ścieżkami wynikowymi. Mała próba
służy do analizy przypadków i nie uzasadnia wniosków o istotności
statystycznej ani o pokryciu całego rynku.
