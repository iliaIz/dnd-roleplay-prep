---
status: accepted
verification: pending
date: 2026-12-29
---

# 0005. REST-first голосовая сессия и сырой WebSocket-транспорт

## Context & Problem Statement
Этап 4 добавляет голосовой режим «Этюд / Дилемма»: браузер отправляет микрофонный звук и получает ответ режиссёра в реальном времени через Gemini Live. В репозитории уже есть cookie-сессия, CSRF для REST, `WebSocketOriginHandshakeInterceptor` (пока не подключён), проксирование `/ws` в Vite и Caddy, таблица `prep.prep_sessions` с режимом `LIVE_SCENE` и статусами `ACTIVE`/`PAUSED`/`ANALYZING`/`COMPLETED`/`FAILED`, а также `google-genai` 2.6.0 с `async.live.connect`. Нужно выбрать точку создания сессии, транспорт, владельца модуля и способ передать завершённую сцену в существующий Outbox-разбор без миграций и без дублирования проверок доступа.

## Decision
- **Жизненный цикл сессии — REST-first.** `POST /api/v1/campaigns/{campaignId}/characters/{characterId}/prep-sessions/live-scene/voice` создаёт `PrepSession` (`mode=LIVE_SCENE`, `status=ACTIVE`, `promptVersion=live_scene_v1`) и возвращает `201`. Затем клиент открывает raw WebSocket `/ws/voice/{sessionId}`. При handshake Spring Security требует аутентифицированную cookie-сессию, `WebSocketOriginHandshakeInterceptor` проверяет `Origin` (CSWSH), после чего сервер проверяет владельца, режим и статус сессии: чужая/несуществующая — `404`, не `ACTIVE` — `409`. CSRF на GET-upgrade не применяется; защита строится на Origin и `SameSite=Lax`.
- **Транспорт.** Сырые бинарные WS-фреймы — PCM16 little-endian mono: вверх 16 кГц, вниз 24 кГц, кадры по 20 мс (640 и 960 байт). Управляющие события — текстовые JSON-фреймы с полем `type` и camelCase-полями: клиент → сервер `mode_switch`, `end_scene`; сервер → клиент `session_status`, `transcript_delta`, `barge_in`, `mode_switch`. Невалидный бинарный фрейм закрывает соединение с кодом `1003`; неизвестное управляющее событие игнорируется с warning-логом.
- **Завершение.** На `end_scene` сервер сохраняет накопленный транскрипт одной транзакцией, переводит сессию в `ANALYZING` и публикует существующее событие `PrepSessionAnalysisRequested` в Outbox. Аварийное закрытие WS сохраняет транскрипт и оставляет сессию `ACTIVE`/`PAUSED`, не запуская разбор. Отдельный REST-вызов `analyze` фронтенду после `end_scene` не нужен.
- **Промпты и контекст.** Версионируемые артефакты `live_scene_v1.md` (режим актёра, `promptVersion=live_scene_v1`) и `coach_pause_v1.md` (режим «Пауза / Совет режиссёра» через `sendContextUpdate`). `ContextAssembler` переиспользуется без изменений; модель задаётся опциональной env `GEMINI_LIVE_MODEL` с дефолтом `gemini-3.8-live`, ключ — общий `GEMINI_API_KEY`.
- **Модульные границы.** `ai` владеет `/ws/voice`, `LiveVoiceGateway`, промптами и ledger; `prep` владеет созданием голосовой сессии, сохранением транскрипта и публикацией события разбора; `WebSocketOriginHandshakeInterceptor` выносится в публичный API модуля `identity` и регистрируется в `ai`. `SecurityConfig` и остальные части `identity` не меняются.

## Verification & Guardrail
- Test Seam (pending): `@SpringBootTest(RANDOM_PORT)` + raw WebSocket-клиент против `/ws/voice/{sessionId}`, реальная session cookie и Origin, Testcontainers PostgreSQL 18 + pgvector, `GeminiStubServer` с WS-режимом Gemini Live (setup, аудио, транскрипты, toolCall, interrupted, goAway/resumption); без внутренних моков.
- Guardrail (pending): отказ handshake при чужом Origin — `403`, без сессии — `401`, чужая сессия — `404`, не-`ACTIVE` — `409`.
- Guardrail (pending): отсутствие `GEMINI_API_KEY` даёт `503` на создание голосовой сессии и не создаёт строку ledger.
- Guardrail (pending): текстовые эндпоинты этапа 3 и существующие тесты остаются без изменений.

## Consequences
- **Positive**: ownership- и validation-проверки переиспользуют REST-слой; нет миграций (`LIVE_SCENE` уже существует); сессия адресуема по id и переживает перезагрузку страницы; единый Outbox-разбор для текста и голоса.
- **Trade-offs / Negatives**: завершение WS и запуск разбора завязано на явное `end_scene`; при обрыве до `end_scene` пользователь должен заново запустить сцену или разбор; raw WS не имеет встроенного CSRF-заголовка и требует строгой проверки Origin.
- **Сознательно отложено**: хранение аудио, выбор голоса/модели в UI, несколько одновременных голосовых сессий, WebSocket без REST-создания.

## Considered & Rejected Alternatives
- **WS-only создание сессии по query-параметрам?** Отклонено: ownership-проверки уезжают в WS-слой, а случайный обрыв запускает разбор.
- **REST-first с отдельным вызовом `POST .../analyze` после `end_scene`?** Отклонено: появляется окно, в котором сессия завершена, а разбор не запущен.
- **Отдельный модуль `voice`?** Отклонено: добавляет новый модуль и порты поверх AI-шлюза без выигрыша для доменных границ.
- **Хранить голосовые сессии в отдельной таблице?** Отклонено: `prep.prep_sessions` уже покрывает транскрипт, статусы и разбор; разделение по `promptVersion` достаточно.
- **Передавать звук через STOMP/JSON base64?** Отклонено: лишний оверхед и не соответствует требованию сырых бинарных фреймов PCM16.
