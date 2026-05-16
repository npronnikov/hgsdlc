# Документация по пакетам backend

## Обзор архитектуры

Backend построен по **многоуровневой (layered) архитектуре** с элементами **гексагональной архитектуры (ports & adapters)** в модуле `runtime`. Каждый из 14 модулей разбит на стандартные слои:

- **api** — REST-контроллеры, DTO запросов и ответов (записи внутри контроллера)
- **application** — сервисы бизнес-логики, команды, порты (интерфейсы)
- **domain** — JPA-сущности и перечисления (анемичная модель)
- **infrastructure** — Spring Data JPA репозитории и адаптеры портов

Сквозные особенности: оптимистичная блокировка через `@Version`, курсорная пагинация (`InstantUuidCursor`), идемпотентность через `IdempotencyService`, машины состояний для `RunStatus` и `PublicationStatus`.

---

## Структура пакетов

---

### `api`

Единственный верхнеуровневый контроллер для проверки жизнеспособности сервиса.

| Класс | Роль |
|---|---|
| `HealthController` | GET `/api/health` — возвращает `{"status":"ok"}` |

---

### `auth`

Аутентификация по токенам сессий, управление пользователями и ролями. Seed-пользователи инициализируются при старте из конфигурации.

**Подпакеты:** `api`, `application`, `domain`, `infrastructure`

| Класс | Роль |
|---|---|
| `AuthController` | POST `/api/auth/login`, `/logout`, GET `/me` |
| `UserManagementController` | CRUD пользователей (только ADMIN) |
| `AuthService` | Логин / аутентификация токена / логаут |
| `UserManagementService` | Создание, обновление, смена пароля, удаление пользователей |
| `SeedUserInitializer` | `ApplicationRunner` — сидирует пользователей из `auth.seed-users` при старте |
| `AuthProperties` | `@ConfigurationProperties` — настройки TTL сессии и seed-пользователей |
| `AuthException` | Исключение для 401-ответов |
| `User` | JPA-сущность `users`; содержит множество ролей + legacy-поле `role` |
| `AuthSession` | JPA-сущность `sessions`; привязана к `User`, хранит UUID-токен и `expiresAt` |
| `Role` | Enum: `ADMIN`, `FLOW_CONFIGURATOR`, `PRODUCT_OWNER`, `TECH_APPROVER` |
| `UserRepository` | Spring Data JPA по таблице `users` |
| `SessionRepository` | Spring Data JPA по таблице `sessions` |

---

### `common`

Кросс-модульные утилиты и исключения. Не содержит бизнес-логики.

| Класс | Роль |
|---|---|
| `NotFoundException` | HTTP 404 |
| `ValidationException` | HTTP 422 |
| `ConflictException` | HTTP 409 |
| `ForbiddenException` | HTTP 403 |
| `UnprocessableEntityException` | HTTP 422 (альтернатива) |
| `InstantUuidCursor` | Кодирование/декодирование курсора пагинации как `"<Instant>\|<UUID>"` |
| `JsonSchemaValidator` | Валидация `JsonNode` против JSON Schema Draft 2020-12 с кешем схем |
| `MarkdownFrontmatterParser` | Разбор markdown-файлов с YAML frontmatter (`---`) |
| `ChecksumUtil` | SHA-256 хэш строки |
| `SemverUtil` | Утилиты для сравнения семантических версий |
| `StringListJsonConverter` | JPA `AttributeConverter<List<String>, String>` — сериализует список в JSON-строку |

---

### `flow`

Парсинг, валидация и хранение flow (графов нод). Flow версионируются; каждая версия хранит YAML-снимок.

**Подпакеты:** `api`, `application`, `domain`, `infrastructure`

