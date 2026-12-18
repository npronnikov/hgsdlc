# План унификации Spring Composition и очистки Runtime Composition

## Краткое резюме

После удаления исторических режимов исполнения объединяем два связанных этапа архитектурной очистки в один план. Control Plane и Worker получают явные переиспользуемые конфигурации своих возможностей, Standalone собирает их в одном Spring-контексте с локальными адаптерами, а `runtime-composition` сохраняет общие компоненты и междоменные связи с контролируемым графом зависимостей. Работа состоит из десяти шагов, главный риск — незаметное выпадение bean, изменение ролевого маршрута или двойная регистрация фоновой работы при отказе от широкого сканирования.

Исходная ревизия — `94c6fe0be`. Первый этап завершён по [плану удаления исторических режимов исполнения](../2026-12-18-worker-execution-legacy-cleanup/plan.md). Базовые архитектурные контракты зафиксированы в [спецификации Control Plane и Execution Plane](../../../spec/architecture/control-plane-execution-plane.md) и [приёмке декомпозиции](../2026-12-17-service-decomposition/execution-journal.md).

## Архитектурные решения

- **Единая композиция возможностей.** Использовать текущие `ApiModuleConfiguration` и `WorkerModuleConfiguration` как переиспользуемые конфигурации Control Plane и Worker после выделения их ролевых транспортов. Standalone импортирует обе вместе с `RuntimeCompositionConfiguration` и своей конфигурацией локальных адаптеров и SPA. Использовать уже существующие функциональные конфигурации, объединяя мелкие дубли там, где это устраняет повторное подключение.
- **Явная регистрация.** Точки входа используют Spring Boot auto-configuration и явные `@Import`/`@Bean`. Удалить широкий component scan `ru.hgd.sdlc.adapters`, `ru.hgd.sdlc.application`, `ru.hgd.sdlc.bootstrap`, `ApplicationRoleComponentFilter` и список исключений. Сохраняются штатные механизмы Spring Data, Hibernate и Boot. Область поиска persistence-компонентов уточняется вместе с владельцами конфигураций на шаге 7.
- **Разделение роли и транспорта.** Control Plane в split зарегистрирует только публичную HTTP-поверхность и клиенты owner HTTP. Worker зарегистрирует физическое исполнение и необходимые приватные HTTP endpoints. Standalone регистрирует публичную поверхность и физическое исполнение с прямыми Java-вызовами владельца. Текущие проверенные сценарии доступа, role security, порты, DTO, error mapping, транзакции и fencing сохраняются. Любые уже существующие технические маршруты Standalone проверяются по контракту и инвентарю перед удалением.
- **Одна физическая и транзакционная модель.** В Standalone один локальный owner с настраиваемым `HGSDLC_WORKER_ID` (по умолчанию `worker_solo` при новой установке), один runtime lifecycle, один набор локальных фоновых задач, один `EntityManagerFactory` и transaction manager. При повторном запуске сохраняются worker ID, volume ID и workspace binding, создаётся новая incarnation по действующему fencing contract. Scheduler engine загружается в Control Plane/Standalone при включённом Scheduler, SSE subscriber transport — в Control Plane/Standalone, адресный scheduler receiver — в Worker/Standalone при включённом Scheduler. Worker сохраняет writer-only event publication. В Standalone H2/PostgreSQL события доставляются локально, в split PostgreSQL через текущий transactional LISTEN/NOTIFY.
- **Явные execution settings bindings.** Использовать общие bindings физического исполнения для Worker и Standalone. Публичные настройки продолжают обслуживаться `SettingsService`; реализацию каждого общего execution port определяют его фактические потребители. Workspace физического владельца определяется `WorkerRegistrationSession` с сохранением записанного пути существующего Run и проверок принадлежности. Согласовать обработку повреждённых execution settings по модели Worker до объединения roots.
- **Общие конфигурации у владельцев.** Связывать службы одного домена в конфигурациях этого домена, если существующий dependency graph допускает это. Междоменные адаптеры и биндинги остаются в одном общем composition root или конфигурации соответствующей роли. Shared security/auth filters, schema admission, startup infrastructure и внутренний HTTP protocol используются обеими ролями и имеют общее место подключения. `runtime-composition` сохраняется как библиотека композиции.
- **Прямые зависимости ролей.** Каждый Gradle-модуль явно объявляет нужные ему зависимости. `runtime-composition/build.gradle.kts` экспортирует через `api(project(...))` только действительно необходимые публичные контракты. Доменные реализации должны использоваться как `implementation` либо в нужной роли напрямую. Ресурсные модули подключаются в подходящей области. Изменения проверяются отдельно на compile/runtime/test и Standalone E2E classpaths и в JAR. Перенос класса и необходимые изменения деклараций/scopes и согласованной архитектурной модели выполняются в одном коммите.
- **Тестовая композиция.** Ролевые тесты запускают `ApiApplication`/`WorkerApplication`/`HgdSdlcApplication` с соответствующим окружением. Изоляция отдельной роли проверяется дополнительно на её собственном classpath и в упакованном приложении. Изолированные unit/configuration tests могут импортировать отдельную функциональную конфигурацию. Test/E2E stubs и ускоренный BCrypt подключаются явно из их source sets. Production-коду не требуется знать о тестовых классах, профилях или resources для поиска компонентов.
- **Границы задачи.** Сохраняются модули и артефакты, БД и история Liquibase, публичные URI и JSON, Scheduler и event transport, worker DB grants и эксплуатационные переменные `HGSDLC_APPLICATION_ROLE=api|worker|standalone`. Массовый package-by-domain, перестройка дерева Gradle, разделение `AuthorizationService` и рефакторинг предметной логики рассматриваются отдельно. Изменения схемы данных для этого плана не предусмотрены.
- **Атомарность.** Сначала фиксируются фактический состав конфигураций и исполняемые проверки ролевых контрактов, затем переносится тестовое окружение. После этого выделяются переиспользуемые конфигурации и выполняется переход Standalone. Очистка областей владения и Gradle-экспорта проводится после подтверждения работоспособности композиции. Каждый срез проходит компиляцию, проверку графа и целевые проверки до следующего коммита. На каждом этапе изменения ролевой композиции выполняются также suites собственных модулей `:control-plane:test` и `:worker:test` и применимые проверки Standalone, после cutover запускаются все три упакованных приложения.

### Целевая композиция

```mermaid
flowchart TD
  CP[ApiApplication] --> Shared[RuntimeCompositionConfiguration]
  CP --> CPC[ApiModuleConfiguration]
  CP --> CPH[Удалённый owner transport]
  W[WorkerApplication] --> Shared
  W --> WC[WorkerModuleConfiguration]
  W --> WH[Приватные Worker HTTP adapters]
  S[HgdSdlcApplication] --> Shared
  S --> CPC
  S --> WC
  S --> SL[Локальные owner transport и SPA]
  CPC --> D[Доменные конфигурации]
  WC --> D
  Shared --> D
```

Названия блоков транспорта обозначают ответственность. При реализации использовать существующие конфигурации и порты, при необходимости выделяя небольшой общий блок импортов. Создание новых Gradle-модулей и универсального интерфейса для всех owner-вызовов не требуется.

## Исходное состояние

| Показатель | Состояние `94c6fe0be` | Цель |
|---|---|---|
| `HgdSdlcApplication` | 160 строк. 44 элемента непосредственного `@Import`, 99 записей в списке `ASSIGNABLE_TYPE`, три широко сканируемых пакета | Небольшой root с явным подключением общих конфигураций, обеих ролей, локального транспорта и SPA |
| `ApiModuleConfiguration` | 97 непосредственных элементов `@Import` | Функциональные конфигурации, общие для Control Plane и Standalone, отдельные split transport bindings |
| `WorkerModuleConfiguration` | 114 непосредственных элементов `@Import`, 309 строк | Переиспользуемые конфигурации физического исполнения и worker lifecycle, отдельно приватный HTTP |
| `RuntimeCompositionConfiguration` | 32 непосредственных элемента `@Import` | Общие инфраструктурные конфигурации и явные междоменные биндинги |
| Java production-классы `runtime-composition` | 65 файлов | Каждому классу соответствует фактическая ответственность и потребитель |
| Gradle-зависимости `runtime-composition` | 17 `api(project(...))` | Экспорт только обоснованных контрактов, внутренние зависимости явно объявлены |
| Прямые project dependencies у Control Plane / Worker / Standalone | 7 / 5 / 11 (все `implementation`) | Прямые зависимости соответствуют используемым типам, конфигурациям и ресурсам |
| Java test sources, ссылающиеся на `HgdSdlcApplication.class` | 129 файлов во всём backend | Использования соответствуют Standalone либо явно составленному E2E окружению |
| Ролевые проверки | Часть тестов меняет `hgsdlc.application.role` у `HgdSdlcApplication` и проверяет scanner | Реальные entry points и фактические beans, маршруты и регистрации |

Числа получены статической инвентаризацией. Исходные tests, bean manifests и route inventories должны быть воспроизведены на старте реализации.

### Найденные конкретные расхождения

| Область | Текущее состояние и решение |
|---|---|
| Startup admission / Scheduling | `ApiModuleConfiguration.apiLaunchAdmission`, `WorkerModuleConfiguration.workerLaunchAdmission`, `standalone/OwnedRunApiConfiguration` и `standalone/RuntimeSchedulingConfig` повторяют регистрацию readiness. Общая конфигурация должна зарегистрировать readiness и scheduling один раз на контекст, сохраняя порядок восстановления и worker admission. |
| Quotas/settings | `standalone/ExecutionSettingsConfiguration` создаёт `ExecutionSettingsRevisions` через `RuntimeSettingsAssembler`, Worker создаёт его из `WorkerSettingQueries`. Сопоставить результаты и использовать единую конфигурацию снапшота ограничений на основании фактического контракта `AcpCapacityLimits`. |
| Execution settings ports | `SettingsService` реализует `AcpProcessSettings`, `AiNodeExecutionSettings`, `RunGitIdentitySettings`, `WorkspaceRootProvider`, а `WorkerModuleConfiguration` отдельно создаёт beans этих типов. Зафиксировать потребителей, разделить публичную сборку настроек и исполнение по матрице шага 3. |
| Worker identity и workspace | `WorkerProcessConfiguration` использует `worker_solo` только при отсутствии явно заданного worker ID. `SettingsService` возвращает путь из настроек, worker provider — зарегистрированный workspace. Проверить отличающиеся значения и сохранённый путь существующего Run. |
| Snapshot persistence | `standalone/PersistenceAdaptersConfig` создаёт `FailureSnapshotRepository` через factory method, API и Worker импортируют `FailureSnapshotRepositoryImpl`. Использовать одну регистрацию в Orchestration persistence configuration. |
| Run/Gate | `standalone/OwnedGateAdmissionConfiguration`, `StandaloneRunConfiguration`, `StandaloneTakeoverConfiguration`, `WorkerRuntimeConfiguration` содержат общую конфигурацию и локальные адаптеры. Общие импорты передать в существующие функциональные конфигурации, локальные адаптеры оставить Standalone. |
| Benchmark | `StandaloneBenchmarkConfiguration` повторяет импорты API/Worker benchmark конфигураций и имеет `api`-only bean `BenchmarkReportQueries`. Использовать общие функциональные конфигурации, удалить отдельную сборку benchmark для Standalone. |
| E2E и тесты | `TestProfilePasswordEncoderConfig`, `E2eStubCodingAgentSeed`, `E2eRunEventsSeed`, `StubAcpRuntimeAdapter`, `StubCodingAgentModelCatalogAdapter` автоматически обнаруживаются благодаря сканированию. Перед его удалением зарегистрировать их в тестовых source sets. |
| Ролевые fixtures | `ApiRoleHttpTest` сейчас ожидает HTTP 503 от `/internal/worker/observability/disk` при запуске Standalone в роли API, но production `ApiApplication` не регистрирует `WorkerObservabilityController`. `WorkerModelCatalogPostgresTest` добавляет `@SpyBean AcpProcessLauncher` в API context. Сопоставить эти проверки с реальными артефактами на шагах 1–2. |
| JPA | `RuntimePersistenceConfiguration` широко сканирует JPA repositories и перечисляет пакеты entities, существующие domain persistence configs регистрируют adapters. Владелец регистрации уточняется без изменения таблиц, transaction manager и связанных aggregates. |

## Шаги реализации

### Шаг 1 — Зафиксировать исходные ролевые контракты и инвентарь композиции (high)

