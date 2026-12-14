# Diagnostyka 07C.1 na QNAP TS-451

**Status NO-GO.** Na zachowanym grafie potwierdzono oba błędy PG17/200.
[Wyniki krótkich prób i audyt](07C1-results.md#diagnostyka-po-korekcie-pomiaru)
obejmują też częściowe rozszerzenie próbki. PG17 jest zatrzymany.
Po [zatwierdzeniu podziału](07C1-results.md#zatwierdzona-kolejność)
ta procedura należy do odłożonego 07C.1B. W [07C.1A](07C1A.md)
nie wznawiamy survey pozostałych 1760 wejść, pomiarów ani przebudowy.
Obowiązują [dotychczasowe kryteria](README.md#kryteria-przed-pomiarem).

## Przygotowanie i przerwanie próby

W sesji SSH należy pobrać skrypty [przez HTTPS z pełnego SHA](README.md#1-wejście-na-nas-i-identyfikacja-źródła)
do nowego prywatnego katalogu `TOOLS` poza PGDATA. Wymagany jest zestaw
z poprawkami diagnostycznymi. `ff9af54` identyfikuje wcześniejszy pomiar.
Na QTS wystarczą narzędzia z 07B, `awk` i `cmp`. Wznowienie korzysta
z zachowanego archiwum, bez wykonywania nowego backupu. Należy pominąć
pozostałe kroki 07B dotyczące źródła, backupu i migracji. Nie wymaga
Git, `od` ani `mkfifo`.

Przed rozpoczęciem należy sprawdzić w Container Station ID, etykiety, ścieżkę
PGDATA próby i źródła oraz brak innych użytkowników tych samych plików,
także przez aliasy udziału. W czasie próby należy wykluczyć wdrożenia
i zmiany mountów. Wznowienie powoduje zwykłe zapisy serwera przy starcie
i zatrzymaniu. Jeśli potrzebna jest kopia bitowa zatrzymanego klastra,
należy ją zabezpieczyć przed uruchomieniem. Zmiana ID źródła, obrazu,
mountu, numeru inode, sumy archiwum lub migawki wymaga wyjaśnienia.
Pliki kontrolne sesji muszą pochodzić z pierwotnej próby.

Skrypt korzysta z lokalnego gniazda Dockera. Po stronie źródła sprawdzane
są metadane kontenera i ścieżka. Wszystkie zapytania trafiają do
`workdone_rehearsal` w kontenerze bez sieci i portów. Nie uruchamia się
backendu, harmonogramów, workera, Discorda, dostawców ani AI. W sesji
nie są potrzebne produkcyjny `.env`, klucze ani pliki CV. Każde
wywołanie pomiaru zapisuje nowy prywatny katalog i wypisuje jego ścieżkę.
W `config` są m.in. ID kontenera, limity, czas UTC i żądane parametry.
`scripts.sha256` i `archive.sha256` umożliwiają identyfikację materiału.
Należy zachować również `TOOLS/commit`. Na zewnątrz przekazuje się wyłącznie
agregaty. Pliki z identyfikatorami, skrótami, logi i kopie pozostają prywatne.

- Przed każdym pomiarem wymaga się 1280 MiB dostępnego RAM i zapasu
  4 × rozmiar bazy + 1 GiB na udziale. Osobno należy sprawdzić magazyn
  Dockera, limity 384 MiB i 0,75 CPU oraz stan produkcji. W drugiej sesji
  należy obserwować `docker stats`, `/proc/meminfo`, miejsce i opóźnienia.
  Pomiary wykonywane są szeregowo. Próbki `*.samples` mogą pominąć krótki pik.
- Przy wzroście swapu, zejściu poniżej progu pamięci, OOM, restarcie,
  nieoczekiwanym obciążeniu albo wpływie na produkcję należy przerwać próbę.
  W drugiej sesji, po ustawieniu `RUN` i `TOOLS` jak poniżej, służy do tego
  `sh "$TOOLS/infra/pg17/rehearse.sh" cancel "$RUN"`. Anulowanie dotyczy
  aktywnego pomiaru z oznaczeniem tej sesji. Wynik `t` oznacza wysłanie
  sygnału do procesu. Pusta odpowiedź wymaga sprawdzenia fazy pracy.
  Podczas startu lub restore można przerwać skrypt przez Ctrl+C.
  Samo zamknięcie SSH może pozostawić proces w kontenerze.
- Po zakończeniu klienta należy sprawdzić stan kontenerów, a działający
  PG17 zatrzymać przez `sh "$TOOLS/infra/pg17/rehearse.sh" stop "$RUN"`.
  Po twardym przerwaniu obowiązuje [kontrola blokady z 07B](README.md#4-flyway-pomiary-i-odbiór).
  Kopię pomocniczą rozpoznaje się po nazwie `<projekt>-vector-reference`,
  etykiecie `com.workdone.vector.reference` i nowym anonimowym wolumenie.
  Wymaga sprawdzenia przed ręczną interwencją. Niekompletne raporty pozostają
  w katalogu sesji. Blokada `.lock` chroni przed równoległym pomiarem.

## 1. Inwentaryzacja i powtórzenie niezgodności

Po pobraniu narzędzi należy wskazać zachowaną sesję. Poniżej należy
podstawić ścieżkę i nazwy czterech raportów z 14.12.2026. Przy kolejnych logowaniach
trzeba przywrócić również `TOOLS` i ścieżki raportów.

```sh
set -eu
umask 077
export LC_ALL=C
RUN='/bezwzgledna/sciezka/do/workdone-pg17-XXXXXXXX'
OLD='vectors-pg17-AAAAAAAA vectors-pg17-BBBBBBBB vectors-pg15-CCCCCCCC vectors-pg15-DDDDDDDD'
DIR="$TOOLS/infra/pg17"
SCRIPT="$DIR/rehearse.sh"
for old in $OLD; do
  test -f "$RUN/$old/measurement.ok"
  test -s "$RUN/$old/queries.log"
done
INFO=$(sh "$SCRIPT" resume "$RUN")
cat "$INFO/config" "$INFO/inventory.tsv"
```

Wznowienie dotyczy wyłącznie zatrzymanego PG17 po Flyway. Przed startem
sprawdzane są m.in. etykiety, obraz i fizyczna tożsamość montowania.
Porównanie `resumed.tsv` z `migrated.tsv` wykrywa zmianę danych,
sekwencji i definicji indeksów. Raport nie zawiera struktury krawędzi grafu.
Przy błędzie weryfikacji po starcie skrypt zatrzymuje wznowiony kontener.

W `inventory.tsv` należy sprawdzić `spring_ai_vector_index`, klasę
`vector_cosine_ops`, ważność i gotowość, rozmiar, opcje i efektywne
`m`, `ef_construction`. W obu wersjach brak opcji oznacza odpowiednio
16 i 64. `storage` zawiera sposób składowania kolumny. `distribution`
pokazuje normy, liczbę wektorów z ujemną współrzędną oraz skrót
wielozbioru wektorów. `per_offer` podaje kolejno liczbę wierszy na ofertę,
liczbę różnych wektorów tej oferty i liczbę takich ofert.
`duplicates` i `provenance` ułatwiają ocenę powtórzeń i pochodzenia.
W razie rozbieżności względem pierwotnego zbioru należy wstrzymać pomiar.

```sh
P200=$(sh "$SCRIPT" probe "$RUN" 200 off)
test -f "$P200/measurement.ok"
grep -E 'NOTICE:  (settings|summary) ' "$P200/queries.log"
grep -E '"outcome": "(missing|unexpected|wrong_neighbor|within_tolerance)"' "$P200/queries.log" || true
```

`probe` wykonuje na 16 wejściach stored i 48 cache dokładny skan
referencyjny, wyszukiwanie przez HNSW z filtrem i bez filtra oraz po jednym
pomiarze czasu. Limit całego bloku SQL wynosi 120 s. Pierwsze 64 wejścia
są wybierane jak w `ff9af54`. Należy sprawdzić zestaw względem starych
raportów. Poniższe polecenia wykorzystują wyłącznie pola `input` i `result`
ze starego formatu. Wyodrębnione skróty służą do ponownego doboru próbki.

```sh
REPLAY=$(mktemp -d "$TOOLS/replay-XXXXXXXX")
cut -f 2 "$P200/baseline.tsv" | sort > "$REPLAY/current"
test "$(wc -l < "$REPLAY/current")" -eq 64
for old in $OLD; do
  log="$RUN/$old/queries.log"
  sed -n 's/^.*NOTICE:  input .*"id": "\([a-f0-9]*\)".*/\1/p' "$log" | sort > "$REPLAY/$old"
  cmp "$REPLAY/current" "$REPLAY/$old"
  awk '/NOTICE:  input / {positive = /"eligible": [1-9]/}
       /NOTICE:  result / && (/"hit": false/ || (/"returned": 0/ && (positive || /"unfiltered"/)))' "$log" |
    sed -n 's/^.*"id": "\([a-f0-9]*\)".*/\1/p' >> "$REPLAY/previous"
done
```

Dla każdego przypadku `missing` należy sprawdzić `unfiltered`
o tym samym `id`. Przy podobieństwie poniżej 0,95 graf nie
dostarczył kwalifikującego się kandydata na pierwszym miejscu. Przy `wrong_neighbor`
pod filtrem deduplikacja zwróciła wynik dodatni. Do oceny remisu służą
`exact_ties` i `delta`. `identical` porównuje zapis binarny wejścia
i trafienia. Poniżej opisano [interpretację metryk](#odczyt-raportów).
Na tym kończy się pierwszy etap. Przy przerwie należy zatrzymać PG17.

```sh
sh "$SCRIPT" stop "$RUN"
```

## 2. Kontrolowane porównanie grafów

Po zatrzymaniu PG17 można odtworzyć z tego samego archiwum jednorazową
kopię PG15. Dwa pomiary w jednym poleceniu używają tego samego grafu.
Drugi parametr może mieć wartość `-` dla pojedynczej próby.

```sh
PAIR=$(sh "$SCRIPT" probe-reference "$RUN" 40 200)
R40=$(printf '%s\n' "$PAIR" | sed -n '1p')
R200=$(printf '%s\n' "$PAIR" | sed -n '2p')
awk -f "$DIR/vector-compare.awk" "$P200/baseline.tsv" "$R200/baseline.tsv"
awk -f "$DIR/vector-compare.awk" "$R40/baseline.tsv" "$R200/baseline.tsv"
```

Każda kopia pomocnicza ma izolację sieciową, nowy anonimowy wolumen i limit
jak PG17. Przed pomiarem porównuje się jej migawkę z `source.tsv`.
Skrypt usuwa po próbie wyłącznie utworzony przez siebie kontener pomocniczy
z tym wolumenem. Osobne wywołania `probe-reference` budują osobne grafy.

```sh
INFO=$(sh "$SCRIPT" resume "$RUN")
P40=$(sh "$SCRIPT" probe "$RUN" 40 off)
awk -f "$DIR/vector-compare.awk" "$P40/baseline.tsv" "$R40/baseline.tsv"
```

Przed porównaniem jakości należy potwierdzić zgodność `archive.sha256`
i skrótów obu grup w `inventory.tsv`. `vector-compare.awk` sprawdza
dla każdego wejścia z `baseline.tsv` grupę, MD5 tekstu, SHA-256 formatu
`vector_send`, liczbę spełniających próg, minimum z tolerancją `1e-9`
i zbiór ścisłych remisów według liczby i skrótu uporządkowanych ID.
Ostatnia kolumna podaje następną większą odległość lub `-`. Rozbieżność
przerywa porównanie. Należy rozstrzygnąć różnice danych i obliczeń
przed przypisaniem winy indeksowi.

## 3. Rozszerzenie próbki bez nowej inferencji

Jedno wywołanie `survey` sprawdza dokładnie do 32 kolejnych różnych
niezerowych wektorów cache bez identycznego wektora w tabeli.
Limit bloku SQL wynosi 45 s. Kolejne partie zaczynają się od przesunięć
0, 32, 64 itd. Należy ocenić zasoby po każdej partii. Poniższy przykład
obejmuje dwie partie. W razie potrzeby kolejne ukończone pliki należy
dodawać w kolejności rosnących przesunięć z tej samej sesji.

```sh
B0=$(sh "$SCRIPT" survey "$RUN" 0)
cat "$B0/postgres.timing"
```

```sh
B32=$(sh "$SCRIPT" survey "$RUN" 32)
test -f "$B0/measurement.ok"
test -f "$B32/measurement.ok"
SELECTION=$(mktemp -d "$TOOLS/selection-XXXXXXXX")
awk -v previous="$REPLAY/previous" -f "$DIR/vector-sample.awk" \
  "$B0/survey.tsv" "$B32/survey.tsv" > "$SELECTION/ids" 2> "$SELECTION/coverage"
cat "$SELECTION/coverage"
IDS="$SELECTION/ids"
```

Kolejne pola `survey.tsv` to grupa, numer od 1, liczebność zbioru,
skróty tekstowy i binarny, liczba trafień, dystans minimalny i kolejny
większy dystans. Dobór do 48 wejść uwzględnia wcześniejsze niezgodności,
najbliższe przypadki po obu stronach progu, najbliższe zeru, prawie
remisujące i pozostałe dodatnie i puste przypadki. Stała grupa stored
zapewnia wejścia identyczne. O tym, jak blisko progu i zera udało się
dotrzeć, rozstrzygają rzeczywiste odległości. Wybór według trudności
nie odtwarza częstości zdarzeń w ruchu.

`partial` oznacza niepełny przegląd. Brak wystarczającej liczby trafień
w całym zbiorze można stwierdzić dopiero po pokryciu wszystkich numerów
bez luk, z `surveyed=total`. Przy `insufficient` pokrycie pozostaje
nierozstrzygnięte. `coverage_met` dotyczy tylko liczebności. We wszystkich
trybach można użyć tej samej listy, np. `sh "$SCRIPT" probe "$RUN" 200 off "$IDS"`.
Dane syntetyczne służą wyłącznie testom narzędzi.

## 4. Parametry i odbudowa

Każdy krok wymaga decyzji po sprawdzeniu poprzedniego wyniku. Dla każdej
pary należy powtórzyć porównanie `baseline.tsv`.

- Aby zbadać zależność jakości i czasu od szerokości wyszukiwania, dostępne
  są wartości `40, 100, 200, 400, 800, 1000` w `probe` i `probe-reference`.
  W obu wersjach zakres serwera sprawdza się po załadowaniu rozszerzenia.
  Po 40 i 200 można wybrać 100 albo 400. Do 800 i 1000 warto przejść tylko
  przy poprawie jakości i zapasie czasu. Brak poprawy uzasadnia przerwanie serii.
- Na PG17 dostępne jest `sh "$SCRIPT" probe "$RUN" 200 strict_order "$IDS"`.
  Przy nadal pustych wynikach można sprawdzić `relaxed_order`, który
  dopuszcza później znalezione bliższe wiersze kosztem gwarancji kolejności.
  To eksperyment dla decyzji binarnej. Pełny odbiór wymaga `off`.
- Domyślne parametry iteracji to 20 000 krotek i mnożnik 1 dla `work_mem`.
  Składnia `probe "$RUN" 200 strict_order "$IDS" 5000 1` pozwala
  zmieniać jeden parametr na raz. Dozwolone limity to 1000, 5000, 20000,
  40000 i mnożniki 1 lub 2. Zamiast pliku ID można podać `-`.
  Limit krotek jest przybliżony i nie dotyczy pierwszego skanu.
  Należy porównać braki, trafienia, odrzucenia przez filtr, bufory, czas
  i RAM. Z samych planów nie wynika, który limit zatrzymał przeszukiwanie.
- Odbudowa jest opcjonalna. Po zatrzymaniu PG17 polecenie
  `sh "$SCRIPT" probe-rebuild "$RUN" 200 16 64 "$IDS"` odtwarza dump V18
  na **dodatkowej kopii PG17**. Tam po sprawdzeniu migawki zastępuje
  `spring_ai_vector_index` w transakcji z wyłączoną budową równoległą.
  Pierwsze porównanie wymaga dwóch niezależnych budów przy parametrach
  z inwentaryzacji. Obsługiwane pary `m/ef_construction` to 16/64, 16/128
  i 24/128. Po sprawdzeniu powtarzalności można zmienić jeden parametr.
  Należy porównać rozmiary indeksu i `setup.samples`. Ten eksperyment
  dotyczy grafu w schemacie źródłowym. Właściwy odbiór PG17 wymaga V24.

## Odczyt raportów

`queries.log` zawiera efektywne ustawienia po `SET LOCAL` w transakcji
`REPEATABLE READ READ ONLY`. Dokładne minimum, remisy i kwalifikacja pod
filtrem pochodzą z pełnego skanu przy wyłączonych skanach indeksowych.
Wynik diagnostyczny zawiera odległość konkretnego zwróconego wiersza
i skróty ID wiersza i oferty. Brak dodatkowego sortowania po ID.

| `outcome` | Znaczenie |
|---|---|
| `nearest` | Odległość równa minimum, również przy remisie |
| `within_tolerance` | Różnica do `1e-9` włącznie, próg sprawdzony niezależnie |
| `wrong_neighbor` | Zwrócono wiersz poza tolerancją rankingu |
| `missing` | Brak wiersza przy dokładnym trafieniu |
| `empty` | Poprawny brak trafienia |
| `unexpected` | Nadmiarowy lub nieprawidłowy wynik |

Recall@1 to udział `nearest` i `within_tolerance` wśród wejść z dokładnym
trafieniem. Przy zerowym mianowniku wynik to `null`. `incomplete` zlicza
różnice liczby wierszy. `unfiltered` mierzy wpływ zdjęcia progu.

Po skanie referencyjnym następuje runda rozgrzewająca z rozszerzoną projekcją.
Serwer wylicza wynik jakościowy raz na wejście i wariant. Oryginalna projekcja
aplikacji służy do pomiaru czasu przez `EXPLAIN (ANALYZE, BUFFERS, TIMING OFF,
SETTINGS, FORMAT JSON)`. Sprawdzane są użycie HNSW i zgodność liczby
wierszy. Przy planie dokładnym wymaga się skanu sekwencyjnego. Zwykły planer
odzyskuje początkowe ustawienia skanów. Kolejność wariantów i trybów zmienia
się według numeru wejścia i rundy. Stan buforów jest rozgrzany. Wykonania
czasowe nie ujawniają tożsamości wiersza. Aby uniknąć ujawnienia wektorów,
z pierwszego planu zachowuje się wyłącznie typy węzłów, nazwę indeksu,
liczebności, odrzucenia przez filtr, bufory i czasy. Dla kolejnych wykonań
czasy trafiają do agregatów. `total_p95_ms` obejmuje planowanie i wykonanie.

## Ponowny odbiór

Po zakończeniu diagnostyki i potwierdzeniu pokrycia należy wykonać
dwa pełne pomiary na migrowanej kopii i dwa odniesienia na tym samym
archiwum z uzgodnionym `ef_search` PG15 (w pierwszym odbiorze 40).
Każdy pełny pomiar obejmuje trzy rundy czasowe na tryb, wejście i wariant
oraz jeden wynik jakościowy. Limit bloku wynosi 8 minut, limit oczekiwania
na blokadę 2 s. Wymagane są osobne kontrole zasobów między wywołaniami.

```sh
A=$(sh "$SCRIPT" vectors "$RUN" "$IDS")
B=$(sh "$SCRIPT" vectors "$RUN" "$IDS")
sh "$SCRIPT" stop "$RUN"
C=$(sh "$SCRIPT" vectors-reference "$RUN" 40 "$IDS")
D=$(sh "$SCRIPT" vectors-reference "$RUN" 40 "$IDS")
for report in "$A" "$B" "$C" "$D"; do
  test -f "$report/measurement.ok"
  cmp "$A/archive.sha256" "$report/archive.sha256"
  grep -E 'NOTICE:  (settings|summary) ' "$report/queries.log"
  cat "$report/config" "$report/postgres.timing"
done
for report in "$B" "$C" "$D"; do
  awk -f "$DIR/vector-compare.awk" "$A/baseline.tsv" "$report/baseline.tsv"
done
```

`measurement.ok` oznacza zakończony pomiar. Wynik ponownego odbioru
wymaga przeglądu raportów, zasobów i akceptacji właściciela.
