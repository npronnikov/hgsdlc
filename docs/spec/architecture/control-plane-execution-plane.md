---
version: "1.0"
status: implemented
last_updated: 2026-12-18
---

# Control Plane и Execution Plane

Платформа использует одну бизнес-БД. Control Plane принимает глобальные команды и управляет жизненным циклом доменных данных. Назначенный Worker исполняет автономный тик Run через локальные Java-контракты Orchestration и владеет физическим workspace. Standalone загружает те же модули в одной JVM.

## Состав backend

| Модуль Gradle | Ответственность |
| --- | --- |
| `:control-plane` | Публичный REST, авторизация команд, owner routing, глобальное управление. Включает Scheduling и Event Stream |
| `:worker` | Физические адаптеры ACP, Shell, Git, файловых операций и supervisor, приватный HTTP владельца и локальная диагностика |
| `:standalone` | Композиция обеих ролей с локальным owner transport и SPA |
| `:modules:identity`, `:modules:projects`, `:modules:integrations` | Хранение Identity/Projects/Integrations, чтение через публичные контракты, формирование параметров запуска |
| `:modules:catalog`, `:modules:catalog:authoring` | Состояние каталога и разрешение версий. Authoring и Git-публикация загружаются в API и Standalone |
| `:modules:orchestration-api`, `:modules:orchestration`, `:modules:orchestration:execution` | Проекции, публичные операции, Run/Gate/attempt state, fencing, очередь, транзакционные переходы и автономный тик |
| `:modules:evaluation`, `:modules:evaluation:workflow`, `:modules:evaluation:execution` | Benchmark, basket, definitions, report publication, Judge/evidence workflow и owner-local исполнение. Физические действия выполняются через порты Worker |
| `:modules:assistant` | Conversation/message/proposal состояния, история и контракты выполнения Assistant. ACP-адаптер размещён в Worker |
| `:modules:notifications-api`, `:modules:notifications` | Выбор уведомлений, транзакционный outbox и идемпотентная доставка |
| `:modules:analytics-api`, `:modules:analytics`, `:modules:analytics-metrics`, `:modules:analytics:observability` | Read model, выборки аналитики, локальные метрики и наблюдаемость владельцев |
| `:modules:scheduling`, `:modules:scheduling:receiver` | Control Plane engine db-scheduler и типизированный адресный receiver с журналом invocation. Worker содержит receiver |
| `:event-stream` | Авторизованная доставка Run и Assistant событий, bounded fan-out и snapshot/reconnect через SSE |
| `:modules:configuration`, `:modules:runtime-settings` | Техническое хранилище system_settings, типизированные настройки и адаптеры чтения/команд |
| `:shared-kernel`, `:modules:http-streaming` | Общие технические примитивы и транспорт SSE |
| `:database-schema`, `:runtime-composition` | Единый Liquibase master, общая ролевая Spring-конфигурация и междоменные адаптеры |

Control Plane собирается командой `:control-plane:bootJar` в `backend/control-plane/build/libs/hgsdlc-control-plane.jar`. Docker target `control-plane-runtime` используется для образа `hgsdlc/control-plane`. В конфигурации запуска этот компонент имеет `HGSDLC_APPLICATION_ROLE=api`, а в Kubernetes его Deployment называется `hgsdlc-api`.

Разрешённый compile/runtime/test граф фиксируется в [Gradle-конфигурации](../../../backend/build.gradle.kts). [ArchUnit](../../../backend/standalone/src/test/java/ru/hgd/sdlc/ArchitectureTest.java) проверяет владельцев JPA-сущностей по фактическим артефактам и доступ к репозиториям через границы модулей. Локальные переходы Run/Gate/Node внутри Orchestration используют managed JPA state с единой транзакционной семантикой. Порты чтения, авторизации и команд для HTTP, Assistant и физического исполнения ACP передают detached records. Event Stream и Evaluation получают проекции и факты выполнения через публичные контракты владельца.

## Тик и события

1. Control Plane атомарно принимает Run/команду, привязывает владельца и сохраняет слепок запуска.
2. Worker принимает адресное уведомление либо подбирает сохранённую работу. Orchestration проверяет owner/incarnation, допустимый статус и активную попытку.
3. Физические адаптеры выполняют действия вне DB-транзакции. Начало и результат попытки фиксируются локальными use cases, затем тик продолжает следующий допустимый шаг.
4. Выход тика подтверждает остановку процессов, принадлежащих задаче, прежде чем освобождать допуск.

Наблюдаемые изменения имеют согласованные ревизии Run. Standalone использует Spring Events после commit, split PostgreSQL — транзакционный LISTEN/NOTIFY и независимый Event Stream каждой API-реплики. Клиент получает snapshot через `GET /api/events/runs`, затем актуализацию, включая resync при потере сигнала. Долговечные команды и уведомления хранятся в DB queues, scheduler receipts и notification outbox.

## Эксплуатация

- API выполняет Liquibase через `:database-schema`. Контрольные суммы одной истории проверяются в JAR всех ролей.
- Worker применяет локальные DB-транзакции со своей PostgreSQL-ролью. [SQL grants](../../../deploy/k8s/worker-postgres.sql) ограничивают доступ к календарю, authoring, identity commands, отчётам, планированию и локальным DML. Обязательные row locks и fencing сохраняются.
- При обновлении разделённых ролей приостановить старые бизнес-таймеры, остановить прежних Worker, применить миграции через API, выдать новые grants и поднять новые Worker. После readiness включить Scheduler в Control Plane. Подробности перехода и отката зафиксированы в [плане Scheduling](../../superpowers/plans/2026-12-17-scheduler-module/plan.md).
- Для проверки используются `./gradlew test`, `./gradlew verifyBackendModuleGraph`, `./gradlew :standalone:postgresMigrationTest`, проверка ролевых JAR и изолированный E2E runner. Результаты по этапам находятся в [журнале реализации](../../superpowers/plans/2026-12-17-service-decomposition/execution-journal.md).