**Цель** — иметь проверяемый эталон поведения трёх приложений до перестройки конфигураций.

**Файлы и области**

- `backend/control-plane/src/main/java/ru/hgd/sdlc/bootstrap/ApiApplication.java`, `bootstrap/api/ApiModuleConfiguration.java` (относительно Java source root).
- `backend/worker/src/main/java/ru/hgd/sdlc/bootstrap/WorkerApplication.java`, `bootstrap/worker/WorkerModuleConfiguration.java`, `bootstrap/worker/WorkerHttpConfiguration.java`.
- `backend/standalone/src/main/java/ru/hgd/sdlc/bootstrap/HgdSdlcApplication.java`, `ApplicationRoleComponentFilter.java` и все Standalone bootstrap-классы.
- `backend/runtime-composition/src/main/java/ru/hgd/sdlc/bootstrap/RuntimeCompositionConfiguration.java`, `RuntimePersistenceConfiguration.java`, `RoleApplication.java`, `ApplicationRole.java` и остальные 65 production Java-файлов модуля.
- `backend/build.gradle.kts`, четыре `build.gradle.kts` ролевых/общего модулей, `deploy/tests/verify-backend-jars.py`, `.gitverse/workflows/ci.yml`.

**Детали реализации**

1. Запустить исходный `cd backend && ./gradlew test :verifyBackendModuleGraph :standalone:postgresMigrationTest` на Java 21 с Docker. Зафиксировать фактические результаты, длительность и skips, включая Linux-only. Учитывать уже выполненную приёмку этапа 1 с указанием SHA.
2. Составить таблицу фактических application beans и путей регистрации для трёх топологий. Для каждой важной возможности записать bean type, происхождение (owner artifact/configuration), роль, qualifiers/bean names, обязательность, условия наличия и входные зависимости. Фокус — все application beans с бизнес-ответственностью, transport bindings, JPA adapters, `ApplicationRunner`, lifecycle listeners, jobs и security chains. Boot-generated infrastructure не сравнивать как жёсткий снимок всех технических bean names.
3. Собрать публичные и внутренние маршруты из `RequestMappingHandlerMapping` и `RouterFunction` и сопоставить с опубликованными контрактами. Проверить route method, handler, наличие authorization checks, формат ошибок, SSE/async и private Scheduler HTTP. Сохранить ожидаемый набор функций/маршрутов по ролям с обоснованием отличий. Секреты, реальные credentials и содержимое Run не включать в журнал.
4. Составить матрицу `SchedulerEngine`, `ScheduledJobHandler`, `WorkerSchedulerReceiver`, `JobRegistry`, `ScheduledTaskHolder`, lifecycle/startup admission, `WorkerRegistrationSession`, `RunEventPublisher`, `AssistantEventPublisher` и фактических event receivers. Проверить каждую роль с `hgsdlc.scheduler.enabled=true/false`, Standalone H2/PostgreSQL и split PostgreSQL.
5. Инвентаризировать всю текущую конфигурацию с помощью `rg` и статического анализа прямых/транзитивных `@Import`, включая классы с `@Component`, `@Configuration`, `@Bean`, `@ConfigurationProperties`, `@Conditional`, `@Primary`, `@Qualifier`, `@Resource`, `@EventListener`, `@DependsOn`. Проверить обнаруженные только за счёт сканирования production и тестовые компоненты. Не забыть same-package Java dependencies и строковые ссылки на beans.
6. Для `runtime-composition` создать таблицу всех файлов, владельцев, ролей-потребителей, прямых зависимостей, целевой конфигурации и решения (оставить, передать владельцу, объединить, удалить). Зафиксировать Gradle direct declarations для `api`, `implementation`, `compileOnly`, `runtimeOnly` и test scopes, resolved graph на четырёх стандартных classpaths, а также E2E declarations и `e2eCompileClasspath`/`e2eRuntimeClasspath` Standalone, библиотеки каждого JAR. Сохранить различие compile и runtime dependency.
7. До изменения production-конфигураций закрепить фактическое поведение исполняемыми characterization tests, переиспользуя и дополняя существующие проверки при недостаточном покрытии. Для уже известных расхождений зафиксировать поведение исходной ревизии отдельно от согласованного целевого контракта, чтобы переход не требовал преждевременно менять production или включать заведомо падающие тесты.

   - Матрица execution settings bindings из шага 3 с фактическими реализациями, потребителями и условиями выбора. Проверить snapshot/acknowledgment, некорректные данные и выбор workspace provider при отличающихся настройке БД, зарегистрированном workspace и сохранённом пути существующего Run.
   - Default и явно заданный worker ID, перезапуск с сохранением Run, volume ID и workspace binding и сменой incarnation. Startup/recovery до readiness, один экземпляр каждого lifecycle и job handler, фактическое выполнение заданий без дублирующих таймеров, fenced shutdown и допустимые повторы восстановления после неуспешной попытки.
   - Публичные/внутренние маршруты, security chains и поведение опциональных параметров `hgsdlc.worker.local-wake-enabled`, `hgsdlc.worker.local-control-enabled`, `hgsdlc.worker.operator-recovery-enabled`. Отдельно установить фактический HTTP status, response body и protocol headers настоящего Control Plane на `/internal/worker/observability/disk` с корректной авторизацией. Сопоставить результаты с assertions `ApiRoleHttpTest` и `WorkerObservabilityPostgresTest` исторической scanner-based роли API.
   - Изоляция test/E2E fixtures, в том числе отсутствие физических Worker beans в чистом Control Plane и разница между запуском application root на Standalone test classpath и запуском на отдельном role classpath. Зафиксировать role defaults, канонизацию, отказ при несовместимой роли и отличие production main от тестового builder. Проверить production entry points до подключения фоновой работы.
   - Проверка Standalone с включённым Scheduler, включая локальное пробуждение запланированного Run через receiver/journal. На предыдущем этапе цикл global handler → local wake/receiver → executor → handler препятствовал старту Standalone. Сохранить `SchedulerStandaloneTransportContextTest#calendarWakeAndWorkerReceiverComposeWithoutCircularDependency` из [журнала декомпозиции](../2026-12-17-service-decomposition/execution-journal.md) (исправление `8008cf9d7`) и ленивое получение receiver (`StandaloneSchedulerTransportConfiguration.schedulerWorkerDelivery`). Дополнить существующую проверку функциональным сценарием в полном Standalone context при необходимости.

   Использовать собственные classpaths `:control-plane:test` и `:worker:test` для baseline изоляции и Standalone для совместных сценариев. Если платформа не поддерживает конкретный native сценарий, зафиксировать необходимое окружение и выполнить проверку по матрице шага 10. Утверждения и команды этих проверок становятся регрессионным барьером для последующих срезов.

**Опорные проверки**

- `ApiModuleContextTest`, `ApiRolePostgresTest`, `WorkerRolePostgresTest`, `WorkerModuleContextTest`, `WorkerAssistantRoleContextTest` — проверки entry points на classpath собственных модулей. Упакованные артефакты проверяются отдельным запуском.
- `ApiRoleContextTest`, `WorkerRoleContextTest`, `ApiRoleHttpTest`, `ApplicationRoleContextTest`, `OwnedStandaloneRuntimePostgresTest`, `WorkerSplitOwnerHttpPostgresTest` — межмодульные ролевые сценарии.
- `ArchitectureTest`, `RuntimeArchitectureTest`, `verifyBackendModuleGraph`, `verify-backend-jars.py` — исходная граница модулей и артефактов.

**Зависит от** — завершённый этап 1.

**Проверка** — есть подтверждённая таблица ожидаемых ролей и трассировка каждого важного обязательного компонента, baseline компиляции и тестов, инвентарь зависимостей и артефактов, в том числе E2E. Исполняемые проверки покрывают перечисленные критичные инварианты, известные расхождения и их целевые контракты зафиксированы. Production-поведение на этом шаге сохраняется.

### Шаг 2 — Перевести ролевые и E2E fixtures на явные конфигурации (high)

**Цель** — устранить зависимость тестов от третьего способа построения API/Worker и от автоматического сканирования тестовых stubs до отключения production scan.

**Файлы**

- `backend/standalone/src/test/java/ru/hgd/sdlc/bootstrap/StandaloneTestEnvironment.java`, `TestProfilePasswordEncoderConfig.java`, `ApplicationRoleContextTest.java`, `ApiRoleContextTest.java`, `WorkerRoleContextTest.java`, `ApiRoleHttpTest.java`.
- `backend/standalone/src/test/java/ru/hgd/sdlc/runtime/support/RuntimeIntegrationTestBase.java`, `runtime/application/RuntimeIntegrationTestConfig.java` и остальные integration fixtures.
- `backend/standalone/src/e2e/java/ru/hgd/sdlc/bootstrap/{E2eStubCodingAgentSeed,E2eRunEventsSeed}.java`, `adapters/plugin/agent/acp/{StubAcpRuntimeAdapter,StubCodingAgentModelCatalogAdapter}.java` (относительно E2E Java source root), `standalone/build.gradle.kts`, `standalone/src/test/java/ru/hgd/sdlc/application/auth/initialize/E2eProfileIntegrationTest.java`.
- Ролевые программные builders, дочерние JVM и профильные тесты из инвентаря шага 1.

**Детали реализации**

1. Перевести тесты API на `ApiApplication.class`, тесты Worker на `WorkerApplication.class`. Standalone-тесты продолжают запускать `HgdSdlcApplication.class`.

   | Группа | Проверенные кандидаты |
   |---|---|
   | Role contexts / HTTP | `ApiRoleContextTest`, `ApiRoleHttpTest`, `WorkerRoleContextTest`, `WorkerGateConversationHttpTest`, `GateConversationOwnerHttpTest`, `ApiCatalogClusterPostgresTest` |
   | Owner execution и настройки | `WorkerSettingsPostgresTest`, `WorkerModelCatalogPostgresTest`, `WorkerOwnerIoPostgresTest`, `WorkerObservabilityPostgresTest`, `WorkerObservabilityTestWorker`, `WorkerSplitOwnerHttpPostgresTest` |
   | API persistence и callbacks | `AuditReadSelectionPostgresTest`, `RunListReadPostgresTest`, `GateChatBindingPostgresTest`, `AssistantCleanupProducerPostgresTest`, `OwnedCleanupAdmissionPostgresTest`, `OwnedExternalGateCallbackPostgresTest`, `CatalogPublicationGuardPostgresTest`, `RunModelPreflightControllerTest` |
   | Scheduler и миграции | `NotificationSchedulerPostgresTest`, `RunScheduleSchedulerPostgresTest`, `RunScheduleFailoverPostgresTest`, `SchedulerDiagnosticsControllerTest`, `WorkerSchemaBootstrapTest`, `WorkerSchemaApiBootstrapPostgresTest`, `ClusterConfigurationMigrationPostgresTest` |

   Список уточнить по фактическим `@SpringBootTest`, `SpringApplicationBuilder`, CLI arguments и subprocess main classes. Часть классов уже запускает правильный root в отдельных ветках. Сохранить изоляцию classpath подпроцессов ролей, `-PskipFrontend`/E2E semantics и DB grants.
