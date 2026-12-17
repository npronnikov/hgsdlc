# План реализации переноса Git-каталога на API

## Краткое резюме

API получает весь жизненный цикл каталога Flow, Skills и Subagents — импорт из Git в PostgreSQL, согласование, публикацию через PR и проверку результата публикации. Git checkout создаётся во временной папке конкретной операции и удаляется после её завершения. Run и запущенные Benchmark получают собственные слепки всех необходимых ресурсов из БД и могут продолжать исполнение после полной очистки каталога. План состоит из семи шагов.

## Архитектурные решения

- PostgreSQL служит источником содержимого каталога для UI и подготовки запуска. Сохраняются полные файлы пакетов Skills, определения Subagents, YAML Flow, версии, контрольные суммы и метаданные публикации. `source_path` и `source_ref` остаются метаданными происхождения версии. При принятии Run или запуске Benchmark необходимые ресурсы фиксируются в принадлежащем исполнению слепке в БД. Worker использует этот слепок независимо от последующего изменения или удаления каталога.
- Git используется при импорте и публикации organization-сущностей. Импорт запускается существующей командой repair/import, в том числе при первичной настройке. Создание версии, редактирование и чтение происходят в БД. Team-публикация выполняется в БД с действующими правами и статусами.
- Каждый импорт или новая Git-публикация получает отдельный временный checkout, включая standalone. В ожидании merge нет локальной папки. Для обычного опроса PR и сверки уже отправленной ветки достаточно SCM API и `git ls-remote`.
- `pull_remote` добавляет версии из Git, сохраняя локальные версии и незавершённые публикации. `full_repair` полностью пересоздаёт каталог из Git и сбрасывает незавершённые публикации, включая team-каталог и локальные черновики. Сброшенные PR остаются в SCM. После их merge соответствующие версии можно загрузить обычным `pull_remote`.
- Сохраняются существующие публичные маршруты, статусы, согласования, синхронные ответы approve/repair, защита смены назначения незавершённого PR и повторная публикация после закрытия PR без merge. Для неопределённого результата публикации показываются причина и доступные оператору действия восстановления. При merge API сравнивает сохранённый SHA опубликованного коммита с SHA исходной вершины PR, сообщаемым SCM.
- Для операций organization-каталога используется одна возобновляемая блокировка в PostgreSQL с уникальным токеном операции и сроком действия. Любая API-реплика может её получить, если предыдущая операция завершена или срок истёк. Это сохраняет существующую последовательность repair, публикации, retry и poll при переходе от локального `ReentrantLock` к нескольким API-репликам. Долгие Git/HTTP-вызовы выполняются вне транзакций. Короткие транзакции проверяют токен непосредственно перед записью результата.
- API использует временное дисковое пространство контейнера, в Kubernetes достаточно `emptyDir` или обычного `/tmp`. Постоянное владение `.catalog-repo` и специальный `catalog_owner` удаляются из runtime-архитектуры. Worker материализует файлы из слепка исполнения в workspace конкретного Run или Judge.
- Переход проводится согласованно для deployment API и worker, без смешивания старого и нового write/poll-пути. Роль `schedule_leader` для календаря запусков, глобальный polling External Gate и PR самих Run находятся за пределами этого изменения. Задача опроса PR каталога переезжает в API в полном объёме.

### Текущие точки входа

| Операция | Действующий путь | Целевой путь |
|---|---|---|
| Repair/import | API → `WorkerCatalogRepairClient` → `CatalogService` на worker | API → `CatalogService` → временный checkout → БД |
| Approve/retry organization | API → `CatalogPublicationOwner` → `PublicationService`/`PublicationPipeline` на owner | API → существующий `PublicationService` → временный checkout и SCM |
| Ожидание merge | Worker `pr-queue` → `PublicationPrPollService` → SCM и синхронизация зеркала | API `catalog-pr-queue` → SCM → транзакция БД |
| Run и Benchmark Judge | Слепок Flow, ссылки на версии ресурсов и повторное чтение каталога БД, в отдельных путях возможен fallback в `.catalog-repo` | БД → полный слепок исполнения → материализация файлов в workspace |

Точки реализации — [CatalogService](../../../../backend/worker/src/main/java/ru/hgd/sdlc/application/settings/CatalogService.java), [CatalogMirrorAccess](../../../../backend/worker/src/main/java/ru/hgd/sdlc/application/settings/CatalogMirrorAccess.java), [PublicationService](../../../../backend/core/src/main/java/ru/hgd/sdlc/application/publication/PublicationService.java), [PublicationPipeline](../../../../backend/worker/src/main/java/ru/hgd/sdlc/application/publication/PublicationPipeline.java), [PublicationPrPollService](../../../../backend/worker/src/main/java/ru/hgd/sdlc/application/publication/PublicationPrPollService.java), [CatalogContentResolver](../../../../backend/worker/src/main/java/ru/hgd/sdlc/application/execution/CatalogContentResolver.java).

## Шаги реализации

Все команды Gradle ниже выполняются из `backend/`, frontend-команды из `frontend/`, E2E из корня репозитория. Java 21 обязательна. Номера миграций сверить с актуальным master при начале реализации. Исторические changeset остаются в истории Liquibase.

### Шаг 1 — Слепки ресурсов и устранение зависимости исполнения от каталога (high)

**Цель** — обеспечить продолжение принятых Run и запущенных Benchmark после замены всех записей каталога и удаления постоянного checkout.

**Файлы**

- `backend/core/src/main/java/ru/hgd/sdlc/application/execution/StoredCatalogContent.java` — общие проверки сохранённого содержимого и checksum.
- Создать `backend/core/src/main/resources/db/changelog/149-catalog-execution-snapshots.sql`, добавить nullable `catalog_snapshot_json` в `runs` и `benchmark_runs`, подключить к актуальному `db.changelog-master.yaml` для PostgreSQL и H2. Nullable нужен для чтения ранее созданных записей и поэтапного заполнения слепков.
- Создать общую модель и сервис слепка каталожных ресурсов в `backend/core/src/main/java/ru/hgd/sdlc/application/execution/`. Изменить `RunEntity`, `RunCreationPreparationService`, `RunCreationTxService`, `OwnedRunCreationRepositoryImpl` — сохранять слепок в транзакции принятия Run вместе с `flow_snapshot_json`.
- `backend/worker/src/main/java/ru/hgd/sdlc/application/execution/CatalogContentResolver.java`, `execution/port/out/CodingAgentPort.java`, `execution/service/DebugContinuationService.java`, `DebugContinuationTxService.java`, `execution/support/DebugFlowCompatibilityService.java` — материализовать ресурсы из слепка, поддержать добавление ресурсов при debug continuation и удалить чтение из `.catalog-repo`.
- `backend/core/src/main/java/ru/hgd/sdlc/application/benchmark/BenchmarkRunService.java`, `BenchmarkJudgeCatalog.java`, `backend/worker/src/main/java/ru/hgd/sdlc/application/benchmark/OwnedBenchmarkDispatcher.java`, `OwnedBenchmarkJudgeRepository.java`, `BenchmarkJudgeExecution.java`, `BenchmarkJudgeResources.java` — заморозить ресурсы Judge и challenger Flow при старте Benchmark, использовать их при отложенном создании candidate Run и выполнении Judge.
- `backend/worker/src/main/java/ru/hgd/sdlc/bootstrap/WorkerAgentStrategyConfiguration.java`, `backend/core/src/main/java/ru/hgd/sdlc/application/settings/port/out/CatalogSourceSettings.java` — убрать настройки доступа к зеркалу вместе с последним потребителем.
- Проверить `RunCreationPreparationService`, `ProductOwnerFlowEligibility`, `ExternalGateScheduleBindingService` и `LegacyRunPreparation` в `core` на оставшиеся обращения к старому resolver.

