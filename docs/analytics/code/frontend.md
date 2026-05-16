# Frontend — документация кодовой базы

> Статус: актуально на 2026-05-16. Охватывает весь код в `frontend/src/`.

---

## 1. Технологический стек

| Библиотека | Версия | Назначение |
|---|---|---|
| `react` | 18.2 | UI-фреймворк |
| `react-dom` | 18.2 | Рендеринг в браузере |
| `react-router-dom` | 6.22 | Клиентская маршрутизация (HashRouter) |
| `antd` | 5.15 | UI-компонентная библиотека (Ant Design) |
| `@ant-design/icons` | 5.3 | Иконки Ant Design |
| `reactflow` | 11.11 | Интерактивный граф нод (Flow Editor) |
| `@monaco-editor/react` | 4.6 | Встраиваемый редактор кода Monaco (VSCode) |
| `yaml` | 2.4 | Парсинг/сериализация YAML (flow YAML) |
| `dagre` | 0.8 | Автоматическая разметка графа нод (layout) |
| `mermaid` | 11.13 | Рендеринг Mermaid-диаграмм в Markdown |
| `react-markdown` | 9.0 | Рендеринг Markdown |
| `remark-gfm` | 4.0 | Расширение Markdown: таблицы, чекбоксы, сноски |
| `uuid` | 8.3 | Генерация UUID v4 (idempotency key) |
| `vite` | 5.2 | Сборщик и dev-сервер |
| `@vitejs/plugin-react` | 4.2 | Поддержка React в Vite |

**Сборка:** `npm run dev` (dev-сервер Vite, порт 5173), `npm run build` (production bundle).

**TypeScript не используется** — весь код на JSX.

---

## 2. Структура директорий

```
frontend/src/
├── api/                  # Слой HTTP-запросов к backend
│   ├── request.js        # Универсальная функция apiRequest
│   └── users.js          # CRUD пользователей (/admin/users)
│
├── auth/                 # Аутентификация
│   └── AuthContext.jsx   # React Context: user, token, login, logout
│
├── components/           # Переиспользуемые UI-компоненты
│   ├── AppShell.jsx      # Layout: сайдбар, хедер, outlet (главная оболочка)
│   ├── ActionCenter.jsx  # Панель действий по человеческому гейту (одобрить/rework)
│   ├── ArtifactViewer.jsx # Просмотр и редактирование артефакта запуска
│   ├── HeaderActionsPortal.jsx # React Portal для кнопок в хедер AppShell
│   ├── HeaderBreadcrumbChipsPortal.jsx # React Portal для чипов в breadcrumb хедера
│   ├── HumanFormViewer.jsx # Рендеринг/редактирование human-form JSON
│   ├── MarkdownPreview.jsx # Markdown с поддержкой Mermaid
│   ├── StatusTag.jsx     # Цветной тег для статусов (published, draft, running…)
│   ├── flow/             # Компоненты, специфичные для редактора Flow
│   │   ├── FlowNode.jsx      # ReactFlow-нода с визуальными стилями по типу
│   │   ├── FlowMetaPanel.jsx # Панель метаданных flow (правая колонка)
│   │   ├── NodeEditPanel.jsx # Панель редактирования выбранной ноды
│   │   ├── ImportYamlModal.jsx # Модалка импорта YAML файла/текста
│   │   └── TestRunModal.jsx  # Модалка быстрого тест-запуска из FlowEditor
│   └── run/              # Компоненты страниц выполнения Run
│       ├── AuditTab.jsx      # Таблица audit-событий с cursor-пагинацией и фильтрами
│       ├── HumanGatePanel.jsx # Панель ожидающего гейта внутри FlowDebugger
│       ├── LiveGraph.jsx     # ReactFlow-граф нод с real-time подсветкой статуса
│       └── NodeDetailPanel.jsx # Детальная панель выполнения выбранной ноды
│
├── data/
│   └── mock.js           # Заглушки (не используются в production)
│
├── hooks/
│   ├── useFlowEditor.js  # Главный хук флоу-редактора (всё состояние+действия)
│   └── useRunPolling.js  # Polling состояния Run: run, nodeExecutions, gates; auto-interval
│
├── pages/                # Страницы — по одной на маршрут
│   └── (29 файлов, см. раздел 3)
│
├── theme/
│   └── ThemeContext.jsx  # Context: light/dark режим, localStorage, data-theme
│
├── utils/                # Утилиты без side-эффектов
│   ├── ensureCryptoRandomUUID.js # Полифилл crypto.randomUUID для старых браузеров
│   ├── errorMessages.js  # Таблица regex-правил → читаемые сообщения об ошибках
│   ├── flowLayout.js     # dagre-layout для LiveGraph (edges из snapshot, авто-позиции)
│   ├── flowSerializer.js # YAML ↔ ReactFlow nodes/edges + dagre-layout
│   ├── flowValidator.js  # Валидация графа flow (список строк-ошибок)
│   ├── flowVersionUtils.js # Разбор и сравнение semver (major.minor)
│   ├── frontmatter.js    # Извлечение поля id из YAML frontmatter Markdown
│   ├── humanInputArtifacts.js # Синхронизация execution_context human_input нод
│   └── monacoTheme.js    # Кастомные темы Monaco (hg-light, hg-dark)
│
├── App.jsx               # Корень приложения: роутинг, AuthProvider
├── loginTransition.js    # Утилита анимации перехода после логина
├── main.jsx              # Точка входа: ReactDOM.createRoot
└── styles.css            # Глобальные CSS-переменные и классы
```