2. Переиспользовать `StandaloneTestEnvironment` для независимых DB/workspace fixtures. Уточнить её название и область, если она обслуживает три роли, без дублирования preparation и cleanup. Полные тестовые builder'ы используют согласованный механизм задания/проверки роли и явно задают профиль и scheduler flags. Частичные configuration tests получают только нужное окружение. Проверить `@MockBean`, `@SpyBean`, nested/test configurations, profiles, initializers, унаследованные fixtures и bean factory post-processors. Например, в `WorkerModelCatalogPostgresTest` заменить проверку отсутствия вызовов искусственно добавленного `AcpProcessLauncher` на проверку его отсутствия в настоящем Control Plane с сохранением сценариев постановки и исполнения model refresh. Физические Worker fixtures размещаются в предназначенной для них композиции.
3. Перевести `TestProfilePasswordEncoderConfig` в явно импортируемую тестовую конфигурацию и подключить существующим общим механизмом тестов (`@Import`, тестовая meta-annotation или initializer). Сохранить BCrypt strength 4 в нужных test contexts, production остаётся с текущей конфигурацией безопасности. Проверить время suite и отсутствие test-only bean в JAR.
4. В E2E source set собрать небольшую конфигурацию `@Import` четырёх stubs/seeders и соответствующего E2E application entry point поверх Standalone. Одновременно прекратить их автоматическое обнаружение оставшимся component scan, включая E2E root и ускоренный BCrypt. Убрать соответствующие scanner stereotypes или разместить/ограничить тестовые конфигурации вне области действующего scan. Учитывать `testImplementation(e2e.output)`, профиль `test` у `StubCodingAgentModelCatalogAdapter` и существующий `@Profile("!e2e")` на `AcpRuntimeAdapter`. Явная E2E-композиция выбирает stub runtime и model probe без двойной регистрации, а обычная production-композиция сохраняет реальный runtime. `bootRunE2e` запускает эту композицию при прежних профиле, classpath, портах и ENV. `bootRun` и `bootJar` используют прежнюю production main class. Тесты, которым нужен stub model catalog, явно импортируют соответствующий test fixture. `E2eProfileIntegrationTest` запускает тот же E2E root, что и runner. Сохранить однозначное Boot test discovery и проверить старт с E2E seed и действующей моделью регистрации/settings acknowledgment Worker.
5. Для расхождений, выявленных при запуске реального `ApiApplication` или `WorkerApplication`, определить актуальность компонента по шагу 1. Если отсутствует требуемый bean, исправить функциональную конфигурацию владельца. Если тест проверяет scanner, историческую подмену роли или случайно доступный компонент, заменить assertion проверкой текущей роли. Для `/internal/worker/observability/disk` сохранить фактический контракт настоящего Control Plane из шага 1, а проверку Worker protocol/error behavior проводить через соответствующий Worker root. Не регистрировать `WorkerObservabilityController` в split API ради прежнего assertion HTTP 503. Не подключать общий Standalone root для исправления отдельной роли. Старый filter пока остаётся для работающего Standalone.

**Зависит от** — шаг 1.

**Проверка** — ролевые context/HTTP tests из таблицы, E2E profile integration, `ApiModuleContextTest`, `WorkerRolePostgresTest`, `:control-plane:test`, `:worker:test`. Проверки физических beans и HTTP routes выполнены в настоящих ролевых contexts и на изолированных classpaths. Отдельно проверить обычный test context без явных E2E imports, E2E context с ними и production JAR. Тестовые stubs и ускоренный BCrypt доступны только в предназначенной для них композиции. Полный isolated E2E runner остаётся работоспособным при неизменном внешнем интерфейсе запуска.

### Шаг 3 — Выделить общий startup/runtime фундамент и убрать дублирующие beans (high)

**Цель** — зарегистрировать общий runtime инфраструктурный набор один раз во всех трёх ролях до объединения API и Worker конфигураций.

**Файлы**

- `backend/runtime-composition/src/main/java/ru/hgd/sdlc/bootstrap/{RuntimeCompositionConfiguration,RuntimeSupportConfiguration,RoleApplication,ApplicationRole,RuntimePersistenceConfiguration,WorkerSchemaRuntimeConfiguration}.java`.
- `backend/control-plane/.../bootstrap/api/ApiModuleConfiguration.java`, `backend/worker/.../bootstrap/worker/WorkerModuleConfiguration.java`, `backend/standalone/.../bootstrap/{OwnedRunApiConfiguration,RuntimeSchedulingConfig,PersistenceAdaptersConfig,ExecutionSettingsConfiguration}.java`.
- `backend/modules/orchestration/src/main/java/ru/hgd/sdlc/bootstrap/OrchestrationPersistenceConfiguration.java`, `.../adapters/persistence/execution/FailureSnapshotRepositoryImpl.java`, `.../application/settings/ExecutionSettingsRevisions.java`, `.../AcpCapacityLimits.java`.
- `backend/modules/runtime-settings/src/main/java/ru/hgd/sdlc/application/settings/{SettingsService,RuntimeSettingsAssembler,SystemSettingStore}.java`, execution ports `AcpProcessSettings`, `AiNodeExecutionSettings`, `RunGitIdentitySettings`, `WorkspaceRootProvider`, их consumers из Orchestration/Orchestration execution и Worker.
- `backend/worker/.../bootstrap/{WorkerSettingsApplier,WorkerRuntimeLifecycle,WorkerProcessConfiguration}.java`, `WorkerRegistrationSession`, `RunWorkspaceRoot`, `GateCommitIdentityResolver`, `backend/runtime-composition/.../bootstrap/scheduling/{JobRegistry,SystemJobConfiguration}.java`.

**Матрица обязательных execution settings bindings**

| Контракт | Control Plane | Worker | Standalone |
|---|---|---|---|
| `ExecutionSettingsRevisions` / `ExecutionSettingsSnapshotReader` | По фактической необходимости роли | Единый snapshot из `WorkerSettingQueries` | Та же реализация Worker |
| `AcpProcessSettings` | Только при наличии фактического потребителя | Worker settings | Та же реализация Worker |
| `AiNodeExecutionSettings` | Только при наличии фактического потребителя | Execution settings | Та же реализация Worker |
| `RunGitIdentitySettings` | Чтение технической Git identity для `GateCommitIdentityResolver` | Чтение identity для исполнения | Единый binding для обоих потребителей |
| `WorkspaceRootProvider` | Только если необходим для чтения метаданных или проверки сохранённого пути, без физического доступа к workspace | `WorkerRegistrationSession.workspaceRoot()` | Тот же зарегистрированный workspace |

По результатам инвентаризации шага 1 зафиксировать обязательность порта, фактического владельца, конкретный bean и его потребителей для каждого контекста. Учесть, что `ApiReworkCheckpointConfiguration` уже использует свой отказ при отсутствии записанного workspace в API. Целевая матрица учитывает существующие контракты и ограничивается необходимыми портами.

**Детали реализации**

1. Общие Boot support beans (`ClockPort`, `IdentityPort`, `DiskSpacePort`, application task executor customizer), schema admission, event writer bindings и shared `SystemJobConfiguration` подключать через общий root. Существующий `RuntimeSupportConfiguration` переиспользуется.
2. Перенести startup admission listener и `@EnableScheduling` в единую общую конфигурацию, импортируемую всеми полными application roots. Частичные domain/config tests подключают только нужные им настройки, сохраняя изоляцию от фоновых операций. Оставить ровно одну регистрацию `RuntimeStartupAdmission`/readiness listener. Сохранить связь с жизненным циклом `WorkerRuntimeLifecycle`, `OwnedRunStartupRecovery`, worker settings acknowledgment и очередями запуска. Удалить `OwnedRunApiConfiguration` и `RuntimeSchedulingConfig` после удаления их consumers. Уточнить устаревший комментарий в `JobRegistry.start`, связанный с API-режимом Standalone. Проверить наблюдаемое поведение помимо количества beans. Одно начальное объявление incarnation, STARTING до успешной reconciliation и acknowledgment, отсутствие преждевременного admission, один комплект фактически запускаемых таймеров, одно завершение lifecycle для зарегистрированного владельца. Сохранить предусмотренные повторы `publishReadyIfSettingsApplied`, recovery и shutdown до успешной fenced операции. В кластере каждый Control Plane сохраняет собственный Scheduler engine, а журнал и lease исключают дублирующие эффекты задания.
3. Сравнить `ExecutionSettingsRevisions` в Standalone и Worker для нормальных, отсутствующих, пустых, старых несовместимых и ошибочных значений квот. Проверить также повреждённые настройки, не входящие в ACP capacity snapshot (например, другие числовые параметры, catalog/retention). Целевой общий путь — `WorkerSettingQueries` → `AcpCapacityLimits.fromSettings` с действующим `REPEATABLE_READ`, `REQUIRES_NEW`, `readOnly` snapshot. Standalone перестаёт зависеть при чтении квот от успешного формирования всего `RuntimeSettingsAssembler` snapshot. Это осознанное изменение границы валидации. Зафиксировать выявленные различия и их целевой контракт, включая прежние limits/defaults, несовместимые лимиты и ошибочные значения, относящиеся к исполнению. Сохранить `UnreadableSnapshot` для значений квот, которые невозможно прочитать по текущему контракту, обработку неверной ревизии, предыдущий applied revision при ошибке чтения/применения и acknowledgment только после успешной обработки события listeners. Проверить, что исправленная ревизия применяется и что readiness не преждевременна. Удалить `ExecutionSettingsConfiguration` Standalone после перехода на единый worker binding. Сохранить прежнее чтение и валидацию публичной Runtime Settings сборки.
4. Зарегистрировать `FailureSnapshotRepositoryImpl` один раз в конфигурации Orchestration persistence с её фактическими зависимостями. Убрать `PersistenceAdaptersConfig` и прямые повторяющиеся импорты после подтверждения proper transaction behavior. Аналогично устранить другие доказанные двойные регистрации из инвентаря. Сохранять значимые qualifiers, bean names и `@Transactional` proxy boundaries. Не разрешать global bean-definition overriding.
5. Для каждой общей конфигурации использовать обычное переиспользование Spring `@Import` одного класса. Удалять параллельный route регистрации после того, как все нужные roots импортируют нового владельца. Проверить, что временное сочетание explicit import и scan не создаёт вторые beans.
6. Устранить конфликты четырёх execution ports `SettingsService` и `WorkerModuleConfiguration` до их совместного импорта на шаге 6. Выделить необходимые port bindings из существующего wiring и ограничить изменение `SettingsService` этими четырьмя контрактами. Подключить новые bindings и удалить старые в одном срезе во всех затронутых roots, включая Standalone с ещё действующим scanner. Сохранить API чтения/записи настроек и действующих потребителей публичной конфигурации. Общий `RunGitIdentitySettings` обслуживает Control Plane и Worker по одинаковому контракту, включая нормализацию Git identity и сценарии gate approval. Проверить эквивалентность обоих путей чтения Git identity на обычных и некорректных данных. Физические настройки используют общие реализации Worker/Standalone. `WorkspaceRootProvider` физического исполнения использует зарегистрированный worker workspace. Сохранённый `Run.workspaceRoot` продолжает разрешаться в соответствии с `RunWorkspaceRoot.resolveRunRoot` и текущими проверками fence/принадлежности. Проверить сценарий, где записанный путь Run, путь из настроек и корневой зарегистрированный workspace различаются, включая отказ при чужом workspace volume. Выбор bean должен быть однозначным для фактических потребителей, без массового добавления `@Primary`.

**Зависит от** — шаг 2.

**Проверка** — startup admission и readiness, `WorkerRuntimeCompositionTest`, `WorkerRuntimeH2PersistenceTest`, `ExecutionSettingsRevisionsTest`, `WorkerSettingsPostgresTest`, `AcpCapacityAdmissionTest`, `OwnedRunCreationPostgresTest`, `FailureSnapshotServiceTest`, ролевые contexts и проверка `JobRegistry` на отсутствие повторных имён. Исполняемые проверки из шага 1 подтверждают выбор каждого execution binding, существующий Run/workspace contract, равные snapshots Worker/Standalone и сохранение действующей revision при ошибке чтения/применения. Один lifecycle/registration и один фактический комплект таймеров с корректными повторными попытками восстановления и shutdown. `:control-plane:test` и `:worker:test` проходят на собственных classpaths.

### Шаг 4 — Сделать конфигурацию Control Plane переиспользуемой (high)

**Цель** — собрать публичные функции, domain queries/commands и глобальные задания одной конфигурацией для API и Standalone. Выделить remote owner bindings, которые нужны разделённому Control Plane.

**Файлы и области** (под `backend/control-plane/src/main/java/ru/hgd/sdlc/bootstrap/`, если не указан другой модуль)

| Возможность | Текущие конфигурации |
|---|---|
| Auth, REST, web filters, user/team/project | `ApiAuthConfiguration`, `WebMvcConfig`, `ApiModuleConfiguration`, `ApiRuntimeSettingsConfiguration` |
| Catalogue и authoring | `ApiCatalogConfiguration`, `api/ApiFlowAuthoringConfiguration`, `api/ApiAgentCatalogAuthoringConfiguration`, `api/ApiLaunchProfileConfiguration`, `ApiExternalAdapterConfiguration` |
| Run и Gate | `ApiRunCreationConfiguration`, `ApiRunPreflightConfiguration`, `ApiRunReadConfiguration`, `ApiGateCommandConfiguration`, `ApiRunWorkspaceConfiguration`, `ApiRunPurgeConfiguration`, `ApiExternalGateCallbackConfiguration` |
| Owner routing | `WorkerOwnerReadConfiguration`, `ApiGateConversationConfiguration`, `api/ApiGateConversationRoutesConfiguration`, `api/ApiDebugContinuationConfiguration`, `api/ApiTakeoverConfiguration`, `ApiWorkerDrainConfiguration`, `ApiWorkerModelCatalogConfiguration` |
| Assistant/Benchmark | `ApiAssistantConfiguration`, `ApiBenchmarkAuthoringConfiguration`, `ApiBenchmarkReadConfiguration`, `ApiBenchmarkCommandConfiguration`, `ApiBenchmarkReportReadConfiguration`, `BenchmarkAuthoringConfiguration` |
| Queries, log streaming, SSE и Scheduler | `ApiDashboardConfiguration`, `ApiServerStateConfiguration`, `api/ApiObservabilityConfiguration`, `ApiRunEventConfiguration`, `ApiSchedulerDomainConfiguration`, `api/ApiSchedulerTransportConfiguration`, `event-stream/EventStreamConfiguration.java`, `modules/scheduling/SchedulerRuntimeConfiguration.java` |

