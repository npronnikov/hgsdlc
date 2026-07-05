# E2E Priority-1: дизайн (5 наборов)

Дата: 2026-07-05
Статус: одобрен к реализации

## Цель

Расширить браузерное E2E-покрытие пятью критическими сценариями, которые сейчас не покрыты. Все — детерминированные, **без реального кодинг-агента**, запускаются в том же опциональном `e2e`-job (ручной `workflow_dispatch`) на свежем H2.

## Контекст

Уже есть (предыдущая итерация): Playwright-harness (`e2e/`), `global-setup` (логин `admin/admin` → `storageState`), `wait-for.sh` health-poll, `suite-b-setup.js` (импорт flow → проект с локальным git-репо → запуск run через API), Suite A (auth) и Suite B (flow lifecycle + gate happy-path). Приложение на **HashRouter**, backend **без actuator**, каталог не авто-грузит flows из `docs/aidlc/flows`.

Разведанные факты (backend REST):
- Пользователи: `POST /api/admin/users` (`CreateUserRequest`); глобальные роли `ADMIN`/`FLOW_CONFIGURATOR`; командные `PRODUCT_OWNER`/`TEAM_MEMBER` (на команду/проект).
- Решения гейта (`RuntimeController`): `submit-input`, `approve`, `request-rework` (`on_rework`), `takeover/start`, `takeover/continue`, `ask`.
- Publication (`PublicationController`): для rules/skills/flows — `.../versions/{version}/approve|reject|retry`.
- `failure_node_id` обязан ссылаться на **terminal**-ноду (`FlowValidator`); в smoke-flow success и failure — один и тот же `terminal-done`.

## Решения (зафиксировано с пользователем)

| Вопрос | Решение |
|--------|---------|
| Rework/takeover без агента | Ассертим только **факт перехода / декорации**, без завершения (агент не строим) |
| Flow authoring | **Save + валидация**, без drag-drop ReactFlow |
| Упаковка | **Один spec/plan, 5 наборов** (общий harness) |
| Suite E (publication) | **Только rule** (skill — позже; pipeline идентичен) |

## Общая инфраструктура (дополнения к `e2e/`)

- **`e2e/fixtures/users.js`** — `createUserWithRole(request, {username, globalRole})`, `loginAs(username, password) → storageState`, `assignTeamRole(request, {projectId, username, teamRole})`. Точный механизм team-membership — мини-спайк (см. Suite C).
- **`e2e/fixtures/flows/fail-smoke.FLOW.yaml`** — детерминированная фикстура failure-path: command-нода с `exit 1`, `on_failure` → **отдельный** failure-терминал (отличный от success-терминала). Валидна по `FlowValidator` (failure_node — terminal).
- Переиспользуем `suite-b-setup.js` для импорта flow / создания проекта / запуска run.

## Пять наборов

Каждый набор — отдельный spec-файл в `e2e/tests/`. Существующие `auth.spec.js` и `flow-gate.spec.js` не трогаем.

### Suite C — RBAC по ролям (`e2e/tests/rbac-gate.spec.js`)
- **Setup:** создать `PRODUCT_OWNER`-пользователя на команде проекта; запустить smoke-flow через API (доходит до `human_input`-гейта, `assignee_role=PRODUCT_OWNER`).
- **C1 (позитив):** логин под PRODUCT_OWNER → в `/gates-inbox` **виден** его `human_input`-гейт → сабмит из инбокса → гейт закрыт.
- **C2 (негатив/контраст):** под `admin` тот же гейт в `/gates-inbox` **не виден** (role-фильтр инбокса), хотя действовать admin может через `/run-console` (уже покрыто Suite B). Демонстрирует, что инбокс именно role-scoped.

### Suite D — Gate rework + takeover (`e2e/tests/gate-actions.spec.js`)
На свежем запуске smoke-flow (admin, через `/run-console`):
- **D1 rework:** на гейте нажать Request Rework → ассерт, что run **перешёл** в rework/ai-ноду (`current_node_id` = ai-нода ИЛИ rework-статус) через `GET /api/runs/{id}`, и/или rework-декорации видны в гейте. Без агента — только факт перехода.
- **D2 takeover:** `takeover/start` из UI → ассерт старта takeover-сессии (изменение состояния гейта/кнопок). Мини-спайк: наблюдаемое состояние после старта.

### Suite E — Rule publication (`e2e/tests/publication.spec.js`)
- Создать **draft rule** (через `RuleController`/RuleEditor) → провести через publication (submit → `approve` в `PublicationController`) → ассерт смены `lifecycle_status` (draft → published/active).
- Мини-спайк: точный create+submit-flow rule и наблюдаемые статусы/эндпоинты.

### Suite F — Flow authoring, save + валидация (`e2e/tests/flow-authoring.spec.js`)
- **F1 (happy):** открыть FlowEditor, отредактировать валидный flow (через YAML/поля), Save → ассерт успешного сохранения (тост/статус/`GET`).
- **F2 (валидация):** сохранить/импортировать **невалидный** YAML (напр. `modifiable: true` на `produced_artifacts` command-ноды) → ассерт видимой ошибки валидации. Автоматизирует баг, найденный вручную в прошлой итерации.

### Suite G — Failure-path (`e2e/tests/failure-path.spec.js`)
- Импортировать `fail-smoke` flow (API) → запустить → command-нода падает → run уходит `on_failure` в failure-терминал → ассерт статуса `failed` / текущей ноды = failure-терминал через `GET /api/runs/{id}` (ground truth), и/или отражение в Run Console.

## Метод: мини-спайк перед каждым набором

Как в Task 4 предыдущей итерации: сначала на живом стенде выясняем точные endpoints/селекторы/наблюдаемые состояния, фиксируем в `e2e/fixtures/*-notes.md`, затем пишем тест. Спайки нужны для: team-membership (C), rework/takeover-состояние (D), rule publication-flow (E), save/validation-отклик FlowEditor (F), failed-статус и точная форма fail-flow (G).

## CI

Отдельных изменений в `ci.yml` не нужно — новые spec-файлы попадают в тот же опциональный `e2e`-job. Все наборы рассчитаны на свежий H2: создают своих пользователей / flow / проекты в setup идемпотентно.

## Осознанно вне скоупа (YAGNI)

- Полный rework/takeover **через агента**, AI-node execution, Benchmark A/B — требуют детерминированного мок-агента (Priority-2, отдельная итерация).
- Suite E skill-ветка (только rule сейчас).
- Полный drag-drop ReactFlow-авторинг.

## Открытые риски

- **Team-membership для Suite C:** механизм назначения `PRODUCT_OWNER` на команду проекта не подтверждён — мини-спайк обязателен; если назначение сложное, C может опереться на создание пользователя сразу с нужной командной ролью.
- **Наблюдаемость rework/takeover без агента (Suite D):** после перехода в ai-ноду без агента run может «повиснуть»/упасть — тест ассертит именно факт перехода, а не устойчивое конечное состояние; точную ассертируемую величину определит спайк.
- **FlowEditor save-путь (Suite F):** редактор сложный; спайк определит, есть ли доступ к YAML-режиму/валидации без drag-drop.
