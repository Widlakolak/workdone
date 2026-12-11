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

Słownik `pl-en-v2` grupuje pełne frazy po normalizacji Unicode, wielkości
liter, polskich znaków i łączników. Dłuższy alias ma pierwszeństwo. Typowe
pary to Developer i Programista oraz Software Engineer i Inżynier
oprogramowania. Java, JavaScript i wymagania dotyczące konkretnych wersji
Javy pozostają odrębnymi dowodami. Jawna relacja między technologiami lub
rolami ma mniejszą wagę niż równoważny alias.

Rozpoznanie roli korzysta z tytułu, potwierdzającego go zakresu pracy,
jawnych wymagań oraz strukturalnych umiejętności z listingu. Ogólny tytuł
programistyczny wymaga kontekstu backendowego lub pełnego stosu. Zlecenie
freelance może mieć rolę rozpoznaną z tytułu zadania lub zakresu projektu.
Wersja algorytmu zapisanej oceny to `structured-v2`. Wartość
`STRUCTURED_V1` pozostaje identyfikatorem istniejącego trybu konfiguracji.
[Zakres reguł i odbiór 05D.4a](MATCHING-QUALITY.md#odbiór-05d4a)

Ekstrakcja korzysta z nagłówków i jawnych sformułowań. Rozróżnia wymagane
i preferowane umiejętności, alternatywy, staż, poziom, język, dyplom,
równoważne doświadczenie i obowiązki. Sprzeczne, niejednoznaczne lub
nierozpoznane wymagania obowiązkowe są oznaczane do przeglądu. Pozycje w ocenie odnoszą się do
rewizji oferty i indeksów wpisów w zatwierdzonej wersji kandydata.

Ocena używa wyłącznie zaakceptowanych faktów. Staż zawodowy i komercyjny
jest powiązany z udokumentowanymi stanowiskami lub umiejętnościami.
Nakładające się okresy są scalane. Daty z dokładnością do miesiąca lub
roku wyznaczają dolną i górną granicę stażu. Jawny udokumentowany staż
może zwiększyć dolną granicę bez doliczania go do tych samych okresów.
Projekt własny, kurs, edukacja i deklaracja właściciela dają osobne rodzaje
dowodu. Stopień wymaga zakończenia i jawnego oznaczenia, a poziom języka
pochodzi z odrębnego faktu językowego.

## Oceny i rekomendacje

Kwalifikowalność jest oceniana dla każdego pasującego aktywnego profilu
przed oceną dowodów. Twarde wykluczenie daje wynik `EXCLUDED` bez
punktacji. Niezależnie zachowywane są `REVIEW_REQUIRED`,
`EMERGENCY_ONLY` i `ELIGIBLE`.

`M = (35 × kompetencje + 25 × doświadczenie + 20 × rola + 10 × poziom + 10 × kompetencje przenoszalne) / 100`

`P = (50 × M + 20 × lokalizacja + 15 × wynagrodzenie + 10 × priorytet profilu + 5 × świeżość) / 100`

| Składnik | Punkty |
| --- | --- |
| Kompetencje | 100 za udokumentowane zgodne użycie zawodowe, 90 za użycie praktyczne we właściwym kontekście, 70 za deklarację, 60 za kurs lub edukację, 50 za związek pośredni lub brak dowodu, 0 za potwierdzoną niezgodność. Wymaganie ma dwukrotną wagę preferencji. W grupie alternatyw liczy się najsilniejszy wariant. |
| Doświadczenie | 100 po spełnieniu stażu, proporcja udokumentowanych miesięcy przy niedoborze, 50 przy braku porównywalnych danych. Tolerowane braki i przedziały graniczne pozostają widoczne. |
| Rola i poziom | Rola 100 za zgodną, 75 za pokrewną, 50 za przenoszalną lub nieznaną, 0 za udokumentowaną niepowiązaną. Poziom 100 za preferowany, 80 za zaakceptowany, 50 za warunkowy lub nieznany. |
| Kompetencje przenoszalne | 100 za potwierdzone użycie, 75 za wsparcie pośrednie, 50 za brak porównywalnego dowodu. Wykorzystany wpis nie jest ponownie punktowany w tym składniku. |
| Lokalizacja | 100 za potwierdzoną zgodną pracę zdalną, 85 za preferowaną hybrydę, 70 za inną akceptowaną formę, 50 za brak pewności, 25 za tryb awaryjny. |
| Wynagrodzenie | 100 za zakres powyżej celu, 75 za zakres spełniający minimum, 50 za zakres obejmujący minimum, brak kwoty lub brak porównywalności, 0 przy całym zakresie poniżej minimum. |
| Priorytet i świeżość | Profil MAIN/HIGH/MEDIUM/LOW daje 100/85/65/40. Publikacja do 24 h, 3, 7 i 14 dni daje odpowiednio 100/85/60/30. Starsza publikacja daje 10, a nieznana lub przyszła 50. |

Pokrycie to udział znanych dowodów w ocenianych pozycjach. Składniki bez
pozycji są pomijane w mianowniku, a całość jest ważona wagami wzoru M.
Brak pozycji do zbadania daje pokrycie 0%. Pokrycie i nierozstrzygnięte
wymagania obowiązkowe są zapisywane oddzielnie od punktacji.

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
Przed włączeniem zaplanowano trwałą rezerwację według dostawcy,
organizacji i modelu, uwzględnianie tokenów oraz resetów i pełnego
`Retry-After`, rozliczanie po restarcie i wersjonowany cache. Bieżący
eksperyment trzyma stan w procesie i ogranicza cooldown do 15 minut.
Po wyczerpaniu dostępu zaplanowano analizę lokalną bez automatycznego
przejścia na płatny model.