| Класс | Роль |
|---|---|
| `FlowController` | REST CRUD для flow: сохранение, листинг, версии, удаление черновика, запрос на deprecation |
| `FlowService` | Бизнес-логика: версионирование (major.minor), управление статусами, валидация ссылок на rules/skills |
| `FlowYamlParser` | Парсинг YAML → `FlowModel`; валидация против JSON Schema; нормализация типов нод |
| `FlowValidator` | Структурная валидация графа нод: достижимость, переходы, execution_context, produced_artifacts |
| `FlowVersion` | JPA-сущность `flows`; содержит `@Version resourceVersion` для оптимистичной блокировки |
| `FlowModel` | POJO (Jackson); десериализованная структура flow из YAML |
| `NodeModel` | POJO; структура ноды с полями `onSuccess`, `onFailure`, `onSubmit`, `onApprove`, `onRework` |
| `ExecutionContextEntry` | POJO; запись контекста ноды (`directory_ref`, `file_ref`, `artifact_ref`) |
| `PathRequirement` | POJO; объявленный артефакт/мутация с полем `required` |
| `FlowStatus` | Enum: `DRAFT`, `PUBLISHED` |
| `FlowLifecycleStatus` | Enum: `ACTIVE`, `DEPRECATED` |
| `FlowApprovalStatus` | Enum: `DRAFT`, `PENDING_APPROVAL`, `PUBLISHED` |
| `FlowVersionRepository` | Spring Data JPA; содержит `queryLatestForCatalog` с курсорной пагинацией |

---

### `runtime`

Ядро системы. Выполнение flow: git checkout, запуск coding agent, управление гейтами, аудит, артефакты, публикация результатов. Гексагональная архитектура: порты + адаптеры.

**Подпакеты:** `api`, `application`, `application/command`, `application/dto`, `application/port`, `application/service`, `domain`, `infrastructure`, `infrastructure/fs`, `infrastructure/process`

#### Порты (application/port)

| Интерфейс | Роль |
|---|---|
| `WorkspacePort` | Файловая система: exists, read, write, delete, list, readChunk |
| `ProcessExecutionPort` | Запуск внешних процессов с timeout, отменой, перенаправлением вывода |
| `ClockPort` | Абстракция текущего времени (`Instant now()`) |
| `IdentityPort` | Резолюция actor ID из `User` |

#### Адаптеры (infrastructure)

| Класс | Роль |
|---|---|
| `DefaultWorkspaceAdapter` | Реализация `WorkspacePort` через `java.nio.file` |
| `DefaultProcessExecutionAdapter` | Реализация `ProcessExecutionPort` через `ProcessBuilder` |
| `SystemClockAdapter` | Реализация `ClockPort` через `Instant.now()` |
| `DefaultIdentityAdapter` | Реализация `IdentityPort` |

#### Стратегии coding agent (application)

| Класс | Роль |
|---|---|
| `CodingAgentStrategy` | Абстрактный базовый класс; материализация workspace: rules, skills, prompt |
| `ClaudeCodingAgentStrategy` | Реализация для `claude` |
| `QwenCodingAgentStrategy` | Реализация для `qwen` |
| `GigacodeCodingAgentStrategy` | Реализация для `gigacode` |

#### Сервисы (application/service)

| Класс | Роль |
|---|---|
| `NodeExecutionRouter` | Диспетчер: по `nodeKind` выбирает нужный `NodeExecutor` бин |
| `NodeExecutor` | Интерфейс: `String nodeKind()` + `boolean execute(...)` |
| `AiNodeExecutor` | Выполнение AI-ноды: делегирует в `RunStepService.executeAiNode` |
| `CommandNodeExecutor` | Выполнение command-ноды: делегирует в `RunStepService.executeCommandNode` |
| `HumanApprovalNodeExecutor` | Открытие гейта human_approval |
| `HumanInputNodeExecutor` | Открытие гейта human_input |
| `TerminalNodeExecutor` | Завершение run через `RunStepService.completeTerminalNode` |
| `RunStepService` | Главный оркестратор тика: цикл нод, управление агентом, артефакты, git-checkpoint, переходы |
| `RunLifecycleService` | Создание, старт, resume, отмена, retry, give-up run; git checkout; подготовка workspace |
| `RuntimeCommandService` | Фасад команд: createRun, startRun, approveGate, submitInput, recoverActiveRuns |
| `RuntimeQueryService` | Фасад запросов: findRun, findNodeExecutions, findArtifacts, findGateInbox |
| `GateDecisionService` | Approve/rework гейта: запись решения, переход, resume run |
| `GateAskService` | Вспомогательные запросы по гейту (ask, diff, changes) |
| `GitReviewService` | Git diff/changes для гейта human_approval |
| `NodeLogService` | Стриминг лога ноды по offset |
| `RunPublishService` | Диспетч публикации run (push/PR) после завершения |
| `WorkspaceService` | Вспомогательный: резолюция путей workspace |

