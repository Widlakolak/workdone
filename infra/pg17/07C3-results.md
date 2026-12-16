# 07C.3 - warunkowy odbiór QNAP, 16.12.2026

Na podstawie obserwacji operatora przyjmujemy stabilizację warunkowo.
PostgreSQL 17.10, pgvector 0.8.2, Flyway V24 (24/24 poprawnych migracji).
W ciągu 46 godzin zakończyły się 23 z 23 cykli ingestion. Nie było
restartów, OOM, błędów zapisu ani wywołań płatnego AI. Po dwóch
przejściowych timeoutach Jooble kolejne cykle przebiegły poprawnie.

| Dane | [07C.2](07C2-results.md) | 16.12 | Przyrost |
|---|---:|---:|---:|
| job_offers | 1140 | 1399 | 259 |
| offer_content_revision | 1470 | 1748 | 278 |
| offer_lifecycle | 1140 | 1399 | 259 |
| embedding_cache | 2006 | 2223 | 217 |
| vector_store | 4112 | 4112 | 0 |
| LEGACY_SENT | 97 | 97 | 0 |
| UNKNOWN (powiadomienia) | 166 | 166 | 0 |

Brak osieroconych i brakujących rekordów lifecycle. Outbox pusty.
Potwierdzono liczebności i spójność relacji. Nie sprawdzono identyczności
treści wszystkich historycznych rekordów. **Dostawa Discord pozostaje
niezweryfikowana** z powodu braku ofert INSTANT. Przy pierwszej takiej
ofercie porównać stan powiadomienia i outbox z wiadomością na Discordzie.
Nie ponawiać historycznych wysyłek.

Punktowe odczyty RAM wyniosły około 390 MiB dla backendu i 90 MiB dla
PostgreSQL, swap 0 MB. Nie prowadzono pomiaru ciągłego. PoetryStream
i PoetryApp zwróciły HTTP 200. Frontend Kicimondo przeszedł wewnętrzne
kontrole HTTP na porcie 8080. Nie zauważono negatywnego wpływu na inne aplikacje.

## Lokalna kopia PG17

16.12.2026 o 22:39 wykonano pg_dump w formacie custom (14 MB).
Zweryfikowano SHA-256 i spis przez `pg_restore --list`. W odizolowanym
kontenerze PG17 odtworzono cały schemat i dane, wszystkie rozszerzenia
i historię Flyway. Liczebności wszystkich kontrolowanych tabel zgadzały się
z produkcją. Próba nie obejmowała pierwotnych właścicieli ani ACL.
Kontener testowy usunięto, wcześniejsze kopie zachowano.

Przy kolejnych kopiach stosować [dotychczasową procedurę lokalną](../DEPLOYMENT.md#kopia-zapasowa-przed-zmianą-usług)
z bieżącym kontenerem PG17, osobnym katalogiem dla każdej kopii, kontrolą
SHA-256 i próbnym odtworzeniem poza produkcyjnym PGDATA. Zachować stare
kopie, PGDATA i materiały migracji. Kopia na NAS nie chroni przed utratą NAS.

## Odbiór 07C.4 na QNAP

**PASS - 16.12.2026, 23:02:10–23:02:15 CET.** Operator potwierdził
zgodność sumy SHA-256 produkcyjnego `deploy.sh` z wersją w repozytorium
oraz obrazu PostgreSQL z przypiętym digestem PG17. W obrębie sprawdzonych
ścieżek wyłącznie PostgreSQL WorkDone korzystał z bind mountu PGDATA.

Użytkownik SSH nie miał bezpośredniego dostępu do PGDATA (prawa `700`).
Skrypt odczytał `PG_VERSION` przez kontener. Polecenie `deploy.sh --check`
zakończyło się kodem 0 i zwróciło komunikat
`WorkDone configuration valid. PostgreSQL major 17 matches the data directory.`

Przed kontrolą i po niej oba kontenery miały identyczne ID i czasy
uruchomienia, zero restartów i stan `healthy`. Mounty i uprawnienia
pozostały bez zmian. Nie wykonano wdrożenia ani nie ingerowano w dane
produkcyjne. Wynik dotyczy wyłącznie odbioru na QNAP.

### Procedura kontroli

1. Z konta SSH bez dostępu do PGDATA potwierdź działanie WorkDone.
   Zapisz ID kontenerów, liczbę restartów i stan zdrowia. Przez Docker
   sprawdź, czy ID obrazu działającej bazy odpowiada przypiętemu digestowi
   [z 07C.2](07C2-results.md), a jedynym użytkownikiem katalogu PG17
   jest usługa `workdone/postgres-workdone` z bind mountem pod
   `/var/lib/postgresql/data`. Uwzględnij fizyczną ścieżkę i alias QNAP.
2. Z katalogu repozytorium użyj [ustawień działającej instalacji](../DEPLOYMENT.md#przełączenie-i-weryfikacja)
   (`WORKDONE_PROJECT_DIR`, `WORKDONE_ENV_FILE`, `WORKDONE_USE_PROXY`).
   Uruchom wyłącznie `sh infra/deploy.sh --check`. Gdy SSH nie może wejść
   do katalogu, skrypt weryfikuje usługę i mount, odczytuje zwykły plik
   `PG_VERSION` przez kontener i porównuje major z binariami obrazu.
3. Wymagaj kodu 0 i komunikatu
   `WorkDone configuration valid. PostgreSQL major 17 matches the data directory.`
   Potwierdź niezmienione ID, restarty, mounty, prawa i zdrowie usług.
   Zapisz czas i wynik bez sekretów. Przy rozbieżności przerwij odbiór,
   zachowaj diagnostykę i nie uruchamiaj aktualizacji ani inicjalizacji.
