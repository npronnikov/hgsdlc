# План разбиения backend на модули API и worker

> Исполнять по задачам с `subagent-driven-development` или `executing-plans`. Чекбоксы отмечать после прохождения проверок соответствующего шага.

**Цель.** Разделить API и воркер на уровне Java-компиляции, тестового запуска и выпускаемых Docker-образов. В split API-образ содержит `:core` и `:api`, а Java-код исполнения воркера входит в отдельный образ с `:core` и `:worker`. API сохраняет публичный HTTP, а воркер исполняет Run и обслуживает внутренний HTTP. Выпускать один standalone JAR для хоста и раздельные Docker-образы для Compose и Kubernetes. В обоих контейнерных вариантах работают один экземпляр PostgreSQL, один frontend, две реплики API и два воркера с Qwen Code в образе.

**Предел задачи.** Использовать текущие `RunEntity`, JPA-репозитории, модель чтения из PostgreSQL и контракты Run, Gate, Assistant и Benchmark. Переносить код и разрывать зависимости по портам. У модулей одна версия выпуска, действующая схема v2 и один комплект существующих Liquibase changelog.

**Стек.** Java 21, Gradle Wrapper 8.8 с Kotlin DSL, Spring Boot 3.3, Liquibase, H2, PostgreSQL, JUnit 5, ArchUnit, Docker, Docker Compose, Kubernetes и Kustomize.

Основа сверки от 11 декабря 2026 г. — `e97c841b`, включая включение v2 по умолчанию в `bdc383814` и последующие изменения мониторинга, публикации, Benchmark и остановки воркера. Gradle собирает один Java-проект. Текущие роли Spring, общий исполняемый JAR и раздельные Docker-образы служат исходной конфигурацией для переноса. [Текущий Gradle build](../../../backend/build.gradle.kts) · [Решения D3](../../superpowers/plans/2026-12-08-worker-execution-v2.md) · [Включение v2 по умолчанию](2026-12-11-worker-execution-v2-default.md) · [Контракт ролей пользователей](../../../openspec/specs/backend-role-authority/spec.md)

## Краткое резюме

В действующем split v2 API проверяет права, читает PostgreSQL, принимает и сохраняет команды и отправляет wake после commit. Назначенный воркер исполняет Run, обслуживает запросы к workspace и подбирает задания через poll. Порядок приёма команд, идемпотентность и внутренний HTTP переиспользуются при переносе. [Приём команды](../../../backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunCreationService.java) · [HTTP-адаптеры API](../../../backend/src/main/java/ru/hgd/sdlc/bootstrap/WorkerOwnerReadConfiguration.java) · [Расписание воркера](../../../backend/src/main/java/ru/hgd/sdlc/application/execution/service/WorkerRuntimeSchedule.java)

Все три роли в выпускаемых JAR используют v2. При обычном запуске Liquibase подготавливает общую схему по `db.changelog-worker-execution-v2-runtime.yaml`. Режимы `legacy` и `foundation` доступны через тестовый маркер `worker-execution-test-fixtures` и свойство `hgsdlc.test.worker-fixture`. При переносе сохраняются эти тесты и отдельные проверки операционных сценариев v2. [Выбор режима](../../../backend/src/main/java/ru/hgd/sdlc/application/execution/support/WorkerExecutionMode.java) · [Стартовый changelog](../../../backend/src/main/resources/db/changelog/db.changelog-worker-execution-v2-runtime.yaml)

Сначала зафиксировать состав ролей и проверить границу на небольшом сквозном переносе, затем переносить остальные группы на основе фактических зависимостей. Разрыв связи с локальной реализацией нужен там, где он мешает компиляции или запуску без соседнего модуля. Изменения Spring-проводки ограничены составом перенесённых групп и их проверкой на отдельном classpath.

## Архитектурные решения

```mermaid
flowchart TD
    app["Standalone · :bootJar"]
    apiJar["api-runtime · :api:bootJar"]
    workerJar["worker-runtime · :worker:bootJar"]
    api[":api"]
    worker[":worker"]
    core[":core"]
    app --> api
    app --> worker
    app --> core
    apiJar --> api
    workerJar --> worker
    api --> core
    worker --> core
```

| Модуль | Что переносим | Что проверяем |
| --- | --- | --- |
| `:core` | Доменные сущности и статусы, общие порты и результаты use case, транзакционные операции над общей БД, persistence-адаптеры, changelog и минимальная общая HTTP/security-обвязка | Для компиляции и тестов достаточно самого модуля и внешних зависимостей. Доменный пакет сохраняет текущие ограничения ArchUnit. |
| `:api` | Публичные контроллеры и REST DTO, мапперы, API-специфичные сервисы, HTTP-клиенты адресного воркера и `ApiApplication` | Публичный HTTP поднимается из `:api:bootJar` с `:core` и внешними зависимостями. Операции над локальным workspace делегируются порту. |
| `:worker` | Исполнение нод, Git/ACP, локальная работа с файлами, регистрация и очередь воркера, фоновое исполнение, внутренние серверные маршруты и `WorkerApplication` | Внутренний HTTP и рабочий runtime поднимаются из `:worker:bootJar` с `:core` и внешними зависимостями. |
| Корневой `backend` (`:`) | `HgdSdlcApplication`, выбор роли в совмещённой сборке, связывание модулей, базовые ресурсы, встраивание SPA и интеграционные тесты нескольких ролей | `:bootRun`, standalone JAR для хоста и CLI, совместимый Docker target `runtime` используют корневую точку входа. |

Для библиотек применять `java-library` и обычные JAR. Корень подключает обычные JAR трёх проектов. `:api` и `:worker` используют `implementation(project(":core"))` и дополнительно собирают свои исполняемые JAR из собственного `main` и `runtimeClasspath`. Экспорт типа через `api` допустим, когда этот тип входит в фактическую публичную сигнатуру библиотеки. В корне объявить прямую зависимость от `:core` для используемых типов.

`:core` содержит код, которым пользуются обе роли, в том числе общие контракты адресации воркера и операции над БД. Владельца каждого адаптера определять по вызывающим сторонам. `WorkspacePort` доступен обеим ролям. Локальные реализации, включая `DefaultWorkspaceAdapter`, `RunStepService`, `WorkerRunProcesses` и `AcpProcessManager`, принадлежат `:worker` и отсутствуют в API-образе. Общие правила, которые исполняются на обеих сторонах, остаются в одном месте.

**Регистрация Spring.** `ApiApplication` и `WorkerApplication` явно импортируют `CoreModuleConfiguration` и конфигурацию своей роли. Эти точки входа используются в исполняемых JAR и изолированных тестах. Корневая сборка использует те же модульные конфигурации со связыванием standalone. При сохранении широкого scan исключить из него ролевые точки входа и явно импортируемые группы. В split API использует HTTP-реализации портов, а standalone получает локальные реализации в той же JVM.

### Исполняемые артефакты и D3

Это решение заменяет требование D3 об общем JAR для split-образов. Все артефакты выпускаются из одной ревизии и с одной версией. Каждый Docker target устанавливает свой файл как `/app/app.jar`. [D3 и D4](../../superpowers/plans/2026-12-08-worker-execution-v2.md) · [Текущий Dockerfile](../../../deploy/backend.Dockerfile)

| Назначение | Сборка из `backend/` | Java-код приложения | Точка входа |
| --- | --- | --- | --- |
| `api-runtime` | `./gradlew :api:bootJar` | `:api` и `:core` | `ru.hgd.sdlc.bootstrap.ApiApplication` |
| `worker-runtime` | `./gradlew :worker:bootJar` | `:worker` и `:core` | `ru.hgd.sdlc.bootstrap.WorkerApplication` |
| Совмещённый `runtime` для действующих установок | `./gradlew :bootJar -PskipFrontend=true` | корень, `:core`, `:api` и `:worker` | `ru.hgd.sdlc.bootstrap.HgdSdlcApplication` |
| Standalone для хоста, CLI и дистрибуции | `./gradlew :bootJar` | корень, `:core`, `:api` и `:worker` со SPA | `ru.hgd.sdlc.bootstrap.HgdSdlcApplication` |

Приёмка проверяет состав `/app/app.jar`, извлечённого из собранного API-образа, включая `BOOT-INF/classes` и вложенные библиотеки. Проверка отклоняет классы `:worker` независимо от имени архива и состояния Spring-бинов. Модульные тесты и проверка Gradle-графа подтверждают ту же границу до упаковки.

### Варианты поставки

| Вариант | Артефакты и точка входа | Топология после первичной настройки |
| --- | --- | --- |
| `standalone` на хосте | `cd backend && ./gradlew :bootJar`, затем `java -jar` с собранным JAR из `backend/build/libs/` | Один Boot JAR со SPA. API и локальный воркер работают в одной JVM, PostgreSQL подключается по `DB_URL`. Для AI-сценариев используется Qwen Code, установленный на хосте. |
| Docker Compose | `deploy/compose.split.yaml`, сборка целей `api-runtime`, `worker-runtime` и frontend `runtime` | Один экземпляр PostgreSQL, один frontend, две реплики сервиса `backend` с API и два адресных воркера `worker-1` и `worker-2`. |
| Kubernetes | `deploy/k8s` и `deploy/k8s-bootstrap`, те же образы API и worker, frontend из цели `kubernetes` | Один экземпляр PostgreSQL, один frontend, две реплики `Deployment/hgsdlc-api` и два Pod `StatefulSet/hgsdlc-worker`. Frontend обращается к Service `backend`, API адресует воркеров через headless Service `hgsdlc-workers`. |

Обе реплики каждой роли используют один образ. Для Compose и Kubernetes образ `worker-runtime` собирается с пакетом `@qwen-code/qwen-code` и CLI `qwen`. Настройки провайдера монтируются в worker только для чтения, состояние сессий хранится на постоянном томе в каталоге конкретного воркера. Образы API и worker для обоих вариантов имеют общую ревизию и версию приложения. [Слой Qwen Code](../../../deploy/backend.Dockerfile) · [Профили запуска и сессии агентов](../../superpowers/plans/2026-12-11-local-deployment-profiles.md)

Для новой PostgreSQL первичная настройка использует один API и ноль воркеров. API применяет runtime Liquibase и создаёт первого администратора. После первого входа включается штатная топология с двумя API и двумя воркерами. Хостовый режим использует текущие правила инициализации для выбранного Spring-профиля. [Действующий bootstrap Compose](../../../deploy/compose.bootstrap.yml) · [Bootstrap Kubernetes](../../../deploy/k8s-bootstrap/kustomization.yaml)

### Гексагональная архитектура и command/query

Gradle-модули задают границы между ролями. Внутри них сохраняется направление зависимостей между доменом, прикладными сценариями, портами и адаптерами.

- В `:api` публичный контроллер преобразует HTTP DTO в параметры прикладного вызова и обращается к входному порту. Когда сценарию требуется операция на владельце Run, HTTP-клиент реализует его выходной порт.
- В `:worker` внутренние контроллеры и фоновые триггеры вызывают входные порты исполнения. Прикладной код обращается к локальным файлам, Git и процессам через выходные порты. Соответствующие адаптеры подключаются конфигурацией Spring.
- В `:core` находятся общие правила, входные и выходные порты и переиспользуемые сценарии. JPA-адаптеры лежат в пакете `adapters.persistence` и реализуют выходные порты. Домен и прикладные сценарии сохраняют ограничения `ArchitectureTest`.

Команда выражает намерение изменить состояние. Например, `POST /api/runs` переводится в существующий `CreateRunCommand` и передаётся сценарию создания. Запрос читает состояние через свой вход. Например, `GET /api/runs/{runId}` делегирует чтение `ExecutionQueryUseCase`. У воркера чтение дерева workspace также остаётся query, хотя внутренний транспорт использует `POST` для передачи параметров. Сохранение файла проходит через command-порт. [Создание Run](../../../backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RunCreationFacade.java) · [Чтение Run](../../../backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RuntimeController.java) · [Входы воркера](../../../backend/src/main/java/ru/hgd/sdlc/adapters/internal/worker/WorkerRunWorkspaceController.java)

При переносе использовать существующие входы command/query и их узкие интерфейсы. Оба типа сценариев работают с текущей JPA-моделью через соответствующие порты. `ArchitectureTest` проверяет направление зависимостей слоёв, а `RuntimeArchitectureTest` закрепляет разделение command/query для исполнения. [Правила слоёв](../../../backend/src/test/java/ru/hgd/sdlc/ArchitectureTest.java) · [Проверки command/query](../../../backend/src/test/java/ru/hgd/sdlc/runtime/RuntimeArchitectureTest.java)

### Карта файлов

Для Java-путей в задачах ниже `backend/src/main/java/ru/hgd/sdlc/` — исходное дерево. После переноса оно же используется внутри `backend/core/`, `backend/api/` или `backend/worker/`. Перемещать файлы с исходными именами пакетов, где это не мешает ограничить сканирование и доступность типов. Переименовывать пакеты общих HTTP-контрактов и конфигураций отдельными маленькими коммитами.

| Участок | Исходные файлы или пакеты | Целевое размещение |
| --- | --- | --- |
| Сборка | `backend/settings.gradle`, `backend/settings.gradle.kts`, `backend/build.gradle.kts`, `backend/gradle/` | Kotlin settings и standalone Boot build в `backend/`. В `core/build.gradle.kts` обычный JAR. В `api/build.gradle.kts` и `worker/build.gradle.kts` обычные JAR и задачи `bootJar` для своих ролей. |
| Общая БД | `domain/**`, `adapters/persistence/**`, `bootstrap/PersistenceAdaptersConfig.java`, `WorkerSchemaRuntimeConfiguration`, `WorkerSchemaMigration`, `src/main/resources/db/changelog/**` | Общий механизм Liquibase, маркеры и адаптеры в `:core`. Все точки входа делегируют режим миграции этому механизму. Сохранить путь `classpath:db/changelog/…`. |
| Конфигурации Spring | `bootstrap/HgdSdlcApplication.java`, `ApplicationRole.java`, `ApplicationRoleComponentFilter.java`, `PluginAdaptersConfig.java`, `RuntimeSchedulingConfig.java` | Корень сохраняет выбор роли в совмещённой сборке, общий `ApplicationRole` переезжает в `:core`. Ролевые точки входа импортируют свою конфигурацию из соответствующего модуля. |
| Публичный HTTP | `adapters/rest/**` и используемые публичными контроллерами API-сервисы | `:api`. Общие обработчики ошибок, auth-фильтры и MVC-поддержку сначала вынести в общий пакет. |
| Внутренний HTTP | `adapters/internal/worker/*Client.java`, `*Controller.java`, тела запросов и версия протокола | API-клиенты в `:api`, обработчики исполнения в `:worker`, wire DTO, пути, версия и общая MVC-поддержка в `:core`. Транспорт наблюдаемости, используемый в нескольких ролях, остаётся общим. |
| Операции Run | `RuntimeQueryService`, `RuntimeCommandService`, `RunUserFileService`, `RunCreationFacade`, `RunScheduleService` и порты в `application/execution/port/**` | Существующие операции БД и порты в `:core`. API-координация в `:api` либо общем use case, если его вызывает воркер. Локальные действия и их адаптеры в `:worker`. |
| Локальное исполнение | `WorkerRuntimeConfiguration`, `WorkerRuntimeLifecycle`, `WorkerProcessConfiguration`, `adapters/plugin/agent/**`, `adapters/plugin/executor/**` и конкретные process/Git/workspace-адаптеры | `:worker` после инвентаризации вызывающих сторон. |
| Ресурсы и доставка | `backend/src/main/resources/application*.yml`, `deploy/backend.Dockerfile`, `.gitverse/workflows/ci.yml`, `e2e/scripts/run-local.sh` | Общие настройки и build info из корня включаются в каждый Boot JAR. SPA добавляется полному standalone. `deploy/tests/verify-backend-jars.py` проверяет состав собранных JAR и файлов из Docker-образов. |
| Топология split | `deploy/compose.prod.yml`, `deploy/compose.bootstrap.yml`, `deploy/nginx.conf`, `deploy/frontend.Dockerfile`, `deploy/k8s/`, `deploy/k8s-bootstrap/` | Добавить `deploy/compose.split.yaml`, `deploy/.env.split.example` и `deploy/nginx-compose.conf`. В Compose и штатном Kubernetes запускать 2 API и 2 worker. Документировать сборку, первый запуск и обновление каждым способом. |

