---
status: accepted
verification: pending
date: 2026-12-29
---

# 0005. REST-first голосовая сессия, raw WebSocket-транспорт и JDK WebSocket-клиент к Gemini Live

## Context & Problem Statement
Этап 4 добавляет голосовой режим «Этюд / Дилемма»: браузер отправляет микрофонный звук и получает ответ режиссёра в реальном времени через Gemini Live. В репозитории уже есть cookie-сессия, CSRF для REST, `WebSocketOriginHandshakeInterceptor` (пока в `identity.internal` и не подключён), проксирование `/ws` в Vite и Caddy, таблица `prep.prep_sessions` с режимом `LIVE_SCENE` и статусами `ACTIVE`/`PAUSED`/`ANALYZING`/`COMPLETED`/`FAILED`, а также `google-genai` 2.6.0.

Проверка байткода `google-genai` 2.6.0 выявила три ограничения `AsyncLive`:
1. `AsyncLive.getWebSocketUri` жёстко зашивает схему `wss://` (игнорируя `http://` → `ws://`), а `Client.Builder` не позволяет подменить `OkHttpClient`/`SSLSocketFactory`.
2. `AsyncSession` не предоставляет коллбэков `onClose`/`onError`: после `setupComplete` (`sessionFuture.isDone()`) `GenAiWebSocketClient.onClosed` и `onFailure` лишь логируют событие и возвращаются, а `send(String)` отбрасывает `boolean`-результат `okhttp3.WebSocket.send(...)`.
3. `AsyncLive.mergeHttpOptions` отклоняет `timeout` и `retryOptions` в `LiveConnectConfig.httpOptions`, поэтому `Client` текстового шлюза нельзя переиспользовать.

Нужно выбрать точку создания сессии, браузерный и апстрим-транспорт, владельца модуля, поведение на пустом транскрипте и способ передать завершённую сцену в существующий Outbox-разбор без миграций и без дублирования проверок доступа.

## Decision
- **Жизненный цикл сессии — REST-first.** `POST /api/v1/campaigns/{campaignId}/characters/{characterId}/prep-sessions/live-scene/voice` проверяет доступность ключа Gemini (`503` до вставки) и создаёт `PrepSession` (`mode=LIVE_SCENE`, `status=ACTIVE`, `promptVersion=live_scene_v1`) с кодом `201`. Существующий текстовый `createLiveScene` (`post_scene_director_v1`) не меняется. Затем клиент открывает raw WebSocket `/ws/voice/{sessionId}`. При handshake Spring Security требует аутентифицированную cookie-сессию (`401`), `WebSocketOriginHandshakeInterceptor` проверяет `Origin` (`403`, CSWSH), после чего сервер проверяет владельца, режим и статус сессии: чужая/несуществующая — `404`, не `ACTIVE` (включая `PAUSED` после обрыва в режиме коуча) или не голосовая (`mode != LIVE_SCENE` или `promptVersion != live_scene_v1`) — `409`. Не более одной активной WS-сессии на `sessionId` и на пользователя (`409`). CSRF на GET-upgrade не применяется; защита строится на Origin и `SameSite=Lax`.
- **Браузерный транспорт.** Сырые бинарные WS-фреймы — PCM16 little-endian mono: вверх 16 кГц, вниз 24 кГц, кадры по 20 мс (640 и 960 байт). Управляющие события — текстовые JSON-фреймы с полем `type` и camelCase-полями: клиент → сервер `mode_switch`, `end_scene`; сервер → клиент `session_status`, `transcript_delta`, `barge_in`, `mode_switch`. Невалидный бинарный фрейм закрывает соединение с кодом `1003`; неизвестное управляющее событие игнорируется с warning-логом. Так как браузерный `WebSocket` не раскрывает HTTP-коды `401/403/404/409` при отказе upgrade, структурированные ошибки UI берёт из REST, а сбой upgrade показывает понятным общим сообщением.
- **Апстрим-транспорт Gemini Live.** Внутри `ai.internal` апстрим изолируется за интерфейсом `GeminiLiveTransport` с реализацией `JdkGeminiLiveTransport` поверх стандартного **JDK 25 `java.net.http.HttpClient.newWebSocketBuilder()`** (без новых runtime-зависимостей, нативная совместимость с Virtual Threads, явные коллбэки `onOpen`/`onText`/`onClose`/`onError` и `CompletableFuture` на `sendText`). URL совпадает с Developer API `v1beta`: `/ws/google.ai.generativelanguage.{apiVersion}.GenerativeService.BidiGenerateContent` (`https://` → `wss://`, `http://` → `ws://`), заголовок аутентификации — `x-goog-api-key`. `AsyncLive` на горячем пути не вызывается; DTO `google-genai` 2.6.0 допустимо переиспользовать только там, где сериализуемый JSON подтверждён контрактными тестами.
- **Завершение.** На `end_scene` с непустым транскриптом (≥1 непустой реплики после слияния последовательных фрагментов одной роли) сервер одной транзакцией сохраняет транскрипт, переводит сессию в `ANALYZING` и публикует существующее событие `PrepSessionAnalysisRequested` в Outbox; отдельный REST-вызов `analyze` фронтенду не нужен. На `end_scene` с пустым транскриптом `ANALYZING` и Outbox не запускаются (статус остаётся `ACTIVE`/`PAUSED`), соединение закрывается с `1000`, а фронтенд после `1000` запрашивает `GET .../prep-sessions/{sessionId}` и либо начинает поллинг разбора, либо честно сообщает, что реплики не распознаны. Аварийное закрытие WS сохраняет транскрипт и оставляет сессию `PAUSED` (если режим был `COACH`) или `ACTIVE`, не запуская разбор; такие сессии видны в истории `LIVE_SCENE` на странице подготовки для ручного запуска разбора, а новая голосовая сцена создаётся заново.
- **Промпты и контекст.** Версионируемые артефакты `live_scene_v1.md` (режим актёра, `promptVersion=live_scene_v1`) и `coach_pause_v1.md` (режим «Пауза / Совет режиссёра» через `contextUpdate`), оба длиной `≤1170` символов с учётом `ContextAssembler.INSTRUCTION_CAP=1200`. `ContextAssembler` переиспользуется без изменений; модель задаётся опциональной env `GEMINI_LIVE_MODEL` с дефолтом `gemini-3.8-live` (добавляется в `application.yml`, `compose.yaml`, `compose.dev.yaml`, `.env.example`, `README.md`), ключ — общий `GEMINI_API_KEY`.
- **Модульные границы.** `ai` владеет `/ws/voice`, `GeminiLiveTransport`, `LiveVoiceGateway`, промптами и ledger; `prep` владеет созданием голосовой сессии (`createVoiceScene`), сохранением транскрипта и публикацией события разбора; `WebSocketOriginHandshakeInterceptor` выносится в публичный API модуля `identity` и регистрируется в `ai`. `SecurityConfig` и остальные части `identity` не меняются.

