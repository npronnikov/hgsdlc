# План реализации Module Boundary Cleanup

## Краткое резюме

Завершить разделение backend на модули с явно определёнными владельцами операций. Устранить зависимости проектной авторизации, наблюдаемости Worker и настроек моделей от чужой реализации, сузить Gradle exports и закрепить достигнутые границы существующими проверками CI. Работа состоит из шести этапов. Основные риски связаны с правами доступа, Worker incarnation, транзакцией изменения настроек и составом classpath каждой runtime role.

Этап P1 начинается на принятой ревизии [P0 — Command Reliability](../2026-12-19-command-reliability/plan.md). Зафиксировать её SHA перед началом работы. Исторический baseline Spring & Runtime Composition — `a10bfa1a19d8ebe7a057e8061f66efc5bc5233b5`. Его [журнал приёмки](../2026-12-18-spring-runtime-composition/execution-journal.md) фиксирует 4240 passed backend, 33 объяснённых skips, 18/18 PostgreSQL migration cases, 109/109 E2E и успешную приёмку Kubernetes с двумя Control Plane и двумя Worker. Эти результаты вместе с приёмкой P0 используются как исходное покрытие для P1.

### Подтверждённые проблемы и ожидаемый эффект

| Существующая проблема | Целевой результат | Приоритет |
| --- | --- | --- |
| `AuthorizationService` самостоятельно создаёт `ProjectAuthorization`. `RunAccess` наследует `ProjectAccess`, а `AuthorizeUseCase` и `AuthorizationViews` содержат проектные операции. | Единственная owner policy в Projects. Проектные клиенты, включая Benchmark и Assistant, используют `ProjectAccess`. Run/Gate/Schedule guards принадлежат Orchestration. | Высокий |
| `SecurityConfig` получает `AuthorizeUseCase` ради одной проверки `canViewAnalytics`. | Security использует существующую Identity policy напрямую. | Высокий |
| `analytics:observability` зависит от `WorkerRouteDirectory`, nested types `WorkerRegistryRepository` и двух DTO из реализации Orchestration. | Observability компилируется против публичных контрактов и полностью освобождается от Gradle-зависимости на `:modules:orchestration`. | Высокий |
| Runtime Settings обращается к `CodingAgentCheckService`, `RunModelResolutionService` и `WorkerModelCatalogStore`. | Три существующие model operations доступны через узкие owner contracts с прежней семантикой. | Высокий |
| Orchestration реэкспортирует 11 проектов через `api`. В частности, `orchestration:execution` объявляет только `:modules:orchestration`, хотя использует типы нескольких доменов. | Прямые используемые зависимости объявлены явно. Экспортируются только поддерживаемые публичные контракты. | Высокий |
| Текущие ArchUnit rules частично основаны на namespaces и выборе верхнеуровневых repository types. | Доказуемая защита исправленных связей по фактическим Gradle-артефактам, включая nested types. Существующие проверки ownership и ролей продолжают работать. | Высокий |

### Границы этапа и последующее развитие

P1 ограничен перечисленными проблемами. Baseline для этих ограничений — принятая ревизия P0. Сохраняются текущие Gradle-подпроекты, Java FQCN, бизнес-поведение, публичные URI и JSON, RBAC, схема БД, Liquibase history, PostgreSQL grants, SQL, транзакционные границы и topology Standalone / Control Plane / Worker. Допустимо переместить два существующих detached DTO в `orchestration-api` с сохранением FQCN и состава полей. Допустимо сужать Java-контракты и обновлять их фактических потребителей в одном компилируемом срезе.

Публичные команды, переведённые на `OperationGateway` в P0, сохраняют атомарность бизнес-изменения и квитанции, привязку новой пользовательской квитанции к UUID автора, текущую проверку доступа перед replay, совместимость квитанций и порядок блокировок. Baseline схемы включает добавленное в P0 поле `idempotency_keys.actor_user_id`. P1 проверяет и сужает их authorization/Gradle dependencies лишь по фактическому состоянию после P0. Если потребитель уже использует допустимый owner contract, работа в этой части считается выполненной после проверки. Координация тика, node executor и `StepResult` принадлежат отдельному P2.

Последовательность P0–P3 и последующее развитие определены в [общей дорожной карте](../README.md). После P1 требуется снять исходную нагрузку для P3 перед изменением ядра Run в P2. Существующие замечания по междоменным SQL-записям Benchmark из `RunCleanupTxService` и `CatalogExecutionSnapshots`, блокировкам Run/Gate из `BenchmarkGateOwnership`, frontend и Shared Kernel остаются в продуктовом бэклоге с учётом конкретных сценариев.

## Архитектурные решения