Новые конфигурации лежат в указанных каталогах Java-пакетов. В таблице приведены классы, которыми пользуются композиция корня и отдельные тестовые контексты.

| Путь | Классы |
| --- | --- |
| `backend/core/src/main/java/ru/hgd/sdlc/bootstrap/core/` | `CoreModuleConfiguration.java` |
| `backend/core/src/main/java/ru/hgd/sdlc/bootstrap/` | `ApplicationRole.java`, `WorkerSchemaMigration.java` |
| `backend/api/src/main/java/ru/hgd/sdlc/bootstrap/` | `ApiApplication.java` |
| `backend/api/src/main/java/ru/hgd/sdlc/bootstrap/api/` | `ApiModuleConfiguration.java`, `ApiWorkerHttpConfiguration.java` |
| `backend/worker/src/main/java/ru/hgd/sdlc/bootstrap/` | `WorkerApplication.java` |
| `backend/worker/src/main/java/ru/hgd/sdlc/bootstrap/worker/` | `WorkerModuleConfiguration.java`, `WorkerHttpConfiguration.java` |
| `backend/src/main/java/ru/hgd/sdlc/bootstrap/` | Текущая конфигурация выбора роли, привязки standalone и обработка запуска CLI. Исторические привязки нужны для тестовых режимов. |

### Поведение, которое фиксируем как критерий

| Режим | Точка входа, поверхности и зависимости |
| --- | --- |
| `standalone` по умолчанию | Публичный API и один локальный воркер v2 в одной JVM. При отсутствии явного ID используется `worker_solo`, по умолчанию workspace — `/tmp/workspace`. `bootRun` использует `local,postgres`. Workspace, wake и локальные операции идут напрямую. Полный JAR отдаёт SPA. |
| `api` | `ApiApplication` поднимает публичный login/CRUD и NDJSON/SSE. Чтение и транзакционный приём команд в PostgreSQL, HTTP-вызовы к владельцу, wake после commit. MVC async executor и отдельное обновление маршрутов. Ни одна реализация воркера не упаковывается в JAR и образ. |
| `worker` | `WorkerApplication` поднимает внутренний HTTP с проверкой владельца и поколения, v2 runtime и локальные wake/drain. Для split используется явно заданный ID и параметры рабочего тома. Ролевой JAR содержит исполнение и общий код. |
| `e2e` | Standalone v2 на одноразовой файловой H2 с изолированным workspace и заглушкой агента. `e2e/scripts/run-local.sh` подготавливает путь БД и workspace и на Linux указывает native supervisor. |
| `legacy` и `foundation` | Исторические сценарии на тестовом classpath со своим профилем fixtures. Они сохраняют прежние ветки и покрытие. |
| `--hgsdlc.schema-migrate-only=true` | Режим обслуживания сохраняет отдельный DB-only контекст и цели `worker-v2-cutover` и `worker-v2-schema`. Штатное обновление приложения выполняет стартовый runtime changelog. |

## Шаги реализации

### 0. Снять исходные проверки и состав зависимостей

**Сложность.** Средняя. **Основа.** Текущая ветка worker execution v2.

- [ ] Записать SHA основы с `git rev-parse HEAD`, версии через `java -version` и `cd backend && ./gradlew --version`. Сверить JDK 21. Для Gradle-тестов на Testcontainers, включая `:postgresMigrationTest`, нужен Docker. Отдельная изолированная БД используется для проверки упакованного JAR и Kubernetes. Для bootRun/E2E использовать тестовую настройку ключа секретов. Секреты и DSN с паролем в артефакты проверок не включать.
- [ ] Из корня `backend/` прогнать точечную исходную проверку.

```bash
./gradlew :test \
  --tests '*ApplicationDatabaseProfileTest' \
  --tests '*RoleContextTest' \
  --tests '*ApiRoleHttpTest' \
  --tests '*ArchitectureTest' \
  --tests '*WorkerHttpClientProtocolTest' \
  --tests '*WorkerWakeRoutingTest' \
  --tests '*WorkerDrainConfigurationTest' \
  --tests '*WorkerRuntimeCompositionTest' \
  --tests '*WorkerRuntimeH2PersistenceTest' \
  --tests '*WorkerSchemaBootstrapTest'
```

- [ ] Снять исходную ведомость для `standalone`, `api` и `worker` в обычном v2. Записать HTTP mappings, startup callbacks, executor, scheduling, auth и момент готовности после миграций. Проверить начальное администрирование, `local-wake-enabled`, `local-control-enabled` и `model-catalog.enabled` там, где они влияют на состав. Исторические контексты проверить с их fixture-профилями. Для HTTP сверить security chain и статус с тестовым принципалом.
- [ ] Проверить вызовы через `rg` по именам классов и портов для workspace, Run admission, Assistant, observability, Benchmark, External Gate, catalog и publication. В таблицу переноса внести фактический пакет, назначение, вызывающие роли, владельца бина, условие активации и требуемые ресурсы. Особо отметить package-private вызовы, статические ссылки на вложенные DTO и транзитивные зависимости из общего класса.
- [ ] Зафиксировать исходные Gradle-задачи, имена тестовых отчётов и команды запуска. В частности, проверить `./gradlew projects`, активный settings-файл, корневые `:test`, `:postgresMigrationTest`, `:bootJar` и `:bootRun`. Источник правил E2E и CI указан в ссылках. [AGENTS.md](../../../AGENTS.md) · [Текущий CI](../../../.gitverse/workflows/ci.yml) · [E2E](../../../testing/e2e/README.md)
- [ ] Критерий готовности — есть исходные результаты и список расхождений, если часть тестов пропущена по требованиям ОС, Docker или native supervisor. Продолжать с отмеченной причиной каждого исходного пропуска. Исправление сторонних исходных сбоев выносить из переноса классов.

### 1. Ввести подпроекты и автоматическую проверку графа

**Сложность.** Средняя. **Зависимость.** Шаг 0.

Файлы `backend/settings.gradle`, `backend/settings.gradle.kts`, `backend/build.gradle.kts` и три новых build-файла подпроектов. Docker builder обновить в том же коммите, когда includes начнут требовать каталоги подпроектов.

- [ ] Сделать `settings.gradle.kts` единым settings-файлом для локального запуска и Docker. Удалить дублирующий `backend/settings.gradle` после переноса его содержимого. Первый коммит может включать пустые проекты.

```kotlin
rootProject.name = "human-guided-sdlc"
include(":core", ":api", ":worker")
```

- [ ] Подключить `java-library` в трёх подпроектах. Применить общие настройки JDK 21, Maven Central, Spring Boot 3.3.0 BOM, Testcontainers BOM 1.21.4 и JUnit Platform. Задать для библиотек `version = rootProject.version` и сохранить их имена `core`, `api`, `worker`. Для новых `JavaCompile` задать `-parameters` и UTF-8. Lombok и его annotation processor подключать в проектах, где компилируются классы с Lombok. Для перенесённых тестов перенести нужные настройки Gradle Test и проброс параметров из `tasks.withType<Test>`.
- [ ] Добавить прямые проектные зависимости. На этом шаге корневой проект продолжает содержать исходный код и создавать исполняемый JAR.

```kotlin
// backend/api/build.gradle.kts и backend/worker/build.gradle.kts
plugins {
    `java-library`
}
dependencies {
    implementation(project(":core"))
}

// Добавить в dependencies блока backend/build.gradle.kts
// implementation(project(":core"))
// implementation(project(":api"))
// implementation(project(":worker"))
```

- [ ] Добавить в корне проверку `verifyBackendModuleGraph` и привязать её к корневому `check` и CI. Рабочий вариант проверки использует реальные проектные компоненты выбранной конфигурации, поэтому ловит транзитивную связь через тестовый fixture или общую библиотеку. Импорты Gradle-типов размещать в начале build-файла.

```kotlin
import org.gradle.api.artifacts.component.ProjectComponentIdentifier
import org.gradle.api.artifacts.result.UnresolvedDependencyResult

val allowedModuleDependencies = mapOf(
    ":core" to emptySet<String>(),
    ":api" to setOf(":core"),
    ":worker" to setOf(":core"),
)
val moduleClasspaths = listOf(
    "compileClasspath", "runtimeClasspath", "testCompileClasspath", "testRuntimeClasspath",
)

subprojects {
    val owner = this
    val path = owner.path
    val allowed = allowedModuleDependencies.getValue(path)
    tasks.register("verifyBackendModuleGraph") {
        doLast {
            moduleClasspaths.forEach { configurationName ->
                val configuration = owner.configurations.getByName(configurationName)
                val resolution = configuration.incoming.resolutionResult
                val unresolved = resolution.allDependencies.filterIsInstance<UnresolvedDependencyResult>()
                check(unresolved.isEmpty()) {
                    "$path/$configurationName has unresolved dependencies: ${unresolved.joinToString { it.attempted.displayName }}"
                }
                val actual = resolution.allComponents
                    .mapNotNull { (it.id as? ProjectComponentIdentifier)?.projectPath }
                    .toSet() - path
                check(actual == allowed) {
                    "$path/$configurationName: expected project dependencies $allowed, got $actual"
                }
            }
        }
    }
}
val verifyBackendModuleGraph by tasks.registering {
    dependsOn(allowedModuleDependencies.keys.map { "$it:verifyBackendModuleGraph" })
}
tasks.named("check") { dependsOn(verifyBackendModuleGraph) }
```

- [ ] Проверить чувствительность задачи на временной локальной правке `testImplementation(project(":worker"))` в `api/build.gradle.kts`. Ожидается ошибка для `:api/testCompileClasspath` или `:api/testRuntimeClasspath`. Проверить отказ при неразрешимой зависимости и при исчезновении ожидаемого ребра `:api → :core`. Убрать контрольные правки до коммита и повторить положительную проверку четырёх classpath каждого модуля.
- [ ] В Docker builder копировать `backend/core/build.gradle.kts`, `backend/api/build.gradle.kts` и `backend/worker/build.gradle.kts` в соответствующие каталоги. `COPY` исходников модуля добавлять в том же коммите, в котором появляется его `src`. Сохранить `deploy/backend.Dockerfile` в одном коммите с добавлением `include`, чтобы Docker сборка между шагами оставалась рабочей.
- [ ] Из `backend/` запустить `./gradlew projects`, `./gradlew :verifyBackendModuleGraph` и `./gradlew :test --tests '*RoleContextTest'`. Из корня собрать `docker build -f deploy/backend.Dockerfile --target api-runtime -t hgsdlc-api:modules-local .`. Три подпроекта видны, граф проходит, роли стартуют как прежде. Этот промежуточный коммит сохраняет старую упаковку. Docker targets переключаются на самостоятельные JAR в шаге 8. [Gradle build](../../../backend/build.gradle.kts) · [Docker builder](../../../deploy/backend.Dockerfile)

- [ ] До общего переноса доказать границу на существующем wake-пути. Начать с `WorkerWakeHttpClient` в `:api` и его небольшой зависимости `WorkerWakeSender`/wire-типов в `:core`. Перенести минимальное замыкание импортов, сохранив текущее связывание `WorkerOwnerReadConfiguration` в корне и существующий обработчик. Проверить `:api:compileJava` и корневые `ApplicationRoleContextTest`, `WorkerWakeEndpointTest`, `WorkerWakeRoutingTest` и `WorkerHttpClientProtocolTest`. Это первая проверка на реальных классах. Для первой закрытой группы воркера выполнить такой же перенос и проверить `:worker:compileJava` сразу в её коммите. Контексты из шага 7 добавлять вместе с конфигурацией соответствующей роли.


### 2. Развязать клиент и сервер внутреннего HTTP

**Сложность.** Средняя. **Зависимость.** Шаг 1.

Файлы `adapters/internal/worker/`, `adapters/rest/ApiError.java`, `ApiResponseBodyAdvice.java`, `PlainApiResponse.java`, `GlobalExceptionHandler.java`, `adapters/rest/auth/`, `adapters/rest/settings/AppLogEventStream.java`, `bootstrap/SecurityConfig.java`, `OidcAuthConfig.java`, `WebMvcConfig.java` и тесты `adapters/internal/worker/`. Первая правка выполняется в исходном дереве, пока все классы компилирует корень.

- [ ] Зафиксировать wire-форму для каждого клиента. В `WorkerHttpClientProtocolTest` сверить имеющиеся проверки заголовка протокола и ответов сервера. Для затрагиваемых пар добавить точечную проверку соответствия HTTP-метода, пути, полей запроса и содержимого ответа. Для ошибки версии перед открытием multipart/stream сохранить проверку `apiObservabilityRouteChecksWireVersionBeforeReadingTheBody` в `WorkerObservabilityPostgresTest`.
- [ ] Вынести общие HTTP-данные из серверных реализаций. `WorkerRunWorkspaceClient` обращается к `WorkerBenchmarkJudgeLogController.PATH` и вложенному `Request`. Перенести текущий путь и record в отдельный общий файл `adapters/internal/worker/WorkerBenchmarkJudgeLogRequest.java`. Сохранить поле `offset` типа `Long`, валидацию владельца и отдельную серверную проверку обязательного offset. Серверный метод принимает общий record, клиент создаёт тот же record. Например, содержимое перенесённого контракта выглядит так.

