# Pokrycie i ranking ofert

## Weryfikacja etapu 05D.1

Sprawdziłem `dc57201fde623c091eca97728a510e8d795a9850`, czyli bieżące
`main` po scaleniu etapu 05B. Gradle zgłasza brak zadania
`offlineMatchingEvaluation`. W osiągalnej historii i dostępnych referencjach
repozytorium nie znalazłem implementacji 05D.1, jej 22 etykietowanych ofert ani
`backend/build/reports/matching-quality-v1.json`. Do porównania potrzebuję
oryginalnego zadania, danych wejściowych i etykiet. Poniżej zachowuję
przekazane wyniki jako punkt odniesienia do odtworzenia.

| Pomiar | Przekazany wynik 05D.1 | Wynik na `dc57201` |
| --- | --- | --- |
| Oferty i potwierdzona trafność | 22 oferty, 11 trafnych | Brak korpusu 05D.1 |
| Trafne oferty poza raportem K=5 | 8 z 11, w tym 2 w planowaniu, 1 bez profilu, 1 w routingu i 4 przez limit | Brak śladów poszczególnych ofert |
| Pierwsze pięć pozycji | 3 trafne i 2 do przeglądu, precyzja pozycji rozstrzygniętych 3/3 | Brak raportu |
| `REVIEW_REQUIRED`, `NO_APPLICABLE_PROFILE` | Odpowiednio 6/20 i 1/20 zaplanowanych | Brak raportu |
| Błędne twarde wykluczenia | 0/15 według raportu | Brak etykiet i definicji jego mianownika |
| Wspólny podzbiór ofert zatrudnienia | 15 ofert, 5 trafnych, strukturalne pominęło 2/5, legacy pominęło 5/5 i zwróciło pusty raport | Brak podzbioru 05D.1 |
| Testy backendu | 343 zaliczone | 338 zaliczonych, 0 pominiętych |
| `local-v1` | Recall@1 20%, Recall@3 52,5% | Odtworzone na 40 zapytaniach, MRR 0,43875 |

Z przekazanych liczebności wynika Recall@5 równy 3/11 i udział
potwierdzonych trafnych równy 3/5. Jeżeli obie pozycje do przeglądu mają
nierozstrzygnięte etykiety, przedział precyzji wynosi od 3/5 do 5/5.
Precyzja pustego raportu legacy jest niezdefiniowana, bo mianownik wynosi 0.

Weryfikacja lokalna wykonała `test semanticHashBenchmark` w Gradle 9.4.1
z JDK 21, opcjami `--no-daemon --offline --rerun-tasks` i lokalnym cache.
Ponowny `semanticHashBenchmark` wygenerował identyczny JSON. Podsumowanie
można odtworzyć bez workera poleceniami z katalogu repozytorium.

```sh
(cd backend && bash ./gradlew --no-daemon test semanticHashBenchmark)
python3 embedding-worker/benchmark.py \
  --corpus backend/src/test/resources/matching/semantic-corpus-v1.json \
  --baseline backend/build/reports/semantic-hash-v1.json
```

## Granice obecnego potoku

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
może pasować przez rolę lub skonfigurowane kryterium. Do ustalenia przyczyn
dwóch pominięć w planowaniu i jednego braku profilu potrzebne są dokładne
teksty, etykiety, konfiguracja oraz reguła odpowiedzi symulowanego dostawcy.

### Raport, zapis i późniejsza wysyłka

Cztery pozycje przypisane w przekazanym raporcie do K=5 wymagają sprawdzenia
według identyfikatora, oceny i kolejności. W obecnym kodzie SQL pobiera do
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

### Oferty do przeglądu

Ocena może otrzymać `REVIEW_REQUIRED` przez wątpliwość w kwalifikowalności
lub nierozstrzygnięte wymaganie obowiązkowe. W raporcie warto odczytać
`findings` kwalifikowalności, ustalenia `qualification` i `restrictions`.
Pozwalają odróżnić np. nieznany zasięg geograficzny, nieporównywalną stawkę,
brak zatwierdzonego dowodu i niejednoznaczne wymaganie. Nieznana stawka
zależy od polityki profilu. Samo pokrycie poniżej 70% ogranicza `INSTANT`.
`REVIEW_REQUIRED` może trafić do `DIGEST`, jeśli pasmo i polityka na to
zezwalają. Ustalenie przyczyn dla zgłoszonych 6 ofert wymaga raportu 05D.1.

