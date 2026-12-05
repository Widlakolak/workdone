# Kwalifikacja ofert w Stage 04B

`GET /api/admin/eligibility/{offerId}/revisions/{offerRevision}` wymaga
nagłówka `X-WorkDone-Owner-Token`. Identyfikator oferty to UUID, a numer
rewizji pochodzi z `offer_content_revision`. Opcjonalny
`configurationRevision` wskazuje także zapisaną, jeszcze nieaktywną
konfigurację. Bez parametru używana jest aktywna rewizja. Odpowiedź
zawiera wyłącznie włączone profile przypięte do tej konfiguracji.

Podgląd używa zapisanej treści i metadanych oferty. Zachowuje stan
kolejki, ocen, decyzji, powiadomień i obu aktywnych wskaźników.
Brak pasujących włączonych profili zwraca pustą listę. Ocena strukturalna
nie jest harmonogramowana, a progi i routing legacy pozostają aktywne.
Podgląd nie pobiera CV ani kwalifikacji kandydata. Ocena kwalifikacji
i punktacja należą do następnego etapu.

## Wynik

W profilu obowiązuje kolejność `EXCLUDED`, `EMERGENCY_ONLY`,
`REVIEW_REQUIRED`, `ELIGIBLE`. Flagi `reviewRequired` i
`emergencyRestricted` zachowują współistniejące ograniczenia. Wynik
jest oddzielny dla każdego profilu. `matchingAllowed` blokuje
potwierdzone wykluczenie. `instantAllowed` wymaga wyniku `ELIGIBLE`
oraz dopuszczonego routingu natychmiastowego. Są to dane podglądu.

| Wymiar | Przykładowe kody |
| --- | --- |
| Tryb pracy i profil | `MODE_EXCLUDED`, `MODE_CONFLICT`, `MODE_EMERGENCY`, `TITLE_EXCLUDED` |
| Geografia | `HOME_COUNTRY_UNKNOWN`, `SCOPE_ALLOWED`, `SCOPE_EXCLUDED`, `SCOPE_UNKNOWN`, `SCOPE_CONFLICT` |
| Biuro i relokacja | `OFFICE_LOCATION_UNKNOWN`, `OFFICE_DAYS_EXCEEDED`, `OFFICE_DAYS_CROSS_LIMIT`, `OFFICE_PERIOD_INCOMPARABLE`, `RELOCATION_EXCLUDED`, `TIME_ZONE_REVIEW` |
| Seniority i kontrakt | `SENIORITY_PREFERRED`, `SENIORITY_CONDITIONAL`, `SENIORITY_CONFLICT`, `CONTRACT_EXCLUDED` |
| Wynagrodzenie | `SALARY_MISSING`, `SALARY_INVALID`, `SALARY_BELOW_MINIMUM`, `SALARY_RANGE_CROSSES_MINIMUM`, `SALARY_INCOMPARABLE`, `SALARY_RATE_STALE` |

Polityka `ACCEPT` może jawnie dopuścić brak informacji. `EMERGENCY_ONLY`
zachowuje ograniczenie awaryjne. Ustawienie `EXCLUDE` dla brakującej
informacji wstrzymuje automatyczną kwalifikację z wynikiem
`REVIEW_REQUIRED`. Twarde wykluczenie wymaga potwierdzonej przesłanki.
Brak wynagrodzenia i nieznany poziom są domyślnie neutralne.

## Geografia, tryb pracy i seniority

`location.homeCountry` to jawny kraj wykonywania pracy zdalnej w
formacie ISO 3166-1 alpha-2. Zasięg kandydata odczytuje się z metadanych
dostawcy lub jednoznacznego zapisu w opisie. Lokalizacja pracodawcy
jest osobnym polem. Rozpoznawanie obejmuje kraje, ich alternatywy,
`Worldwide`, UE, EOG i Europę. EOG obejmuje UE, Islandię,
Liechtenstein i Norwegię. Reguła Europy dodatkowo obejmuje m.in.
Wielką Brytanię, Szwajcarię, Bałkany, Ukrainę i europejskie mikropaństwa.
Stosowana lista kodów jest stała. Lista wyłączeń wprost podana w zakresie
ma pierwszeństwo. Wynik opisuje zasięg pracy, bez oceny prawa do pracy
lub rezydencji.

`workModes`, `excludedModes`, `emergencyModes`, `countriesAllowed` i
`emergencyCountries` wyznaczają politykę. Dla hybrydy i pracy na miejscu
`cities` może przypisać tryby, limit dni i flagę awaryjną. Przykładowo
`Warsaw` i `Warszawa` są tym samym kluczem miasta. Początkowa obowiązkowa
praca z biura jest osobnym ograniczeniem. Uwzględnia się jednoznaczne
wzmianki o obecności, a zakres przecinający limit tygodniowy wymaga
przeglądu. Wizyt miesięcznych i sporadycznych nie przelicza się na
tydzień. Ograniczenia godzin lub strefy czasowej są sygnalizowane do
przeglądu. Relokacja przy `UNWILLING` wyklucza ofertę, gdy wymóg jest jawny.

Poziom rozpoznaje się z pola dostawcy i tytułu. Sprzeczne wskazania
wymagają przeglądu. Można preferować np. juniora i mida, umieścić
seniora na liście warunkowej, a poziomy lead, staff, principal lub
kierownicze jawnie wykluczyć. Do wyniku dołączane są rozpoznane
wymagania doświadczenia, dyplomu i alternatywy doświadczenia oraz
skonfigurowane umiejętności do nauczenia. Same tytuły nie wyznaczają
stażu ani kwalifikacji kandydata.

