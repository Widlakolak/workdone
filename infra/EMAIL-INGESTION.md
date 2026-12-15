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
aliasie skrzynki, SHA-256 ID wiadomości i wersji `IndeedJobAlertParser.VERSION`.
Podniesienie wersji otwiera ponowną próbę dla tego samego ID. Wcześniejszy
wynik pozostaje dostępny pod dotychczasową wersją, a klucze leadów są wspólne
dla skrzynek i wersji. Alias skrzynki jest niezależny od adresu e-mail i OAuth.

Po udanym pobraniu i sprawdzeniu skrzynki `parseCompleted` dopuszcza zapis
`PARSED`, `NO_LEADS` albo `UNSUPPORTED_MIME`. `NO_LEADS` obejmuje także
nierozpoznany układ HTML. Odrzucony nadawca nie daje wyniku do zapisu, a błąd
pobrania powinien zakończyć próbę przed wywołaniem parsera. Rejestr w bazie
zawiera czas i liczniki, bez treści wiadomości, surowych ID Gmail i sekretów.

V25 zapisuje nowe leady ze stanem `UNVERIFIED_INCOMPLETE`. Zapis leadów i
wyniku wiadomości zatwierdza się w jednej transakcji pod blokadą tożsamości
ofert. Poza liczbą nowych leadów rejestr obejmuje powtórzenia, dopasowania
do istniejących ofert oraz konflikty. Sprzeczne obserwacje nie nadpisują
wcześniejszych, a pełne oferty zachowują swoje rewizje. Sonda
`PostgresEmailAlertProbe` korzysta z syntetycznych danych w `postgresFixtures`.

Zapis jest dostępny dla przyszłego adaptera. Diagnostyka Gmail pozostaje
ręczna, a leady nie trafiają do kolejki ofert, AI ani Discorda.

## Kolejne etapy

1. Zweryfikować warunki korzystania z alertów oraz zakres Google OAuth.
   Odczyt z dedykowanej etykiety, bez zmian statusu przeczytania, bez
   załączników i bez dostępu do zbędnych wiadomości na poziomie aplikacji.
   Etykieta nie ogranicza sama w sobie uprawnień tokena OAuth.
2. Prywatna próba odczytu ograniczonej liczby rzeczywistych alertów,
   raport rozpoznanych/nieobsługiwanych wiadomości bez ich treści i sekretów.
3. Odbiór przed włączeniem produkcyjnym. Kolejne parsery LinkedIn,
   Just Join IT i No Fluff Jobs po sprawdzeniu ich formatów i warunków.

Gmail połączony z ChatGPT nie zapewnia tokena działającej aplikacji.
Nie zapisujemy prywatnych wiadomości ani tokenów w repozytorium lub logach.
