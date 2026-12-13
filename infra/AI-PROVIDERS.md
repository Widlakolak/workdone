# Dostawcy AI przy budżecie 0 PLN

Stan sprawdzenia źródeł publicznych na 13 grudnia 2026 r. Nie sprawdzałem
kont, sald, kluczy ani dostępności modeli przez API. W tym środowisku
bezpośredni odczyt poniższych witryn dokumentacji i cenników zakończył się
HTTP 403 na serwerze pośredniczącym. Sprawdziłem dostępne oficjalne źródła
stron, SDK, przykłady i historię zmian na GitHubie. Przy każdej usłudze
podaję podstawę wniosku i zakres do ponownego sprawdzenia. Przykład w SDK
nie potwierdza bieżącej ceny ani uprawnień konta.

## Decyzja dla WorkDone

Wszystkie integracje pozostają wyłączone. Kolejność dla nowej konfiguracji
to Groq, Gemini, OpenRouter, OpenAI. Jawne `WORKDONE_OFFER_AI_ORDER`
ma pierwszeństwo. Można wskazać podzbiór. Nie zmieniam zapisanych ustawień.
Domyślnie `max-attempts=0`. Zasady aktywacji i wymagane limity opisuję
w [konfiguracji próby](../ReadME.md#konfiguracja-próby).

Przed próbą sprawdzam w panelu konkretny model i wersję, region, regulamin,
retencję, dostępne limity i ich wspólny zakres, czas resetu oraz inne aplikacje
na tym samym koncie. Sprawdzam techniczną blokadę opłat, automatyczne
doładowania, rozliczenia po przekroczeniu limitu i narzędzia. Alarm budżetowy,
saldo promocyjne ani zaznaczenie pola w WorkDone nie gwarantują zerowego kosztu.
Gdy brakuje pewnej blokady, pozostawiam klienta wyłączonego. Nie rozdzielam
wspólnej puli przez zmianę aliasu, klucza ani konta.

### Groq

- Do sprawdzenia przed użyciem są [limity](https://console.groq.com/docs/rate-limits),
  [katalog](https://console.groq.com/docs/models),
  [rozumowanie](https://console.groq.com/docs/reasoning)
  i [structured outputs](https://console.groq.com/docs/structured-outputs).
- [Historia Groq](https://github.com/groq/groq-changelog/blob/44b96be206f3004cb8fc18787f11ccab14e769df/CHANGELOG.md)
  opisuje Free Tier, wycofywanie modeli oraz obsługę rozumowania i schematów
  w GPT-OSS. Groq zgłasza też `model_terms_required`,
  `model_permission_blocked_org` i `model_permission_blocked_project`.
  Dla tych kodów blokuję model do sprawdzenia warunków lub uprawnień.
  [Kontrakt Chat Completions](https://github.com/groq/groq-python/blob/55066d94acca028c3cb74e050f2711b80ade6298/src/groq/types/chat/completion_create_params.py)
  wymienia `low`, `medium` i `high` dla GPT-OSS. Dla `openai/gpt-oss-20b`
  stosuję `low`, ścisły JSON Schema i `max_completion_tokens=256`.
  Bez przeglądarki, wykonywania kodu i dodatkowych wywołań.
- Nie potwierdziłem publicznego limitu dla konkretnego modelu. Zapowiedź
  10 RPM i 100 RPD od 14 grudnia w [historii etapu](MATCHING.md#etap-05c)
  pochodzi z powiadomienia. Propozycja lokalna 8/80, w tym 60 automatycznych
  i 20 ręcznych, wymaga weryfikacji tak samo jak TPM, TPD i zakres organizacji.

### Gemini Developer API

[Informacja o taryfach Google](https://github.com/google-gemini/gemini-cli/blob/main/docs/resources/quota-and-pricing.md)
i [warunki zależne od usługi](https://github.com/google-gemini/gemini-cli/blob/main/docs/resources/tos-privacy.md)
rozróżniają dostęp bezpłatny i płatny z kluczem API. Nie przenoszę limitów
CLI ani Vertex AI do WorkDone. Dla projektu i regionu ponownie sprawdzam
[cennik](https://ai.google.dev/gemini-api/docs/pricing),
[limity](https://ai.google.dev/gemini-api/docs/rate-limits) oraz
[warunki](https://ai.google.dev/gemini-api/docs/terms), w tym
[Unpaid Services](https://ai.google.dev/gemini-api/terms#unpaid-services).
Wymagam potwierdzenia zasad wykorzystania danych do ulepszania usług,
dostępu recenzentów i właściwych wyjątków regionalnych. Nie przyjmuję żadnej
liczby bezpłatnych żądań ani dostępności konkretnego modelu.

[SDK Google](https://github.com/googleapis/js-genai/blob/main/src/types.ts)
opisuje `generationConfig`, `thinkingConfig` i `responseJsonSchema`.
Profil zgodności `gemini-2.5-flash` używa `thinkingBudget=0` i JSON Schema.
Sprawdziłem [konfiguracje modeli Google](https://github.com/google-gemini/gemini-cli/blob/main/packages/core/src/config/defaultModelConfigs.ts)
i [testy SDK dla schematu](https://github.com/googleapis/js-genai/blob/main/test/system/node/client_test.ts).
Przed próbą potwierdzam, że ten wariant nadal istnieje i przyjmuje
[budżet myślenia](https://ai.google.dev/gemini-api/docs/thinking)
i [schemat](https://ai.google.dev/gemini-api/docs/structured-output).
Nie przenoszę tych parametrów na inne generacje. Wspólny limit generacji
to 256 tokenów. Ucięta odpowiedź nie daje wyniku.

### OpenAI

[Przykład kontroli wydatków OpenAI](https://github.com/openai/openai-cookbook/blob/main/articles/per_run_spending_controller_responses_api.md)
opisuje odrębne ceny tokenów i potrzebę aktualizacji stawek. Bieżących
[cen API](https://developers.openai.com/api/docs/pricing) nie potwierdziłem.
Nie zakładam darmowego API z tytułu subskrypcji ChatGPT. Pozostawiam OpenAI
wyłączone, również jako ostatni element kolejności.
[Przykład 429](https://github.com/openai/openai-cookbook/blob/main/examples/How_to_handle_rate_limits.ipynb)
zawiera kod `insufficient_quota`. Taki błąd wymaga ponownego potwierdzenia.

### OpenRouter

**Produkcja jest zablokowana w kodzie.** Nie wystarczy ustawić zmiennych.
Sprawdziłem źródła [dokumentacji](https://openrouter.ai/docs) w repozytorium
OpenRouter. [Wariant bezpłatny](https://github.com/OpenRouterTeam/docs/blob/main/guides/routing/model-variants/free.mdx)
wymaga sufiksu `:free`. Przed odbiorem trzeba sprawdzić [ceny](https://openrouter.ai/pricing),
[listę modeli](https://openrouter.ai/collections/free-models) i konkretny
endpoint wykonawcy. `openai/gpt-oss-20b:free` jest wyłącznie kandydatem.
Nie potwierdziłem jego obecności w katalogu.

[Publiczna tabela limitów](https://openrouter.ai/docs/api/reference/limits)
w [źródle strony](https://github.com/OpenRouterTeam/docs/blob/main/api_reference/limits.mdx)
podaje 20 RPM i 50 RPD bez zakupów. Tabela wskazuje 1000 RPD po zakupie
co najmniej 10 kredytów, z opisaną tolerancją progu. Ten wariant pomijam.
Licznik `free_model_daily_requests` dotyczy konta. Wymagam puli `ACCOUNT`.
Rozważam 15 RPM, 40 RPD łącznie, do 30 automatycznych i 10 ręcznych.
Nie ustawiam domyślnie tych wartości ani limitów tokenów.

Kontrakt testuję na lokalnej atrapie. Poza wspólną konfiguracją wymagam
`ZERO_PRICE_CONFIRMED=true`, `ROUTING_POLICY=free-only-v1`, jednego
`EXECUTOR` (slug) i dokładnego `RESPONSE_PROVIDER` (nazwa w wyniku).
Potwierdzenie wiąże oba identyfikatory. Przykładowy fragment POST do
`https://openrouter.ai/api/v1/chat/completions` używa fikcyjnych wartości.

```json
{
  "model": "fixture/approved:free",
  "max_tokens": 256,
  "provider": {
    "only": ["fixture"],
    "order": ["fixture"],
    "allow_fallbacks": false,
    "require_parameters": true,
    "max_price": {"prompt": 0, "completion": 0, "request": 0, "image": 0}
  },
  "tool_choice": "none",
  "plugins": [{"id": "web", "enabled": false}]
}
```

- [Routing](https://github.com/OpenRouterTeam/docs/blob/main/guides/routing/provider-selection.mdx)
  ogranicza wykonawcę i ceny. Dla tekstu zeruję cenę wejścia, wyjścia i żądania.
  Nie wysyłam obrazów, narzędzi, listy alternatywnych modeli ani wariantów
  `openrouter/free` i `openrouter/auto`. Nie zakładam, że ten filtr obejmuje
  osobno rozliczane dodatki lub wszystkie składniki ceny każdego endpointu.
- [Domyślne wtyczki](https://github.com/OpenRouterTeam/docs/blob/main/guides/features/plugins.mdx)
  mogą działać bez pola w żądaniu. Ustawienie organizacji „Prevent overrides”
  może uniemożliwić ich wyłączenie. [BYOK](https://github.com/OpenRouterTeam/docs/blob/main/guides/overview/auth/byok.mdx)
  może mieć pierwszeństwo także w obrębie wybranego wykonawcy.
  Nie znalazłem gwarancji odrzucenia przed wysyłką wszystkich takich tras
  w darmowej taryfie. Wymagam osobnego odbioru tych zabezpieczeń i braku BYOK.
- [Odpowiedź](https://github.com/OpenRouterTeam/docs/blob/main/api_reference/overview.mdx)
  musi zawierać zgodny model i wykonawcę oraz opcjonalne w API pola
  `usage.is_byok=false` i `usage.cost=0`. Brak potwierdzenia blokuje wynik.
  Kontrola po odpowiedzi nie cofnie ewentualnego obciążenia.
  [Kontrakt błędów](https://github.com/OpenRouterTeam/docs/blob/main/api_reference/errors-and-debugging.mdx)
  opisuje 402, budżety 403, 429 i niedostępne trasy 503.

## Semantyka

| Usługa i źródła | Warunki publiczne i ograniczenia |
| --- | --- |
| [Workers AI](https://developers.cloudflare.com/workers-ai/platform/pricing/) i [BGE-M3](https://developers.cloudflare.com/workers-ai/models/bge-m3/) | [Źródło cennika](https://github.com/cloudflare/cloudflare-docs/blob/production/src/content/docs/workers-ai/platform/pricing.mdx) podaje 10 000 Neurons dziennie z resetem o 00:00 UTC. Workers Free wymaga przejścia na Paid, by przekroczyć pulę. Na Paid nadwyżka kosztuje 0,011 USD za 1000 Neurons. [Karta modelu](https://github.com/cloudflare/cloudflare-docs/blob/production/src/content/workers-ai-models/bge-m3.json) podaje 0,0118 USD za milion tokenów wejścia. Przed benchmarkiem potwierdzam dostęp Free, przelicznik, zaokrąglenia i wspólne zużycie konta. |
| [Gemini Embeddings](https://github.com/google-gemini/cookbook/blob/main/quickstarts/Embeddings.ipynb) | Google pokazuje `gemini-embedding-001` i `gemini-embedding-2`. Dostęp i stawkę każdego modelu sprawdzam oddzielnie według warunków Gemini. |
| [Cohere](https://docs.cohere.com/docs/rate-limits) i [rozliczenia](https://docs.cohere.com/docs/how-does-cohere-pricing-work) | [Źródło limitów](https://github.com/cohere-ai/cohere-developer-experience/blob/main/fern/pages/going-to-production/rate-limits.mdx) podaje 1000 wywołań miesięcznie dla Trial, 2000 wejść tekstowych Embed/min i 10 żądań Rerank/min. [Warunki Trial](https://github.com/cohere-ai/cohere-developer-experience/blob/main/fern/pages/going-to-production/how-does-cohere-pricing-work.mdx) przewidują testy i prototypy. W produkcji Embed rozlicza tokeny, Rerank wyszukiwania. |
| [Hugging Face](https://huggingface.co/docs/inference-providers/pricing) | W [źródle cennika](https://github.com/huggingface/hub-docs/blob/main/docs/inference-providers/pricing.md) Free nie otrzymuje miesięcznych kredytów. Korzystam z lokalnych artefaktów po sprawdzeniu licencji. |
| [Mistral](https://docs.mistral.ai/admin/billing-usage/usage-limits) i OpenAI | Nie potwierdziłem stawek ani bezpłatnej puli. [SDK Mistral](https://github.com/mistralai/client-python) opisuje dostęp z kluczem. [Plan FREE](https://github.com/mistralai/client-python/blob/main/docs/models/getsubscriptionresponse.md) w odpowiedzi o subskrypcji dotyczy czatu. W obu przypadkach przed oceną wymagam osobnego potwierdzenia kosztów i uprawnień. |

[Plan 05B.1](EMBEDDINGS.md#05b1---external-semantic-providers-and-comparative-benchmark)
oraz [rozszerzenie budżetu](PERSISTENCE.md#przyszłe-jednostki-budżetu) pozostają pracą na później.