#### Прочие компоненты (application)

| Класс | Роль |
|---|---|
| `RuntimeService` | Deprecated-фасад; делегирует в Command/QueryService |
| `AgentPromptBuilder` | Сборка промпта: feature request, контекст, workflow progress |
| `AgentInvocationContext` | Результат материализации: пути к файлам, команда запуска |
| `CatalogContentResolver` | Резолюция markdown-контента rules/skills из БД |
| `ExecutionTraceBuilder` | Построение payload-ов для audit event |
| `RuntimeRecoveryInitializer` | `ApplicationRunner` — восстанавливает активные run при старте |
| `RuntimeStepTxService` | Транзакционные операции: createNodeExecution, markNodeExecutionSucceeded, applyTransition, appendAudit |

#### Доменные объекты (domain)

| Класс | Роль |
|---|---|
| `RunEntity` | JPA `runs`; содержит `@Version`; хранит flow_snapshot_json; поля `debugMode`, `skipGates` |
| `NodeExecutionEntity` | JPA `node_executions`; атрибуты attempt, checkpoint, session |
| `GateInstanceEntity` | JPA `gate_instances`; статус гейта, assignee role |
| `GateChatMessageEntity` | JPA `gate_chat_messages`; история сообщений в гейте |
| `ArtifactVersionEntity` | JPA `artifact_versions`; путь, scope, kind, checksum |
| `AuditEventEntity` | JPA `audit_events`; payload JSON, sequence_no |
| `RunStatus` | Enum: `CREATED`, `RUNNING`, `WAITING_GATE`, `WAITING_PUBLISH`, `PUBLISH_FAILED`, `COMPLETED`, `FAILED`, `CANCELLED` |
| `NodeExecutionStatus` | Enum: `RUNNING`, `SUCCEEDED`, `FAILED`, `CANCELLED` |
| `GateStatus` | Enum: `AWAITING_INPUT`, `AWAITING_DECISION`, `APPROVED`, `REJECTED`, `FAILED_VALIDATION` |
| `AiSessionMode` | Enum: `ISOLATED_ATTEMPT_SESSIONS`, `SHARED_RUN_SESSION` |
| `ReworkSessionPolicy` | Enum: `NEW_SESSION`, `RESUME_PREVIOUS_SESSION` |
| `RunPublishMode` | Enum: `LOCAL`, `BRANCH`, `PR` |
| `ArtifactKind` | Enum: `PRODUCED`, `MUTATION`, `HUMAN_INPUT` |
| `ArtifactScope` | Enum: `PROJECT`, `RUN` |

#### Репозитории (infrastructure)

| Класс | Роль |
|---|---|
| `RunRepository` | JPA; `existsByProjectIdAndTargetBranchAndStatusIn`, `findByStatusIn` |
| `NodeExecutionRepository` | JPA; поиск по runId/nodeId/status/attemptNo |
| `GateInstanceRepository` | JPA; findFirstByRunIdAndStatusIn |
| `ArtifactVersionRepository` | JPA; findFirstByRunIdAndArtifactKey |
| `AuditEventRepository` | JPA; existsByRunIdAndEventType, countByEventTime |
| `GateChatMessageRepository` | JPA; findByGateInstanceId |

---

### `idempotency`

Гарантирует at-most-once семантику для создания run через `Idempotency-Key` заголовок.

**Подпакеты:** `application`, `domain`, `infrastructure`

| Класс | Роль |
|---|---|
| `IdempotencyService` | `execute(key, scope, hash, Class, Supplier)` — проверяет/сохраняет/возвращает ответ |
| `IdempotencyRecord` | JPA `idempotency_keys`; хранит requestHash и responseJson (JSONB) |
| `IdempotencyRecordRepository` | Spring Data JPA |

---

### `publication`

Pipeline публикации артефактов каталога (skill, rule, flow) в git-репозиторий через PR или direct push. Конечный автомат статусов: `DRAFT → PENDING_APPROVAL → APPROVED → PUBLISHING → PUBLISHED | FAILED | REJECTED`.