**Детали реализации**

- [ ] Проверить полноту исторических Flow (`flow_yaml`, checksum), Subagents (`definition_content`, checksum) и Skills (`skill_files`, пути, `SKILL.md`, executable, размеры и checksum пакета) на тестовой копии БД. Исторический контент уже хранится в БД. Точечно исправлять только обнаруженные неполные записи при подтверждении канонической версии и checksum, учитывая однофайловый backfill старых Skills. При недоступном подтверждённом источнике сформировать диагностический отчёт по конкретной версии.
- [x] В слепке Run хранить все ресурсы, на которые ссылаются ноды сохранённого Flow, по одному экземпляру каждой канонической версии. Для Skill сохранять идентификатор, версию, provider, необходимую метаинформацию, список путей, содержимое файлов, executable и checksum. Для Subagent сохранять идентификатор, версию, provider, формат, содержимое определения и checksum. Пустой валидный слепок отличается от отсутствующего legacy-слепка. Сначала проверить ссылки и целостность содержимого, затем атомарно сохранить слепок вместе с Run. Короткая блокировка чтения каталога из шага 2 исключает гонку с `full_repair` и конкурентным редактированием. Все пути создания Run используют тот же механизм, включая debug, schedule и benchmark.
- [x] При debug continuation использовать существующие сохранённые ресурсы для прежних ссылок и фиксировать содержимое новых ссылок при подготовке продолжения. Операция продолжения хранит подготовленный слепок вместе с изменённым Flow и атомарно сохраняет оба при применении. Продолжение без изменения Flow работает с сохранённой версией даже после удаления исходного draft; попытка применить изменения отсутствующего draft даёт диагностику. Ошибки разрешения новых ссылок выявляются до возобновления Run.
- [x] Запущенный Benchmark фиксирует слепок ресурсов Final Judge, challenger Flow и его зависимостей при старте. Отложенная подготовка candidate Run берёт сохранённый Flow и ресурсы Benchmark, сохраняя нормальные проверки параметров запуска, project/workspace и назначение worker. Конфигурация и fingerprint запущенного Benchmark учитывают слепок. Draft Benchmark разрешает ссылки при старте.
- [x] Переиспользовать `resolveRuntimeSubagentDefinition`, `verifyRuntimeSkillPackage`, `StoredCatalogContent.resolveFlowYaml` для проверок при создании слепков и материализации. Для draft Flow сохранить семантику отсутствующего checksum до публикации. Worker читает выбранные ресурсы из сохранённого слепка, включая скрипты и флаг executable; повреждённый или неполный слепок даёт диагностическую ошибку. Для legacy Run/Judge во время перехода допускается заполнение слепка из текущих точных версий БД. До включения разрушительного импорта заполнить слепки существующих активных и доступных для продолжения Run, активных Benchmark и незавершённых debug continuation; отдельно проверить отсутствующие зависимости. Завершённые исторические записи без возможности продолжения сохраняются читаемыми.
- [x] Проверить отсутствие чтения каталога и `.catalog-repo` при выполнении AI-ноды/Judge с готовым слепком. Сохранить обработку локальных Git-репозиториев проекта Run и возможности редактирования debug-версии до подготовки новых ссылок.

**Зависит от** — нет.

**Проверка** — расширить действующие `OwnedCatalogMaterializationTest`, `BenchmarkJudgeResourcesTest`, тесты создания Run, debug continuation и benchmark dispatch. Сценарий принимает Run и запускает Benchmark с многофайловым Skill и Subagent TOML/Markdown, удаляет зеркало и версии из каталога, затем продолжает Run, создаёт отложенный candidate и запускает Judge из слепков. Новая версия с тем же canonical name и другим содержимым не влияет на работу. Проверить backfill старых запусков, повреждённые слепки и сохранение executable.

```sh
./gradlew :standalone:test --tests '*OwnedCatalogMaterializationTest' --tests '*BenchmarkJudgeResourcesTest' --tests '*CatalogUpsertServiceTest' --tests '*CatalogExecutionSnapshot*Test'
```

### Шаг 2 — Координация операций между API-репликами (high)

**Цель** — заменить право worker-владельца временным допуском на одну каталожную операцию. Допуск переживает сбой благодаря короткому сроку действия и подтверждению токена в транзакции.

**Файлы**

- Создать `backend/core/src/main/resources/db/changelog/150-catalog-operation-lease.sql`. В той же миграции добавить nullable `publication_jobs.git_preparation_json` для воспроизведения новых Git-коммитов после аварии. Подключить его к актуальному `db.changelog-master.yaml`, чтобы поддержать standalone/H2 и PostgreSQL (схема блокировки не зависит от `run_workers`).
- Создать `backend/core/src/main/java/ru/hgd/sdlc/application/settings/port/out/CatalogOperationLeaseStore.java` и `backend/core/src/main/java/ru/hgd/sdlc/adapters/persistence/execution/CatalogOperationLeaseStoreImpl.java`.
- Создать `backend/api/src/main/java/ru/hgd/sdlc/application/settings/CatalogOperations.java` и декларацию бина в будущей `ApiCatalogConfiguration`.

**Детали реализации**

- [x] Добавить отдельную singleton-строку `catalog_operation_lease` с ключом `catalog` (CHECK на это значение), `operation_token UUID`, `operation_kind` (`PULL_REMOTE`, `FULL_REPAIR`, `PUBLISH`, `POLL`) и `lease_until`. Свободная строка имеет null token/kind/deadline. Для acquisition использовать одну условную `UPDATE` под короткой транзакцией с временем БД, возврат `1` означает захват. Продление и release выполняются только для совпадающего токена, просроченный token продлевать запрещено.
- [x] Контракт хранилища и координатора оставить небольшим. `lockCurrent(token)` блокирует строку и проверяет token и срок непосредственно в транзакции защищённой записи, при потере допуска бросает конфликт. На PostgreSQL брать время `clock_timestamp()`, на H2 — время БД в короткой транзакции.

  ```java
  interface CatalogOperationLeaseStore {
      Optional<UUID> tryAcquire(Kind kind, Duration ttl);
      boolean renew(UUID token, Duration ttl);
      void lockCurrent(UUID token);
      void lockForMutation();
      void lockForSnapshot();
      void release(UUID token);
  }
  ```