---

## 3. Страницы

Все страницы находятся в `frontend/src/pages/`. Маршрутизация — HashRouter, базовый URL `/`.

| Страница (файл) | Маршрут | Роль доступа | Назначение | Ключевые особенности |
|---|---|---|---|---|
| `Login.jsx` | `/login` | — | Форма входа | Typing-анимация hero-фраз; сохраняет `authToken` в localStorage через AuthContext |
| `Overview.jsx` | `/overview` | все | Дашборд | Метрики (active_runs, waiting_gates, published_flows и др.), список recent_runs, список gate_inbox |
| `Projects.jsx` | `/projects` | все | Управление проектами | CRUD проектов (repo_url, default_branch); переключатель show_inactive |
| `Flows.jsx` | `/flows` | все | Каталог флоу | Карточный список с пагинацией через cursor; фильтр по codingAgent, scope, lifecycle, tag, status; deprecate-action |
| `FlowEditor.jsx` | `/flows/:flowId`, `/flows/create` | ADMIN / FLOW_CONFIGURATOR | Визуальный редактор флоу | ReactFlow-канвас; правая панель (FlowMetaPanel / NodeEditPanel); контекстное меню добавления нод; YAML-вью; TestRunModal; ImportYamlModal; dialog публикации (minor/major) |
| `Rules.jsx` | `/rules` | ADMIN / FLOW_CONFIGURATOR / TECH_APPROVER | Каталог правил | Карточный список с cursor-пагинацией и drawer-фильтром; deprecate через кнопку |
| `RuleEditor.jsx` | `/rules/:ruleId`, `/rules/create` | ADMIN / FLOW_CONFIGURATOR | Редактор правила | Monaco-редактор Markdown (rule_markdown); preview ReactMarkdown; frontmatter-панель; версионирование (draft/publish) |
| `Skills.jsx` | `/skills` | ADMIN / FLOW_CONFIGURATOR / TECH_APPROVER | Каталог скиллов | Аналог Rules с cursor-пагинацией; фильтр по codingAgent, skillKind, scope |
| `SkillEditor.jsx` | `/skills/:skillId`, `/skills/create` | ADMIN / FLOW_CONFIGURATOR | Редактор скилла | Файловое дерево (Ant Design Tree) + Monaco-редактор для каждого файла пакета; обязательный SKILL.md; frontmatter; версионирование |
| `Benchmark.jsx` | `/benchmark` | все | Список A/B бенчмарков | Таблица тест-кейсов; кнопка перехода в BenchmarkLab |
| `BenchmarkLab.jsx` | `/benchmark/lab/:caseId` | все | Лаборатория бенчмарка | Панели Versions / Runs / Workbench / Info / Verdict; Monaco DiffEditor; LiveGraph arm A и B; вынесение вердикта; rerun кнопка |
| `Requests.jsx` | `/requests` | ADMIN / TECH_APPROVER | Очередь публикации правил/скиллов | Таблица publication requests; approve/reject через API; фильтр по статусу |
| `RunLaunch.jsx` | `/run-launch` | все | Запуск нового флоу | Выбор проекта, флоу, ветки; форма feature_request; publish_mode (branch/PR); предпросмотр флоу через ReactFlow |
| `RunConsole.jsx` | `/run-console` | все | Консоль запусков | Режим списка (таблица + summary-карточки) и режим детализации (Timeline нод, вкладки Overview/Publish/Audit/Log); авто-обновление каждые 2 сек для активных ранов; browser Notification при открытии гейта |
| `GatesInbox.jsx` | `/gates-inbox` | все | Входящие гейты | Таблица всех открытых гейтов (human_input, human_approval) с фильтром по статусу, kind, role; навигация в HumanGate |
| `HumanGate.jsx` | `/human-gate`, `/gate-approval`, `/gate-input` | все | Интерфейс гейта | Объединяет approval и input в одном компоненте; Markdown preview артефактов; Monaco/DiffEditor/human-form; дерево изменённых файлов (Tree); submit/approve/rework |
| `GateApproval.jsx` | `/gate-approval` | TECH_APPROVER / ADMIN | Страница апрувала | Показывает артефакты и git-diff; ActionCenter (approve/rework) |
| `GateInput.jsx` | `/gate-input` | все | Страница ввода данных | Форма ввода ответа для human_input-гейта; HumanFormViewer или Monaco |
| `AuditRuntime.jsx` | `/audit-runtime` | все | Аудит событий ранайма | Список audit-событий с фильтром по тексту; использует `?runId=` |
| `AuditAgent.jsx` | `/audit-agent` | все | Аудит действий агента | Только события с `actor_type=agent`; фильтр по node_id |
| `AuditReview.jsx` | `/audit-review` | все | Аудит решений ревьюера | Только события `gate_approved` / `gate_rework_requested` |
| `Artifacts.jsx` | `/artifacts` | все | Просмотр артефактов рана | Список артефактов; ArtifactViewer для просмотра содержимого |
| `DeltaSummary.jsx` | `/delta-summary` | все | Сводка изменений рана | Метаданные рана + список артефактов + список нод в трёх колонках |
| `PromptPackage.jsx` | `/prompt-package` | все | Просмотр промпт-пакета | Статичная страница-заглушка (system_header) |
| `ProductPipelineMvp.jsx` | `/product-pipeline` | PRODUCT_OWNER | Упрощённый запуск | Composer-интерфейс для PRODUCT_OWNER: ввод задачи → запуск → polling статуса с анимированными статусными фразами; inline HumanFormViewer |
| `FlowDebugger.jsx` | `/flow-debug` | все | Отладчик Flow | Выбор flow + debug-ранов; панели Versions / Runs / Graph / Execution Timeline / Information; LiveGraph с real-time статусом нод; `NodeDetailPanel` + `HumanGatePanel`; запуск нового debug-рана |
| `Settings.jsx` | `/settings` | ADMIN / FLOW_CONFIGURATOR | Настройки ранайма | Форма runtime settings (coding_agent, workspace_root, launch_command и др.); Monaco-редактор для shell/JSON полей |
| `Users.jsx` | `/users` | ADMIN | Управление пользователями | Таблица пользователей; CRUD через `api/users.js`; назначение ролей (ADMIN, FLOW_CONFIGURATOR, PRODUCT_OWNER, TECH_APPROVER); смена пароля |