**Детали реализации**

1. Перестроить `ApiApplication`/`ApiModuleConfiguration` так, чтобы сама конфигурация публичных возможностей включала `ApiGateCommandConfiguration` и все требуемые функциональные конфигурации. Упростить плоский список из 97 непосредственных импортов, группируя через уже имеющиеся доменные/feature конфигурации. Оставить точки сборки обозримыми, без дополнительной иерархии для каждого класса.
2. Отделить общие REST controllers и use-case bindings от registrations, которые активны исключительно при `api`. В частности, `ApiDebugContinuationConfiguration`, `ApiGateConversationRoutesConfiguration`, `ApiTakeoverConfiguration` сейчас ограничены ролью API целиком. Выделить публичный controller и общий use-case wiring для Standalone и API, сохранить split-only remote bindings в существующих role-specific конфигурациях. Проверить idempotency receipts, `AuthorizationViews`, version checks и error translation для обоих вариантов.
3. Проверить `WorkerOwnerReadConfiguration` и все роли `WorkerHttpClient`. Remote owner adapters выбираются только в split, локальные операции используют уже существующие Java-контракты. При разнесении `WorkerHttpProtocolConfiguration` сохранить сериализацию, multipart, internal security, credentials и timeout contracts. Текущие `@ConditionalOnProperty` и `@Primary` применять только к действительно различающимся реализациям.
4. Сохранить общую регистрацию `ApiAssistantConfiguration`, `ApiBenchmark*Configuration`, `ApiWorkerModelCatalogConfiguration`, public observability и SSE с возможностью выбора нужного owner transport. Проверить `@ConditionalOnMissingBean` у model catalog и разделение `CodingAgentModelCatalogPort` / `WorkerModelCatalogRefresh`, чтобы выбор не зависел от порядка импортов конфигураций.
5. Глобальные jobs и `SchedulerRuntimeConfiguration` подключать только в public role, а `ApiSchedulerTransportConfiguration` связывает удалённый receiver при разделённой роли. В Standalone соответствующий transport будет подключён на шаге 6. Сохранить enabled/disabled mode и состав `ScheduledJobHandler`. При изменении зависимостей обработчиков сохранять ленивое получение локального receiver из `StandaloneSchedulerTransportConfiguration` и проверять композицию Standalone с включённым Scheduler в каждом затронутом срезе. Регрессия циклического bean graph из шага 1 должна оставаться закрытой.
6. Для текущего scanner-based Standalone временно сохранить работоспособность. Удалять прямые повторяющиеся импорты из `HgdSdlcApplication` в том же изменении, в котором он начинает получать соответствующие beans из общей публичной конфигурации. Точки импорта функциональных классов внутри самой `ApiModuleConfiguration` должны быть пригодны для обеих публичных ролей.

**Зависит от** — шаг 3.

**Проверка** — `:control-plane:test`, `:worker:test`, `ApiModuleContextTest`, `ApiRolePostgresTest`, `ApiAuthContextTest`, `ApiRoleHttpTest`, `ApiRoleContextTest`, `RunModelPreflightControllerTest`, `ApiCatalogClusterPostgresTest`, `RunScheduleSchedulerPostgresTest`, `GateConversationOwnerHttpTest`, `SchedulerStandaloneTransportContextTest`. Сверить публичные method/path mappings и security/error contracts с baseline шага 1. В Control Plane отсутствуют physical run executor, owner filesystem access, agent sessions и локальные Worker jobs. Standalone сохраняет доступ к тем же публичным возможностям при существующей композиции, включая enabled Scheduler и локальную delivery без цикла зависимостей.

### Шаг 5 — Сделать конфигурацию исполнения Worker переиспользуемой (high)

**Цель** — выделить настоящий Worker runtime, пригодный для запуска как отдельно, так и внутри Standalone. Состав классов, исполняющих правила Run и физический I/O, определяется одной конфигурацией.

**Файлы** (под `backend/worker/src/main/java/ru/hgd/sdlc/bootstrap/`)

- `worker/WorkerModuleConfiguration.java`, `worker/WorkerHttpConfiguration.java`, `WorkerProcessConfiguration.java`, `ProcessExecutionConfiguration.java`, `WorkerOwnedDispatchConfiguration.java`, `WorkerRuntimeLifecycle.java`, `WorkerRuntimeTimersConfiguration.java`, `worker/WorkerSystemJobs.java`.
- `WorkerNodeExecutionConfiguration`, `WorkerAgentStrategyConfiguration`, `WorkerMcpConfiguration`, `WorkerPromptConfiguration`, `WorkerGateInputConfiguration`, `WorkerGateDecisionPreparationConfiguration`, `WorkerGateApprovalCommitConfiguration`, `WorkerHumanGateOpeningConfiguration`, `OwnedRunStopCompletionConfiguration`.
- `WorkerRunWorkspaceConfiguration`, `WorkerWorkspacePreparationConfiguration`, `WorkerWorkspaceFilesystemConfiguration`, `WorkerWorkspaceCleanupConfiguration`, `WorkerRunLifecycleConfiguration`, `WorkerGateContextConfiguration`, `WorkerGateReviewConfiguration`, `WorkerDebugContinuationConfiguration`, `WorkerTakeoverConfiguration`, `WorkerWakeConfiguration`, `WorkerDrainConfiguration`.
- `WorkerAssistantRuntimeConfiguration`, `WorkerAssistantExecutionConfiguration`, `WorkerAssistantWorkspaceConfiguration`, `WorkerAssistantPageContextConfiguration`, `WorkerGateAskConfiguration`, `WorkerGateConversationConfiguration`, `WorkerBenchmarkExecutionConfiguration`, `WorkerBenchmarkRuntimeConfiguration`, `WorkerBenchmarkReadConfiguration`, `WorkerBenchmarkAssistantConfiguration`, `WorkerBenchmarkReportReadsConfiguration`, `WorkerObservabilityConfiguration`, `WorkerObservabilityHttpConfiguration`, `WorkerMetricSamplingConfiguration`, `WorkerModelCatalogConfiguration`, `WorkerSettingsConfiguration`.
- `scheduler/WorkerSchedulerConfiguration.java`, `scheduler/WorkerSchedulerHttpConfiguration.java`, `scheduler/StandaloneSchedulerTransportConfiguration.java`.

**Детали реализации**

1. Переиспользовать существующие worker feature configurations, извлечь физическую подготовку workspace, execution/agent adapters, recovery, gate handling, snapshot operations, Assistant, Benchmark, settings/metric polling и локальные timers из плоского списка импортов там, где он дублирует функциональные конфигурации. Общий `WorkerModuleConfiguration` содержит все необходимые компоненты для Worker и Standalone.
2. Вынести внутренние Worker HTTP controllers/RouterFunctions и приватный scheduler server в `WorkerHttpConfiguration` или используемые ею тематические конфигурации. Классы `WorkerRunWorkspaceConfiguration`, `WorkerDebugContinuationConfiguration`, `WorkerGateAskConfiguration`, `WorkerBenchmarkReadConfiguration` сейчас совмещают регистрацию use cases/physical adapters и HTTP controllers. Выделить необходимую общую часть, сохранить действующие HTTP маршруты только в предусмотренных topologies. Не дублировать физические сервисы ради отдельной HTTP-поверхности.
3. Сохранить семантику `WorkerWakeConfiguration`: split-only HTTP wake route и optional loopback restricted filter chain под `hgsdlc.worker.local-wake-enabled`. Сохранить `WorkerDrainConfiguration` и loopback-only drain под `hgsdlc.worker.local-control-enabled`, проверку действующих ограничений `server.address` и `server.forward-headers-strategy` для каждого маршрута. При переносе security wiring сохранить role-specific выбор `TokenAuthFilter` при `hgsdlc.worker.operator-recovery-enabled`, включая `WorkerSessionQuery`, и общее RBAC-поведение. Local dispatch необходим также Standalone. Использовать текущий `RunWorkerAdapter` с `OwnedRunDispatcher`, выделив общий binding если требуется. Удаление временного дополнительного `@Primary` допустимо только при однозначном выборе адаптера внутри каждой роли.
4. `WorkerProcessConfiguration` и `WorkerRuntimeLifecycle` продолжают обрабатывать identity, workspace volume label, lease, supervisor/non-Linux standalone support, previous writer fence, готовность и shutdown. Код Standalone сохраняет явно заданный `HGSDLC_WORKER_ID`, workspace volume ID и workspace binding. При отсутствии заданного ID используется действующий standalone default `worker_solo`. При повторном запуске сохраняется логическая идентичность, создаётся новая incarnation. В Worker используются конфигурация его идентичности и локального тома. Состав physical adapters должен быть одинаков при эквивалентных возможностях, допускаются существующие платформенные адаптеры.
5. `WorkerSystemJobs` и `WorkerRuntimeTimersConfiguration` обеспечивают локальные фоновые операции даже при выключенном Scheduler. Receiver включается только при `hgsdlc.scheduler.enabled=true`. Регистрация в Standalone и split Worker использует общий обработчик каждого задания. Приватный HTTP server запускается только в предусмотренной split role. Сохранить after-commit wake и durable queue fallback. Проверить фактическое однократное подключение локальных таймеров, необходимый порядок readiness, штатное завершение и повторные попытки owner recovery/shutdown, а также ленивое получение receiver и отсутствие циклического bean graph при enabled Scheduler в Standalone.
6. Сохранить `WorkerAssistantExecutionConfiguration.LocalExecution`, `WorkerBenchmarkReadConfiguration.LocalReads` и `RuntimeRole` либо заменить их очевидной явной областью импорта. Проверить, что ни одна конфигурация Worker не тянет public controllers, глобальные timers/Scheduler engine или `event-stream` подписчиков.

**Зависит от** — шаг 3. Выполнять после шага 4 для уменьшения конфликтов вокруг общих transport bindings.

**Проверка** — `:control-plane:test`, `:worker:test`, `WorkerModuleContextTest`, `WorkerRolePostgresTest`, `WorkerAssistantRoleContextTest`, `WorkerBenchmarkSchedulerTest`, `WorkerRuntimeCompositionTest`, `WorkerRoleContextTest`, `SchedulerWorkerPrivateHttpTest`, `WorkerGateConversationHttpTest`, `WorkerOwnerIoPostgresTest`, `WorkerSplitOwnerHttpPostgresTest`, `WorkerDrainConfigurationTest` и проверки security flags из шага 1. Сохранены настраиваемая owner identity, workspace, lease/fence, shutdown и выполнение без Control Plane. Один комплект фактически запускаемых local timers и addressed handlers. Standalone стартует с включённым Scheduler без цикла зависимостей, локальная delivery работает. Проверить Worker JAR на отсутствие Control Plane, публичного SSE и Scheduler engine.

### Шаг 6 — Собрать Standalone из общих конфигураций и локального транспорта (high)

**Цель** — переключить production Standalone на единую явную композицию и удалить его отдельную широкую сборку.

**Файлы**

- Все классы `backend/standalone/src/main/java/ru/hgd/sdlc/bootstrap/` и root конфигурации шагов 3–5.
- `backend/runtime-composition/.../bootstrap/RoleApplication.java`, `ApplicationRole.java`, `backend/worker/.../bootstrap/scheduler/StandaloneSchedulerTransportConfiguration.java`.
- Текущие local/remote owner ports, API route bindings и test/E2E roots.

**Целевой выбор транспорта**

