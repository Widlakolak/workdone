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

`location.homeCountry` to jawny kraj wykonywania pracy zdalnej i punkt
odniesienia przy ograniczeniach miejsca zamieszkania, w formacie ISO 3166-1
alpha-2. Wymóg dotyczący kraju kandydata może wykluczyć ofertę także przy
nieznanym trybie. Wiarygodnym dowodem jest `candidateLocation`,
jednoznaczny zapis w ogłoszeniu lub pole `location` w Jobicy i Remotive,
gdzie adapter odwzorowuje w nim pole zasięgu rekrutacji. W pozostałych
źródłach lista krajów w `location` wymaga jawnego kontekstu, np.
`Remote: Poland, Germany` lub wymogu zamieszkania w jednym z wymienionych
krajów. Lokalizacje pracodawcy, biura i klientów
mają osobne znaczenie. Tryb zdalny bez zakresu pozostaje niepewny.

Rozpoznawanie obejmuje kraje, ich listy, `Worldwide`, UE, EOG, Europę
i EMEA. EOG obejmuje UE, Islandię, Liechtenstein i Norwegię. Reguła
Europy dodatkowo obejmuje m.in. Wielką Brytanię, Szwajcarię, Bałkany,
Ukrainę i europejskie mikropaństwa. EMEA korzysta ze stałej listy krajów
Europy, Bliskiego Wschodu i Afryki. Lista wyłączeń wprost podana w zakresie
ma pierwszeństwo. Wynik opisuje zasięg pracy, bez oceny prawa do pracy
lub rezydencji.

`workModes`, `excludedModes`, `emergencyModes`, `countriesAllowed` i
`emergencyCountries` wyznaczają politykę. Dla hybrydy i pracy na miejscu
`cities` może przypisać tryby, limit dni i flagę awaryjną. Przykładowo
`Warsaw` i `Warszawa` są tym samym kluczem miasta. Początkowa obowiązkowa
praca z biura jest osobnym ograniczeniem. Można dopuścić jedno z biur,
gdy oferta przedstawia je jako alternatywne. Lista placówek ATS i
nierozstrzygnięte miejsca obowiązkowej obecności wymagają przeglądu.
Przy deklaracji `Remote or hybrid` oddzielnie oceniam wyraźnie opisany
wariant hybrydowy. Ogólny nagłówek `Remote` nie znosi obowiązkowej
obecności, a konflikt z jawnym `100% remote` wymaga przeglądu.
Limit profilu lub miasta dotyczy każdego tygodnia. Zakres przecinający
limit oraz wizyty miesięczne i sporadyczne bez tygodniowej gwarancji
wymagają przeglądu. Miesięczny wymóg wyklucza ofertę, gdy minimalna
liczba wizyt przekracza tygodniowy limit nawet przy rozłożeniu na sześć
tygodni, przez które może przechodzić miesiąc kalendarzowy. Podróże
służbowe i wymagania strefy czasowej są
sygnalizowane do przeglądu. Relokacja przy `UNWILLING` wyklucza ofertę,
gdy wymóg jest jawny.

Poziom rozpoznaje się z pola dostawcy, tytułu i jawnych deklaracji o
poziomie stanowiska w opisie. Poziom pojedynczej technologii nie potwierdza
poziomu stanowiska. Sprzeczne wskazania wymagają przeglądu. Przy jawnych
alternatywach, np. `Regular or Senior`, oceniam poziomy według reguł
profilu. Można preferować np. juniora i mida, umieścić
seniora na liście warunkowej, a poziomy lead, staff, principal lub
kierownicze jawnie wykluczyć. Do wyniku dołączane są rozpoznane
wymagania doświadczenia, dyplomu i alternatywy doświadczenia oraz
skonfigurowane umiejętności do nauczenia. Same tytuły nie wyznaczają
stażu ani kwalifikacji kandydata.

## Wynagrodzenie i kursy

Parser preferuje pola kwot dostawcy, korzysta z osobnych wariantów
tekstowych dla kilku umów i rozpoznaje także jawnie opisane pola
wynagrodzenia w treści. Zachowuje dolną i górną kwotę, walutę, okres,
podstawę, umowę, VAT, wymiar pracy i źródło osobno dla każdego wariantu.
Okres może być godzinowy, dzienny,
tygodniowy, miesięczny, roczny lub za projekt. Obsługiwane są spacje i
typowe przecinki lub kropki jako separatory. Warianty niepełne pozostają
niepełne. Odwrócone lub sprzeczne zakresy wymagają przeglądu. Kwota netto
przy B2B opisuje wartość faktury, a informacja o VAT wymaga osobnego
dowodu. Jawne `Do negocjacji` i `Wynagrodzenie nieujawnione` są
traktowane jako brak kwoty. Przy wymaganym minimum porównuję znane
kontrakty i podstawy osobno. Zgodna alternatywa może spełnić minimum
mimo braku porównywalności innego wariantu.

Podgląd projektów pokazuje `opportunityType`, dane projektu i pochodzenie
klasyfikacji. Budżet Freelancehunt ma źródło `ADVERTISED_PROJECT_BUDGET`.
Podany przez dostawcę budżet zachowuje walutę oraz nieznany okres,
podstawę rozliczenia i VAT. Jawnie opisany budżet całego projektu ma
okres `FIXED_PROJECT`, a szacowana kwota nie potwierdza minimum.
Jawne zamknięcie lub miniony termin zgłoszeń daje `PROJECT_UNAVAILABLE`.
Flagi Plus i personal dają `PROJECT_ACCESS_RESTRICTED`. Niepełne lub
sprzeczne dane o dostępie mogą dać `PROJECT_ACCESS_UNKNOWN`, z blokadą
automatycznego powiadomienia z marketplace. Termin zgłoszeń porównuję
z przypiętym czasem oceny. W imporcie ręcznym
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
