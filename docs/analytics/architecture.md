# Архитектура Human Guided SDLC

## 1. Контекст системы

### Проблема

Команды разработки сталкиваются с задачей: как использовать кодинг-агентов (LLM-агенты, пишущие код) управляемо и предсказуемо. Без оркестрации агент работает автономно и непредсказуемо. Без ревью — изменения попадают в продукт без контроля качества. Без аудита — невозможно понять, что именно сделал агент и почему.

### Что решает HGSDLC

Платформа управляемого выполнения задач кодинг-агентом. Человек задаёт задачу (feature request), система запускает агента по заданному сценарию (Flow), на ключевых точках запрашивает подтверждение или ввод от человека, фиксирует все действия в аудит-логе, после финального одобрения публикует результат в git.

### Пользователи

- **Product Owner** — формулирует задачи (feature request), одобряет промежуточные артефакты на human_input-гейтах
- **Tech Approver** — проверяет качество кода на human_approval-гейтах, видит git-diff, отправляет на доработку
- **Flow Configurator** — настраивает Flow-сценарии, управляет правилами (Rules) и скиллами (Skills)
- **Admin** — управляет пользователями, настройками системы, каталогом

### Внешние системы

- **Кодинг-агент (Claude / Qwen / GigaCode)** — внешний CLI-процесс, запускается системой в рабочем пространстве
- **Git-репозиторий проекта** — рабочее пространство агента, куда пушится результат
- **Каталог-репозиторий (git)** — внешний git-репозиторий для публикации Rules и Skills

---

## 2. Компоненты системы (C4-style)

```mermaid
C4Context
    title Контекст системы HGSDLC

    Person(product_owner, "Product Owner", "Формулирует задачи, одобряет артефакты")
    Person(tech_approver, "Tech Approver", "Ревьюит код, управляет гейтами одобрения")
    Person(configurator, "Flow Configurator", "Настраивает Flow, Rules, Skills")
    Person(admin, "Admin", "Управление пользователями и настройками")

    System(hgsdlc, "HGSDLC Platform", "Управляемое выполнение задач кодинг-агентом")

    System_Ext(coding_agent, "Кодинг-агент (Claude/Qwen/GigaCode)", "CLI-агент, пишет код в рабочем пространстве")
    System_Ext(git_project, "Git-репозиторий проекта", "Исходный код, куда пишет агент и публикуется результат")
    System_Ext(git_catalog, "Каталог-репозиторий (git)", "Хранилище Rules и Skills для публикации")

    Rel(product_owner, hgsdlc, "Запускает задачи, заполняет артефакты")
    Rel(tech_approver, hgsdlc, "Ревьюит изменения, одобряет/отклоняет")
    Rel(configurator, hgsdlc, "Создаёт Flow, Rules, Skills")
    Rel(admin, hgsdlc, "Настраивает систему")

    Rel(hgsdlc, coding_agent, "Запускает CLI-процесс с промптом")
    Rel(hgsdlc, git_project, "Clone/push/PR через git CLI")
    Rel(hgsdlc, git_catalog, "Публикует Rules/Skills через PR")
```

### Внутренние компоненты

```mermaid
C4Container
    title Компоненты HGSDLC

    Container(frontend, "Frontend (React + Vite)", "SPA на React, JSX, Ant Design", "UI для всех ролей пользователей")
    Container(backend, "Backend (Spring Boot 3.3)", "Java 21, REST API, JPA", "Бизнес-логика, оркестрация, аудит")
    ContainerDb(db, "PostgreSQL / H2", "Реляционная БД", "Хранит все сущности: runs, nodes, gates, artifacts, audit")
    Container(workspace, "Filesystem Workspace", "Директория на сервере", "Рабочие копии git-репозиториев для каждого run")

    Rel(frontend, backend, "REST API / JSON", "HTTP")
    Rel(backend, db, "JPA / Hibernate", "JDBC")
    Rel(backend, workspace, "Читает/пишет файлы", "NIO")
    Rel(backend, coding_agent, "ProcessBuilder", "subprocess")
    Rel(backend, git_project, "git CLI", "shell")
    Rel(backend, git_catalog, "git CLI / HTTP API", "shell/HTTP")
```

---

## 3. Описание сервисов (backend-пакеты)

### `auth` — Аутентификация и управление пользователями