- Владение бизнес-операциями определяется Gradle-артефактом и его доменным семейством. Исторический namespace используется как дополнительный смысловой признак. Публичный межмодульный контракт принадлежит владельцу операции и использует detached values. Одно семейство может включать API, core и execution/workflow artifacts. Перенос типа в `orchestration-api` обосновывается конкретным внешним потребителем и поддерживаемой операцией этого владельца. Техническая доступность типа после сужения classpath сама по себе не обосновывает его публикацию в API. Допустимые публичные модели остаются у их доменных владельцев.
- Для разделения Project и Run authorization использовать действующий `ProjectAccess`. Сохранить оставшиеся необходимые Identity guards и mixed Run authorization в действующих сервисах. Отдельные access interfaces для каждого контроллера избыточны.
- Для Observability использовать новый публичный routing contract в существующем `orchestration-api`. Два простых monitoring records уже используются на границах модулей и могут быть перемещены туда же. Регистрация, placement, leases, exit/recovery и актуальный routing cache остаются в Orchestration.
- Для Runtime Settings использовать три небольших inbound contracts. `RunModelResolutionService`, `CodingAgentCheckService` и `WorkerModelCatalogStoreImpl` сохраняют свою работу. Runtime Settings уже использует допустимые execution settings/agent types, поэтому полный разрыв зависимости с Orchestration не требуется на этом этапе.
- Gradle `api` оправдан, если внешний потребитель должен видеть экспортируемый тип для использования публичного контракта, включая generic и nested types, либо API artifact сознательно предоставляет повторный экспорт. Прямые production dependencies объявляются по фактически используемым типам. Внутренние зависимости используют `implementation`; test/E2E declarations имеют соответствующие scopes. Снижение количества `api` само по себе не является критерием качества.
- Архитектурная защита строится поверх действующих `ArchitectureTest`, `RuntimeArchitectureTest` и `verifyBackendModuleGraph`. Общие правила ownership/JPA и role isolation сохраняются, а целевые ограничения добавляются по мере исправления. Одноразовый compiled dependency inventory используется для анализа; обязательный универсальный bytecode-анализатор, генератор allowlist и параллельная система описания графа не нужны.
- Синхронные owner operations, единый transaction manager, durability и fencing сохраняются. Java-порты не меняют owner routing или границу транзакции. Все изменения объединяются с wiring, необходимыми Gradle declarations и тестами в компилируемые срезы.

### Организация работы и проверки

- Работать по `AGENTS.md`, [спецификации Control Plane / Execution Plane](../../../spec/architecture/control-plane-execution-plane.md) и [backend-role-authority](../../../../openspec/specs/backend-role-authority/spec.md). Применять смежные specs для изменяемых сценариев.
- Из `backend/` на каждом срезе с Java 21 выполнить `./gradlew compileJava :verifyBackendModuleGraph`, `./gradlew :standalone:test --tests '*ArchitectureTest'` и соответствующие целевые тесты владельцев/потребителей. При изменении Java-контрактов или Gradle scopes проверить `testClasses :standalone:e2eClasses` и затронутые classpaths. При изменении регистрации проверить context tests затронутых ролей (`ApiModuleContextTest`, `WorkerModuleContextTest`, `ApplicationRoleContextTest` и `StandaloneCompositionContractTest` по необходимости). Gradle `--tests` указывать задаче проекта, которому принадлежит suite. Полную backend/E2E регрессию, packaged role smoke и инвентаризацию восьми конфигураций ролей выполнить на итоговой ревизии в шаге 6; промежуточные проверки ориентированы на текущий срез и фактическую область воздействия.
- Вести `execution-journal.md` рядом с планом. Фиксировать исходную/принятую ревизию, фактическое изменение зависимости, существенные решения, результаты тестов, skips/failures и оставшийся долг. Использовать воспроизводимый список классов и зависимостей при необходимости. Каждый срез оформлять атомарным Conventional Commit.
- Сохранить существующие тестовые сценарии. Новые тесты требуются для конкретного непокрытого риска, например преобразования incarnation на новой границе или transaction rollback при изменении model configuration.

## Шаги реализации

### Шаг 1 — Исходная проверка и ограниченный аудит зависимостей (medium)

**Цель** — подтвердить исходное состояние, фактических потребителей и объём работы до изменения production-кода.

**Файлы**

- `backend/build.gradle.kts`, `backend/settings.gradle.kts`, `backend/**/build.gradle.kts` — текущие declarations и `expectedDirectDependencies` / `expectedResolvedProjects`.
- `backend/standalone/src/test/java/ru/hgd/sdlc/ArchitectureTest.java`, `runtime/RuntimeArchitectureTest.java` — существующие ownership и role rules. Переиспользовать `moduleOrigin(JavaClass)`.
- `backend/standalone/src/test/java/ru/hgd/sdlc/bootstrap/RoleCompositionInventoryTest.java` и материалы [предыдущего этапа](../2026-12-18-spring-runtime-composition/execution-journal.md).

**Детали реализации**

1. Зафиксировать baseline SHA принятого P0, Java 21 и рабочие изменения. Переиспользовать результаты полной приёмки Spring & Runtime Composition и свежих проверок P0, подтвердить сохранение затронутых в P0 контрактов. Проверить исходную компиляцию, `verifyBackendModuleGraph` и две архитектурные suites. Полную свежую регрессию провести в шаге 6.
2. Составить список production callers методов `ProjectAccess`, включая вызовы через `AuthorizationService`, `RunAccess`, `AuthorizeUseCase` и `AuthorizationViews`. Проверять и типизированные, и прямые ссылки на методы. Отдельно отметить смешанных потребителей, которым также нужны Run/Gate/Identity guards, и актуальные access callbacks `OperationGateway` из P0. Историческая таблица потребителей шага 2 служит отправной точкой. Если P0 перенёс проверку в owner use case, учитывать фактического владельца вызова.
3. Проверить зависимости `analytics:observability` и `runtime-settings` по compiled/source references. Дополнить аудит всех проектных `api` exports и transitive project uses на шаге 5. Для классов с общими packages использовать физический origin класса, включая nested types, и учитывать generic signatures. Для разового inventory разрешено использовать существующий ArchUnit importer, `jdeps` / `javap` или иной простой воспроизводимый анализ compiled classes. Список `import` служит подсказкой и проверкой состава, включая анализ типов из общего package.
4. Выделить компактный список текущих нарушений, исправляемых в P1, и известных значимых остаточных связей. Отразить в журнале непосредственные owner/consumer test suites и уже существующие safeguards. Общий реестр каждого допустимого class-to-class edge не требуется.
5. Проверить исходные негативные сценарии, относящиеся к P1. Project scope должен возвращать прежний 404/403, Worker routing — отклонять stale incarnation, сохранение default model — требовать успешный check и работать в действующей transaction boundary. При необходимости воспроизвести существующие тесты перед соответствующим изменением.