---

## 4. Компоненты

### `AppShell.jsx`

Главная оболочка приложения (Ant Design `Layout`). Рендерится для всех аутентифицированных страниц через React Router `<Outlet>`.

- **Сайдбар:** сворачиваемый (collapsed/expanded), навигационное меню с фильтрацией пунктов по ролям, список последних ранов (Recent Runs, последние 20, обновляется при монтировании), кнопка переключения темы, аватар пользователя с dropdown (logout, settings).
- **Хедер:** breadcrumbs с динамическим определением заголовка по `location.pathname`, кнопка сворачивания/разворачивания сайдбара.
- **Роль-фильтрация меню:** маршруты `/rules`, `/skills`, `/requests`, `/settings` скрыты для пользователей без ролей ADMIN/FLOW_CONFIGURATOR/TECH_APPROVER.

### `ActionCenter.jsx`

Панель действий для активного гейта на странице RunConsole/HumanGate.

- Если `gate_kind === 'human_approval'` — показывает `ApprovalForm` (approve / request rework с инструкцией, переключателем keep/discard changes).
- Если `gate_kind === 'human_input'` — показывает `InputForm` (кнопка открытия ArtifactViewer).
- Вызывает `/gates/:gateId/approve` или `/gates/:gateId/request-rework`.

### `ArtifactViewer.jsx`

Карточка с содержимым артефакта рана.

