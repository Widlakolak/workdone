# Praca nad WorkDone

## Stan repozytorium

- Źródłem prawdy jest GitHub i historia plików w Git. Nie opieraj pracy na wcześniejszych rozmowach Codex ani na plikach z tymczasowych środowisk.
- Na początku zadania sprawdź gałąź, SHA `HEAD` i `git status --short --branch`. Odczytaj aktualny stan `main` z GitHuba. Nowy etap oprzyj na najnowszej dostępnej zatwierdzonej rewizji `main`, o ile zadanie nie wskazuje innej podstawy.
- Sprawdź w wybranym checkoutcie kod, dokumentację i wymagane wyniki poprzednich etapów. Jeśli brakuje warunku wstępnego, zatrzymaj implementację i podaj brak oraz sprawdzoną rewizję. Nie nadpisuj cudzych, niezwiązanych ani niezatwierdzonych zmian.

## Zmiany i weryfikacja

- Jeden niezależnie testowalny etap na PR. Trzymaj się zakresu, zachowuj dotychczasowe działanie poza uzgodnionymi zmianami i rozwijaj istniejące elementy bez dublowania implementacji.
- Stosuj KISS i YAGNI. Rozwijaj modułowy monolit z uwzględnieniem zasobów QNAP TS-451. Kafka, Redis, mikroserwisy, zbędna infrastruktura i Power Automate są poza zakresem.
- Przed zmianą zachowania przeczytaj implementację. Uruchom odpowiednie istniejące i dodane testy. Podaj wykonane komendy oraz ich rzeczywiste wyniki. Oznacz testy pominięte lub niewykonane.
- Aktualizuj dokumentację w tym samym PR. Utrzymuj [roadmapę](ReadME.md#-roadmapa) zgodną z faktami, odróżniając implementację, przegląd PR, scalenie, wdrożenie i weryfikację na produkcji. Zapisuj decyzje techniczne, ograniczenia i warunki odbioru potrzebne kolejnym etapom. Pisz z mojej perspektywy jako osoby rozwijającej projekt, krótko i bez języka marketingowego AI ani odniesień do zewnętrznego właściciela projektu.

## Ewaluacja

- Trzymaj kod pomiaru i bezpieczne dane syntetyczne w Git. Zapisuj potrzebne do porównań zanonimizowane, zwięzłe wyniki bazowe wraz z wersją korpusu, SHA implementacji, komendami, konfiguracją, metrykami i ograniczeniami. Korzystaj z [instrukcji ewaluacji i zapisów pomiarów](infra/MATCHING-QUALITY.md).
- Nie dodawaj całego `build/`, prywatnych CV, prawdziwych prywatnych e-maili, sekretów, danych produkcyjnych ani niezatwierdzonych danych do oceny. Nie odtwarzaj brakujących wyników z domysłów i nie zmieniaj historycznych etykiet w celu poprawienia metryk.

## Pull request

- Opisz zakres, zmienione pliki, testy, ograniczenia i pozostałe warunki odbioru. Dołącz aktualizację dokumentacji i wymagane wyniki pomiarów.
- Nie scalaj PR automatycznie. Wdrażaj na produkcję wyłącznie na wyraźne polecenie.