```java
package ru.hgd.sdlc.adapters.internal.worker;

import java.util.UUID;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.domain.shared.ValidationException;

public record WorkerBenchmarkJudgeLogRequest(
        String workerId, UUID incarnationId, String source, Long offset) {
    public static final String PATH =
            "/internal/worker/benchmarks/{runId}/cases/{caseId}/evaluations/{evaluationId}/log";

    public Identity requireIdentity() {
        if (workerId == null || workerId.isBlank() || workerId.length() > 160 || incarnationId == null) {
            throw new ValidationException("A valid worker identity is required");
        }
        return new Identity(workerId, incarnationId);
    }
}
```

- [ ] Перенести `PATH`, `WORKER_HEADER` и `INCARNATION_HEADER` из `WorkerObservabilityHttpClient` в общий HTTP-контракт. Путь остаётся `/internal/worker/observability/`, заголовки остаются `X-HGSDLC-Worker-Id` и `X-HGSDLC-Worker-Incarnation`. Клиент и контроллер используют общие константы. Пройти таким же способом все пары `*Client` и `*Controller`, чтобы каждая сторона импортировала DTO и порт, а не реализацию на другом конце HTTP.
- [ ] Выделить общий пакет для MVC-ошибок, auth и нужных обеим ролям служебных компонентов. Вынести `ApiError`, JSON auth handler, используемые обеими ролями фильтры, `GlobalExceptionHandler` и `AppLogEventStream` из путей публичного REST. `ApiResponseBodyAdvice` и `PlainApiResponse` перенести вместе, если оба используются общими обработчиками. Сохранить действующее ограничение обёртки на `/api`, в том числе выдачу сырых внутренних ответов, файлов, NDJSON и SSE. Проверить импорты общего обработчика ошибок, чтобы в общую конфигурацию попадали типы ошибок и JSON-поддержка, а публичные контроллеры подключал модуль API.
- [ ] Сохранить `WorkerHttpProtocolConfiguration` с проверкой версии на существующем маршруте. Проверить запрос без заголовка и с действующей версией, ранний `400` при неподдерживаемой или повторённой версии, правильный код ошибки и заголовок ответа. Сохранить отложенный разбор multipart на worker paths, стандартный multipart на публичных маршрутах и обработку async dispatch. `WorkerWakeConfiguration` и `WorkerDrainConfiguration` сохраняют отдельные цепочки и проверку loopback.
- [ ] Зафиксировать совместимость наблюдаемости. `WorkerObservabilityController` и `WorkerObservabilityHttpClient` включаются через `WorkerExecutionMode.V2Schema` во всех штатных ролях. `WorkerLiveObservability` требует исходящий транспорт и локальный ACP-статус. Сохранить общий транспорт или развести исходящий вызов и локальную пробу по портам. API сохраняет зарегистрированный маршрут, раннюю проверку версии и прежний ответ недоступности на запрос к локальному владельцу. Standalone может обращаться к другим воркерам, а воркер отвечает за свою пару ID и поколения. В общем wire-типе `AcpRuntimeStatusSnapshot` сохранить nullable `Pool`, который рассчитывает `AcpProcessManager` у исполнения. [Конфигурация маршрута](../../../backend/src/main/java/ru/hgd/sdlc/adapters/internal/worker/WorkerObservabilityController.java) · [Сервис наблюдаемости](../../../backend/src/main/java/ru/hgd/sdlc/application/serverstate/service/WorkerLiveObservability.java)
- [ ] Проверка из `backend/`. Запустить `./gradlew :test --tests '*WorkerHttpClientProtocolTest' --tests '*WorkerGateConversationHttpTest' --tests '*WorkerDrainConfigurationTest' --tests '*ApiRoleHttpTest' --tests '*WorkerObservabilityPostgresTest'`. Нужен прежний результат checks для ACL, версии, JSON-ошибок и потоковых ответов. Записать, какие методы PostgreSQL-теста реально выполнились. [Внутренний HTTP](../../../backend/src/main/java/ru/hgd/sdlc/adapters/internal/worker) · [Тест наблюдаемости](../../../backend/src/test/java/ru/hgd/sdlc/runtime/WorkerObservabilityPostgresTest.java)

### 3. Разнести запросы Run и операции с workspace

**Сложность.** Высокая. **Зависимость.** Шаг 2.

Ключевые файлы `application/execution/service/RuntimeQueryService.java`, `RunCodeViewService.java`, `RunCodeEditService.java`, `RunUserFileService.java`, `adapters/rest/runtime/RuntimeRestMapper.java`, `adapters/internal/worker/WorkerRunWorkspaceClient.java`, `WorkerRunWorkspaceController.java`, `bootstrap/WorkerOwnerReadConfiguration.java` и действующие `RunOwnerWorkspaceReader`, `RunOwnerWorkspaceWriter`, `RunOwnerGateContext`. Разбить этот шаг на коммиты по группе маршрутов.

1. **Дерево, diff и файлы Run**

   - [ ] Использовать `RunCodeEditorEndpointTest`, `RunCodeViewServiceTest`, `WorkerOwnerReadRoutingTest` и `WorkerOwnerIoPostgresTest` как исходные проверки. Дополнить проверку одним сквозным чтением дерева через API и проверкой с тем же Run в standalone. Проверить владельца, gate-права, несуществующий репозиторий и текущую выдачу бинарных файлов. При недоступном воркере в split API проверить прежний статус ошибки и отсутствие локального чтения. Критический случай уже задан в `WorkerOwnerReadRoutingTest.apiWithNoRemoteWorkspaceReaderReturnsUnavailableWithoutReadingLocalFiles`.
   - [ ] Оставить в общем `RuntimeQueryService` авторизацию, чтение состояния и маршрутизацию через существующий порт. Сохранить `RunOwnerWorkspaceReader.readTree(UUID, String, String)` и текущий HTTP-запрос. В локальной перегрузке заменить вызов реализации узким локальным входом, если текущая зависимость блокирует перенос. Передавать `User` локальным Gate changes/diff и Assistant по их существующему входу. HTTP-клиент передаёт исходный `Authorization` и прежнее тело. В ветке без доступного API-читателя сохранить проверку доступа и ошибку недоступности без чтения файлов JVM API.

   ```java
   public RunCodeTreeResult findRunCodeTree(UUID runId, String path, User user, String authorization) {
       if (ownerWorkspaceReader == null) {
           return findRunCodeTree(runId, path, user);
       }
       authorizationService.requireRunView(runId, user);
       return ownerWorkspaceReader.readTree(runId, path, authorization);
   }
   ```

   - [ ] Подключить текущие `RunCodeViewService`, `NodeLogService` и локальные компоненты через выходной порт или узкий локальный вход там, где это нужно для независимого classpath. В публичной ветке вызов идёт после текущей проверки прав. Внутренний controller проверяет `WorkerRunAccess.findOwnedRun` и права `actor` до локальной операции. Сохранить перегрузки воркера и Assistant, включая in-process вызовы без HTTP-токена.
   - [ ] В API взять `WorkerRunWorkspaceClient` из текущей конфигурации как реализацию портов. В standalone и worker использовать локальные реализации. Убирать `null`-ветку или `requireLocalWorkspaceRead` для операции только после проверки всех вызывающих сторон. Self-invocation не должен терять действующую транзакционную границу. Для локального пути оставить `@Transactional(readOnly = true)` там, где он есть сегодня. Сетевой поток и ожидание HTTP-ответа держать за пределами транзакций принятия команд.
   - [ ] После дерева перенести changes, diff, file и file-raw. Сохранить авторизацию до передачи запроса, список и порядок alias, ограничение пути, nullable-поля, `Content-Type` и байты ответа. Для `save-file` сохранить текущую проверку назначенного пользователя, ожидаемый хеш, workflow lock и writer permit на всё время записи. Использовать `RunOwnerWorkspaceWriter` и покрытие `workerFileEditHoldsAWriterPermitUntilTheLocalWriteExits`.

2. **Логи, артефакты и данные Gate**

   - [ ] Перенести `readNodeLog`, `readArtifact`, `readGateChanges`, `readGateDiff`, `readPrStates` и gate context. Оставить в общем use case проверки доступа к Run/gate, включая `requireGateRespond`, и принадлежность артефакта или попытки. Воркер выполняет локальную операцию после проверки владельца и поколения. Сохранить семантику `offset` и `source`, ограничения размера чанка и текущие HTTP-заголовки каждого ответа. Сохранить DB-чтения `findRunWorkerId` и `findExecutionSettingsRevision`. В Run detail поле `worker_id` берётся из очереди владельцев. Остальные ответы сохраняют значения и nullable JSON из контрактных снимков. [Запросы Run](../../../backend/src/main/java/ru/hgd/sdlc/application/execution/service/RuntimeQueryService.java) · [Публичный ответ Run](../../../backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RuntimeController.java)
   - [ ] Перенести `RunPrStateService` у владельца целиком после устранения конкретной ссылки из общего запроса на его реализацию. Сохранить опрос и проверку `livePrStatesUseAssignedWorkerAndRecheckAccessBeforeLocalScmFetch`. Из `FailureSnapshotService` выделить DB-чтения `findLatest/findByRequest`, доступные при недоступном владельце, только если иначе общий запрос тянет workspace. В API списочное чтение сохраняет прежний `null` для непроверенной доступности snapshot без исходящего запроса. Для детального ответа сохранить текущую условную live-проверку. Оставить DB-операции `AiClarificationGateService` в общем слое. Владелец продолжает процесс через `OwnedAcpClarification`.
   - [ ] Сохранить поведение при устаревшем владельце. `WorkerOwnerRouteRecoveryHttpTest` проверяет, что stale, timeout и ответ неверного listener обновляют маршрут для следующих запросов и не повторяют POST в рамках исходного запроса. Сохранить обычный `404` ресурса, квитанции и сверку неизвестного результата. Отдельно прогнать запрос после замены `incarnation_id` и после отзыва доступа.

3. **Ввод пользователя и маппинг**

   - [ ] `RuntimeRestMapper` и `RunLaunchParamsService` используют статический парсинг manifest из `RunUserFileService`. Вынести `parseUserFileEntries` и `parseManifestEntries` с текущим JSON-разбором в общий `RunUserFileManifest`. В тесте покрыть пустой manifest, исторический формат полей и порядок отображения. Те же помощники вызывает `RunWorkspaceBootstrap`. Данные и формат manifest сохраняются.
   - [ ] Разделить в этом сервисе подготовку/валидацию входов и запись в workspace. `prepareUserFiles` и `prepareRunInputs` возвращают данные без локального файлового адаптера. Хранить неизменяемые `PreparedUserFile` и нужные типы рядом с подготовкой, доступной обеим ролям. `materializeUserFiles`, `materializeRunInputs` и чтение файла для prompt вызывают рабочий filesystem только из `:worker`. Сохранить разницу между обычной и атомарной записью, права и текущие лимиты. Библиотеки обработки вложений подключить к модулям, реально выполняющим обработку.
   - [ ] Проверить `RunUserFileServiceTest`, `RunCodePathVisibilityTest`, `RunCodeEditorEndpointTest`, `RunCodeViewServiceTest` и `RunCodeEditServiceTest`. PostgreSQL-часть — `WorkerOwnerIoPostgresTest` и `WorkerSplitOwnerHttpPostgresTest` на поддерживаемой платформе. Критерий шага — Java-цепочка публичных запросов Run требует порт workspace, а реализации чтения/записи и фактические файловые зависимости находятся за этим портом. [Запросы Run](../../../backend/src/main/java/ru/hgd/sdlc/application/execution/service/RuntimeQueryService.java) · [Внутренний обработчик workspace](../../../backend/src/main/java/ru/hgd/sdlc/adapters/internal/worker/WorkerRunWorkspaceController.java)

### 4. Разорвать связи в командах и соседних сценариях

**Сложность.** Высокая. **Зависимость.** Шаг 3 для локальных операций. Таблица служит инвентарём известных мест, где смешаны запуск, приём команды и обращения к владельцу. Для каждой группы сначала попытаться перенести её с текущими портами. Менять только связку, которая объективно мешает компиляции или запуску роли. Фиксировать результат существующим тестом до изменения и повторять его после. Ранняя компиляция нового модуля предшествует переносу следующей группы.