**Подпакеты:** `api`, `application`, `domain`, `infrastructure`

| Класс | Роль |
|---|---|
| `PublicationController` | REST: листинг/одобрение/отклонение/retry для skill/rule/flow |
| `PublicationService` | Бизнес-логика: upsert request, approve/reject/retry; создание git branch, PR через GitHub API |
| `PublicationPrPollService` | Опрос статуса PR в GitHub (merge detection) |
| `PublicationRequest` | JPA `publication_requests`; статус, entity type/id, счётчик approvals |
| `PublicationJob` | JPA `publication_jobs`; результат конкретного запуска публикации (branch, PR URL, commit SHA) |
| `PublicationApproval` | JPA `publication_approvals`; запись решения (approve/reject) с approver |
| `PublicationStatus` | Enum: `DRAFT`, `PENDING_APPROVAL`, `APPROVED`, `PUBLISHING`, `PUBLISHED`, `FAILED`, `REJECTED` |
| `PublicationJobStatus` | Enum: `RUNNING`, `COMPLETED`, `FAILED` |
| `PublicationEntityType` | Enum: `SKILL`, `RULE`, `FLOW` |
| `PublicationDecision` | Enum: `APPROVE`, `REJECT` |

---

### `rule`

Каталог правил (rules) для coding agent. Правила содержат markdown-документы; привязаны к конкретному агенту.

**Подпакеты:** `api`, `application`, `domain`, `infrastructure`

| Класс | Роль |
|---|---|
| `RuleController` | REST CRUD для rules |
| `RuleTemplateController` | GET шаблона нового rule |
| `RuleService` | Бизнес-логика: сохранение, листинг с cursor-пагинацией, удаление черновика |
| `RuleTemplateService` | Генерация markdown-шаблона |
| `RuleVersion` | JPA `rules`; markdown, coding_agent, scope, lifecycle_status, `@Version` |
| `RuleStatus` | Enum: `DRAFT`, `PUBLISHED` |
| `RuleLifecycleStatus` | Enum: `ACTIVE`, `DEPRECATED` |
| `RuleApprovalStatus` | Enum: `DRAFT`, `PENDING_APPROVAL`, `PUBLISHED`, `REJECTED` |
| `RuleProvider` | Enum кодирующих агентов для rule |
| `RuleVersionRepository` | Spring Data JPA |

---

### `skill`

Каталог навыков (skills) для coding agent. Skill — это набор файлов (package): SKILL.md, scripts/, вспомогательные файлы.

**Подпакеты:** `api`, `application`, `domain`, `infrastructure`

| Класс | Роль |
|---|---|
| `SkillController` | REST CRUD для skills |
| `SkillTemplateController` | GET шаблона нового skill |
| `SkillService` | Бизнес-логика: сохранение, листинг с cursor-пагинацией, удаление черновика |
| `SkillTemplateService` | Генерация markdown-шаблона |
| `SkillPackageService` | Работа с пакетом файлов: нормализация, вычисление checksum, определение роли файла |
| `SkillVersion` | JPA `skills`; markdown, coding_agent, scope, tags, `@Version` |
| `SkillFileEntity` | JPA `skill_files`; один файл пакета: path, role, mediaType, executable, textContent |
| `TagEntity` | JPA `skill_tags` |
| `SkillStatus` | Enum: `DRAFT`, `PUBLISHED` |
| `SkillLifecycleStatus` | Enum: `ACTIVE`, `DEPRECATED` |
| `SkillApprovalStatus` | Enum: `DRAFT`, `PENDING_APPROVAL`, `PUBLISHED`, `REJECTED` |
| `SkillProvider` | Enum кодирующих агентов для skill |
| `SkillFileRole` | Enum: `INSTRUCTION`, `SCRIPT`, `ASSET` |
| `SkillVersionRepository` | Spring Data JPA |
| `SkillFileRepository` | Spring Data JPA |
| `TagRepository` | Spring Data JPA |

---

### `settings`

Системные настройки (key-value в БД) и операции с каталогом: синхронизация из git-репозитория, upsert правил/скиллов/флоу.

**Подпакеты:** `api`, `application`, `domain`, `infrastructure`