- [x] В API выполнять продление одним отдельным лёгким таймером активной операции. Исходные параметры — срок 120 с и продление каждые 20 с. Git clone/push могут длиться дольше срока, поэтому продление работает независимо от HTTP и Git-вызова. Закрытие lease останавливает продление, освобождает строку. При потере lease прервать локальную команду, прекратить новые сетевые запросы и DB-записи с этим токеном. При остановке API дождаться остановки локального Git или оставить lease истечь. Перед каждой удалённой мутацией обязательны проверка допуска и зафиксированная стадия операции.
- [x] Зафиксировать порядок коротких блокировок для публикации и импорта — строка ревизии настроек, lease, заявка/версия каталога. Существующие операции изменения настроек используют ревизию и `CatalogDestinationChangeGuard`. Если импорт подготовлен при другой конфигурации назначения, повторно проверить URL, branch, SCM и checksum policy перед изменением каталога и завершить с конфликтом при изменении.
- [x] Использовать ту же строку как барьер коротких транзакций каталога. `lockForMutation()` получает эксклюзивную блокировку строки и запрещает обычную мутацию при действующем `FULL_REPAIR`. Все пути сохранения, удаления, submit/withdraw/reject, approve/retry и прямой team-публикации участвуют в барьере до чтения/изменения заявок и версий. Операция с lease использует `lockCurrent(token)`. `lockForSnapshot()` получает разделяемую блокировку в PostgreSQL (эксклюзивную в H2), чтобы в одной транзакции прочитать согласованную версию, файлы и сохранить слепок запуска. При необходимости повторно проверить ранее прочитанную версию Flow. Уже принятые Run/Judge читают собственные слепки и не участвуют в блокировке каталога. Во время временного checkout `FULL_REPAIR` новые записи каталога возвращают конфликт, а создание Run может получить согласованный слепок старого каталога до начала транзакции замены.
- [ ] Добавить PostgreSQL-тест из двух независимых application context и H2-тест. Два претендента получают один lease, длительная живая операция продлевает срок, после падения процесс B получает новый токен, A не может продлить, финализировать или освободить lease B. Проверить конкуренцию `FULL_REPAIR` с созданием черновика, team-публикацией и созданием слепка Run, включая новую запись, для которой ещё нет строки версии. Доказать, что транзакции не удерживаются во время Git/SCM-вызова. На этом шаге новый координатор ещё не заменяет работающие worker-пути.

**Зависит от** — шаг 1 для интеграции с созданием слепков. Барьер должен быть включён во всех затронутых путях до активации нового `full_repair`.

**Проверка** — новые `CatalogOperationLeasePostgresTest` и `CatalogOperationLeaseTest`, `RuntimeArchitectureTest`, миграция обеих схем.

```sh
./gradlew :standalone:test --tests '*CatalogOperationLease*Test' --tests '*RuntimeArchitectureTest'
```

### Шаг 3 — Изолированный временный checkout и Git на API (medium)

**Цель** — перенести Git I/O каталога независимо от `WorkerProcessResources`, локального тома и `RunActivityRegistry`.

**Файлы**

- Перенести из worker `application/settings/CatalogGitCommands.java`, `CatalogGitService.java`, `application/publication/CatalogGitClient.java`, `CatalogYamlWriter.java` в API или `core` в зависимости от общих потребителей. На промежуточном коммите оставить старый worker-адаптер для совместимой компиляции до шага 5. Общие правила сериализации помещать в `core`.
- Создать `backend/api/src/main/java/ru/hgd/sdlc/adapters/catalog/TemporaryCatalogCheckout.java` и небольшой Git executor рядом с ним (реализация только каталожных команд), `backend/api/src/main/java/ru/hgd/sdlc/bootstrap/ApiCatalogConfiguration.java`.
- `deploy/backend.Dockerfile` — установить `git` и необходимые CA certificates в `api-runtime` под root до `USER app`, сохраняя текущего пользователя запуска.
- `deploy/k8s/stand-api.yaml` и production-шаблоны при необходимости — доступный временный каталог и исходящий доступ API к SCM Git/HTTP согласно текущим настройкам.

**Детали реализации**

- [x] `TemporaryCatalogCheckout` создаёт уникальный каталог через `Files.createTempDirectory` в выделенной временной директории приложения. `try-with-resources` охватывает `clone`, чтение/запись, push, PR. Закрытие удаляет checkout и stdout/stderr даже при ошибках, прерывании запроса или отклонённом commit. После жёсткой гибели pod временный диск удаляет платформа. Для standalone/local при старте очищать только собственные оставшиеся каталоги, подтверждая отсутствие прежнего процесса/lock на конкретной папке. Не удалять чужой активный checkout.
- [x] `clone --single-branch --branch <configured branch> <url> <checkout>` для импорта и новой publish-ветки. Не делать fetch/reset/pull долгоживущего репозитория и checkout обратно на main после PR. Переиспользовать проверку ошибок и ранее настроенную Git authentication/identity. Для `ls-remote` при recovery создавать только временную папку вывода либо использовать SCM API.
- [ ] Через узкий Git executor передавать аргументы списком, запускать `ProcessBuilder` с bounded stdout/stderr, закрывать/останавливать дочерние процессы при timeout/interruption, сохранять существующие таймауты до 5 минут и `GIT_TERMINAL_PROMPT=0`. Не логировать токены, HTTP authorization и URL с credentials. Проверить доступ к private clone/push с SCM provider, включая поддерживаемые варианты каталоговых настроек; существующий HTTP Basic header передавать без секрета в argv, если доступно через env Git. Ограничить пути записи в checkout, запрещать symlink и выход из временного каталога при импорте/записи файлов пакета.
- [ ] Проверить отдельно запуск API-образа с Git из-под пользователя `app`. SCM network policy для API должна позволять нужные Git/PR операции. Не добавлять API зависимость от worker JAR или supervisor.

**Зависит от** — шаг 2 для интеграции с отменой и потерей допуска.

**Проверка** — локальный bare Git fixture для нового `TemporaryCatalogCheckoutTest`, включая ошибки clone, записи и push; две параллельные папки не пересекаются; после каждой операции папки отсутствуют. Сохранить тесты `CatalogYamlWriterTest`. Проверка сборки `:api:bootJar` и контейнерной команды `git --version`.

```sh
./gradlew :api:test --tests '*TemporaryCatalogCheckoutTest'
./gradlew :standalone:test --tests '*CatalogYamlWriterTest'
./gradlew :api:bootJar
```

### Шаг 4 — Импорт и repair на API (high)

**Цель** — локально вызывать действующий импорт и хранить результат целиком в PostgreSQL только после чтения временного checkout.

**Файлы**

- Перенести `backend/worker/src/main/java/ru/hgd/sdlc/application/settings/CatalogService.java`, `CatalogUpsertService.java`, `CatalogValidationService.java` и их package-private модели разбора (`ParsedMetadata`, `ParsedSkillPackageFile`, `UpsertOutcome`) к API/общей доменной логике.
- `backend/api/src/main/java/ru/hgd/sdlc/adapters/rest/settings/CatalogRepairController.java`, `bootstrap/ApiRuntimeSettingsConfiguration.java`, `bootstrap/ApiCatalogConfiguration.java` — локальный `CatalogRepairUseCase`, действующая проверка `requireSettingsEdit`.
- `backend/core/src/main/java/ru/hgd/sdlc/application/settings/CatalogRepairResult.java`, `CatalogRepairMode.java` — сохранить формат результатов и счётчики.
- `frontend/src/domains/platform/settings/ui/RepairCatalogModal.tsx`, `frontend/src/shared/i18n/locales/{ru,en}.json` — предупреждение о сбросе незавершённых публикаций и удалении всех локальных версий при полном восстановлении, включая team и draft, с пояснением судьбы удалённых PR.

**Детали реализации**