| Сценарий и исходные классы | Что сделать | Что проверить |
| --- | --- | --- |
| **Создание, wake и Stop.** `adapters/rest/runtime/RunCreationFacade`, `RuntimeCommandService`, `RunLifecycleService`, `OwnedRunAdmission`, `OwnedRunStopService`, `RunWorkerWakeRouter`, `LocalRunWorkerAdapter` | Оставить авторизацию, выбор владельца, durable принятие команды, запись квитанции и tx-сервисы в общем use case. В `OwnedRunStopService` отделить `requestStop` и его wake после commit от `finishStop` и `OwnedGateInputApplier`. `RunLifecycleService` и локальные продолжения подключать через узкий порт. `RunWorkerAdapter` остаётся портом пробуждения. `WorkerWakeHttpClient` в API, локальная доставка и dispatcher в воркере. | `OwnedRunCreationPostgresTest`, `OwnedRunStopPostgresTest`, `WorkerWakeRoutingTest`. Нет записи при отсутствии кандидата, при rollback нет wake, потеря wake восполняется poll. Stop и retry сохраняют прежние HTTP-ответ, переходы и fencing. |
| **Gate и rework.** `OwnedGateAdmission`, `RevisitWorkspaceService`, `ExecutionGateReviewUseCase`, `WorkerGateConversationClient/Controller`, `RunOwnerTakeover` | Выделить из `RevisitWorkspaceService.freezeRevisitEvidence` чтение checkpoint/audit и расчёт пути, нужные `OwnedGateAdmission`. Восстановление Git и запись файлов оставлять в локальном обработчике. Для takeover, gate context и gate conversation использовать прежние порт/команду и адресного владельца. | `WorkerGateConversationHttpTest`, `WorkerOwnerIoPostgresTest` и тесты ревью/роль-скоупа. Gate принято при прежних разрешениях, повторная команда сохраняет квитанцию, действие старого поколения отклоняется. |
| **Assistant.** `adapters/rest/assistant/AssistantController`, `AssistantTurnExecution`, `AssistantAcpAdapter`, `AssistantAcpSessionStore`, `RunContextFetcher`, `WorkerAssistantConversationClient/Controller` | Публичный контроллер вызывает turn/stream через действующий HTTP-клиент в API. Чтение существующего снимка доступно прикладному query. Сессии ACP, локальный контекст Run, файлы и отмена потока принадлежат владельцу. Standalone вызывает локальный исполнитель напрямую. Локальная ветка предыдущего режима остаётся для исторических fixtures. | `AssistantControllerTest`, `AssistantStreamHandlerTest`, `AssistantConversationOwnershipTest`, `ApiRoleHttpTest`. Проверить прерывание клиента, границы NDJSON, права на беседу, совместимость fixture-ветки, модель из снимка и недоступность владельца. |
| **Benchmark.** `BenchmarkRunController`, `BenchmarkReportController`, `BenchmarkDispatcher`, `BenchmarkJudgeService`, `BenchmarkJudgeResources`, `BenchmarkSourceReader`, `BenchmarkJudgeLogReader` | Отделить приём отмены и повтора, читающие DB и меняющие durable состояние, от операций планирования и исполнения. Развести `BenchmarkJudgeResources.validate` и материализацию файлов. API использует текущие клиенты source/log, исполнитель и локальный fallback входят в worker/standalone. Сохранить тип результата, который передаётся по HTTP; вынести его из вложенного типа сервиса, если ссылка на реализацию мешает границе. | `WorkerBenchmarkPostgresTest`, `WorkerBenchmarkReportPostgresTest`, `BenchmarkJudgeLogServiceTest`, `WorkerBenchmarkSourceControllerTest`. Владелец и версия эталона, judge retry/cancel, лог с offset, статус при stale и выдача отчёта. |
| **External Gate и публикация.** `ExternalGateCallbackService`, `ExternalGateResolutionService`, `OwnedExternalGateWork`, `RunPublishService`, `PublicationPrPollService`, `WorkerCatalogPublicationClient/Controller` | Общая часть принимает callback, хранит исходную квитанцию/журнал и пробуждает владельца после commit. Старую локальную обработку callback подключить через порт в поддерживаемом режиме, терминальное исполнение воркера и опрос внешнего ресурса разместить по фактическому владельцу. Для Git/PR и публикации каталога сохранить текущий адресный HTTP или локальную доставку. | `ExternalGateCallbackServiceTest`, `OwnedExternalGateCallbackPostgresTest`, `ExternalGateJournalPostgresTest`, `WorkerCatalogOwnershipPostgresTest`. Сверить идемпотентность, путь повторной доставки, статус неизвестного исхода, ACL и применение зарегистрированной командой. |
| **Каталог, настройки, расписание и наблюдаемость.** `WorkerModelCatalogConfiguration`, `WorkerModelDiscovery`, `WorkerSettingsPolling`, `WorkerSettingsApplier`, `RunScheduleDispatchJob`, `WorkerLiveObservability`, `ServerMetricSamplerJob`, `WorkerCatalogRepairClient/Controller` | Публичные сервисы используют текущие настройки, записанные команды и существующий снимок как источник. Discovery, ремонт, изменение локального состояния и запуск задачи оставить у назначенного воркера. Развести маршрутизацию логов и чтение локального состояния. Сохранить условие регистрации совместимого HTTP наблюдаемости из шага 2, а календарь подключать по действующим правилам schema v2 и лидера. | `WorkerSettingsPostgresTest`, `WorkerModelCatalogPostgresTest`, `RunScheduleLeadershipPostgresTest`, `WorkerObservabilityPostgresTest`, `WorkerCatalogOwnershipPostgresTest`. Нужны worker scope, свежесть snapshot, корректная реакция на изменение настройки и ровно один фактически работающий лидер. |
| **Управление воркером.** `WorkerDrainController`, `WorkerOperatorDrainUseCase`, `WorkerOperatorDrain`, `WorkerDrainConfiguration`, `WorkerRuntimeLifecycle`, `WorkerShutdownWork`, `OwnedRunStopService` | Публичные `drain` и `shutdown` принадлежат `:api`, приём и fencing команды по ID и поколению и DB-операции живут за общими портами. `drain` исключает новые назначения, сохраняя закреплённую работу. `shutdown` записывает запрос и отдаёт `202`. Воркера, его poll, `preStop` и фактическую остановку Run/Benchmark и процессов держать в `:worker`. Публичный worker directory читает из БД настройки, ёмкость, поколение и `shutdown_state` с действующим разграничением прав. | Сохранить `204` у drain и `202` у shutdown, отказ stale generation, повтор принятой команды, переходы readiness и обработку уже принятого shutdown после замены. Источники `WorkerObservabilityPostgresTest`, `WorkerRuntimeH2PersistenceTest`, `WorkerRuntimeFenceLifecycleTest`, `OwnedRunStopPostgresTest`, `WorkerBenchmarkPostgresTest`, `WorkerSplitOwnerHttpPostgresTest`, `WorkerDrainConfigurationTest`. |

- [ ] Для сценария создания выделить из `RunLifecycleService.prepareRun` только общий вход подготовки, если завязка на исполнение мешает переносу. `OwnedRunWorkspacePreparation` материализует checkout и сохранённые входы у владельца. При переносе `RunScheduleService.finalizeOwnedSchedule` сохранить lock order для проекта, строки лидерства, кандидата, текущего лидера и расписания. Запуск Benchmark проверяет архив проекта перед source I/O и повторяет проверку под блокировкой проекта. Сохранить HTTP `400` при новом запуске в архивном проекте, код `PROJECT_ARCHIVED` у отменённых кейсов и блокировку текущего READY-поколения при retry. Уже закреплённые автоматические Gate сохраняют owner-путь в `DRAINING` через общее `OwnedGateAdmission`. [Команды Benchmark](../../../backend/src/main/java/ru/hgd/sdlc/application/benchmark/BenchmarkRunService.java) · [Диспетчер Benchmark](../../../backend/src/main/java/ru/hgd/sdlc/application/benchmark/OwnedBenchmarkDispatcher.java)
- [ ] Для owner-действий использовать `RunOwnerDebugContinuation` и `RunOwnerFailureSnapshot` наряду с `RunOwnerLifecycle` и `RunOwnerTakeover`. Сохранить восстановление результата по run version/status, идентификатору takeover, прогрессу debug или квитанции snapshot. Проверки — `TakeoverLostReplyTest`, `WorkerOwnerRetryRoutingTest`, `WorkerOwnerDebugContinuationRoutingTest` и `WorkerOwnerFailureSnapshotRoutingTest`.
- [ ] В каталоге сохранить текущие источники Flow YAML, включая локальное чтение source-only mirror для исторических сценариев. Сохранить preflight, product eligibility, scheduling и проверку подключения provider в API через `ExternalAdapterConfigService.testConnection`. Для выбора моделей Assistant переиспользовать `RunModelResolutionService.loadModels`. Изменение назначения каталога и запись durable `catalog_prepare` используют общую блокировку `SystemSettingStore.lockExecutionRevision`. Общий DB guard сохраняет ошибку `409 catalog_pr_pending`. Team publication остаётся DB-only. Git и reconciliation выполняются в существующем контексте владельца. [DB-защита настроек](../../../backend/src/main/java/ru/hgd/sdlc/application/settings/CatalogDestinationChangeGuard.java) · [Транзакции публикации](../../../backend/src/main/java/ru/hgd/sdlc/application/publication/PublicationTxService.java)
- [ ] При переносе Benchmark разделять только нужную зависимость в `BenchmarkCaseOwnership`. Проверки принадлежности, выбор owner и порядок блокировок остаются общими. Локальные Git и workspace уходят за действующий `BenchmarkSourceReader`. `BenchmarkJudgeService.retry` уже выполняет отдельную SQL-транзакцию, поэтому при выделении сохранить её существующее поведение.
- [ ] После каждого коммита запустить именованные тесты затронутой строки, например `./gradlew :test --tests '*OwnedRunStopPostgresTest' --tests '*WorkerWakeRoutingTest'`. Для пользовательских сценариев сверять HTTP-статус, тело и границы потока. Для операций принятия сверять запись, отзыв доступа, повтор после commit и повтор после неизвестного результата.
- [ ] Сохранить тестовые режимы `legacy` и `foundation` в корневых исторических тестах. Кроме Assistant проверить восстановление fixture-веток подготовки source для Benchmark, judge log, удаления evidence и Run purge. Для purge сохранить dry-run, критерии отбора и best-effort удаление после фиксации БД. В штатном v2 проверять имеющиеся owner-порты и очередь очистки. [Выбор источника Benchmark](../../../backend/src/main/java/ru/hgd/sdlc/application/benchmark/BenchmarkBasketService.java) · [Judge log](../../../backend/src/main/java/ru/hgd/sdlc/application/benchmark/BenchmarkJudgeLogService.java) · [Удаление Benchmark](../../../backend/src/main/java/ru/hgd/sdlc/application/benchmark/BenchmarkDeletionService.java) · [Очистка Run](../../../backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunCleanupService.java)
- [ ] Сохранить оба транзакционных входа Stop. `OwnedRunStopService.requestStop` отправляет wake после commit, а worker-вызов `requestOperatorStop` берёт блокировку поколения перед Run. `finishStop` и `WorkerShutdownWork` остаются с диспетчером, ACP и ожиданием выхода процесса. Сохранить ожидающий запрос при замене с тем же workspace, удержание локального управления до выхода процессов и закрытие только назначенных Benchmark cases. Разместить SQL `OwnedBenchmarkShutdownRepository` и общие типы причин остановки без зависимости `:core → :worker`. [Worker shutdown](../../../backend/src/main/java/ru/hgd/sdlc/bootstrap/WorkerShutdownWork.java) · [Общий порт управления](../../../backend/src/main/java/ru/hgd/sdlc/application/execution/port/in/WorkerOperatorDrainUseCase.java) · [Причины остановки](../../../backend/src/main/java/ru/hgd/sdlc/domain/execution/RunStopReason.java)
- [ ] Удержать связь `WorkerOwnerReadConfiguration` с обновлением маршрутов после перемещения `OwnedRunDispatcher`. Сейчас общий `WorkerRuntimeSchedule` принимает этот конкретный тип в рабочих методах, а в API регистрирует refresh и даёт расчёт свежести. Оставить refresh/интервалы в общей части или передать рабочие callbacks вместо типа диспетчера. Проверить те же задержки и обработку открытого/закрытого маршрута. [Refresh маршрутов](../../../backend/src/main/java/ru/hgd/sdlc/bootstrap/WorkerOwnerReadConfiguration.java) · [Расписание и poll](../../../backend/src/main/java/ru/hgd/sdlc/application/execution/service/WorkerRuntimeSchedule.java)
- [ ] Свести оставшиеся связи в список конкретных методов. Каждый оставшийся импорт реализации исполнения из `:api` или `:core` либо заменяется портом в этом сценарии, либо служит блокером перемещения класса. Сдвиг состава обязан пройти `RuntimeArchitectureTest` целиком: границы command/query и запрет циклов между execution и assistant должны остаться в силе. [Текущие правила архитектуры](../../../backend/src/test/java/ru/hgd/sdlc/runtime/RuntimeArchitectureTest.java)


### 5. Перенести Spring-регистрацию вместе с группами классов

**Сложность.** Средняя или высокая по результатам первых групп. **Зависимость.** Выполняется вместе с шагами 2–4 и 6. Первое переключение проверить на уже перенесённой группе, сохранив остальной запуск.

- [ ] Сохранить `HgdSdlcApplication` точкой входа корневого JAR и `bootRun`. Переместить `ApplicationRole` в `:core` с текущим пакетом и парсером. Корень сохраняет `trim`, дефолт `standalone` и отказ на неизвестной роли. Интеграционные тесты корня по-прежнему могут выбирать `api` и `worker` через `SpringApplicationBuilder`.
- [ ] Добавить `ApiApplication` и `WorkerApplication` в пакете `ru.hgd.sdlc.bootstrap` своих модулей. Использовать `@Configuration(proxyBeanMethods = false)`, `@EnableAutoConfiguration` и явный `@Import`. API импортирует `CoreModuleConfiguration` и `ApiModuleConfiguration`. Worker импортирует `CoreModuleConfiguration` и `WorkerModuleConfiguration`. Прежний dispatch режима миграции вызвать из обоих новых `main` до запуска Spring runtime. Для обычного старта установить собственную роль как default property `hgsdlc.application.role` через `SpringApplicationBuilder.properties`. В initializer до загрузки бинов проверить эффективную роль через `ApplicationRole.read` и завершить старт с ошибкой при несовпадении роли и JAR. Сохранить действующий Docker `HGSDLC_APPLICATION_ROLE` для каждой роли.
- [ ] Для каждой переносимой группы выделять либо переиспользовать конфигурацию, которую используют корневая сборка и соответствующая ролевая точка входа. Общие data/MVC/security-компоненты подключать через `CoreModuleConfiguration`. Сохранить `@EntityScan("ru.hgd.sdlc.domain")`, `@EnableJpaRepositories("ru.hgd.sdlc.adapters.persistence")`, имя каждого `@Qualifier`, действующие `@Primary`, `applicationTaskExecutor` и `RuntimeExecutorConfig`.
- [ ] Оставить существующий scan и `ApplicationRoleComponentFilter` в корне для групп, где их поведение подходит. В том же коммите исключить новые точки входа и явно импортируемые группы из прежней регистрации. Контрольный тест должен подтвердить отсутствие двойных mappings, job и бинов. Ролевые точки входа используют явные импорты. При переходе корня на одни импорты использовать `@SpringBootConfiguration` и `@EnableAutoConfiguration` либо явный узкий scan. Простое удаление явного `@ComponentScan` оставляет неявное сканирование `bootstrap` из `@SpringBootApplication` и может зарегистрировать конфигурации обеих ролей.
- [ ] Перемещать локальные фабрики из `PluginAdaptersConfig` по фактическим зависимостям. В их числе `DefaultWorkspaceAdapter`, `DefaultProcessExecutionAdapter`, исполнители нод и ACP-стратегии. Публичный HTTP, приём команд и refresh маршрутов связывать с API. Исполнение, внутренний HTTP и локальные wake/drain регистрировать по действующим условиям воркера. Совместимый маршрут наблюдаемости сохраняет условия шага 2.
- [ ] В standalone подключать публичные use case к локальным портам, сохранить `StaticFrontendController`, E2E-заглушку и восстановление workspace по текущему маркеру. Привязки предыдущих версий сохранять через `WorkerExecutionMode` в исторических fixtures. В API проверять исходящие клиенты, отсутствие lease workspace, регистрации воркера, запуска процесса и рабочего scheduling. Тест worker-маршрутов проверяет состав контроллеров. В `WorkerGateConversationHttpTest` ответ на `/` может отдавать Boot через статические ресурсы.
- [ ] Для каталога использовать `CodingAgentModelCatalogPort`. В штатном v2 только `hgsdlc.worker.model-catalog.enabled=true` включает общий DB-снимок в соответствующем deployment. Discovery подключается у исполнения. При выключенной настройке API сохраняет запуск и `CODING_AGENT_MODEL_CATALOG_UNAVAILABLE` на попытку чтения. Эта ветка требует текущей политики ошибки и доступна без процесса ACP. Локальный путь standalone и исторические fixtures сохраняют действующие условия. [Конфигурация каталога](../../../backend/src/main/java/ru/hgd/sdlc/bootstrap/WorkerModelCatalogConfiguration.java) · [Режим недоступности каталога](../../../backend/src/main/java/ru/hgd/sdlc/adapters/plugin/agent/acp/AcpCodingAgentModelCatalogAdapter.java)
- [ ] Перенести `WorkerSchemaMigration`, атомарный обработчик PostgreSQL и маркеры вместе с общей схемой. `WorkerSchemaRuntimeConfiguration` в `:core` использует `runtimeLiquibase` до JPA и процесса воркера. Все точки входа делегируют команды обслуживания общему DB-only режиму. Сохранить штатную автоматическую миграцию через runtime changelog, запрет `drop-first` и проверку маркеров даже при `SPRING_LIQUIBASE_ENABLED=false`. Для метрик использовать текущую роль-зависимую запись через поставщиков локального поколения и блокировки лидера. API сохраняет DB-чтения без writer. [Конфигурация схемы](../../../backend/src/main/java/ru/hgd/sdlc/bootstrap/WorkerSchemaRuntimeConfiguration.java) · [Обычная миграция](../../../backend/src/main/java/ru/hgd/sdlc/bootstrap/WorkerSchemaMigration.java)
- [ ] Удержать `workerWriterFence` в readiness по текущему имени и порядок `db init → process resources/lease → recovery → READY`. Если индикатор общий, он получает состояние через поставщика воркера. Сохранить доступность API и standalone API, понижение readiness у останавливаемого split worker и закрытие после выхода писателей. Проверить перенос `@Scheduled`, `@PostConstruct`, `ApplicationRunner`, `SmartLifecycle` и регистрации программных таймеров. API сохраняет только свой refresh маршрутов. `RunWorkspaceCleanupJob` регистрирует расписание в `@PostConstruct`, а текущая обработка operator shutdown получает свой tick у воркера. [Readiness](../../../backend/src/main/java/ru/hgd/sdlc/bootstrap/WorkerWriterFenceHealthIndicator.java) · [Регистрация таймеров воркера](../../../backend/src/main/java/ru/hgd/sdlc/bootstrap/WorkerRuntimeConfiguration.java)

