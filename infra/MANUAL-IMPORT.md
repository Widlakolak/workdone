# Ręczny import ofert

Import przyjmuje ogłoszenia o pracy, zlecenia oraz wiadomości otrzymane
bezpośrednio od rekruterów. Wymaga nagłówka `X-WorkDone-Owner-Token`.
Odpowiedzi zawierające dane importu mają `Cache-Control: no-store`.

## Tryby i pola

| Dane wejściowe | Wynik |
| --- | --- |
| URL i opis zawierający co najmniej 24 litery lub cyfry | Zapis oferty |
| URL, tytuł i co najmniej jedna informacja o lokalizacji, trybie pracy, umowie, poziomie, wynagrodzeniu, technologiach lub projekcie | Zapis oferty z pól strukturalnych |
| Sam URL lub URL z niepełnymi danymi | Trwały szkic do uzupełnienia. Adres służy wyłącznie jako odnośnik, aplikacja go nie pobiera |
| Opis bez URL, zawierający co najmniej 48 liter lub cyfr | Zapis oferty z UUID i pustym polem URL |

Wszystkie pola JSON można pominąć pojedynczo, o ile zebrane pola spełniają
warunek wybranego trybu. Pusty opis lub pozostałe pola swobodnego tekstu
oznaczają brak danych. Brak URL lub daty podaje się przez pominięcie pola
albo `null`. Pola
`workMode` i `seniority` przyjmują również jawne `UNKNOWN`.

| Pole | Format lub limit |
| --- | --- |
| `sourceUrl` | HTTP lub HTTPS, do 2000 bajtów UTF-8. Wymagany poprawny host, bez poświadczeń i znaków sterujących |
| `sourcePlatform`, `title`, `company` | Odpowiednio do 100, 240 i 160 jednostek UTF-16 |
| `description` | Do 24 000 jednostek UTF-16 |
| `employerLocation`, `candidateLocation` | Do 160 jednostek UTF-16 każde. Zakres kandydatów podaje się niezależnie od siedziby |
| `workMode` | `REMOTE`, `HYBRID`, `ONSITE`, `UNKNOWN` |
| `employmentTypes` | Do 4 pozycji. `EMPLOYMENT`, `BUSINESS_TO_BUSINESS`, `CIVIL_CONTRACT`, `FREELANCE` |
| `opportunityType` | `EMPLOYMENT`, `FREELANCE_PROJECT`, `SHORT_TERM_CONTRACT`, `CONSULTING`, `OTHER`, `UNKNOWN` |
| `project.scope` | Zakres prac do 4000 jednostek UTF-16. Może zastąpić opis w warunkach zapisu oferty |
| `project.estimatedHours` | Dodatnia liczba do 10 000, maksymalnie dwa miejsca po przecinku |
| `project.estimatedDurationDays` | Liczba całkowita od 1 do 3650 dni |
| `project.applicationDeadline`, `project.deliveryDeadline` | Osobne daty `YYYY-MM-DD` z zakresu 1900–2100. Termin zgłoszenia i termin wykonania |
| `seniority` | `INTERN`, `TRAINEE`, `JUNIOR`, `MID`, `SENIOR`, `LEAD`, `PRINCIPAL`, `STAFF`, `MANAGER`, `HEAD`, `DIRECTOR`, `UNKNOWN` |
| `salaryText` | Tekst wynagrodzenia do 960 jednostek UTF-16 |
| `salary` | Co najmniej jedna z granic `minimum` lub `maximum`, dodatnia liczba do 100 000 000 z maksymalnie dwoma miejscami po przecinku. Opcjonalne `currency` według ISO 4217, `period` (`HOURLY`, `DAILY`, `WEEKLY`, `MONTHLY`, `ANNUAL`, `FIXED_PROJECT`), `basis` (`GROSS`, `NET`, `INVOICE`), `vat` (`INCLUDED`, `EXCLUDED`), `contract` (jak w `employmentTypes`) |
| `publishedDate` | Data `YYYY-MM-DD` z zakresu 1900–2100. Zapisywana z dokładnością do dnia, bez dopisywania godziny |
| `technologies` | Do 32 niepustych pozycji po maksymalnie 64 jednostki UTF-16 |