**Зависит от** — принятого P0 — Command Reliability.

**Проверка** — baseline gate проходит; целевые потребители и реальное размещение типов известны; планируемые исправления имеют конкретные acceptance checks. Выявленные дополнительные системные проблемы зафиксированы для последующих этапов.

### Шаг 2 — Отделить проектную авторизацию от Orchestration (high)

**Цель** — сосредоточить проектные guards в Projects, сохранить общий смысл авторизации и убрать из публичных access contracts Orchestration проектные операции.

**Файлы**

- `backend/modules/projects/src/main/java/ru/hgd/sdlc/application/project/{ProjectAuthorization.java,port/in/ProjectAccess.java}`, `bootstrap/projects/ProjectPersistenceConfiguration.java`.
- `backend/modules/orchestration/src/main/java/ru/hgd/sdlc/application/authz/AuthorizationService.java`, `port/in/{RunAccess,AuthorizeUseCase,AuthorizationViews}.java`.
- `backend/modules/identity/src/main/java/ru/hgd/sdlc/application/authz/IdentityAuthorization.java`, `backend/runtime-composition/src/main/java/ru/hgd/sdlc/bootstrap/SecurityConfig.java`.
- Control Plane project/launch, benchmark, webhook, runtime REST и Worker Assistant callers, перечисленные ниже. Соответствующие tests, role factory methods и минимальные Spring contexts.

**Детали реализации**

1. Убрать `RunAccess extends ProjectAccess` и ручное создание `new ProjectAuthorization(projectRepository, teamRepository)` из `AuthorizationService`. Инъецировать зарегистрированный owner `ProjectAccess`. Убедиться, что существует единственный bean, assignable to `ProjectAccess`. Внутренние операции Orchestration `listAccessibleRunsByProject` и `listAccessibleSchedules` продолжают проверять видимость проекта через этот порт. `ProjectQueries` и `TeamIdentityQueries` остаются для текущих Run/team projections, где реально нужны.
2. Перевести оставшиеся чисто проектные authorization calls на `ProjectAccess`. Сохранить уже исправленные в P0 обращения к owner policy. При делегировании команды в Benchmark owner актуальный project guard сохраняется у этого owner и выполняется на каждом replay. Исходная выборка классов до P0:

   | Группа | Потребители |
   | --- | --- |
   | Control Plane / Projects & launch | `ProjectMcpSettingsController`, `ExternalGateAdapterController`, `ExternalGatePreflightService`, `RunModelPreflightService`, `RunMcpPreflightService`, `RunCreationFacade`, `RunCreationController` |
   | Control Plane / Benchmark | `BenchmarkDefinitionController`, `BenchmarkBasketController`, `BenchmarkCommandController`, `BenchmarkRunReadController`, `BenchmarkRunDeletionController`, `BenchmarkReportReadController` |
   | Worker / Assistant | `ProjectPageContextResolver`, `BenchPageContextResolver`, `BenchmarkAssistantRunReader` |

3. В смешанных consumers `ProjectController`, `WebhookController`, `RunScheduleController`, `RunStreamAccess`, `RunContextFetcher` и `RunScopePageContextResolver` использовать `ProjectAccess` для операций Project и действующий Run/Identity contract для других guards. Использовать итоговый список шага 1 и компилятор для проверки остальных consumers. Сохранить поведение `ProjectLaunchProfileService`, `BenchmarkSourceAccess`, `BenchmarkJudgeLogLookup`, `RunCreationPreparationService`, уже использующих `ProjectAccess`. Первые три выбирают owner bean через `@Qualifier("projectAuthorization")`; после устранения двух реализаций удалить избыточные qualifiers. Последний использует Lombok constructor с полем `authorizationService`; проверить, что теперь внедряется именно owner `ProjectAuthorization`.
4. Удалить из `AuthorizeUseCase`, `AuthorizationViews` и `AuthorizationService` больше не используемые проектные операции (`requireProjectView`, `listAccessibleProjects` и project-only delegates, включая create/edit/archive/launch, MCP/external gate/webhook/rules/templates). `isPlatformOperator` и оставшиеся Identity/Run obligations сохраняются у действующих mixed consumers. Проверить отсутствие bypass авторизации при переносе. При наличии вспомогательных вызовов в Orchestration использовать owner `ProjectAccess` внутри текущих методов.
5. В `SecurityConfig.securityFilterChain` убрать параметр `AuthorizeUseCase`. В matcher Analytics вызывать `IdentityAuthorization.canViewAnalytics(user)`, как уже делает `AuthorizationService`. Сохранить predicate текущего principal, filter order, public/internal matchers, session/API-key/OIDC semantics и SSE авторизацию. Остальные части authorization facade (в том числе `permissions`, actor capabilities, managed Run/Gate guards) остаются предметом будущего локального упрощения.
6. Перенести или адаптировать существующие проверки проектной матрицы `AuthorizationServiceTest` для owner policy, сохранив каждую проверку. В orchestration tests использовать injection реального `ProjectAuthorization`/mock `ProjectAccess` согласно проверяемому поведению. Исправить Spring fixtures, вручную вызываемые constructors, `@MockBean` и тесты project consumers. Сохранить отсутствие лишних `ProjectAccess` beans.
7. Добавить в текущий ArchUnit test целевые проверки. `RunAccess` не является подтипом `ProjectAccess`; project-specific methods удалены из трёх execution authorization contracts и их facade. В `ArchitectureTest.securityConfigurationUsesTheAuthorizationPort()` уже запрещена зависимость `SecurityConfig` от concrete `AuthorizationService`. Обновить и переименовать эту существующую проверку, например в `securityConfigurationUsesIdentityAuthorization`, чтобы она запрещала обе зависимости Orchestration (`AuthorizationService` и `AuthorizeUseCase`) и подтверждала прямое использование `IdentityAuthorization`. Остальные архитектурные проверки актуализировать в том же срезе по изменённым контрактам, сохраняя исходные полезные ограничения. Прямые проектные authorization consumers используют `ProjectAccess`; при делегировании owner-команде проверять связь в фактическом owner. Для части потребителей допустима runtime dependency по другим фактическим вызовам, например idempotency или запуску Run, поэтому правила формулировать на уровне конкретной authorization связи. Binding/registration `ProjectAuthorization` внутри Projects допустимы. В `RuntimeArchitectureTest.apiDependsOnlyOnRuntimeCommandAndQueryServices` разрешить конкретный публичный `ProjectAccess` для Run creation/schedule adapters, поскольку сейчас allowlist допускает authorization package Orchestration, но отсутствует `ProjectAccess`. Сохранить ограничения на остальные зависимости runtime REST.

