# 07C.2 — przełączenie produkcji na PostgreSQL 17

**GO — przełączenie i odbiór startowy zakończone 15.12.2026 o 00:31 CET.**
Późniejszy [odbiór 07C.3 był warunkowy](07C3-results.md). Nie jest to odbiór jakości HNSW.

## Wdrożone wersje i zakres

| Element | Przed | Po |
|---|---|---|
| PostgreSQL | 15.4 | 17.10 |
| pgvector | 0.5.1 | 0.8.2 |
| Flyway | V18 | V24 (24/24) |
| Backend | `2a0ea0c38411b25f1ca2550e8fc6cf4f02e399d3` | `be75e31a13e8ab82c9df5d7bb0dbb9ccbf602c03` |

Użyto [przypiętych obrazów 07C.1A](07C1A.md), nie tagu latest.
PG17: `pgvector/pgvector@sha256:feb68f4f15446397d8cac7f4fe48fe4586de83160d1fc48b46283312d1a33966`.
Backend: `ghcr.io/widlakolak/workdone/backend@sha256:9739d6e8d2c05010bd6074baed441561ff395bd6965e841ca87d11d5357fc6b8`.
Po scaleniu [PR #44](https://github.com/Widlakolak/workdone/pull/44)
pozostawiono ten sam wcześniej odebrany obraz, a nie obraz kolejnej rewizji.
[Celowana regresja PG17/V24](https://github.com/Widlakolak/workdone/actions/runs/49404229183)
i [regresja PG15](https://github.com/Widlakolak/workdone/actions/runs/49404245956)
zakończyły się sukcesem. Lokalny test rzeczywistej inferencji LEGACY na
syntetycznych danych i przypiętym obrazie także przeszedł; nie oznacza to
jeszcze zakończonego produkcyjnego skanu po zmianie wersji.

## Przebieg na TS-451

Czasy CET: tryb serwisowy od 14.12.2026 23:30:43, przywrócenie
callbacku 15.12.2026 00:30:31 (59 min 48 s), odczyt Status w Discordzie
o 00:31. Początkowe okno 60 min zostało przedłużone decyzją operatora
do 01:00, ponieważ przed startem produkcyjnym nie pozostała planowana
rezerwa 15 min na rollback.

| Kontrola | Wynik |
|---|---|
| Zamrożenie PG15 | Backend zatrzymany, zero sesji pozostałych klientów; 14.12 22:32:58.764393 UTC, LSN `0/B9A6828` |
| Finalny dump | 13016 KiB, 18 s, SHA-256 i TOC zweryfikowane; druga zgodna kopia na tym samym wolumenie |
| Restore i Flyway | 23 s + 20 s; pusty restore.diff, V19–V24 zgodne, rozliczone oczekiwane zmiany schematu |
| Role i ACL | Porównanie zgodne; rola aplikacji, właściciel bazy, reguły HBA i uprawnienia zachowane |
| Autentykacja | Poprawne hasło zaakceptowane z osobnego kontenera w sieci bazodanowej, błędne odrzucone |
| Odbiór izolowany | Healthy po 125 s; Flyway, VectorStore, NoOpTaskScheduler, JDBC, 6 odczytów API i 3 odmowy anonimowego dostępu; migawki i katalog zgodne |
| Start produkcyjny | Healthy po 130 s; 6 odczytów API, dispatcher aktywny, LEGACY, 0 błędów w skanowanych logach; migawki przed/po identyczne |
| Ingress | nginx -t i reload poprawne; health z nginx UP; publiczny niepodpisany POST zmienił odpowiedź 503 na oczekiwane 401 |
| Discord | Rzeczywista podpisana akcja Status zwróciła prywatny raport o 00:31 |
| Pozostałe aplikacje | PoetryApp, PoetryStream, Kicimondo: HTTP 200 w sprawdzonych punktach, bez wykrytych restartów |

## Integralność i powiadomienia

| Dane | Zamrożone PG15 i PG17 po migracji |
|---|---:|
| job_offers | 1140 |
| offer_content_revision | 1470 |
| offer_lifecycle | 1140 |
| vector_store | 4112 |
| embedding_cache | 2006 |

Porównano liczebności, hasze, sekwencje i stany. Dla `offer_lifecycle`
porównano pierwotne kolumny (1140 wierszy, zgodny SHA-256); nowa kolumna
`outbox_eligible` jest false dla wszystkich historycznych ofert. Stany
przetwarzania: FILTERED 562, PROCESSED 413, UNKNOWN 165.
Stany powiadomień: LEGACY_SENT 97, NOT_SENT 877, UNKNOWN 166.
Outbox był pusty przed i po uruchomieniu dispatchera. Historycznych
UNKNOWN nie przeniesiono do kolejki, nie ponawiano ich wysyłki.
Status Discord pokazuje 0 potwierdzonych wiadomości **w nowym outboxie**,
nie oznacza to utraty historycznych dostaw. Brak danych o skanie i digest
od startu procesu jest oczekiwany.

## Konfiguracja i zasoby

- Produkcyjny Compose w dotychczasowym katalogu wdrożeniowym wskazuje
  nowy PGDATA 17. Obie usługi mają restart unless-stopped. PG15 i jego
  obraz zachowano, nie używają go działające kontenery. Baza ma wyłącznie
  wewnętrzną sieć, bez publikowanych portów; backend ma dodatkowo sieć
  aplikacji i istniejącą sieć reverse proxy. Profil zamontowany read-only.
- LEGACY, zatwierdzony profil, konfiguracja 1, progi 70/90/60/40,
  Jooble, Jobicy, Remotive i We Work Remotely. Ingestion co dwie godziny
  w Europe/Warsaw, digest globalny wyłączony. Płatne AI, eksperyment AI
  (limit 0), pozostałe źródła i semantyka pozostają wyłączone.
- Dispatcher V22 włączony świadomie, aby zachować dostawę nowych
  powiadomień INSTANT; nie ma backfillu historycznych ofert.
- Odbiór izolowany: 51 próbek, minimum dostępnego RAM 4237076 KiB,
  brak aktywności swapu i OOM; końcowe zużycie PG 75,84 MiB / 384 MiB,
  backend 321,6 MiB / 640 MiB. Po starcie produkcyjnym PG 75,84 MiB,
  backend 314,2 MiB. Pomiary punktowe, nie maksimum z całej stabilizacji.

## Odstępstwa i zachowane materiały

- Pierwszy test hasła przez loopback nie był miarodajny (lokalne trust).
  Powtórzenie z osobnego kontenera potwierdziło SCRAM; HBA bez zmian.
- Pierwszy izolowany start osiągnął healthy po 124 s, ale brakowało
  logu INFO inicjalizacji VectorStore przy root WARN. Backend zatrzymano,
  potwierdzono brak zmian danych/katalogu i powtórzono odbiór z dodatkowym
  override logowania oraz health start_period 210 s. Wynik PASS.
- Kontrola zewnętrznej sieci wymagała rozwiązania identyfikatora Docker
  do nazwy. Wszystkie trzy oczekiwane sieci potwierdzono przed startem.
- `deploy.sh --check` nie przeszedł z użytkownika SSH: brak dostępu do
  katalogu PGDATA. Zamiast zmieniać uprawnienia, potwierdzono wersję
  PG_VERSION, obraz, mount, izolację i zgodność danych przez Docker.
  To pozostaje ograniczeniem kolejnych wdrożeń.
- Prywatne raporty pozostają na QNAP w sesji 07C.2: finalny dump,
  `source.tsv`, `restored.tsv`, `migrated.tsv`, `cutover-ready.tsv`,
  `production-pg17.tsv`, `offline-before.tsv`, `offline-after.tsv`,
  porównania katalogu, `before-live-start.tsv`, `after-live-start.tsv`,
  `production-canonical.sha256`, `live-activation-started.utc`,
  `live-backend.ok`, `ingress-restored.utc`, logi zasobów i kopie
  konfiguracji. Nie publikować sekretów, dumpów ani prywatnych danych.
  Druga kopia dumpa nie zastępuje niezależnej kopii poza QNAP.

## 07C.3 — plan stabilizacji z dnia przełączenia

Poniżej stan z 15.12. [Wyniki z 16.12 i dalsze kontrole](07C3-results.md).

Przez co najmniej 24 h od wznowienia pracy obserwować kolejne automatyczne
cykle; pierwszy planowany 15.12.2026 o 02:00 CET. Nie wymuszać ponownej
wysyłki historii. Odbiór wymaga rzeczywistych wyników, nie samego upływu czasu.

- [ ] Sprawdzić ukończenie automatycznych skanów, wyniki dostawców,
  nowe oferty i rewizje, scoring LEGACY, cache, kolejkę i brak nieuzgodnionych
  zmian w historycznych danych.
- [ ] Potwierdzić dostawę rzeczywistego nowego powiadomienia, jeśli pojawi
  się kwalifikująca oferta; przy braku takiej oferty test dostawy pozostaje
  nierozstrzygnięty. Uzgodnić UNKNOWN/DEAD_LETTER i nie ponawiać w ciemno.
  Nie aktywować digestu tylko na potrzeby stabilizacji.
- [ ] Obserwować zdrowie kontenerów, błędy, CPU, RAM, swap i restarty oraz
  responsywność pozostałych aplikacji. Uzgodnić przyrosty z migawką startową.
- [ ] Wykonać i zweryfikować nową kopię PG17 na QNAP. Zachować stare PGDATA,
  obrazy i raporty. Kopia poza QNAP nie jest wymaganiem odbioru; kopie lokalne
  nie zabezpieczają przed utratą całego NAS.
- Po stabilizacji wykonać tylko niezbędne prace 07C.4: poprawkę `deploy.sh --check`
  bez osłabiania praw PGDATA oraz domyślne CI PG17. [Dalsza roadmapa](../ROADMAP.md).

Obowiązuje [rollback po wznowieniu zapisów](README.md#rollback): od
`live-activation-started.utc` nie wracać bezpośrednio do PG15. Preferować
naprawę/restore PG17; ewentualny powrót PG15 wymaga pełnego uzgodnienia
danych V24 → V18 i skutków zewnętrznych. Próba odtworzenia PG15 z dumpa
została wcześniej zaliczona, faktycznego cofnięcia przełączenia nie wykonano.

07C.1B pozostaje NO-GO w zakresie jakości HNSW; indeksy i historyczne
embeddingi pozostawiono bez ręcznego przebudowywania lub usuwania.
