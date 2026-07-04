# E2E-тесты: дизайн

Дата: 2026-07-04
Статус: одобрен к реализации

## Цель

Покрыть приложение end-to-end тестами, которые:
- гоняют **полный стек через реальный браузер** (Vite-фронт → живой backend → БД);
- запускаются автоматически в **GitHub Actions** на каждый PR и push в долгоживущие ветки;
- стабильны (без флейков) и не требуют платных вызовов кодинг-агента.

## Решения (зафиксировано с пользователем)

| Вопрос | Решение |
|--------|---------|
| Уровень E2E | Полный стек через браузер |
| Фреймворк | **Playwright** (`@playwright/test`) |
| БД в CI | **H2** (дефолтный профиль, backend стартует без Docker) |
| Расположение | Отдельный пакет `e2e/` в корне репозитория |
| Стенд фронта | `vite preview` (прод-сборка), не dev-сервер |
| CI | Отдельный job `e2e` в существующем `.github/workflows/ci.yml` |
| Первые тесты | Suite A (Auth & Navigation/RBAC) + Suite B (Flow lifecycle + Gate) |

## Почему Playwright

- Web-first assertions с авто-ожиданиями → меньше флейков без ручных `sleep`.
- Официальный CI-образ `mcr.microsoft.com/playwright` с предустановленными браузерами → быстрый и стабильный прогон.
- Встроенные trace/video/screenshot on-failure → отладка падений из артефактов GitHub.
- `globalSetup` + `storageState` → логин один раз, переиспользование сессии между тестами.

Живёт изолированно от unit/component-тестов (Vitest в `frontend/`), чтобы не смешивать зависимости и раннеры.

## Архитектура прогона в CI

Новый job `e2e` в `.github/workflows/ci.yml`, запускается **после** зелёных `backend` и `frontend` (`needs: [backend, frontend]`):

1. **Backend на H2**: `./gradlew bootRun` в фоне (дефолтный профиль). Ждать готовности через healthcheck-поллинг (`/actuator/health` или `/login`). Seed-пользователь `admin/admin` и seed-каталог создаются автоматически при старте.
2. **Фронт**: `npm ci && npm run build` в `frontend/`, затем `vite preview` на фиксированном порту с проксированием `/api` на backend (как в dev).
3. **Фикстура-flow**: перед прогоном убедиться, что `gate-workbench-smoke-test@1.0` доступен в каталоге (он детерминированный: `command` → `human_input` → `human_approval` → `terminal`, happy-path **без AI-агента**).
4. **Playwright**: `npx playwright test` против стенда (`baseURL` = адрес `vite preview`).
5. **Артефакты при падении**: заливать `e2e/playwright-report/` и трейсы (`retention-days: 7`).

### Ключевая находка

`gate-workbench-smoke-test` (уже есть в `docs/aidlc/flows/gate-workbench-smoke-test/1.0/`) — детерминированный flow, happy-path которого **не требует вызова Claude/Qwen**. Это идеальная готовая фикстура для теста жизненного цикла flow + гейтов без флейков и без платных вызовов.

## Структура репозитория

```
e2e/
  package.json            # @playwright/test изолированно от frontend
  playwright.config.js    # baseURL, reporters (list + html), trace: on-first-retry
  global-setup.js         # логин admin/admin → storageState.json
  fixtures/               # тестовые данные, ссылка на seed flow
  tests/
    auth.spec.js          # Suite A
    flow-gate.spec.js     # Suite B
```

## Первые тесты

### Suite A — Auth & Navigation/RBAC (фундамент)
- **A1**: логин `admin/admin` → редирект на Overview; неверный пароль → видимая ошибка.
- **A2**: логаут → возврат на `/login`; открытие защищённого маршрута без сессии → редирект на логин.
- **A3**: для роли (напр. `FLOW_CONFIGURATOR`) в меню видны/скрыты корректные разделы.

### Suite B — Flow lifecycle + Gate (ядро, на фикстуре)
- **B1**: запустить `gate-workbench-smoke-test` → run стартует, `command`-нода отрабатывает.
- **B2**: дойти до `human_input`-гейта в GatesInbox → заполнить форму → submit.
- **B3**: дойти до `human_approval` → **approve** → flow доходит до `terminal` (статус completed).

Suite B по сути автоматизирует существующий ручной smoke-сценарий этого flow.

## Актуализация CI по веткам (сопутствующая задача)

Ветки почищены/переименованы. Основная ветка — **`master`**. Канонический набор долгоживущих веток: **`master`, `bank`, `development`, `experimental`**. Единственный используемый CI — **GitHub Actions**.

- `.gitlab-ci.yml` — **удалён** как лишний (GitLab CI не используется).
- `.github/workflows/ci.yml` — **выполнено**: `push.branches` приведены к `[master, bank, development, experimental]` (убраны устаревшие `main`, `experimantal`, `codex/master`).

**E2E-job опциональный:** по умолчанию не запускается на push/PR. Триггерится вручную из GitHub Actions UI через `workflow_dispatch` (ручной запуск с флагом), чтобы не удлинять обычный CI и не зависеть от готовности E2E на старте.

## Осознанно НЕ в первой итерации (YAGNI)

- **Benchmark A/B** и **rework-ветка** с реальным AI-агентом — требуют мока агента, отдельная итерация.
- **Кросс-браузерность** — только Chromium на старте.
- **Postgres в CI** — H2 достаточно; переход на PG service-container позже, если поймаем SQL-расхождения.

## Открытые риски

- **Готовность backend**: нужен надёжный healthcheck-поллинг перед стартом Playwright (иначе гонка). Решается ожиданием `/actuator/health` в CI-шаге.
- **Изоляция состояния между тестами**: H2 in-memory пересоздаётся при рестарте процесса, но в рамках одного прогона состояние общее — тесты писать идемпотентно / с уникальными данными.
- **command-нода в CI**: выполняет shell (`set -e`, `cat > ...`) в workspace; требует сконфигурированного проекта/workspace. Детали bootstrap workspace — уточнить на этапе плана.