| Группа | Проверка условия при переносе |
| --- | --- |
| Public REST, initial admin, seeds | API и standalone. Дополнительные ограничения из профилей и флагов initial admin сохраняются. Worker использует общую аутентификацию для внутренних маршрутов. |
| Standalone v2 | Локальный диспетчер, регистрация, wake и рабочий workspace. Сохранить дефолты и приоритет явного ID и workspace. Исторический unmanaged startup проверять с тестовым маркером. |
| Worker runtime | В v2 роли worker и standalone создают lifecycle, heartbeat, poll, процессы и восстановление по действующим условиям. Рабочие роли ждут схему и штатный доступ к workspace. |
| `RunScheduleDispatchJob` | В v2 активен у worker и standalone с текущим правилом лидера. У API остаются публичные операции расписаний. Историческое расписание проверяется в его тестовой фикстуре. |
| Owned admission, Stop, drain и shutdown | В v2 сохраняются общие транзакционные входы и проверка прав. В worker работают локальное завершение и обработка принятого shutdown. Loopback control для preStop остаётся в worker-role с включённым `local-control-enabled`. |
| Model catalog | С включённым model-catalog обе стороны используют общий снимок при соответствующем профиле. Discovery запускается в роли исполнения. Выключенная ветка проверяется отдельно. |
| Допуски схемы | Обычный v2 startup мигрирует общую БД и проверяет три маркера. При отключённом Liquibase штатный старт требует подготовленную v2 БД. Исторический guard проверяется на test fixtures. |

- [ ] Запустить `./gradlew :test --tests '*RoleContextTest' --tests '*WorkerGateConversationHttpTest' --tests '*ApiRoleHttpTest' --tests '*WorkerSchemaBootstrapTest' --tests '*StaticFrontendSecurityTest'`. Для групп, уже перемещённых в подпроекты, запускать их тесты задачей модуля-владельца. Сохранить unknown-role тест, явные тестовые Boot entrypoint и конфигурацию тестовых бинов. Сопоставить результаты с ведомостью шага 0. [Текущий старт](../../../backend/src/main/java/ru/hgd/sdlc/bootstrap/HgdSdlcApplication.java) · [Ролевой фильтр](../../../backend/src/main/java/ru/hgd/sdlc/bootstrap/ApplicationRoleComponentFilter.java) · [Допуск схемы](../../../backend/src/main/java/ru/hgd/sdlc/bootstrap/WorkerSchemaRuntimeConfiguration.java)

### 6. Переместить код и ресурсы в подпроекты

**Сложность.** Высокая. **Зависимость.** Первый перенос из шага 1. Выполнять по одной проверяемой группе вместе со связанными пунктами шагов 2–5 и 7.

- [ ] Сначала переместить в `backend/core/src/main/java/ru/hgd/sdlc/` пакет `domain` и замкнутые группы общих портов, DTO, доменных сервисов и persistence. Проверочный порядок — `:core:compileJava`, затем `:compileJava` и соответствующее интеграционное покрытие. Учитывать, что `NodeExecutorPort` сегодня принимает конкретный `RunStepService`. Этот контракт принадлежит исполнению, пока сигнатура не сужена до нейтрального типа.
- [ ] Проверить вложенные типы и чистые операции, через которые тянется класс исполнения. В общем слое нужны типы checkpoint/revisit из `RevisitWorkspaceService`, сериализуемая часть `DebugContinuationService.FrozenPayload` и DB-часть расчёта публикации из `PublicationPipeline`. Вынести их вместе с использующими persistence-моделями, сохранив существующие JSON-поля, nullability и чтение старых записей. `RunWorkspacePaths` разделить по методам: расчёт имени/пути можно использовать в общей координации, вызовы создания директорий относятся к локальному filesystem. При отделении `RunStepService.NodeFailureException` сохранить `auditEventType`. Общие правила base64/проверки вложения из `GateSubmissionValidator` выделить от проверок файловой системы.
- [ ] Переместить весь `backend/src/main/resources/db/changelog/` в `backend/core/src/main/resources/db/changelog/` одним изменением. Сохранить содержимое, имена, logical paths и порядок includes. Runtime changelog использует master, общий structure с PostgreSQL и H2, затем changeset `143` с сохранением истории. `144-worker-operator-shutdown.sql` входит в structure и исторический тестовый wrapper. Сохранить атомарную запись квитанции и проверить сам changeset `144` отдельно от трёх исходных маркеров v2. Во всех Boot JAR обычный запуск и команды обслуживания используют changelog из вложенного `core` по прежнему classpath-пути. Источник общих `application*.yml` и build info остаётся в корне. Шаг 8 добавляет эти ресурсы в ролевые Boot JAR по одному экземпляру. [Ресурсы runtime](../../../backend/src/main/resources/db/changelog/db.changelog-worker-execution-v2-runtime.yaml) · [Общий structure](../../../backend/src/main/resources/db/changelog/db.changelog-worker-execution-v2-structure.yaml)
- [ ] Перед переносом группы сверить обращения к `classpath:`, `classpath*:` и `ClassPathResource` в её коде. Перенести ресурсы в `src/main/resources` модуля, которому они нужны, с прежним classpath-путём. Сверить JSON schemas для `FlowYamlParser`, шаблоны для `AgentPromptBuilder` и ресурсы, которые перечисляет `PageSkillResolver`. Общие ресурсы сценариев положить в `:core`, локальные шаблоны исполнения — в `:worker`. Проверить единственный экземпляр каждого ресурса и чтение в каждом потребителе. Настройки запуска, release notes и build info упаковываются по шагу 8.
- [ ] В `backend/api/src/main/java/ru/hgd/sdlc/` перенести публичный REST, мапперы, API-специфичные use case и их исходящие HTTP-клиенты. В `backend/worker/src/main/java/ru/hgd/sdlc/` перенести worker runtime, локальные адаптеры, внутренние обработчики и программные таймеры. Если классы одного пакета физически расходятся, проверить package-private доступы, а при регистрации Spring исключить двойное сканирование и попадание компонентов другой роли. Исключения для общего HTTP указаны в шаге 2.
- [ ] Освободить `core` от скрытых зависимостей на API и worker. Проверить `GlobalExceptionHandler` → политику ошибки Assistant, `CatalogRepairUseCase` → `CatalogService.RepairResult`, `CatalogOwnerHttp` → `CatalogMirrorAccess.readyOwner` и `PublicationTxService` → типы и правила `PublicationPipeline` для назначения, team scope, `CREATE_PR` и возможного начатого remote mutation. Выносить только общий DTO, правило или lookup. Lease, вывод локальной команды, Git и poll остаются у исполнения. Сохранить DB-only guard каталога в текущих режимах и JPA/persistence-направление зависимостей.
- [ ] Распределить внешние библиотеки по фактическим импортам и настройкам. JNA и библиотеки процесса оставить там, где используются конкретные адаптеры. Spring Data/JPA и Liquibase нужны общему persistence и корневому запуску. Библиотеки для обработки вложений могут требоваться обеим ролям. В каждом новом JavaCompile сохранить `-parameters` и UTF-8, которые сейчас добавляет Boot plugin, чтобы имя аргумента существующих `@PathVariable` и `@RequestParam` продолжало разрешаться. Сохранить основные и тестовые annotation processors.
- [ ] Переносить тесты вместе с владельцами, если они тестируют один проект и не требуют входа через `HgdSdlcApplication`. Корень держит `ArchitectureTest`, `RuntimeArchitectureTest`, root и multi-role, миграционные и Linux native suites. `worker-execution-test-fixtures` и исторические схемы оставить в тестовых ресурсах. Для путей проверить `RunStatusClassificationTest`, `AssistantStreamHandlerTest`, `FlowGroupValidatorTest`, `Phase0WorkspaceMigrationScriptTest`, `RuntimeSnapshotAssertions`, `RuntimeBaselineSnapshotTest` и `e2e/ui-tests/benchmark-wizard.spec.ts`. При сравнении JSON брать действующий контрактный эталон. `TestProfilePasswordEncoderConfig` подключить явно в требующих его тестах.
- [ ] Если переместились Java-файл или ресурс, которые читает `e2e/ui-tests/benchmark-wizard.spec.ts`, из `e2e/` выполнить `npx playwright test --config playwright.ui.config.js --list ui-tests/benchmark-wizard.spec.ts`. Команда загружает тест и его fixtures при сборе списка. Основной E2E-конфиг на этот путь не заходит.
- [ ] После каждого переноса запускать `./gradlew :verifyBackendModuleGraph :core:compileJava :api:compileJava :worker:compileJava :compileJava` и тесты затронутой группы. Перенесённые тесты запускать через `:api:test`, `:worker:test` или `:core:test`, а оставшиеся через `:test`. Корневой прогон с несколькими фильтрами может пройти, если только один из них нашёл тест. Сверить XML для каждого именованного класса. Критерий готовности — `:api:compileJava --dry-run` не запрашивает задачи `:worker`, а `:worker:compileJava --dry-run` не запрашивает задачи `:api`.


### 7. Доказать самостоятельный запуск модулей

**Сложность.** Средняя. **Зависимость.** Реальная конфигурация соответствующей роли из шагов 5–6. Добавлять проверку в том же коммите, когда группа начинает собираться в модуле.

Создать `ApiModuleContextTest.java` и `ApiV2ModuleContextPostgresTest.java` в `backend/api/src/test/java/ru/hgd/sdlc/bootstrap/api/`. Для воркера создать `WorkerModuleContextTest.java` и `WorkerV2ModuleContextPostgresTest.java` в `backend/worker/src/test/java/ru/hgd/sdlc/bootstrap/worker/`. Корневые `ApiRoleContextTest`, `WorkerRoleContextTest`, `ApplicationRoleContextTest` и `ApiRoleHttpTest` продолжают проверять выбор роли в совмещённой сборке.

- [ ] В модульных тестах указать `@SpringBootTest(classes = ApiApplication.class, useMainMethod = SpringBootTest.UseMainMethod.ALWAYS)` или те же параметры для `WorkerApplication`. Тесты запускают производственный `main` соответствующего JAR на classpath своего подпроекта. Передавать из тестовых ресурсов обязательные настройки datasource/JPA/Liquibase, auth, шифрования, MVC/readiness и `app.version` для `AppVersionService`. Проверить старт с Docker-значением роли и отказ при попытке выбрать другую роль. Подключить release notes и build-info, если их требует состав теста.
- [ ] Быструю H2-проверку API запускать с обычным v2 runtime changelog, как в `ApiRoleContextTest` и `WorkerSchemaBootstrapTest`. Проверить метрики, worker directory с актуальными полями, отсутствие новой регистрации и записи метрик. Для выключенного каталога сохранить ошибку недоступности. Если общий тестовый профиль добавляет `worker-execution-test-fixtures` и выбирает legacy, сценарий v2 явно задаёт `hgsdlc.test.worker-fixture=v2`. Исторические тесты сохраняют свои настройки `legacy` или `foundation`. [Ролевой H2-контекст](../../../backend/src/test/java/ru/hgd/sdlc/bootstrap/ApiRoleContextTest.java) · [Варианты схемы](../../../backend/src/test/java/ru/hgd/sdlc/bootstrap/WorkerSchemaBootstrapTest.java)
- [ ] В `ApiV2ModuleContextPostgresTest` использовать role API, профиль выпуска и обычный автоматический запуск схемы. С включённым `hgsdlc.worker.model-catalog.enabled=true` проверить чтение подготовленного снимка через настоящий общий порт. PostgreSQL нужен для проверки реального SQL каталога. Не подменять эту привязку тестовым каталогом. Дополнительно сверить `worker_id`, настройки и публичный API управления воркером по существующим контрактам. [Флаги API](../../../deploy/k8s/stand-api.yaml) · [SQL каталога](../../../backend/src/main/java/ru/hgd/sdlc/adapters/persistence/execution/WorkerModelCatalogStoreImpl.java) · [Наблюдаемость](../../../backend/src/test/java/ru/hgd/sdlc/runtime/WorkerObservabilityPostgresTest.java)
- [ ] Для API проверить доступный фактический публичный mapping, request с principal, базовый MVC async executor и реальный `WorkerRunWorkspaceClient`. При проверке связи использовать HTTP-заглушку на loopback на стороне назначения, а не подмену API-сервиса Spring. Отдельно проверить отсутствие worker-классов в classloader, чтобы тест не прошёл только за счёт выключенных бинов. Например, в `ApiModuleContextTest`.

