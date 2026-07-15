# e2e_v2 — Playwright (концепция «постоянного регресса»)

Браузерный e2e-сюит **рядом** со старым `e2e/` (старый не трогается — базовая линия).
Цель — надёжная регрессионная сетка, которая бегает на каждом PR и блокирует мерж.
Принципы — независимые сценарии, «мир» через реальный API, локаторы по `data-testid`,
ассерты на API ground truth (см. «Три слоя» и «Принципы» ниже).

**Текущий статус: 12 сценариев, все зелёные (~1.0m serial), CI подключён.**

## Три слоя

1. **«Мир» через API** (`fixtures/api-world.ts`) — композируемый идемпотентный `World`-билдер:
   `withUser / withProject / withSubagent / importFlow / launchRun / waitForGate / submitHumanInput / listArtifacts …`.
   Реальные эндпоинты, **никаких инъекций в БД**. Порядок зависимостей
   (team → users → project → catalog → flow → run) живёт в композиции методов, **не в очерёдности тестов**.
2. **Page Objects** (`pages/`) — бизнес-глаголы (`approve()`, `takeOver()`, `chooseTeam()` …) поверх
   **`data-testid`**. Вся завязка на AntD-разметку — в одном файле `lib/antd.ts`; bump antd ломает хелпер, а не сюит.
3. **Сценарии** (`tests/`) — независимые, каждый сам строит свой срез мира; браузер открывается
   только там, где UI — суть; ассерты — на **API ground truth** (`expect.poll` на `GET /api/runs/{id}` и т.п.).

## Принципы (почему так)

- **Независимость важнее нарарратива.** Каждый `test()` зелёный/запускаемый сам по себе — нет
  каскадных фейлов, видны все провалы за прогон, любой сценарий можно grep'нуть и пустить на PR.
- **UI только там, где он тестируется.** Setup мира — через API (быстро, детерминированно);
  не ведём браузер через 6 экранов ради одного гейта.
- **`data-testid` вместо AntD-CSS/`.first()`.** Стабильный бизнес-контракт локаторов.
- **Глаголы = бизнес, не механика.** `gateConsole.approve()` вместо `click('.ant-drawer button')`.
- **`@fast`-тег** отмечает детерминированный subset для per-PR (`npm run fast`).

## Сценарии (10, все ✅)

| Поверхность | test | Что доказывает |
|---|---|---|
| gates | `gate-approval` (@fast) | Approve на human_approval → run completed |
| gates | `gate-takeover` (@fast) | Human Takeover → run.status = human_takeover |
| gates | `gate-human-input` (@fast) | Заполнение опросника в UI двигает ран к human_approval |
| gates | `gate-rbac-inbox` (@fast) | PRODUCT_OWNER видит свой гейт, admin — нет (role-scoped inbox) |
| runtime | `flow-happy-journey` (@fast) | smoke-flow: input(UI) → approve(UI) → completed (сквозной) |
| runtime | `run-artifacts` (@fast) | Артефакты run'а доходят до страницы Artifacts |
| catalog | `catalog-lifecycle` (@fast) | Publication pipeline: draft vs published отражены в каталоге |
| catalog | `catalog-search` (@fast) | Серверный поиск фильтрует карточки каталога |
| admin | `admin-team-and-users` (@fast) | Команда и пользователь создаются в UI |
| admin | `admin-project-from-key` (@fast) | Проект из URL репо создаётся и пригоден для запуска |

## Матрица покрытия — функциональность → тест

Обратный взгляд: какая **функциональность** платформы и каким сценарием она доказывается.

