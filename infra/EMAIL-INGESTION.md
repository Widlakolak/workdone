# Alerty e-mail (09B)

Pierwszy etap obejmuje lokalny parser polskiego szablonu Indeed Job
Alert. Drugi dodaje ograniczony klient odczytu Gmail i ręczną próbę diagnostyczną. Parser nie jest beanem Spring i nie uruchamia żadnego pobierania ani
zapisu. Zwraca niepełne dane do przeglądu, nie JobOfferRecord.

- Wejście: adres nadawcy (donotreply@jobalert.indeed.com) i zdekodowana treść
  części HTML MIME. Sprawdzenie adresu nie jest uwierzytelnieniem nadawcy;
  przyszły adapter odpowiada za zaufanie do wiadomości.
- Rozpoznawany układ: h2 z linkiem strong-text-link do pl.indeed.com/rc/clk/dl
  lub /viewjob z pojedynczym 16-znakowym kluczem jk. Następny wiersz tabeli
  z dwoma akapitami dostarcza deklarowaną firmę i lokalizację. Inny układ
  pozostawia pola puste.
- Adres wyjściowy: https://pl.indeed.com/viewjob?jk=<klucz>. Brak połączeń
  sieciowych, rozwiązywania przekierowań, tokenów i parametrów śledzących.
  Powtórzenie tej samej karty nie powiela wyniku; sprzeczne karty o tym
  samym kluczu są pomijane.
- Limit 256 Ki jednostek UTF-16 i 100 pasujących odnośników na wiadomość.
  Nieczytelny lub nieobsługiwany szablon nie jest dowodem braku ofert.
- Nie rozpoznajemy jeszcze Indeed Match z nieprzejrzystymi linkami CTS.
  Nie uznajemy lokalizacji za zakres uprawnień, filtrów za wynagrodzenie
  ani czasu otrzymania e-maila za datę publikacji.

Testy wykorzystują syntetyczne HTML i identyfikatory, bez prywatnej poczty.

## C05A - Jooble Gmail (v1)

Źródło jest opcjonalne. Po decyzji o uruchomieniu dodaj `jooble` do
`WORKDONE_GMAIL_SOURCES`, zachowując pozostałe wpisy. Filtr Gmail powinien
nadawać etykietę `WorkDone/Oferty` alertom od `subscribe@pl.jooble.org`.
Obowiązuje konfiguracja 09B.22. Piąte źródło zwiększa limit cyklu z 36
do 45 żądań. Klucz i przełącznik Jooble API są niezależne.

Tylko Jooble używa `newer_than:7d`. Przy każdym FULL klient sprawdza
`internalDate` względem ostatnich 168 godzin. Pomija brak lub błędną datę
i daty przyszłe. Kursor z sufiksem `.jooble_gmail` pozwala wznowić pracę
w bieżącym oknie. Bez backfillu starsze alerty wypadają z okna.

Parser czyta statyczny HTML. Zapisuje tylko adresy
`https://pl.jooble.org/away/{jobId}` bez parametrów i fragmentu.
Pomija AMP i `/redir/jdp`. Nie archiwizuj wiadomości ani surowych linków.

### Odbiór po włączeniu

1. Porównaj liczbę różnych ID z linków /away/ w aktualnym alercie z wynikami
   importu dla `jooble_gmail`. Sprawdź tytuły, polskie znaki, firmę i lokalizację.
   Selektory sprawdzono na danych syntetycznych. Brakujące pola pozostają puste.
2. Sprawdź stan `UNVERIFIED_INCOMPLETE`, brak parametrów w URL i osobny kursor.
   Powtórzenie importu tej samej wiadomości nie powinno dodać leadów.
3. W 09B przekaż leady do weryfikacji źródła docelowego. Przy deduplikacji
   między portalami wykorzystaj potwierdzony kanoniczny URL. Tytuł i firma
   mogą wskazać kandydatów do sprawdzenia. Zgodność ID z API pozostaje
   niepotwierdzona. C05A nie śledzi przekierowań, nie pobiera opisów i nie ocenia ofert.

## Parser LinkedIn (09B.12)

`LinkedInJobAlertParser` przyjmuje zdekodowany HTML od
`jobs-noreply@linkedin.com` i `jobalerts-noreply@linkedin.com`.
Odczytuje tytuły z kart `job-card`, `featured-saved-job-job-card` i
`other-saved-jobs-job-card-*`. Akapit w formacie „Firma · Lokalizacja”
dostarcza metadanych. Brakujące wartości pozostają nieznane.
Parser v3 przyjmuje linki HTTPS do dokładnego hosta `www.linkedin.com` ze
ścieżką `/jobs/view/{id}` lub `/comm/jobs/view/{id}`, z końcowym ukośnikiem
lub bez niego. Zachowuje numeryczne ID i dla obu ścieżek buduje ten sam adres
`https://www.linkedin.com/jobs/view/{id}`. Stosuje
takie same limity oraz zasady obsługi powtórzeń i konfliktów jak parser Indeed.
Odczytuje tytuł zarówno z dotychczasowego linku `text-color-brand`, jak i z
linku `font-bold text-md leading-regular text-system-blue-50` wewnątrz
rozpoznanej karty. Pozostałe linki do tego samego ID nie zastępują tytułu.
Parser działa lokalnie na przekazanej treści HTML, bez śledzenia przekierowań.

## Parser No Fluff Jobs (09B.16)

`NoFluffJobsAlertParser` przetwarza lokalnie zdekodowany HTML od
`notifications@nofluffjobs.com`. Karta to link zawierający
`h1.posting-content__title`. Dwa sąsiednie wiersze `div` ze `span`,
bezpośrednio po `div.salary-tech-container`, dostarczają firmy i lokalizacji.
Brakujące lub niejednoznaczne wartości pozostają nieznane. Wynagrodzenie
wyznacza pozycję metadanych w karcie i nie trafia do leada.

Parser w wersji 2 przyjmuje bezpośredni adres `https://nofluffjobs.com/pl/job/{slug}`
oraz link HTTPS `mail-link.nofluffjobs.com/click/{segment1}/{segment2}/{segment3}`.
W drugim formacie lokalnie dekoduje `segment2` z URL-safe Base64 do UTF-8.
W obu formatach sprawdza dokładny host `nofluffjobs.com` i ścieżkę
`/pl/job/{slug}`. Zwraca `https://nofluffjobs.com/pl/job/{slug}` bez parametrów
i fragmentu.
W przestrzeni `nofluffjobs` slug jest kluczem ścieżki zgodnym z `OfferIdentity`.
Zmiana sluga zmienia klucz, więc parser nie zakłada trwałego ID portalu.

Obowiązują limity 256 Ki jednostek UTF-16 na HTML, 100 kart na wiadomość,
8192 znaków na link trackingowy, 2000 bajtów UTF-8 na adres docelowy w obu
formatach i 255 znaków na slug.
Powtórzenia tej samej karty są scalane, a sprzeczne karty o tym samym
slugu są pomijane. Testy używają wyłącznie syntetycznych kart i linków.
Parser działa lokalnie na przekazanym HTML, bez żądań HTTP, przekierowań
i pobierania opisów ofert. Nowe leady mają stan `UNVERIFIED_INCOMPLETE`.
Ręczny import Gmail korzysta z niego od 09B.17.

## Parser Just Join IT (09B.18)

`JustJoinItAlertParser` przetwarza lokalnie zdekodowany HTML od
`no-reply@justjoin.it` i `jobs@hello.justjoin.it`. Karta to link zawierający
`p.offer-title`. Firma i lokalizacja pochodzą odpowiednio z `p.company-name`
i `p.company-city`. Brakujące lub niejednoznaczne metadane pozostają nieznane.
Deklarowane dopasowanie, wynagrodzenie i czas do wygaśnięcia są pomijane.

Parser akceptuje bezpośredni adres HTTPS o dokładnym hoście `justjoin.it`
i ścieżce `/job-offer/{slug}`. Zwraca `https://justjoin.it/job-offer/{slug}`
bez parametrów i fragmentu. Slug jest kluczem ścieżki w przestrzeni
`justjoinit`. Identyczne leady są scalane, a wszystkie karty o sprzecznych
danych dla tego samego sluga są pomijane.

Obowiązują limity 256 Ki jednostek UTF-16 na HTML, 100 kart na wiadomość,
2000 bajtów UTF-8 na adres, 255 znaków na slug, 240 jednostek UTF-16 na
tytuł i 160 na każde pole metadanych. Testy używają syntetycznych kart obu
typów. Parser działa lokalnie na przekazanym HTML. Ręczny import Gmail
korzysta z niego od 09B.19.

## Prywatna próba Gmail (09B.6/09B.7)

Właściciel aplikacji potwierdził lokalnie odczyt etykiety, odświeżenie OAuth i
rozpoznanie 5 rzeczywistych alertów Indeed (8 wystąpień ofert, 8 z firmą i
lokalizacją). Nie jest to pomiar kompletności względem treści wszystkich
wiadomości. Nie przechowujemy próbek ani identyfikatorów prywatnej poczty.

Do prywatnego użytku wykorzystujemy klienta Google OAuth Personal Mode ze
scope `gmail.readonly`. Plik `token-personal.json` z lokalnej jednorazowej
autoryzacji musi pozostać poza checkoutem, logami i repozytorium. Personal
Mode nie ma siedmiodniowego limitu tokenów testowych External; token nadal
może zostać unieważniony. Etykieta nie jest ograniczeniem uprawnień Google.

Ręczna próba na Windows, w katalogu `backend`:

```powershell
$env:WORKDONE_GMAIL_TOKEN_FILE = "$env:USERPROFILE\WorkDone-secrets\token-personal.json"
.\gradlew.bat test --tests "*GmailReadOnlyClientTest" --tests "*IndeedJobAlertParserTest"
.\gradlew.bat gmailIndeedProbe
Remove-Item Env:WORKDONE_GMAIL_TOKEN_FILE
```