JSON ma limit 64 KiB egzekwowany przy odczycie, także przy przesyłaniu
fragmentami. Nieznane i powtórzone klucze, niedozwolone typy oraz dodatkowe
wartości JSON zwracają błąd. Wyniki dopasowania, decyzje i stany kolejki
ustala backend. Odpowiedzi walidacyjne zawierają kod błędu bez treści żądania.

Opis jest normalizowany do tekstu z zachowaniem sekcji, akapitów oraz list.
Zwykłe znaczniki HTML są usuwane, a instrukcje w opisie pozostają danymi.
Nie są pobierane strony, odnośniki, obrazy ani załączniki. Aplikacja nie
loguje pełnego opisu. Jeśli podano technologie, zachowywana jest lista
właściciela. W przeciwnym razie używany jest lokalny ekstraktor, a zapis
oznacza listę jako wywnioskowaną. Pozostałe wartości niewpisane przez
właściciela pozostają nieznane. Podgląd kwalifikowalności może niezależnie
odczytać jawne przesłanki z opisu. Pola strukturalne wynagrodzenia mają
pierwszeństwo przed opisem kwoty.

Typ oferty i rodzaj umowy podaje się niezależnie. Dla projektu bez
publicznego URL wystarczy odpowiednio długi opis lub zakres prac. URL
z samym `opportunityType` pozostaje szkicem. Kwotę projektu przekazuje się w
`salary` z walutą i faktycznym okresem rozliczenia, np. `FIXED_PROJECT`,
`HOURLY` lub `DAILY`. Szacowane godziny dotyczą całego projektu. Podgląd
zachowuje podany okres i godziny, bez przeliczania budżetu projektu na
pensję miesięczną.

## Import i decyzje w Discordzie

Otwórz aktualny panel WorkDone w kanale interakcji skonfigurowanym przez
`DISCORD_INTERACTION_CHANNEL_ID`. Przycisk **Importuj ofertę** otwiera
formularz z URL (do 2000 znaków) i wklejaną treścią (do 4000 znaków).
Obowiązują te same zasady walidacji i deduplikacji co w API. Dłuższy opis
i dodatkowe pola można przekazać przez API. W przypadku szkicu wybierz
**Uzupełnij** i wklej pełniejszą treść. Odpowiedź zawiera identyfikator
szkicu, który pozwala go również otworzyć przez API. Możesz odzyskać
otwarty szkic w Discordzie, wpisując ponownie sam URL.

Import pokazuje prywatny podgląd dopasowania, profilu głównego,
kwalifikowalności i powodów oceny z bieżącej konfiguracji i zatwierdzonego
profilu kandydata. Podgląd korzysta z istniejącej oceny deterministycznej
i nie wymaga zmiany aktywnego trybu dopasowania. Brak zatwierdzonego profilu
pozwala zapisać ofertę i wrócić do oceny później.

**Ręczne do decyzji** otwiera prywatną listę zapisanych ofert ręcznych bez
decyzji. Możesz do niej wrócić w dowolnym momencie, pozostawiając kartę
bez wyboru. Model nie ma terminu odłożenia ani przypomnień.
**Aplikowano** i **Odrzuć** zapisują decyzję tylko dla aktualnej rewizji.
Ponowienie tej samej decyzji jest bezskutkowe, a druga akcja nie nadpisuje
pierwszej. **Do decyzji** w panelu używa dotychczasowej kolejki
rekomendacji dostawców.

Przyciski w kanałach dostaw bota, w tym profilowych z 06B, działają dla
właściciela we wskazanej gildii
po powiązaniu wiadomości, kanału i oferty z potwierdzoną dostawą outboxa.
Starszy przycisk z URL lub UUID używa rewizji zapisanej przy dostawie.
Gdy brak takiego zapisu, w kanale interakcji działa tylko wtedy, gdy oferta
ma jedną rewizję. W pozostałych przypadkach potrzebna jest aktualna karta.

