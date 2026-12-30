# D&D Roleplay Prep

Веб-сервис для подготовки и настройки на отыгрыш персонажа перед сессиями D&D / НРИ: кампании и лор, карточки персонажей, режимы подготовки и голосовые этюды. Сейчас реализованы **этапы 1–4**: фундамент и контракты, кампании/лор/персонажи, «Шпаргалка», текстовые режимы подготовки («Блиц-настройка», «Задачки на отыгрыш», разбор транскрипта сцены), журнал AI-вызовов и голосовой контур «Этюд / Дилемма» (Gemini Live, AudioWorklet, WebSocket-стриминг).

## Стек

| Слой | Технологии |
| --- | --- |
| Бэкенд | Java 25 (HotSpot, Virtual Threads, Compact Object Headers, Leyden AOT Cache), Spring Boot 4.1, Spring Modulith 2.x, Spring Security 7, jOOQ 3.20, Flyway, Spring Session JDBC + Caffeine, springdoc OpenAPI 3.1 |
| БД | PostgreSQL 18 + pgvector 0.8.7 (образ `pgvector/pgvector:0.8.7-pg18`) |
| Фронтенд | React 19 + React Compiler, TypeScript, Vite 8 (Rolldown), Tailwind CSS v4, Base UI, TanStack Router / Query, React Hook Form + Zod, Orval v8 |
| Качество | JUnit 5 + Testcontainers, Biome, Vitest, Playwright |
| Инфраструктура | Multi-stage Dockerfiles (BuildKit, non-root), Compose (prod + dev), GitHub Actions → GHCR, Caddy на VPS |

## Структура репозитория

```
backend/                  Spring Boot приложение
  src/main/java/          модули (identity, campaign, character, prep, ai, shared)
  src/main/resources/     application*.yml, Flyway-миграции
  src/generated/jooq/     сгенерированный jOOQ-код (коммитится)
  src/codegen/            запуск jOOQ codegen на Testcontainers
  src/test/               интеграционные тесты (Testcontainers) и тесты границ модулей
frontend/                 SPA
  src/api/openapi.json    экспортированный контракт OpenAPI 3.1 (коммитится)
  src/api/generated/      Orval-клиент, модели и Zod-схемы (коммитится)
deploy/Caddyfile.example  пример конфигурации Caddy для VPS
compose.yaml              продакшен-контур (GHCR-образы + postgres)
compose.dev.yaml          локальная разработка (сборка из исходников, HMR, JDWP)
.env.example              пример переменных окружения
```

## Быстрый старт: всё в Docker

```bash
cp .env.example .env
docker compose -f compose.dev.yaml up --build
```

- Фронтенд с HMR: http://localhost:5173
- Бэкенд: http://localhost:8080 (health: `/actuator/health/readiness`, OpenAPI: `/api/v1/openapi.json`, Swagger UI: `/api/v1/docs`)
- В dev-профиле включён локальный вход (`APP_AUTH_DEV_LOGIN_ENABLED=true`): на странице `/login` введите идентификатор (например, `gm_alex`).
- Подготовка к игре доступна со страницы персонажа («Подготовка к игре») по адресу `/characters/{characterId}/prep?campaignId={campaignId}`: блиц-настройка, задачки на отыгрыш и разбор транскрипта сцены.
- Голосовая сцена «Этюд / Дилемма» открывается с главной, страницы персонажа или подготовки по адресу `/characters/{characterId}/voice?campaignId={campaignId}`; для запуска нужны `GEMINI_API_KEY`, микрофон и AudioWorklet в браузере.
- Без `GEMINI_API_KEY` AI-эндпоинты и голосовая сцена честно отвечают `503`, а ручные сценарии (транскрипт, список и статусы задачек, «Шпаргалка») продолжают работать.
- Vite проксирует `/api`, `/oauth2`, `/login/oauth2` и `/ws` на `backend:8080`, поэтому cookie сессии работают с того же origin.
- Только БД: `docker compose -f compose.dev.yaml up postgres` (порт `5432` проброшен для IDE / DB-клиента).

## Локальная разработка без Docker для приложения

Нужны JDK 25 (Gradle-плагин toolchain скачает его сам) и Node.js ≥ 22.18; Docker нужен для PostgreSQL и Testcontainers.

```bash
# 1. БД
docker compose -f compose.dev.yaml up -d postgres

# 2. Бэкенд (профиль dev, dev-login включён)
cd backend
./gradlew bootRun --args='--spring.profiles.active=dev'

# 3. Фронтенд (проксирует /api на 127.0.0.1:8080)
cd frontend
npm ci
npm run dev
```

## Контракты и кодогенерация

Поток: Flyway-миграции → jOOQ; контроллеры → OpenAPI 3.1 → Orval-клиент.

```bash
# jOOQ из реальных миграций (поднимает временный pgvector в Testcontainers)
cd backend && ./gradlew jooqCodegen

# Экспорт OpenAPI в ../frontend/src/api/openapi.json
cd backend && ./gradlew exportOpenApi

# Генерация клиента, моделей и Zod-схем
cd frontend && npm run api:gen
```