## Verification & Guardrail
- Test Seam (pending): `@SpringBootTest(RANDOM_PORT)` + raw WebSocket-клиент против `/ws/voice/{sessionId}`, реальная session cookie и Origin, Testcontainers PostgreSQL 18 + pgvector, `GeminiStubServer` с отдельным loopback RFC 6455 `ServerSocket` WS-сервером (`ws://127.0.0.1:0`, проверка `x-goog-api-key`, `setup`, аудио, транскриптов, `toolCall`/`toolCallCancellation`, `interrupted`, `goAway`/resumption и обрыва TCP); без внутренних моков.
- Guardrail (pending): отказ handshake при чужом Origin — `403`, без сессии — `401`, чужая сессия — `404`, не-`ACTIVE`/повторное подключение — `409`.
- Guardrail (pending): отсутствие `GEMINI_API_KEY` даёт `503` на создание голосовой сессии и не создаёт строку `prep_sessions` или `ai_usage_ledger`.
- Guardrail (pending): `end_scene` с пустым транскриптом не переводит сессию в `ANALYZING` и не публикует событие в Outbox.
- Guardrail (pending): длины `live_scene_v1.md` и `coach_pause_v1.md` не превышают `ContextAssembler.INSTRUCTION_CAP` (без тихого усечения `…`).
- Guardrail (pending): текстовые эндпоинты этапа 3 и существующие тесты остаются без изменений.

## Consequences
- **Positive**: ownership- и validation-проверки переиспользуют REST-слой; нет миграций (`LIVE_SCENE` уже существует); `JdkGeminiLiveTransport` даёт надёжную детекцию обрыва и тестируется по чистому `ws://` без TLS-хаков и новых зависимостей; пустой транскрипт не жжёт токены Gemini; единый Outbox-разбор для текста и голоса.
- **Trade-offs / Negatives**: часть wire-JSON Gemini Live `BidiGenerateContent` формируется внутри `ai.internal` вместо вызова `AsyncLive` (риск дрейфа при изменении протокола Google — компенсируется контрактными тестами и ручной проверкой с реальным ключом); при обрыве до `end_scene` пользователь заново запускает сцену или запускает разбор вручную со страницы подготовки; raw WS не имеет встроенного CSRF-заголовка и требует строгой проверки Origin.
- **Сознательно отложено**: хранение аудио, выбор голоса/модели в UI, несколько одновременных голосовых сессий, возобновление `PAUSED`-сессии по WS, WebSocket без REST-создания.

## Considered & Rejected Alternatives
- **Использовать `google-genai` `AsyncLive.connect()` напрямую?** Отклонено после проверки байткода 2.6.0: жёсткий `wss://` без возможности подменить `OkHttpClient`/`SSLSocketFactory`, тихое проглатывание `onClosed`/`onFailure` после `setupComplete`, потеря результата `WebSocket.send()` — невозможно надёжно реализовать reconnect и loopback-тестирование.
- **Подключать OkHttp напрямую или добавлять новую WS-библиотеку?** Отклонено: транзитивная зависимость или новый runtime-артефакт при наличии стандартного JDK 25 `java.net.http.WebSocket`.
- **WS-only создание сессии по query-параметрам?** Отклонено: ownership-проверки уезжают в WS-слой, а случайный обрыв запускает разбор.
- **Отправлять пустой транскрипт в `ANALYZING` и полагаться на `PostSceneDirectorListener`?** Отклонено: `markAnalyzing` этапа 3 отвергает пустой транскрипт, а listener зря вызывает Gemini до провала проверки цитат.
- **REST-first с отдельным вызовом `POST .../analyze` после `end_scene`?** Отклонено: появляется окно, в котором сессия завершена, а разбор не запущен.
- **Отдельный модуль `voice`?** Отклонено: добавляет новый модуль и порты поверх AI-шлюза без выигрыша для доменных границ.
- **Хранить голосовые сессии в отдельной таблице?** Отклонено: `prep.prep_sessions` уже покрывает транскрипт, статусы и разбор; разделение по `promptVersion` достаточно.
- **Передавать звук через STOMP/JSON base64?** Отклонено: лишний оверхед и не соответствует требованию сырых бинарных фреймов PCM16.
