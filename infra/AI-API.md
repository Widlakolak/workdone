# Administracja AI

Wszystkie trasy mają prefiks `/api/admin/ai`. Wymagają nagłówka
`X-WorkDone-Owner-Token` i zwracają `Cache-Control: no-store`. Brak lub
błędny token daje 401. Odczyty działają bez profilu eksperymentalnego
i przy zerowym limicie prób. Nie tworzą kont, nie odzyskują rezerwacji
i nie odpytują dostawców. Awaria dostępu do danych daje 503.

```sh
printf 'X-WorkDone-Owner-Token: %s\n' "$WORKDONE_OWNER_TOKEN" |
  curl -fsS --header @- "$WORKDONE_BASE_URL/api/admin/ai/status"
```

## Widoki

| GET | Znaczenie |
| --- | --- |
| `/status` | `experimentActive` informuje o profilu, `maxAttempts` to efektywny limit przebiegu. Dla Groq, Gemini, OpenRouter i OpenAI odczytuję `enabled`, `configurationComplete`, `noCostConfirmed`, model, pozycję od 1, tryb puli, koniec przerwy, kwarantannę i `unavailableReasons`. |
| `/budgets` | `asOf` jest wspólnym momentem odczytu. Każda poprawnie zdefiniowana polityka budżetu ma własne `limits` i `usage`. Pula `ACCOUNT` obejmuje wszystkie modele konta raz. Przy konflikcie trybu z bazą dostaję `POOLING_CONFLICT` i brak wyliczenia. |
| `/cache` | Liczniki klientów bieżącego procesu w `process` oraz trwały stan `postgres`. |
| `/attempts` | Strona historii rezerwacji i rozliczeń, także bez powiązania z cache. |
| `/unresolved` | Wysłane próby `SENDING` i `UNKNOWN`, także po administracyjnym zwolnieniu. Przy powiązanej rezerwacji widzę `cacheKey`, `validUntil` i możliwość zwolnienia `releasable`. |

`configurationComplete` sprawdza parametry połączenia i politykę budżetu.
`noCostConfirmed` jest moją deklaracją. `apiAvailability=UNVERIFIED` oznacza,
że nie potwierdziłem dostępności usługi przez ten odczyt. Pozycja może być
pusta, jeśli pominąłem dostawcę w kolejności. Błędna kolejność wyłącza
wybór klienta. Kwarantanna trwa do restartu, a cooldown obowiązuje do czasu
zapisanego w bazie. Przy braku polityki nie wyliczam puli. Historię nadal
mogę odczytać.

### Dostęp do modelu

W `providers` wybieram wpis po `provider`. O kolejności decyduje `position`.
Stan lokalny odczytuję bez sprawdzania DNS ani API dostawcy.

| Pole | Znaczenie |
| --- | --- |
| `noCostVerifiedAt`, `noCostValidUntil` | Początek i wyłączny koniec potwierdzenia w UTC. Niepoprawna lub brakująca data daje pustą wartość. |
| `paidOveragesBlocked`, `noCostValid` | Deklaracja blokady opłat i wynik lokalnej kontroli powiązania, dat, połączenia i polityki budżetu. Sprawdzam także `accessBlock` i pozostałe przyczyny odmowy. |
| `model`, `approvedModel` | Bieżący i zatwierdzony identyfikator po kontroli bezpieczeństwa. Różnica blokuje konfigurację. |
| `routingPolicy` | `direct-v1`, `free-only-v1`, `INVALID` albo `UNCONFIGURED`. Nawet poprawne ustawienia OpenRouter mają w produkcji przeszkodę `FREE_ROUTING_UNVERIFIED`. |
| `accessBlock` | Trwała blokada. `reason` wskazuje przyczynę, `scope` zakres ACCOUNT lub MODEL, `blockedAt` czas rozliczenia. Puste pole oznacza brak wykrytej blokady dla wyliczonej polityki. |
| `limitsAvailable` | W co najmniej jednym trybie skanu budżet pozwala zarezerwować jeden token. Wartość nie przesądza o dostępności konta ani miejsca na cały POST. |