Próba nie startuje backendu ani bazy. Klient wymienia refresh token na access
token w pamięci, ignoruje adres token_uri i stary access token w pliku.
Używa istniejącego transportu WorkDone bez przekierowań i automatycznych
ponowień. Odczytuje ograniczoną stronę (maks. 5 wiadomości) wyłącznie z
etykiety `WorkDone/Oferty` i z filtrem nadawcy Indeed Job Alert, ponownie
sprawdza etykietę i From, przetwarza jedną część HTML MIME bez nazwanych
załączników. Nie wywołuje API załączników (odpowiedź Gmail FULL może jednak
zawierać dane części MIME osadzone w odpowiedzi), nie śledzi linków, nie
wysyła poczty, nie zmienia statusu wiadomości, nie korzysta z AI i nie
zapisuje treści. Raport zawiera tylko zagregowane liczniki; nie deduplikuje
ofert między wiadomościami i nie jest rekomendacją. Nie należy włączać
logowania HTTP/wire; próba wyłącza standardowe loggery.

Nadawca From i etykieta nie uwierzytelniają wiadomości. Użycie awaryjne,
błędy OAuth, niepełny/nieobsługiwany szablon i autentyczność źródła należy
rozwiązać przed aktywacją. Warunki Indeed ograniczają automatyczny dostęp
do serwisu; ta próba nie nawiązuje do niego połączeń. Nie zakładamy zgody
na masowy import, dalsze wykorzystanie lub przekazanie danych Gmail do AI.

## Trwała deduplikacja (09B.9)

`JdbcEmailAlertStore` sprawdza zakończone przetwarzanie po stałym logicznym
aliasie skrzynki, SHA-256 ID wiadomości Gmail i wersji wybranego parsera.
ID Gmail identyfikuje wiadomość w obrębie skrzynki. Wszystkie źródła używają
tego samego klucza V25, a wersja Indeed pozostaje równa 1.
Podniesienie wersji otwiera ponowną próbę dla tego samego ID. Wcześniejszy
wynik pozostaje dostępny pod dotychczasową wersją, a klucze leadów są wspólne
dla skrzynek i wersji. Alias skrzynki jest niezależny od adresu e-mail i OAuth.

Po udanym pobraniu i sprawdzeniu skrzynki `parseCompleted` dopuszcza zapis
`PARSED`, `NO_LEADS` albo `UNSUPPORTED_MIME`. `NO_LEADS` obejmuje także
nierozpoznany układ HTML. Odrzucona wiadomość i błąd pobrania nie dają wyniku
do zapisu. Rejestr w bazie
zawiera czas i liczniki, bez treści wiadomości, surowych ID Gmail i sekretów.

V25 zapisuje nowe leady ze stanem `UNVERIFIED_INCOMPLETE`. Zapis leadów i
wyniku wiadomości zatwierdza się w jednej transakcji pod blokadą tożsamości
ofert. Poza liczbą nowych leadów rejestr obejmuje powtórzenia, dopasowania
do istniejących ofert oraz konflikty. Sprzeczne obserwacje nie nadpisują
wcześniejszych, a pełne oferty zachowują swoje rewizje. Sonda
`PostgresEmailAlertProbe` korzysta z syntetycznych danych w `postgresFixtures`.

## Leady Gmail na Discordzie

Włącz `WORKDONE_GMAIL_LEADS_ENABLED=true` w konfiguracji Gmail dopiero po
sprawdzeniu importu. Wymaga działającego importu, dispatchera i globalnego
INSTANT. Co 5 minut backend sprawdza do 500 najnowszych leadów bez rezerwacji
z wybranej skrzynki i aktywnych źródeł. Uwzględnia wiadomości bez konfliktów
odebrane w ostatnich 48 godzinach według `internalDate` Gmail. Nie odtwarza
tej daty z czasu importu. Data publikacji ogłoszenia pozostaje nieznana.

Dobór korzysta z tych samych efektywnych profili i wykluczeń tytułu co
`gmailLeadPreview`. Pomija profile z wyłączonymi powiadomieniami lub
bez dozwolonej trasy PENDING. Jedna wiadomość wymienia pasujące profile.
Backend wybiera naprzemiennie leady MAIN i pozostałe, zaczynając od MAIN.
W każdej grupie pierwszeństwo mają najnowsze wiadomości. Wystarczy jeden
pasujący profil MAIN, żeby lead trafił do tej grupy.
Limit wynosi 10 rezerwacji na ostatnie 24 godziny. Wspólny outbox wysyła
je trasą PENDING na globalny kanał INSTANT, bez przycisków decyzji.

Klucz w `gmail_notification` to namespace i zewnętrzne ID. Retry korzysta
z zapisanej treści. Przed wysyłką backend sprawdza ponownie wiek, konfigurację,
źródło i tożsamość pełnej oferty. Potwierdzona pełna oferta blokuje lead.
Anulowanie nie zwalnia klucza. Zmiana flagi nie odtwarza anulowanych wpisów.
Ręczne przekazanie pełnej treści NFJ działa niezależnie.

## C11B - statystyki importu Gmail (V30)

Przed importem i po nim wykonaj na tej samej bazie

```sql
SELECT * FROM gmail_import_stats ORDER BY provider_namespace, parser_version, outcome, no_leads_format;
```

Porównaj przyrost messages z sumą processed w raportach dla tego samego
namespace i wersji parsera ze wszystkich skrzynek. Uwzględnij też wpisy
Gmail interrupted. Wiadomości zatwierdzone przed błędem pozostają w bazie.
Ponowne odczyty zwiększają alreadyProcessed, bez nowego zapisu.
Porównuj osobno PARSED, UNSUPPORTED_MIME, NO_LEADS oraz liczniki leadów
i konfliktów. Jedna obserwacja może mieć kilka przyczyn konfliktu.
NULL w namespace oznacza brak przypisania. Dla nowych NO_LEADS nazwa
formatu oznacza rozpoznaną strukturę HTML. UNKNOWN oznacza brak potwierdzenia.
Nie wyprowadzamy przyczyny z samego wyniku parsera.

- idsChecked liczy sprawdzenia ID, skipped obejmuje już zapisane i odłożone
  przy wznowieniu. rejected i fetchErrors są osobno.
- pendingOnPage liczy potwierdzone pozycje czekające na pobranie po limicie.
  unseenEstimate to szacunek liczby dalszych wyników z resultSizeEstimate
  pierwszej strony po odjęciu odczytanych pozycji. Mogą już być w bazie.
  Po wznowieniu od dalszej strony szacunek może być niedostępny.
  backlog jest nieznany (null) do pełnego skanu bez błędów i odrzuceń.
- passMs mierzy przebieg. fullScanMs obejmuje też czas między wznowieniami.
  Kursor v3 zachowuje czas startu. Dla v2 bez czasu startu, błędu pobrania,
  odrzucenia lub przerwania nie podajemy czasu zakończonego skanu.
- apiAttempts obejmuje etykiety, listy i wiadomości. refreshAttempts liczy
  próby OAuth osobno. responses429 obejmuje oba rodzaje żądań.
  scanLimitReached i bodyLimitReached wskazują wykorzystanie limitu
  dwóch stron i pięciu pobrań, również na ostatniej stronie.

### Rollback C11B

Przed wdrożeniem zatrzymaj procesy zapisujące i poczekaj na zwolnienie
blokad kursora. Zapisz digest obrazu z PR #99. Zrób kopię bazy V29
i osobną kopię plików kursora z tego samego momentu. Sprawdź odtworzenie
kopii na izolowanej instancji. Przechowuj kursory poza repozytorium i logami,
bo zawierają tokeny stron.

1. Przed cofnięciem zatrzymaj backend i import ręczny. Zabezpiecz aktualną
   bazę V30 i kursory osobno. Zachowaj bazę V30 do odzyskania zapisów
   z okresu działania C11B.
2. Jeśli V30 już weszła, odtwórz kopię V29 w osobnej bazie. Sprawdź historię
   Flyway i start obrazu z PR #99 na tej kopii przed przełączeniem.
   Zapisy po wykonaniu kopii V29, także spoza Gmaila, nie znajdą się
   w odtworzonej bazie. Ustal sposób ich zachowania przed przełączeniem.
   Jeśli trzeba zachować bieżącą bazę, przygotuj poprawkę zgodną z V30.
   Nie usuwaj wpisu V30 z historii Flyway ani kolumn na działającej bazie.
3. Dla każdej skrzynki i źródła odłóż pliki v3 poza katalog używany przez
   starszy backend. Poprzedni backend czyta v2 i nie obsługuje v3.
   Przywróć pasujące pliki v2 z kopii V29 albo uruchom skan od początku
   bez plików kursora. Sprawdź plik Indeed i sufiksy pozostałych źródeł,
   także .jooble_gmail. Nie zmieniaj ręcznie nagłówka v3.
4. Po uruchomieniu sprawdź wersję Flyway, odczyt kursora i pierwszy raport
   importu. Skan od początku pominie wiadomości zapisane w używanej bazie.
   Gmail może ponownie dostarczyć wiadomości zapisane dopiero po kopii V29,
   w granicach aktualnej etykiety, filtrów i limitów importu.

Jeśli V30 nie została zastosowana, użyj aktualnej bazy V29. Kursor nadal
musi być zgodny z cofanym backendem. W razie braku pasującej kopii zacznij
skan od początku.

## C11A - metadane i obserwacje leadów (V29)

Po sprawdzeniu tożsamości oferty import porównuje parę
`provider_namespace` i `external_id` oraz `canonical_url`. Kolizja ID lub URL
wyklucza zmianę leada i zapis obserwacji. Sam tytuł nie służy do dopasowania.
Jeżeli istnieje tylko pełna oferta, import nie tworzy leada.

Przy zgodnej tożsamości każda nowa wiadomość uzupełnia osobno puste pola
firmy i lokalizacji. Tytuł i znane wartości pozostają bez zmian.
`email_alert_message` i raport importera rozróżniają kolizję tożsamości,
zmianę tytułu, sprzeczność firmy i sprzeczność lokalizacji. Kilka różnic
w jednym leadzie zwiększa `conflict_count` tylko raz. Nadal obowiązuje
`lead_count = inserted_count + duplicate_count + existing_offer_count + conflict_count`.
Sprzeczne karty tego samego ID w jednej wiadomości parser odrzuca jako
grupę. Dotyczy to również Jooble. Każda taka grupa zwiększa tylko
`internal_conflict_count`. Gdy nie zostały inne karty, wynik to `NO_LEADS`.

