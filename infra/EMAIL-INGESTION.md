# Alerty e-mail (09B)

Pierwszy etap obejmuje wyłącznie lokalny parser polskiego szablonu Indeed Job
Alert. Parser nie jest beanem Spring i nie uruchamia żadnego pobierania ani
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

## Kolejne etapy

1. Zweryfikować warunki korzystania z alertów oraz zakres Google OAuth.
   Odczyt z dedykowanej etykiety, bez zmian statusu przeczytania, bez
   załączników i bez dostępu do zbędnych wiadomości na poziomie aplikacji.
   Etykieta nie ogranicza sama w sobie uprawnień tokena OAuth.
2. Prywatna próba odczytu ograniczonej liczby rzeczywistych alertów,
   raport rozpoznanych/nieobsługiwanych wiadomości bez ich treści i sekretów.
3. Trwała deduplikacja wiadomości i ofert, jawna niekompletność danych,
   wykorzystanie mechanizmu tożsamości i rewizji WorkDone. Nie wolno
   automatycznie nadawać rekomendacji ani nadpisywać pełniejszych rewizji.
4. Odbiór przed włączeniem produkcyjnym. Kolejne parsery LinkedIn,
   Just Join IT i No Fluff Jobs po sprawdzeniu ich formatów i warunków.

Gmail połączony z ChatGPT nie zapewnia tokena działającej aplikacji.
Nie zapisujemy prywatnych wiadomości ani tokenów w repozytorium lub logach.
