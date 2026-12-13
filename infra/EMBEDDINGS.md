# Diagnostyka semantyczna

Etap 05B dodaje lokalną diagnostykę podobieństwa w `STRUCTURED_V1`.
Słownik deterministyczny obsługuje znane aliasy PL–EN. Model E5 pozwala
porównywać również parafrazy spoza słownika. Cosinus jest liczbą z zakresu
od −1 do 1 i służy do porównywania reprezentacji. Wymagania obowiązkowe,
punktacja, progi i routing powiadomień są rozstrzygane przez istniejące
reguły oparte na zatwierdzonych dowodach.

## Model i tożsamość

| Pole | Wartość |
| --- | --- |
| Model źródłowy | `intfloat/multilingual-e5-small` (MIT) |
| Konwersja ONNX | `Xenova/multilingual-e5-small` |
| Rewizja | `761b726dd34fb83930e26aab4e9ac3899aa1fa78` |
| Artefakt INT8 | `onnx/model_quantized.onnx`, ok. 118 MB |
| SHA-256 modelu | `f80102d3f2a1229f387d3c81909990d8945513e347b0eab049f7de3c6f98c193` |
| Identyfikator modelu | `multilingual-e5-small-int8-v1` |
| Reprezentacja | `e5-mean-l2-128-v1`, 384 wymiary, normalizacja wejścia `nfc-whitespace-v1` |

