# План трансформации бэкенда в Clean Architecture

**Текущее состояние**: монолитный модуль, организован по доменам.  
Каждый домен имеет внутренние слои `api/`, `application/`, `domain/`, `infrastructure/`.

**Целевое состояние**: структура по архитектурным слоям с доменными подпакетами.

Трансформация **не требует разбивки на Gradle-модули** — всё остаётся одним модулем,
меняется только организация пакетов. Это снижает риск и позволяет двигаться итерационно.

---

## Текущая → целевая структура пакетов

```
ДО                                          ПОСЛЕ
ru.hgd.sdlc.
  auth/                                       domain/auth/
    api/                                      application/auth/
    application/                              adapters/rest/        (auth часть)
    domain/                                   adapters/persistence/ (auth часть)
    infrastructure/

  runtime/ (79 классов)                       domain/execution/
    api/                                      application/execution/
    application/                              adapters/rest/        (runtime часть)
    domain/                                   adapters/persistence/ (runtime часть)
    infrastructure/                           adapters/plugin/

  flow/                                       domain/workflow/
    api/                                      application/workflow/
    application/                              adapters/rest/        (flow часть)
    domain/                                   adapters/persistence/ (flow часть)
    infrastructure/

  rule/ + skill/                              domain/catalog/
    api/                                      application/catalog/
    application/                              adapters/rest/
    domain/                                   adapters/persistence/
    infrastructure/

  project/                                    domain/project/
  benchmark/                                  domain/benchmark/ / application/benchmark/
  publication/                                domain/publication/ / application/publication/
  settings/                                   domain/settings/ / application/settings/

  common/                                     domain/shared/ (исключения)
                                              application/shared/ (порты: IdentityPort, ClockPort, …)

  platform/                                   bootstrap/
  HgdSdlcApplication                          bootstrap/HgdSdlcApplication
```

---

## Фазы миграции

### Фаза 0 — Подготовка (1–2 дня)

**Цель**: создать условия для безопасной итерационной миграции без поломки приложения.

#### 0.1 Добавить ArchUnit зависимость и пустой тест

```kotlin
// build.gradle.kts
testImplementation("com.tngtech.archunit:archunit-junit5:1.3.0")
```

```java
// ArchitectureTest.java — пока пустой каркас
@AnalyzeClasses(packages = "ru.hgd.sdlc")
class ArchitectureTest {}
```

#### 0.2 Зафиксировать текущий API smoke-test

Создать интеграционный тест, который делает HTTP-запросы к основным эндпойнтам.
Он будет гарантировать, что рефакторинг не ломает контракты.

#### 0.3 Создать целевые пакеты (пустые)

```
ru.hgd.sdlc.domain.*
ru.hgd.sdlc.application.*
ru.hgd.sdlc.adapters.rest
ru.hgd.sdlc.adapters.persistence
ru.hgd.sdlc.adapters.plugin
ru.hgd.sdlc.bootstrap
```

---

### Фаза 1 — Миграция `domain` (2–3 дня)

**Цель**: перенести доменные классы в `domain/`. JPA-аннотации на доменных объектах **сохраняются** —
доменный класс является одновременно JPA entity.

#### 1.1 Разделить домены

| Текущий пакет | Целевой пакет в `domain/` | Классы |
|---|---|---|
| `auth.domain` | `domain.auth` | User, Role |
| `flow.domain` | `domain.workflow` | FlowModel, NodeModel, PathRequirement, FlowStatus и т.д. |
| `runtime.domain` | `domain.execution` | Run, RunStatus, GateStatus, ArtifactType и т.д. |
| `rule.domain` + `skill.domain` | `domain.catalog` | Rule, Skill, LifecycleStatus |
| `project.domain` | `domain.project` | Project, ProjectStatus |
| `benchmark.domain` | `domain.benchmark` | BenchmarkRun, BenchmarkStatus |
| `publication.domain` | `domain.publication` | PublicationPipeline |
| `settings.domain` | `domain.settings` | Setting |
| `common` (исключения) | `domain.shared` | EntityNotFoundException, ValidationException, ConflictException, ForbiddenException |