```java
@Test
void apiClasspathContainsSharedModelAndOmitsWorkerImplementation() {
    var loader = ApiModuleConfiguration.class.getClassLoader();
    assertThat(loader.getResource("ru/hgd/sdlc/domain/execution/RunEntity.class")).isNotNull();
    assertThat(loader.getResource("ru/hgd/sdlc/bootstrap/worker/WorkerModuleConfiguration.class")).isNull();
    assertThat(loader.getResource("ru/hgd/sdlc/application/execution/service/RunStepService.class")).isNull();
    assertThat(loader.getResource("ru/hgd/sdlc/adapters/plugin/shared/DefaultWorkspaceAdapter.class")).isNull();
    assertThat(loader.getResource("ru/hgd/sdlc/adapters/plugin/shared/WorkerRunProcesses.class")).isNull();
}
```

- [ ] В быстром тесте worker проверить общий classpath, отсутствие `ru/hgd/sdlc/adapters/rest/runtime/RuntimeController.class` и публичного mapping, в том числе `/api/runtime/server-state/workers/shutdown`. Проверить внутренний endpoint с действующей аутентификацией. Исторический `WorkerRoleContextTest` сохраняет старый fixture-профиль. H2 v2 проверяет runtime SQL через `WorkerRuntimeH2PersistenceTest`.
- [ ] В `WorkerV2ModuleContextPostgresTest` запустить отдельный worker на одноразовой PostgreSQL с обычной миграцией и конфигурацией выпуска. Задать уникальные ID, workspace, volume ID и endpoint. Где недоступен Linux supervisor, использовать тестовую замену `WorkerProcessResources` на границе процессов по примеру `WorkerOwnerIoPostgresTest.startWorker`. Использовать реальные регистрацию, dispatcher, таймеры, HTTP и security. Проверить `READY`, owner poll и аутентифицированный v2-маршрут к назначенному ресурсу. Для Linux native и контейнерной приёмки использовать настоящий supervisor. [Фикстура старта](../../../backend/src/test/java/ru/hgd/sdlc/bootstrap/WorkerOwnerIoPostgresTest.java) · [Регистрация H2 и PostgreSQL](../../../backend/src/main/java/ru/hgd/sdlc/adapters/persistence/execution/WorkerRegistryRepositoryImpl.java)
- [ ] Корневые проверки оставляют исторические сценарии Assistant на их fixture-профилях. Для штатного v2 проверить валидный turn по owner-маршруту и standalone с локальным wake и workspace-чтением. Переиспользовать `WorkerSplitOwnerHttpPostgresTest`, `OwnedStandaloneRuntimePostgresTest`, `WorkerRuntimeCompositionTest` и `E2eProfileIntegrationTest`. Сверить один `READY` owner в standalone при запуске, явный и дефолтный ID, повторное открытие workspace, а также сохранение принятого shutdown при замене поколения.
- [ ] В `ArchitectureTest` и `RuntimeArchitectureTest` проверить репрезентативный класс из каждого проекта в импортированном `JavaClasses`. Например, `RunEntity`, `RuntimeController` и `WorkerModuleConfiguration`. Архитектурные проверки исполняются на корневом classpath и должны охватывать вложенные классы Java-библиотек и зависимые пакеты. Исключить test output и в основном импорте, и в отдельном импорте assistant/execution. Не исключать JAR при проверке production-классов.
- [ ] Проверить `./gradlew :verifyBackendModuleGraph :core:test :api:test :worker:test :test` из `backend/`. Тесты из `:api` и `:worker` выполняются каждый на своём classpath и подтверждают работоспособность ролевых точек входа. Корневые кросс-ролевые тесты подтверждают состав standalone. Зафиксировать результаты каждого проекта. [Исходный тест API](../../../backend/src/test/java/ru/hgd/sdlc/bootstrap/ApiRoleContextTest.java) · [Исходный тест worker](../../../backend/src/test/java/ru/hgd/sdlc/bootstrap/WorkerRoleContextTest.java)

### 8. Собрать отдельные Boot JAR и проверить состав Docker-образов

**Сложность.** Средняя. **Зависимость.** Шаги 6–7.

Файлы `backend/build.gradle.kts`, `backend/api/build.gradle.kts`, `backend/worker/build.gradle.kts`, `deploy/backend.Dockerfile` и новый `deploy/tests/verify-backend-jars.py`. `deploy/backend-entrypoint.sh` продолжает запускать `/app/app.jar`. Standalone JAR остаётся артефактом npm CLI и сервера дистрибуции.

#### Gradle и ресурсы

- [ ] Привязать корневой `bootJar` к `ru.hgd.sdlc.bootstrap.HgdSdlcApplication`. Сохранить имя и версию корневого артефакта, `Implementation-Title: human-guided-sdlc`, `Implementation-Version`, Boot launcher и `BOOT-INF/classes`. Отключить корневую задачу обычного `jar`, чтобы корневой `build/libs` содержал единственный исполняемый артефакт.
- [ ] В `:api` и `:worker` добавить Spring Boot plugin к `java-library` и сохранить обычные артефакты `api-<version>.jar` и `worker-<version>.jar` для корня. Задать явный `mainClass`, отдельное имя исполняемого JAR и прежнюю Gradle-версию. Скопировать общие ресурсы из корня только в ролевые Boot JAR. Обычные библиотеки оставляют только свои ресурсы. Ни корневой Java output, ни runtimeClasspath другого подпроекта не участвуют в ролевой упаковке. В `backend/api/build.gradle.kts` настроить следующий блок, а в `backend/worker/build.gradle.kts` использовать `hgsdlc-worker` и `ru.hgd.sdlc.bootstrap.WorkerApplication`.

```kotlin
// org.springframework.boot уже задан в корне с версией 3.3.0.
plugins {
    `java-library`
    id("org.springframework.boot")
}

tasks.named<Jar>("jar") {
    archiveClassifier.set("")
}

tasks.named<org.springframework.boot.gradle.tasks.bundling.BootJar>("bootJar") {
    archiveFileName.set("hgsdlc-api.jar")
    mainClass.set("ru.hgd.sdlc.bootstrap.ApiApplication")
    manifest.attributes(
        mapOf(
            "Implementation-Title" to "hgsdlc-api",
            "Implementation-Version" to project.version.toString(),
        ),
    )
    from(rootProject.layout.projectDirectory.dir("src/main/resources")) {
        include("application*.yml", "release-notes/app-release-notes.md")
        into("BOOT-INF/classes")
    }
    dependsOn(rootProject.tasks.named("generateBuildInfo"))
    from(rootProject.layout.buildDirectory.dir("generated/resources")) {
        include("build-info/application-build.properties")
        into("BOOT-INF/classes")
    }
}
```

- [ ] Сохранить `classpath:build-info/application-build.properties` и `classpath:release-notes/app-release-notes.md` для `AppVersionService`. Объявить эффективный SHA входом корневой задачи `generateBuildInfo`. Из checkout сохранить определение SHA через Git. В общей Docker builder-стадии принять `ARG HGSDLC_BUILD_COMMIT` и передать его каждой сборке как `-PbuildCommit`. В `backend-base` использовать тот же аргумент в OCI label `org.opencontainers.image.revision`. При обычном `bootRun` сохранить приоритет system property, окружения и дефолт `local,postgres`. [Релизная проверка](../../releases/release-checklist-2.4.0.md) · [Build info](../../../backend/build.gradle.kts)
- [ ] Из `backend/` отдельно выполнить `./gradlew :api:bootJar --dry-run` и `./gradlew :worker:bootJar --dry-run`. Каждая команда включает компиляцию своей роли и `:core`, а также `:generateBuildInfo`. В графе нет компиляции противоположной роли и `:compileJava` корня.

#### Docker targets