- Загружает содержимое через `/runs/:runId/artifacts/:versionId/content`.
- Определяет язык подсветки по расширению файла (md, json, yaml, js, java, py и др.).
- Если содержимое — JSON вида `{kind: "human-form"}` → рендерит `HumanFormViewer`.
- Иначе → Monaco Editor (readOnly или editable для human_input).
- Submit человеческого ввода через `/gates/:gateId/submit-input` с base64-кодированием контента.

### `HumanFormViewer.jsx`

Рендерит динамическую форму из JSON-схемы `{kind: "human-form", fields: [...]}`.

- Типы полей: `text` (Input), `textarea` (Input.TextArea), `radio` (Radio.Group), `checkbox` (Checkbox.Group), `select` (Select), `number` (InputNumber).
- В readOnly-режиме показывает значения как текст.
- При изменении сериализует обновлённый JSON и вызывает `onChange`.

### `MarkdownPreview.jsx`

Рендер Markdown с поддержкой Mermaid.

- Использует `react-markdown` + `remark-gfm` (GFM: таблицы, strikethrough, task lists).
- Блоки ` ```mermaid ``` ` рендерятся через `mermaid.render()` (lazy import).
- Ошибки Mermaid перехватываются и отображаются рядом с исходным кодом диаграммы.
- Ссылки открываются в `target="_blank"`.

### `StatusTag.jsx`

Цветной Ant Design `<Tag>` для статусов.

- Отображает статус в человекочитаемом виде (`replace(/_/g, ' ')` + capitalize).
- Цветовая карта охватывает ~30 статусов (published, draft, running, failed, waiting_gate, branch, pr и т.д.).
- Экспортирует также `formatStatusLabel` — чистая функция форматирования строки.

### `flow/FlowNode.jsx`

ReactFlow custom node. Используется в FlowEditor и RunLaunch.

- 5 типов нод с CSS-вариантами: `ai` (executor ai), `command` (executor command), `human_input` (gate input), `human_approval` (gate approval), `terminal`.
- Показывает title, meta-label, id ноды; badge "Start" для start-ноды, badge "Stop" для terminal.
- Экспортирует `NODE_KIND_META` и `nodeTypes` (регистрация в ReactFlow).

### `flow/FlowMetaPanel.jsx`

Правая панель FlowEditor, когда нода не выбрана.

- Поля: coding_agent, name, flow_id, description, team_code, scope, platform, tags, flow_kind, risk_level, publication_status, start_node.
- Секция "Linked rules": мультиселект + список с описанием.
- Переключатели: `fail_on_missing_declared_output`, `fail_on_missing_expected_mutation`.
- Принимает объект `editor` из `useFlowEditor`.

### `flow/NodeEditPanel.jsx`

Правая панель FlowEditor при выбранной ноде.

- Поля: Node ID (rename on blur/enter), name, description, node type (readonly).
- Секция Execution Context (auto-managed для human_input): тип, scope, transfer_mode, source node, modifiable, path.
- Instruction для ai/human_input/human_approval; bash script для command.
- Checkpoint before run (Switch с confirm при отключении).
- Linked skills (только для ai): мультиселект.
- Expected outputs (produced_artifacts): scope + path.
- Transitions: on_success/on_failure (ai/command), on_submit (human_input), on_approve/on_rework (human_approval).

### `HeaderActionsPortal.jsx`

React Portal, монтирующий children в элемент с id `hg-header-actions-root` внутри `AppShell`. Позволяет страницам добавлять кнопки прямо в правую часть хедера без пропрокидывания пропсов.

### `HeaderBreadcrumbChipsPortal.jsx`

Аналогичный портал для чипов/тегов в зоне breadcrumb хедера. Используется в `FlowDebugger` и `BenchmarkLab` для отображения контекстной информации о текущем объекте.

### `run/LiveGraph.jsx`

Живой ReactFlow-граф нод текущего Run с real-time подсветкой статуса выполнения. Принимает `flowSnapshotJson` и список `nodeExecutions` — рендерит ноды с цветовыми индикаторами статуса (running, succeeded, failed, waiting_gate). Использует `flowLayout.js` для позиционирования. Применяется в `FlowDebugger` и `BenchmarkLab`.

### `run/AuditTab.jsx`

Выделенный компонент таблицы audit-событий (ранее встроен в `RunConsole`). Загружает события через `/runs/:id/audit/query` с cursor-пагинацией (limit 50), поддерживает три фильтра (eventType, actorType, nodeId).