**Зависит от** — шага 1. При необходимости разделить на два компилируемых среза. Первый одновременно убирает наследование `ProjectAccess`, внедряет единственный owner bean и переключает callers затронутых методов; второй удаляет оставшиеся временные delegates и закрывает SecurityConfig. Каждый срез проходит context gate.

**Проверка** — `:modules:projects:test`, `:modules:orchestration:test --tests '*AuthorizationServiceTest'`, `:runtime-composition:test --tests '*AuthorizationPersistenceContextTest'`, `:control-plane:test`, `:worker:test`. В `:standalone:test` проверить `ProjectControllerTest`, `ProjectLaunchProfileControllerTest`, `ProjectRulesTemplateControllerTest`, `ProjectMcpSettingsControllerTest`, `ExternalGatePreflightAuthorizationTest`, `RunModelPreflightServiceTest`, `RunMcpPreflightServiceTest`, `RunCreationPreparationServiceTest`, `OwnedRunCreationPostgresTest`, `BenchmarkAuthorizationIntegrationTest`, `RunContextFetcherTest`, `BenchPageContextResolverTest`, `AssistantPageContextServiceTest`, `AuthControllerTest`, `UserManagementControllerTest`, `OidcEnabledSecurityTest`, `RunStreamAccessTest`, `InputGatePermissionsControllerTest`. `ApiRolePostgresTest` и `WorkerRolePostgresTest` выполняются в своих проектах.

Критерий поведения — прежние positive/negative outcomes для ADMIN, FLOW_CONFIGURATOR, canonical/legacy team roles, inactive/anonymous, own/foreign/missing project; различия capability metadata и operation guards сохраняются. В частности, общий capability не даёт доступ к чужому проекту, revoked session/API key остаются недействительными, доступ к Gate/Run по-прежнему проверяется владельцем. Базовый gate проходит.

### Шаг 3 — Полностью изолировать Analytics Observability (medium)

**Цель** — убрать зависимость `:modules:analytics:observability` от `:modules:orchestration`, включая типы repository и внутреннюю маршрутизацию, сохранив прежнее локальное/удалённое чтение.

**Файлы**

- `backend/modules/orchestration-api/src/main/java/ru/hgd/sdlc/application/execution/port/in/` — `WorkerRoutingQueries`.
- `backend/modules/orchestration/src/main/java/ru/hgd/sdlc/application/execution/service/WorkerRouteDirectory.java`, `application/execution/port/out/WorkerRegistryRepository.java`.
- `backend/modules/orchestration/src/main/java/ru/hgd/sdlc/application/execution/result/{AcpRuntimeStatusSnapshot,DiskSpaceInfo}.java` — перенести в одноимённый package существующего `orchestration-api`; сохранить FQCN, API и реализацию records.
- `backend/modules/analytics/observability/src/main/java/ru/hgd/sdlc/application/serverstate/service/WorkerLiveObservability.java`, `port/out/{LocalWorkerObservability,LocalWorkerMetricOwnership,WorkerObservabilityTransport}.java`, `adapters/http/sse/AppLogEventStream.java`.
- `backend/runtime-composition/src/main/java/ru/hgd/sdlc/adapters/internal/worker/WorkerObservabilityHttpClient.java`, `bootstrap/analytics/WorkerMetricBindingsConfiguration.java`.
- `backend/worker/src/main/java/ru/hgd/sdlc/application/serverstate/service/WorkerObservabilityProbe.java`, `adapters/internal/worker/WorkerObservabilityController.java`, `bootstrap/WorkerMetricOwnershipConfiguration.java`; `ApiObservabilityConfiguration` / `WorkerObservabilityHttpConfiguration` при необходимости.
- `backend/modules/analytics/observability/build.gradle.kts`, source-set dependencies затронутых проектов и `backend/build.gradle.kts`.

