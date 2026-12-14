# Pierwszy odbiór 07C.1 na QNAP TS-451, 14.12.2026

**NO-GO.** W obu przebiegach PG17 zabrakło trafienia pod filtrem, choć
wyszukiwanie dokładne zwróciło wiersz. Przekroczono też limity czasu.
Pokrycie dodatnich przypadków z cache pozostaje nierozstrzygnięte.
Obowiązują [pierwotne kryteria odbioru](README.md#kryteria-przed-pomiarem).
Produkcja działa na PostgreSQL 15.4 z Flyway V18.

Pomiar wykonano dla commitu `ff9af549c051acea234ad6048285405e206c04f3`.
[Pełna regresja PG17 w GitHub Actions](https://github.com/Widlakolak/workdone/actions/runs/49286559111)
zakończyła się sukcesem dla tego commitu.

## Migracja próbna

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

## Wyniki z raportów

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
  nie wyjaśnia pustych odpowiedzi. Wielkość błędu wymaga ponownego
  pomiaru z identyfikacją konkretnego wiersza.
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
  między wersjami. Wymagane jest porównanie wybranych wektorów i dokładnych
  odpowiedzi dla każdego wejścia.
- **Czas.** Po pełnym skanie referencyjnym sprawdzano kolejno tryby
  dokładny, zwykły i wymuszony HNSW, zawsze najpierw z filtrem. Wynik
  pochodził z jednego wykonania przed trzema pomiarami `EXPLAIN ANALYZE`.
  W mierzonych wykonaniach sprawdzano liczbę wierszy, bez identyfikacji
  sąsiada. Pomocniczy skan po `offerId` pojawiał się tylko po trafieniu.
  Włączano dla niego `enable_seqscan`, pozostawiając pozostałe ustawienia
  trybu. Koszt skanu nie wchodził do p95, ale mógł zmienić stan buforów.
  Pomiary PG17 powtarzano na tym samym indeksie. W każdym pomiarze PG15
  odtwarzano bazę i budowano indeks od nowa.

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

Braki wystąpiły na obu wersjach. Jednocześnie zmieniono wersję serwera,
pgvector, `ef_search` i instancję indeksu. Na tej podstawie nie można
przypisać braków migracji ani stwierdzić uszkodzenia indeksu.

- Graf HNSW może pomijać najbliższego sąsiada. Wpływ szerokości
  przeszukiwania można ocenić na tym samym grafie, a wpływ konstrukcji
  przez powtórzenie budowy z tymi samymi parametrami na dodatkowej kopii.
  Liczne identyczne wektory i skupiska bliskich sąsiadów mogą wpływać
  na kolejność wyników.
- Przy braku trafień po filtrze koszt przeglądania kandydatów może
  wzrastać z `ef_search` i z kolejnymi iteracjami skanu. Wskazówką są
  liczby odrzuconych wierszy i odczytów stron przy tej samej konfiguracji.
  W 0.8.2 tryb `strict_order` może pominąć bliższego kandydata odkrytego
  później, nawet jeśli poprzedni wiersz odrzucił filtr SQL.
  [Skan HNSW 0.8.2](https://github.com/pgvector/pgvector/blob/v0.8.2/src/hnswscan.c#L245-L322)
- Różnice reprezentacji lub obliczania cosinusa mogą mieć znaczenie dla
  prawie równych odległości i decyzji tuż przy progu. Rozstrzygające są
  zgodność wartości wejściowych i różnice dokładnych odległości na obu
  wersjach.
- Zgodny wymiar 1024 nie potwierdza wspólnego modelu. Obecny
  `OfferEmbeddingService` używa prefiksu `local-v1:` w kluczu cache.
  Inny prefiks, różne normy lub brak dodatnich wejść mogą wskazywać
  na różne źródła danych. Modelu historycznych wektorów nie ustalono.

## Strategie dla WorkDone

Na badanym commicie `OfferProcessor` oblicza cosinus w Javie. W bieżącym
potoku brak wywołań deduplikacji HNSW. Istniejący `isDuplicate` sprawdza,
czy zwrócono jakikolwiek wiersz spełniający próg. Wybór najbliższego
sąsiada jest osobnym wymaganiem jakości rankingu.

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

Ze względu na brak wywołań HNSW w bieżącym potoku zasadne jest rozważenie
osobnego odbioru migracji infrastruktury i przyszłej aktywacji wyszukiwania
wektorowego. Do czasu odrębnej decyzji właściciela obowiązuje NO-GO
dla przełączenia produkcji.