- [x] Acquisition lease `PULL_REMOTE` или `FULL_REPAIR` при входе в `CatalogService`. Если занято, вернуть действующий `CatalogRepairResult.running`, независимо от реплики. Прочитать снимок каталожных настроек, создать один temporary checkout, сканировать только `skills`, `subagents`, `flows`. Переиспользовать существующие parser и validation. Содержимое Skill включает полный пакет, executable и checksum, Subagent сохраняется в правильном TOML/MD формате, Flow сохраняет YAML и ссылки. При импорте нормализовать текст и вычислять `size_bytes` из сохранённых UTF-8 байтов, включая файлы с CRLF и Unicode. Новая версия из Git получает согласованные опубликованные статусы сущности, approval и publication.
- [x] `pull_remote` добавляет отсутствующие канонические версии из Git; существующие версии, draft, team и ожидающие согласования/merge заявки сохраняются. Совпадающую существующую версию пропускать; коллизию канонической версии с отличающимся содержимым или локальным draft отражать в `completed_with_errors`, не изменяя её. Версию с активной или неопределённой публикацией оставлять для существующего процесса публикации, даже если PR уже смержен, но poll ещё не выполнился. Каждая транзакция проверяет token lease, актуальное назначение, существующую версию и заявку под барьером шага 2.
- [x] Явно выбранный `full_repair` является подтверждённым оператором разрушительным восстановлением. Сначала загрузить и полностью провалидировать содержимое Git, включая уникальность канонических версий. Затем в одной транзакции под ревизией настроек и `FULL_REPAIR` lease очистить весь локальный каталог Flow, Skill, Subagent и файлов Skill, включая draft и team, и загрузить все версии из Git. В PostgreSQL использовать транзакционный `TRUNCATE TABLE skill_files, skills, flows, subagents` с явным перечнем таблиц (учитывая фактические FK), поскольку триггеры запрещают `DELETE` опубликованных версий. В H2 использовать транзакционный `DELETE` в порядке зависимостей, начиная с `skill_files`. Избегать `TRUNCATE` в H2 из-за неоткатываемого поведения. Вставки выполняются в той же транзакции без `REQUIRES_NEW`, с flush/clear после bulk DML. Ошибка подготовки, валидации или вставки возвращает failed и сохраняет старый каталог и публикации.
- [x] В той же транзакции сбросить незавершённые и неуспешные заявки на публикацию вместе с их approvals/jobs/receipts, включая ожидание approval, merge и неопределённый результат push/POST. Завершённую историю сохранять для восстановленных версий при совпадении типа, канонического имени и checksum (для Skill также состава файлов и executable); устаревшие заявки и заявки удалённых версий удалять, чтобы они не мешали следующей публикации той же канонической версии. Учесть прямые team jobs без `request_id`. Записать факт сброса и сведения об известных PR в аудит операции, показать количество сброшенных заявок в результате. `CatalogDestinationChangeGuard` сохраняется для смены назначения, а наличие незавершённых PR само по себе не запрещает подтверждённый `full_repair`.
- [x] Удалённые ветки и PR при `full_repair` остаются в SCM. Сброшенная попытка прекращает опрос и повторные мутации со стороны API. Если её PR впоследствии смержен, версия появится после обычного `pull_remote` по тем же правилам конфликта канонической версии. Опоздавшая DB-запись прежней реплики отклоняется по lease и отсутствию исходной заявки/job. Новый job получает уникальную ветку.
- [x] Все записи существующих Run, их слепки, workspace, Benchmark и Judge сохраняются. Перед включением разрушительного режима подтвердить заполнение слепков из шага 1. Во время `FULL_REPAIR` барьер шага 2 исключает конкурентное создание/редактирование draft, submission, team-publication и запись новых organization job. Слепок Run или Benchmark, принятый до замены, продолжает указывать на сохранённое содержимое и сохраняет работоспособность даже после удаления командной или исторической версии из каталога.
- [ ] На этом шаге подготовить локальный бин за переключением конфигурации, которое активируется атомарно вместе с публикацией и PR-poll на шаге 5–6. Старый worker-путь пока остаётся рабочим для действующих сценариев. `CatalogService` в target-контексте не требует `WorkerRegistrationSession`, `Identity`, `.catalog-repo` или `CatalogMirrorCleanup`.

**Зависит от** — шаги 1–3.

**Проверка** — `CatalogUpsertServiceTest`, `CatalogValidationServiceTest`, `SettingsRestMapperTest` и новые сценарии `ApiCatalogRepairPostgresTest`/`ApiCatalogRepairH2Test`. Импорт в API без worker, второй API возвращает running, переключение URL во время clone не записывает устаревшие данные, `pull_remote` добавляет новые версии и сохраняет draft/team/pending, частичный импорт сообщает о коллизии. `full_repair` полностью пересоздаёт каталог и сбрасывает незавершённые заявки, существующий Run/Judge продолжает работу из слепка. Принудительный сбой вставки после очистки на каждой СУБД откатывает каталог и публикации. Проверить конкурентные CRUD/team approval, удалённый PR, смерженный после сброса, и удаление временной папки.

```sh
./gradlew :standalone:test --tests '*CatalogUpsertServiceTest' --tests '*CatalogValidationServiceTest' --tests '*SettingsRestMapperTest' --tests '*ApiCatalogRepair*Test'
```

### Шаг 5 — Публикация из БД через временный checkout (high)

**Цель** — перенести весь approve/retry organization-каталога на API и восстановление результата на любую реплику после падения.

**Файлы**

- `backend/core/src/main/java/ru/hgd/sdlc/application/publication/PublicationService.java`, `PublicationRequestService.java`, `PublicationTxService.java`, `FlowApprovalTransactions.java`, `PublicationProgress.java`, `port/out/CatalogPublicationExecution.java`, `backend/core/src/main/java/ru/hgd/sdlc/domain/publication/PublicationJob.java` — убрать worker identity и owner routing, сохранить транзакционные проверки заявок, версии, прав и receipts.
- Перенести `backend/worker/src/main/java/ru/hgd/sdlc/application/publication/PublicationPipeline.java` к API. `CatalogYamlWriter` пишет из DB-сущности и `SkillRepository` во временный checkout.
- `backend/core/src/main/java/ru/hgd/sdlc/application/publication/port/out/PublicationRepository.java`, `backend/core/src/main/java/ru/hgd/sdlc/adapters/persistence/publication/PublicationRepositoryImpl.java` — методы повторной сверки текущей заявки/последней попытки под блокировкой.
- `backend/core/src/main/java/ru/hgd/sdlc/application/publication/port/out/ScmPrService.java`, `ScmApiClient.java`, `ScmApiClientRouter.java` и реализации поддерживаемых SCM — поиск PR по сохранённой исходной/целевой ветке во всех состояниях и проверка его принадлежности.
- `backend/api/src/main/java/ru/hgd/sdlc/bootstrap/api/ApiFlowAuthoringConfiguration.java`, `ApiAgentCatalogAuthoringConfiguration.java` и `ApiCatalogConfiguration.java` — локальная реализация `CatalogPublicationExecution`.
- `backend/api/src/main/java/ru/hgd/sdlc/adapters/rest/publication/`, `frontend/src/domains/catalog/requests/{api,hooks,ui}` и обе локали — ручное восстановление неопределённой публикации с действующим правом approve/retry.

**Детали реализации**