Хранит пользователей (User) с ролями (ADMIN, FLOW_CONFIGURATOR, PRODUCT_OWNER, TECH_APPROVER), управляет токен-сессиями. Seed-инициализатор создаёт пользователя `admin/admin` при первом старте. `TokenAuthFilter` проверяет Bearer-токен в каждом запросе и помещает `User` в SecurityContext Spring.

Ключевые классы: `AuthService`, `UserManagementService`, `SeedUserInitializer`, `TokenAuthFilter`.

### `flow` — Определение и парсинг Flow

Flow — ориентированный граф нод, описывается в YAML. Сервис загружает Flow из БД, парсит YAML-представление, валидирует структуру графа. При старте Run делает snapshot текущей версии Flow в JSON и сохраняет в `run.flow_snapshot_json` — дальнейшее исполнение идёт по snapshot, изменение Flow не влияет на запущенный Run.

Ключевые классы: `FlowService`, `FlowYamlParser`, `FlowValidator`, `FlowModel`, `NodeModel`.

### `runtime` — Ядро исполнения Flow

Самый крупный пакет. Управляет всем жизненным циклом Run:

- **RunStepService** — главный цикл выполнения: читает текущую ноду из `run.current_node_id`, делегирует в `NodeExecutionRouter`, применяет переход к следующей ноде
- **NodeExecutionRouter** — маршрутизирует исполнение по типу ноды (ai, command, human_approval, human_input, terminal)
- **AiNodeExecutor** — материализует workspace (prompt.md, rules, skills), запускает кодинг-агента как subprocess, обрабатывает результат
- **CommandNodeExecutor** — выполняет shell-команду, проверяет exit code
- **HumanApprovalNodeExecutor / HumanInputNodeExecutor** — открывают Gate и ждут действия пользователя
- **TerminalNodeExecutor** — финализирует Run (COMPLETED/FAILED), запускает публикацию
- **CodingAgentStrategy** (Claude, Qwen, GigaCode) — стратегии материализации workspace и запуска агента
- **RunPublishService** — git push и создание PR после завершения Run
- **GateDecisionService** — обработка решений пользователя по Gate (approve/rework/submit)
- **RuntimeRecoveryInitializer** — при старте приложения восстанавливает незавершённые Run

### `skill` — Каталог скиллов

Skill — набор markdown-инструкций (и файлов) для агента, описывает конкретную технику работы. Версионируется (SkillVersion), имеет lifecycle_status и publication_status. `SkillPackageService` формирует packaged-версию. `SkillTemplateService` предоставляет шаблоны для создания новых скиллов.

### `rule` — Каталог правил

Rule — набор глобальных инструкций/требований, которые включаются в системный prompt агента через `flow.rule_refs`. Версионируется аналогично Skill.

### `publication` — Pipeline публикации в каталог

Управляет жизненным циклом публикации Rule/Skill в внешний git-репозиторий. Создаёт `PublicationRequest`, собирает апрувы (approval_count vs required_approvals), при достаточном количестве апрувов запускает `PublicationJob` (git branch → commit → push → PR). `PublicationPrPollService` опрашивает статус PR.

### `benchmark` — A/B сравнение запусков агента

Позволяет запустить два параллельных Run (arm A и arm B) с разными скиллами/правилами или без них и сравнить результаты. `BenchmarkService` создаёт два runtime-Run, ждёт когда оба достигнут human_approval-гейта, вычисляет git-diff каждого и diff-of-diffs. Человек выносит вердикт (A_BETTER / B_BETTER / DRAW).

### `project` — Проекты

Сущность Project группирует Run'ы. Хранит адрес репозитория, ветку по умолчанию.

### `settings` — Системные настройки

Key-value хранилище настроек в БД (`system_settings`). Хранит: workspace_root, coding_agent, таймауты, команды запуска агента, git-credentials для каталога. Читается через `SettingsService`.

### `idempotency` — Идемпотентность операций

Сервис гарантирует, что повторный запрос с тем же `idempotency_key` вернёт тот же результат без повторного выполнения. Используется для создания Run.

### `common` — Общие утилиты

Исключения (`NotFoundException`, `ValidationException`, `ConflictException`, `ForbiddenException`, `UnprocessableEntityException`), `ChecksumUtil`, `StringListJsonConverter`.

### `platform` — Security-инфраструктура

`SecurityConfig` конфигурирует Spring Security, отключает CSRF, настраивает stateless-сессии. `TokenAuthFilter` реализует токен-аутентификацию.

---

## 4. Потоки данных

### 4.1 Запуск Run и выполнение AI-ноды