| Функциональность | Проверяется в | Что именно утверждается |
|---|---|---|
| Запуск рана по flow (runtime) | `flow-happy-journey`, все `gate-*` | smoke-flow исполняется, ран доходит до гейтов |
| AI-нода: исполнение кодинг-агента | `ai-stub-agent` | ai-нода выполняется стаб claude-агентом (профиль `e2e`) и ран доходит до `terminal` (`completed`) |
| Гейт `human_input`: опросник в UI | `gate-human-input`, `flow-happy-journey` | заполнение динамической формы → ран уходит на `human_approval` |
| Гейт `human_input`: сабмит артефакта (API) | `gate-approval`, `gate-takeover`, `run-artifacts` | артефакт опросника сохраняется, ран продвигается дальше |
| Гейт `human_approval`: Approve | `gate-approval`, `flow-happy-journey` | run → `completed` |
| Гейт `human_approval`: Human Takeover | `gate-takeover` | run → `human_takeover`, рейл переключается на «End Takeover» |
| Гейт `human_approval`: Rework | `gate-rework` | rework (комментарий на 3 строки + на целый файл) перезапускает ai-ноду (attempt 2), повторный approve → `completed` |
| RBAC: role-scoped gate inbox | `gate-rbac-inbox` | PRODUCT_OWNER видит свой гейт, admin без team-роли — нет |
| Артефакты рана (аудит выполнения) | `run-artifacts` | артефакт есть в API (`GET /runs/{id}/artifacts`) и рендерится на странице Artifacts |
| Каталог: publication pipeline | `catalog-lifecycle` | `publish=true`→`published`, `publish=false`→`draft`; бейдж статуса в каталоге |
| Каталог: серверный поиск | `catalog-search` | LIKE-фильтр по `name/subagent_id/team_code` режет карточки; сброс возвращает все |
| Админка: команды | `admin-team-and-users` | команда создаётся в UI и подтверждается в API |
| Админка: пользователи + роли | `admin-team-and-users` | пользователь с `team_role` создаётся и виден в UI |
| Проекты: создание из URL репозитория | `admin-project-from-key` | проект создаётся в UI и пригоден для запуска (доходит до гейта) |
| Сквозной путь оператора | `flow-happy-journey` | input(UI) → approve(UI) → `completed`, один ран |

**Что НЕ покрывается (осознанные пробелы / блокеры):**

- **AI-нода (реальный агент)** — путь исполнения покрыт стаб claude-агентом (`ai-stub-agent`, профиль `e2e`: materialize → запуск команды → `on_success`), но реальный вызов CLI кодинг-агента, шаг-саммари и динамическая маршрутизация не проверяются.
- **Flow-authoring UI** (редактирование YAML/flow в Monaco) — намеренно не сделано (большая поверхность, риск flake).
- **Benchmark (A/B)** — нет сценариев.
- **Command-нода** — проходит только транзитно (внутри smoke-flow), без отдельного ассерта.

## CI (постоянный регресс)

В `.github/workflows/ci.yml` добавлен job **`e2e-v2`** (поверх существующих `backend`/`frontend`/legacy `e2e`):

- **push в долгоживущие ветки + pull_request** — гоняет `@fast`-subset (весь сюит сейчас `@fast`). Это и есть регресс-гейт на мерж.
- **`schedule` (ночь, UTC 03:17)** и **`workflow_dispatch` с `e2e_v2_full=true`** — полный прогон (без grep-фильтра); структурно готов для будущих «тяжёлых» `@nightly`-сценариев.
- Поднимает H2-бэкенд + vite preview на раннере, ждёт стенд через `e2e_v2/scripts/wait-for.sh`, гоняет Playwright.
- На провал грузит `e2e-v2-playwright-report` + логи стэнда (`backend.log`, `preview.log`).

Локально то же самое: `npm run fast`.

## AntD Select: почему `lib/antd.js` (накопленные грабли)

Выбор option в AntD Select в этом приложении — нетривиален; всё это инкапсулировано в
`chooseAntSelectOption()` (используется `AdminUsersPage.choose`, `ProjectsPage.chooseTeam`):

1. **`[role=option]` имеет `width:0`** (rc-virtual-list) — Playwright его не кликает по actionability.
   Кликаем внутренний `.ant-select-item-option-content` (реальная ширина).