### `run/NodeDetailPanel.jsx`

Боковая панель с деталями выбранной ноды: статус, attempt, checkpoint SHA, agent session ID, step summary. Открывается при клике на ноду в `LiveGraph`.

### `run/HumanGatePanel.jsx`

Панель активного гейта (AWAITING_DECISION / AWAITING_INPUT) внутри `FlowDebugger`. Дублирует функциональность `ActionCenter` в контексте debug-страницы — approve/rework для human_approval, submit для human_input.

### `flow/ImportYamlModal.jsx`

Модальное окно импорта YAML флоу.

- Textarea для вставки YAML или `<input type="file">` для загрузки `.yaml/.yml`.
- Вызывает `importFlowYaml` из `useFlowEditor` при подтверждении.

### `flow/TestRunModal.jsx`

Модальное окно запуска тест-рана прямо из FlowEditor.

- Выбор проекта и ветки; поле feature_request.
- Запускает ран через `POST /runs` с `publish_mode: "local"` и `ai_session_mode: "isolated_attempt_sessions"`.
- После успеха навигирует в `/run-console?runId=...`.

---

## 5. Управление состоянием

Приложение не использует Redux или Zustand. Состояние организовано на трёх уровнях:

### Глобальные контексты (React Context)

**`AuthContext`** (`src/auth/AuthContext.jsx`)

- Хранит: `user` (объект с `username`, `roles[]`), `token` (string), `loading` (bool).
- При инициализации читает `authToken` из `localStorage` и вызывает `GET /api/auth/me`.
- `login(username, password)` → `POST /api/auth/login` → сохраняет токен в localStorage.
- `logout()` → `POST /api/auth/logout` → удаляет токен из localStorage.
- Используется через хук `useAuth()`.

**`ThemeModeContext`** (`src/theme/ThemeContext.jsx`)

- Хранит: `mode` (`'light'` | `'dark'`).
- При инициализации: сначала `localStorage`, потом `prefers-color-scheme`.
- При изменении записывает в `localStorage` и устанавливает `data-theme` на `<html>`.
- `toggleMode()` — переключение; используется через хук `useThemeMode()`.

### Хук `useRunPolling`

Инкапсулирует polling состояния Run. Принимает `runId`, параллельно запрашивает `GET /runs/:id`, `GET /runs/:id/nodes`, `GET /runs/:id/gates`. Для активных Run (created, running, waiting_gate, waiting_publish, publish_failed) автоматически опрашивает каждые 2 секунды через `setInterval`. Экспортирует `{ run, nodeExecutions, gates, loading, error, refresh }`. Используется в `FlowDebugger` и `BenchmarkLab`.

### Хук `useFlowEditor`

Самый сложный стейт в приложении. Инкапсулирует всё состояние редактора флоу:

- **Состояние:**  `flowMeta` (метаданные), `nodes[]` (ReactFlow nodes), `edges[]` (derived), `flowVersion`, `baseVersion`, `currentStatus`, `selectedNodeId`, `versionOptions[]`, `rulesCatalog[]`, `skillsCatalog[]`, `isEditing`, `showYaml`, `pendingConnection`, `contextMenu`.
- **Derived:** `edges` (вычисляется из nodes через `buildEdges`), `validationErrors` (через `validateFlow`), `ruleOptions`, `skillOptions`, `selectedNode`, `selectedNodeKind`.
- **Действия:** `addNode`, `removeNodeById`, `updateSelectedNode`, `renameSelectedNodeId`, `applyConnection`, `removeConnection`, `saveFlow`, `confirmPublish`, `deleteCurrentDraft`, `importFlowYaml`, `startDraftFromPublished`.
- **Синхронизация:** `useEffect` на `nodes` автоматически обновляет `executionContext` и `producedArtifacts` у `human_input`-нод через `syncHumanInputManagedOutputs`.
- **API-вызовы:** `loadFlow`, `loadFlowVersions`, `loadRulesCatalog`, `loadSkillsCatalog`, `saveFlow` (POST `/flows/:id/save`), `deleteCurrentDraft` (DELETE `/flows/:id/versions/:v/draft`).

### Локальный state страниц

Каждая страница самостоятельно управляет своим состоянием через `useState`/`useEffect`:

- Списки данных (rules, skills, flows, runs, gates и т.д.).
- Состояние загрузки (`loading`, `submitting`).
- Фильтры, поиск.
- Открытые модальные окна.
- Выбранный элемент (selectedArtifactId, selectedNodeId и т.д.).
- RunConsole: авто-обновление через `setInterval` (каждые 2 сек для активных ранов), polling лога ноды (1.5–5 сек через `setInterval`).