**Детали реализации**

1. Добавить минимальный API маршрутизации в существующий `orchestration-api`.

   ```java
   public interface WorkerRoutingQueries {
       record WorkerIdentity(String workerId, UUID incarnationId) {}
       record WorkerRoute(WorkerIdentity identity, URI endpoint) {}

       Optional<WorkerRoute> findRoute(String workerId);
       void refreshAfterRouteMismatch(WorkerIdentity rejected);
   }
   ```

   `WorkerIdentity` сохраняет действующую проверку worker ID (1–160 символов, nonblank) и non-null incarnation. `WorkerRoute` передаёт поля, используемые Observability. Существующий `WorkerRouteDirectory` реализует контракт через `lookup` и `refreshAfterMismatch`, используя прежний cache. Другие callers `WorkerRouteDirectory`, registration и repository types продолжают работать через свои контракты.
2. Переместить `AcpRuntimeStatusSnapshot` и `DiskSpaceInfo` в `orchestration-api`. Они содержат только JDK values, и являются частью публичного monitoring API. Сохранить вложенные `Pool` и `ProcessSnapshot`, конструкторы и методы record. Исходные `.java` в Orchestration удалить в том же срезе, чтобы каждый FQCN имел единственного владельца.
3. Перевести весь `analytics:observability` и перечисленные role adapters на новые routing values и существующие public records. В `WorkerObservabilityProbe` сравнивать workerId/incarnationId по значениям либо преобразовывать к текущему owner identity при вызове существующих guards. `WorkerMetricOwnershipConfiguration` маппит session identity, `WorkerMetricBindingsConfiguration` продолжает преобразование в существующий `WorkerMetricBindings.Owner`. Сохранить структуру `WorkerObservation`, `WorkerQueuedRunCounts`, local optional probe, metric owner guards и запрет обслуживания устаревшей incarnation. В `AppLogEventStream` сохранить wire payload, cursor, события и проверку актуальности при отправке.
4. Заменить `api(project(":modules:orchestration"))` в Observability на необходимые `:modules:orchestration-api` и `:modules:analytics-api`, с `api` для типов публичных сигнатур. Объявить прямой `:shared-kernel` и определить scope `:modules:http-streaming` по реальному использованию и публичным сигнатурам. Обновить central graph expectations и direct source-set dependencies потребителей, затронутых удалением широкого re-export.
5. Проверить отсутствие любых class dependencies Observability на implementation artifact `:modules:orchestration`, включая nested types. Добавить явный запрет в `ArchitectureTest` по фактическому origin. Дополнительно проконтролировать compile/runtime classpaths Observability и наличие обоих DTO единожды из `orchestration-api`.
6. Проверить текущую семантику `WorkerRouteDirectory` (TTL, fallback cached route при отказе БД, refresh после mismatch, адрес и incarnation), HTTP URL/headers и кодирование worker ID, 401/403, offline/unreachable, local/remote probe и логирование. HTTP response identity должна соответствовать запрошенной incarnation, stale identity отклоняется. Новая маршрутизация использует действующую access policy и existing owner guards.

**Зависит от** — шага 1. Может выполняться после шага 2 независимым срезом.

**Проверка** — `:modules:orchestration:test --tests '*WorkerRouteDirectoryTest'`, `:modules:analytics:observability:test`, `:runtime-composition:test`, `:control-plane:test`, `:worker:test`. В Standalone `WorkerObservabilityPostgresTest`, `AppLogsControllerTest`, `WorkerSplitOwnerHttpPostgresTest`, `OwnedStandaloneRuntimePostgresTest` и базовый gate. При необходимости targeted E2E через `testing/e2e/scripts/run-local.sh -- tests/settings-worker-monitoring.spec.ts`. Acceptance включает отсутствие Orchestration implementation в classpath самого Observability и сохранённые public/private responses. Наличие Orchestration как самостоятельной зависимости Control Plane или Worker допускается для их прочих функций.

### Шаг 4 — Сузить операции model catalog для Runtime Settings (medium)

**Цель** — освободить Runtime Settings от внутренних типов model resolution/check/store, сохранив текущие конфигурационные операции и формы ответов.

**Файлы**

- `backend/modules/runtime-settings/src/main/java/ru/hgd/sdlc/application/settings/{FirstRunDefaultModel,RuntimeSettingsAssembler}.java`, `application/assistant/service/AssistantModelCatalog.java`.
- `backend/modules/orchestration/src/main/java/ru/hgd/sdlc/application/execution/service/{CodingAgentCheckService,RunModelResolutionService}.java`, `port/out/WorkerModelCatalogStore.java`, `bootstrap/RunModelCatalogConfiguration.java`.
- `backend/modules/orchestration/src/main/java/ru/hgd/sdlc/application/execution/port/in/` — три узких контракта.
- Тесты model catalog, default settings, runtime settings и role composition.

**Детали реализации**

1. Создать порты со следующей ответственностью. Сохранить их в существующем Orchestration artifact, где находится `AcpModelInfo` и другие используемые Runtime Settings execution types.

   | Контракт | Операция | Реализация |
   | --- | --- | --- |
   | `CodingAgentCheckQueries` | `boolean isSuccessful(UUID checkId)` | `CodingAgentCheckService` использует `status(checkId).state() == SUCCEEDED` |
   | `CodingAgentModelQueries` | `List<AcpModelInfo> loadModels(String codingAgent)` | существующий `RunModelResolutionService.loadModels` |
   | `CodingAgentModelCatalogCommands` | `void clearConfiguration(String codingAgent)` | owner bean в `RunModelCatalogConfiguration`, делегирующий `WorkerModelCatalogStore.clearConfiguration` |