| Операция | Control Plane / split | Standalone и текущий владелец |
|---|---|---|
| Run wake | `WorkerOwnerReadConfiguration` / `RunWorkerWakeRouter` / `WorkerHttpClient` | `RunWorkerAdapter` → `OwnedRunDispatcher`, сохранение after-commit и poll fallback |
| Retry/recover/resume/publish, Stop/drain/operator shutdown | `WorkerHttpClient`, `RunOwnerLifecycle`, `OwnedRunStopService` и command handlers | `LocalRunOwnerLifecycle`, `WorkerRunControlService`, тот же owner scope и stop completion |
| Workspace tree/file/log/PR и изменения файлов | Remote части `WorkerHttpClient`, `RunWorkspaceQueryService`, `RunFileEditService`, `RunOwnerDataQueryService` | Local reader/writer (`RunCodeViewService`, `RunCodeEditService`, `NodeLogService`, `RunPrStateService`), тот же snapshot/access contract |
| Gate review context, decisions и Takeover | `WorkerHttpClient`, `ApiGateCommandConfiguration`, `ApiTakeoverConfiguration` | `LocalGateReviewCommentContext`, актуальные admission/tx services, `StandaloneTakeoverConfiguration` / `WorkerTakeoverActions` |
| Gate Ask / Assistant | `WorkerGateConversationClient`, `WorkerAssistantConversationClient` | `GateConversationActions`, `GateAskService`, `AssistantTurnExecution` и `AssistantAcpAdapter` с локальной доставкой и теми же bindings |
| Debug continuation и Failure snapshot | `WorkerDebugContinuationClient`, `WorkerFailureSnapshotClient` и routed use cases | `LocalDebugContinuationWorker`, `DebugContinuationService`, `FailureSnapshotService` с текущими epoch, receipts и checkpoints |
| Benchmark sources, judge logs, модели и observability | `WorkerHttpClient`, `WorkerModelCatalogClient`, общие observability transport contracts | `WorkerBenchmarkReadConfiguration`, `RunModelCatalogConfiguration`, local owner reader и Worker-local discovery/metrics |
| Scheduler receiver | `ApiSchedulerTransportConfiguration` → private Worker HTTP | `StandaloneSchedulerTransportConfiguration` → ленивое получение `WorkerSchedulerReceiver` (`ObjectProvider`), те же invocation journal/lease |
| Run и Assistant events | Transactional PostgreSQL notify + CP listeners | Local events и локальный sink/transaction listener, тот же after-commit порядок |

Проверить реальные отношения implements/uses для всех портов из таблицы. В частности, `WorkerObservabilityHttpClient` используется и Control Plane, и Worker. Удаление общего transport из Worker ради названия класса может сломать owner diagnostics.

**Детали реализации**

1. Собрать явную конфигурацию локальных адаптеров из `StandaloneRunConfiguration`, `StandaloneTakeoverConfiguration`, `LocalRunOwnerLifecycle`, текущей factory для local wake и `StandaloneSchedulerTransportConfiguration`. Удалить из них импорты и beans общих use cases, перенесённые на шагах 3–5. `StandaloneBenchmarkConfiguration`, `OwnedGateAdmissionConfiguration`, `OwnedRunApiConfiguration`, `ExecutionSettingsConfiguration` и `WorkerRuntimeConfiguration` становятся кандидатами на удаление целиком после устранения последнего актуального consumer или выделения остающегося локального binding.
2. Сравнить фактические beans всех use-case интерфейсов, которые раньше выбирались через `ObjectProvider`, `Optional`, `@Primary` и property predicates. Объединить registration `RoutedRunContinuation`, `RoutedFailureSnapshots` и связанных use cases там, где различается только порт транспорта. Для Standalone local calls сохранить проверки `registration.canAccessOwnedWorkspace`, действующую incarnation/fence, ошибку недоступности owner и authorization. Подтвердить execution settings bindings шага 3 и использование зарегистрированного workspace с сохранением пути существующего Run. Нельзя исправлять отсутствующий локальный bean подключением remote HTTP fallback к себе. Сохранить ленивый receiver binding при локальной Scheduler delivery и проверить отсутствие известного цикла зависимостей из шага 1.
3. Переключить `HgdSdlcApplication` на небольшую явную конфигурацию. Ориентировочная форма после завершения шагов 3–5:

   ```java
   @SpringBootConfiguration
   @EnableAutoConfiguration
   @Import({RuntimeCompositionConfiguration.class, ApiModuleConfiguration.class,
           WorkerModuleConfiguration.class, StandaloneTransportConfiguration.class,
           StaticFrontendController.class})
   public class HgdSdlcApplication {
       public static void main(String[] args) {
           RoleApplication.run(HgdSdlcApplication.class, ApplicationRole.STANDALONE, args);
       }
   }
   ```

   `StandaloneTransportConfiguration` в примере обозначает блок существующих/объединённых локальных конфигураций. Использовать фактические имена классов и явные импорты, необходимое `@SpringBootConfiguration` сохранить для Boot test discovery. `ApiApplication` и `WorkerApplication` продолжают импортировать только свою общую конфигурацию и свой transport.
4. Использовать общую проверку/канонизацию role properties в `RoleApplication` для всех упакованных приложений. Раздельные entry points уже отклоняют ошибочную роль. Standalone принимает свою роль, включая default `standalone`, а split запускается предусмотренными артефактами. Инвентарь deployed configurations (Compose, Docker, Kubernetes, локальный запуск и E2E) использует именно эти значения. Сохранить имена main classes, JAR, существующие defaults (`spring.jpa.open-in-view=false`, Scheduler enabled), ENV и прочие параметры запуска. Проверить запуск через каждый production main без явной роли, с корректной ролью (включая канонизацию поддерживаемого написания) и с несовместимой/неизвестной ролью. Отказ происходит до создания несовместимых lifecycle компонентов или взаимодействия с БД/workspace. Для поддерживаемых программных builders полных контекстов и E2E root использовать ту же проверку и согласованные defaults, а обычные тестовые фикстуры задают необходимое окружение явно. Частичные feature/configuration tests сохраняют возможность задавать role properties без запуска application main. Тесты, ранее эмулирующие API/Worker через Standalone root, используют правильную точку входа после шага 2. Проверить отсутствие документированной зависимости от запуска другой роли из Standalone JAR.
5. Удалить `@ComponentScan`, `ApplicationRoleComponentFilter`, ручной список assignable exclusions, лишние imports и все scan-only обходные конфигурации. Проверить актуальные тестовые/E2E components, `StaticFrontendController`, локальные seeders и startup jobs. `@SpringBootApplication` заменяется явными Boot-аннотациями, сохраняющими auto-configuration. Role validation не должна приводить к частично загруженному приложению с ошибочной ролью.
6. Re-run baseline inventory шага 1. Если отсутствует обязательный bean, определить владельца и импортировать его там. Если обнаружена лишняя регистрация, удалить её у источника. Проверить public route parity, один экземпляр каждого ключевого порта/сервиса/transport, отсутствие HTTP self-routing и сохранение фактических поддерживаемых internal routes. Удалить obsolete scanner tests и заменить их проверками фактического состава beans в трёх реальных контекстах (дополнительные требования в шаге 9).

**Зависит от** — шаги 4–5 и явные test fixtures шага 2.

**Проверка** — `OwnedStandaloneRuntimePostgresTest`, `WorkerSplitOwnerHttpPostgresTest`, `WorkerRuntimeH2PersistenceTest`, `ApplicationRoleContextTest`, `ApiSmokeTest`, `E2eProfileIntegrationTest`, `RuntimeControllerTest`, `WorkerOwnerReadRoutingTest`, `RunStreamAccessTest`, `RunScheduleSchedulerPostgresTest`. Особенно важен `WorkerSplitOwnerHttpPostgresTest#workspaceReadsAndWritesTheSameRunThroughSplitAndStandalone`. Сравнить REST и event delivery в Standalone H2/PostgreSQL и split PostgreSQL. Проверить перезапуск Standalone с явно заданным worker ID, существующим Run, неизменными workspace volume/binding и новой incarnation, а также роль по умолчанию и отказ при несовместимой роли. При enabled Scheduler Standalone успешно стартует и выполняет локальную доставку через receiver/journal с одним набором jobs. Полный backend suite (включая собственные `:control-plane:test` и `:worker:test`) и полный E2E после cutover. Собрать и запустить все три production JAR с изолированными БД/workspace и предусмотренными role properties. Сверить beans и маршруты на реальных packaged classpaths.

### Шаг 7 — Очистить ответственность `runtime-composition` и конфигурации persistence (high)

**Цель** — оставить в общей библиотеке только обоснованную общую инфраструктуру и связи между доменами. Конфигурации доменов и специфичные для роли bindings размещаются в своих модулях.

**Файлы**

- Все файлы `backend/runtime-composition/src/main/java/ru/hgd/sdlc/` из инвентаря шага 1, `src/main/resources/META-INF/spring.factories`.
- `backend/modules/*/src/main/java/ru/hgd/sdlc/bootstrap/` и существующие вложенные модули, прежде всего `OrchestrationPersistenceConfiguration`, `IdentityPersistenceConfiguration`, `ProjectPersistenceConfiguration`, `CatalogRuntimePersistenceConfiguration`, `AgentCatalogPersistenceConfiguration`, `PublicationPersistenceConfiguration`, `ScmPersistenceConfiguration`, `McpPersistenceConfiguration`, `AssistantOwnedPersistenceConfiguration`, `WebhookPersistenceConfiguration` и `ConfigurationPersistence`.
- Ролевые конфигурации Control Plane и Worker, `ArchitectureTest`, `RuntimeArchitectureTest`, Gradle graph verification.

**Целевое распределение ответственности**

| Текущие классы / область | Решение |
|---|---|
| `RoleApplication`, `ApplicationRole`, `RuntimeRole`, `RuntimeSupportConfiguration`, общие startup/scheduling bindings | Оставить в общей композиции. Сохранить минимальные role primitives для подключения конфигураций без обратных зависимостей доменов от runtime root. |
| `RuntimePersistenceConfiguration`, `WorkerSchemaRuntimeConfiguration`, `WorkerSchemaAdmission`, `WorkerSchemaMarkers` | Общий bootstrap DataSource/JPA/Liquibase и schema admission. Доменные repositories/adapters регистрируются у владельцев, общий root импортирует конфигурации. Сохранить detector registration в `META-INF/spring.factories`, Hibernate naming strategy метрик и единый EMF/transaction manager. |
| `SecurityConfig`, `OidcAuthConfig`, `adapters/http/auth/*`, `ApiResponseBodyAdvice`, `GlobalExceptionHandler`, `ApiResponse`, `ApiError`, `PlainApiResponse` | Общие HTTP/auth компоненты реально используют API и Worker. Разделить public-only role binding, если такой обнаружится, оставив общий security infrastructure и внутреннюю авторизацию. Глобальная RBAC policy и auth contracts остаются прежними. |
| `WorkerHttpProtocol`, `WorkerHttpProtocolConfiguration`, `Worker*Request`, `WorkerHttpRouteStatus`, `WorkerObservabilityHttpClient` | Общий внутренний HTTP transport contract/serialization и действительно разделяемые adapters. Клиенты/серверы, используемые одной ролью, принадлежат её модулю. `WorkerObservabilityHttpClient` имеет потребителей в обеих ролях. |
| `RunCreationConfiguration`, `RunCreationTransactionConfiguration`, `RunLaunchDataConfiguration`, `OwnedRunAdmissionConfiguration`, `OwnedRunRecoveryConfiguration`, `RoleRunScheduleConfiguration`, `RunModelCatalogConfiguration`, `ExternalGateCallbackConfiguration` | Проверить dependency graph и выделить внутри owner modules регистрацию конкретных domain services/repositories. Общий wiring нескольких владельцев (например, catalog snapshots/SCM/MCP/run, settings revision) остаётся тонким composition binding. `OwnedRunRecoveryConfiguration` уже импортирует только `RunRecoveryTxService`, `ExternalGateExecutionRepositoryImpl` и `OwnedExternalGateCallbackRepositoryImpl` из Orchestration. Перенести её в `modules/orchestration`, сохранив импорт в Worker runtime. `OwnedRunAdmissionConfiguration` и чисто Orchestration часть конфигураций создания/восстановления передать туда же. Из `ExternalGateCallbackConfiguration` выделить registration интеграционных adapters/registry в существующую конфигурацию Integrations и registration callback state/receipts в Orchestration, сохранив связующий импорт там, где он нужен обеим ролям. |
| `RunEventPublicationConfiguration`, `EventPublicationTopology`, `PostgresTransactionalNotifications` | Сохранить общую transactional topology binding, доменные event publication helpers/registers — у владельца, где это возможно. Не вводить зависимость Orchestration или Assistant от SSE receivers. Сохранять локальную/PG природу event transport и write path во всех ролях. |
| `AssistantPersistenceConfiguration`, `AssistantConversationConfiguration`, `AssistantOwnerRoutingBridge`, `AssistantCleanupQueueBridge`, `AssistantGateConversationBridge` | Domain persistence/use-case registration — Assistant/Orchestration. Междоменные bridges, работающие с несколькими публичными портами, подключать общей или нужной role-конфигурацией. Сохранить общий transaction manager, JPA flush/visibility, cleanup queue и owner scope. |
| `BenchmarkOwnerReadQueriesConfiguration`, `BenchmarkCaseOwnershipAdapter`, `BenchmarkEvidenceCleanupQueueAdapter`, `OverviewActors`, `WorkerMetricBindingsConfiguration` | Domain-owned beans — соответствующим владельцам. Междоменные mappings, ownership и metrics binding остаются в тонкой композиции, если для них требуются несколько доменов. Проверить фактических потребителей API/Worker перед переносом. |
| `bootstrap/scheduling/{JobRegistry,SystemJobConfiguration,SystemJobs,SchedulerReceiverConfiguration}` | Сохранить общий job lifecycle и receiver binding, перенести domain-specific registration в текущие конфигурации ScheduledJobHandler соответствующей роли. Scheduling engine остаётся в Control Plane/Standalone. |
| `WorkerWriterFenceHealthIndicator`, `WorkerWriterFenceReadiness` | Общая роль-aware readiness binding, если Control Plane предоставляет соответствующий health contract. Реализация проверки физического fence остаётся Worker. |