- [x] Acquire `PUBLISH` один раз в `PublicationService` до approve/retry organization и держать его до закрытия попытки. Team path обрабатывается существующей DB-логикой под барьером мутаций из шага 2. Убрать вложенное владение зеркалом из `PublicationPipeline` и `executeOnOwner`. Сохранить валидацию ролей, актуальной версии, MCP-правил, защиту изменения версии и `Approval`-строку. Предпочтительно атомарно фиксировать approval и первый job; историческую ситуацию `APPROVED` без job разрешать штатным retry без повторного согласования.
- [x] Сохранять текущий `request_id`, `job_id`, branch, commit SHA, `CatalogPrTarget` и `PublicationProgress.destinationFingerprint`. Идентификатор ветки для новых попыток делать уникальным и стабильным на `job_id` в пределах допустимой длины существующего поля (старые названия читаются как есть). После сохранения approval и начала job перечитать принятую версию из БД и зафиксировать все сериализуемые метаданные и файлы на время попытки, включая неопределённый исход. При `git_commit` писать из этого сохранённого состояния в checkout, проверять комплектность пакета и переносить executable в Git file mode. В `git_preparation_json` сохранить `base_commit_sha`, идентификатор версии, время Git-коммита (UTC с точностью до секунды), выбранные Git name/email и текст сообщения. Создавать коммит с явно указанными author/committer и датами, отключённым локальным signing и hooks. Фиксировать ожидаемый SHA и `push_branch` до push, затем `create_pr` до SCM POST. Сохранить полученные `pr_url`/number, транзакционно завершить job и обновить заявку и версию. Удалять clone в finally. Проверять актуальный token и последнюю попытку в транзакциях записи стадий/финализации ошибки и успеха. Правила checksum исторических Skill сохраняются, executable проверяется отдельно при материализации и в Git round trip.
- [x] При повторе запроса другой API должна получать занятую операцию или исходный существующий результат, без второй заявки/ветки/PR. Сохранить `transitionIfCurrent`, блокировку заявки и проверки `catalog_pr_pending`. Решение конкурирующих retry выполняется под одним lease и теми же блокировками.
- [x] Восстановление по состояниям ниже выполняется штатным retry либо фоновым reconciliation под lease нового API. Перед любым действием проверяются актуальность заявки, предыдущей попытки и назначения. Если старый job в `catalog_prepare`, `git_prepare`, `git_commit` и lease предыдущей операции исчез, удалённая мутация ещё не была зарезервирована. Пометить попытку `FAILED` по существующему контракту и разрешить новую. При `push_branch` сначала прочитать remote и проверить сохранённый commit SHA. Если ветки нет и в job есть `git_preparation_json`, восстановить checkout указанного base SHA, записать принятую версию через тот же writer и повторно создать коммит с сохранённой идентичностью и временем. Только при точном совпадении ожидаемого SHA повторить обычный push той же ветки. Параллельное завершение прежнего push в этот момент имеет тот же эффект. При несовпадении SHA, недоступном base SHA, отсутствии достаточных сведений старой попытки или недоступном Git/SCM сохранить неопределённую стадию и показать диагностируемую ошибку в UI. Не делать forced push. Если `create_pr` уже записан, сначала проверить сохранённую квитанцию либо выполнить поиск PR по сохранённой ветке и назначению. Фоновая сверка выполняет только lookup уже созданного PR после этой стадии.
- [x] Расширить recovery lookup на открытые, закрытые и merged PR для всех поддерживаемых SCM. Проверять repository, source/target branch, принадлежность исходной ветки тому же репозиторию, URL/number, провайдера и SHA согласно шагу 6. Учитывать pagination и различать подтверждённое отсутствие совпадений, неоднозначное совпадение и отказ SCM. Сначала искать PR, затем проверять существование ветки, поскольку после merge или закрытия исходная ветка может быть удалена. При подтверждённом PR восстановить DB-финализацию и обработать его фактическое состояние, включая уже выполненный merge или закрытие без merge.
- [x] Если исход `push_branch`/`create_pr` остаётся неопределённым после потери lease и сверки, переводить заявку/job в `FAILED` с понятной причиной, сохраняя исходную стадию, branch, ожидаемый SHA и receipts. В списке заявок использовать текущий блок ошибок и действия «Повторить сверку» (существующий retry), «Привязать PR» (ввод URL/number с обязательной проверкой его принадлежности) и «Продолжить создание PR» для сохранённого `create_pr`. Последнее действие доступно оператору с действующим правом approve/retry и явным подтверждением повторного POST только после успешного поиска во всех состояниях без совпадений, подтверждения того же remote SHA и завершения прежней локальной операции. Повторный POST использует ту же ветку и ту же попытку; при отказе SCM или неоднозначности сохранять диагностическую ошибку. Все ручные команды адресуют `request_id` и `job_id`, повторно сверяют состояние под lease, пишутся в аудит и защищены от двойного выполнения. Сброшенная `full_repair` попытка для восстановления недоступна.
- [x] Сократить `CatalogMirrorCleanupStore` до проверок нерешённых публикаций. Защиту изменения URL/branch/SCM provider в `RuntimeSettingsAssembler`, `ScmProviderConfigService` и `CatalogDestinationChangeGuard` сохранить, включая публикации со старым форматом `log_excerpt`. Новая запись больше не использует `mirror-key:`, парсер прежних записей сохраняет поддержку. При `push_branch`/`create_pr` с неизвестным эффектом обычная новая заявка и изменение назначения ждут reconciliation. Явный `full_repair` сбрасывает эту попытку по контракту шага 4.

| Момент остановки API | Действие новой реплики |
|---|---|
| До `push_branch` | Завершить прерванную локальную попытку, новый retry создаёт checkout |
| После записи намерения push | Сверить remote branch и точный SHA, при отсутствии ветки для нового job восстановить точный коммит и повторить push той же ветки |
| После успешного push, до PR intent | При совпадении SHA продолжить сохранённую попытку с однократной записью PR intent |
| После PR intent, до подтверждения POST | Найти PR по сохранённому назначению во всех состояниях. При отсутствии подтверждения показать ошибку и дать оператору повторить сверку, привязать PR или явно продолжить POST на той же ветке |
| После сохранения PR, до финального commit в БД | Повторить guarded DB-финализацию |
| PR закрыт без merge | Зафиксировать `FAILED`, разрешить новый retry в соответствии с текущим контрактом |
| Попытка сброшена оператором через `full_repair` | Прекратить восстановление и опрос, удалённый PR остаётся в SCM |

**Зависит от** — шаги 2–4.

**Проверка** — `PublicationServiceTest`, `PublicationTxServiceTest`, `PublicationApprovalPersistenceTest`, `CatalogApproveEndpointTest`, `PublicationWithdrawControllerTest`. Добавить `ApiCatalogPublicationPostgresTest` с двумя API, bare Git и управляемым SCM fixture. Моделировать потерю процесса и HTTP-ответа на каждой стадии, подтверждение remote SHA, воспроизведение точного Git SHA после повторного чтения БД, включая executable, потерянный ответ уже merged/closed PR и удалённую исходную ветку. Проверить отображение и ручное восстановление неизвестного POST, ограничения действий при неоднозначном lookup, устаревшие/двойные ручные команды, сохранённые данные Flow/Skill/Subagent, DB-only team publication и авторизацию. Старый worker-каталог до шага 6 отключается совместно с новым API-путём, в продакшен промежуточный набор не выкатывается.

```sh
./gradlew :standalone:test --tests '*PublicationServiceTest' --tests '*PublicationTxServiceTest' --tests '*PublicationApprovalPersistenceTest' --tests '*CatalogApproveEndpointTest' --tests '*PublicationWithdrawControllerTest' --tests '*ApiCatalogPublicationPostgresTest'
```

### Шаг 6 — Опрос PR каталога на API и переключение ролей (high)

**Цель** — API полностью обслуживает каталог, даже когда отсутствуют READY worker. Ожидание merge не создаёт checkout.

**Файлы**