[Karta i licencja modelu źródłowego](https://huggingface.co/intfloat/multilingual-e5-small) · [Przypięte źródło konwersji](https://huggingface.co/Xenova/multilingual-e5-small/tree/761b726dd34fb83930e26aab4e9ac3899aa1fa78)

Tokenizator dodaje tokeny specjalne, zachowuje Unicode i ogranicza wejście do
128 tokenów łącznie z angielskim prefiksem. W porównaniu symetrycznym oferta
i kandydat używają `query: `. Protokół obsługuje również osobny cel `PASSAGE`
z prefiksem `passage: `. Worker sprawdza metadane grafu, przekazuje jego
zadeklarowane tensory i uśrednia stany tokenów z maską uwagi. Po normalizacji
L2 zwraca wektor jednostkowy, liczbę tokenów i informację o obcięciu.

Wymagana jest zgodność całej tożsamości, w tym SHA-256 modelu, tokenizatora
i kanonicznego manifestu, wersji reprezentacji oraz celu prefiksu.
Backend odrzuca odpowiedzi o innym kształcie, niepoprawnej normie,
nieskończonych wartościach i `NaN`.

## Przygotowanie artefaktów

```sh
infra/prepare-embedding-model.sh "$PWD/embedding-model"
python3 embedding-worker/artifacts.py verify "$PWD/embedding-model"
```

Skrypt weryfikuje z góry ustalony SHA-256 pliku ONNX. Manifest zapisuje
sumy plików `tokenizer.json` i `config.json` pobranych z tej samej rewizji.
Katalog gotowy do montowania powstaje po weryfikacji wszystkich plików
i atomowym przemianowaniu. W istniejącym katalogu wykonywana jest
weryfikacja offline. Zestaw plików jest zamknięty. Używa się modelu
przygotowanego z zaufanego źródła, a gotowy katalog montuje tylko do odczytu.
Wagi nie są częścią repozytorium i nie są pobierane przy starcie backendu
ani workera.

## Uruchomienie i limity

Worker używa Python 3.11.14 na Debianie Bookworm slim oraz zablokowanych
zależności CPU `onnxruntime==1.23.2`, `tokenizers==0.22.1` i `numpy==2.2.6`.
Usługa nasłuchuje na porcie 8090 w sieci `semantic`, która łączy wyłącznie
backend i worker. Proces startuje jako UID 10001 z systemem plików tylko
do odczytu. Limity to 512 MiB
bez swapu, 0,75 CPU, pojedynczy wątek intra-op i inter-op oraz sekwencyjne
wykonanie bez opcjonalnej areny CPU.

`GET /health/live` sprawdza proces. `GET /health/ready` wymaga udanego
ładowania i próbnej inferencji po walidacji plików. `POST /v1/embeddings`
przyjmuje po jednym tekście do 4 000 znaków, cel prefiksu i identyfikator
modelu. Żądanie i odpowiedź mają limit 32 KiB. Czas na połączenie to jedna
sekunda. Inferencja ma limit 20 sekund i jedno miejsce wykonania.
Przekroczenie limitu natywnej inferencji kończy proces kodem 124. Błąd
wykonania modelu może też pozostawić proces w stanie `FAILED`, który
wymaga ponownego uruchomienia. Backend stosuje pięć minut przerwy po
awarii lub niezgodnej odpowiedzi, również między cyklem a podglądem.

## Reprezentacje, historia i podgląd

Zatwierdzone fakty są grupowane w maksymalnie trzy krótkie reprezentacje
ról zawodowych, kompetencji i projektów z kontekstem edukacyjnym.
Pola organizacji, instytucji, odnośników do repozytorium i identyfikatorów
certyfikatów nie są przekazywane. Tekst oferty obejmuje tytuł, frazy z sekcji
wymagań i obowiązków oraz technologie ze źródła. Treść jest ograniczana,
a fragmenty z wykrytymi danymi kontaktowymi i linkami są pomijane.
Po stronie WorkDone wszystko odbywa się lokalnie i bez dostępu workera do
surowych dokumentów.

Ocena uruchamia porównanie maksymalnie raz dla danej oferty i zestawu
kandydata, po sprawdzeniu zastosowania profili i wykluczeń. Cykl wybiera
kolejność według deterministycznego wyniku priorytetu. Limit to osiem prób
inferencji, z uwzględnieniem prób zakończonych błędem, i 90 sekund na cykl.
Zakończenie oceny uwzględnia rzeczywistą dzierżawę rekordu. Trafienia w
cache oraz wektory kandydata z bieżącego cyklu nie zużywają prób inferencji.
W razie braku sygnału zapisywana jest ocena deterministyczna.

V18 przechowuje dane pochodne w osobnym cache `vector(384)`.
`summary.semantic` partii oceny zawiera status, tożsamość modelu, wersję
kandydata, rewizję oferty i czas porównania. Dla udanego porównania dochodzi
wybrany maksymalny cosinus, stabilne skróty wejść, metadane obcięcia i liczba
porównań. Wektory pozostają wewnętrzne.

Właściciel może wywołać `GET /api/admin/assessments/semantic` oraz
`POST /api/admin/assessments/{offerId}/revisions/{offerRevision}/preview?configurationRevision=N&candidateVersion=N&semantic=true`.
Domyślny podgląd pomija inferencję. Jawny podgląd semantyczny może odczytać
cache, ale nie zapisuje wektorów, ocen ani stanu kolejki. Obie operacje
wymagają uwierzytelnienia właściciela i zwracają `Cache-Control: no-store`.

## Pomiary

```sh
(cd backend && bash ./gradlew --no-daemon semanticHashBenchmark)
docker build --platform linux/amd64 -t workdone-embedding-worker:05b embedding-worker
infra/benchmark-embeddings.sh "$PWD/embedding-model"
```

Benchmark korzysta z [40 przypadków syntetycznych PL–EN](../backend/src/test/resources/matching/semantic-corpus-v1.json)
z pięcioma tekstami na zapytanie. Obie metody dostają te same wejścia
i etykiety. Przy jednakowym cosinusie kolejność wyznacza tekst. Skrypt
mierzy start, pierwszą i 30 kolejnych inferencji, CPU i pamięć kontenera
w granicach 0,75 CPU i 512 MiB, rozmiary obrazu i artefaktów, tokeny,
obcięcia, awarie oraz trafienia w pamięci samego benchmarku. Trwałość cache
jest sprawdzana osobną próbą PostgreSQL.

| Metoda | Recall@1 | Recall@3 | MRR | Trafność par |
| --- | ---: | ---: | ---: | ---: |
| `local-v1` | 20,0% | 52,5% | 0,43875 | 54,6875% |

W baseline mediana cosinusa wyniosła 0 zarówno dla tekstów istotnych, jak
i niepowiązanych. Ich p95 wyniosło odpowiednio 0,1690 i 0. Wynik opiera się
na małym korpusie syntetycznym. Próba pobrania przypiętych plików E5 w
środowisku deweloperskim zakończyła się HTTP 403. Pomiar jakości E5,
pamięci oraz latencji realnego modelu pozostaje do wykonania.

## Weryfikacja implementacji

Przeszły zadania Gradle `test bootJar postgresFixtures semanticHashBenchmark`,
siedem testów workera na Pythonie 3.11, walidacja Compose, test selektora CI
i test skryptów wydania. Próby PostgreSQL 15.4 z pgvector 0.5.1 użyły
binarnych plików z obrazu testowego. W osobnym klastrze odtworzono kopię
syntetycznej bazy V11 i zmigrowano ją do V18 z zachowaniem wektorów 1024D,
cache i oceny historycznej. Sprawdzono równoległy zapis, limit cache,
zgodność cosinusa, odczyt po restarcie, atomowe kończenie ocen i podgląd
właściciela. Pełny smoke test Compose zakończył się przy tworzeniu
kontenerów z powodu braku miejsca w magazynie Dockera.

## Odbiór sprzętowy i aktywacja

Uruchomienie na Celeron J1800 wymaga pomiaru na docelowym sprzęcie.
Sprawdza się dostępne instrukcje CPU, start obrazu, wykonanie modelu,
zużycie pamięci i CPU, trwałość cache po restarcie i działanie backendu
przy zatrzymanym lub uszkodzonym workerze. Kryteria to limit 512 MiB,
brak OOM, p95 do 10 sekund, cykl do 90 sekund, Recall@3 co najmniej 80%
i MRR wyższy od `local-v1`. Odbiór obejmuje także zatwierdzone fakty, realne
oferty, brak ujawnień na zewnątrz i dotychczasowe zasady kwalifikacji.
Zgodność z QNAP TS-451 pozostaje niezweryfikowana.

Po odbiorze i decyzji właściciela należy ustawić w prywatnym pliku
środowiskowym `WORKDONE_SEMANTIC_ENABLED=true`, podać katalog przygotowanego
modelu i wskazać przetestowany obraz. Nakładkę należy dołączyć do
używanych już plików Compose. Przykład dla instalacji bez nakładki proxy:

```sh
docker compose --env-file "$WORKDONE_ENV_FILE" \
  -f infra/docker-compose.yml -f infra/docker-compose.semantic.yml \
  --profile semantic up -d
```

Gotowość po włączeniu widać w diagnostyce właściciela. Powrót do oceny
deterministycznej następuje po ustawieniu `WORKDONE_SEMANTIC_ENABLED=false`
i odtworzeniu kontenera backendu. Worker można wtedy zatrzymać.

## 05B.1 - External semantic providers and comparative benchmark

To plan niezależnego etapu. Nie warunkuje rozpoczęcia 06A. W 05C.4
nie podłączam adapterów, nie przeliczam bazy ofert i nie zmieniam modeli.

### Stan po audycie

W historii Git widać wprowadzenie integracji Cohere w `65982d2`, zmiany
konfiguracji i testów w `4c700d1` oraz reorganizację w `2fda20e`.
W `5295fef` zniknęła konfiguracja klientów zewnętrznych w `AiConfig`.
`CohereEmbeddingAdapter` nadal wymaga beana `Cohere`. Używa
`SEARCH_DOCUMENT`, domyślnie `embed-multilingual-v3.0`, porcji do 96 tekstów
i ogranicznika w procesie. Nie zapewnia rozróżnienia zapytania od dokumentu
ani trwałego budżetu. Nie przywracam go przez samo dodanie klucza.

W Spring AI automatyczne modele chat i embedding są wyłączone.
`OfferEmbeddingService` i profil korzystają z `LocalHashEmbeddingModel`
o 1024 wymiarach. Konfiguracja pgvector wskazuje 1024 wymiary, HNSW
i odległość kosinusową. W `FallbackEmbeddingModel` pozostały opcjonalne
zależności historyczne. Oddzielny cache V18 przechowuje 384-wymiarowe
wektory lokalnego `multilingual-e5-small` INT8. Zachowuję wszystkie
historyczne wektory i ich dotychczasowe znaczenie.

### Kolejność porównania

1. Ustalam bazę lokalną dla haszowania i E5. Jako pierwszego zewnętrznego
   kandydata sprawdzę Cloudflare Workers AI z `@cf/baai/bge-m3`.
2. Rozdzielę próby tekstowe `gemini-embedding-001` i `gemini-embedding-2`.
   Dla każdego modelu sprawdzę dozwolony wymiar, sposób oznaczenia celu
   i normalizację. Nie mieszam przestrzeni obu generacji.
3. Cohere Embed ocenię wyłącznie w zakresie dozwolonym dla Trial.
   Cohere Rerank może później uporządkować krótką listę z tego samego
   wyszukiwania. Osobno zmierzę przyrost jakości i koszt tej operacji.
4. Hugging Face pozostaje źródłem lokalnych artefaktów. Dla Mistral
   i OpenAI wymagam osobnego potwierdzenia kosztów. Dla każdego wariantu
   zewnętrznego obowiązuje [audyt dostępu](AI-PROVIDERS.md).

### Kontrakt i pomiar

- Przestrzeń identyfikuję przez dostawcę, model, rewizję, wymiar, wersję
  przygotowania wejścia, pooling, normalizację i metrykę. Zapisuję cel
  `query` lub `document` i stosuję tylko pary zgodne z kontraktem modelu.
  Każda przestrzeń ma osobny indeks. Zgodny wymiar nie wystarcza do
  porównania. Wektor bez pewnej tożsamości pozostawiam w historii.
- Klucz osobnego cache embeddingów zawiera pełną tożsamość, cel, zakres
  danych i skrót zminimalizowanej treści. Po deduplikacji rezerwuję generację
  raz. Zapis i wyszukiwanie wykorzystają gotowy wektor. Nie wywołam
  dodatkowo `VectorStore.add(Document)` ani wyszukiwania tekstowego,
  które mogłyby ponownie uruchomić embedding.
- Stosuję [atomowy budżet batcha](PERSISTENCE.md#przyszłe-jednostki-budżetu).
  Waliduję kolejność i liczbę wyników, wymiar, normę i skończoność liczb.
  Nie zastępuję brakujących wektorów wynikiem z innego modelu.
- Pierwsze porównanie wykonam na zamrożonym, wersjonowanym korpusie
  syntetycznym z etykietami trafności. Osobno ocenię PL-PL, EN-EN, PL-EN
  i EN-PL, parafrazy i trudne negatywy. Na zewnątrz może trafić wyłącznie
  zatwierdzony minimalny opis umiejętności i publiczny fragment oferty.
  Wykluczam CV, kontakty, identyfikatory, historię decyzji i pełny profil.
- Dla tych samych zapytań i kandydatów podam Recall@5 i Recall@10
  (udział trafnych dokumentów odzyskanych w pierwszych K) oraz MRR
  (średnią odwrotność pozycji pierwszego trafienia, zero przy braku trafienia).
  Oddzielę zapytania bez trafnych dokumentów. Zmierzę p50 i p95 latencji
  dla zimnego i ciepłego cache, błędy, CPU, RAM, miejsce w bazie, liczbę
  żądań, wejść, tokenów i Neurons. Zapiszę SHA, wersję korpusu, komendy,
  konfigurację i ograniczenia według [protokołu ewaluacji](MATCHING-QUALITY.md).
  Wynik benchmarku nie uruchamia automatycznej zmiany modelu ani reindeksacji.
