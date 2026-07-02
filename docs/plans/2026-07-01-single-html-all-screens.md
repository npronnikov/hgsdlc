# Промпт: Single HTML — все экраны HGD SDLC (роль ADMIN)

Создай один самодостаточный HTML-файл (`hgd-screens.html`), который демонстрирует все экраны приложения **HGD SDLC Control Tower** для роли `ADMIN` — без бэкенда, без сборки, только CDN-библиотеки и хардкод-данные.

---

## Технический стек файла

- React 18 + ReactDOM через CDN
- Ant Design 5 (тёмная тема по умолчанию, переключатель light/dark)
- Babel Standalone для JSX прямо в `<script type="text/babel">`
- ReactFlow для Flow Editor
- Никаких fetch-запросов — всё на моковых объектах

---

## AppShell (обёртка всех экранов)

**Sider (боковое меню):**
- Логотип: блок с текстом `HG` (фиолетовый) + подписи `SDLC` и `Control Tower`
- По умолчанию collapsed (показывает только иконки + `HG`)
- Пункты меню сверху: Projects, Flows, Rules, Skills, Benchmark, Catalog Requests, Run Launch, Schedule Run, Runs
- Пункты снизу: Settings, Users (только ADMIN)
- Аватар с инициалами `AD` и дропдаун: Light/Dark theme, Logout

**Header:**
- Кнопка toggle sidebar
- Breadcrumbs: `SDLC / <название текущей страницы>`
- Правая зона header — пустой div `#hg-header-actions-root` (кнопки страниц порталятся туда)

---

## Экраны — список + detail

Каждый экран доступен через клик по меню или кнопку внутри другого экрана.

### Overview
- 4 метрики-карточки: Runs Today (12), Active Gates (3), Published Flows (8), Active Projects (5)
- Таблица последних 5 runs: run-id (сокращённый), flow, project, status (badge: running/done/failed), started

### Projects
- Таблица проектов (5 строк): name, repo (`github.com/org/repo`), created date
- Кнопки в строке: Autonomy (ведёт на `/projects/:id/autonomy`)
- Header action: кнопка `+ New Project`

### Projects / Autonomy Dashboard
- Страница для одного проекта: заголовок `<Project Name> — Autonomy`
- Карточка статуса автономии: enabled/disabled переключатель
- Таблица последних AI-runs по этому проекту

### Flows
- Карточный грид (не таблица): 6 карточек flows, каждая содержит:
  - Название flow, canonical name (`pr-review-flow@1.2`)
  - Badges: агент (claude/qwen), status (draft/published), scope (team/org)
  - Три-точечное меню: Edit, Run, Deprecate
- Фильтры над гридом: поиск по названию, выбор агента, выбор статуса
- Header action: кнопка `+ New Flow`

### Flow Editor — просмотр (isEditing=false)

**Layout: canvas слева (~70% ширины), правая панель справа (~30%)**

Canvas (ReactFlow):
- 4 ноды с разным визуальным стилем по kind:
  - `ai` — синяя рамка, иконка робота, текст "Claude Agent"
  - `command` — серая рамка, иконка терминала, текст "Run tests"
  - `human_approval` — жёлтая рамка, иконка пользователя, текст "Review PR"
  - `terminal` — красная рамка, текст "Stop"
- Рёбра между нодами, стрелки
- Кнопки управления canvas (zoom in/out, fit)

Правая панель: FlowMetaPanel:
- Поля: Flow ID, Title, Description, Coding agent, Version (select), Scope
- Кнопки в Header actions: `Edit`, `Create new version 1.1`

### Flow Editor — редактирование (isEditing=true)
- Canvas интерактивен: нода выделена
- Правая панель переключается на NodeEditPanel при выборе ноды:
  - Node kind (select: AI Executor / Shell Command / Human Input Gate / Human Approval Gate / Stop Flow)
  - Node ID, Label, Prompt (textarea — для ai-ноды)
- Панель добавления нод: кнопки `+ AI Executor`, `+ Shell Command`, `+ Human Input Gate`, `+ Human Approval Gate`, `+ Stop Flow`
- Header actions: `Save`, `Publish`
- Кнопка переключения YAML view