- [ ] Оставить существующий Gradle builder как общую стадию подготовки исходников. Наследники `api-builder`, `worker-builder` и `standalone-builder` запускают соответствующие задачи из таблицы артефактов. `api-builder` собирает `:api:bootJar` без компиляции `:worker`. В `standalone-builder` сохранить проверку единственного `human-guided-sdlc-*.jar` в корневом `build/libs` и скопировать его в `/out/standalone.jar`.
- [ ] Убрать общий `COPY` исполняемого JAR из `backend-base`. `api-runtime` наследует `backend-base` и копирует точно `/workspace/api/build/libs/hgsdlc-api.jar` из `api-builder` в `/app/app.jar`. Из существующих слоёв `agent-runtime` и native supervisor сделать общую стадию с инструментами воркера без JAR. `worker-runtime` и default `runtime` наследуют её независимо. `worker-runtime` получает `/workspace/worker/build/libs/hgsdlc-worker.jar` из `worker-builder`. Default `runtime` получает `/out/standalone.jar` из `standalone-builder` для действующих совмещённых установок. Сохранить Java entrypoint для API, `tini` и native supervisor для двух исполнительных образов, а также значения `HGSDLC_APPLICATION_ROLE=api`, `worker` и `standalone`. [Текущие Docker targets](../../../deploy/backend.Dockerfile) · [Совмещённый Compose](../../../deploy/compose.prod.yml)
- [ ] В общей стадии инструментов закрепить `QWEN_CLI_VERSION=0.20.1` из текущей команды сборки для Kubernetes и устанавливать `@qwen-code/qwen-code` на этапе сборки. Использовать эту версию в стандартном `worker-runtime` для Compose и Kubernetes. Сохранить проверку `qwen` и `QWEN_SETTINGS_PATH` в `deploy/backend-entrypoint.sh`. Подтвердить версию готового образа командой `docker run --rm --entrypoint qwen hgsdlc-worker:modules-local --version`. [Текущая версия в Kubernetes](../../../deploy/k8s/README.md#образы) · [Entrypoint](../../../deploy/backend-entrypoint.sh)

#### Конфигурация Compose и Kubernetes

- [ ] Добавить `deploy/compose.split.yaml` и шаблон `deploy/.env.split.example`. Переиспользовать конфигурацию PostgreSQL и healthcheck из `deploy/compose.prod.yml`. Описать `backend` с `scale: 2` и образом `hgsdlc-worker-v2/api-runtime:${HGSDLC_IMAGE_TAG}`, frontend с целью `runtime` из `deploy/frontend.Dockerfile` и два сервиса `worker-1` и `worker-2` с образом `hgsdlc-worker-v2/worker-runtime:${HGSDLC_IMAGE_TAG}`. Объявить сборку worker-образа у `worker-1` и использовать полученный тег в `worker-2`. Всем backend-контейнерам передать общую конфигурацию PostgreSQL и один постоянный `HGSDLC_SECRET_STORE_ENCRYPTION_KEY`. Опубликовать HTTP frontend на loopback. API и worker используют внутреннюю сеть Compose. [Действующий Compose](../../../deploy/compose.prod.yml) · [Сборка frontend](../../../deploy/frontend.Dockerfile)
- [ ] Подключить к frontend Compose `deploy/nginx-compose.conf` на основе `deploy/nginx.conf`. Для `/api/` использовать DNS Docker (`resolver 127.0.0.11 valid=5s`) и `proxy_pass http://$api_backend$request_uri` с переменной `$api_backend` равной `backend:8080`. Это позволяет разрешать изменившиеся адреса реплик и передавать исходный URI вместе с query string. Сохранить действующие forwarding headers и SPA fallback. В healthcheck сервиса `backend` проверять `/actuator/health/readiness` каждой реплики. [Настройка Nginx](../../../deploy/nginx.conf)
- [ ] Задать воркерам `HGSDLC_WORKER_ID` со значениями `worker-1` и `worker-2` и `HGSDLC_WORKER_ENDPOINT` со значениями `http://worker-1:8080` и `http://worker-2:8080`. Подготовить общий именованный том `/tmp/workspace` одноразовым `workspace-init` до старта воркеров. Создать `.hgsdlc-volume-id` только на пустом томе и при повторном запуске сверить ранее заданный UUID. Передавать его обоим воркерам через `HGSDLC_WORKER_WORKSPACE_VOLUME_ID`. Дать UID 10001 доступ на запись в workspace и задать каждому воркеру свой `QWEN_RUNTIME_DIR` под `.qwen-runtime/`. Смонтировать `settings.json` для чтения. PostgreSQL хранит данные на своём томе. Воркеры ждут успешной подготовки тома и readiness API. Для штатного завершения использовать `stop_grace_period: 180s` при бюджете drain 120 секунд. [Подготовка тома и настройки worker](../../../deploy/k8s-split/roles/worker.yaml)
- [ ] Проверить и описать сборку Compose командой `docker compose --env-file "$compose_env_file" -f deploy/compose.split.yaml build backend worker-1 frontend`. В env для сборки передавать `HGSDLC_BUILD_COMMIT` и `HGSDLC_IMAGE_TAG` со значением `git rev-parse HEAD`. На пустой БД добавить `-f deploy/compose.bootstrap.yml` и выполнить `up -d --scale backend=1 postgres backend frontend`. После первого входа выполнить `up -d` с одним `-f deploy/compose.split.yaml`. Он пересоздаёт API с обычной конфигурацией и поднимает две реплики и оба worker. На инициализированной БД использовать штатный запуск. [Первый администратор Compose](../../../deploy/compose.bootstrap.yml)
- [ ] В `deploy/k8s/stand-api.yaml` и `deploy/k8s/stand-worker.yaml` задать `spec.replicas: 2`. В `deploy/k8s-bootstrap/kustomization.yaml` явно задать один API и ноль воркеров. Применить штатный `deploy/k8s` после входа администратора. Использовать `Service/backend` для API, адреса StatefulSet через `hgsdlc-workers`, общий workspace PVC с текущим абсолютным путём и постоянные каталоги Qwen по имени Pod. При RWO оба воркера размещаются на одном узле. Собрать frontend с `docker build -f deploy/frontend.Dockerfile --target kubernetes -t "hgsdlc-worker-v2/frontend:$(git rev-parse HEAD)" .` и подставить в одноразовом Kustomize overlay теги frontend и проверенной пары образов API/worker. [Штатные манифесты](../../../deploy/k8s/kustomization.yaml) · [Bootstrap](../../../deploy/k8s-bootstrap/kustomization.yaml)

#### Состав исполняемых JAR

- [ ] Создать `deploy/tests/verify-backend-jars.py`. Сценарий принимает API JAR, worker JAR, standalone backend-only JAR и необязательный полный standalone JAR. Список классов проекта берётся из обычных библиотек в проверяемом standalone JAR. В ролевом JAR проверить `BOOT-INF/classes` и каждую библиотеку в `BOOT-INF/lib`. Сравнение по путям классов обнаруживает код противоположной роли и при переименованной библиотеке. Обязательные классы исполнения проверяются в библиотеке `:worker`, чтобы их перенос в `:core` также вызвал отказ.

```python
from io import BytesIO
from os import environ
from sys import argv
from zipfile import ZipFile

CLASSES = "BOOT-INF/classes/"
LIBRARIES = "BOOT-INF/lib/"
PACKAGE = "ru/hgd/sdlc/"
EXPECTED_COMMIT = environ.get("HGSDLC_EXPECTED_BUILD_COMMIT")
CHANGELOGS = {
    "db.changelog-master.yaml",
    "db.changelog-worker-execution-v2-runtime.yaml",
    "db.changelog-worker-execution-v2-structure.yaml",
    "db.changelog-worker-execution-v2-cutover.yaml",
    "db.changelog-worker-execution-v2.yaml",
    "143-worker-execution-v2-preserve-history.sql",
    "144-worker-operator-shutdown.sql",
}
WORKER_IMPLEMENTATION = {
    "application/execution/service/RunStepService.class",
    "adapters/plugin/shared/DefaultWorkspaceAdapter.class",
    "adapters/plugin/shared/WorkerRunProcesses.class",
    "adapters/plugin/agent/acp/AcpProcessManager.class",
    "bootstrap/WorkerRuntimeLifecycle.class",
    "bootstrap/worker/WorkerModuleConfiguration.class",
}


def require(condition, message):
    if not condition:
        raise SystemExit(message)


def project_classes(paths):
    return {path for path in paths if path.startswith(PACKAGE) and path.endswith(".class")}


def inspect(path, launcher, title, spa=False):
    with ZipFile(path) as archive:
        manifest = dict(
            line.split(": ", 1)
            for line in archive.read("META-INF/MANIFEST.MF").decode().splitlines()
            if ": " in line
        )
        version = manifest.get("Implementation-Version")
        require(version and manifest.get("Implementation-Title") == title, f"{path}: manifest")
        require(manifest.get("Main-Class") == "org.springframework.boot.loader.launch.JarLauncher",
                f"{path}: Main-Class")
        require(manifest.get("Start-Class") == f"ru.hgd.sdlc.bootstrap.{launcher}",
                f"{path}: Start-Class")
        require(manifest.get("Spring-Boot-Classes") == CLASSES, f"{path}: Spring-Boot-Classes")
        paths = archive.namelist()
        require(not project_classes(paths), f"{path}: project classes outside BOOT-INF")
        own = {name.removeprefix(CLASSES) for name in paths if name.startswith(CLASSES)}
        for resource in ("application.yml", "build-info/application-build.properties",
                         "release-notes/app-release-notes.md"):
            require(paths.count(CLASSES + resource) == 1, f"{path}: {resource}")
        if EXPECTED_COMMIT:
            build_info = archive.read(CLASSES + "build-info/application-build.properties").decode().splitlines()
            require(f"build.commit={EXPECTED_COMMIT}" in build_info, f"{path}: build.commit")
        require(("static/index.html" in own) == spa, f"{path}: SPA")
        if not spa:
            require(not any(name.startswith("static/") for name in own), f"{path}: static/")
        require("worker-execution-test-fixtures" not in own, f"{path}: test fixtures")
        libraries = {}
        core = f"core-{version}.jar"
        for name in paths:
            if not (name.startswith(LIBRARIES) and name.endswith(".jar")):
                continue
            library = name.removeprefix(LIBRARIES)
            require(library not in libraries, f"{path}: duplicate {library}")
            with ZipFile(BytesIO(archive.read(name))) as dependency:
                files = set(dependency.namelist())
                require("worker-execution-test-fixtures" not in files,
                        f"{path}: test fixtures in {library}")
                if library == core:
                    missing = {f"db/changelog/{entry}" for entry in CHANGELOGS} - files
                    require(not missing, f"{path}: {core} is missing {sorted(missing)}")
                libraries[library] = project_classes(files)
        require(core in libraries, f"{path}: missing {core}")
    return version, project_classes(own), libraries


require(len(argv) in (4, 5), "usage: verify-backend-jars.py API WORKER STANDALONE_BACKEND [STANDALONE]")
api_path, worker_path, standalone_path = argv[1:4]
version, _, standalone_libraries = inspect(standalone_path, "HgdSdlcApplication", "human-guided-sdlc")
core_name = f"core-{version}.jar"
api_name = f"api-{version}.jar"
worker_name = f"worker-{version}.jar"
require({api_name, worker_name} <= standalone_libraries.keys(), f"{standalone_path}: role libraries")
core_classes = standalone_libraries[core_name]
api_classes = standalone_libraries[api_name]
worker_classes = standalone_libraries[worker_name]
require(PACKAGE + "domain/execution/RunEntity.class" in core_classes, "core: RunEntity")
require(PACKAGE + "adapters/rest/runtime/RuntimeController.class" in api_classes, "api: RuntimeController")
require({PACKAGE + name for name in WORKER_IMPLEMENTATION} <= worker_classes, "worker: implementation classes")

for path, launcher, title, own_classes, foreign_classes in (
    (api_path, "ApiApplication", "hgsdlc-api", api_classes, worker_classes),
    (worker_path, "WorkerApplication", "hgsdlc-worker", worker_classes, api_classes),
):
    packaged_version, own, dependencies = inspect(path, launcher, title)
    require(packaged_version == version, f"{path}: version differs from {standalone_path}")
    require(own == own_classes, f"{path}: BOOT-INF/classes differs from its role library")
    packaged = own.union(*dependencies.values())
    foreign = packaged & foreign_classes
    require(not foreign, f"{path}: foreign role classes {sorted(foreign)}")
    require(not ({api_name, worker_name} & dependencies.keys()), f"{path}: nested role library")
    require(dependencies[core_name] == core_classes, f"{path}: core classes differ")
    require(packaged == own_classes | core_classes, f"{path}: unexpected application classpath")

if len(argv) == 5:
    full_version, _, full_libraries = inspect(argv[4], "HgdSdlcApplication", "human-guided-sdlc", spa=True)
    require(full_version == version, f"{argv[4]}: version differs from {standalone_path}")
    for name in (core_name, api_name, worker_name):
        require(full_libraries.get(name) == standalone_libraries[name], f"{argv[4]}: {name} differs")
print(f"Verified backend JAR contents for {version}")
```

- [ ] Собрать варианты из `backend/` и сразу скопировать артефакты. Сценарий проверки должен завершиться успешно. В контрольной проверке передать standalone JAR как API и подтвердить отказ. Затем на временной копии API JAR добавить в `BOOT-INF/lib` вложенный JAR с одним классом воркера под произвольным именем. Повторный запуск должен завершиться сообщением `foreign role classes`.

```bash
set -euo pipefail
backend_jar_dir="$(mktemp -d "${TMPDIR:-/tmp}/hgsdlc-role-jars.XXXXXX")"

copy_standalone_jar() {
  local jars=(build/libs/human-guided-sdlc-*.jar)
  test "${#jars[@]}" -eq 1
  test -f "${jars[0]}"
  cp "${jars[0]}" "$1"
}

./gradlew clean :api:bootJar :worker:bootJar :bootJar -PskipFrontend=true
cp api/build/libs/hgsdlc-api.jar "$backend_jar_dir/api.jar"
cp worker/build/libs/hgsdlc-worker.jar "$backend_jar_dir/worker.jar"
copy_standalone_jar "$backend_jar_dir/standalone-backend.jar"
./gradlew clean :bootJar
copy_standalone_jar "$backend_jar_dir/standalone.jar"

python3 ../deploy/tests/verify-backend-jars.py "$backend_jar_dir/api.jar" "$backend_jar_dir/worker.jar" \
  "$backend_jar_dir/standalone-backend.jar" "$backend_jar_dir/standalone.jar"
```

#### Проверки готовых образов и совместимости

- [ ] Из корня репозитория собрать ролевые Docker targets и совместимый `runtime` из одной ревизии. Извлечь фактические `/app/app.jar` из созданных контейнеров и проверить их тем же скриптом. У API в `/app` должен быть ровно один JAR приложения. Сверить ревизию и версию выпуска и записать SHA-256 JAR отдельно для каждого образа.

```bash
set -euo pipefail
backend_build_commit="$(git rev-parse HEAD)"
backend_jar_dir="$(mktemp -d "${TMPDIR:-/tmp}/hgsdlc-image-jars.XXXXXX")"
docker build -f deploy/backend.Dockerfile --build-arg HGSDLC_BUILD_COMMIT="$backend_build_commit" \
  --target api-runtime -t hgsdlc-api:modules-local .
docker build -f deploy/backend.Dockerfile --build-arg HGSDLC_BUILD_COMMIT="$backend_build_commit" \
  --target worker-runtime -t hgsdlc-worker:modules-local .
docker build -f deploy/backend.Dockerfile --build-arg HGSDLC_BUILD_COMMIT="$backend_build_commit" \
  --target runtime -t hgsdlc:modules-local .

copy_image_jar() (
  set -e
  backend_jar_container="$(docker create "$1")"
  trap 'docker rm "$backend_jar_container" >/dev/null' EXIT
  docker cp "$backend_jar_container:/app/app.jar" "$2"
)

copy_image_jar hgsdlc-api:modules-local "$backend_jar_dir/api.jar"
copy_image_jar hgsdlc-worker:modules-local "$backend_jar_dir/worker.jar"
copy_image_jar hgsdlc:modules-local "$backend_jar_dir/standalone-backend.jar"
test "$(docker run --rm --entrypoint find hgsdlc-api:modules-local /app -type f \
  \( -name '*.jar' -o -name '*.class' \) -print)" = /app/app.jar

HGSDLC_EXPECTED_BUILD_COMMIT="$backend_build_commit" python3 deploy/tests/verify-backend-jars.py \
  "$backend_jar_dir/api.jar" "$backend_jar_dir/worker.jar" "$backend_jar_dir/standalone-backend.jar"
for backend_image in hgsdlc-api:modules-local hgsdlc-worker:modules-local hgsdlc:modules-local; do
  test "$(docker inspect --format '{{ index .Config.Labels "org.opencontainers.image.revision" }}' \
    "$backend_image")" = "$backend_build_commit"
  printf '%s ' "$backend_image"
  docker run --rm --entrypoint sha256sum "$backend_image" /app/app.jar
done
```

- [ ] Запустить готовые образы с тестовой конфигурацией. API проходит startup/readiness и основной HTTP без worker-тома. Worker сохраняет рабочий каталог, штатно запускает инструменты, принимает internal HTTP, корректно проходит Stop/drain и закрытие. Из default image проверить совместимый standalone startup.
- [ ] Предъявить полный standalone JAR валидаторам `isValidJar(path, expectedVersion)` в npm CLI и `read_backend_artifact(Path)` в сервере дистрибуции. Использовать Gradle-версию для manifest и `app.version` для публичного API. Запустить этот же JAR на выделенной PostgreSQL. Для smoke с профилем `e2e` явно подготовить одноразовый `HGSDLC_E2E_DB_PATH`, `HGSDLC_E2E_WORKSPACE_ROOT`, тестовый ключ и supervisor на Linux по текущему запуску стенда. Проверить SPA, login и `/api/system/version`. CLI проверять с заданной PostgreSQL. Профиль `local` сам по себе даёт dev-настройки и ожидает явную datasource. [Валидатор npm CLI](../../../cli/npm/hgsdlc-cli/lib/backend-jar.js) · [Валидатор сервера](../../../cli/server.py) · [Версия в API](../../../backend/src/test/java/ru/hgd/sdlc/api/ApiSmokeTest.java) · [E2E runner](../../../testing/e2e/scripts/run-local.sh)
- [ ] Проверить обычный старт упакованных API и standalone на отдельных пустой PostgreSQL, заполненной pre-v2 и уже v2 БД. На заполненной pre-v2 сверить сохранённую историю и аудит перехода, завершение прежних активных Run и паузу расписаний с сохранением last-run links. На уже v2 сравнить владельцев, квитанции и `ID`, `AUTHOR`, `FILENAME`, `MD5SUM` существующих строк `DATABASECHANGELOG`. Проверить единственное применение `144`, чтение shutdown-данных и повторный обычный старт. Ролевой worker JAR проверить на схеме, подготовленной API. [Сценарии миграции](../../../backend/src/test/java/ru/hgd/sdlc/runtime/WorkerExecutionV2MigrationPostgresTest.java)
- [ ] Проверить maintenance CLI через `java -jar` с полным standalone JAR и каждым ролевым JAR на отдельных одноразовых копиях БД. Для `worker-v2-cutover` использовать тестовую pre-v2 фикстуру и сверить ожидаемые эффекты `140`. Для `worker-v2-schema` использовать фикстуру с cutover marker. Обе команды завершаются без HTTP. Дополнительно проверить, что обычный запуск с выключенным Liquibase допускает подготовленную БД и отклоняет неполную. [Режим migration-only](../../../backend/src/main/java/ru/hgd/sdlc/bootstrap/WorkerSchemaMigration.java) · [Условия запуска](../../../backend/src/test/java/ru/hgd/sdlc/bootstrap/WorkerSchemaBootstrapTest.java)

### 9. Перенести проверки CI и провести приёмку

**Сложность.** Средняя. **Зависимость.** Шаги 7–8.

- [ ] В `.gitverse/workflows/ci.yml` добавить `:verifyBackendModuleGraph` к `assemble testClasses -PskipFrontend=true` в `backend-build`. Проверить `deploy/tests/verify-backend-jars.py` собранные `:api:bootJar`, `:worker:bootJar` и корневой backend-only JAR. Исполнение полного набора остаётся у `backend-test` с `./gradlew test`. Для `--tests` применять владельца задачи, например `:test` для корня или `:api:test`. При переносе тестов обновлять путь к XML в проекте-владельце.
- [ ] Добавить в CI обязательную проверку готовых образов на runner с Docker. Выполнить сборку и извлечение из шага 8, запустить проверяющий скрипт, сверить состав `/app` у API и запустить `qwen --version` из worker-образа. Ошибка сборки, недоступность Docker, несовпадение версии Qwen или попадание класса противоположной роли завершают проверку ошибкой. Сохранить ревизию, версию приложения, версию Qwen и отдельные SHA-256 для API и worker.
- [ ] Linux supervisor gate в `.gitverse/workflows/ci.yml` запускает существующие выборки со специальными system properties и валидирует XML из корневого `build/test-results/test`. Сохранить native acceptance в корне, где тесты поднимают реальный Boot context. Для каждого реально перенесённого теста использовать соответствующую квалифицированную задачу и его XML. Сохранить проверки missing/skipped и не менять платформенные условия, чтобы искусственно сделать прогон зелёным.
- [ ] Сохранить `:postgresMigrationTest` в корне с существующими include/exclude и одним форком. `AiClarificationMigrationPostgresTest` сейчас входит в обычный тестовый обход и отдельную migration задачу. Перенос не должен менять это поведение. Проверять, что Docker-backed тесты действительно выполнились и не были пропущены.
- [ ] CI загружает native supervisor и запускает `e2e/scripts/run-local.sh --skip-build`. Квалифицировать вызов как `./gradlew :bootRun`, чтобы E2E запускал корневой standalone. Сохранить временную файловую H2, workspace, readiness и E2E-заглушку. Локально прогнать целевые сценарии через тот же изолированный runner и его основной Playwright-конфиг.

```bash
e2e/scripts/run-local.sh -- tests/run-code-editor.spec.ts tests/run-lifecycle-cancel.spec.ts tests/gate-rework.spec.ts tests/assistant/assistant-chat.spec.ts tests/external-gate-schedule.spec.ts --retries=0
```

- [ ] Из `backend/` выполнить полный набор. После запуска открыть XML каждого проекта и записать результаты. Отдельно убедиться, что `ApiV2ModuleContextPostgresTest` и `WorkerV2ModuleContextPostgresTest` действительно выполнились с рабочим Docker, а не только прошли проверку компиляции или были пропущены.

```bash
./gradlew :verifyBackendModuleGraph :core:test :api:test :worker:test :test
./gradlew :postgresMigrationTest
```

| Проверка приёмки | Успешный результат |
| --- | --- |
| Независимые API и worker | `:api:test` поднимает производственный `ApiApplication` в рабочем v2-составе. `:worker:test` поднимает `WorkerApplication` и регистрирует v2-воркер в PostgreSQL. `verifyBackendModuleGraph` подтверждает compile/runtime/test classpath. |
| Standalone | Login, обычное создание Run, командная нода и approval, дерево/файл/лог и остановка проходят через локальные вызовы. HTTP-статусы, поля ответов и границы потока совпадают с исходной версией. Полный JAR отдаёт SPA. |
| Раздельные контейнеры | Из каждого образа извлечён и проверен свой JAR. В API упакованы классы `:api` и `:core`, в worker — `:worker` и `:core`. Проверка охватывает `BOOT-INF/classes` и вложенные библиотеки. Обе роли собраны из одной ревизии и запускаются с действующими профилями. Worker сохраняет readiness, fencing, drain и обработку файлов. |
| Docker Compose | Шесть работающих контейнеров в штатном запуске. Обе API-реплики доступны через frontend. Два воркера `READY`, каждый доступен по своему адресу. AI-Run использует Qwen Code из образа worker. |
| Kubernetes | После bootstrap штатный набор поднимает один PostgreSQL, один frontend, две готовые реплики API и два готовых Pod worker. Service `backend` обслуживает frontend, API обращается к назначенному воркеру. AI-Run использует тот же Qwen Code из того же worker-образа. |
| Асинхронный API | С валидной авторизацией прежние условия доступа и последовательность NDJSON/SSE. Внешний клиент получает прежний статус/ошибку при ранней валидации, disconnect и отсутствии свежего владельца. |
| Действия с записью | Create, save file, Gate, retry, Stop и повтор callback сохраняют транзакции, recheck, receipts, порядок блокировок и wake после commit. Результат после смены owner или смены поколения старого воркера отклоняется согласно исходному контракту. |
| База и миграции | Обычный запуск всех ролей использует один runtime changelog. Подтверждены пустая, заполненная pre-v2 и ранее v2 БД. Начальный bootstrap использует готовый API-образ. Maintenance CLI сохраняет DB-only контракт во всех исполняемых JAR. |
| Linux native и E2E | Существующие native проверки реально запущены. Playwright установил изолированный backend и прошёл подготовленные сценарии. В случае сбоя зафиксированы ожидаемое/фактическое поведение, подходящие логи и причина по правилам репозитория. |

- [ ] Проверить Compose через `docker compose --env-file "$compose_env_file" -f deploy/compose.split.yaml config --quiet` и запустить шаги сборки и bootstrap из шага 8 в отдельном Compose project с пустыми томами. Проверить `ps --filter status=running`, readiness каждой реплики и две записи `READY` с разными ID и endpoint в `run_workers`. Из фактически запущенных API и worker извлечь JAR для проверки состава и записать их SHA-256 и ID образов. Использовать эту пару в приёмке Kubernetes. Через frontend выполнить login и по одному AI-Run с Qwen на каждом воркере. Пересоздать одну API-реплику и подтвердить доступ через frontend. Штатно заменить один worker и проверить новый `incarnation_id`, прежний workspace и файлы Qwen, затем повторить `up` на той же БД.
- [ ] Для Kubernetes проверить `kubectl kustomize deploy/k8s-split/smoke`, `kubectl kustomize deploy/k8s-bootstrap` и `kubectl kustomize deploy/k8s`. В штатном наборе должно быть 2 API и 2 worker, в bootstrap — 1 API и 0 worker. Подставить в одноразовые overlays уникальные теги с текущей ревизией. Загрузить проверенные образы в container runtime тестового кластера. При `imagePullPolicy: Never` сверить `imageID` каждого Pod с образом его роли и SHA-256 `/app/app.jar` с проверенным ролевым артефактом. [Образы в тестовом split](../../../deploy/k8s-split/roles/api.yaml) · [Подстановки production](../../../deploy/k8s/kustomization.yaml)
- [ ] Пройти D4 на выделенном стенде с одним API и одним worker. Проверить создание Run, работу владельца, чтение файла/лога, Stop, drain и отдельный operator shutdown. Для shutdown сверить запись команды, выход процессов и сохранение контроля до завершения. Проверить повторный старт с новым поколением и сохранённым workspace. [Сплит-стенд D4](../../../deploy/k8s-split/README.md)
- [ ] В отдельном окружении пройти штатный `deploy/k8s-bootstrap` на пустой PostgreSQL и после первого входа применить `deploy/k8s` с двумя API и двумя воркерами. Проверить два готовых Pod каждой backend-роли, две записи `READY`, общую identity PVC и отдельные каталоги Qwen. Выполнить AI-Run через frontend, проверить доступ через вторую API-реплику при замене первой, адресное чтение с обоих владельцев и сохранение workspace и сессий Qwen после штатной замены worker. Повторить запуск с существующей v2 схемой. [Действующий порядок Kubernetes](../../../deploy/k8s/README.md) · [Сценарии D5](../../superpowers/plans/2026-12-08-worker-execution-v2.md#d5-две-api-реплики-и-два-worker-с-общим-pvc)

### 10. Уточнить D3 и подготовить выпуск

**Сложность.** Низкая после приёмки. **Зависимость.** Шаг 9.

- [ ] В `docs/superpowers/plans/2026-12-08-worker-execution-v2.md` обновить D3 с учётом Gradle-подпроектов, двух ролевых Boot JAR и проверки состава готовых образов. В D4 и D5 описать проверку согласованной пары образов из одной ревизии. В `docs/user-guide/getting-started/local-installation.md`, `docs/user-guide/getting-started/docker-installation.md` и `deploy/k8s/README.md` описать сборку, конфигурацию и запуск каждого варианта, включая начальную настройку PostgreSQL и Qwen. В onboarding и документации инструментария обновить перемещённые пути, указать `./gradlew test` для всех модулей и корневые задачи `:bootRun`, `:bootJar` и `:postgresMigrationTest`.
- [ ] Выпустить из одной ревизии проверенные `api-runtime` и `worker-runtime` с отдельными ролевыми JAR. Образ `worker-runtime` включает Qwen Code. Использовать эту пару в Compose и Kubernetes. Артефакт для запуска на хосте, npm CLI и дистрибуции берётся из корневого `:bootJar` с фронтендом. Обновление выполняет обычный runtime Liquibase при старте. При переходе со старого backend предварительно остановить прежних писателей по инструкции обновления. Переупаковка сохраняет идентичность changesets и результаты повторного старта. [Инструкция обновления](../../user-guide/operations/upgrading.md) · [Миграции в Kubernetes](../../../deploy/k8s/README.md)
- [ ] При откате вернуть согласованную пару старых образов/предыдущий combined артефакт той же совместимой версии схемы. Сохранить БД, claims и данные owner. Для уже переведённой v2 БД выбирать прежнюю сборку, которая умеет работать с v2. Для промежуточного коммита до выпуска откатить соответствующий перенос и повторить его контрольные тесты.
- [ ] В результатах PR указать команды, версию JDK, результаты тестов по модулям, причины пропусков, ревизию исходников, SHA-256 каждого JAR и версию Qwen. Отдельно записать результаты приёмки standalone, Docker Compose 2×2 и Kubernetes 2×2, состав фактического API JAR и результаты Linux native.

## Риски и способы их снижения

| Риск | Вероятность | Влияние | Проверка или решение |
| --- | --- | --- | --- |
| Общий слой незаметно тянет реализацию воркера | Высокая | Высокое | Разрезы по use case до переноса. Проверка Gradle project graph и два контекста с реальным независимым classpath. |
| Docker упаковывает совмещённый или чужой JAR | Средняя | Высокое | Копировать артефакт в каждом конечном target. Проверять `Start-Class`, состав классов и вложенных JAR из готового образа в CI. |
| Сканирование или иной порядок конфигураций запускают лишние jobs либо теряют readiness | Высокая | Высокое | Ведомость исходных групп; сверка mappings, startup callbacks, programmatic scheduling, process resources и всех role/flag сочетаний. |
| Один и тот же DTO переехал, а JSON или старые данные перестали читаться | Средняя | Высокое | Контрактные тесты на wire форму и исторические persisted payload. Сохранить Spring/Jackson аннотации, имена полей и типы ошибок. |
| Изменение URL или порядка перехватчиков ломает поток, авторизацию или повтор | Средняя | Высокое | Реальные HTTP-тесты проверяют версию до чтения тела, актуального владельца, отозванный доступ, устаревший маршрут, `404` ресурса и разрыв соединения. |
| Liquibase воспринимает перенесённые changeset как новые | Средняя | Высокое | Пакет сохраняет classpath-пути и байты. Нормальный runtime-старт и повторный запуск сравниваются с текущей сборкой. Отдельно проверяется maintenance CLI. |
| CI успешно завершается с пропущенными native/DB тестами | Средняя | Высокое | Сохранить focused filters, проверку JUnit XML и правила ОС, отличать PASS от skip в итоговой ведомости. |
| Тест, onboarding или CLI ожидает старый путь | Средняя | Среднее | Проверить filesystem-based тесты и доки в том же коммите с переносом. Проверить manifest, имя артефакта и запуск `java -jar`. |

## Границы коммитов

| После шага | Самостоятельное изменение | Проверка перед фиксацией |
| --- | --- | --- |
| 1 | `chore(backend): add gradle subprojects` и совместимый Docker builder | Список подпроектов, проверка графа, корневой тест роли, сборка API target |
| 2 | `refactor(http): separate shared worker protocol` | Совместимость запросов, auth, версии и потоков |
| 3 | Отдельный `refactor(runtime)` для дерева/файлов, логов/Gate и входных файлов | Тестируемая группа HTTP и локальный вызов для каждого коммита |
| 4 | Отдельный `refactor` для сценария, в котором найден блокирующий импорт | Целевая проверка и существующие бизнес-инварианты |
| 5–7 | Атомарный перенос группы с её биндингом Spring и тестами модуля | Корневые и изолированные контексты, граф и реальные зависимости этой группы |
| 8–10 | Ролевые артефакты и Docker targets, конфигурация Compose и Kubernetes, проверка образов в CI, синхронизация D3 и документации | Состав JAR из образов, standalone, Compose 2×2 и Kubernetes 2×2 с Qwen, миграции, native и E2E по матрице |

Каждый коммит заканчивается работающей корневой сборкой. Отдельно проверять изменения списков тестов и отчёты Gradle, чтобы перенесённое покрытие выполнилось в модуле-владельце.

## Критические точки

1. **Первый модульный срез.** Собрать `:api` с реальным исходящим клиентом и прогнать существующий wake-тест. Для `:worker` проверить первую закрытую группу в её коммите. Проверять компиляцию отдельно до попытки развязать весь backend.
2. **Каждая следующая группа.** Если общий use case всё ещё требует конкретные workspace, процесс или ACP-сессию, выделить только блокирующий вызов. Сразу сопоставить состав Spring этой группы на корневом и изолированном classpath. Сохранить штатные v2 ветки, события и исторические fixtures.
3. **После независимых контекстов.** Проверить запуск через производственные `main` и состав classpath каждой роли в модульных тестах.
4. **Перед выпуском.** Проверить ролевые JAR из собранных образов, standalone JAR, вложенные ресурсы, автоматическую миграцию и maintenance CLI. Затем пройти bootstrap, D4 и оба варианта 2×2 с одной парой ролевых образов. Для неподтверждённой проверки указать окружение и причину.

## Итоговые критерии готовности

- [ ] `:core` не зависит от корня и ролей. `:api` и `:worker` зависят из backend-проектов только от `:core`. Это проверяется на compile/runtime/test classpath.
- [ ] Публичные и внутренние адаптеры используют соответствующие входы command/query. Домен независим от Spring, прикладного слоя и адаптеров. Прикладные сценарии обращаются к инфраструктуре через выходные порты. Проходят существующие `ArchitectureTest` и `RuntimeArchitectureTest`.
- [ ] `ApiApplication` и `WorkerApplication` стартуют из своих исполняемых JAR с v2-конфигурацией выпуска. Корневой JAR запускается на хосте как standalone v2 со SPA, исторические привязки проверяются в их тестовых режимах.
- [ ] Docker Compose и Kubernetes проходят bootstrap с одним API и штатный запуск с одним PostgreSQL, одним frontend, двумя API и двумя `READY` worker. Оба варианта выполняют AI-Run с Qwen Code из проверенного `worker-runtime`. Штатная замена воркера сохраняет его workspace и файлы сессий.
- [ ] Публичный и внутренний HTTP, идентичность changeset, контракт конфигурации и JSON сохраняются по результатам исходных и итоговых прогонов.
- [ ] `./gradlew test`, `:postgresMigrationTest`, Linux native gate, целевой E2E и приёмка Compose и Kubernetes отражены с фактическим результатом.
- [ ] Из `api-runtime` извлечён JAR с `:core` и `:api`. CI подтвердил отсутствие библиотеки `:worker` и её классов в `BOOT-INF/classes` и вложенных JAR. Из `worker-runtime` извлечён свой JAR с `:core` и `:worker`. Записаны SHA-256 обоих JAR и общая ревизия исходников.
- [ ] Проверены SPA и CLI-совместимый manifest полного standalone, совместимый Docker target `runtime` и migration-only режим исполняемых JAR.
- [ ] D3, onboarding и прямые ссылки на перенесённые файлы соответствуют реально реализованной структуре.

## Результат сверки исходного backend от 11 декабря 2026 г.

Целевые прогоны выполнены в изолированных копиях текущих исходников с Java 21. Это результаты исходной сборки до переноса классов.

| Проверка | Результат |
| --- | --- |
| `:test` для ролей, Spring-композиции, схемы, архитектуры, локального управления и H2 runtime | 72 прошли, 0 ошибок, 0 пропусков |
| `:postgresMigrationTest --tests '*WorkerExecutionV2MigrationPostgresTest'` | 9 прошли на PostgreSQL, 0 ошибок, 0 пропусков |
| `:test` для split/standalone, Stop/shutdown, наблюдаемости, Benchmark, каталога, HTTP и Spring-профиля E2E | 207 прошли, 0 ошибок, 0 пропусков |