```mermaid
sequenceDiagram
    actor User as Пользователь
    participant FE as Frontend
    participant BE as Backend (RuntimeController)
    participant RS as RunStepService
    participant WS as Workspace (FS)
    participant AG as Кодинг-агент (CLI)
    participant DB as PostgreSQL

    User->>FE: POST /api/runs (feature_request, flow, project)
    FE->>BE: HTTP POST /api/runs
    BE->>DB: INSERT run (status=CREATED, flow_snapshot_json)
    BE->>RS: dispatchStartRun (async)
    RS->>DB: UPDATE run status=RUNNING
    RS->>DB: INSERT node_execution (kind=ai, status=running)
    RS->>WS: git clone project repo
    RS->>WS: Записать CLAUDE.md (rules), skills/*.md
    RS->>WS: Записать prompt.md (instruction + context)
    RS->>AG: ProcessBuilder: claude --dangerously-skip-permissions -p prompt.md
    AG-->>WS: Изменяет файлы в workspace
    AG-->>RS: Exit code 0
    RS->>DB: UPDATE node_execution status=SUCCEEDED
    RS->>DB: INSERT audit_event (agent_invocation_finished)
    RS->>DB: UPDATE run current_node_id = on_success
    RS->>RS: Continue loop (следующая нода)
```

### 4.2 Human Approval Gate

```mermaid
sequenceDiagram
    participant RS as RunStepService
    participant DB as PostgreSQL
    actor TA as Tech Approver
    participant FE as Frontend

    RS->>DB: INSERT gate_instances (kind=HUMAN_APPROVAL, status=AWAITING_DECISION)
    RS->>DB: UPDATE run status=WAITING_GATE
    Note over DB,FE: Polling каждые ~3 сек
    FE->>DB: GET /api/gates/inbox
    DB-->>FE: [gate: AWAITING_DECISION]
    FE->>DB: GET /api/gates/{id}/changes (git diff)
    TA->>FE: Просматривает diff, нажимает Approve
    FE->>DB: POST /api/gates/{id}/approve
    DB->>RS: dispatchProcessRunStep
    RS->>DB: UPDATE gate status=APPROVED
    RS->>DB: UPDATE run current_node_id = on_approve
    RS->>RS: Continue loop
```

### 4.3 Публикация результата

```mermaid
sequenceDiagram
    participant TS as TerminalNodeExecutor
    participant PS as RunPublishService
    participant WS as Workspace (FS)
    participant GIT as Git (remote)
    participant DB as PostgreSQL

    TS->>DB: UPDATE run status=WAITING_PUBLISH
    TS->>PS: dispatchPublish (async)
    PS->>WS: git add -A && git commit
    PS->>GIT: git push origin work_branch
    DB->>PS: UPDATE push_status=SUCCEEDED
    alt publish_mode=pr
        PS->>GIT: POST /api/pulls (GitHub/GitLab API)
        PS->>DB: UPDATE pr_url, pr_status=SUCCEEDED
    end
    PS->>DB: UPDATE run status=COMPLETED
```

---

## 5. Автоматизируемые процессы

### Выполнение Flow (Run)

Система автоматизирует весь цикл разработки: clone репозитория → выполнение нод по графу → сбор артефактов → публикация результата. Человек вмешивается только на Gate-нодах. Максимум 128 итераций цикла в рамках одного шага (`max_tick_iterations`).

### Checkpoint-система

Перед выполнением AI или Command-ноды (если `checkpoint_before_run: true`) делается git commit в workspace. При запросе доработки (rework) с опцией `keep_changes=false` workspace откатывается к checkpoint SHA, что позволяет агенту начать с чистого состояния.

### Recovery при рестарте

`RuntimeRecoveryInitializer` при старте приложения находит все Run в статусах RUNNING и WAITING_GATE с незавершёнными node_executions и перезапускает их, предотвращая зависание задач после перезагрузки сервера.

### Publication Pipeline (Rules/Skills)

Когда публикация одобрена достаточным числом аппруверов, автоматически запускается `PublicationJob`: создаётся git-ветка, коммитится контент, пушится, создаётся PR. `PublicationPrPollService` опрашивает статус PR и обновляет сущности.

### Benchmark

Два Run запускаются параллельно в `TaskExecutor`. Система автоматически переходит в статус `WAITING_COMPARISON` когда оба Run достигли human_approval-гейта, вычисляет git-дифы и diff-of-diffs.