---

## 6. API-интеграция

### Паттерн `apiRequest`

Все запросы к backend идут через единственную функцию `apiRequest` (`src/api/request.js`):

```js
// Базовый URL жёстко задан:
const API_PREFIX = '/api';

export async function apiRequest(path, options = {}) {
  const token = localStorage.getItem('authToken');
  const headers = { 'Content-Type': 'application/json', ...options.headers };
  if (token) headers.Authorization = `Bearer ${token}`;

  const response = await fetch(`${API_PREFIX}${path}`, { ...options, headers });

  if (!response.ok) {
    if (response.status === 401) throw new Error('401-Unauthorized: ...');
    const message = await response.text();
    throw new Error(message || response.statusText);
  }
  if (response.status === 204) return null;
  // Автоматически парсит JSON или возвращает text
  const contentType = response.headers.get('content-type');
  return contentType?.includes('application/json') ? response.json() : response.text();
}
```

**Особенности:**
- Bearer-токен читается из `localStorage` при каждом вызове.
- 401 бросает специальную ошибку, которую `AuthContext` перехватывает при `/auth/me`.
- Тело ошибки приходит как plain text (backend возвращает строку).
- 204 (No Content) возвращает `null`.
- Idempotency-ключ `uuid()` передаётся в заголовке `Idempotency-Key` для мутирующих запросов (saveFlow, runLaunch).

### Аутентификация

- Токен хранится в `localStorage` как `'authToken'`.
- При монтировании `AuthProvider` проверяет токен через `GET /api/auth/me`.
- Невалидный токен → удаляется, редирект на `/login`.
- Logout → `POST /api/auth/logout` + очистка localStorage.

### Обработка ошибок

- Ошибки попадают в `catch` вызывающего компонента.
- Стандартный паттерн: `message.error(err.message || 'Fallback message')` (Ant Design notification).
- Для критичных операций (save flow, save rule) вызывается `toRussianError()`.

### Локализация ошибок (`errorMessages.js`)

Функция `toRussianError(raw, fallback)`:

1. Если строка содержит кириллицу → возвращает как есть.
2. Перебирает таблицу из 60 regex-правил. При совпадении возвращает локализованное сообщение (строку или функцию-formatter с capture groups).
3. Fallback: `'An error occurred while saving. Check your data and try again.'`

Покрытые категории ошибок: resource_version mismatch, rule/skill/flow validation, node graph validation, publication pipeline, human_input artifact contracts.

### Отдельный API-модуль `users.js`

Тонкая обёртка над `apiRequest` для CRUD пользователей:

- `listUsers()` → `GET /admin/users`
- `createUser(payload)` → `POST /admin/users`
- `updateUser(userId, payload)` → `PATCH /admin/users/:userId`
- `changePassword(userId, password)` → `PUT /admin/users/:userId/password`
- `deleteUser(userId)` → `DELETE /admin/users/:userId`

---

## 7. Ключевые утилиты

### `flowLayout.js`

Построение ReactFlow-графа из `flowSnapshotJson` с dagre-layout для `LiveGraph`.

**`buildGraphFromSnapshot(flowSnapshotJson)`**
- Парсит JSON-снимок флоу, строит ноды и рёбра для ReactFlow.
- Применяет `dagre.layout` (rankdir: TB, nodesep: 80, ranksep: 140).
- Возвращает `{ nodes, edges }` готовые для ReactFlow.

**`buildEdgesFromSnapshot(nodes)`**
- Внутренняя функция: строит рёбра по полям `onSuccess`, `onFailure`, `onSubmit`, `onApprove`, `onRework.nextNode`.

### `flowSerializer.js`

Двусторонняя трансформация YAML флоу ↔ ReactFlow nodes.

**`parseFlowYaml(flowYaml, startNodeId)`**
- Парсит YAML через `yaml.parse`.
- Преобразует каждый узел в `{id, type: 'flowNode', position, data}` через `toNodeData`.
- Автоматически расставляет позиции через `dagre.layout` (rankdir: 'TB', nodesep: 80, ranksep: 140, ноды 220×90).

**`parseFlowYamlWithMeta(yamlString)`**
- Как `parseFlowYaml`, но дополнительно возвращает `meta` (raw parsed объект) для импорта метаданных.