Сгенерированные `backend/src/generated/jooq`, `frontend/src/api/openapi.json` и `frontend/src/api/generated` коммитятся; CI проверяет отсутствие дрейфа.

## Проверки

```bash
# Бэкенд: юнит-тесты, границы Spring Modulith, интеграционные тесты на PostgreSQL 18 + pgvector
cd backend && ./gradlew check && ./gradlew bootJar

# Фронтенд
cd frontend
npm run lint        # Biome
npm run typecheck   # tsc --noEmit
npm test            # Vitest
npm run build       # Vite production build
npm run test:e2e    # Playwright (нужен запущенный стек)
```

## Аутентификация

- Stateful-сессия в cookie `DNDPREP_SESSION` (`HttpOnly`, `SameSite=Lax`, `Secure` в prod), Spring Session JDBC + read-through кэш Caffeine в памяти.
- CSRF: SPA-режим Spring Security — cookie `XSRF-TOKEN`, заголовок `X-XSRF-TOKEN` для изменяющих запросов (фронтенд добавляет его автоматически в `src/api/http-client.ts`).
- OAuth2: Google и Discord (включаются, когда заданы `GOOGLE_CLIENT_ID/SECRET`, `DISCORD_CLIENT_ID/SECRET`; callback `/login/oauth2/code/{registrationId}`).
- Dev-вход `POST /api/v1/auth/dev-login` доступен только при `APP_AUTH_DEV_LOGIN_ENABLED=true`; в продакшене принудительно выключен (`application-prod.yml`).
- WebSocket handshake проверяет заголовок `Origin` по списку `APP_ALLOWED_ORIGINS` (защита от CSWSH).

## Продакшен-развёртывание (VPS)

Сборка образов, тесты и публикация в GHCR выполняются только в CI. На VPS:

```bash
cp .env.example .env   # заполнить секреты, GHCR_OWNER, APP_PUBLIC_BASE_URL, APP_ALLOWED_ORIGINS
docker login ghcr.io
docker compose pull && docker compose up -d && docker image prune -f
```

Наружу на `127.0.0.1` проброшены только порты backend и frontend; TLS и маршрутизацию `/api/*`, `/ws/*` (с `flush_interval -1`), `/` выполняет хостовый Caddy — см. `deploy/Caddyfile.example`. Лимиты памяти рассчитаны на VPS 2 ГБ RAM: `postgres` 512m, `backend` 768m, `frontend` 32m.

## Переменные окружения

| Переменная | Назначение |
| --- | --- |
| `POSTGRES_DB`, `POSTGRES_USER`, `POSTGRES_PASSWORD`, `POSTGRES_PORT` | Параметры PostgreSQL |
| `BACKEND_PORT`, `FRONTEND_PORT`, `FRONTEND_PROD_PORT`, `BACKEND_DEBUG_PORT` | Локальные порты контейнеров (слушают `127.0.0.1`) |
| `APP_PUBLIC_BASE_URL`, `APP_ALLOWED_ORIGINS` | Публичный URL SPA и разрешённые Origin (CORS + WebSocket) |
| `APP_AUTH_DEV_LOGIN_ENABLED` | Локальный dev-вход (только для dev/test) |
| `APP_COOKIE_SECURE` | Флаг `Secure` у cookie сессии (в prod всегда `true`) |
| `GOOGLE_CLIENT_ID`, `GOOGLE_CLIENT_SECRET`, `DISCORD_CLIENT_ID`, `DISCORD_CLIENT_SECRET` | OAuth2-провайдеры |
| `GEMINI_API_KEY` | Ключ Gemini для текстовых режимов этапа 3 и голоса этапа 4 (без ключа AI-эндпоинты возвращают `503`) |
| `GEMINI_TEXT_MODEL` | Необязательная модель Gemini для текстовых операций (по умолчанию `gemini-2.5-flash`) |
| `GEMINI_LIVE_MODEL` | Необязательная модель Gemini Live для голосовой сцены (по умолчанию `gemini-3.8-live`) |
| `GHCR_OWNER`, `IMAGE_TAG` | Образы GHCR для `compose.yaml` |

## Статус этапов

- [x] **Этап 1 — фундамент, Docker и контракты:** монорепо, Docker/Compose, Flyway V1 + jOOQ, Session Auth (OAuth2 + dev-вход), OpenAPI → Orval, CI → GHCR, Caddy-пример.
- [x] **Этап 2 — доменное ядро и «Шпаргалка»:** кампании и лор, персонажи, гибридный поиск по лору, «Шпаргалка» с якорями и закреплённым лором.
- [x] **Этап 3 — текстовые режимы и DirectorAnalyzer:** `ContextAssembler`, версионируемые промпты, `ai_usage_ledger`, «Блиц-настройка», «Задачки на отыгрыш» (включая активные задачки на «Шпаргалке») и фоновый разбор транскрипта с дословными цитатами.
- [x] **Этап 4 — голосовой контур:** «Этюд / Дилемма» с Gemini Live, AudioWorklet и WebSocket-стримингом, переключение «Пауза / Совет режиссёра», перебивание, динамический лор, переподключение с resumption и разбор завершённой сцены. Ручная проверка с реальным `GEMINI_API_KEY` остаётся продуктовой проверкой владельца и не входит в CI.
