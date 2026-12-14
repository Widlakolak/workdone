# 07C.1 na QNAP TS-451, 14.12.2026 - odbiór, diagnostyka i podział zakresu

**NO-GO.** W obu przebiegach PG17 zabrakło trafienia pod filtrem, choć
wyszukiwanie dokładne zwróciło wiersz. Przekroczono też limity czasu.
Pokrycie dodatnich przypadków z cache pozostaje nierozstrzygnięte.
Obowiązują [pierwotne kryteria odbioru](README.md#kryteria-przed-pomiarem).
Produkcja działa bez zmian na PostgreSQL 15.4 z Flyway V18. Próbny PG17
jest zatrzymany.

**Zatwierdzono podział na 07C.1A i 07C.1B.** Wyniki pomiarów i NO-GO
z 14.12.2026 pozostają w historii. [Odbiór techniczny](07C1A.md)
ma własne rozliczenie. Przełączenie i aktywacja wyszukiwania wymagają
osobnych decyzji.

## Pierwsza próba 07C.1A na QNAP

**Przerwana.** Narzędzia z commitu
`7b1c85ea269df6d3cf0c5e123be3ffaa95a7c525`. Preflight przeszedł.
Przed startem backendu automat zapisał `PASS` dla `server`,
`extensions`, `flyway`, `dimensions`, `indexes`, `role`, `v19_v24`,
`offers`, `cache` i `before-integrity`. Następnie zapisał
`FAIL resources-or-stop` i `FAIL backend`. Backend został zatrzymany
przed health UP. Testy po starcie i kontrole integralności po zatrzymaniu
pozostają NOT TESTED.

Ostatnia próbka o 18:25:19 UTC 14.12.2026 miała `MemAvailable=4046692 KiB`,
`SwapTotal=24009972 KiB` i `SwapFree=24009708 KiB`. Warunek równości
`SwapTotal` i `SwapFree` przerwał próbę przy 264 KiB zajętego swapu.
Po zatrzymaniu odczytano `MemAvailable=4213996 KiB`,
`SwapCached=24 KiB` i tę samą zajętość swapu. Przez dodatkowe 10 s
`pswpin=0` i `pswpout=14` pozostały stałe. Pliku `STOP` nie było.
Źródło zajęcia swapu pozostaje nieustalone. Brak dowodów na przeciążenie
pamięci lub błąd backendu.

Backend zakończył się kodem 143, PostgreSQL i copier kodem 0. Nie
stwierdzono OOM, restartów ani pozostawionej blokady. Kontenery
produkcyjne działały poprawnie. Ręczne porównanie produkcji i kopii PG17
potwierdziło zgodne role, właścicieli, ACL i efektywne uprawnienia.
W sprawdzonym zakresie nie było niestandardowych ról ani grantów.
Baza nie publikowała portów, a wewnętrzna sieć obejmowała tylko backend
i PostgreSQL WorkDone. Poza backendem obserwowano ręczne polecenia
diagnostyczne przez SSH. W ok. dwóch minutach obserwacji liczniki
`idx_offers_embedding=0` i `spring_ai_vector_index=12` nie wzrosły.
Pełny cykl aplikacji pozostaje do sprawdzenia.

Powtórka wymaga [narzędzi z poprawionym monitoringiem](07C1A.md#próba-na-qnap)
i osobnego raportu. Wynik powtórki znajduje się w
[raporcie 07C.1A](07C1A.md#raport-07c1a-na-qnap).

## Uzupełnienie odbioru 07C.1A

- Automatyczny odbiór PG17/V24 i `be75e31` na QNAP zakończył się
  kodem 0, z 34 PASS w `results`, osobnym PASS preflight i 0 FAIL.
  Raport zachowuje statusy automatu, ręczne porównanie roli i ACL oraz
  mierzalne wyniki wpływu na host. Produkcyjne kontenery zachowały uptime,
  a podczas prób nie zauważyłem spowolnienia ani problemów z pozostałymi
  aplikacjami na QNAP (obserwacja operatora).
  [Raport automatyczny i dowody ręczne](07C1A.md#raport-07c1a-na-qnap)
- Audyt efektywnej konfiguracji wykazał `LEGACY` i zatwierdzony profil.
  W oknie 85 min 49 s zakończył się jeden zaplanowany cykl ingestion.
  Oba liczniki HNSW były stałe (0 i 12), bez restartu bazy i resetu
  statystyk. Audyt klientów jest zaliczony w sprawdzonym zakresie.
  Okna Jobicy i Remotive ograniczają wniosek o pokryciu dostawców.
  [Konfiguracja](07C1A.md#wynik-audytu-produkcji) · [Obserwacja](07C1A.md#obserwacja-aktywnego-ingestion)
- Odtworzenie `workdone.dump` na QNAP i start `2a0ea0c` z PG15.4/V18
  zakończyły się kodem 0. Zmierzono 26 s restore i 119 s do health,
  bez innych czynności operacyjnych. Uptime produkcji pozostał bez zmian.
  [Raport odtworzenia](07C1A.md#odtworzenie-rzeczywistego-archiwum-na-qnap)
- Uzupełnienie PG17/V24 zaliczyło lokalnie i w [CI](https://github.com/Widlakolak/workdone/actions/runs/49380673496) scoring LEGACY i zapis na
  właściwej rewizji z przygotowanych wektorów. Rzeczywista inferencja pozostaje
  `NOT TESTED`. [Scoring LEGACY](07C1A.md#scoring-legacy-z-cache)
- Po wznowieniu zapisów i efektów zewnętrznych obowiązuje odzyskanie na
  PG17 albo zweryfikowane uzgodnienie przed powrotem na PG15.
  [Rollback](README.md#rollback)

## Pierwszy odbiór

Pomiar wykonano dla commitu `ff9af549c051acea234ad6048285405e206c04f3`.
[Pełna regresja PG17 w GitHub Actions](https://github.com/Widlakolak/workdone/actions/runs/49286559111)
zakończyła się sukcesem dla tego commitu.

### Migracja próbna

Backup trwał 16 s, restore 23 s, a migracje Flyway V18 → V24 18 s.
Łącznie te trzy operacje zajęły 57 s. Wszystkie migracje zakończyły się
poprawnie. Plik `restore.diff` był pusty.

| Dane | Przed migracją | Po migracji |
|---|---:|---:|
| Oferty | 1103 | 1103 |
| Rewizje ofert | 1421 | 1421 |
| `vector_store` | 4112 | 4112 |
| `embedding_cache` | 1986 | 1986 |

Potwierdzono zgodność haszy istniejących danych. Dla `offer_lifecycle`
porównano pierwotne kolumny. Wszystkie historyczne wiersze mają
`outbox_eligible=false`.

### Wyniki z raportów

Cztery pomiary oparto na tym samym archiwum. Na PG15.4 z pgvector 0.5.1
ustawiono `ef_search=40`. Na PG17.10 z pgvector 0.8.2 ustawiono
`ef_search=200` i `iterative_scan=off`. Zwykły planer wybierał
`spring_ai_vector_index`. Na PG17 w obu przebiegach użyto identycznej próbki.

| Miara | PG15 I | PG15 II | PG17 I | PG17 II |
|---|---:|---:|---:|---:|
| Recall@1, stored z filtrem | 75% | 87,5% | 87,5% | 87,5% |
| Brak wiersza, stored z filtrem | 3/16 | 2/16 | 1/16 | 1/16 |
| Recall@1, cache bez filtra | 97,92% | 95,83% | 97,92% | 97,92% |
| Czas pomiaru | 79 s | 80 s | 145 s | 149 s |

Poniżej podano `total_p95_ms` dla zapytań z filtrem. Wartości obejmują
planowanie i wykonanie po stronie serwera.

| Tryb i grupa | PG15 I | PG15 II | PG17 I | PG17 II |
|---|---:|---:|---:|---:|
| HNSW, stored | 13,306 | 6,319 | 40,659 | 57,399 |
| HNSW, cache | 22,880 | 22,970 | 113,118 | 108,748 |
| Planer, stored | 13,536 | 9,633 | 43,421 | 40,532 |
| Planer, cache | 26,488 | 28,485 | 117,092 | 90,970 |
| Dokładne, stored | 168,548 | 118,865 | 169,850 | 228,540 |
| Dokładne, cache | 113,084 | 123,770 | 198,857 | 192,855 |

Na PG17 limit 100 ms dla cache przekroczono dwukrotnie w trybie HNSW
i raz przy zwykłym planie. Dodatkowy limit dla planera wyniósł
28,536 ms dla stored i 56,970 ms dla cache. Przekroczono go w obu grupach
w obu przebiegach. Z samych p95 nie można ocenić limitu maksimum 250 ms.

W `vector_store` nie stwierdzono NULL, zerowych wektorów ani brakujących
`offerId`. Minimalna dostępna pamięć hosta wyniosła 3,87 GiB. Nie używano
swapu. Podczas pomiarów PG17 nie wystąpiły OOM ani restarty. Po próbie
zatrzymano kopię PG17 i usunięto tymczasowe kopie PG15.

## Audyt pierwszej wersji pomiaru

- **Decyzja i ranking.** Dla wszystkich 16 różnych wejść stored dokładne
  SQL zwróciło wiersz przy progu 0,95. Na PG17 wynik 87,5% oznaczał
  14 zaliczonych trafień, jeden brak i jeden zwrócony wynik poza tolerancją
  w każdym przebiegu. Ostatni przypadek spełniał próg deduplikacji.
  Na PG15 analogicznie uzyskano 12 i 14 zaliczonych trafień.
- **Błąd przypisania odległości.** Pobierano tylko `offerId`, po czym
  wyznaczano minimum dla wszystkich wektorów tej oferty. Przy wielu
  wektorach można było zaliczyć gorszego sąsiada dzięki lepszemu
  wektorowi o tym samym `offerId`. Mogło to zawyżać Recall@1. Ten błąd
  nie wyjaśnia pustych odpowiedzi. Późniejsza inwentaryzacja wykazała po jednym
  wierszu na każdy `offerId`, więc ten mechanizm nie zawyżył wyniku na tej kopii.
- **Remisy.** Stosowano bezwzględną tolerancję odległości `1e-9`.
  Równe odległości mogą dotyczyć różnych wierszy. Różnica większa niż
  tolerancja wymaga sprawdzenia także pod kątem precyzji obliczeń.
  Tolerancja rankingu nie rozszerza warunku `1 - odległość >= 0.95`.
- **Pokrycie.** Żadne z 48 różnych wejść cache bez identycznego wektora
  w indeksowanej tabeli nie dało dokładnego trafienia przy progu 0,95.
  Mianownik Recall@1 pod filtrem wyniósł zero. Wynik bez filtra opisuje
  ranking, a wymagane cztery dodatnie przypadki z cache pozostają do
  znalezienia. Dostępność takich wejść w całym zbiorze jest nieznana.
- **Porównywalność.** Wejścia wybierano według MD5 tekstowej reprezentacji
  wektora. Zgodność całego archiwum nie przesądza o zgodności tej kolejności
  między wersjami. Poniżej podano wynik porównania wybranych wektorów
  i dokładnych odpowiedzi dla każdego wejścia.
- **Czas.** Po pełnym skanie referencyjnym sprawdzano kolejno tryby
  dokładny, zwykły i wymuszony HNSW, zawsze najpierw z filtrem. Wynik
  pochodził z jednego wykonania przed trzema pomiarami `EXPLAIN ANALYZE`.
  W mierzonych wykonaniach sprawdzano liczbę wierszy, bez identyfikacji
  sąsiada. Pomocniczy skan po `offerId` pojawiał się tylko po trafieniu.
  Włączano dla niego `enable_seqscan`, pozostawiając pozostałe ustawienia
  trybu. Koszt skanu nie wchodził do p95, ale mógł zmienić stan buforów.
  Pomiary PG17 powtarzano na tym samym indeksie. W każdym pomiarze PG15
  odtwarzano bazę i budowano indeks od nowa.

## Diagnostyka po korekcie pomiaru

Wyniki z TS-451 przekazane dla `18ef15ea7a70c00cfe41ff33a3ccfa82c658faa4`.
[Pełna regresja GitHub Actions](https://github.com/Widlakolak/workdone/actions/runs/49333866242)
zakończyła się sukcesem. Poniższe próby miały **jedną rundę czasową**.
Nie zastępują dwóch pełnych przebiegów ani oceny pozostałych limitów.

### Zgodność i porównanie HNSW

Wszystkie 64 wejścia (16 stored i 48 cache) są zgodne z czterema pierwotnymi
raportami. Potwierdzono zgodność binarną wektorów PG15 i PG17. Porównania
`baseline.tsv` obejmowały 64 wejścia, 0 różnic. Zgodność dokładnych wyników
nie gwarantuje zgodności odpowiedzi przybliżonych.

| Miara | PG15/40 | PG15/200 | PG17/40 | PG17/200 |
|---|---:|---:|---:|---:|
| Recall@1 stored z filtrem | 75% | 93,75% | 75% | 87,5% |
| Brak trafienia stored z filtrem | 4 | 0 | 4 | 1 |
| Niewłaściwy sąsiad stored z filtrem | 0 | 1 | 0 | 1 |
| Recall@1 cache bez filtra | 95,83% | 100% | 93,75% | 97,92% |
| Stored z filtrem, `total_p95_ms` | 10,187 | 15,104 | 18,072 | 65,890 |
| Cache z filtrem, `total_p95_ms` | 22,345 | 75,326 | 32,904 | 95,228 |

Dla obu wartości `ef_search` użyto jednego grafu PG15 i jednego zachowanego
grafu PG17 (na PG17 `iterative_scan=off`). Grafy między wersjami zbudowano
niezależnie. Parametry wynosiły `m=16`, `ef_construction=64`. Indeks PG17
zajmował 6 594 560 bajtów. Nie wystąpiły OOM, restarty ani użycie swapu.
Na obu grafach przy 200 wzrosły zarówno Recall@1, jak i p95. Różnicy między grafami nie można przypisać samej wersji serwera.

**Dwa błędy stored na PG17/200.** Pomiar uwzględnia odległość zwróconego
wiersza. Przy dokładnym minimum 0 każdy z remisujących wierszy byłby poprawny.

| Ścisłe remisy | Wynik HNSW | Znaczenie |
|---:|---|---|
| 24 | Odległość 0.03661256373867139 z filtrem | Podobieństwo ≥ 0,95. Decyzja o duplikacie poprawna, ranking poza tolerancją `1e-9`. |
| 51 | Odległość 0.24156199244772036 bez filtra, brak wiersza z filtrem | Fałszywie ujemna decyzja o duplikacie. |

### Inwentaryzacja i pokrycie

- `vector_store` zawiera 4112 wierszy, 190 różnych binarnie wektorów
  i 3922 nadmiarowe kopie (95,38%). Jest 125 grup powtórzeń, największa
  ma 51 wierszy. Każdy z 4112 różnych `offerId` występuje raz. Brak NULL
  w wektorach, wektorów zerowych i brakujących `offerId`. Ujemne współrzędne
  występują w 64 wierszach, normę jednostkową w tolerancji `1e-5` ma 4049.
  Nie znaleziono identyfikatora modelu w badanych polach metadanych.
- `embedding_cache` zawiera 1986 wierszy, w tym 781 z prefiksem `local-v1:`
  i 1205 o nieustalonym pochodzeniu. Wszystkie mają normę jednostkową
  w tolerancji `1e-5` i nie mają ujemnych współrzędnych.
- Z 1824 różnych kwalifikujących się wektorów cache bez identycznego
  odpowiednika w `vector_store` sprawdzono pierwsze 64 w dwóch partiach
  po 32 (po 10 s). Przy progu 0,95 było 0 trafień. Podobieństwo najlepszych
  sąsiadów wynosiło od 15,819463% do 89,042257%. Status **partial**.
  Dla pozostałych 1760 wynik jest nieznany. Nie sumujemy tej próbki
  z 48 wejściami pierwszego odbioru bez potwierdzenia rozłączności.

## Co wiadomo o obu wersjach pgvector

W obu wersjach `vector_send` zapisuje dwa pola 16-bitowe i współrzędne
`float4`. Przy obliczaniu `<=>` iloczyn skalarny i sumy kwadratów gromadzone
są w pojedynczej precyzji, a dzielenie wykonywane jest w podwójnej.
Tolerancja `1e-9` stanowi warunek odbioru. Kod nie gwarantuje takiej
dokładności obliczeń dla dowolnych wektorów.
[Implementacja 0.5.1](https://github.com/pgvector/pgvector/blob/v0.5.1/src/vector.c)
oraz [0.8.2](https://github.com/pgvector/pgvector/blob/v0.8.2/src/vector.c)

W obu wersjach HNSW z `vector_cosine_ops` wykorzystuje normę i ujemny
iloczyn skalarny. Przy niemal równych odległościach kolejność w indeksie
może różnić się od kolejności według `<=>` na oryginalnych wektorach.
[Klasa operatorów 0.5.1](https://github.com/pgvector/pgvector/blob/v0.5.1/sql/vector.sql)
oraz [0.8.2](https://github.com/pgvector/pgvector/blob/v0.8.2/sql/vector.sql)

Od wersji 0.6.0 zmieniono domyślny sposób składowania typu `vector`
z `extended` na `external` i dodano równoległą budowę HNSW. Zmiana
składowania może wpływać na kompresję i koszt odczytu. Od wersji 0.7.0
na Linux x86-64 dostępny jest dobór implementacji funkcji odległości
zależnie od procesora. Wpływ tych zmian na TS-451 wymaga pomiaru.
[Historia zmian pgvector](https://github.com/pgvector/pgvector/blob/v0.8.2/CHANGELOG.md)

## Hipotezy do rozstrzygnięcia

Braki wystąpiły na obu wersjach, także przy takim samym `ef_search=40`.
Wpływ parametrów przeszukiwania sprawdzono w obrębie każdego grafu.
Niezależna budowa grafów, różnice serwera i pgvector nadal uniemożliwiają
przypisanie błędów samej migracji lub stwierdzenie uszkodzenia indeksu.

- Liczne identyczne wektory i skupiska bliskich sąsiadów mogą wpływać
  na przeszukiwanie grafu. Same remisy nie tłumaczą różnicy odległości
  ani pustej odpowiedzi.
- Przy braku trafień po filtrze koszt przeglądania kandydatów może
  wzrastać z `ef_search` i z kolejnymi iteracjami skanu. Wskazówką są
  liczby odrzuconych wierszy i odczytów stron przy tej samej konfiguracji.
  W 0.8.2 tryb `strict_order` może pominąć bliższego kandydata odkrytego
  później, nawet jeśli poprzedni wiersz odrzucił filtr SQL.
  [Skan HNSW 0.8.2](https://github.com/pgvector/pgvector/blob/v0.8.2/src/hnswscan.c#L245-L322)
- W obu błędnych przypadkach odległości są daleko od dokładnego minimum.
  Porównania dokładne nie wykazały różnic między wersjami.
- Zgodny wymiar 1024 nie potwierdza wspólnego modelu. Obecny
  `OfferEmbeddingService` używa prefiksu `local-v1:` w kluczu cache.
  Inny prefiks, różne normy lub brak dodatnich wejść mogą wskazywać
  na różne źródła danych. Modelu historycznych wektorów nie ustalono.

## Historia zapisu i pochodzenie danych

Poniższe zmiany wynikają z historii Git. Nie ustalono, które wersje uruchamiano
podczas tworzenia poszczególnych wierszy na TS-451.

| Commit | Ścieżka w kodzie |
|---|---|
| `be5944b`, `7100598` | `OfferAnalysisFacade` zapisuje tekst oferty przez `OfferVectorStore.save`. Deduplikacja przez zapytanie tekstowe przechodzi do orkiestratora. W `7100598` konfiguracja wskazuje OpenAI i 768 wymiarów w magazynie. Nie dowodzi to pochodzenia dzisiejszych 1024D. |
| `65982d2` do `4c700d1` | Konfiguracja 1024D. `OfferProcessor` sprawdza duplikat na gotowym wektorze, potem przekazuje tekst do `save`. W `4c700d1` model podstawowy to Cohere `embed-multilingual-v3.0`, kolejny to OpenAI, a ścieżka awaryjna w `FallbackEmbeddingModel.call` obejmuje lokalne haszowanie. Od `1d2783c` flaga lokalnego fallbacku w wątku pozwala pominąć deduplikację. |
| `dcf50a1`, `2b12ffb` | Pierwsza zmiana usuwa wywołania deduplikacji i zapisu dokumentu z procesora oraz wprowadza `LocalHashEmbeddingModel`. Druga dodaje cache JDBC dla `OfferEmbeddingService` z modelem fallback i kluczem MD5 bez prefiksu. |
| `4b6fec5`, `9251825` | Orkiestrator na krótko wraca do `isDuplicate` bez przywrócenia zapisu dokumentów. Etap 02A usuwa to wywołanie, wskazuje wprost model lokalny i oddziela jego klucze prefiksem `local-v1:`. |
| `5295fef`, `9a735a7` | Scoring lokalny w `OfferProcessor.prepare` oraz późniejsza diagnostyka E5 w oddzielnym cache V18. |

**Dwa niezależne obliczenia.** W `4c700d1` orkiestrator generował wektory
partiami przez `OfferEmbeddingService` lub procesor uzupełniał brak pojedynczo.
`OfferVectorStore.save` tworzył nowy `Document` z treścią i metadanymi
`offerId`, `company`, `source`. Spring AI 2.0.0-M4 w `PgVectorStore.doAdd`
wywołuje model ponownie na tekście dokumentu. Nie przekazano wektora użytego
przy deduplikacji ani wersji modelu. Po zmianie dostępności dostawcy wynik
mógł więc pochodzić z innego modelu. Flaga wątku nie jest metadanymi wiersza.

### Co może wyjaśniać 3922 kopie

1. **Ponowne pobranie tej samej oferty pod nowym UUID.** W `4c700d1`
   m.in. mappery Jobicy, Jooble i Remotive generowały UUID. Orkiestrator
   odrzucał znane URL lub fingerprinty na podstawie ofert. Po pominięciu
   deduplikacji przy fallbacku procesor nadal zapisywał dokument **przed**
   wywołaniem `OfferScoringFacade.score`. Niespełnienie wymagań mogło
   zakończyć metodę zwykłym `skipped()` bez `store.upsert` i bez wyjątku.
   Taka oferta mogła wracać w kolejnych cyklach. To konkretny mechanizm
   zgodny z rozkładem danych. Częstotliwości nie znamy. Powtórny zapis pod
   tym samym tekstowym `offerId` nie tłumaczy tej próbki.
2. **Ta sama treść dla różnych rekordów.** `OfferContentBuilder` w `4c700d1`
   i dziś korzysta z tytułu, firmy, lokalizacji i opisu. Upraszcza białe znaki,
   usuwa HTML z opisu, zastępuje NULL pustym polem. Nie uwzględnia URL,
   ID ani źródła. Kopie ogłoszeń, szablony lub brakujące pola mogą dać
   identyczne wejście. Nie znaleziono stałej treści zamiast tych pól.
   Ewentualny błąd mapowania danych źródłowych wymaga weryfikacji na kopii.
3. **Różne treści o tym samym wektorze.** Lokalny algorytm zamienia tekst
   na małe litery, dzieli po białych znakach, sumuje wystąpienia według
   `Arrays.hashCode` bajtów UTF-8 modulo 1024 i normalizuje L2.
   Gubi kolejność, dopuszcza kolizje tokenów i zrównanie proporcjonalnych
   rozkładów. Sama kolizja tokenów nie wyjaśnia skali identycznych wektorów.
   Ujemne składowe wykluczają ten algorytm dla 64 wierszy. Nieujemność
   i norma bliska 1 nie dowodzą jego użycia w pozostałych. Nie wiadomo,
   jak grupy norm i znaków się przecinają. Stary klucz cache bez wersji
   również nie identyfikuje dostawcy.

### Powiązanie z job_offers

**Co najmniej 3009 z 4112 różnych wartości tekstowych** nie może być równych
`job_offers.id::text` w migawce z 1103 ofertami. To dolna granica dla zapisu
kanonicznego. Różne napisy mogą reprezentować ten sam UUID. Metadane nie mają
klucza obcego do ofert. Nawet zgodny UUID nie potwierdza zgodności treści
z aktualną rewizją ani aktywnego statusu oferty. Inwentaryzacja grupowała
po `offerId` bez złączenia. Bez kopii QNAP lub agregatów ze złączenia dokładne
pokrycie pozostaje nieznane.

Przy następnym dostępie do odizolowanej kopii PG17 można ustalić pokrycie
i rozkład treści w jednej migawce. Poniższe SQL zwraca tylko liczby.
Nie wymaga inferencji ani wyszukiwania przybliżonego.

```sql
BEGIN ISOLATION LEVEL REPEATABLE READ READ ONLY;
SET LOCAL search_path = pg_catalog, public;
SET LOCAL statement_timeout = '30s';
SET LOCAL lock_timeout = '2s';
DO $check$
BEGIN
    IF current_database() <> 'workdone_rehearsal' THEN
        RAISE EXCEPTION 'Wymagana odizolowana kopia workdone_rehearsal';
    END IF;
END
$check$;

WITH ids AS (
    SELECT metadata->>'offerId' AS raw_id FROM vector_store
), parsed AS (
    SELECT CASE WHEN pg_input_is_valid(raw_id, 'uuid') THEN raw_id::uuid END AS offer_id
    FROM ids
)
SELECT count(*) AS stored,
       count(*) FILTER (WHERE v.offer_id IS NULL) AS missing_or_invalid,
       count(*) FILTER (WHERE v.offer_id IS NOT NULL AND j.id IS NULL) AS unmatched_uuid,
       count(j.id) AS matched_rows, count(DISTINCT j.id) AS matched_offers,
       (SELECT count(*) FROM job_offers) - count(DISTINCT j.id) AS offers_without_match
FROM parsed v LEFT JOIN job_offers j ON j.id = v.offer_id;

WITH groups_of_copies AS (
    SELECT count(*) AS n, count(NULLIF(btrim(content), '')) AS populated,
           count(DISTINCT sha256(convert_to(content, 'UTF8'))) AS texts
    FROM vector_store WHERE embedding IS NOT NULL
    GROUP BY sha256(vector_send(embedding)) HAVING count(*) > 1
)
SELECT count(*) FILTER (WHERE populated < n) AS incomplete_groups,
       count(*) FILTER (WHERE populated = n AND texts = 1) AS one_text_groups,
       count(*) FILTER (WHERE populated = n AND texts > 1) AS multiple_text_groups
FROM groups_of_copies;
ROLLBACK;
```

Trzy grupy powinny dać łącznie 125. Identyczność tekstu nie rozstrzyga,
czy wracała ta sama oferta, czy różne ogłoszenia. Przy wielu tekstach warto
porównać zagregowane liczby według kompletności pól, znaku współrzędnych
i zgodności binarnej z cache według prefiksu. Żaden z tych sygnałów sam
nie przypisuje historycznego modelu.

## Zależności aplikacji

Audyt źródeł `18ef15e`, konfiguracji i bibliotek Spring AI 2.0.0-M4 obejmuje
kod repozytorium. Obraz wdrożony na V18, nadpisania konfiguracji i klienci
spoza repozytorium wymagają osobnego potwierdzenia.

| Ścieżka | Faktyczna zależność |
|---|---|
| Pobieranie i import ręczny | `JdbcOfferStore.observe` rozpoznaje tożsamość m.in. po identyfikatorze dostawcy i aliasach URL. Import ma też klucz treści i obsługę wskazanej rewizji. Brak zapytania do `vector_store`. |
| Cykl LEGACY | `CandidateProfileService` przygotowuje lokalną reprezentację kandydata. `OfferEmbeddingService.embedOffer` używa tekstu technicznego i klucza `local-v1:` + MD5 tekstu UTF-8. `EmbeddingCacheStore` poza testami używa JDBC, odczytu po `text_hash` i przy braku wpisu lokalnej inferencji oraz `INSERT … ON CONFLICT DO NOTHING` do `embedding_cache`. `OfferProcessor.prepare` używa wyłącznie cosinusa w Javie z `OfferVectorStore`. Wynik wpływa na scoring. |
| STRUCTURED_V1 i API ocen | `StructuredMatching` korzysta opcjonalnie z `SemanticService` (domyślnie wyłączony). [Worker E5](../EMBEDDINGS.md) zwraca 384D. `SemanticCache` używa `semantic_embedding_cache` po reprezentacji, skrócie i celu. Cykl może zapisać wynik, jawny podgląd tylko czyta cache. Cosinus w Javie służy diagnostyce. Przy aktywnej diagnostyce endpoint stanu sprawdza gotowość workera i liczebność cache. |
| Pozostałe endpointy, harmonogramy i workery | W kontrolerach, zadaniach digestu, dispatcherze, obsłudze AI, Discorda i procesie workera nie znaleziono wywołań wyszukiwania, zapisu dokumentów ani deduplikacji wektorowej. |
| Kod bez wywołań biznesowych | `OfferDeduplicationService.isDuplicate` pomija NULL i lokalny fallback, poza tym pyta przez JDBC o top 1 przy 0,95. Brak wywołań tego serwisu poza testami. Nie ma też wywołań wariantu tekstowego `findSimilarOfferIds` → `similaritySearch` ani `OfferVectorStore.save` → `VectorStore.add`. |
| Start aplikacji | `OfferVectorStore` wymaga beana `VectorStore`. `spring.ai.model.embedding=none` nie usuwa własnego `@Primary FallbackEmbeddingModel` ani startera pgvector. `application.yaml` ustawia `initialize-schema: true`, HNSW, cosinus i 1024D. `PgVectorStore.afterPropertiesSet` wykonuje `CREATE … IF NOT EXISTS` dla rozszerzeń `vector`, `hstore`, przy UUID także `uuid-ossp`, schematu, tabeli i indeksu. Nie wyszukuje sąsiadów. |
| Flyway i próba migracji | V1/V3 i test planu w `validate.sql` dotyczą osobnego `idx_offers_embedding` na `job_offers.embedding`. V19–V24 nie włączają wyszukiwania. Pomiar 07C.1 dotyczy `spring_ai_vector_index` na `vector_store.embedding`. |

**Ryzyko migracji.** Nie znaleziono ścieżki przenoszącej błędy recall lub
p95 badanego SQL na bieżące decyzje aplikacji. Pozostaje zależność od
pgvector, odtworzenia danych i startowego DDL. Brak uprawnień może przerwać
start, brak indeksu może uruchomić kosztowną budowę, a `IF NOT EXISTS` nie
potwierdza poprawności istniejącej definicji. Przywrócenie wyszukiwania
bez weryfikacji korpusu grozi też odrzucaniem ofert na podstawie
historycznych dokumentów bez powiązania z aktualną ofertą.

## Strategie dla przyszłej deduplikacji

| Strategia | Poprawność i koszt |
|---|---|
| Sam HNSW z filtrem | Znaleziony wiersz przechodzi filtr. Pusta odpowiedź może pomijać duplikat, co zaobserwowano na obu wersjach. |
| Dokładne top 1 | Zapewnia odniesienie dla rankingu. Zaobserwowane p95 na PG17 przekraczało 100 ms dla obu grup. |
| HNSW i dokładna ocena kandydatów | Ponowne uporządkowanie może poprawić wynik wśród znalezionych kandydatów. Nie odzyskuje pominiętych wierszy. Obecne SQL już sprawdza próg na zwracanych wierszach. |
| HNSW i dokładne sprawdzenie po pustej odpowiedzi | Zapewnia poprawną decyzję binarną przy tej samej migawce i tym samym progu. Dla wszystkich 48 wejść cache trzeba byłoby ponieść koszt obu wyszukiwań. Trafienie nie gwarantuje najlepszego sąsiada. |
| Dokładne `EXISTS` z samym warunkiem podobieństwa | Pozwala zakończyć skan po pierwszym trafieniu. Brak wyniku wymaga sprawdzenia całego zbioru. Czas takiego zapytania wymaga oddzielnego pomiaru. |

Dla przyszłej deduplikacji binarnej zaleca się w pierwszej kolejności
porównanie dokładnego `EXISTS` z wariantem HNSW i dokładnym sprawdzeniem
pustej odpowiedzi. Wybór zależy od udziału pustych odpowiedzi w rzeczywistym
ruchu i kosztu obu ścieżek na TS-451. Włączenie deduplikacji wymaga
osobnej decyzji.

## Zatwierdzona kolejność

1. Po zakończonych 07A i 07B obowiązuje
   [rozliczenie odbioru 07C.1A](07C1A.md#warunki-zamknięcia). Audyt obu
   przypiętych wersji i cyklu produkcji uzupełnia powyższą analizę.
2. [07C.2](07C2-results.md) zakończono po osobnej zgodzie 15.12.2026.
   Odbiór startowy PG17/V24 i Discord zaliczony. 07C.3 (stabilizacja)
   pozostaje otwarty; nie zmienia to wyniku odbioru jakości HNSW.
3. **07C.1B przed aktywacją.** Na kopii powiązać `vector_store` z
   `job_offers` i rewizjami, zbadać potencjalne sieroty oraz 3922 nadmiarowe
   kopie. Ustalić pochodzenie embeddingów, oddzielić przestrzenie modeli,
   wybrać zastosowanie i korpus. Porównać dokładne `EXISTS`, HNSW i HNSW
   z dokładnym fallbackiem na reprezentatywnych przypadkach dodatnich
   i ujemnych. Pozostałe 1760 wejść czeka. Zachować [wszystkie kryteria
   07C.1](README.md#kryteria-przed-pomiarem), w tym Recall@1 pod filtrem
   100%, zgodność liczby wyników, pokrycie cache, plany, oba pełne przebiegi,
   limity czasu i zasobów. **Odbiór pozostaje niezaliczony.** Aktywacja
   wymaga osobnej decyzji.