W `unavailableReasons` rozróżniam m.in. `INVALID_CONFIRMATION_TIME`,
`NO_COST_EXPIRED`, `NO_COST_BINDING_MISMATCH`, `OVERAGES_UNCONFIRMED`,
`INVALID_ROUTING` oraz [błędy trwałe](MATCHING.md#05c4---zgodność-dostawców).
Po restarcie `quarantined=false` może współistnieć z blokadą w bazie.
[Nowe potwierdzenie](DEPLOYMENT.md#ponowne-potwierdzenie-dostępu-ai)
wprowadzam w konfiguracji. Trasa zwalniania nierozstrzygniętych prób
ma osobne zastosowanie. API nie zwraca klucza, aliasu konta, powiązania,
adresu endpointu ani surowej odpowiedzi.

### Limity i rozliczenie

W `limits` pola `rpm`, `rpd`, `tpm`, `tpd` oznaczają limity prób i tokenów
w ruchomej minucie i dobie. `automaticDaily` oraz `manualDaily` są dodatkowymi
limitami we wspólnej dobie. W `usage` odczytuję następujące wartości.

| Pola | Interpretacja |
| --- | --- |
| `minute`, `daily`, `automatic`, `manual` | Liczba prób obciążających okna. Obejmuje rezerwacje bez potwierdzenia przyjęcia żądania przez dostawcę. |
| `usedMinute`, `usedDaily` | Rozliczone tokeny z odpowiedzi dostawcy. |
| `reservedMinute`, `reservedDaily` | Tokeny obciążające okno według szacunku przy braku rozliczenia. |
| `remainingMinute`, `remainingDaily`, `remainingAutomatic`, `remainingManual` | Wolne miejsca w poszczególnych limitach prób. |
| `remainingTokensMinute`, `remainingTokensDaily` | Tokeny po uwzględnieniu obu rodzajów obciążenia. |
| `statesDaily`, `cooldownUntil` | Liczebność stanów w ostatnich 24 h i koniec aktywnej przerwy. |

`automaticDenial` i `manualDenial` pokazują pierwszą przeszkodę budżetową
dla minimalnej rezerwacji jednego tokena. Brak odmowy nie gwarantuje miejsca
na pełne żądanie. Skan sprawdzi wielkość wejścia i limit przebiegu.
`financialCost=UNKNOWN` oznacza brak zweryfikowanego cennika.
[Semantyka okien i rozliczenia](PERSISTENCE.md#budżet-ai-od-v19)

### Cache

Dla każdego utworzonego klienta `startedAt` rozpoczyna okres pomiaru.
Restart zeruje liczniki. Pusta mapa oznacza brak klientów. W `counts`
widzę `CACHE_HIT`, `CACHE_MISS`, `CACHE_EXPIRED`, `CACHE_IN_FLIGHT`,
`CACHE_UNRESOLVED`, `CACHE_ERROR` i `INPUT_REJECTED`. `avoidedHttp` obejmuje
tylko trafienia. `truncated` liczy obcięcia, a `saved` udane zapisy.
`hitRate` to ułamek od 0 do 1. Dzielę `CACHE_HIT` przez
`hitRateDenominator = CACHE_HIT + CACHE_MISS + CACHE_EXPIRED`.
Przy zerowym mianowniku wynik to `null`.

W PostgreSQL zliczam oddzielnie ważne i wygasłe wyniki (`currentResults`,
`expiredResults`), aktywne rezerwacje (`activeLeases`), wygasłe rezerwacje
z nierozstrzygniętą wysyłką (`unresolvedLocks`) i pozostałe wygasłe
rezerwacje (`abandonedLeases`). To stan w chwili odczytu.

### Historia i filtry

Dla obu list domyślny `limit` wynosi 20, dopuszczam 1-100. Wyniki w `items`
sortuję malejąco po `reservedAt` i UUID. W kolejnym żądaniu przekazuję
`before` równe `nextBefore` i te same filtry. Pusty kursor kończy listę.
Stan próby może się zmienić między odczytami.

`GET /attempts` przyjmuje opcjonalnie `provider` (GROQ, OPENAI, GEMINI, OPENROUTER),
`model` (dokładny identyfikator), `state` (RESERVED, SENDING, SUCCESS, ERROR,
UNKNOWN), `scanType` (AUTOMATIC, MANUAL) oraz czasy ISO 8601. Przedział
obejmuje rezerwacje od `from` włącznie do `to` wyłącznie. Przykładowy filtr
to `?provider=GROQ&scanType=MANUAL&from=2026-01-01T00:00:00Z&limit=10`.
Błędny zakres, typ lub rozmiar strony daje 400.

`reservedTokens` zachowuje pierwotny szacunek również po rozliczeniu.
Gdy istnieje `actualTokens`, liczę tylko tę wartość. `failure` podaje kod
błędu lub stan sprzed odzyskania. `releasedAt` wskazuje decyzję administracyjną.
Odmowa przed rezerwacją nie dopisuje próby. Powodów pominięć szukam także
w [raporcie przebiegu](MATCHING.md#05c3---diagnostyka-przebiegu).

## Zwolnienie jednej blokady

Najpierw sprawdzam w panelu dostawcy, czy żądanie mogło zostać przyjęte.
Zwalniam blokadę tylko po świadomej akceptacji ryzyka powtórnego żądania.
Pobieram aktualny wpis z `/unresolved`. Dla `releasable=true` używam
`POST /api/admin/ai/unresolved/{attemptId}/release` i `Content-Type: application/json`.
UUID w ścieżce i treści musi pochodzić z tej samej próby. Poniższe dane są syntetyczne.

```json
{
  "confirmed": true,
  "expectedAttemptId": "bf3da12b-f0ca-449a-8bce-caa38d815b65",
  "expectedCacheKey": "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
  "reason": "Sprawdziłem historię w panelu dostawcy i akceptuję ryzyko ponowienia."
}
```

Wymagam niepustego uzasadnienia do 500 znaków bez znaków sterujących.
Nie wpisuję tam danych osobowych ani sekretów. Treść do 4096 bajtów.
Przekroczenie rozmiaru daje 413, wadliwa decyzja 400. Przy niezgodnym UUID,
zmianie klucza, aktywnej wysyłce, rozliczeniu lub powtórzeniu otrzymuję 409.
Wtedy ponownie sprawdzam stan. Sukces daje 204 bez treści. Operacja
[zapisuje decyzję](PERSISTENCE.md#audyt-decyzji-od-v21), nie wykonuje HTTP,
nie uruchamia skanu i nie zwraca budżetu.