**Детали реализации**

1. Провести relocation по тематическим срезам, используя таблицу шага 1. Переносить классы в owner artifact, если их зависимости уже разрешены владельцу и они не требуют знания состава роли или соседнего домена. Междоменные адаптеры сохранить в composition root, связывая опубликованные контракты. Не создавать циклы, зависимость domain → `runtime-composition`, domain → `control-plane`/`worker`/`standalone`, или доступ к чужим repositories/entities. Небольшие package/name changes допустимы только для затронутых регистраций. В том же коммите обновлять необходимые прямые Gradle declarations/scopes и ожидаемый граф `verifyBackendModuleGraph`, если изменение следует из согласованной модели. Для перемещения каждого класса проверять compile/runtime/test classpaths, применимый E2E classpath и архитектурные тесты. Проверка графа остаётся обязательной на каждом срезе. Окончательное сокращение экспортов и расширение контроля прямых declarations выполняются на шаге 8.
2. Для `RuntimePersistenceConfiguration` уточнить области `@EntityScan` и `@EnableJpaRepositories`. Составить список package/owner для всех managed entities и Spring Data repository interfaces из реальных артефактов. В существующих owner persistence configs регистрировать их adapters явно. Использовать owner package markers/узкие package scopes там, где пакеты совпадают с владельцем. При пересекающихся пакетах сохранить одну общую регистрацию нужного package scope либо использовать проверенный фильтр по фактическим типам. Избегать повторного сканирования одного и того же repository/interface разными конфигурациями. Широкое прежнее JPA сканирование сокращается до обоснованного набора owner scopes, сохраняющих все текущие persistence contracts. Массовое переименование Java packages не требуется.
3. Проверить состав managed metamodel / Spring Data repository bean inventory на собственных role classpaths и в Standalone, Hibernate naming strategy/integrator, callbacks и persistence transaction boundaries. Сохранить один DataSource, один JPA `EntityManagerFactory`, `PlatformTransactionManager` и прежнюю схему. Сохраняется действующее ролевое управление Liquibase, включая миграции через Control Plane и Standalone и schema admission при отключённом Liquibase в split Worker. Применить current DB grants к реальному Worker и проверить, что startup/validation/read/write не требуют административной SQL-учётки. Не расширять grants ради лишнего persistence adapter.
4. Для security/HTTP, scheduler и events переносить registration вместе с необходимыми constructor dependencies. `WorkerSchemaAdmission.Detector` остаётся доступным в production `spring.factories`. `RunEventPublicationConfiguration` сохраняет `@DependsOnDatabaseInitialization`, `TransactionalRunChanges`, transactional revision, Hibernate integrator и выбор транспорта. `AssistantConversationConfiguration` сохраняет локальный sink или PostgreSQL publication по роли. Проверить rollback/no delivery, reconnect и authorized read projection.
5. Удалять остаточные конфигурации, которые существовали только ради старых imports/scanner. Не переносить целиком файлы в другой модуль при наличии реальных междоменных связей. Целевой результат — уменьшение ненужной связанности и однозначное владение, а не формальное сокращение числа Java-файлов.

**Зависит от** — шаг 6.

**Проверка** — по каждому срезу `./gradlew testClasses :verifyBackendModuleGraph`, owner module suites, `ArchitectureTest`, `RuntimeArchitectureTest`, миграционный и role-context suites, `WorkerSplitOwnerHttpPostgresTest`, `OwnedStandaloneRuntimePostgresTest`, `WorkerSchemaBootstrapTest`, `WorkerSchemaApiBootstrapPostgresTest`, `ApiRolePostgresTest`, `WorkerRolePostgresTest`, `WorkerObservabilityPostgresTest`, `NotificationSchedulerPostgresTest` и текущие Event Stream tests. На каждом этапе изменения ролевой композиции выполняются тесты собственных модулей `:control-plane:test` и `:worker:test`. Состав persistence и транзакционные контракты согласованы с baseline, одна история миграций, прежние DB grants. Согласованный граф действует после каждого relocation-коммита.

### Шаг 8 — Сделать Gradle-зависимости явными и сократить экспорт `runtime-composition` (high)

**Цель** — убрать зависимость ролевой компиляции от неявного экспорта всего backend через общий модуль и закрепить прямой граф архитектурными проверками.

**Файлы**

- `backend/runtime-composition/build.gradle.kts` — текущие 17 `api(project(...))`.
- `backend/control-plane/build.gradle.kts`, `backend/worker/build.gradle.kts`, `backend/standalone/build.gradle.kts`, `backend/modules/.../build.gradle.kts` для точечных перемещений конфигураций на шаге 7.
- `backend/build.gradle.kts` — `allowedModuleDependencies`, `allowedRuntimeModuleDependencies`, `allowedTestModuleDependencies`, `moduleClasspaths`, `verifyBackendModuleGraph`.
- `deploy/tests/verify-backend-jars.py`, `.gitverse/workflows/ci.yml`.

**Детали реализации**

1. Составить фактическую таблицу прямых зависимостей каждого из четырёх затронутых модулей после cutover. Учитывать Java imports, same-package types, сигнатуры methods, reflection/configuration imports, runtime resources, tests. Текущий `control-plane` объявляет 7 project dependencies и импортирует production-типы из более 20 артефактов. Worker объявляет 5 project dependencies и также использует множество транзитивных типов. Цель — явные зависимости по реальным потребителям, а не уменьшение числа записей в каждом ролевом `build.gradle.kts`.
2. Сначала добавить необходимые прямые `implementation(project(...))`, `testImplementation(project(...))` или `runtimeOnly(project(...))`, чтобы все ролевые Java/test sources имели свои зависимости до снятия экспорта. Не добавлять каждую из 17 библиотек механически в каждую роль. Например, `database-schema` содержит ресурсы Liquibase без Java classes. Разместить зависимость в runtime scope каждой соответствующей сборки или в общей инфраструктуре, которая действительно отвечает за этот ресурс. Миграционные tests объявляют свою зависимость, если она нужна на test classpath.
3. Проверить каждую из 17 экспортируемых зависимостей отдельно:

   | Группа текущих `api(project(...))` | Целевое решение |
   |---|---|
   | `database-schema` | Runtime resource dependency. Проверить наличие master и всех changesets в каждой роли, отдельно test runtime. |
   | `modules:orchestration`, `modules:identity`, `modules:projects`, `modules:integrations`, `modules:catalog`, `modules:configuration`, `modules:evaluation`, `modules:assistant`, `modules:runtime-settings`, `modules:evaluation:workflow`, `modules:analytics:observability` | Internal implementation dependency при наличии общего wiring. Если соответствующая функция передана владельцу/конкретной роли, удалить лишнюю зависимость из `runtime-composition`. Доменные реализации через `api` не экспортировать. |
   | `modules:notifications-api`, `modules:analytics-api`, `shared-kernel`, `modules:scheduling:receiver`, `modules:http-streaming` | Для каждого определить, служит ли он фактическим публичным контрактом общего модуля или только local implementation. Сохранить экспорт исключительно там, где это обосновано используемыми публичными типами/API. Consumers явно объявляют собственные зависимости, включая `modules:orchestration-api`, который сейчас доступен транзитивно. |

   На момент исходной ревизии список включает ровно 17 непосредственных project dependencies. Изменять `api` → `implementation` небольшими группами. Удалять прямые зависимости только после проверки production, test и runtime usages, а не по отсутствию одиночного `import`.
4. Проверить также внешние library dependencies (`jakarta.persistence-api`, `spring-context`, `spring-data-commons`, Spring Boot starters) и необходимые BOM. Перевести экспорт в подходящую область там, где библиотека нужна только внутреннему implementation. Ролевые приложения сами объявляют необходимые Spring modules. Не выполнять обновление версий и массовое исправление Gradle остальных доменов в этой задаче.
5. Обновить `verifyBackendModuleGraph` так, чтобы проверка включала **и декларации прямых зависимостей, и фактически разрешённый граф**. Принцип реализации (скелет):

   ```kotlin
   // Для каждого project path фиксируются разрешённые прямые зависимости
   // по scope и ожидаемые resolved classpaths.
   val declared = configuration.dependencies.withType(ProjectDependency::class.java)
       .map { it.dependencyProject.path }
       .toSet()
   check(declared == expectedDirectDependencies)
   ```

   Реализация должна использовать Gradle API текущей версии wrapper. Сравнивать `api`, `implementation`, `compileOnly`, `runtimeOnly`, тестовые declarations отдельно, учитывая наследование configurations. Для Standalone отдельно проверить `e2eCompileClasspath`, `e2eRuntimeClasspath` и собственные E2E declarations (`e2eImplementation`, `e2eCompileOnly`, `e2eRuntimeOnly` по фактическому source set), включая их наследование. Для compile/runtime/test/E2E classpaths разрешённые множества могут различаться после снятия `api`. Сохранить существующий строгий контроль транзитивного resolution, а ожидаемые графы вывести из согласованной прямой модели и scope либо описать точными конфигурационными таблицами. Не выводить allowlist из фактического resolution самой проверяемой сборки и не расширять его автоматически при несовпадении.
6. Для `runtime-composition` добавить проверку минимального обоснованного списка exported project dependencies. Зафиксировать итоговый `api` перечень в Gradle/журнале с указанием конкретного публичного контракта, если экспорт сохраняется. Архитектурные tests продолжают запрещать зависимости domain → role/composition и пересечение JPA-owner boundaries. Прежние области экспортов остальных доменных артефактов изменяются только при необходимости этой композиции.
7. Перенести test-only зависимости Standalone в `testImplementation`/`testRuntimeOnly`, если ими больше не пользуется production root или local transport. Source set E2E обязан получить нужные зависимости через собственную конфигурацию. Ролевые jars не должны обогащаться внутренними тестовыми модулями. Проверить Docker targets и текущий JAR verifier, включая точный Build SHA и checksum-совпадение Liquibase history.

**Зависит от** — шаг 7.

**Проверка** — `cd backend && ./gradlew compileJava testClasses :standalone:e2eClasses :verifyBackendModuleGraph` (или явные `:<module>:compileJava` при необходимости). Выполнить `:runtime-composition:test :control-plane:test :worker:test :standalone:test`. Зафиксировать `dependencies --configuration compileClasspath`, `runtimeClasspath`, `testCompileClasspath`, `testRuntimeClasspath` для четырёх модулей и `:standalone:dependencies --configuration e2eCompileClasspath`/`e2eRuntimeClasspath` до/после. Отдельно проверить `bootRunE2e` на собственном runtimeClasspath. Все три `bootJar` проходят существующий verifier, у каждой роли сохранён необходимый набор библиотек, отсутствуют запрещённые artifacts. Для новой проверки прямых зависимостей продемонстрировать отказ при добавлении уже транзитивно разрешённого project dependency в неверный scope на временной копии конфигурации, включая Standalone E2E scope, затем вернуть чистое рабочее состояние.