### Flow Editor — YAML view
- Вместо canvas — Monaco-подобный textarea с YAML-текстом flow
- Правая панель остаётся с метаданными

### Rules
- Карточный грид (аналог Flows): 6 карточек rules:
  - Название, ID (`code-quality-rule`), версия, агент, scope badge, lifecycle_status badge
  - Три-точечное меню: Edit, Deprecate
- Фильтры: поиск, агент, статус
- Header action: `+ New Rule`

### Rule Editor — просмотр (isEditing=false)

**Layout: левая карточка (editor-panel, ~65%) + правая карточка (rule-fields, ~35%)**

Левая карточка — только Preview pane:
- Надпись `Preview` (muted)
- Frontmatter блок (`---\ncoding_agent: claude\n---`) в серой pre-рамке
- Markdown body: заголовки, параграфы, bullet-lists

Правая карточка — Rule fields:
- Заголовок `Rule fields` + Version selector (`v1.2 · Published`)
- Поля (все disabled): Coding agent, Name, Description, ID Rule, Team code, Platform, Tags, Rule kind, Scope, Publication status
- Header actions: `Edit`, `Request publication` (или `Publish` для team scope), `Delete draft`

### Rule Editor — редактирование (isEditing=true)

Левая карточка — editor-split (два pane side-by-side):
- Левый pane: `Source` — Monaco editor с Markdown
- Правый pane: `Preview` — рендеренный HTML

Правая карточка — поля enabled для ввода.

Кнопки публикации открывают Modal "Request publication":
- Select "Version strategy": `Publish version -> 1.3` / `Breaking update (major) -> 2.0`

### Rule Editor — создание (новая rule)
- Правая карточка: вместо version selector — pill `new`
- Все поля пустые, enabled
- Header actions: `Save`

### Skills
- Аналог Rules-грида: 6 карточек skills с полями name, ID, версия, агент, skill_kind badge (analysis/code/review/refactor/qa/ops), scope

### Skill Editor — просмотр (isEditing=false)

**Layout: левая карточка (editor-panel, ~55%) + правая секция с двумя стековыми карточками (~45%)**

Левая карточка — Preview pane (аналог Rule Editor).

Правая секция — два блока:
1. **Files card** (верхняя): заголовок `Files` + кнопки (disabled) создать папку/файл/удалить
   - File tree: `SKILL.md` (выбран), папка `scripts/` → `run-tests.sh`, папка `templates/`
2. **Skill fields card** (нижняя): аналог Rule fields, но поля:
   - Coding agent*, Name*, ID Skill*, Description* (textarea 4 строки), Team code*, Scope*, Platform*, Tags, Skill kind*
   - Publication status (внизу)

### Skill Editor — редактирование (isEditing=true)
- Левая карточка: editor-split (Source + Preview)
- Files card: кнопки enabled; клик по `run-tests.sh` в дереве переключает редактор на содержимое этого файла (plain text, не markdown preview)
- Modals: "Create folder" (input: путь), "Create file" (input: путь)

### Skill Editor — создание
- Правая секция: version pill `new`; Files card показывает только `SKILL.md` в дереве; поля пустые

### Benchmark
- Таблица: Case ID, Project, Flow, Run A, Run B, Score diff, Status
- Кнопка `Open Lab` ведёт на Benchmark Lab

### Benchmark Lab
- Две колонки: Run A | Run B
- Каждая: карточка с run-id, статусом, агентом, timing
- Diff секция: список файлов с ±строками, метрики (lines added/removed)
- Кнопки: `Accept A`, `Accept B`, `Draw`

### Catalog Requests
- Таблица: ID request, Тип (flow/rule/skill), Название, Автор, Scope, Status (pending/approved/rejected), Created
- Кнопки строки: Approve, Reject

### Run Launch
- Форма: Select Flow (dropdown), Select Project (dropdown), Branch (input, placeholder `main`), Prompt (textarea, большой), кнопка `Launch Run`