2. В `FirstRunDefaultModel` заменить тип на `ObjectProvider<CodingAgentCheckQueries>`. Прежний порядок валидации входа, `lockExecutionRevision()`, проверка текущего check, сообщение ошибки, сохранение модели и `advanceExecutionRevision()` остаются теми же. Сохранить поведение при отсутствии bean и ошибках check, включая unknown/superseded state.
3. В `AssistantModelCatalog` использовать `CodingAgentModelQueries`. Сохранить нормализацию агента, null/empty model list, известный default model и fallback при недоступности каталога.
4. В `RuntimeSettingsAssembler` использовать `CodingAgentModelCatalogCommands`. В `RunModelCatalogConfiguration` зарегистрировать command как `store::clearConfiguration` через существующий Spring bean `WorkerModelCatalogStore`. Вызов должен идти через существующий proxy с `Propagation.MANDATORY`; не изменять фактическую реализацию SQL. Порядок revision locks, invalidation для прежнего/нового агента или всех поддерживаемых агентов, события и rollback сохраняются. Проверить production transaction path, включая отказ после очистки каталога.
5. Добавить в `ArchitectureTest` запрет `runtime-settings` на `CodingAgentCheckService`, `RunModelResolutionService`, `WorkerModelCatalogStore` и его nested types. Допустимые порты, `WorkerExecutionSettings`, `CodingAgents` и domain values сохранить. Уточнить Gradle scopes в текущем срезе на основе прямых зависимостей; полная классификация выполняется в шаге 5.
6. Проверить, что три контракта используются потребителями по обычным entry points. Существующие worker discovery, check lifecycle, Run model confirmation и runtime catalog invalidation продолжают использовать текущие реализации.

**Зависит от** — шага 1. Выполняется после шага 3 отдельным компилируемым срезом.

**Проверка** — `:modules:runtime-settings:test`, `:modules:orchestration:test --tests '*ExecutionSettingsRevisionsTest'`, `:control-plane:test --tests '*ApiWorkerModelCatalogConfigurationTest'`, `:worker:test`. В Standalone `RuntimeSettingsAssemblerTest`, `SettingsServiceTest`, `RunModelResolutionServiceTest`, `WorkerModelCatalogPostgresTest`, `AssistantAcpAdapterChatModelCatalogTest`. Проверить `FirstRunSetupQueryTest` в runtime-settings. При необходимости targeted E2E через `testing/e2e/scripts/run-local.sh -- tests/runtime-agent-check.spec.ts`. Acceptance — сохранённые результаты успешных/неуспешных check, отсутствие изменения revision/catalog при rollback, обновление моделей через прежний workflow, базовый gate.

### Шаг 5 — Очистить Gradle exports и закрепить границы (medium/high)

**Цель** — сделать build graph прозрачным для разработчиков и сохранить фактическую изоляцию ролей при дальнейшем изменении модулей.

**Файлы**

- `backend/build.gradle.kts`, `backend/modules/**/build.gradle.kts`, `backend/event-stream/build.gradle.kts`, `backend/runtime-composition/build.gradle.kts`, `backend/{control-plane,worker,standalone}/build.gradle.kts`.
- `backend/standalone/src/test/java/ru/hgd/sdlc/{ArchitectureTest.java,runtime/RuntimeArchitectureTest.java}`, `docs/spec/architecture/control-plane-execution-plane.md`.
- `deploy/tests/verify-backend-jars.py` при необходимом изменении проверок владельца двух DTO или фактического состава библиотек.

**Детали реализации**

1. Составить список всех текущих project `api` exports с кратким обоснованием по публичным сигнатурам и actual consumers. Для каждого определить `api`, `implementation` или отсутствие использования. В первую очередь обработать `orchestration`, `orchestration:execution`, `analytics:observability`, `runtime-settings`, `catalog`, `catalog:authoring`, `assistant`, `projects`, `integrations`, `evaluation:workflow`, `evaluation:execution` и `scheduling`. Повторный export контрактного артефакта допустим при явном назначении.
2. Сравнить фактические compiled-type dependency edges с прямыми Gradle declarations consumer projects. В частности, добавить недостающие прямые зависимости `orchestration:execution` на использованные `orchestration-api`, identity, projects, catalog, integrations, configuration, shared-kernel и другие владельцы по фактам анализа. Учесть production и test/E2E scopes. Обрабатывать зависимых consumers до удаления или в том же компилируемом срезе, включая public signatures необходимых incoming dependencies. Сохранить внешнее wire behavior.
3. Сужать exports по небольшим группам модулей. Обновлять `expectedDirectDependencies` вместе с declarations; действующий `expectedResolvedProjects` продолжает вычислять ожидаемый closure для compile/runtime/test/E2E. В каждой группе проверить actual classpath, отсутствие непредусмотренных зависимостей и компилируемость. Проверить, что Control Plane не получил `orchestration:execution`, Worker execution adapters или standalone module; Worker не получил публичный Control Plane, scheduler sender/engine или event-stream. Допустимая роль `runtime-composition` сохраняется.
4. Подтвердить отсутствие циклов прямого production project graph (production scopes без test/E2E). Текущий `verifyBackendModuleGraph` сравнивает declarations и resolved closure, поэтому добавить в него простую проверку acyclicity по уже доступному графу без отдельного реестра. Сверить общий анализ ownership в ArchUnit, в том числе существующее определение `moduleOrigin`, nested type dependencies исправленных срезов и role checks. Оставить минимальные целевые правила из шагов 2–4 и существующие широкие JPA/repository constraints. Уточнить эти правила только там, где выявлена воспроизводимая новая лазейка с практическим риском. Отдельный framework поиска нарушений либо исполняемый полный реестр всех cross-family concrete service references не требуется.
5. Проверить эффективность новых ограничений на минимальных отрицательных контрольных случаях (например, возврат `ProjectAccess` в `RunAccess`, зависимость Observability от `WorkerRegistryRepository.Identity`, вызов internal model store через Runtime Settings, запрещённая роль или цикл в production Gradle graph). Временные изменения полностью удалить после проверки. Действующие проверки прямой и resolved classpath структуры сохраняются.
6. В журнале указать оставшиеся обоснованные `api` exports, краткую схему итогового dependency DAG и значимые residual dependencies. Сохранить обоснованные экспорты с фактическим публичным consumer, даже если формальное число `api` не уменьшилось. Найденную дополнительную связанность за пределами целей P1 зафиксировать для отдельных задач, если она не мешает соблюдению заявленных критериев текущего этапа. Уточнить в архитектурной спецификации правила owner contracts, прямых Gradle dependencies и размещение monitoring API. Используемый build graph остаётся единственным источником состава project deps, документация кратко объясняет архитектурные ограничения.