### Шаг 9 — Закрепить архитектурные границы и удалить остатки старой композиции (medium)

**Цель** — обеспечить проверяемую единственность регистраций и убрать код и tests, смысл которых исчез после cutover.

**Файлы**

- `backend/standalone/src/test/java/ru/hgd/sdlc/{ArchitectureTest,runtime/RuntimeArchitectureTest}.java`.
- `backend/standalone/src/test/java/ru/hgd/sdlc/bootstrap/{ApplicationRoleContextTest,ApiRoleContextTest,WorkerRoleContextTest,OwnedStandaloneRuntimePostgresTest}.java`, ролевые module context tests в Control Plane/Worker.
- `backend/control-plane/src/test/java/ru/hgd/sdlc/bootstrap/api/ApiModuleContextTest.java`, `backend/worker/src/test/java/ru/hgd/sdlc/bootstrap/worker/WorkerModuleContextTest.java`, `backend/build.gradle.kts`, `deploy/tests/verify-backend-jars.py`.
- Актуальные Spring root/feature configs, `docs/spec/architecture/control-plane-execution-plane.md`, инструкции запуска и приёмки.

**Детали реализации**

1. Провести повторный source usage audit. Проверить ссылки через class imports, FQCN strings, bean names, annotation conditions, profiles и tests. Удалить `ApplicationRoleComponentFilter`, ненужные standalone конфигурации, лишние aliases/`@Primary`, устаревшие resources, role-emulation helpers, копии imports и комментарии. Также проверить orphaned конфигурационные классы во всех модулях после отказа от scan. При наличии только test consumer определить его актуальное назначение, перенести требуемую проверку и удалить тест старого механизма. Время suite и тестовое покрытие не должны зависеть от альтернативной бизнес-композиции.
2. Заменить `ApplicationRoleContextTest#benchmarkExecutionComponentsAreExcludedFromTheApiRole` и `#scannerPreservesPhysicalRoleIsolationAndExplicitSchedulerRegistration` проверками настоящих role contexts. Они должны утверждать отсутствие owned benchmark/ACP/workspace beans в Control Plane, public routes/seeders и scheduler engine в Worker, наличие общих компонентов в Standalone и нужную регистрацию глобального Run schedule job. Сохранить проверки `apiWakeResolvesTheAssignedWorkerThroughTheRegistry`, `workerWakeUsesItsOwnedDispatcher`, route directory recovery и неправильной роли.
3. `WorkerModuleContextTest#workerCompositionImportsModelDiscovery` и аналогичные assertions на конкретный список импортов перевести на реальное наличие всего требуемого model discovery/transport поведения, если оно теперь импортируется вложенной функциональной конфигурацией. Сохранить тесты ресурсов, role classpath и ограничений на физическую реализацию.
4. Дополнить архитектурные тесты контролем следующих правил:
   - Ни одна из production application entry points не использует blanket component scan, `ApplicationRoleComponentFilter` и скрытое обнаружение тестовых классов. Spring Data scans проверяются своим owner-scope контрактом.
   - Standalone использует те же `ApiModuleConfiguration`/`WorkerModuleConfiguration` или их согласованные переиспользуемые блоки. Shared infrastructure импортируется единообразно.
   - Реальные контексты имеют по одному обязательному публичному use case, persistence adapter, local/remote binding, execution settings binding, runtime lifecycle и нужной регистрации каждого job. Проверки шага 1 подтверждают наблюдаемое выполнение, порядок admission, допустимые повторные попытки, отсутствие двойного эффекта и сохранение workspace/identity. Scoped/именованные guards допустимы только для реальных различий, проверенных сценарием.
   - Изоляция role artifacts подтверждается на собственных classpaths, а также реальным запуском JAR. Обычный test context и E2E имеют согласованный явный состав fixtures. Полные production roots и поддерживаемые программные builders проверяют роль до запуска несовместимого lifecycle.
   - `runtime-composition` не владеет managed entities или бизнес-репозиториями и не экспортирует реализации доменов транзитивно через искусственный API. Прямой и resolved Gradle graphs контролируются шагом 8.
   - Сохранены owner-specific repository, detached contract, event/transaction, physical adapters и запрещённые dependencies из существующих ArchUnit tests.
5. В JAR verifier сохранить контроль библиотек, schema resources, main classes, SPA и test/E2E isolation. Добавить фактически новые E2E entry/config types и удалённые scan-only классы в проверку отсутствия production fixtures. Если легитимный класс перемещён между разрешёнными role artifacts, уточнить ownership assertion, сохранив требование к поведению/границе.
6. Обновить архитектурную спецификацию схемой новой композиции и фактическими зависимостями. Описать, где добавлять новый domain bean и transport adapter, как проверить его регистрацией в одной или обеих ролях, как запускаются E2E/test contexts. Подтвердить прежние команды сборки и эксплуатационные настройки. Изменять инструкции только в относящихся к задаче местах.

**Зависит от** — шаги 6–8.

**Проверка** — `ArchitectureTest`, `RuntimeArchitectureTest`, `ApplicationRoleContextTest`, ролевые context tests, `verifyBackendModuleGraph`, JAR verifier. Source audit не находит legacy scanner, role-emulation production configuration и потерявших назначение test-only beans. Для каждого удалённого структурного теста указано, какую актуальную проверку он уступил или какой снятый механизм проверял. Публичный механизм настройки роли и артефакты документированы.

### Шаг 10 — Выполнить полную приёмку и сверить исходный и итоговый состав ролей (high)

**Цель** — подтвердить эквивалентное поведение приложения после смены Spring composition и dependency graph, включая реальное развёртывание ролей.

**Файлы и области**

- Backend module/integration/migration suites, `testing/e2e/scripts/run-local.sh`, `testing/e2e/README.md`.
- `deploy/tests/verify-backend-jars.py`, `deploy/tests/verify-backend-images.sh`, `.gitverse/workflows/ci.yml`, существующие изолированные Compose/Kubernetes acceptance сценарии.
- Журнал выполнения этого плана, baseline из шага 1, обновлённая архитектурная спецификация.

**Детали реализации**

1. Выполнить полную проверку на Java 21 с доступным PostgreSQL Docker, включая suites отдельных ролевых модулей. Для native supervisor/worker volume scenarios использовать Linux runner, для тестов с `@EnabledOnOs(OS.MAC)` — macOS с Docker. Зафиксировать успешные/неуспешные и skipped tests отдельно. Результаты CI должны относиться к итоговому SHA.

   ```bash
   cd backend
   ./gradlew test :verifyBackendModuleGraph :standalone:postgresMigrationTest
   ./gradlew :control-plane:bootJar :worker:bootJar :standalone:bootJar
   ```

   | Окружение | Обязательные платформенные проверки |
   |---|---|
   | Linux с реальным supervisor и disposable PostgreSQL | Полный gate `process-supervisor-linux` из `.gitverse/workflows/ci.yml`, включая `LinuxSubreaperProcessLauncherTest`, `OwnedLinuxSupervisorStopPostgresTest`, worker lifecycle/fence suites и отдельный `OwnedLinuxWorkerFencePostgresTest#replacementRemainsStartingUntilAnOperatorConfirmsTheExactPredecessor`. Использовать supervisor текущего SHA, `-Dhgsdlc.process-supervisor.path`, `-Dhgsdlc.test.native-postgres.url`, `-Dhgsdlc.test.native-postgres.username` и `-Dhgsdlc.test.s5.volume-root` для predecessor fence suite. Выполнять native suites в отдельных disposable DB/workspace с credentials через тестовое окружение. |
   | Linux, workspace retention и cleanup | `WorkerPartialRetentionPostgresTest`, `WorkerWorkspaceCleanupPostgresTest`, `WorkerWorkspaceCleanupExecutorTest`, применимые `LinuxCgroupProcessGroupsTest`, действующие native fixtures и отдельная disposable PostgreSQL. |
   | macOS с Docker | `OwnedStandaloneRuntimePostgresTest`, `ManagedWorkerExecutionTest`, `MacOsProcessGroupsTest`, macOS-сценарии `WorkerModelCatalogPostgresTest`, `WorkerOwnerIoPostgresTest` и `WorkerObservabilityPostgresTest`. Запускать Standalone/native tests с текущим macOS process adapter. |

   Для локального запуска использовать имеющиеся фильтры и настройки окружения из CI и [журнала предыдущего этапа](../2026-12-18-worker-execution-legacy-cleanup/execution-journal.md). Для обязательных native suites сохранить контроль реально выполненных тестов в свежих JUnit XML reports. Host-specific skip учитывается как проверка, ожидающая подходящего окружения. Условные платформенные сценарии и необходимые fixtures фиксируются отдельно с фактическим результатом.

2. Проверить JAR из корня репозитория (bash). Выбрать ровно один актуальный `human-guided-sdlc-*.jar` по действующей CI-схеме.

   ```bash
   standalone_jars=(backend/standalone/build/libs/human-guided-sdlc-*.jar)
   python3 deploy/tests/verify-backend-jars.py --standalone-image \
     backend/control-plane/build/libs/hgsdlc-control-plane.jar \
     backend/worker/build/libs/hgsdlc-worker.jar \
     "${standalone_jars[0]}"
   ```

   При проверке итогового коммита использовать текущий CI gate `HGSDLC_EXPECTED_BUILD_COMMIT` и соответствующий Build SHA. Выполнить `bash deploy/tests/verify-backend-images.sh`. Проверить production image/JAR role entry point, SPA в Standalone, schema checksum, запрет test sources и запрещённых библиотек. В изолированной среде выполнить положительные старты каждого упакованного приложения с default и явно заданной корректной ролью, отрицательные старты с несовместимой/неизвестной ролью и незавершённой схемой. Подтвердить канонизацию роли, отсутствие частичного lifecycle и сохранение действующих defaults. Выполнить registry/grants/lease проверки для packaged Worker. Сверить инвентари на собственных role classpaths после фактического запуска.
3. Выполнить полный E2E в изолированном окружении, используя действующий тестовый ключ и инструкции репозитория. Тест должен запускать новый явный E2E root через `bootRunE2e`.

   ```bash
   testing/e2e/scripts/run-local.sh
   ```

4. Подтвердить ролевую матрицу на существующих integration suites и изолированных acceptance environments.

   | Конфигурация | Проверяемый результат |
   |---|---|
   | Standalone H2 | Чистый старт, SPA, auth, Run creation/preflight, command/ACP stub, Gate/rework/continuation, workspace, Assistant, Benchmark, Scheduler и локальные события. |
   | Standalone PostgreSQL | Чистый старт с default `worker_solo`, отдельный запуск с явно заданным worker ID и повторный запуск с существующим Run на действующей схеме. Сохранены worker ID, Run/history/workspace, volume ID и workspace binding, новая incarnation корректно ограждает прежнюю. Один локальный owner, локальный transport и события. |
   | Control Plane / Worker split PostgreSQL | Реальные entry points, ограниченные DB grants, приватный HTTP wake/control/workspace, ACL/authorization, local worker tick, external callback и scheduler receiver, выполнение уже принятой работы при остановленном Control Plane. |
   | Cluster 2×2 PostgreSQL | Два Control Plane и два Worker, owner routing, restart с сохранением workspace и incarnation fencing, Scheduler без дублей, SSE/Assistant cross-replica delivery и revoke behavior, reconnect. |
   | Scheduler enabled и disabled в соответствующих ролях | В enabled mode один engine на каждый предусмотренный контекст, один addressed receiver на Worker/Standalone, локальная delivery Standalone без цикла зависимостей, наблюдаемое выполнение с единственным эффектом задания. В disabled mode отсутствуют глобальный engine и receiver, продолжается допустимая локальная работа Worker. Корректные диагностические endpoints в обоих режимах. |

   Дополнительно к общей role security regression подтвердить следующую матрицу на полном Worker context и предусмотренных endpoint tests.

   | Параметр | Проверяемый контракт |
   |---|---|
   | `hgsdlc.worker.local-wake-enabled` | При выключенном параметре обычная авторизация wake route. При включённом проверяются loopback bind (`server.address=127.0.0.1`), `server.forward-headers-strategy=none`, local/remote address, отказ от внешнего обращения и допустимый loopback wake без bearer с действующими worker ID/incarnation checks. |
   | `hgsdlc.worker.local-control-enabled` | Без параметра optional drain route/filter chain не подключены. При включённом loopback drain сохраняет действующий timeout, protocol version и проверку обеих адресных сторон, `server.forward-headers-strategy=none`, отклоняет pod/внешний трафик даже с forwarded headers. |
   | `hgsdlc.worker.operator-recovery-enabled` | При включённом параметре в Worker сохраняется `TokenAuthFilter` с `WorkerSessionQuery`, а при выключенном — стандартный путь аутентификации. Проверить допустимые и недопустимые credentials, разрешённые operator recovery действия и их fencing. |

   Проверить также совместное включение wake/control (обе `SecurityFilterChain` выбираются по своему маршруту), отсутствие Worker-only loopback chains и role-specific подмены `TokenAuthFilter` в Control Plane/Standalone, отсутствие обхода обычной авторизации и неизменность role protocol/error response. Сохранить существующий operator recovery, включая физический fencing в Standalone, где этот режим поддерживается. Использовать текущие параметры каждого предусмотренного deployment и существующие HTTP тесты.

   Использовать scope существующей приёмки и disposable DB/workspace. Сохранить HTTP/SSE/NDJSON контракты, callbacks, Gate state, idempotency receipts, local/remote timeout behavior, public security и owner DB restrictions. Новая нагрузочная оптимизация SSE с уникальными credentials остаётся самостоятельной задачей.
