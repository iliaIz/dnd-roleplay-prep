---
status: accepted
verification: pending
date: 2026-12-29
---

# 0006. Устойчивость и учёт голосового контура: backpressure, перебивание, resumption и ledger

## Context & Problem Statement
Голосовая сцена — долгоживущее соединение между браузером, Java-бэкендом и Gemini Live. Бэкенд работает на VPS с `mem_limit: 768m`, апстрим может отдавать звук быстрее, чем клиент его воспроизводит, пользователь может перебить режиссёра, а Google Live API может прислать `goAway` или оборвать соединение. Нужно ограничить память и задержку, прозрачно переживать переподключения и учесть каждый вызов Gemini в `ai.ai_usage_ledger` (где уже есть `audio_seconds` и типы `LIVE_SCENE`/`LORE_LOOKUP`), не создавая новых таблиц.

## Decision
- **Backpressure.** На каждую активную сессию — по одному `ArrayBlockingQueue` на 50 аудиокадров (1 секунда) в каждом направлении. При переполнении дропается самый старый аудиокадр; управляющие JSON-события не дропаются никогда.
- **Перебивание.** Сигнал `interrupted` от Gemini очищает исходящую аудио-очередь и отправляет клиенту `{"type":"barge_in"}`; клиентский jitter buffer (80 мс, 4 кадра) мгновенно сбрасывает воспроизведение. Клиент не инициирует перебивание сам — его определяет VAD Gemini.
- **Session resumption.** `sessionResumptionUpdate` сохраняет handle и флаг `resumable`. При `goAway` бэкенд проактивно переподключается к Gemini с handle до истечения `timeLeft` (бесшовная подмена соединения после `setupComplete`); при обрыве апстрима (детектируется явными коллбэками `onClose`/`onError` в `JdkGeminiLiveTransport`, см. ADR 0005) — до 3 переподключений с handle и backoff 250/500/1000 мс, клиентское соединение не разрывается. Если handle отсутствует или `resumable=false`, используется тот же retry-бюджет с повторной отправкой актуального `systemInstruction` (текущий режим + блок найденного лора). После исчерпания попыток — `session_status:error`, закрытие клиента с кодом `1011`.
- **Ledger.** Одна строка `LIVE_SCENE` на клиентскую сессию при закрытии: `SUCCESS` для `end_scene`, `CANCELLED` при закрытии клиентом, `ERROR` при сбое апстрима; `audio_seconds` — суммарные секунды реально отправленного вверх PCM16 16 кГц аудио (`bytes / 32000.0`, без отброшенных очередью и невалидных `1003` кадров), `input_tokens`/`output_tokens` — из `promptTokenCount`/`responseTokenCount` последнего `usageMetadata` (Gemini Live API), `latency_ms` — время от старта connect до `setupComplete` (или до сбоя первого подключения), `metadata={schema_version:1, character_id, resumptions, skipped_analysis}`. Переподключения не создают новых строк `LIVE_SCENE`; при отказе WS-старта из-за пропавшего `GEMINI_API_KEY` строка не пишется. Каждый вызов инструмента — отдельная строка `LORE_LOOKUP` (`recordVoiceLoreLookup`, отдельно от `recordLoreLookup` этапов 2–3, чтобы не менять `lore-search-v1` и `prep_session_id=NULL`), `status=SUCCESS|ERROR|CANCELLED`.
- **Динамический лор.** В `setup.tools` объявляется функция `lookup_lore(query)`. На `toolCall` сервер напрямую вызывает существующий `campaign.LoreSearchPort` в пределах кампании и владельца с `queryEmbedding=null` (FTS + TRGM, RRF `k=60`, без обращения к `EmbeddingGateway` ради низкой задержки и ровно одной строки `LORE_LOOKUP` на tool call), берёт top-3 записи, учитывает `toolCallCancellation` (отменённые вызовы не отправляют ответ и пишутся как `CANCELLED`), отвечает модели через `toolResponse` краткими сниппетами и отправляет `contextUpdate` с обновлённым `systemInstruction`: базовый контекст + блок найденного лора (без дублей по `entryId`, лимит ≤1200 символов). При возврате `COACH → ACTOR` блок найденного лора восстанавливается.
- **Транскрипт.** Живой транскрипт копится в памяти (последовательные фрагменты одной роли сливаются в одну реплику с безопасным лимитом 200 реплик и 4000 символов на реплику для совместимости с контрактом `prep_sessions`) и отдаётся клиенту событиями `transcript_delta`; на `end_scene` (если есть хотя бы одна непустая реплика — иначе см. ADR 0005) или закрытии WS одной транзакцией пишется в `prep_sessions.transcript` (PLAYER — input-транскрипция, DIRECTOR — output). Дедупликация защищает от повтора реплик при переподключении апстрима. Падение процесса до закрытия теряет незавершённый транскрипт.

## Verification & Guardrail
- Test Seam (pending): `GeminiStubServer` с loopback RFC 6455 `ServerSocket` WS-сервером проверяет переполнение очереди (дроп старых кадров, сохранность control-событий), `interrupted` → `barge_in`, `goAway`/resumption без разрыва клиента, fallback без handle, 3 неудачных reconnect → `1011`, `lookup_lore` → `toolResponse` + `contextUpdate` с ограничением размера и дедупликацией, `toolCallCancellation`.
- Guardrail (pending): интеграционные тесты сверяют строки ledger (`LIVE_SCENE` одна на сессию, `LORE_LOOKUP` ровно одна на каждый tool call с `prep_session_id` и `character_id`, `audio_seconds`, `promptTokenCount`/`responseTokenCount`, статусы `SUCCESS`/`CANCELLED`/`ERROR`, `metadata.resumptions`/`skipped_analysis`, отсутствие строк без ключа).
- Guardrail (pending): тест проверяет, что при отключении до `end_scene` транскрипт сохранён, статус `ACTIVE`/`PAUSED` (не `ANALYZING`), Outbox-событие не опубликовано.

## Consequences
- **Positive**: ограниченная память и задержка при медленном клиенте/апстриме; перебивание без накопленной задержки; прозрачное для пользователя переподключение к Gemini; полный учёт вызовов без новых таблиц и миграций.
- **Trade-offs / Negatives**: при переполнении теряются старые аудиокадры (это осознанный выбор в пользу задержки); при падении процесса незавершённый транскрипт теряется; reconnect-логика повышает сложность `LiveVoiceGateway` и тестового стаба.
- **Сознательно отложено**: сохранение аудио, оффлайн-расшифровка, клиентский ручной `barge_in`, несколько параллельных голосовых сессий.

## Considered & Rejected Alternatives
- **Без ограничения входящей очереди?** Отклонено: рост памяти и задержки при медленном апстриме, риск OOM на VPS 2 ГБ.
- **Новая строка ledger на каждое переподключение?** Отклонено: раздувает ledger и требует агрегации; количество переподключений фиксируется в metadata.
- **Только `sendToolResponse` без `sendContextUpdate`?** Отклонено: не выполняет требование подкачки лора в system instruction.
- **Сохранять транскрипт после каждого `turnComplete`?** Отклонено: лишние записи и усложнение согласования с Outbox; выбран вариант с сохранением при завершении.
- **Повторный вызов модели/ретраи без handle?** Отклонено: создаёт новую сцену вместо продолжения и дублирует ledger-строки.
