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
- Pisz naturalnym, technicznym językiem. Używaj zwykłych myślników.