**Зависит от** — шагов 2–4. Локальные изменения Gradle scopes допускаются вместе с изменением контрактов в предыдущих шагах.

**Проверка** — базовый gate, отрицательные контроли, сравнение actual direct/resolved classpaths. Все оставшиеся `api` exports обоснованы использованием публичного Java-контракта. Production projects явно декларируют используемые зависимости. Ожидаемые role classpaths, ownership и existing architecture checks сохранены. Состав Gradle-подпроектов прежний.

### Шаг 6 — Регрессионная приёмка и завершение P1 (medium)

**Цель** — подтвердить сохранение поведения, воспроизводимости сборки и runtime isolation на итоговой ревизии без повторения полного эксплуатационного этапа предыдущего рефакторинга.

**Файлы и команды**

- `.gitverse/workflows/ci.yml`, `deploy/tests/verify-backend-jars.py`, `deploy/tests/verify-backend-images.sh`, `testing/e2e/scripts/run-local.sh`, `testing/e2e/README.md`.
- `docs/spec/architecture/control-plane-execution-plane.md`, `execution-journal.md` текущего плана.

**Детали реализации**

1. На итоговой committed code revision из `backend/` с Java 21 и Docker выполнить следующие команды.

   ```bash
   HGSDLC_CAPTURE_ROLE_INVENTORY=true HGSDLC_TEST_COMPOSITION_INVENTORY=true \
     ./gradlew test :verifyBackendModuleGraph :standalone:postgresMigrationTest --rerun-tasks
   ./gradlew :control-plane:bootJar :worker:bootJar :standalone:bootJar \
     -PbuildCommit="$(git rev-parse HEAD)"
   ```

   Подтвердить фактическое выполнение suites. Оба inventory flags включают существующие opt-in проверки, в том числе `RoleCompositionInventoryTest` с восемью вариантами ролей. Разобрать JUnit XML results и фактические skips, сопоставить покрытие с принятыми результатами P0 и историческим baseline (4240 backend passed, 33 explained skips и 18 migration cases до P0). Сохранить новые actor/replay, concurrency и migration checks P0. Допустимо перераспределение тестов между проектами при сохранении проверенных сценариев. Ошибки и недоступное обязательное окружение фиксировать с конкретной причиной.
2. Из корня выполнить штатный `bash deploy/tests/verify-backend-images.sh` на candidate SHA. Скрипт собирает три образа из committed `git archive HEAD` и запускает `verify-backend-jars.py --standalone-image` с `HGSDLC_EXPECTED_BUILD_COMMIT`. Проверить также локальные Boot JAR следующим verifier, в обоих случаях build metadata соответствует candidate SHA.

   ```bash
   HGSDLC_EXPECTED_BUILD_COMMIT="$(git rev-parse HEAD)" python3 deploy/tests/verify-backend-jars.py --standalone-image \
     backend/control-plane/build/libs/hgsdlc-control-plane.jar \
     backend/worker/build/libs/hgsdlc-worker.jar \
     backend/standalone/build/libs/human-guided-sdlc-0.0.1-SNAPSHOT.jar
   ```

   Подтвердить role launchers, schema history, отсутствие test/E2E classes, libraries, оба moved DTO из API artifact, SPA в Standalone и итоговый Build SHA.
3. Локально запустить собранные production роли в одноразовом окружении с отдельной PostgreSQL, действующими split SQL grants и отдельными workspace. Проверить Standalone и split Control Plane/Worker, readiness, состав роли, auth/project scope, worker monitoring, model catalog и replay команд P0 после переключения authorization contracts. Переиспользовать работающий packaged smoke предыдущего этапа. Проводить целевые проверки native/Kubernetes при изменениях соответствующих подсистем. Итоговая кластерная/native acceptance относится к P3.
4. Выполнить полную изолированную E2E-регрессию из корня `testing/e2e/scripts/run-local.sh` с нужными prerequisites из `AGENTS.md`. Сохранить покрытие предыдущих 109 сценариев. Особое внимание auth/RBAC, проектам, Benchmark, external-gate/MCP, Assistant, agent checks, worker monitoring и SSE. Выполнить `npm run typecheck` из `testing/e2e`. При фактическом изменении frontend выполнить tests, typecheck, lint и build из `frontend/`. Разбирать failures по правилам репозитория и сохранять evidence без секретов.
5. Сверить code revision, role composition inventory, архитектурные ограничения, итоговый Gradle graph и результаты приёмки. Сравнить schema/grants и production SQL с baseline, включая неизменность Wire/RBAC контрактов по регрессионным тестам. Завершить журнал и перечислить фактически оставшийся долг с приоритетом следующего этапа.