Отдельные `*Entity`-классы и `*EntityMapper` не создаются.

#### 1.2 ArchUnit-правило после фазы 1

```java
noClasses().that().resideInAPackage("ru.hgd.sdlc.domain..")
    .should().dependOnClassesThat()
    .resideInAnyPackage("org.springframework..", "com.fasterxml..");
```

---

### Фаза 2 — Миграция `application` (5–7 дней)

**Цель**: превратить текущие сервисы в явные use case, стандартизировать порты.

#### 2.1 Перенести порты в `application/shared/`

Текущие порты в `runtime.application.port.*`:
- `IdentityPort` → `application.shared.IdentityPort`
- `ClockPort` → `application.shared.ClockPort`
- `WorkspacePort` → `application.shared.WorkspacePort`
- `ProcessExecutionPort` → `application.shared.ProcessExecutionPort`

Создать порты для доменов, которых сейчас нет:
- `application.workflow.FlowRepository`
- `application.catalog.RuleRepository`, `SkillRepository`
- `application.project.ProjectRepository`
- `application.auth.UserRepository`

#### 2.2 Разбить сервисы на use case

Текущие сервисы — монолитные, делают несколько вещей.
Каждый публичный метод сервиса → отдельный use case.

**Пример для `runtime`:**

```
RuntimeCommandService:
  startRun()          → application/execution/start/StartRunUseCase + StartRunService
  approveGate()       → application/execution/approve/ApproveGateUseCase + ApproveGateService
  reworkGate()        → application/execution/rework/ReworkGateUseCase + ReworkGateService
  submitInput()       → application/execution/input/SubmitInputUseCase + SubmitInputService
  cancelRun()         → application/execution/cancel/CancelRunUseCase + CancelRunService

RuntimeQueryService:
  findRun()           → application/execution/find/FindRunUseCase + FindRunService
  listRuns()          → application/execution/list/ListRunsUseCase + ListRunsService
  getAuditLog()       → application/execution/audit/GetAuditLogUseCase + GetAuditLogService
```

**Пример для `flow`:**

```
FlowService:
  saveFlow()          → application/workflow/save/SaveFlowUseCase
  findFlow()          → application/workflow/find/FindFlowUseCase
  listFlows()         → application/workflow/list/ListFlowsUseCase
  archiveFlow()       → application/workflow/archive/ArchiveFlowUseCase
```

#### 2.3 Убрать Spring/JPA из application

- Убрать `@Service` из use case классов → заменить на `@Component` только в bootstrap или убрать совсем, управляя через конфигурацию
- Убрать `@Transactional` из use case → перенести в persistence-реализацию порта
- Use case принимает Command/Query record, возвращает Result record

**Структура use case пакета:**
```
application/execution/start/
  StartRunUseCase.java        ← интерфейс
  StartRunService.java        ← реализация
  StartRunCommand.java        ← входная модель
  StartRunResult.java         ← результат (если нетривиальный)
```

#### 2.4 Перенести CodingAgentStrategy в `application`

Текущий `CodingAgentStrategy` — это порт (интерфейс).
Интерфейс → `application.shared.CodingAgentPort` или `application.execution.CodingAgentPort`.
Реализации (Claude, Gigacode, Qwen) → `adapters.plugin`.

#### 2.5 ArchUnit-правило после фазы 2

```java
noClasses().that().resideInAPackage("ru.hgd.sdlc.application..")
    .should().dependOnClassesThat()
    .resideInAnyPackage(
        "jakarta.persistence..",
        "org.springframework.web..",
        "ru.hgd.sdlc.adapters.."
    );
```

---

### Фаза 3 — Миграция `adapters/rest` (3–4 дня)

**Цель**: все контроллеры в одном месте, единый `GlobalExceptionHandler`, envelope ответов.

#### 3.1 Переместить контроллеры