Discord wymaga pierwszej odpowiedzi w ciągu 3 sekund. Otwarcie formularza
odpowiada bezpośrednio, a import, odczyt i decyzja potwierdzają interakcję
od razu i uzupełniają prywatną odpowiedź w oknie 15 minut. Po przerwie
w działaniu aplikacji lub błędzie odpowiedzi można ponownie otworzyć
formularz albo listę. Zatwierdzony zapis pozostaje w PostgreSQL.
[Protokół interakcji Discord](https://docs.discord.com/developers/interactions/receiving-and-responding).

## API właściciela

| Trasa | Wynik |
| --- | --- |
| `POST /api/admin/offers/import` | `201` dla nowej oferty, `202` dla szkicu, `200` dla istniejącej oferty |
| `GET /api/admin/offers/imports?limit=20&after={importId}` | Lista podsumowań w kolejności UUID. Do 50 pozycji, a następna strona zaczyna się po UUID ostatniej pozycji |
| `GET /api/admin/offers/imports/{importId}` | Podsumowanie i treść otwartego szkicu |
| `POST /api/admin/offers/imports/{importId}/complete?expectedDraftVersion=1` | Uzupełnienie albo korekta szkicu. `201` po utworzeniu oferty, `200` po powtórzeniu lub dopasowaniu do istniejącej, `202` jeśli nadal brakuje danych |
| `POST /api/admin/offers/imports/{importId}/cancel` | `200` dla szkicu anulowanego teraz lub wcześniej |
| `POST /api/admin/offers/{offerId}/revisions?expectedRevision={offerRevision}` | `201` dla jawnej rewizji ręcznej oferty, `200` dla tej samej treści |
| `GET /api/admin/eligibility/{offerId}/revisions/{offerRevision}` | Podgląd kwalifikowalności wybranej rewizji |

Przy zapisie wynik podaje m.in. `importId`, stan, `duplicate` oraz
`offerId`, `offerRevision` i wynik obserwacji, gdy istnieje zapisana
oferta. Zwracane są także daty utworzenia i zakończenia importu,
oddzielnie od daty publikacji. Szkic zawiera numer `draftVersion` i listę
brakujących danych. Lista zwraca podsumowania bez treści szkicu. Kody
błędów obejmują `400` dla nieprawidłowego wejścia, `401` dla braku dostępu,
`404` dla braku wpisu, `409` dla konfliktu stanu, tożsamości albo wersji,
`413` dla przekroczonego rozmiaru i `503` dla niedostępności zapisu lub odczytu.

### Przykłady z danymi syntetycznymi

Ustaw `WORKDONE_BASE_URL` na adres instancji dostępnej dla właściciela.
Nagłówek korzysta z sekretu już ustawionego w środowisku klienta.

Import URL i opisu

```sh
curl -fsS "$WORKDONE_BASE_URL/api/admin/offers/import" \
  -H "X-WorkDone-Owner-Token: $WORKDONE_OWNER_TOKEN" \
  -H 'Content-Type: application/json' --data '{
    "sourceUrl": "https://jobs.example.test/listing?role=42#details",
    "sourcePlatform": "Tablica Przykładowa",
    "title": "Programista Java",
    "description": "Rozwój narzędzia do planowania zadań oraz automatyzacja testów integracyjnych."
  }'
```

Szkic oparty na adresie

```sh
curl -fsS "$WORKDONE_BASE_URL/api/admin/offers/import" \
  -H "X-WorkDone-Owner-Token: $WORKDONE_OWNER_TOKEN" \
  -H 'Content-Type: application/json' --data '{"sourceUrl":"https://jobs.example.test/draft"}'
```

Wstaw UUID i bieżący numer z odpowiedzi. Przy uzupełnianiu podaje się pełny
zestaw pól. Pominięty URL pochodzi ze szkicu, a `{}` używa zapisanych pól.
Zapis nadal niepełnych danych zwiększa numer szkicu, jeśli dane się zmieniły.

```sh
curl -fsS "$WORKDONE_BASE_URL/api/admin/offers/imports/$IMPORT_ID/complete?expectedDraftVersion=$DRAFT_VERSION" \
  -H "X-WorkDone-Owner-Token: $WORKDONE_OWNER_TOKEN" \
  -H 'Content-Type: application/json' --data '{
    "title": "Integrator środowiska demonstracyjnego",
    "workMode": "REMOTE",
    "candidateLocation": "Poland",
    "employmentTypes": ["BUSINESS_TO_BUSINESS"]
  }'
```

Zlecenie bez URL

```sh
curl -fsS "$WORKDONE_BASE_URL/api/admin/offers/import" \
  -H "X-WorkDone-Owner-Token: $WORKDONE_OWNER_TOKEN" \
  -H 'Content-Type: application/json' --data '{
    "title": "Integracja raportu",
    "description": "Zlecenie obejmuje przygotowanie skryptu do integracji przykładowego raportu i opis jego uruchomienia.",
    "employmentTypes": ["FREELANCE"],
    "salary": {"minimum": 1500, "currency": "PLN", "period": "FIXED_PROJECT", "basis": "INVOICE", "vat": "EXCLUDED"}
  }'
```

## Zapis, idempotencja i kolejka

Adresy zachowują ścieżkę, port, zapytanie i fragment. Dopasowanie
kanoniczne normalizuje wielkość liter schematu i hosta. Niejednoznaczny
alias zwraca konflikt. Oferta dostawcy zachowuje UUID, treść, decyzje,
historię i ustawienia powiadomień. Import zwraca jej bieżącą rewizję.
Platforma podana przez właściciela jest zapisywana jako informacja
źródłowa. Taka obserwacja ma pochodzenie `MANUAL` i brak identyfikatora
dostawcy. Jeśli istnieje już oferta dostawcy, podane oznaczenie źródła
zostaje w potwierdzeniu importu.

Bez adresu używany jest SHA-256 z pełnego znormalizowanego wejścia,
obejmującego opis i podane pola. Zachowywane są także klucze z wcześniejszych
rewizji. Zbieżność samego tytułu, firmy lub technologii jest niewystarczająca.
Zmiana treści oferty z URL wymaga jawnego zapisu rewizji. Dla oferty
bez URL zmienione wejście przechodzi jako nowa oferta, chyba że korekta
wskazuje UUID i rewizję istniejącej oferty. Korekta zawiera pełny zestaw
danych, a pominięty URL pochodzi ze wskazanej rewizji. URL pozostaje
kanonicznie ten sam. Rewizje ręczne dopisuje się do ofert z bieżącą
rewizją `MANUAL`. Późniejsza obserwacja dostawcy może dopisać własną
rewizję do tego samego UUID. Wcześniejsze rewizje pozostają dostępne.

Można przechowywać do 100 otwartych szkiców, po jednym na kanoniczny URL.
Ukończenie i anulowanie zamykają szkic, zwalniają limit i usuwają jego
roboczą treść. Zapis kompletnej oferty i zamknięcie szkicu są atomowe.
Ponowienie tego samego ukończenia zwraca zapisane identyfikatory.
Szkic nie trafia do kolejki.

Kompletne oferty trafiają do wspólnej kolejki. Zapis nie uruchamia skanu,
dostawców ani analizy AI. Kolejny zwykły cykl przejmuje do 32 zadań
po zatwierdzeniu profilu kandydata. Obowiązują standardowe próby i dzierżawy.
Ręczna oferta ma wyłączoną kwalifikację do powiadomień automatycznych.
Brak wysyłki zachowuje stan `NOT_SENT`. Przy renderowaniu oferty bez
publicznego URL pomijany jest link, a akcje decyzji mogą wskazać UUID.
Podgląd kwalifikowalności używa zapisanej rewizji, odczytuje konfigurację
i pomija wyłączone profile. Porównanie różnych walut wymaga migawki kursów,
której bieżący endpoint nie dostarcza.

## Odbiór produkcyjny

Po ukończeniu MVP pozostają wszystkie dotychczasowe próby na QNAP oraz
ręczne sprawdzenie trybów URL z opisem, uzupełnienia szkicu i importu
wiadomości bez URL. Zakres obejmuje również duplikaty, zachowanie
metadanych, podgląd kwalifikowalności, projekty ze stawką godzinową i ceną
ryczałtową, przetworzenie po zatwierdzeniu profilu,
brak powiadomień, trwałość po restarcie i zużycie zasobów. Plan migracji
PostgreSQL 15.4 do 17 pozostaje w etapie 07 i zakłada weryfikację zachowania
danych w oddzielnym klastrze docelowym.