## Wynagrodzenie i kursy

Parser preferuje pola kwot dostawcy, korzysta z osobnych wariantów
tekstowych dla kilku umów i rozpoznaje także jawnie opisane pola
wynagrodzenia w treści. Zachowuje dolną i górną kwotę, walutę, okres,
podstawę, umowę, VAT i źródło. Okres może być godzinowy, dzienny,
tygodniowy, miesięczny, roczny lub za projekt. Obsługiwane są spacje i
typowe przecinki lub kropki jako separatory. Warianty niepełne pozostają
niepełne. Odwrócone lub sprzeczne zakresy wymagają przeglądu.

Podgląd projektów pokazuje `opportunityType`, dane projektu i pochodzenie
klasyfikacji. Budżet Freelancehunt ma źródło `ADVERTISED_PROJECT_BUDGET`.
Podany przez dostawcę budżet zachowuje walutę oraz nieznany okres,
podstawę rozliczenia i VAT. Jawne zamknięcie daje `PROJECT_UNAVAILABLE`,
flaga Plus daje `PROJECT_ACCESS_RESTRICTED`, a niepełne lub sprzeczne
dane o dostępie mogą dać `PROJECT_ACCESS_UNKNOWN`. W imporcie ręcznym
można podać okres wynagrodzenia, szacowane godziny całego projektu oraz
oddzielne terminy realizacji i zgłoszenia.

Podgląd ofert pracodawcy udostępnia `employerPosting` z wymiarem pracy,
deklaracjami dotyczącymi miejsca pracy i składnikami wynagrodzenia.
Do porównań trafiają pensja podstawowa i stawki godzinowe. Premie,
udziały i składniki nieznanego typu pozostają informacją źródłową.
Sprzeczne deklaracje pracy zdalnej zwracają `MODE_CONFLICT`,
a jawne wycofanie oferty zwraca `LISTING_UNAVAILABLE`.

`remuneration.rules` zawiera obiekty z `minimum` lub `target`,
opcjonalnym `vat`, `emergencyBelowMinimum`, `unknown`, `monthlyHours`,
`monthlyDays` i `proratePartTime`. Każde minimum lub cel używa
dotychczasowego obiektu Money. Reguła jest identyfikowana przez
`contract`, `basis` i `period`. Przykład syntetyczny:

```json
{
  "rules": [
    {"minimum":{"amount":4000,"currency":"EUR","period":"MONTHLY","basis":"GROSS","contract":"EMPLOYMENT"}},
    {"minimum":{"amount":60,"currency":"EUR","period":"HOURLY","basis":"INVOICE","contract":"FREELANCE"},
     "vat":"EXCLUDED"}
  ]
}
```

Porównania używają `BigDecimal`. Miesięczny odpowiednik kwoty rocznej
dzieli ją przez 12. Przeliczenie godzin lub dni na miesiąc wymaga
jawnych `monthlyHours` lub `monthlyDays`. Wymiar niepełny może
proporcjonalnie zmniejszyć próg miesięczny przy rozpoznanej części
etatu i `proratePartTime=true`. Nieznany lub niezgodny kontrakt,
podstawa i VAT faktury blokują porównanie. Budżet projektu porównuje
się z budżetem projektu. Przekroczenie progu przez samą górną granicę
nie wystarcza do akceptacji. Kod poniżej minimum może zgodnie z regułą
dać tryb awaryjny.

Migawka kursowa jest niezmienna, datowana i opisana źródłem.
Ewaluator przyjmuje ją jako wejście wraz z dniem odniesienia i limitem
wieku. Używa jednej migawki do wszystkich przeliczeń. Data ostatniej
publikacji może pochodzić sprzed weekendu, w granicach limitu wieku.
Podgląd HTTP nie ma źródła kursów. Różne waluty bez migawki zwracają
`SALARY_RATE_UNAVAILABLE`. Próba odczytu [dokumentacji NBP](https://api.nbp.pl/)
została zablokowana przez proxy. Testy używają syntetycznych kursów.

## Zgodność konfiguracji i odbiór

Historyczna para `minimum` i `target` pozostaje poprawna. Dwie
konfiguracje korzystające wyłącznie z par legacy dziedziczą sekcję
tak jak wcześniej. Przy nowych regułach profil nadpisuje klucze
odpowiadające swoim regułom, a pozostałe reguły dziedziczy. `rules: []`
czyści odziedziczone reguły. Jawna lokalna para legacy nadal obowiązuje.
Nowe pola `homeCountry` i `excludedModes` dziedziczą się przy braku
wartości. Pozostałe historyczne pola lokalizacji zachowują dotychczasowe
dziedziczenie bloku. Dawne rewizje pozostają w formacie JSONB v1.

Odbiór po ukończeniu MVP obejmuje kopię i migrację z produkcyjnego V11,
ponowny skan ośmiu dokumentów parserem v2 oraz jawny przegląd i aktywację
profilu. Obejmuje także [próby dostawców](PROVIDERS.md#odroczony-odbiór-produkcyjny),
w tym Jooble, rzeczywiste oferty z niejednoznaczną geografią i płacą,
konfigurację preferencji właściciela, kolejkę, routing i pomiar zasobów QNAP.