```
auth.api.AuthController           → adapters.rest.auth.AuthController
auth.api.UserManagementController → adapters.rest.auth.UserManagementController
flow.api.FlowController           → adapters.rest.workflow.FlowController
runtime.api.RuntimeController     → adapters.rest.execution.RuntimeController
rule.api.RuleController           → adapters.rest.catalog.RuleController
skill.api.SkillController         → adapters.rest.catalog.SkillController
project.api.ProjectController     → adapters.rest.project.ProjectController
benchmark.api.BenchmarkController → adapters.rest.benchmark.BenchmarkController
settings.api.SettingsController   → adapters.rest.settings.SettingsController
publication.api.*Controller       → adapters.rest.publication.*Controller
dashboard.api.DashboardController → adapters.rest.dashboard.DashboardController
```

#### 3.2 Унифицировать обработку ошибок

Текущая ситуация: `@ExceptionHandler` в каждом контроллере (30 штук).  
Цель: один `GlobalExceptionHandler` в `adapters.rest`.

```java
@RestControllerAdvice
class GlobalExceptionHandler {
    @ExceptionHandler(EntityNotFoundException.class)
    ResponseEntity<ApiResponse<?>> handleNotFound(EntityNotFoundException e) { … }

    @ExceptionHandler(ValidationException.class)
    ResponseEntity<ApiResponse<?>> handleValidation(ValidationException e) { … }
    …
}
```

#### 3.3 Создать WebMapper для каждого контроллера

Контроллер не маппит вручную — делегирует маппер.

```java
// adapters/rest/execution/RunWebMapper.java
@Component
class RunWebMapper {
    RunResponse toResponse(RunResult result) { … }
    StartRunCommand toCommand(StartRunRequest request) { … }
}
```

#### 3.4 Ввести ApiResponse envelope

```java
record ApiResponse<T>(T data) {
    static <T> ApiResponse<T> ok(T data) { … }
}
record ApiError(String code, String message, List<FieldError> details) {}
```

---

### Фаза 4 — Миграция `adapters/persistence` (3–4 дня)

**Цель**: Spring Data репозитории и реализации портов — только в этом пакете.
Отдельных entity-классов нет — доменные классы используются напрямую.

#### 4.1 Создать Spring Data интерфейсы

```java
// adapters/persistence/execution/RunJpaRepository.java
interface RunJpaRepository extends JpaRepository<Run, UUID> {
    @Query("…") List<Run> findActiveRuns(…);
}
```

#### 4.2 Реализовать порты через адаптеры

```java
// adapters/persistence/execution/RunRepositoryImpl.java
@Repository
@Transactional
class RunRepositoryImpl implements RunRepository {  // RunRepository — из application
    private final RunJpaRepository jpa;

    @Override
    public Optional<Run> findById(UUID id) {
        return jpa.findById(id);
    }

    @Override
    public Run save(Run run) {
        return jpa.save(run);
    }
}
```

Маппинг не нужен — доменный объект и есть JPA entity.

#### 4.3 Убрать @Transactional из use case сервисов

После переноса в `RunRepositoryImpl` удалить `@Transactional` из `StartRunService` и аналогов.

---

### Фаза 5 — Миграция `adapters/plugin` (2–3 дня)

**Цель**: реализации CodingAgentStrategy и NodeExecutor — в `adapters/plugin`.

#### 5.1 Перенести стратегии агентов

```
runtime.application.strategy.ClaudeCodingAgentStrategy  → adapters.plugin.agent.ClaudeAgentAdapter
runtime.application.strategy.GigacodeCodingAgentStrategy → adapters.plugin.agent.GigacodeAgentAdapter
runtime.application.strategy.QwenCodingAgentStrategy     → adapters.plugin.agent.QwenAgentAdapter
```

Эти классы реализуют `CodingAgentPort` из `application`.

#### 5.2 Перенести NodeExecutor реализации