`email_alert_observation` łączy klucz leada z kluczem wiadomości
(`mailbox_key`, `message_id_sha256`, `parser_version`). Czasem obserwacji
jest `processed_at` wiadomości. Zgodna tożsamość wystarcza do obserwacji
także przy różnicy metadanych. Pierwsza obserwacja ustawia
`first_observed_at`, a `last_observed_at` może tylko wzrosnąć. Ponowienie
tego samego klucza zwraca zapisany wynik bez zmiany dat. V29 nie odtwarza
historycznych powiązań ani dat. Zera w nowych licznikach starszych
wiadomości oznaczają brak zarejestrowanej przyczyny.

Daty opisują moment przetworzenia alertu. Nie zmieniają daty publikacji,
nie potwierdzają dostępności oferty ani kompletności opisu.

## Ręczny import Gmail na Windows (09B.13, 09B.15, 09B.17, 09B.19)

`gmailIndeedImport`, `gmailLinkedInImport`, `gmailNoFluffJobsImport` i
`gmailJustJoinItImport` zapisują wyniki przez
`JdbcEmailAlertStore.complete()`. Wybór źródła ustala listę dozwolonych
nadawców, parser i jego wersję oraz `provider_namespace` leadów
(`indeed`, `linkedin`, `nofluffjobs` lub `justjoinit`). Wszystkie cztery polecenia korzystają z tej samej etykiety
`WorkDone/Oferty`, obsługi MIME, zakresu Gmail i transportu. Nadawca jest
sprawdzany ponownie po pobraniu wiadomości. `gmailIndeedProbe` pozostaje
sondą odczytu Indeed.

Uruchom osobny kontener PostgreSQL 17 z pgvector. Import łączy się wyłącznie
z bazą `workdone_gmail_import` pod `127.0.0.1` i stosuje istniejące migracje
do V33 na pustej bazie. Lokalną bazę w wersji V25-V32 aktualizuje do V33.
Przed importem sprawdza historię migracji.
Hasło `fixture` w przykładzie dotyczy lokalnej bazy z portem na loopback.

```powershell
docker run --name workdone-gmail-import-db -d -p 127.0.0.1:55439:5432 -e POSTGRES_PASSWORD=fixture -e POSTGRES_DB=workdone_gmail_import pgvector/pgvector@sha256:feb68f4f15446397d8cac7f4fe48fe4586de83160d1fc48b46283312d1a33966
docker exec workdone-gmail-import-db pg_isready -h 127.0.0.1 -U postgres -d workdone_gmail_import
```

W katalogu `backend`, po potwierdzeniu gotowości bazy:

```powershell
$env:WORKDONE_GMAIL_TOKEN_FILE = "$env:USERPROFILE\WorkDone-secrets\token-personal.json"
$env:WORKDONE_GMAIL_MAILBOX_KEY = 'indeed-local'
$env:WORKDONE_GMAIL_IMPORT_CURSOR_FILE = "$env:USERPROFILE\WorkDone-secrets\indeed-local.cursor"
$env:WORKDONE_GMAIL_DB_PORT = '55439'
$env:WORKDONE_GMAIL_DB_USER = 'postgres'
$env:WORKDONE_GMAIL_DB_PASSWORD = 'fixture'
.\gradlew.bat -q gmailIndeedImport
.\gradlew.bat -q gmailLinkedInImport
.\gradlew.bat -q gmailNoFluffJobsImport
.\gradlew.bat -q gmailJustJoinItImport
```

Używaj dotychczasowego aliasu i ścieżki kursora dla tej samej pary skrzynki
i bazy. Indeed wznawia pracę z istniejącego pliku wskazanego przez
`WORKDONE_GMAIL_IMPORT_CURSOR_FILE`. LinkedIn dopisuje `.linkedin`, No Fluff Jobs
`.nofluffjobs`, a Just Join IT `.justjoinit`. W przykładzie są to pliki
`indeed-local.cursor.linkedin`, `indeed-local.cursor.nofluffjobs` i
`indeed-local.cursor.justjoinit`. Każde źródło ma własny plik blokady.
Katalog plików musi już istnieć. Trzymaj
pliki kursora i plik OAuth poza repozytorium i logami.

Jedno wywołanie pobiera do 2 stron po maksymalnie 25 ID (`maxResults=25`),
czyli łącznie do 50 ID. Przed pobraniem treści sprawdza trwały rejestr V25.
Wspólny dla obu stron limit 5 prób Gmail FULL obejmuje błędy pobrania i
wiadomości odrzucone po pobraniu. `scanLimitReached=1` lub
`bodyLimitReached=1` oznacza, że kolejne ręczne wywołanie wznowi skanowanie
z prywatnego kursora.

Przy wznowieniu częściowej strony import ponownie pobiera listę ID.
Pomija wyniki zapisane w V25 oraz pozycje, których pobranie się nie udało
albo które odrzucono na tej stronie. Kursor przechowuje ich skróty SHA-256
do czasu przejścia dalej, dzięki czemu kolejne próby pobrania mogą objąć
pozostałe wiadomości. W następnym skanie te pozycje znów można przetworzyć.
Po dojściu do końca kursor znika.

Przy aktualizacji parsera LinkedIn z 1 lub 2 na 3 oraz No Fluff Jobs z 1 na 2
import pod dotychczasową blokadą sprawdza poprawność pliku danego źródła
(`.linkedin` lub `.nofluffjobs`) dla tego samego aliasu. Zaczyna od pierwszej
strony, bez tokenu strony i bez odroczonych ID z poprzedniej wersji. Wpisy
wcześniejszych wersji pozostają w V25. Nowa wersja ponownie przetwarza dostępne
wiadomości, w tym zapisane jako `NO_LEADS`. Istniejąca deduplikacja leadów
obowiązuje między wersjami, a zatwierdzone wpisy nowej wersji pozwalają pominąć
pobranie treści przy kolejnym przebiegu. Limity stron i prób FULL obowiązują
także podczas ponownego skanowania.

Po udanym przebiegu import atomowo zapisuje kursor z wersją parsera 3 dla
LinkedIn lub 2 dla No Fluff Jobs, albo usuwa plik po dojściu do końca skanu.
Przerwany przebieg przejścia zachowuje dotychczasowy kursor i już zatwierdzone
wpisy w bazie. Obcy lub uszkodzony kursor powoduje błąd odczytu. Kursory innych
źródeł są obsługiwane niezależnie.

Rejestr V25 używa klucza z aliasu, skrótu wiadomości i wersji parsera.
LinkedIn od v2 zapisuje skrót `SHA-256("linkedin:" + gmailId)`, aby przy tym
samym ID i aliasie wpis nie współdzielił klucza z No Fluff Jobs v2.
Historyczne skróty LinkedIn v1 i skróty pozostałych źródeł pozostają
w formacie `SHA-256(gmailId)`.

Przy pierwszym odczycie kursora zapisanego dla stron po 5 ID import
zaczyna od najnowszych wiadomości i pomija wyniki zapisane w V25.
Kolejny zapis używa formatu kursora dla stron po 25 ID. Każde źródło
przechodzi tę zmianę przy własnym uruchomieniu. Aby zacząć od najnowszych
wiadomości wcześniej, np. w celu ponowienia
błędu pobrania, usuń kursor wybranego źródła przy zatrzymanym imporcie.

Jeżeli pierwsze listowanie z zapisanym tokenem zwróci HTTP 400 wskazujące
na odrzucenie `pageToken`, importer pod blokadą atomowo zapisze pozycję
początkową tylko dla tego źródła. Kod `SAVED_PAGE_TOKEN_REJECTED` kończy
przebieg źródła. Następny cykl lub wywołanie ręczne rozpocznie skan od
najnowszych ID z pominięciem zatwierdzonych wiadomości V25. Rozpoznajemy
`error.errors[].location=pageToken` lub komunikat o nieważnym albo wygasłym
tokenie w odpowiedzi JSON do 8 KiB. Niejednoznaczne HTTP 400 i odrzucenie
nowego tokenu drugiej strony pozostawiają poprzedni kursor.

```powershell
# Indeed
Remove-Item -LiteralPath $env:WORKDONE_GMAIL_IMPORT_CURSOR_FILE -ErrorAction SilentlyContinue
# LinkedIn
Remove-Item -LiteralPath "$env:WORKDONE_GMAIL_IMPORT_CURSOR_FILE.linkedin" -ErrorAction SilentlyContinue
# No Fluff Jobs
Remove-Item -LiteralPath "$env:WORKDONE_GMAIL_IMPORT_CURSOR_FILE.nofluffjobs" -ErrorAction SilentlyContinue
# Just Join IT
Remove-Item -LiteralPath "$env:WORKDONE_GMAIL_IMPORT_CURSOR_FILE.justjoinit" -ErrorAction SilentlyContinue
```

Raport zawiera zagregowane liczniki. `fetchErrors` i `rejected` dotyczą
pozycji bez wpisu końcowego, dostępnych do ponowienia przy kolejnym skanie.
`parsed`, `noLeads` i `unsupportedMime` liczą nowo zatwierdzone wyniki.
Błąd otwarcia skrzynki, odczytu listy, zapisu do bazy albo obsługi kursora
kończy polecenie kodem 1 i licznikiem błędów. Wcześniej zatwierdzone wiadomości pozostają
w bazie. Leady zostają w stanie `UNVERIFIED_INCOMPLETE`.

Przy `gmailErrors=1` odczytaj ze standardowego wyjścia błędów pole
`gmailErrorCode` oraz opcjonalne `gmailHttpStatus` i `gmailResponseIssue`.

- `INVALID_TOKEN_FILE`, `UNEXPECTED_TOKEN_SCOPE`, `REFRESH_*` i kody
  walidacji odpowiedzi OAuth, takie jak `INVALID_REFRESH_RESPONSE`,
  wskazują etap odczytu poświadczeń lub odświeżenia tokena.
- `LABEL_NOT_FOUND`, `AMBIGUOUS_LABEL` i `INVALID_LABEL_ID` wskazują problem
  z etykietą. `INVALID_PAGE_TOKEN` i `REPEATED_PAGE_TOKEN` wskazują problem
  z paginacją. Błąd odczytu lokalnego kursora nadal daje `cursorErrors=1`.
- `REFRESH_HTTP_4XX` z `gmailHttpStatus=400` oznacza odmowę na etapie
  odświeżania tokena, a `LIST_RATE_LIMITED` z `gmailHttpStatus=429` oznacza
  limit żądań przy odczycie listy. `LABELS_INVALID_RESPONSE` i
  `LIST_INVALID_RESPONSE` wskazują etap, na którym odpowiedź nie przeszła
  walidacji. `INVALID_LABELS` i `INVALID_LIST` oznaczają niepoprawną strukturę
  danych etykiet lub listy.
