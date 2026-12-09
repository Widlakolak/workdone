# Pomiar jakości dopasowania offline

Z katalogu głównego repozytorium, z JDK 21:

```sh
(cd backend && bash ./gradlew --no-daemon offlineMatchingEvaluation)
(cd backend && bash ./gradlew --no-daemon test)
```

Raport JSON trafia do `backend/build/reports/matching-quality-v1.json`.
Korpus [quality-v1.json](../backend/src/test/resources/matching/quality-v1.json)
zawiera 22 syntetyczne oferty PL i EN. Domyślna sekcja `local` ma status
`NO_REAL_OFFER_MEASUREMENT`.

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
  `wrongHardExclusions` sprawdza twarde wykluczenia wśród objętych planem
  ofert z etykietą `ELIGIBLE` lub `REVIEW`. Pokrycie dowodów jest
  średnią silnika po ocenach głównych z kwalifikacją.
- Przekroje `byDimension` grupują te same wyniki i pozycje globalnego
  top 5. Pusty mianownik daje `value: null`. W legacy metryki
  kwalifikowalności i pokrycia dowodów mają wartość `null`.

## Wynik fixture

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