### Schedule Run
- Форма создания: Flow, Project, Cron expression (input, placeholder `0 9 * * 1-5`), Label
- Таблица существующих расписаний: label, flow, cron, next run, status; кнопки Edit, Delete

### Runs (Run Console)

**Layout: левая панель-список + правая панель-детали**

Список runs (3+ записи):
- run-id (короткий), flow name, project, статус badge (running/done/failed), started
- Одна запись — статус `running` с прогресс-спиннером
- Клик на run выделяет, правая панель обновляется

Детальная панель (правая), вкладки:
- **Graph** — LiveGraph: ReactFlow граф с нодами, у текущей ноды анимация/highlight
- **Audit** — таблица шагов: timestamp, node, event, длительность
- **Artifacts** — список файлов: имя, тип, размер

### Gates Inbox
- Таблица pending gates: run-id, flow, тип (human_approval/human_input), created; кнопки `Open`, `Approve`, `Reject`

### Human Approval Gate
- Карточка: Run ID, Flow, описание задачи агента (текст)
- Diff-превью изменений (имитация)
- Кнопки: `Approve` (primary), `Reject` (danger) — при нажатии показывают textarea для комментария

### Human Input Gate
- Карточка: Run ID, Flow, вопрос агента
- Форма с полями из схемы: например, `target_branch` (input), `deploy_env` (select: dev/stage/prod)
- Кнопка `Submit`

### Audit Runtime
- Таблица шагов выполнения run: timestamp, node ID, event type, payload (коллапсируемый JSON), duration ms

### Audit Agent
- Лог сообщений агента: чередование `[PROMPT]` и `[RESPONSE]` блоков с фиксированным шрифтом, прокрутка

### Audit Review
- Левая панель: список изменённых файлов (ChangedFilesList): `src/service/UserService.java (+12 -3)`
- Правая панель: diff-вьюер: строки с `+` зелёные, `-` красные

### Artifacts
- Таблица артефактов run: filename, type (patch/log/report), size (KB), кнопка `Download`

### Delta Summary
- Markdown-страница: `## Summary of Changes\n...` — описание что изменил агент в кодовой базе

### Users (ADMIN only)
- Таблица пользователей: username, email, roles (badges), created date
- Кнопки строки: Edit roles (открывает Modal с мультиселектом ролей: ADMIN/FLOW_CONFIGURATOR/TECH_APPROVER/PRODUCT_OWNER)
- Header action: `+ New User`

### Settings
- Форма: Default agent (select: claude/qwen/gigacode/codex), Workspace path (input), API key (input type=password с маскировкой)
- Кнопка `Save`

---

## Данные для моков (реалистичные)

**Flows:** `pr-review-flow`, `deploy-pipeline`, `code-quality-check`, `requirements-sync`, `security-scan`, `release-notes`

**Rules:** `code-quality-rule`, `architecture-guard`, `security-baseline`, `api-contract-rule`, `test-coverage-rule`, `docs-standard`

**Skills:** `update-requirements`, `generate-tests`, `code-review-skill`, `refactor-module`, `analyze-perf`, `deploy-ops`

**Projects:** `backend-monolith`, `mobile-app`, `data-pipeline`, `frontend-portal`, `infra-as-code`

**Runs:** `run-2c4f8a` (done), `run-7b3e91` (running), `run-1a9d44` (failed)

---

## UX-детали обязательные

- Переключение между экранами только через меню или кнопки навигации — **без hash-роутера**, просто `useState` для `currentScreen`
- Sidebar collapsed по умолчанию, toggle по кнопке в header
- Flow Editor и Rule/Skill Editor показывают **viewing mode** по умолчанию; кнопка Edit в header переключает в editing mode
- Кнопки Save/Launch/Approve/Reject показывают `antd message.success(...)` — без реального действия
- Модальные окна (Request publication, Create folder, Edit roles) открываются и закрываются
- Тёмная тема Ant Design по умолчанию; переключатель в дропдауне аватара меняет тему

---

Результат: один `hgd-screens.html`, открываемый в браузере без сервера. По умолчанию показывает Overview с полным AppShell.