| Класс | Роль |
|---|---|
| `SettingsController` | REST: чтение/обновление runtime-настроек и catalog-настроек |
| `SettingsService` | Типизированный доступ к настройкам: workspace, coding_agent, timeout, catalog git, launch command |
| `CatalogService` | `repairCatalog()`: git clone/fetch, scan metadata.yaml, upsert сущностей каталога; поддержка PULL_REMOTE и FULL_REPAIR |
| `CatalogGitService` | Низкоуровневые git-операции для каталога |
| `CatalogUpsertService` | Upsert конкретного rule/skill/flow в БД по `ParsedMetadata` |
| `CatalogValidationService` | Валидация метаданных перед upsert |
| `CatalogSettingsSeedInitializer` | `ApplicationRunner` — сидирует настройки из `catalog.seed.*` при старте |
| `ParsedMetadata` | Record: распарсенные данные из metadata.yaml |
| `ParsedSkillPackageFile` | Record: файл пакета skill из git |
| `UpsertOutcome` | Record: результат upsert (inserted/updated/skipped) |
| `SystemSetting` | JPA `system_settings`; key-value с `updatedAt` / `updatedBy` |
| `SystemSettingRepository` | Spring Data JPA |

---

### `project`

Проекты — целевые git-репозитории, в которых coding agent выполняет работу.

**Подпакеты:** `api`, `application`, `domain`, `infrastructure`

| Класс | Роль |
|---|---|
| `ProjectController` | REST CRUD для проектов + список run проекта |
| `ProjectService` | Создание, обновление, архивация проекта |
| `Project` | JPA `projects`; repoUrl, defaultBranch, status, `@Version` |
| `ProjectStatus` | Enum: `ACTIVE`, `ARCHIVED` |
| `ProjectRepository` | Spring Data JPA |

---

### `benchmark`

A/B сравнение двух запусков coding agent с разными конфигурациями skill/rule. Каждый benchmark run создаёт два runtime run и ожидает вердикта человека.

**Подпакеты:** `api`, `application`, `domain`, `infrastructure`

| Класс | Роль |
|---|---|
| `BenchmarkController` | REST: создание кейса, старт run, вердикт, листинг |
| `BenchmarkService` | Создание benchmark run: 2 runtime run с синтетическим flow, async старт, переход в WAITING_COMPARISON |
| `BenchmarkDiffService` | Вычисление git diff для каждого arm и diff-of-diffs |
| `BenchmarkCaseEntity` | JPA `benchmark_cases`; instruction, projectId, artifact A и B |
| `BenchmarkRunEntity` | JPA `benchmark_runs`; runAId, runBId, status, humanVerdict, diffA, diffB, `@Version` |
| `BenchmarkStatus` | Enum: `RUNNING`, `WAITING_COMPARISON`, `COMPLETED`, `FAILED` |
| `BenchmarkVerdict` | Enum: `A_WINS`, `B_WINS`, `TIE`, `INCONCLUSIVE` |
| `ArtifactType` | Enum: `SKILL`, `RULE` |

---

### `dashboard`

Агрегированный обзор системы: метрики, последние run, inbox гейтов текущего пользователя.

**Подпакеты:** `api`, `application`

| Класс | Роль |
|---|---|
| `OverviewController` | GET `/api/dashboard/overview` |
| `OverviewService` | Запрашивает: кол-во активных run, ожидающих гейтов, опубликованных flow, последние 5 run, inbox гейтов |

---

### `platform`

Конфигурация Spring Security и фильтр аутентификации по Bearer-токену.

**Подпакеты:** `config`, `web`

| Класс | Роль |
|---|---|
| `SecurityConfig` | Stateless Security: отключён CSRF, `/api/auth/login` открыт, все остальные endpoint требуют аутентификации |
| `TokenAuthFilter` | `OncePerRequestFilter`: читает `Authorization: Bearer <token>`, аутентифицирует через `AuthService`, устанавливает `SecurityContext` |

---

## Диаграмма зависимостей пакетов