5. Сравнить baseline и итог по bean/route/job inventories, исполненным ролевым сценариям, EMF/transaction boundaries, JAR dependency lists и direct/compile/runtime/test/E2E graph. Каждое отличие имеет обоснование и проверку, включая согласованную унификацию execution settings/read errors и переход на фактические HTTP contracts настоящих ролей. Отдельно зафиксировать, сколько проектных зависимостей осталось exported у `runtime-composition`, какие классы/конфигурации перемещены и какие старые тесты удалены/обновлены. Производительность startup и время full suite записать для обнаружения регрессий, без отдельной цели количественной оптимизации.

**Зависит от** — шаг 9.

**Проверка** — итоговый журнал содержит конкретные команды, counts, duration, skips и реальные результаты всех ролевых проверок. Все критерии готовности закрыты. Следующий рефакторинг предметных границ можно начинать после этой приёмки.

## Риски и способы их снижения

| Риск | Вероятность | Воздействие | Способ снижения |
|---|---|---|---|
| Bean существовал только благодаря component scan | high | high | Инвентаризировать действующие роли, port bindings и controllers до cutover. Импортировать через владельца и проверить на реальном production root |
| Explicit imports и scan временно регистрируют класс дважды, меняется bean name | high | high | Атомарный переход registration, контроль qualifiers/string lookups, отсутствие overriding, тесты количества обязательных beans |
| Standalone запускает remote HTTP client вместо локального вызова или локальный вызов обходит fencing/auth | high | high | Транспортная матрица и tests split/Standalone с теми же данными, current registration/epoch checks и запрет недопустимых adapters в роли |
| Две регистрации lifecycle/jobs ведут к двойному исполнению или раннему admission | medium | high | Единый startup listener, проверки `JobRegistry`/ScheduledJobHandler и фактического исполнения, readiness/replacement/recovery/shutdown сценарии с сохранением допустимых повторных попыток |
| Цикл Scheduler → local wake/receiver → executor → handler препятствует запуску Standalone | medium | high | Сохранить ленивый receiver binding и регрессионный сценарий предыдущей декомпозиции, проверять enabled Scheduler на шагах 4–6 |
| Ролевые тесты зависели от иной композиции или искусственно добавленного physical bean | high | high | Настоящие roots и отдельные role classpaths, аудит mocks/spies и fixtures, перенос проверки на фактический HTTP контракт соответствующей роли |
| Проверка роли обходится при запуске полного контекста | medium | high | Общая проверка/канонизация production main и поддерживаемых builders, default/совместимые/недопустимые role values и отказ до lifecycle |
| E2E stub или seed исчезает, автоматически регистрируется повторно или попадает в production | high | high | Явный E2E root и прекращение автоматического обнаружения в том же срезе, отдельные test/E2E contexts, E2E classpath и JAR verification |
| Конфликт execution settings ports или неправильный workspace provider | high | high | Матрица и проверка фактических потребителей, единые Worker/Standalone execution bindings и сохранённый путь существующего Run |
| При повторном запуске Standalone меняются заданный ID или workspace binding | medium | high | Default и нестандартный ID, второй запуск на прежних данных с новым incarnation, volume/lease/fence проверки |
| Сокращение JPA scans пропускает entity или регистрирует repository дважды | medium | high | Inventory по артефактам, owner scopes, единые EMF и transaction manager, H2/PostgreSQL migration/startup и PG Worker grants |
| Перемещение composition binding создаёт cycle или нарушает owner repository boundary | medium | high | Перенос малыми срезами только при разрешённых зависимостях. Необходимые Gradle declarations и ожидаемый граф обновляются атомарно с переносом. Междоменные bridges остаются в composition, ArchUnit и Gradle guards |
| После замены `api` на `implementation` теряются compile/test типы или JAR resources | high | high | Сначала нужные direct declarations, затем изменение scope по группам, проверка всех classpaths и JAR schema/resources |
| Архитектурная проверка не ловит добавление прямой зависимости внутри разрешённого транзитивного графа | medium | high | Отдельный строгий allowlist direct declarations/scopes, сохранение resolved graph verification и negative check |
| При переносе события публикуются вне транзакции или Worker получает SSE listener | medium | high | Сохранить writer-only publication, Hibernate integrator, topology binding. Rollback/reconnect и role-JAR tests |
| Settings snapshot меняет лимиты или преждевременно допускает Worker при повреждённых данных | medium | high | Characterization tests корректных/default/старых/ошибочных настроек, узкий snapshot `AcpCapacityLimits`, прежняя применённая ревизия при ошибке, settings acknowledgment и readiness |
| При переносе optional security chains меняется авторизация Worker | medium | high | Матрица local wake/control и operator recovery, проверка loopback/forwarded headers, credentials, fencing, совместное включение chains на настоящем Worker root |
| Native/host-specific тесты пропущены при зелёном full suite | medium | high | Отдельная Linux/macOS приёмка, текущие supervisor/fence gates, проверка свежих XML reports и требуемых fixtures |

## Критические точки

1. Шаг 1 фиксирует фактическую модель ролей, явные решения по известным расхождениям и исполняемые регрессионные проверки до первого изменения production-конфигурации.
2. Шаг 2 устраняет зависимость тестов от подменных role roots и scan-only stubs. Явное подключение E2E root сопровождается прекращением автоматического обнаружения fixtures. На собственных role classpaths проверяется изоляция от физических компонентов другой роли.
3. Шаги 3–5 создают единые конфигурации возможностей и разделяют их с transport bindings. Матрица execution settings и workspace bindings, корректное применение ревизии, readiness и enabled Scheduler без цикла зависимостей подтверждаются до cutover.
4. Шаг 6 — основной cutover. После него Standalone использует общую композицию, `ApplicationRoleComponentFilter` и широкий component scan удалены. Все три упакованных приложения проходят role/transport acceptance, Standalone сохраняет настраиваемую worker identity и fencing contract.
5. Шаг 7 выполняется после стабилизации composition root. Общая инфраструктура сохраняет общую точку регистрации, а domain-owned configuration получает одного владельца. Изменения Gradle declarations и согласованной архитектурной модели при relocation входят в тот же коммит.
6. Шаг 8 вводит строгую проверку scopes и прямых зависимостей, включая Standalone E2E source set. Снятие `api` сохраняет необходимые runtime libraries и согласованный compile graph.
7. Полная PostgreSQL/Linux/macOS/E2E/JAR приёмка шага 10 подтверждает текущую модель исполнения и эксплуатации, включая optional security flags и фактическую единственность исполнения событий и заданий.

## Итоговые критерии готовности

- [ ] Control Plane, Worker и Standalone используют переиспользуемые явные конфигурации функций. Standalone импортирует общую инфраструктуру, обе роли, локальный owner transport и SPA.
- [ ] В production отсутствуют широкий component scan, `ApplicationRoleComponentFilter`, ручной список exclusions Standalone и дублирующие scan-only конфигурации, включая утратившие назначение tests/fixtures.
- [ ] Добавление доменного bean в существующую функциональную конфигурацию делает его доступным во всех предусмотренных ролях через единый путь импорта.
- [ ] Исполняемые ролевые проверки шага 1 созданы до изменения production-конфигураций и применяются при переходе. Ролевые тесты используют реальные `ApiApplication`, `WorkerApplication`, `HgdSdlcApplication` и явные окружения. Собственные role classpaths и все три запущенных JAR подтверждают изоляцию ролей, включая HTTP contracts. E2E root находится в отдельном source set, `bootRunE2e` работает с прежним внешним интерфейсом, stubs/seeders и BCrypt fixtures подключаются явно, production JAR не содержит тестовых adapters.
- [ ] Production mains и предусмотренные builders подтверждают корректные defaults, канонизацию role properties и отказ при несовместимой роли до несовместимого lifecycle. Частичные configuration tests сохраняют свою изоляцию.
- [ ] Для четырёх конфликтующих execution ports утверждены и проверены фактические bindings и consumers в трёх ролях. Один `ExecutionSettingsRevisions` в каждой исполняющей роли использует узкий snapshot Worker. Сохранены квоты, ошибки исполнения/read snapshot, применённая ревизия при ошибке и публичный Runtime Settings API.
- [ ] Standalone с default и явно заданным worker ID сохраняет при рестарте идентичность, volume ID, workspace binding и существующие Run с новой incarnation. Физическая работа использует текущий owner workspace, сохранённый путь Run и fence-проверки при различных значениях workspace settings.
- [ ] Матрица local/remote bindings подтверждена. Standalone использует прямые owner calls, split — предусмотренный приватный HTTP. Сохранены authorization, incarnation/fencing, timeout/error semantics и transaction boundaries.
- [ ] `runtime-composition` содержит общие инфраструктурные компоненты и междоменные биндинги. Доменные registrations имеют владельцев, сохранены owner contracts, единственный EMF и transaction manager, schema admission, Liquibase history и DB grants.
- [ ] Каждая оставшаяся `api(project(...))` зависимость `runtime-composition` обоснована конкретным публичным контрактом. Роли и тесты имеют явные зависимости, отсутствует неявный экспорт доменных implementations.
- [ ] `verifyBackendModuleGraph` проверяет разрешённые прямые declarations/scopes и фактические compile/runtime/test classpaths, включая Standalone `e2eCompileClasspath` и `e2eRuntimeClasspath` и E2E declarations. Переносы классов сохраняют согласованный граф в каждом коммите. Существующие архитектурные проверки сохранены и дополнены ролевыми/композиционными invariants.
- [ ] Scheduler engine, local timers, receiver, worker lifecycle, startup admission и Run/Assistant events зарегистрированы в предусмотренных ролях однократно. Проверены фактическое исполнение без двойного эффекта, допустимые recovery/shutdown retries, readiness, режимы Scheduler enabled/disabled, Standalone local delivery без цикла зависимостей, local events и transactional PostgreSQL transport.
- [ ] Optional Worker security contracts для local wake, local control и operator recovery сохранены при выключенных и включённых параметрах. Проверены loopback restrictions, forwarded headers, credentials, совместное подключение security chains, error mapping и fencing.
- [ ] `./gradlew test :verifyBackendModuleGraph` и `./gradlew :standalone:postgresMigrationTest` проходят. Linux supervisor/predecessor fencing и native workspace tests и macOS-specific сценарии выполнены на подходящих окружениях с результатами обязательных suites. Отсутствуют новые предупреждения компилятора и необъяснённые skips/failures.
- [ ] `:control-plane:bootJar :worker:bootJar :standalone:bootJar`, `deploy/tests/verify-backend-jars.py` и соответствующий role image gate проходят. Сохраняются текущие entry points, имена артефактов, host/role настройки, единственная production schema и правильный состав библиотек.
- [ ] Полный `testing/e2e/scripts/run-local.sh` проходит в изолированной среде. Результаты и причины всех выявленных отказов документированы по правилам репозитория.
- [ ] Standalone H2/PostgreSQL, split и кластерная 2×2 приёмка подтверждены. Итоговый bean/route/job/dependency inventory сопоставлен с исходным, архитектурная спецификация отражает реализованную композицию.