**`buildEdges(nodes)`**
- Из массива нод строит массив ReactFlow edges по полям `onSuccess`, `onFailure`, `onSubmit`, `onApprove`, `onRework.nextNode`.
- Ребро содержит `label` (on_success / on_failure / ...) и `className` (edge-main / edge-outcome / edge-rework) для CSS.

**`toNodeData(node, isStart)`**
- Нормализует поля с разных нейминг-конвенций (snake_case / camelCase).
- Устанавливает дефолты: `checkpointBeforeRun = true` для ai/command, `transfer_mode = 'by_ref'` для execution_context.

**`buildFlowYaml()`** (в `useFlowEditor`)
- Обратная операция: из `flowMeta` + `nodes` генерирует YAML-строку для сохранения на backend.

### `flowValidator.js`

**`validateFlow(nodes, meta, rulesCatalog, skillsCatalog): string[]`**

Возвращает массив строк с ошибками (пустой массив = валидно). Проверяет:
- Наличие нод, заполненность `start_node_id`, `coding_agent`.
- Дубли node ID.
- Опубликованность и соответствие `coding_agent` у rule_refs и skill_refs.
- Каждую ноду: тип задан, execution_context корректен (тип, required, scope, path, node_id, transfer_mode).
- Специфику human_input: instruction, execution_context только artifact_ref / scope=run, наличие artifact в upstream producedArtifacts.
- Специфику human_approval: on_approve, on_rework.
- Переходы: target существует.
- Достижимость всех нод BFS-обходом от start_node_id.
- Корректность human_input produced_artifacts относительно execution_context modifiable.

### `flowVersionUtils.js`

Утилиты для работы с версиями в формате `major.minor`:

- `parseMajorMinor(version)` → `{major, minor, valid}`.
- `compareVersions(a, b)` → числовое сравнение.
- `getLatestVersion(versions, status)` → последняя версия из списка (опционально фильтр по статусу).
- `getMaxPublishedMajor(versions)` → максимальный major среди published.
- `getMaxPublishedMinorForMajor(versions, major)` → максимальный minor для данного major.
- `getDraftForMajor(versions, major)` → найти draft-версию для данного major.
- `nextMajorVersion`, `nextMinorVersion` — вычислить следующую версию.

Используется в `useFlowEditor` для расчёта `nextDraftVersion`, `releaseVersion` и отображения вариантов публикации.

### `humanInputArtifacts.js`

Управление контрактами артефактов для `human_input`-нод.

**`buildHumanInputExecutionContextSyncContracts(nodes)`**
- Строит карту предшественников (все ноды, ссылающиеся на данную через transition).
- Для каждой `human_input`-ноды собирает артефакты из `producedArtifacts` upstream `ai`/`command` нод (только scope=run).
- Возвращает `Map<nodeId, {syncedExecutionContext, expectedArtifacts, expectedKeys, collisions}>`.
- Используется в `useFlowEditor` для **автоматической синхронизации** `executionContext` и `producedArtifacts` при любом изменении графа.

**`buildHumanInputArtifactContracts(nodes)`**
- Версия для валидатора: строже (проверяет что артефакт действительно объявлен в upstream producedArtifacts).
- Используется в `flowValidator.js`.

**`isExecutionContextListEqual`, `isManagedArtifactListEqual`**
- Сравнение списков для определения нужно ли обновление (через сортированные строки-ключи), используется в `syncHumanInputManagedOutputs`.

### `monacoTheme.js`

Два кастомных Monaco-темы:

- `hg-light` (base: `vs`) — белый фон, синие строки, фиолетовые keywords.
- `hg-dark` (base: `vs-dark`) — тёмно-синий фон (`#0f172a`), бирюзовые акценты.

Функция `getMonacoThemeName(isDark)` используется во всех компонентах с Monaco. `configureMonacoThemes(monaco)` вызывается в `beforeMount` Monaco Editor для регистрации тем.

### `frontmatter.js`

**`extractFrontmatterId(markdown)`** — извлекает поле `id:` из YAML frontmatter (`---...---` блок в начале Markdown). Используется в RuleEditor/SkillEditor для автоподстановки ID из контента правила.

---

## 8. Диаграмма компонентов: страница RunConsole (детальный вид)