- Перенести `backend/worker/src/main/java/ru/hgd/sdlc/application/publication/PublicationPrPollService.java` к API, как часть `ApiCatalogConfiguration`. `PublicationTxService` и `CatalogPrTarget` остаются в `core`.
- `backend/core/src/main/java/ru/hgd/sdlc/application/publication/port/out/PrState.java`, SCM API clients — добавить SHA исходной вершины PR отдельно от SHA merge-коммита. Сохранить поведение существующих потребителей состояния PR Run.
- `backend/core/src/main/java/ru/hgd/sdlc/bootstrap/scheduling/SystemJobs.java`, `backend/worker/src/main/java/ru/hgd/sdlc/bootstrap/worker/WorkerSystemJobs.java`, создать `backend/api/src/main/java/ru/hgd/sdlc/bootstrap/api/ApiSystemJobs.java` и подключить его в `ApiModuleConfiguration`.
- `backend/standalone/src/main/java/ru/hgd/sdlc/bootstrap/HgdSdlcApplication.java`, `ApplicationRoleComponentFilter.java`, `RuntimeSchedulingConfig.java` — подключить каталожные сервисы API и регистрацию ровно один раз для standalone/API role, исключить worker-only.
- `backend/api/src/main/java/ru/hgd/sdlc/bootstrap/ApiRuntimeSettingsConfiguration.java`, `backend/api/src/main/java/ru/hgd/sdlc/bootstrap/api/ApiFlowAuthoringConfiguration.java`, `backend/worker/src/main/java/ru/hgd/sdlc/bootstrap/WorkerCatalog{Repair,Publication}Configuration.java`, `bootstrap/worker/WorkerModuleConfiguration.java`, `WorkerHttpConfiguration.java` — атомарно убрать старые компоненты регистрации/HTTP и включить прямые API-компоненты.

**Детали реализации**

- [x] `PublicationPrPollService.pollPrMergeStatus` получает lease `POLL`, при конфликте пропускает тик. Убрать `mirrorAccess.tryAcquire`, локальный Git sync после merge и `Files`/`Path` из сервиса. Проверку назначения PR (provider, source branch, target branch, номер, сохранённый endpoint и legacy-origin) и запись ошибок оставить. `PublicationTxService` должен после ответа SCM заблокировать актуальную заявку и сверить `request_id`, последний `job_id`, PR URL/number, текущий статус и token. Это защищает новую попытку с тем же status и сброшенную через `full_repair` заявку от опоздавшего poll. `PUBLISHED` и финальное событие пишутся атомарно, закрытие без merge фиксируется один раз.
- [x] При merged state сравнить `publication_jobs.commit_sha`, сохранённый при push, с последним SHA исходной ветки PR, который SCM сообщает для этого PR, в том числе после удаления ветки. Пользоваться данными PR/его коммитов через SCM API. SHA merge-коммита сохраняется в `published_commit_sha` и может отличаться от исходного SHA при merge commit, squash или rebase. При совпадении ожидаемого исходного SHA завершить публикацию. При доказанном несовпадении зафиксировать `FAILED` с конечной стадией `pr_commit_mismatch`, сохранить receipt, ожидаемый и фактический SHA, показать причину изменения PR и прекратить автоматическую финализацию этой попытки. Конечную стадию исключить из guard незавершённых PR и скрыть повторную финализацию той же попытки в UI. Разрешение конфликта выполняется новой версией или осознанным `full_repair`. При временной недоступности исходного SHA продолжать сверку с диагностикой. Для исторических receipts без сохранённого SHA применять подтверждённые legacy-проверки происхождения PR и явно фиксировать невозможность сравнения SHA. Проверка исходного SHA через SCM API служит условием финализации без дополнительной проверки дерева файлов после merge.
- [x] Разделить нынешний `PR_QUEUE`: worker `pr-queue` вызывает только `RunPrStateService`, API регистрирует `catalog-pr-queue` для `PublicationPrPollService`. Сохранить совместимость существующих `runtime.pr-queue.interval-ms`, `runtime.pr-queue.initial-delay-ms` и вложенных fallback в `SystemJobs` (30 с / 20 с по умолчанию), включая ENV из `backend/app-resources/application.yml`. В standalone одновременно присутствуют обе отдельные регистрации, без дублей. При каждом тике также разбирать прерванные попытки organization-публикации в отдельном recovery-сервисе по шагу 5, включая старые receipts. Сам сервис опроса известных PR использует только SCM API; recovery может выполнять `ls-remote` и временный checkout, если нужно возобновить push.
- [x] Удалить из production wiring `WorkerCatalogRepairClient`, `WorkerCatalogPublicationClient`, `CatalogOwnerHttp`, `WorkerCatalogRepairController`, `WorkerCatalogPublicationController`, `WorkerCatalogRepairRequest`, `WorkerCatalogPublicationRequest`, `CatalogPublicationOwner` и legacy route bindings. Исключить ошибку `catalog_owner_unavailable` для каталожных операций, обновить соответствующие mapper/test случаи. HTTP-контракты публичных маршрутов, `CatalogRepairResult` и полномочия сохранить. Удалить пакетные и DI-ссылки только после переноса всех потребителей.
- [x] Никаких Git-операций в `PublicationPrPollService` даже при merged state. DB-содержимое уже сохранено заявкой и публикацией. Отдельный штатный импорт из Git необходим для версий, которые внесены в каталог извне.
- [x] Проверить мониторинг расписаний API через `JobRegistry` / `SettingsController`. Новый таймер отображается на API, прежний worker `pr-queue` продолжает вести Run PR. Обновить tests ожидаемых регистраций.

**Зависит от** — шаги 4–5. Совместное переключение запускается только после подготовки обоих направлений. До него не регистрировать два активных владельца старой и новой цепочек.

**Проверка** — расширить `PublicationPrPollServiceTest` для saved и legacy receipts, stale poll на новой или сброшенной попытке, сбоев commit, closed PR и merge. Проверить совпадение исходного SHA при отличающемся merge SHA, несовпадение исходного SHA, удалённую ветку, временную недоступность SHA и отсутствие Git-вызовов при обычном ожидании/подтверждении merge. Обновить тесты SCM-клиентов, `ApiModuleContextTest`, `ApiRoleContextTest`, `WorkerRoleContextTest`, `WorkerRolePostgresTest`, `WorkerSystemJobsTest`, `WorkerAssistantRoleContextTest`, `OwnedStandaloneRuntimePostgresTest`, `RuntimeArchitectureTest`. Переработать `WorkerCatalogOwnershipPostgresTest` в API-catalog cluster test (две отдельные API, worker выключен) и `WorkerHttpClientProtocolTest` для удалённых внутренних маршрутов.

```sh
./gradlew :standalone:test --tests '*PublicationPrPollServiceTest' --tests '*ApiRoleContextTest' --tests '*WorkerRoleContextTest' --tests '*OwnedStandaloneRuntimePostgresTest' --tests '*RuntimeArchitectureTest' --tests '*WorkerHttpClientProtocolTest' --tests '*ApiCatalog*PostgresTest'
./gradlew :api:test --tests '*ApiModuleContextTest'
./gradlew :worker:test --tests '*WorkerSystemJobsTest' --tests '*WorkerRolePostgresTest' --tests '*WorkerAssistantRoleContextTest'
```

### Шаг 7 — Удаление прежнего владения, миграция и регрессия (high)

**Цель** — убрать постоянное владение каталогом из worker registry, старый cleanup и привести production-развёртывание к новой модели.

**Файлы**

