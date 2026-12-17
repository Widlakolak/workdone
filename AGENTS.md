# Zasady pracy nad WorkDone

- Realizuj wyłącznie zakres bieżącego zadania.
- Wykorzystuj istniejącą architekturę i mechanizmy.
- Nie wykonuj refaktoryzacji niezwiązanych z zadaniem.
- Czytaj tylko potrzebne pliki i fragmenty dokumentacji.
- Dodawaj testy istotnych zachowań, regresji i przypadków brzegowych. Nie powielaj istniejących testów.
- Lokalnie uruchamiaj testy adekwatne do zakresu zmian oraz potrzebne kontrole kompilacji.
- Przy zmianach persystencji, migracji lub współbieżności wykonaj odpowiednie testy PostgreSQL.
- Pełną regresję i standardowy build Docker pozostaw GitHub Actions, chyba że zadanie wymaga ich lokalnego wykonania.
- Nie uruchamiaj ponownie zaliczonych kontroli, jeśli kod, którego dotyczą, nie uległ zmianie.
- Nie odczytuj pełnych logów poprawnie zakończonych testów. Analizuj przede wszystkim błędy.
- Nie instaluj dodatkowych narzędzi wyłącznie w celu powielenia kontroli wykonywanych przez CI.
- Utwórz PR i zakończ zadanie bez oczekiwania na GitHub Actions.
- Nie monitoruj statusu CI w pętli.
- Nie scalaj PR ani nie wdrażaj aplikacji bez polecenia.
- Raport końcowy powinien zawierać krótki zakres zmian, wyniki wykonanych testów, link do PR oraz rzeczywiste ograniczenia.
- Dokumentację aktualizuj tylko w miejscach dotyczących zmian.

## Styl opisów i dokumentacji

- Pisz tak, jak autor projektu napisałby sam: po polsku, prosto, konkretnie i technicznie. Zachowuj angielskie nazwy techniczne tam, gdzie są naturalne.
- Dotyczy to opisów i tytułów PR, commitów, ReadME, roadmapy, dokumentacji i raportów.
- Używaj wyłącznie zwykłego myślnika ASCII (`-`). Nie używaj półpauz ani pauz, również w nagłówkach i tabelach.
- Unikaj urzędowego tonu, sztucznych podsumowań, marketingowych określeń, emoji i zbędnych powtórzeń. Nie nazywaj autora projektu właścicielem, jeśli nie opisujesz rzeczywistej roli lub uprawnienia w aplikacji.
- W opisie PR podaj problem, zmiany, wykonane testy i rzeczywiste ograniczenia. Instrukcję odbioru dodaj tylko wtedy, gdy jest potrzebna. Nie rozbudowuj opisu na siłę.
- Nie przypisuj autorowi działań, których nie wykonał. Rozróżniaj testy lokalne, CI i odbiór produkcyjny.
- Przed zapisaniem przeczytaj opis i usuń sztuczne sformułowania oraz niedozwolone znaki myślników.