- `gmailResponseIssue=EMPTY_BODY` oznacza HTTP 204 albo odpowiedź JSON bez treści.
  `INVALID_JSON` oznacza, że treści nie udało się odczytać jako JSON, a
  `INVALID_JSON_SHAPE` oznacza niepoprawny typ wartości na najwyższym poziomie.
- [Kontrakt `messages.list`](https://developers.google.com/workspace/gmail/api/reference/rest/v1/users.messages/list)
  opisuje udaną odpowiedź jako obiekt JSON z identyfikatorami wiadomości i opcjonalnym
  `nextPageToken`. Odczyt listy z HTTP 204 kończy polecenie błędem przed zapisem kursora.

Do zgłoszenia diagnostycznego wystarczą liczniki, kod przyczyny oraz zgłoszony
status HTTP i opis problemu z odpowiedzią. Raport używa wyłącznie liczników,
stałych kodów i numerycznego statusu HTTP.

Pierwsza próba importu Indeed objęła 15 wiadomości i 41 wystąpień ofert.
Zapisano 19 leadów i rozpoznano 22 duplikaty. Liczba błędów i konfliktów wyniosła 0.

Test wszystkich czterech źródeł z atrapą Gmaila tworzy i usuwa własną bazę na tym samym lokalnym
serwerze z testowym użytkownikiem `postgres` i hasłem `fixture`. Z katalogu
`backend` uruchom `.\gradlew.bat gmailIndeedPostgresTest`. Test nie odczytuje
prywatnego pliku OAuth. Dla samego `GmailAlertImportPostgresTest` port można zmienić przez `WORKDONE_GMAIL_TEST_PORT` (domyślnie 55439). Po zakończeniu pracy można zatrzymać kontener poleceniem
`docker stop workdone-gmail-import-db` i wznowić go poleceniem
`docker start workdone-gmail-import-db`.

## Lokalny przegląd leadów (09B.20)

Wyniki odbioru rzeczywistych alertów w izolowanej bazie:

| Źródło | Wiadomości | Leady |
| --- | ---: | ---: |
| Indeed | 30 | 29 |
| LinkedIn | 10 | 51 |
| No Fluff Jobs | 9 | 45 |
| Just Join IT | 12 | 37 |
| **Łącznie** | **61** | **162** |

W katalogu `backend` użyj tych samych trzech zmiennych `WORKDONE_GMAIL_DB_*`
co przy imporcie. Podgląd łączy się z `workdone_gmail_import` pod `127.0.0.1`
i wykonuje kwerendy w transakcji tylko do odczytu.

```powershell
.\gradlew.bat -q gmailLeadPreview
.\gradlew.bat -q gmailLeadPreview --args='--source linkedin --title "Java Developer" --location Warsaw --limit 20'
.\gradlew.bat -q gmailLeadPreview --args='--help'
```

Wszystkie podane filtry obowiązują jednocześnie. `--source` przyjmuje
dokładny identyfikator źródła, a `--external-id` dokładny identyfikator
oferty w źródle. `--title`, `--company`, `--location` i `--url`
wyszukują dosłowny fragment bez rozróżniania wielkości liter. Zapisany
kanoniczny URL i stan leadu są widoczne w lokalnym raporcie JSON.

Strona zawiera domyślnie 25 leadów w stanie `UNVERIFIED_INCOMPLETE`.
`--limit` dopuszcza od 1 do 100. Kolejność wyznaczają źródło i identyfikator
oferty. Wartość `nextOffset` przekaż jako `--offset` przy tych samych
filtrach. Przeglądaj podczas przerwy w imporcie, aby kolejne strony
obejmowały ten sam zbiór leadów.

- `PRELIMINARY_INTEREST` oznacza dodatni sygnał roli lub kryterium w tytule
  dla przynajmniej jednego włączonego profilu.
- `OTHER` oznacza rozpoznaną inną rolę lub wyłączenie widoczne w tytule.
  Lead pozostaje dostępny do ręcznego przeglądu.
- `NEEDS_INFORMATION` obejmuje m.in. niejednoznaczne tytuły i brak
  włączonych profili w wybranej konfiguracji.

Bez pliku podgląd używa rewizji przypiętych do aktywnej konfiguracji
w tej bazie (`configurationSource: DATABASE`).
Jeśli baza zawiera tylko wyniki importu, wszystkie leady trafią do
`NEEDS_INFORMATION`. Tytuł może dać wstępny sygnał zainteresowania, a
opis, wymagania, wynagrodzenie i warunki współpracy pozostają do sprawdzenia.
Podgląd działa bez OAuth, migracji, oceny punktowej, AI i powiadomień.

### Prywatne profile podglądu

Zapisz poniższy JSON w UTF-8 poza repozytorium, np. jako
`$HOME\workdone-profiles.json`. Każdy klucz w `profiles` to `SearchProfile.Key`,
a wartość to `SearchProfile.Settings`. Możesz zostawić tylko wybrane wpisy.
Priorytet jest wymagany przez model, ale nie wpływa na grupowanie ani
kolejność. Dla wyłączonego `OTHER_INCOME` wartość `LOW` jest techniczna.

```json
{
  "profiles": {
    "JAVA_BACKEND": {"schemaVersion":1,"displayName":"JAVA_BACKEND","enabled":true,"priority":"HIGH","roles":["JAVA_BACKEND"]},
    "INTEGRATION_AUTOMATION": {"schemaVersion":1,"displayName":"INTEGRATION_AUTOMATION","enabled":true,"priority":"HIGH","roles":["INTEGRATION_AUTOMATION"]},
    "TECHNICAL_SUPPORT": {"schemaVersion":1,"displayName":"TECHNICAL_SUPPORT","enabled":true,"priority":"HIGH","roles":["TECHNICAL_SUPPORT"]},
    "FREELANCE_DEVELOPER": {"schemaVersion":1,"displayName":"FREELANCE_DEVELOPER","enabled":true,"priority":"HIGH","roles":["FREELANCE_DEVELOPER"]},
    "FULL_STACK": {"schemaVersion":1,"displayName":"FULL_STACK","enabled":true,"priority":"MEDIUM","roles":["FULL_STACK"]},
    "QA_TESTING": {"schemaVersion":1,"displayName":"QA_TESTING","enabled":true,"priority":"MEDIUM","roles":["QA_TESTING"]},
    "DATA_ANALYST": {"schemaVersion":1,"displayName":"DATA_ANALYST","enabled":true,"priority":"MEDIUM","roles":["DATA_ANALYST"]},
    "AI_TRAINING_EVALUATION": {"schemaVersion":1,"displayName":"AI_TRAINING_EVALUATION","enabled":true,"priority":"LOW","roles":["AI_TRAINING_EVALUATION"]},
    "OTHER_INCOME": {"schemaVersion":1,"displayName":"OTHER_INCOME","enabled":false,"priority":"LOW","roles":["OTHER_INCOME"]}
  }
}
```

```powershell
.\gradlew.bat -q gmailLeadPreview --args="--profiles-file `"$HOME\workdone-profiles.json`" --limit 20"
```

W trybie `configurationSource: FILE` raport ma `configurationRevision: null`.
Podgląd czyta z bazy tylko leady. Używa wyłącznie włączonych profili z pliku,
bez dziedziczenia globalnych ustawień bazy i bez zapisywania konfiguracji.
Opcjonalne `preferences` i `criteria` podlegają walidacji modelu `Preferences`.
Przykład nie dodaje kryteriów kwalifikacji. Jeśli wszystkie profile są
wyłączone, każdy lead trafia do `NEEDS_INFORMATION`. Pusta mapa, błędny
JSON lub niedostępny plik przerywają podgląd bez przejścia na ustawienia bazy.

Test podglądu tworzy osobną bazę z danymi syntetycznymi. Uruchom go przy
gotowym lokalnym kontenerze testowym (port `55439` lub `GMAIL_PREVIEW_TEST_PORT`).

```powershell
.\gradlew.bat gmailIndeedPostgresTest --tests '*GmailLeadPreviewPostgresTest'
```

## Odbiór rzeczywistych leadów (09B.21)

Zakończono przegląd 162/162 leadów z 61 wiadomości dla 8 aktywnych
prywatnych profili. Indeed dostarczył 29 leadów, LinkedIn 51, No Fluff Jobs
45, a Just Join IT 37. Wynik przeglądu to 89 `PRELIMINARY_INTEREST`,
64 `NEEDS_INFORMATION` i 9 `OTHER`. Nie znaleziono powtórzonych ID w obrębie
źródeł ani powtórzonych URL-i.

Kontrola w PostgreSQL wykazała 0 znaków zastępczych i 0 badanych uszkodzonych
sekwencji. Lokalizacja „Łódź, łódzkie” jest poprawnie zapisana w UTF-8.
W pierwotnym eksporcie JSON uszkodzone znaki wystąpiły w 74 rekordach.
Podgląd tytułów
nie zmienia klasyfikatora, scoringu ani danych historycznych.

### Odbiór podglądu leadów Just Join IT w Discordzie (PR #81)

Po wdrożeniu PR #81 na QNAP akcja „Leady Just Join IT” zwróciła prywatnie
dwa zapisane leady, z firmą, lokalizacją i informacją „bez pełnego opisu,
aktualność niezweryfikowana”. Potwierdzono działanie listy i otwarcie
kanonicznych linków:

- [Akamai - Backend Software Engineer Java](https://justjoin.it/job-offer/akamai-technologies-backend-software-engineer-java--krakow-java)
- [Exatel - Test Automation](https://justjoin.it/job-offer/exatel-s-a--test-automation-warszawa-testing-639c6601)

Obie oferty uznano za interesujące, ale Akamai nie jest ofertą juniorską,
a Exatel nie jest ofertą Java. To rozróżnia poprawne wyświetlenie leadów
od trafności selekcji względem oczekiwanego poziomu i technologii. Próba
obejmuje tylko dwa leady, więc nie uzasadnia zmiany reguł dopasowania.

### Diagnostyka i eksport UTF-8 na Windows (09B.22)

Klient Gmail dekoduje Base64URL i HTML według charset MIME (domyślnie
UTF-8). Parser przekazuje tekst do zapisu JDBC. Podgląd czyta pola przez
JDBC w transakcji tylko do odczytu i serializuje je przez Jackson do
ciągu znaków. Test syntetyczny obejmuje `ąćęłńóśźż ĄĆĘŁŃÓŚŹŻ` i lokalizację
`Łódź, łódzkie`. Diagnostyka historycznych danych zaczęła się od PostgreSQL,
bez ponownego pobierania prywatnych wiadomości.

Na sprawdzonym Windows surowe bajty stdout procesu `JavaExec` odczytane
jako Windows-1250 dały poprawny JSON obu stron. Gradle interpretował je
jako UTF-8, tworząc 212 znaków zastępczych U+FFFD. Odczyt bajtów UTF-8
tego wyniku jako CP852 odtworzył dokładnie obie strony starego eksportu
(m.in. sekwencje U+00B4 U+2510 U+017B). Uszkodzenie było już w wartościach
po odczycie pliku jako UTF-8. Samo przestawienie terminala lub ponowny
zapis starego JSON nie odzyska utraconych znaków. Zapis JSON `\u0141`
po parsowaniu oznacza poprawne „Ł”. Transliteracja do „L” zmieniłaby dane.

W PowerShell 7 z katalogu repozytorium ustaw wcześniej trzy zmienne
`WORKDONE_GMAIL_DB_*` jak przy podglądzie i wstrzymaj import na czas
stronicowania. Pomiń `-ProfilesFile`, aby użyć konfiguracji z bazy.

```powershell
.\infra\export-gmail-preview.ps1 -ProfilesFile "$HOME\workdone-profiles.json" -OutputName leads-utf8.json
$pages = Get-Content -LiteralPath "$HOME\workdone-preview\leads-utf8.json" -Raw -Encoding utf8 | ConvertFrom-Json
```

Skrypt ustawia na czas eksportu `-Dstdout.encoding=UTF-8` dla JVM oraz
`[Console]::OutputEncoding` dla PowerShell i zapisuje tablicę stron
w UTF-8 bez BOM. Wymaga nowej nazwy pliku. Zachowaj go poza repozytorium.
Porównano po źródle i ID wszystkie siedem pól leadu z PostgreSQL z wartościami
odczytanymi z JSON. Stary plik miał 74 różne rekordy, a nowy 0 różnic
na 162 leady z 8 profilami. Polskie litery występowały w 64 leadach.
Nie zmieniano danych w bazie ani serializacji w aplikacji.

## Import w Spring Boot (09B.22)

Domyślnie `WORKDONE_GMAIL_ENABLED=false`. Po włączeniu poza profilem `test`
Spring uruchamia zadanie co dwie godziny o minucie 15 w strefie harmonogramu
(Europe/Warsaw). Można ustawić `WORKDONE_GMAIL_CRON`. Jeden wątek obsługuje
kolejno źródła z `WORKDONE_GMAIL_SOURCES`. Harmonogram i przycisk
„Szukaj ofert” w kanale sterowania Discord zlecają pracę temu samemu
wątkowi. W trakcie importu kolejne zlecenia są pomijane. Na źródło
przypada jedno odświeżenie OAuth, jeden odczyt
etykiet, do 2 stron po 25 ID oraz łącznie do 5 prób FULL. Daje to najwyżej
36 żądań w cyklu dla czterech źródeł.

Klient używa `gmail.readonly`, etykiety `WorkDone/Oferty` i ponownie
sprawdza nadawcę. Etykieta ogranicza zapytania aplikacji, zakres OAuth
obejmuje całą skrzynkę. HTTP 429 na dowolnym etapie kończy cykl całej
skrzynki bez zmiany kursora bieżącego źródła. Harmonogram i Discord
pomijają zlecenia przed upływem `Retry-After` (sekundy lub data HTTP).
Przy brakującym lub niepoprawnym nagłówku albo dacie HTTP, która już
minęła, oba wejścia czekają co najmniej do następnego terminu crona Gmail
w strefie harmonogramu. Przy wyłączonym cronie (`WORKDONE_GMAIL_CRON=-`)
lub braku następnego terminu przerwa wynosi 15 minut. Termin jest
przechowywany w pamięci procesu i nie przetrwa restartu. Wątek nie czeka. Inni dostawcy API
działają niezależnie.

Pozostałe błędy OAuth, HTTP 401/403 i błędy listowania kończą przebieg
jednego źródła. Kursor pozostaje bez zmian poza opisanym wyżej odrzuceniem
zapisanego tokenu. Inne błędy pobrania treści wchodzą do limitu FULL
i licznika `fetchErrors`. Log zawiera nazwę źródła i liczniki
lub kod błędu. Nie włączaj śledzenia HTTP ani logowania nagłówków i treści.

Zasady kursora i zapisu są wspólne z importem ręcznym. Jedna skrzynka
w instalacji wymaga stałego aliasu i jednego trwałego katalogu na lokalnym
systemie plików z blokadami i atomową zamianą plików. Wszystkie procesy
dla tej skrzynki muszą współdzielić tę samą bazową ścieżkę kursora.
Plik `.lock` może pozostać po zwolnieniu blokady. Po restarcie V25 pozwala
pominąć zatwierdzone wiadomości nawet po przerwaniu zapisu kursora.
Import zapisuje wyniki w `email_alert_message` i leady w `email_alert_lead`
ze stanem `UNVERIFIED_INCOMPLETE`. Zachowuje kontrolę tożsamości ofert.
Nie pobiera opisów, nie kieruje leadów do scoringu ani powiadomień.
Uzupełnianie treści z zatwierdzonych źródeł i integracji pracodawców
pozostaje osobnym etapem.

### Odbiór na QNAP

1. Przed włączeniem potwierdź warunki użycia alertów i zakres autoryzacji.
   Przygotuj poza repozytorium prywatny plik OAuth jak w próbie Gmail
   oraz osobny trwały katalog na kursory. Trzymaj oba poza PGDATA i profilami.
   UID/GID 10001:10001 musi móc odczytać plik i zapisywać w katalogu.
   Nie umieszczaj poświadczeń w katalogu kursorów. Skopiuj
   `docker-compose.gmail.yml` obok bazowego Compose i zaktualizowanego
   `deploy.sh`. W prywatnym pliku środowiska ustaw np.

   ```dotenv
   WORKDONE_GMAIL_HOST_TOKEN_FILE=/share/WorkDone/private/token-personal.json
   WORKDONE_GMAIL_HOST_CURSOR_DIR=/share/WorkDone/gmail-cursors
   WORKDONE_GMAIL_MAILBOX_KEY=alerts
   WORKDONE_GMAIL_SOURCES=indeed,linkedin,nofluffjobs,justjoinit
   ```

2. Zacznij od jednego źródła, następnie dodawaj wybrane nazwy po przecinku
   bez spacji. Zachowaj ustawienia proxy, jeśli go używasz. W powłoce ustaw
   `export WORKDONE_USE_GMAIL=true` przed każdym użyciem skryptu.
   Uruchom `sh infra/deploy.sh --check`. Dopiero w zatwierdzonym oknie
   wdrożenia użyj `sh infra/deploy.sh --backend-only` zgodnie z
   [instrukcją](DEPLOYMENT.md). Bez przełącznika nie są wymagane dodatkowe
   pliki ani katalogi. Nakładka ustawia flagę Spring i ścieżki w kontenerze.
3. Sprawdź health i montowania backendu. Root i `/run/secrets/gmail.json`
   mają być tylko do odczytu, `/var/lib/workdone-gmail` do zapisu.
   Po cyklu sprawdź liczniki dla wybranych źródeł i działanie pozostałych
   dostawców. W bazie porównaj przed i po cyklu wyłącznie agregaty.

   ```sql
   SELECT outcome, count(*) FROM email_alert_message GROUP BY outcome;
   SELECT provider_namespace, state, count(*),
          count(*) FILTER (WHERE position(chr(65533) in concat(title, company, location)) > 0) AS replacement_rows
   FROM email_alert_lead GROUP BY provider_namespace, state;
   ```

4. Po wdrożeniu wersji z przyciskiem, między terminami crona kliknij
   „Szukaj ofert” jako uprawniony użytkownik w kanale sterowania.
   Prywatna odpowiedź podaje przyjęcie cyklu ofert i osobno stan Gmail.
   Przy przyjętym zleceniu sprawdź w logach backendu `Gmail source=`
   dla skonfigurowanych źródeł oraz zwykłe zakończenie cyklu ofert.
   Porównaj agregaty z kroku 3. Po HTTP 429 prywatna odpowiedź
   sygnalizuje wstrzymanie Gmail. Ponów zlecenie po upływie
   `Retry-After` lub po opisanej wyżej przerwie. Do tego sprawdzenia wystarczy
   przycisk, bez zmiany crona i restartu backendu.
5. Po osiągnięciu limitu sprawdź obecność kursora bez wypisywania zawartości.
   Przy uzgodnionym restarcie backendu potwierdź kontynuację. Po zakończeniu
   skanu przy niezmienionej etykiecie oczekuj wzrostu `alreadyProcessed`
   względem pierwszego przebiegu, bez nowych duplikatów. Nie kopiuj danych
   poczty do raportu. Aby wyłączyć import, usuń przełącznik z powłoki
   i odtwórz backend bez nakładki. Zachowaj bazę i katalog kursorów.

Przy aktualizacji z parsera No Fluff Jobs 1 do 2 zachowaj dotychczasowy alias,
bazę i katalog kursorów. Jeżeli NFJ jest włączony, sprawdź w kolejnym cyklu
brak `CURSOR_UNAVAILABLE` oraz agregaty wyników według wersji parsera.
Sprawdź kontynuację po wyczerpaniu limitu i stan `UNVERIFIED_INCOMPLETE`
nowych leadów NFJ. Liczba nowych leadów zależy od wiadomości dostępnych
pod etykietą i zawartości bazy.

Po wdrożeniu PR #79 (commit `1b878a7`) odebrano LinkedIn v3 na QNAP.
Pod etykietą `WorkDone/Oferty` było około 103 wiadomości LinkedIn. Pierwsze
kliknięcie „Szukaj ofert” pobrało 5 wiadomości: 4 `PARSED` i 1 `NO_LEADS`,
zapisując 24 nowe leady. Drugie kliknięcie wykazało 5 `alreadyProcessed`,
pobrało kolejnych 5 wiadomości i sparsowało 5; zapisano 27 nowych leadów,
a 3 wystąpienia rozpoznano jako duplikaty. Oba przebiegi zakończyły się bez
błędów i konfliktów. PostgreSQL potwierdził 51 leadów LinkedIn w stanie
`UNVERIFIED_INCOMPLETE`. Skan osiągnął limit pobrań i może być kontynuowany
w zwykłych cyklach.

NFJ i LinkedIn pozostały aktywne. Zachowano alias skrzynki i wszystkie kursory.
Wcześniejsze wyniki `NO_LEADS` LinkedIn v1 i v2 pozostają w bazie; dalsze
cykle pomijają zatwierdzone wyniki v3 przez `alreadyProcessed`. Odbiór
potwierdza liczniki i stan leadów, nie kompletność względem wszystkich
wiadomości dostępnych pod etykietą.

### Końcowy odbiór produkcyjny czterech źródeł (09B.22)

Na QNAP w ostatnim miesiącu było 122 alerty Indeed i około 105 alertów
Just Join IT. Dwa przebiegi Indeed przetworzyły 10 wiadomości, zapisały
98 leadów i rozpoznały 15 duplikatów. Drugi przebieg pominął 5 wcześniej
zapisanych wiadomości. W tych przebiegach nie było błędów ani konfliktów;
w późniejszym wspólnym przebiegu Indeed zgłosił jeden konflikt tożsamości.

Dwa przebiegi Just Join IT przetworzyły 10 wiadomości, zapisały 27 leadów
i rozpoznały 2 duplikaty. Drugi przebieg pominął 5 wcześniej zapisanych
wiadomości. Nie było błędów ani konfliktów.

Końcowy odczyt PostgreSQL wykazał 160 leadów No Fluff Jobs, 129 LinkedIn,
155 Indeed i 27 Just Join IT, łącznie 471 leadów w stanie
`UNVERIFIED_INCOMPLETE`. Wszystkie cztery źródła uruchomiono wspólnie
przyciskiem „Szukaj ofert”; listę źródeł utrwalono w `.env`. Zachowano
harmonogram, alias skrzynki, bazę i katalog kursorów. PostgreSQL nie był
restartowany.

Odbiór 09B.22 obejmuje pobranie alertów, zapis leadów i wznowienie importu.
Automatyczne uzupełnianie opisów, ocena ofert i dostawa Gmail → Discord
pozostają otwarte. Liczby alertów pod etykietą nie są miarą kompletności
przetworzonego skanu.

### Pilotaż przekazania jednej oferty No Fluff Jobs

Na QNAP potwierdzono 59 leadów NFJ w stanie `UNVERIFIED_INCOMPLETE` oraz
wznowienie importu po restarcie. Do pilotażu wybierz jeden zapisany lead
`nofluffjobs` po jego `external_id` i ręcznie zweryfikuj publikację pod
zapisanym `canonical_url`.

Wyślij `POST /api/admin/offers/gmail/nofluffjobs/{externalId}/handoff`
z `X-WorkDone-Owner-Token` i `Content-Type: application/json`. W polu
`description` podaj pełny opis zweryfikowanej publikacji. Możesz dołączyć
pola oferty z [importu ręcznego](MANUAL-IMPORT.md). Przy pominięciu `title`,
`company` lub `employerLocation` aplikacja użyje dostępnych danych z leada.
Tożsamość NFJ i URL pochodzą z bazy. Pola `sourceUrl` i `sourcePlatform`
są zarezerwowane. Po normalizacji opis musi zawierać co najmniej 48 liter
lub cyfr. Kompletność publikacji potwierdza osoba przekazująca ofertę.

| HTTP | Wynik |
| --- | --- |
| `201` | `CREATED` z `offerId`, `offerRevision` i `canonicalUrl`. Rewizja trafia do kolejki oceny. |
| `200` | `EXISTING`, gdy zgodna tożsamość ma już bieżącą rewizję z tym samym opisem po normalizacji żądania. Pozostałe pola istniejącej rewizji, jej ocena i dostawa są zachowane. Przy powtórzeniu `replayed: true` i te same identyfikatory oraz pierwotny wynik. |
| `400` | M.in. `INVALID_DESCRIPTION` dla pustego lub zbyt krótkiego opisu, `INVALID_SOURCE_OVERRIDE` dla próby podania źródła. |
| `404` | `LEAD_NOT_FOUND` dla nieistniejącej tożsamości NFJ. |
| `409` | `OFFER_IDENTITY_OR_CONTENT_CONFLICT` przy rozbieżnych właścicielach tożsamości lub innym opisie bieżącej oferty, także gdy jest pusty. `LEAD_HANDOFF_CONTENT_CONFLICT` przy zmianie treści poprawnego, wcześniej zapisanego żądania. |

#### Odbiór produkcyjny jednej oferty

1. Po dostępności wersji z V28 wybierz do odbioru dostawy jeden rzeczywisty
   lead bez wpisu w `nfj_lead_handoff` i bez odpowiadającej mu oferty w bazie.
   Zachowaj lokalnie plik `nfj-offer.json` z pełnym opisem i sprawdź, czy
   przekazanie zwraca HTTP `201` i `observation: CREATED`. Przy `200 EXISTING`
   wybierz do próby dostawy inny lead. Dla oferty utworzonej w tej próbie
   powtórz to samo żądanie i sprawdź `200`, `replayed: true` oraz ten sam
   `offerId` i `offerRevision`. Uruchom polecenie w kontekście Compose
   działającego backendu. Nagłówek ze środowiska kontenera trafia do `curl`
   przez stdin.

   ```sh
   docker compose exec -T backend-workdone sh -c '
     set +x
     : "${WORKDONE_OWNER_TOKEN:?Brak tokenu w środowisku backendu}"
     printf "X-WorkDone-Owner-Token: %s\n" "$WORKDONE_OWNER_TOKEN"
   ' | curl -q -fsS --header @- -H 'Content-Type: application/json' \
     --data-binary @nfj-offer.json --write-out '\nHTTP %{http_code}\n' \
     "$WORKDONE_URL/api/admin/offers/gmail/nofluffjobs/$NFJ_EXTERNAL_ID/handoff"
   ```

2. Po zwykłym cyklu oceny w aktywnym trybie `STRUCTURED_V1` odczytaj poniższe
   dane, podstawiając `external_id` jako zmienną `nfj_external_id` w `psql`.
   Zapisz identyfikator oferty, rewizji i oceny oraz `status` oceny. Numer
   rewizji powinien odpowiadać wynikowi POST.

   ```sql
   SELECT h.offer_id, r.id AS revision_id, a.id AS assessment_id,
          a.status, a.route_instant, a.route_pending, a.route_digest,
          l.processing_state, l.recommendation_band, l.notifications_allowed,
          n.id AS notification_id, n.route, n.state AS outbox_state, n.message_id, n.last_error
   FROM nfj_lead_handoff h
   JOIN offer_content_revision r ON r.offer_id = h.offer_id AND r.id = h.offer_revision
   JOIN offer_lifecycle l ON l.offer_id = h.offer_id
   LEFT JOIN offer_assessment_batch a ON a.offer_id = h.offer_id AND a.offer_revision_id = r.id
   LEFT JOIN notification_item i ON i.offer_id = h.offer_id AND i.revision_id = r.id
   LEFT JOIN notification_outbox n ON n.id = i.notification_id
   WHERE h.provider_namespace = 'nofluffjobs' AND h.external_id = :'nfj_external_id'
   ORDER BY a.id DESC, n.id DESC;
   ```

3. Jeżeli ocena i aktywna konfiguracja kwalifikują ofertę do dostawy, po
   zwykłym cyklu odpowiedniej trasy potwierdź `SENT` w outboxie oraz wiadomość
   z tą ofertą na właściwym kanale Discord. Jeśli oferta nie kwalifikuje się,
   zapisz konkretny powód z oceny lub reguły routingu i pozostaw odbiór
   dostawy otwarty. Jeżeli kwalifikuje się, ale brakuje `SENT`, zapisz bieżący
   stan i `last_error`. Do odbioru obowiązują zwykłe progi i reguły outboxa.

## 09B.23 - dostęp do pełnych opisów

Z katalogu `backend`, z tymi samymi zmiennymi `WORKDONE_GMAIL_DB_*` co dla
podglądu leadów, uruchom:

```powershell
.\gradlew.bat --offline --no-daemon -q gmailLeadPreview --args="--content-summary"
```

Polecenie liczy wszystkie wiersze `UNVERIFIED_INCOMPLETE` w transakcji tylko
do odczytu. Zwraca wyłącznie liczby według przyczyny. Nie przyjmuje filtrów,
nie potrzebuje profili, nie uruchamia aplikacji ani nie otwiera adresów z poczty.
Zwykły podgląd pokazuje tę samą przyczynę w `lead.contentBlock` obok stanu.
Pole `reason` nadal dotyczy oceny tytułu. Przyczyna wynika z poniższej oceny
dostępu dla źródła, nie z próby pobrania konkretnego ogłoszenia. Nie zapisujemy
jej w bazie. Nieznane źródła trafiają do `UNSUPPORTED_SOURCE`.

| Źródło i klucz | Wzorzec URL | Dlaczego wstrzymujemy pobieranie |
| --- | --- | --- |
| Indeed, 16 znaków hex | `https://pl.indeed.com/viewjob?jk={id}` | [Warunki Indeed](https://pl.indeed.com/legal) ograniczają automatyczny dostęp. Nie potwierdzono uprawnień do pobierania opisów po jk przez [API partnera](https://docs.indeed.com/). |
| LinkedIn, liczbowy ID | `https://www.linkedin.com/jobs/view/{id}` | [Ograniczenia automatyzacji](https://www.linkedin.com/help/linkedin/answer/a1341387/prohibited-software-and-extensions). [Job Posting API](https://learn.microsoft.com/en-us/linkedin/talent/job-postings/api/overview) służy partnerom do publikacji. Nie potwierdzono uprawnienia do odczytu cudzych ogłoszeń. |
| No Fluff Jobs, slug | `https://nofluffjobs.com/pl/job/{slug}` | [Regulamin, s. 7, ust. 8-9](https://nofluffjobs.com/static/No_Fluff_Jobs_Terms_and_Conditions.pdf#page=7) ogranicza systematyczne pobieranie nawet pojedynczych ogłoszeń. |
| Just Join IT, slug | `https://justjoin.it/job-offer/{slug}` | [Regulamin użytkownika, pkt 11.3](https://s3.eu-west-1.amazonaws.com/public.justjoin.com/regulations/jjit-users-terms-of-service/Regulamin_justjoin_it_20261104#page=8) wymaga wyraźnej pisemnej zgody na automatyczne pobieranie. |

### Integracja z pipeline

`OfferIngestionOrchestrator` pobiera wyniki `JobProvider` przez
`fetchPlanned` lub `discover`. Mapery tworzą `JobOfferRecord`, a po
`OfferEnricher.withSimilarityHint` metoda `JdbcOfferStore.observe` rozpoznaje
URL, aliasy i identyfikator w przestrzeni dostawcy. `JdbcEmailAlertStore`
sprawdza tożsamość już przy imporcie. Zgodność identyfikatora nie dowodzi
kompletności opisu. Przykładowo Jooble mapuje do `rawDescription` fragment
`snippet`. Podgląd nie wywołuje zapisu ani późniejszego `claimPending`.

Dla wszystkich czterech źródeł potrzebny jest potwierdzony związek między
kluczem portalu a tablicą pracodawcy i ID konkretnej publikacji w ATS.
Wiersz V25 nie zawiera takiego powiązania. Firma, tytuł i lokalizacja nie
wystarczają do przypisania opisu. Identyfikator i URL alertu trzeba zachować
oddzielnie od tożsamości publikacji ATS.

Po uzyskaniu takiego powiązania i potwierdzeniu zakresu użycia tablicy
warto zacząć od [Greenhouse](https://developers.greenhouse.io/job-board.html)
z `content=true`. Istnieją też mapery [Lever](https://github.com/lever/postings-api)
i [Ashby](https://developers.ashbyhq.com/docs/public-job-posting-api).
`EmployerCareersProvider` korzysta z rejestru tablic z `accessConfirmed`,
`EmployerBoardClient` buduje URL ze stałych adresów ATS, a `AtsListings`
normalizuje treść. Do ponownego użycia są limity odpytywania, limit 4 MiB
na odpowiedź i klient HTTP bez przekierowań (5 s na połączenie, 10 s na
odpowiedź). Nie przekazuj do klienta adresu ani hosta z alertu. Przed
włączeniem sprawdź zakres zgody, aktualność ogłoszenia i kompletność treści.

## 09B.24 - lokalna próba Greenhouse

17 grudnia 2026 porównano 162 leady z lokalnym eksportem UTF-8 z 09B.22.
Źródło, ID, URL, firma i tytuł zgadzały się dla wszystkich rekordów.
Z 117 pisowni nazw firm pozostało 115 po pominięciu wielkości liter.
Różne nazwy prawne i marki pozostawiono osobno. To liczba nazw z alertów,
która może obejmować pośredników. Z 71 nazw przy 89 leadach
`PRELIMINARY_INTEREST` dla 8 aktywnych profili wybrano dwie firmy
z publicznymi tablicami Greenhouse, po jednym leadzie na firmę.

| Wynik próby | Liczba |
| --- | ---: |
| Sprawdzeni pracodawcy / dostępne tablice | 2 / 2 |
| Publikacje z pełnym polem opisu według API | 38 + 28 = 66 |
| Potwierdzone powiązania z leadem | 0 |
| Niejednoznaczne pary przy zgodnej firmie i dokładnym tytule | 1 |
| Leady badanych firm bez identycznego tytułu | 1 |

### Jak przeprowadzono próbę

Jednorazowo wywołano lokalnie `EmployerCareersProvider.fetchOffers`
z produkcyjnym klientem HTTP, `EmployerBoardPollStore` i dwiema pozycjami
[rejestru tablic](PROVIDERS.md). Dla każdej ustawiono `ats=GREENHOUSE`,
`maxResults=50` i domyślny odstęp 120 minut. Włączono wyłącznie sprawdzone
tablice na czas próby publicznego [GET list jobs](https://docs.greenhouse.io/job-board.html#list-jobs).
Nie włączono cyklicznego pobierania. Przy powtórzeniu sprawdź dostęp i zasady
retencji osobno dla każdej tablicy. Listę pracodawców, konfigurację i podgląd
poszczególnych publikacji przechowuj poza historią Git.

Oba żądania z `content=true` zakończyły się powodzeniem. Provider zwrócił
wszystkie 66 pozycji bez odrzuceń i pominięć. Sprawdzono unikalność pary
(tablica, ID) i URL. Każda pozycja miała tytuł, ID, URL oraz opis z pola
`content` liczący po normalizacji przez `AtsListings` od 3140 do 11326
znaków, poniżej limitu 24 000. Za pełny opis uznano treść udostępnioną
przez ATS. Nie weryfikowano zgodności każdego opisu ze stroną firmy ani
dalszej dostępności rekrutacji. Wynik dotyczy dwóch tablic w chwili próby.
Lever i Ashby pozostały poza próbką.

### Tożsamość i import ręczny

Porównano kanoniczne URL ze wszystkimi 162 leadami. Nie było wspólnych
adresów. Klucz publikacji Greenhouse obejmuje `greenhouse:{slug}` i ID.
Żaden lead nie miał tej przestrzeni nazw. W bazie importu nie było ofert,
aliasów URL, tożsamości dostawców ani ręcznych importów. Nie otrzymano
potwierdzenia konkretnej pary od użytkownika. W jedynej parze o zgodnej
firmie i tytule zgadzał się też kraj. Pozostawiono ją do weryfikacji.
Nie otwierano adresów z alertów.

Dla wybranego leadu sprawdzono lokalnie `ManualOfferRequest.fromText`
z oryginalnym URL i bez opisu. Po normalizacji wynik to
`DESCRIPTION_OR_STRUCTURED_DETAILS`. W istniejącym API
`POST /api/admin/offers/import` taki wniosek tworzy lub zwraca szkic.
Po potwierdzeniu publikacji przez użytkownika można zachować URL leadu,
podać dozwolony opis i bieżącą wersję szkicu przy
`POST /api/admin/offers/imports/{importId}/complete`.
Sam URL ATS nie ustanawia aliasu dla adresu portalu.

`ManualOfferImports` zapisuje ofertę osobno. `JdbcEmailAlertStore`
sprawdza tożsamość przy imporcie alertu. Ukończenie szkicu nie zmienia
istniejącego wiersza `email_alert_lead` ani nie zapisuje relacji lead-ATS.
W próbie nie wysłano żądania zapisu szkicu ani oferty. W bazie zmieniły
się jedynie okna odpytywania tablic.

## 09B.25 - jakość ofert Greenhouse w lokalnym pipeline

17 grudnia 2026 o 07:25 CET po upływie poprzednich okien odpytywania
`EmployerCareersProvider` pobrał ponownie obie tablice z 09B.24.
Wykonano dwa żądania GET. Zestaw URL i długości opisów według ID
zgadzały się z poprzednią próbą. W 09B.24 nie zachowano samych opisów,
więc porównanie treści znak po znaku między próbami nie było możliwe.

| Miara | Tablica A | Tablica B | Razem |
| --- | ---: | ---: | ---: |
| Nowe publikacje | 38 | 28 | 66 |
| Duplikaty w powtórce | 38 | 28 | 66 |
| Opisy z pozostałościami HTML | 1 | 16 | 17 |
| Lokalizacja zawiera „Poland” | 0 | 15 | 15 |
| Spełniony dynamiczny warunek słów kluczowych | 3 | 3 | 6 |
| Spełniona grupa języka JVM | 2 | 1 | 3 |
| Spełniona grupa Spring | 0 | 0 | 0 |
| Bez właściwego profilu w podglądzie | 36 | 26 | 62 |
| Wymagają weryfikacji w podglądzie | 2 | 2 | 4 |

### Import i ponowne przetwarzanie

W tymczasowym PostgreSQL 17 z pgvector i migracjami do V25 użyto
konfiguracji testowej opartej na `PostgresMatchingProbe`. Po pobraniu
zachowano rekordy w pamięci. Przekazano je do `OfferIngestionOrchestrator`
jak w próbach z ustaloną listą wejściową. Pierwszy import utworzył 66 ofert.
Po pierwszej partii 32 rekordów wykonano kolejne cykle bez nowych danych,
aby obsłużyć pozostałe 32 i 2 rekordy. Następnie odtworzono identyczny
zestaw bez kolejnego HTTP. Według `IngestionMetrics` powtórka nie utworzyła
ani nie zmieniła ofert, nie wywołała konfliktów i nie ponowiła ocen.
W bazie pozostało 66 ofert i 66 rewizji. Cztery publikacje na tablicy B
współdzieliły opis, ale miały odrębne ID, adresy i tytuły.

Wszystkie opisy odczytane z bazy zgadzały się z wynikiem mapera ATS.
Zawierały 3140-11326 znaków, bez U+FFFD. W 17 pozostały znaczniki HTML,
w tym elementy list z atrybutami formatowania. Limit 24 000 znaków
w `AtsListings` obowiązuje przed oczyszczeniem. Sama długość wyniku
nie wyklucza skrócenia HTML na wejściu.

### Dwa niezależne wyniki

W aktywnym trybie lokalnej migawki `LEGACY` użyto zatwierdzonego kontekstu
kandydata, istniejących progów i `LocalHashEmbeddingModel`. Żadna oferta
nie spełniła wszystkich wymaganych grup Must-Have. Podobieństwo lokalne
(cosinus razy 100) wyniosło 11,81-15,91 dla A i 11,63-16,64 dla B.
Nie osiągnęło progu 70 pozwalającego przejść dalej przy braku grupy
obowiązkowej. Wszystkie rekordy zakończyły jako `FILTERED` z kategorią
`UNCLASSIFIED`. Etap końcowego scoringu i klasyfikacji nie otrzymał ofert.

Oddzielnie użyto `StructuredMatching.preview` dla wszystkich zapisanych
rewizji z ośmioma aktywnymi profilami i priorytetami z 09B.24 oraz globalnymi
ustawieniami z zatwierdzonej migawki 05D.4F. Profile bez słów kluczowych
nie tworzą planu wyszukiwania w `STRUCTURED_V1`. Podgląd na zapisanych
ofertach nie wymaga zmiany kryteriów i nie nadpisuje decyzji `LEGACY`.

Na każdej tablicy oferty pasowały do jednego profilu. Na A uzyskano
jeden `DIGEST` i jeden `TRACKING`, na B dwa `TRACKING`. Wszystkie cztery
oceny miały stan `REVIEW_REQUIRED` i niepewność obowiązkowych kwalifikacji.
Tylko jedna z tych ofert miała lokalizację w Polsce. Nie potwierdzono
możliwości pracy z Polski dla pozostałych. W obu trybach liczba prób
płatnego AI i wpisów w kolejce wysyłki wyniosła zero. Po kontroli usunięto
tymczasową bazę. Szczegóły ofert i profili pozostają w prywatnym raporcie.

### Kolejna próba

Priorytet ma tablica B ze względu na dostępność ról w Polsce. Przed
rozszerzeniem warto zbadać pozostałości HTML oraz rozpoznawanie ról
testowych w tytułach typu „Software Developer in Test”. Zachować progi
i zasady klasyfikacji. Dla kolejnych firm z alertów sprawdzać po jednej
tablicy Greenhouse, Lever lub Ashby po potwierdzeniu tożsamości pracodawcy,
dostępu i retencji. Porównywać liczbę nowych publikacji z właściwym profilem,
dostępną lokalizacją i potwierdzonymi wymaganiami. Dwie tablice tego samego
ATS nie wystarczają do porównania skuteczności dostawców.

## 09B.26 - plan i oceny STRUCTURED_V1

### Konfiguracja lokalna

Prywatna kopia zmienia wyłącznie `criteria` ośmiu aktywnych profili.
Weryfikacja przez `ConfigurationStore` i `Revision.effective` z migawką
05D.4F potwierdziła zgodność preferencji. Lokalizacja, wynagrodzenie,
doświadczenie i formy współpracy nadal pochodzą z ustawień globalnych.
W pliku źródłowym nie było kryteriów profili. Globalne `keywords`,
`required` i `preferred` były puste, wykluczenia pozostały dziedziczone.

W kopii `keywords` zawierają frazy dla ról, `preferred` kompetencje,
a jawne `required: []` wyłącza dziedziczenie przyszłych wymagań globalnych.
Nie stwierdzono podstaw do dodawania wymagań bezwzględnych. Spring Boot
jest preferencją profilu Java. Obowiązkowa grupa Spring w LEGACY nie
stanowi globalnego kryterium STRUCTURED_V1.

`ProfileApplicability` może przypisać profil na podstawie roli. Przy
dopuszczalnym dopasowaniu zastępczym słowa i kompetencje mogą też
rozszerzać zbiór ofert. Tylko OTHER_INCOME sprawdza wtedy wszystkie
wpisy `required`. Preferencja nie potwierdza kompetencji kandydata.

### Plan bez wywołań sieciowych

`StructuredMatching.pin` dał 0 kontekstów przed zmianą i 56 po zmianie
(8 profili po 7 rynków, limit 12 na profil i 64 łącznie). Sprawdzono
`SearchPlanner.plan` na implementacjach dostawców z ustawieniami
testowymi odpowiadającymi domyślnym parametrom zapytań. Tabela pokazuje
plan przy włączeniu danego dostawcy. Nie sprawdza dostępu ani limitów
konta. Liczba grup w planie nie określa liczby żądań HTTP.

| Dostawca | Konteksty | Grupy | Ograniczenia na cykl |
| --- | ---: | ---: | --- |
| Employer Careers | 49 | 1 | do 6 tablic, 12 żądań, 50 ofert na tablicę, 150 razem, odstęp min. 120 min |
| Freelancehunt | 7 | 1 | do 3 stron i 30 projektów, domyślnie co 120 min |
| Jobicy | 8 | 1 | zdalne, 1 żądanie co godzinę, domyślnie 50 wyników |
| Remotive | 8 | 1 | zdalne, 1 żądanie co 6 godzin, 100 wyników |
| RSS | 56 | 1 | po jednym odczycie unikatowego aktywnego kanału, 100 ofert razem |
| Jooble | 56 | 4 | do 3 stron po 50 na zapytanie, do 6 żądań i 200 ofert razem |
| SOLID.Jobs | 56 | 1 | własny plan 4 zapytań IT, do 2 stron po 25, 120 ofert razem, co godzinę |

Jooble i wewnętrzny plan SOLID.Jobs połączyły po jednym powtórzeniu
i pominęły po 51 kontekstów. Wszystkie cztery zapytania przypadły
pierwszemu profilowi Java, niezależnie od priorytetów. SOLID.Jobs
przekazuje kod kraju jako miasto. Jooble łączy frazy spacjami.
Employer Careers wykorzystuje do 64 fraz do ustalenia kolejności.
Jobicy i Remotive używają filtrów dostawcy, RSS listy kanałów,
a Freelancehunt identyfikatorów umiejętności. Samo dodanie fraz
nie zapewnia równomiernego pokrycia. Nie zmieniano planera.

### Porównanie lokalne

Po usunięciu bazy 09B.25 zachowały się ID, adresy, tytuły, pracodawcy
i lokalizacje wszystkich 66 publikacji. Brak opisów i pełnych metadanych.
Nie odpytywano ponownie tablic. W izolowanym PostgreSQL 17 z pgvector
i migracjami do V25 odtworzono rekordy przez mapper Greenhouse i podano
stałą listę do `OfferIngestionOrchestrator`. Użyto zatwierdzonego kontekstu
05D.4F z wyłączoną semantyką, AI i wysyłką. Wyniki pipeline odczytano
z `AssessmentHistory`. Dla pierwotnych profili bez planu możliwy był
tylko podgląd.

| Próba | Bez profilu | Z profilem | Wynik |
| --- | ---: | ---: | --- |
| 09B.25, pełne opisy, podgląd | 62 | 4 | 4 REVIEW_REQUIRED, 1 DIGEST i 3 TRACKING |
| Bez opisów, oryginał, podgląd v4 | 62 | 4 | 4 RECOMMENDATION |
| Bez opisów, kopia, pipeline v4 | 62 | 4 | 4 RECOMMENDATION, wszystkie TRACKING |
| Bez opisów, kopia, pipeline v5 | 61 | 5 | 5 RECOMMENDATION, wszystkie TRACKING |

Przy v4 zmiana konfiguracji uruchomiła pipeline, a przypisania profili
pozostały identyczne dla wszystkich 66 ID. Przy v5 doszedł jeden profil
QA_TESTING dla „Software Developer in Test (automated)”. Brak treści
usuwa dowody o wymaganiach. Zmiana stanu względem 09B.25 nie dowodzi
poprawy kwalifikacji. W obu importach zapisano po 66 rewizji i zestawów
ocen. Powtórki dały po 66 duplikatów bez nowych ocen i konfliktów.

### Osobna próba HTML

Poprzedni mapper ucinał zakodowany HTML po 24 000 znakach. Wzorce
w `OfferText.text` pomijały długie atrybuty. Teraz dla Greenhouse
dekodujemy zewnętrzną warstwę, rozpoznajemy znaczniki wzorcem używanym
do ekstrakcji wymagań, a encje tekstowe dekodujemy wewnątrz bloków.
Nagłówki i elementy list zachowują osobne wiersze. Limit odpowiedzi
pozostaje równy 4 MiB. Pole powyżej 256 Ki znaków pomijamy. Do 24 000
znaków tekstu zachowujemy pełne wiersze. Pierwszy wiersz dłuższy
od limitu oznacza brak opisu.

Dla 17 ID oznaczonych w raporcie jako zawierające HTML podstawiono
ten sam syntetyczny fragment z długim atrybutem listy. W dwóch przebiegach
pipeline przy v4 i tej samej kopii profili pozostałości znaczników spadły
z 17 do 0. W obu wariantach wszystkie rekordy zachowały obowiązkową
alternatywę Java lub Kotlin i preferowany SQL. Żaden nie otrzymał profilu.
To kontrola jednego mechanizmu błędu. Nie ustalono, ile z oryginalnych
opisów było uciętych ani jak normalizacja zmieniłaby ich oceny.
W żadnej próbie nie było prób AI ani wpisów w kolejce powiadomień.


## 09B.27 - odbiór rzeczywistych opisów Greenhouse

17 grudnia 2026 wykonano po jednym publicznym GET z `content=true` na
dwóch tablicach sprawdzonych w 09B.24. Odpowiedzi zawierały 38 i 27 wpisów
z opisem. W próbie wykorzystano istniejący mapper Greenhouse, ścieżkę
STRUCTURED_V1 w `OfferIngestionOrchestrator` oraz zapis ocen w izolowanym
PostgreSQL 17 z pgvector. Użyto lokalnego zatwierdzonego kontekstu
kandydata i tego samego czasu oceny. Powtórzenie każdej wersji danych
dało 65 duplikatów, zero konfliktów i zero nowych ocen. Każdy wariant
zapisał po 65 rewizji ofert i ocen. Nie było prób AI ani wpisów w kolejce
powiadomień.

| Wariant tych samych 65 publikacji | Bez pasującego profilu | Do przeglądu w DIGEST | Do przeglądu w TRACKING |
| --- | ---: | ---: | ---: |
| Pełne odpowiedzi, mapper sprzed 09B.26 | 61 | 1 | 3 |
| Pełne odpowiedzi, mapper 09B.26 | 61 | 1 | 3 |
| Tylko pierwsza linia opisu | 61 | 0 | 4 |
| Brak opisu | 61 | 0 | 4 |

Po 09B.26 pozostałości znaczników HTML spadły z 17 do 0. Osiem
zakodowanych opisów przekraczało wcześniejszy limit wejściowy 24 000
znaków. Obecny mapper zwrócił opisy o długości od 3278 do 8357 znaków;
wyodrębnione wymagania zmieniły się w trzech ofertach, bez zmian pasm
względem starego mappera. W wariantach niepełnych zniknęły dowody dla
części wymagań obowiązkowych, lecz cztery dopasowane oferty nadal miały
kwalifikację `REVIEW_REQUIRED`. Techniczny status zestawu pozostawał
`RECOMMENDATION` i wszystkie cztery miały pasmo `TRACKING`. Wynik dotyczy
tej próbki i zatwierdzonego kontekstu, a kompletność opisu oznacza całe
pole udostępnione przez Greenhouse.

Dokumentacja opisuje publiczny odczyt ofert. Nie potwierdzono zasad
długoterminowej retencji opisów obu pracodawców, więc zachowano wyłącznie
ten raport zbiorczy. [Greenhouse Job Board API](https://docs.greenhouse.io/job-board.html#list-jobs)