**Зависит от** — шагов 1–5.

**Проверка** — полная backend regression, PostgreSQL migrations, архитектурные/Gradle tests, packaged role smoke и E2E подтверждены на итоговой ревизии. Невыполненные обязательные проверки остаются явными незакрытыми критериями.

## Риски и способы их снижения

| Риск | Вероятность | Воздействие | Способ снижения |
| --- | --- | --- | --- |
| Перенос проектных guards меняет scope/RBAC или capability metadata | Medium | High | Переиспользовать прежнюю Project/Identity policy, тестировать own/foreign/missing project, сохранить роли и тестовую матрицу |
| Неожиданный consumer старого authorization facade или неоднозначный bean | Medium | High | Полный список методов и callers, compile/test source sets и role context tests в одном срезе |
| Преобразование Worker identity теряет incarnation или допускает stale owner | Medium | High | Единый прежний routing cache и owner guards, сравнение обоих идентификаторов, PostgreSQL/HTTP/SSE regression |
| Перемещение DTO нарушает artifact visibility или wire API | Low | High | Сохранение FQCN/records, explicit direct dependencies, compiled graph, packaged role smoke |
| Narrow model command теряет транзакционный proxy либо обязательную транзакцию | Medium | High | Делегировать через существующий Spring bean с `MANDATORY`, проверять rollback и revision/order |
| Сужение `api` ломает прямых потребителей или скрытое test dependency | Medium | High | Публичные сигнатуры, фактический origin/compiled edges, небольшой срез, все четыре classpaths и E2E |
| Архитектурная проверка становится сложной и хрупкой | Medium | Medium | Переиспользовать готовые проверочные механизмы, удерживать правила целевыми и проверять минимальными отрицательными случаями |

## Критические точки

- Шаг 2 затрагивает безопасность и имеет смысл принимать только при эквивалентном поведении проекта, Run, Gate и сессий.
- Шаг 3 должен фактически удалить implementation dependency Observability и сохранить Worker fencing. Иначе причина оставшейся связи должна быть выявлена до продолжения.
- В шаге 4 вызов model invalidation должен проходить через действующий transactional proxy.
- Шаг 5 требует согласования каждого изменённого export с сигнатурами и classpaths потребителей. При обнаружении более крупного разрыва доменного API зафиксировать остаточный контракт и обработать его отдельной задачей.
- Итоговая проверка проводится на финальной code/test/build revision. Последующие изменения повторно проверяются по затронутым gates.

## Итоговые критерии готовности

- [x] Существующие Gradle-подпроекты, FQCN, бизнес-правила, SQL/schema/grants, transaction boundaries, REST/JSON и deployment topology сохранены.
- [x] Единственная owner-реализация Project policy зарегистрирована в каждой роли. `RunAccess` не наследует `ProjectAccess`, проектные операции удалены из публичных Orchestration authorization contracts. Все прямые проектные guards используют `ProjectAccess`, включая фактических владельцев делегированных команд P0. Регрессии атомарного принятия и авторизации replay P0 пройдены.
- [x] `SecurityConfig` непосредственно применяет Identity policy. Актуализированный ArchUnit test фиксирует прямую зависимость от `IdentityAuthorization` и запрет `AuthorizationService`/`AuthorizeUseCase`. RBAC, capabilities, scoped 404/403, session/API-key/OIDC и Worker access эквивалентны baseline.
- [x] `analytics:observability` не зависит от implementation artifact Orchestration ни по Java refs, ни по compile/runtime project classpaths. Routing/monitoring values находятся в публичном API, сохранены response/identity/cache semantics.
- [x] Runtime Settings вызывает три owner model operations через узкие контракты. Старые внутренние типы и nested types в его production code отсутствуют. Catalog/default revision/rollback verified.
- [x] Все `api` exports по проектам проверены, retained exports имеют объяснение. Direct used dependencies объявлены в подходящих production/test/E2E scopes, `verifyBackendModuleGraph` проходит, нет новых запрещённых role deps и project cycles.
- [x] ArchUnit запрещает возвращение исправленных зависимостей; существующие ownership, JPA, repository, role rules сохранены. Отрицательные контроли подтвердили эффективность новых правил.
- [x] Полный backend suite и PostgreSQL migrations без необъяснённых failures/skips. Три production Boot JAR, image gate, локальный packaged Standalone и split smoke успешны.
- [x] Изолированный E2E и E2E typecheck успешны, регрессионное покрытие сохранено. При изменении frontend соответствующие проверки успешны.
- [x] Архитектурная спецификация актуальна, в журнале зафиксированы SHA, команды, результаты, причины skips/failures и остаточные архитектурные задачи. P1 принят. Перед P2 снять нагрузочный baseline P3 согласно [дорожной карте](../README.md).

Все критерии подтверждены на code SHA `b8882376a98abc7aa17ab1735233ae6cb1575a5c`. [Журнал приёмки P1](execution-journal.md). Следующий этап — снятие исходной нагрузки P3 перед изменениями P2.