2. **Несколько дропдаунов «открыты» одновременно** (соседний Select ещё догнивает в `ant-slide-up-leave`)
   → strict-mode violation. Привязываем дропдаун к **этому** Select-у через
   `input[role=combobox].aria-controls` → `id` списка опций → `.ant-select-dropdown:has([id=…])`.
3. **Виртуализация длинных списков**: off-screen option'ы не в DOM. Команды не удаляются (нет DELETE-эндпоинта),
   поэтому список команд растёт от прогона к прогону — `chooseAntSelectOption` скроллит
   `.rc-virtual-list-holder`, пока целевой option не попадёт в окно рендера, затем кликает.

## Устойчивость к загрязнению стенда

Персистентный дев-стенд копит тестовые данные (команды/пользователи/проекты/run'ы/гейты).
Сюит сознательно сделан **устойчивым к накоплению**, а не полагается на зачистку (DELETE у
команд нет; удаление users/projects несёт FK-риск и избыточно — CI гоняется на свежей БД):

- **Select-ы** — виртуализация-safe picker (выше).
- **Gates-inbox** агрегирует гейты команды+роли и пагинируется по 15 → перед ассертом фильтруем
  поиском по `run_id` (`gates-inbox-search`), тогда целевая строка всегда в выдаче.
- **Каталог** сортируется newest-first → свежие фикстурные правила всегда в первой странице.

## Параллелизм

Дизайн независим (`fullyParallel`-ready), но в `playwright.config.js` оставлен **serial**:
при `--workers=2` все 10 зелёные, однако на in-process H2 всплывает тайминговый flake
(rbac-inbox не успевает отразить гейт под конкуренцией за БД). Для детерминированного
регресс-гейта важнее надёжность, чем ~15s; `workers:N` оправдан на изолированном/PG-бэкенде.

## Структура

```
e2e_v2/
  package.json / package-lock.json   playwright.config.js   global-setup.js (API-only login)
  fixtures/api-world.js              # World-билдер (порядок зависимостей — тут)
  lib/antd.js                        # AntD Select-хелпер (3 грабли — см. выше)
  pages/                             # Page Objects (data-testid)
  tests/                             # 12 независимых сценариев
```

## Запуск

Простой путь — одна команда поднимает изолированный стенд (backend H2 на профиле `e2e`
+ frontend preview с прокси `/api`), ждёт готовность, гоняет Playwright и гасит стенд:

```bash
cd e2e_v2 && npm install && npx playwright install --with-deps chromium
./scripts/run-local.sh                       # весь сюит (be :18080, fe :14173)
./scripts/run-local.sh -- tests/gate-rework  # один сценарий
./scripts/run-local.sh --skip-build          # переиспользовать готовый frontend/dist
./scripts/run-local.sh --help                # порты, --keep-up, параллельные --instance
```

Или вручную (стенд на дефолтных портах :8080/:4173):

```bash
# 1. backend (H2, профиль e2e — активирует стаб claude-агента):
cd backend && SPRING_PROFILES_ACTIVE=e2e ./gradlew bootRun
# 2. frontend preview:
cd frontend && npm run build && npm run preview   # :4173
# 3. сюит:
cd e2e_v2 && npx playwright test                 # все сценарии
```

`global-setup.ts` логинится через реальную страницу `/#/login` в браузере (chromium) и пишет
`storageState.json`. Переменные: `E2E_BASE_URL`, `E2E_USER/PASSWORD`, `E2E_STORAGE_STATE`.

## Что НЕ делаем (намеренно)

- Не трогаем старый `e2e/` — он остаётся базовой линией.
- Не инжектим сущности в БД (мир — только через реальный API).
- Не связываем сценарии runtime-цепочкой (порядок зависимостей — в композиции `World`).
- Не гоняем Monaco-редактор RuleEditor/SkillEditor через Playwright (тяжёлая surface, высокий риск flake);
  publication-pipeline покрыт end-to-end сценарием `catalog-lifecycle` (API-driven draft→published→каталог).