## Porównanie po odzyskaniu korpusu

Zachowam dotychczasowe etykiety i zapiszę pierwszy etap, na którym każda
potwierdzona trafna oferta wypadła z potoku. Ślad powinien odróżniać
planowanie, zwrot w symulacji, normalizację i zapis, dobór profilu,
wykluczenie, brak punktowanej oceny, routing i limit raportu. Przy wielu
profilach jedna trafna oferta jest liczona raz. Diagnostyka użyje bieżących
wyników etapów i pokaże rozważone profile, dowody, M, P, ustalenia oraz ścieżki.

| Przekazany powód główny | Co sprawdzę dla każdej oferty |
| --- | --- |
| Planowanie (2) | Skuteczny profil, rynek, zapytanie dostawcy i regułę odpowiedzi symulacji. |
| Brak profilu (1) | Typ oferty, rozpoznane role, kryteria i ustawienia wszystkich aktywnych profili. |
| Routing (1) | Główną ocenę, pasmo, pokrycie, dowody obowiązkowe oraz blokady źródła i ścieżki. |
| Limit raportu (4) | Pozycję przed obcięciem, stan zapisu i uprawnienie do późniejszego podsumowania lub odczytu. |

- Pokrycie planem to oferty objęte symulowanym planem / wszystkie z korpusu,
  również oddzielnie dla trafnych. Recall pobrania to zwrócone trafne /
  wszystkie trafne, z dodatkowym wynikiem warunkowym dla objętych planem.
- Pokrycie profili to oferty z profilem / oferty przekazane do oceny.
  Pokrycie oceny punktowanej to oferty z punktacją / oferty z profilem
  dopuszczone do punktacji. Twarde błędy trzeba liczyć wśród niezależnie
  rozstrzygniętych przypadków kwalifikowalności, oddzielnie dla błędnego
  wykluczenia i przepuszczenia oferty mimo twardej przesłanki.
- Recall routingu to trafne dopuszczone do prezentacji / wszystkie trafne.
  Recall@K to trafne w pierwszych K / wszystkie trafne. Dodatkowo udział
  trafnych pokazanych wśród trafnych dopuszczonych izoluje efekt limitu.
- Precyzja pozycji rozstrzygniętych to potwierdzone trafne / rozstrzygnięte
  zwrócone. Udział potwierdzonych trafnych to trafne / wszystkie zwrócone.
  Udział nierozstrzygniętych i górna granica `(trafne + nierozstrzygnięte) /
  wszystkie zwrócone` pokazują niepewność. Pusty mianownik daje `null`.
  Stan `REVIEW_REQUIRED` i etykieta nierozstrzygniętej trafności są osobne.
  Dla `REVIEW_REQUIRED` trzeba liczyć oferty z takim wynikiem głównej
  oceny, a dla `NO_APPLICABLE_PROFILE` oferty z takim statusem partii.
  Mianownikiem obu udziałów są oferty przekazane do silnika.

Na tej samej kolejności można zmierzyć K=3, 5, 10 i cały kwalifikujący się
zbiór. Przy tej samej liczbie miejsc warto porównać wspólny ranking z
minimalną widocznością kategorii i wydzieleniem ofert do przeglądu.
Niezależne limity kategorii trzeba porównać także pod kątem łącznej liczby
pozycji. Kategorie wynikają z etykiet korpusu, typu oferty i skutecznego
profilu. Zachowam pola i definicje raportu bazowego dla porównania, a zmianę
niezgodną dla jego odbiorców oznaczę nową wersją schematu. Brak danych nie
uzasadnia zmian wag, progów ani zasad wysyłki.

## Osobne dane i pomiary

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

Po odzyskaniu porównywalnej bazy kolejnym etapem jest kalibracja na 30–50
zanonimizowanych rzeczywistych ofertach jako próbce startowej. Zapiszę
źródło i warunki wyszukiwania, a w treści zachowam dane potrzebne do oceny
roli, trybu, lokalizacji, wymagań i stawek bez danych kontaktowych, nazw
firm i identyfikatorów. Oznaczę trafne, nietrafne i nierozstrzygnięte oferty
dla preferowanego zatrudnienia, alternatyw i zleceń, z uzasadnieniem twardych
ograniczeń i braków. Przypadki użyte do kalibracji wydzielę od zbioru
sprawdzającego. Zamiast dokumentów kandydata użyję bezpiecznego zestawu
zatwierdzonych faktów potrzebnych do oceny.