```mermaid
graph TD
    platform --> auth
    auth --> common

    flow --> common
    flow --> publication

    skill --> common
    skill --> publication

    rule --> common
    rule --> publication

    publication --> common
    publication --> flow
    publication --> skill
    publication --> rule
    publication --> settings

    settings --> common
    settings --> skill
    settings --> rule
    settings --> flow

    runtime --> common
    runtime --> flow
    runtime --> rule
    runtime --> skill
    runtime --> settings
    runtime --> publication
    runtime --> project
    runtime --> idempotency
    runtime --> auth

    project --> common

    idempotency --> common

    benchmark --> common
    benchmark --> runtime
    benchmark --> flow
    benchmark --> skill
    benchmark --> rule
    benchmark --> project
    benchmark --> settings

    dashboard --> common
    dashboard --> runtime
    dashboard --> flow
    dashboard --> project

    api --> common
```

---

## Ключевые паттерны

- **Strategy (стратегия) для coding agent** — абстрактный класс `CodingAgentStrategy` с тремя реализациями: `ClaudeCodingAgentStrategy`, `QwenCodingAgentStrategy`, `GigacodeCodingAgentStrategy`. `RunStepService` выбирает стратегию по `codingAgent` из flow snapshot. Каждая стратегия переопределяет только `codingAgent()` — вся логика материализации workspace общая.

- **Router (маршрутизатор) по типу ноды** — `NodeExecutionRouter` собирает все бины `NodeExecutor` в Map по `nodeKind()` и диспатчит вызов. Добавление нового типа ноды требует только создания нового `@Component`, реализующего `NodeExecutor`.

- **Ports & Adapters (гексагональная архитектура)** в `runtime` — четыре порта: `WorkspacePort`, `ProcessExecutionPort`, `ClockPort`, `IdentityPort`. Бизнес-логика зависит только от интерфейсов; конкретные реализации в `infrastructure/` подменяются в тестах.

- **Оптимистичная блокировка** — все ключевые агрегаты (`RunEntity`, `FlowVersion`, `SkillVersion`, `RuleVersion`, `Project`, `BenchmarkRunEntity`) содержат поле `@Version long resourceVersion`. Клиент передаёт `resource_version` при записи; несовпадение → HTTP 409 `ConflictException`.

- **Машина состояний** — `RunStatus` (`CREATED → RUNNING → WAITING_GATE | WAITING_PUBLISH → COMPLETED | FAILED | CANCELLED`) и `PublicationStatus` (`DRAFT → PENDING_APPROVAL → APPROVED → PUBLISHING → PUBLISHED | FAILED | REJECTED`) реализованы как enum без явного класса state machine; переходы защищены в сервисах.

- **Cursor-based pagination** — `InstantUuidCursor` кодирует позицию как `"<savedAt ISO>|<UUID>"`. Используется в `FlowService.queryLatestForCatalog`, аналогично в `rule` и `skill`.

- **Идемпотентность** — `IdempotencyService.execute(key, scope, hash, type, supplier)` сохраняет `IdempotencyRecord` в БД до выполнения операции и записывает ответ после. При повторном запросе с тем же ключом возвращает кешированный ответ.

- **Анемичная доменная модель** — JPA-сущности (`RunEntity`, `FlowVersion`, и др.) содержат только данные и Lombok-аксессоры. Вся бизнес-логика сосредоточена в сервисном слое (`application`).

- **Локальный `@ExceptionHandler` в контроллере** — исключения обрабатываются непосредственно в том контроллере, где возникают (например, `AuthController` обрабатывает `AuthException`), без глобального `@ControllerAdvice`.

- **Record-типы для DTO** — запросы и ответы контроллеров объявлены как `record` внутри класса контроллера, а не в отдельных файлах (например, `AuthController.LoginRequest`, `AuthController.AuthResponse`).

- **Транзакционное разделение** — `RuntimeStepTxService` содержит отдельно транзакционные атомарные операции (создание execution, применение перехода, запись audit). `RunStepService` вызывает их из цикла с `Propagation.NOT_SUPPORTED`, чтобы каждый шаг фиксировался независимо.

- **Checkpoint перед перевыполнением** — если `node.checkpointBeforeRun = true`, `RunStepService` делает `git add -A && git commit` перед запуском агента. SHA коммита сохраняется в `NodeExecutionEntity.checkpointCommitSha` и используется для отката при rework.