- `backend/core/src/main/java/ru/hgd/sdlc/application/execution/port/out/WorkerRegistryRepository.java`, `backend/core/src/main/java/ru/hgd/sdlc/adapters/persistence/execution/WorkerRegistryRepositoryImpl.java`, `backend/worker/src/main/java/ru/hgd/sdlc/application/execution/service/WorkerRegistrationSession.java` — удалить `claimCatalogOwner`, `findReadyCatalogOwner`, `Entry.catalogOwner`, `RegistryLock.CATALOG_OWNER` и соответствующий SQL/mapping.
- `backend/core/src/main/java/ru/hgd/sdlc/application/settings/CatalogMirrorCleanup.java`, `CatalogMirrorCleanupAccess.java`, `CatalogMirrorPath.java`, `port/out/CatalogMirrorCleanupStore.java`, `backend/core/src/main/java/ru/hgd/sdlc/adapters/persistence/execution/CatalogMirrorCleanupStoreImpl.java`, `backend/core/src/main/java/ru/hgd/sdlc/bootstrap/PublicationPersistenceConfiguration.java` — убрать управление локальным зеркалом, оставить общие guards публикации под именем `CatalogPublicationStateStore`.
- `backend/core/src/main/java/ru/hgd/sdlc/application/settings/RuntimeSettingsAssembler.java` — убрать постановку cleanup при смене URL; `backend/worker/src/main/java/ru/hgd/sdlc/application/settings/CatalogMirrorAccess.java`, `backend/worker/src/main/java/ru/hgd/sdlc/bootstrap/WorkerWorkspaceCleanupConfiguration.java`, `backend/worker/src/main/java/ru/hgd/sdlc/adapters/plugin/shared/WorkerWorkspaceCleanupExecutor.java`, `backend/core/src/main/java/ru/hgd/sdlc/application/execution/port/out/WorkspaceCleanupQueue.java` — снять специальный `CATALOG_MIRROR` путь после миграции.
- Создать `backend/core/src/main/resources/db/changelog/151-remove-worker-catalog-owner.sql` в актуальном `db.changelog-master.yaml` с PostgreSQL и H2 variants. `deploy/k8s/worker-postgres.sql` — убрать грант на `catalog_owner` и каталоговые write/TRUNCATE-гранты после проверки оставшихся SQL-потребителей. Сохранить необходимые права чтения при подготовке новых debug-ресурсов, записи слепков Run/Benchmark и короткой блокировки каталога worker при создании/дополнении слепка. Если PostgreSQL требует UPDATE-привилегию для `SELECT FOR SHARE`, разрешить её только на неизменяемом ключе singleton-строки с CHECK на значение `catalog`; поля token/kind/deadline доступны для мутаций API. Проверить права под действующей ограниченной DB-ролью worker.
- `docs/spec/README.md`, `docs/spec/execution/run_lifecycle/{spec,design}.md`, `docs/user-guide/tutorials/test-catalog.md`, `docs/user-guide/flow-authoring/publishing.md`, `docs/user-guide/reference/runtime-settings.md`, `deploy/k8s/README.md` — актуальная модель импорта, слепков исполнения, публикации, ручного восстановления, временного диска, исходящего доступа и процедуры обновления. Синхронизировать новые UI-тексты каталога в `frontend/src/shared/i18n/locales/ru.json` и `en.json`. Исторические планы и миграции остаются в прежнем виде.

**Детали реализации**

- [ ] Согласованный cutover. Инвентаризировать полноту DB-содержимого (шаг 1), `publication_jobs` со старым `catalog-destination-v1`, `mirror-key` и `catalog-pr-target` и сохранёнными pending PR. Остановить старые API и worker, завершить либо зафиксировать неизвестные результаты работающих каталожных команд, убедиться, что старые Git процессы остановлены. Сделать резервную копию БД, применить добавочные миграции и заполнить/проверить слепки всех существующих запусков, которые могут продолжиться, включая запущенные Benchmark и debug continuation. Вывести конкретные отсутствующие зависимости для исправления до включения destructive repair. Ожидающие merge PR сохраняются при обновлении и завершаются через новый API; сброс происходит только при отдельном явно выбранном `full_repair`. Стадии неизвестного push/PR сохраняются для reconciliation.
- [ ] Перед снятием флага собрать старые пути `.catalog-repo` из записей owner и `workspace_cleanup_jobs` в инвентарь миграции. Ретирировать только `CATALOG_MIRROR` задания в новую миграцию после сохранения списка путей, исключив неизвестные directory виды. Удалить `uq_worker_catalog_owner`, `catalog_owner_key` в H2 и `catalog_owner`; изменить CHECK `target_kind` на оставшиеся `RUN`, `BENCHMARK_EVIDENCE`, `ASSISTANT_CONVERSATION`. Убрать `CATALOG_OWNER` lock-row в H2. Остальные записи registry, admission, schedule leader, PVC/Run и cleanup должны сохраниться. Не менять старые changeset `138`/`142`; миграция проверяет отсутствие целевых колонок и порядок H2 generated-column зависимости.
- [x] Ранее созданные Git-зеркала на worker PVC физически больше не используются. Оформить одноразовое удаление legacy checkout в инструкции обновления: после проверки полноты БД, заполнения слепков и сохранённых remote receipts, по явно инвентаризированным путям `.catalog-repo/<key>` и при остановленных процессах. Если том недоступен, запись вне runtime хранится в инвентаре до его обслуживания. API не пытается удалять чужой PVC. Откат приложения через возвращение согласованной пары версий и восстановление согласованной схемы/БД; старый worker-путь поверх новой схемы не поддерживается.
- [ ] Запустить новый `ApiApplication` при нуле worker. Проверить import, CRUD, approvals, создание PR, рестарт API, merge и обновление БД. Затем добавить два worker с раздельными томами, принять Run и Benchmark с уже импортированными Skill/Subagent, выполнить `full_repair`, удаляющий эти версии, продолжить Run, отложенный candidate Run и Judge из слепков. Начиная с cutover ни один worker не создаёт каталоговое зеркало, не принимает каталожные HTTP-команды и не получает lease каталожной операции.
- [x] Заменить устаревшие ownership/cleanup assertions в `WorkerRegistryPostgresTest`, `WorkerRuntimeH2PersistenceTest`, `ClusterConfigurationMigrationPostgresTest`, `CatalogMirrorCleanupProducerPostgresTest`, `WorkerWorkspaceCleanupPostgresTest`, `WorkerWorkspaceCleanupExecutorTest` проверками актуальной схемы, selective legacy-миграции и обычного cleanup. Проверить миграцию v2 с прежним owner/заданием CATALOG_MIRROR, незавершённым PR и обычным RUN cleanup. Тест накатывается на старую схему реального Liquibase.

**Зависит от** — шаги 1–6.

**Проверка** — выполнить полную приёмку и зарегистрировать результаты в отчёте. E2E использует изолированный runner с H2 и текущим секретом из безопасного окружения. PostgreSQL из Testcontainers обязателен для проверки кластерных гонок и миграций.

```sh
./gradlew test
./gradlew :standalone:postgresMigrationTest
./gradlew :api:bootJar :worker:bootJar :standalone:bootJar
```

```sh
npm test
npm run typecheck
npm run lint
```

Из корня репозитория (с Java 21 и настроенным `HGSDLC_SECRET_STORE_ENCRYPTION_KEY`):

```sh
testing/e2e/scripts/run-local.sh -- tests/catalog-lifecycle.spec.ts tests/catalog-local-snapshot.spec.ts tests/catalog-search.spec.ts
```

## Риски и способы их снижения