```mermaid
graph TD
    App["App.jsx\n(AuthProvider + HashRouter)"]
    AppShell["AppShell.jsx\n(Layout, Menu, Header)"]
    RC["RunConsole.jsx"]
    RLV["RunListView\n(таблица ранов + фильтры)"]
    RDV["RunDetailView\n(детализация рана)"]

    App --> AppShell
    AppShell --> RC

    RC -- "нет ?runId" --> RLV
    RC -- "есть ?runId" --> RDV

    RDV --> TL["NodeTimeline\n(Ant Timeline, клик → выбор ноды)"]
    RDV --> Tabs["Ant Tabs"]
    RDV --> GatePanel["Human Gate Panel\n(кнопка Go to Gate)"]

    Tabs --> OvTab["Вкладка Overview\n(метрики, git summary, changed files)"]
    Tabs --> PubTab["Вкладка Publish\n(pipeline: publish/push/PR)"]
    Tabs --> AuditTab["AuditTab\n(таблица событий с фильтрами)"]
    Tabs --> LogTab["NodeLogTab\n(polling лога, auto-scroll)"]

    AuditTab --> StatusTag["StatusTag.jsx"]
    AuditTab --> apiReq["apiRequest\n/runs/:id/audit/query"]

    LogTab --> apiReq2["apiRequest\n/runs/:id/nodes/:neId/log\n(polling 1.5s)"]

    RDV --> autoRefresh["setInterval 2s\n(только active statuses)"]
    RDV --> browserNotif["Notification API\n(при смене current_gate)"]

    RDV --> apiReq3["apiRequest\n/runs/:id\n/runs/:id/nodes\n/settings/runtime\n/runs/:id/audit"]

    style App fill:#4f46e5,color:#fff
    style AppShell fill:#0891b2,color:#fff
    style RC fill:#0891b2,color:#fff
    style RDV fill:#16a34a,color:#fff
    style RLV fill:#16a34a,color:#fff
```

### Пояснение к диаграмме

- `RunConsole` — страница-роутер: при наличии `?runId` в URL рендерит `RunDetailView`, иначе — `RunListView`.
- `RunDetailView` при монтировании параллельно загружает 4 API-запроса (`Promise.allSettled`).
- Для активных ранов запускается `setInterval(2000)`, который перезагружает данные рана в фоне (silent mode, без индикатора загрузки).
- `NodeLogTab` ведёт собственный polling с логикой авто-скролла: отслеживает позицию скролла и прокручивает вниз только если пользователь не листал вверх.
- При смене `current_gate` в данных рана показывается `message.info` (Ant Design toast) и, при наличии разрешения, нативный browser Notification — однократно на `gate_id` (дедупликация через `sessionStorage`).
- Вкладка Audit — независимый подкомпонент `AuditTab` с cursor-пагинацией (limit 50) и тремя фильтрами.

---

## 9. Ролевая модель и защита маршрутов

В `App.jsx` реализованы три guard-компонента:

| Guard | Условие | Поведение при отказе |
|---|---|---|
| `RequireAuth` | `user !== null` | Редирект `/login` |
| `RequireRole({role})` | `user.roles.includes(role)` | Редирект `/overview` |
| `RequireAnyRole({roles})` | хотя бы одна роль совпадает | Редирект `/overview` |

Защищённые маршруты:
- `/flows/create`, `/rules/create`, `/skills/create` — `RequireAnyRole(['ADMIN', 'FLOW_CONFIGURATOR'])`.
- `/users` — `RequireRole('ADMIN')`.
- Пункты меню сайдбара дополнительно фильтруются по ролям в `AppShell.buildNavItems`.

Роли приложения: `ADMIN`, `FLOW_CONFIGURATOR`, `TECH_APPROVER`, `PRODUCT_OWNER`.

---

## 10. Соглашения и паттерны кода

- Все страницы — `export default function PageName()`, компоненты внутри hooks/utils — именованные экспорты.
- `apiRequest` вызывается напрямую в `useEffect` или в обработчиках событий — без thunk/saga.
- Формы используют `Form.useWatch` для реактивных computed-полей (RunLaunch).
- Cursor-пагинация реализована вручную через `useState(nextCursor)` + кнопка "Load More" (Rules, Skills, Flows).
- Idempotency key (`uuidv4()`) отправляется в заголовке `Idempotency-Key` для saveFlow и createRun — защита от дублирования при ретраях.
- Monaco Editor: темы регистрируются через `beforeMount={configureMonacoThemes}` при каждом монтировании (безопасно — Monaco кэширует).
- `data-theme` на `<html>` управляется ThemeContext; CSS-переменные определены в `styles.css` и меняются автоматически.