```
runtime.application.service.CommandNodeExecutor  → adapters.plugin.executor.CommandNodeExecutor
runtime.application.service.AiNodeExecutor       → adapters.plugin.executor.AiNodeExecutor
runtime.application.service.HumanApprovalNodeExecutor → adapters.plugin.executor.HumanApprovalNodeExecutor
runtime.application.service.HumanInputNodeExecutor    → adapters.plugin.executor.HumanInputNodeExecutor
runtime.application.service.TerminalNodeExecutor      → adapters.plugin.executor.TerminalNodeExecutor
```

---

### Фаза 6 — `bootstrap` (1 день)

**Цель**: собрать всё в одном месте, убрать разрозненные `@Configuration` из модулей.

#### 6.1 Переместить entrypoint и конфигурации

```
HgdSdlcApplication              → bootstrap.HgdSdlcApplication
platform.SecurityConfig         → bootstrap.SecurityConfig
platform.AuthFilter             → bootstrap.AuthFilter (или adapters.rest.AuthFilter)
```

#### 6.2 DI wiring

Создать явные `@Bean`-конфигурации, которые связывают:
- `RunRepositoryImpl` → `RunRepository`
- `ClaudeAgentAdapter` → `CodingAgentPort`
- и т.д.

---

### Фаза 7 — Очистка и ArchUnit (2 дня)

#### 7.1 Удалить старые пакеты

После завершения миграции удалить пустые старые пакеты:
`auth/`, `flow/`, `runtime/`, `rule/`, `skill/`, `project/`, `benchmark/`, `publication/`, `settings/`, `common/`, `platform/`, `dashboard/`, `idempotency/`

#### 7.2 Активировать все ArchUnit-правила

```java
@AnalyzeClasses(packages = "ru.hgd.sdlc")
class ArchitectureTest {

    // domain не зависит от spring-framework и jackson (JPA разрешён)
    @ArchTest
    static final ArchRule domainIsClean = noClasses()
        .that().resideInAPackage("..domain..")
        .should().dependOnClassesThat()
        .resideInAnyPackage("org.springframework..", "com.fasterxml..");

    // application не зависит от адаптеров и Jakarta Persistence
    @ArchTest
    static final ArchRule applicationIsClean = noClasses()
        .that().resideInAPackage("..application..")
        .should().dependOnClassesThat()
        .resideInAnyPackage("jakarta.persistence..", "org.springframework.web..", "..adapters..");

    // контроллеры не вызывают persistence напрямую
    @ArchTest
    static final ArchRule controllersDontCallRepositories = noClasses()
        .that().areAnnotatedWith(RestController.class)
        .should().dependOnClassesThat()
        .resideInAPackage("..adapters.persistence..");
}
```

---

## Приоритизация

Если нельзя делать всё сразу — начинать с фаз в таком порядке:

1. **Фаза 0** — обязательно, без неё рефакторинг опасен
2. **Фаза 1 (только domain/shared)** — перенести исключения из `common` в `domain.shared`
3. **Фаза 3 — GlobalExceptionHandler** — быстрая победа, устраняет 30 дублирующихся `@ExceptionHandler`
4. **Фаза 1 + 4 (settings, project)** — простые модули, низкий риск; persistence сразу за domain
5. **Дальше по домену**: auth → catalog → flow → runtime

Фаза 1 стала быстрее по сравнению с изначальным планом — нет этапа разбивки на Entity/Domain/Mapper.
**runtime** мигрировать последним — самый сложный (79 классов, циклические зависимости на flow/rule/settings).

---

## Риски

| Риск | Митигация |
|---|---|
| Циклические зависимости между доменами | Runtime зависит от flow, rule, settings — это нормально на уровне application портов, но не на уровне domain |
| Перебои в работе при переименовании пакетов | IntelliJ Refactor → Move с обновлением всех импортов |
| Регрессии в HTTP API | Smoke-тесты из фазы 0 |
| Транзакционные проблемы после переноса @Transactional | Интеграционные тесты с реальной БД |
| `idempotency` не имеет явного домена | Перенести как `domain.shared.idempotency` или `adapters.persistence.idempotency` |