| Риск | Вероятность | Воздействие | Снижение |
|---|---|---|---|
| Исторические неполные Skill packages / Subagent / Flow | medium | high | Инвентаризация, точечное восстановление при обнаружении проблемы и проверка checksum до отключения fallback |
| Зависимость принятого Run/Benchmark от каталога, заменённого через `full_repair` | medium | high | Полные слепки ресурсов при принятии, заполнение legacy-слепков до переключения и проверка исполнения после удаления каталога |
| Две API-реплики одновременно публикуют версию или одна возобновляется после потери lease | medium | high | БД lease с уникальным токеном, проверки актуальной попытки перед записью, remote intents и reconciliation |
| Процесс падает между push, PR POST и commit БД | medium | high | Сохранённая ветка, SHA, назначение и стадия, lookup PR во всех состояниях и ручное восстановление |
| `full_repair` очищает данные и не может завершить импорт | medium | high | Полная подготовка и валидация содержимого до замены, транзакционная очистка с учётом СУБД, атомарный сброс заявок и барьер конкурентных мутаций |
| Устаревший poll завершает новую или сброшенную попытку | medium | high | Проверка request id, job id, PR receipt и lease под транзакционной блокировкой |
| Исходная вершина PR изменилась перед merge | medium | high | Сопоставление ожидаемого и фактического SHA исходной вершины через SCM API, диагностика несовпадения |
| Git/SCM доступен только из worker-сети | medium | high | Проверка контейнерного Git, credentials, DNS, CA и egress API до переключения |
| Скопившиеся temporary каталоги после аварии | low | medium | Уникальная папка операции, finally, ephemeral volume и уборка подтверждённых осиротевших локальных папок |
| Старые worker-и продолжают менять каталог во время перехода | medium | high | Согласованный cutover, остановленные старые операции и миграция после проверки remote intents |

## Критические точки

1. Полнота DB-каталога и слепков существующих запусков подтверждена до удаления зависимости от прежних зеркал и включения `full_repair`.
2. Координация и recovery проверены на двух отдельных API-процессах через реальный PostgreSQL и управляемый SCM, включая истечение lease в момент внешнего вызова.
3. Переключение repair, approve/retry и PR-poll проводится совместно. Последующая миграция устраняет worker-owner только после сохранения pending PR и проверки старых путей.

## Итоговые критерии готовности

- [ ] При выключенных worker API импортирует опубликованные версии, сохраняет полные пакеты и удаляет временный checkout; чтение каталога продолжает работать из БД.
- [ ] Организационные Flow, Skill, Subagent публикуются через API с прежним согласованием, team публикуется через БД. В удалённом Git ровно одна ветка/PR на подтверждённую попытку. Неизвестный результат виден оператору, который может повторить сверку, привязать подтверждённый PR или возобновить создание PR в условиях шага 5.
- [x] PR, созданный до обновления или падения API, наблюдается другой API-репликой и получает конечный статус, включая уже merged/closed PR и удалённую исходную ветку. Опрос проходит без локального Git checkout. Совпадающий исходный SHA при отличающемся merge SHA завершает публикацию, несовпадение исходного SHA фиксирует диагностируемый `FAILED`.
- [x] `pull_remote` добавляет отсутствующие версии, сохраняет локальные и незавершённые заявки. `full_repair` атомарно заменяет каталог из Git и сбрасывает незавершённые публикации, оставляя удалённые PR в SCM. Сбой подготовки или вставки сохраняет прежний каталог и заявки в PostgreSQL и H2. Параллельные мутации и опоздавшие результаты публикации не повреждают восстановленный каталог.
- [ ] Run, отложенные candidate Run и Benchmark Judge используют полные слепки точных версий из БД, включая содержимое файлов, форматы и executable. После `full_repair` с удалением их прежних зависимостей они продолжают работу без доступного каталога или зеркала. На свежем worker `.catalog-repo` не создаётся.
- [x] В standalone используется та же API-реализация каталога. Каталожных HTTP endpoint у worker и поля `catalog_owner` в актуальной схеме нет, остальные owner/cleanup/runtime-сценарии сохраняются.
- [ ] Старые publication receipts, pending PR, Run workspace, benchmark evidence, обычные cleanup jobs и расписания Run переживают согласованное обновление.
- [ ] Ролевые контекстные, архитектурные, unit и PostgreSQL integration tests подтверждают новые обязанности; полный `./gradlew test`, `:standalone:postgresMigrationTest`, сборки трёх JAR, frontend checks и сфокусированный E2E проходят. Нет новых предупреждений компилятора.
- [x] Документация, инструкции обновления и мониторинг системных задач соответствуют API-владению и временному checkout.

## Состояние реализации 17 декабря 2026

- Каталожные Git-операции, импорт, публикация и PR-poll перенесены в API. Публичные сценарии каталога используют существующие сервисы и маршруты, для ручного восстановления добавлено действие существующей заявки.
- Добавлена одна служебная таблица `catalog_operation_lease` с единственной строкой. Слепки ресурсов хранятся в `runs.catalog_snapshot_json` и `benchmark_runs.catalog_snapshot_json`, сведения для восстановления Git-коммита — в `publication_jobs.git_preparation_json`.
- `pull_remote` сохраняет локальный каталог и незавершённые заявки. `full_repair` заменяет его транзакционно, сбрасывает незавершённые заявки и сохраняет слепки исполнения. Для legacy-запусков отсутствующие слепки заполняются до очистки. При отсутствии необходимого содержимого замена откатывается с диагностикой версии.
- Временные checkout изолированы по операциям. Lease и проверка актуальной попытки защищают записи между репликами. Существующий PR можно сверить, привязать по URL и при подтверждённом отсутствии PR продолжить сохранённую попытку создания.
- Удалены worker-владелец каталога, постоянное зеркало и специальная очередь его очистки. Настройки развёртывания и мониторинг обновлены.

Согласованное обновление установленной платформы, инвентаризация реального исторического содержимого и физическое удаление старых `.catalog-repo` относятся к процедуре развёртывания. Они требуют проверки целевой БД и остановки прежних писателей. См. [инструкции обновления Kubernetes](../../../../deploy/k8s/README.md).

Проверки на тестовом окружении:

- 85 целевых backend-тестов прошли, включая восстановление PR на двух API-репликах, права роли worker на барьер слепков и отказ публикации поверх существующей версии в Git.
- 21 PostgreSQL-тест миграций прошёл. Включена проверка сохранения ожидающего PR и обычных заданий очистки при удалении владельца каталога.
- Сборки API, worker и standalone прошли, состав JAR проверен `deploy/tests/verify-backend-jars.py`. Локальный API-образ собран, команда `git --version` у штатного пользователя вернула `2.43.0`.
- Frontend tests, typecheck и lint прошли. Три каталожных Playwright-сценария прошли на изолированном H2-стенде командой `testing/e2e/scripts/run-local.sh -i 7 --skip-build -- tests/catalog-lifecycle.spec.ts tests/catalog-local-snapshot.spec.ts tests/catalog-search.spec.ts`.
- Финальный полный `./gradlew test --offline --continue` завершился `BUILD SUCCESSFUL`. Отчёты четырёх модулей содержат 4 254 тестовых случая, из них 4 231 успешный и 23 пропущенных, ошибок и падений нет. Предыдущий одиночный сбой ACP-сценария больше не воспроизводился в целевом и полном прогонах.

Проверки импорта без worker, межрепличного восстановления PR, атомарного repair и исполнения из слепков выполнены отдельными сценариями. Комплексную приёмку на двух worker с отдельными PVC во время замены реального каталога необходимо провести при согласованном обновлении целевого контура.
