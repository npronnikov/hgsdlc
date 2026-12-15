# План исправления таймеров и создания реестра системных задач

**Цель** — надёжно применять настройки очистки workspace и сбора метрик, затем собрать объявления системных задач в `SystemJobs.java`.

**Архитектура** — сначала исправляем два действующих таймера и проверяем их через текущие точки входа. Затем `SystemJobs` становится источником объявлений, `JobRegistry` учитывает регистрации одного контекста, а конфигурации API, worker и standalone связывают объявления с существующими Spring-бинами и исполнителями.

**Стек** — Java 21, Spring Boot 3.3, Spring `TaskScheduler`, JUnit 5, Mockito, H2 и PostgreSQL/Testcontainers.

## Объём и инварианты

- Календарь пользователя остаётся в `run_schedules`. В реестр входит таймер диспетчера. Диспетчер сохраняет проверку готовности, выбор лидера при `ApplicationReadyEvent` и повторную проверку лидерства в транзакции создания Run. У публикаций, benchmark и workspace остаются действующие проверки владельца и регистрации worker. [Дизайн календаря](../../../spec/execution/run_schedule/design.md)
- Объём переноса составляет 27 объявлений из инвентаря ниже. Таймеры отдельных HTTP/SSE-соединений, таймаут чтения HTTP и watchdog именованного `SseStreamHub` остаются в транспортных адаптерах. Watchdog обслуживает весь SSE-хаб и имеет тот же жизненный цикл, что и хаб.
- Во время исправления расписаний результаты применения обязательных настроек исполнения и таймеров учитываются независимо. Ошибка очистки или метрик видна в журнале и повторяется на действующем цикле опроса. Успешное применение обязательных настроек по-прежнему позволяет принимать новые Run. [Подтверждение ревизии](../../../../backend/worker/src/main/java/ru/hgd/sdlc/bootstrap/WorkerSettingsApplier.java) · [Выбор worker](../../../../backend/core/src/main/java/ru/hgd/sdlc/adapters/persistence/execution/WorkerRegistryRepositoryImpl.java#L410)
- Регистрации проверяются по паре «точка входа приложения, роль». Состав `ApiApplication` отличается от `HgdSdlcApplication` с `role=api`. Временные и исторические тестовые конфигурации учитываются отдельно при сверке.

## Часть I. Исправить действующие таймеры

### Шаг 1 — Безопасно заменять и закрывать расписание

**Файлы**

- Создать `backend/core/src/main/java/ru/hgd/sdlc/application/shared/scheduling/ReplaceableJobSchedule.java` и `backend/core/src/test/java/ru/hgd/sdlc/application/shared/scheduling/ReplaceableJobScheduleTest.java`. Класс владеет одной регистрацией, принимает функцию постановки задачи на выбранном исполнителе и предоставляет замену и закрытие.
- Изменить `backend/worker/src/main/java/ru/hgd/sdlc/application/execution/service/RunWorkspaceCleanupJob.java` и `backend/worker/src/main/java/ru/hgd/sdlc/application/serverstate/service/ServerMetricSamplerJob.java`.
- Изменить `backend/standalone/src/test/java/ru/hgd/sdlc/application/execution/service/RunWorkspaceCleanupJobTest.java` и `backend/worker/src/test/java/ru/hgd/sdlc/application/serverstate/service/ServerMetricSamplerJobTest.java`.

**Порядок работы**

- [ ] Воспроизвести отказ `TaskScheduler` при смене cron и fixed rate. Начать с работающего таймера, отклонить первую постановку нового и повторить с тем же значением. Текущий код отменяет исходный таймер и пропускает повтор. После исправления исходный вызов остаётся запланированным до успешной замены.
- [ ] Для каждой задачи хранить активный ключ расписания, токен регистрации и `ScheduledFuture`. Под короткой блокировкой проверить закрытие и равенство ключа, поставить новый callback через существующий асинхронный Spring-планировщик и опубликовать новый ключ с токеном и `ScheduledFuture` только после успешной постановки. `null` от регистрации cron означает отсутствие следующего запуска и считается неуспешной постановкой. После смены активной записи вызвать `cancel(false)` у прежней регистрации.
- [ ] Callback проверяет токен под той же блокировкой, поэтому немедленный первый тик fixed rate дождётся результата постановки. После допуска выполнить обработчик вне блокировки. Fence по токену отбрасывает запоздавшие тики старого расписания. Уже допущенный вызов может завершиться. Для сборщика метрик атомарно проверять токен и занимать слот выполнения под той же блокировкой. Если слот занят, пропустить совпавший тик, освободить слот в `finally` и продолжить по новому расписанию. Очистка workspace использует существующую защиту `OwnedRunWorkspaceRetention`.
- [ ] Срок хранения метрик входит в настройки обработчика. После успешного применения он виден следующему вызову, включая немедленный первый тик нового расписания. Изменение только срока хранения переиспользует активную регистрацию. При одновременной смене интервала и срока хранения применить их вместе. При отказе постановки сохранить прежнюю пару.
- [ ] При закрытии пометить регистрацию закрытой под той же блокировкой и отменить активный `ScheduledFuture`. Запоздавший callback не получает допуск, запоздавшее обновление не ставит расписание. Проверить исключение планировщика, `null` от cron, первый тик до завершения постановки, старый callback после замены, уже выполняющийся замер, повтор того же значения и замену одновременно с закрытием. Для гонок использовать барьеры и управляемые callback.

**Проверка из `backend/`** — после исправления проходят три целевых класса.

```sh
./gradlew :core:test --tests '*ReplaceableJobScheduleTest'
./gradlew :worker:test --tests '*ServerMetricSamplerJobTest'
./gradlew :standalone:test --tests '*RunWorkspaceCleanupJobTest'
```

### Шаг 2 — Применять расписания повторно после временного сбоя

**Файлы**

- Изменить `backend/worker/src/main/java/ru/hgd/sdlc/bootstrap/WorkerSettingsConfiguration.java` и `backend/worker/src/main/java/ru/hgd/sdlc/bootstrap/WorkerSettingsPolling.java`. Использовать существующий однопоточный исполнитель для обеих сверок.
- Изменить `backend/worker/src/main/java/ru/hgd/sdlc/bootstrap/WorkerWorkspacePreparationConfiguration.java`, `backend/worker/src/main/java/ru/hgd/sdlc/bootstrap/WorkerMetricSamplingConfiguration.java` и два класса таймеров из шага 1. Источники значений — `WorkspaceRetentionSettings` и `ServerMetricSettings`.
- Изменить `backend/worker/src/test/java/ru/hgd/sdlc/bootstrap/WorkerSettingsPollingTest.java` и `backend/standalone/src/test/java/ru/hgd/sdlc/bootstrap/WorkerSettingsPostgresTest.java`. Сохранить путь локального события в исторической конфигурации `backend/standalone/src/test/java/ru/hgd/sdlc/bootstrap/HistoricalWorkspacePreparationConfiguration.java`.

**Порядок работы**

- [ ] В управляемом worker, включая standalone с `Managed`, добавить в `WorkerSettingsPolling` независимую сверку таймеров после сверки обязательных настроек. Сверять актуальные настройки в каждой итерации, даже если `WorkerSettingsApplier` уже подтвердил ревизию. Один таймер с ошибкой не мешает применить настройки другого. Повторять на следующем существующем тике. Использовать текущий сигнал `ExecutionSettingsChangedEvent` после коммита для немедленного локального запроса. Для отдельного процесса worker штатный путь — опрос БД. Сохранить объединение запросов и использовать один путь обновления на контекст. Для исторических конфигураций без опроса сохранить `RuntimeSettingsUpdatedEvent` с `AFTER_COMMIT` и `fallbackExecution`.
- [ ] Сохранить первый запуск cron при создании бина и запуск метрик на `ContextRefreshedEvent`. Для каждой задачи сериализовать чтение и применение между стартовой сверкой, периодическим опросом и локальным событием на тех контекстах, где оно используется. Блокировка активной регистрации из шага 1 при чтении БД остаётся свободной. Успешное чтение с отсутствующим ключом даёт действующий default. При временной ошибке чтения, невалидном сохранённом значении или отказе планировщика сохранить последние успешно применённые параметры и записать причину отложенного обновления. Если при запуске ещё нет подтверждённых параметров, отложить соответствующую задачу до успешной сверки. Фиксированный тик удаления старых метрик при запуске ожидает валидного срока хранения. В журнале указывать имя задачи, вид ошибки и активное расписание.
- [ ] В PostgreSQL-сценарии изменить cron и интервал через действующий API настроек. Воспроизвести обновление между контекстами через БД, без прямой публикации события в контекст worker. На первой сверке имитировать сбой чтения cron и отказ планировщика метрик. Проверить старые расписания и доступность worker для назначения Run после подтверждения ревизии. Затем на очередной сверке применить оба сохранённых значения без новой записи и перезапуска, после чего проверить отмену прежних регистраций. Отдельно проверить ветку, в которой один таймер обновился сразу, а другой ждёт повтора.
- [ ] Проверить старт по штатным defaults при отсутствующих ключах, восстановление после ошибки первого чтения, отсутствие обновления после rollback и закрытие однопоточного исполнителя во время постановки следующего опроса. Если `close()` обогнал постановку, обработать `RejectedExecutionException` как штатную остановку лишь при закрытом исполнителе. Сохранить действующие сценарии допуска и повторного применения обязательных настроек.

**Проверка из `backend/`** — целевые тесты проходят, PostgreSQL-сценарий действительно выполняется при доступном Docker.

```sh
./gradlew :worker:test --tests '*WorkerSettingsPollingTest' --tests '*ServerMetricSamplerJobTest'
./gradlew :standalone:test --tests '*RunWorkspaceCleanupJobTest' --tests '*WorkerSettingsPostgresTest'
```

**Условие начала переноса** — после ошибки рабочая регистрация сохраняется, настройки применяются очередным опросом, а подтверждение обязательных настроек и допуск новых Run проходят независимо.

## Часть II. Упростить конфигурацию

### Шаг 3 — Зафиксировать исходные регистрации и добавить реестр

**Файлы**

- Создать `backend/core/src/main/java/ru/hgd/sdlc/bootstrap/scheduling/SystemJobs.java`, `backend/core/src/main/java/ru/hgd/sdlc/bootstrap/scheduling/JobRegistry.java` и `backend/core/src/test/java/ru/hgd/sdlc/bootstrap/scheduling/JobRegistryTest.java`.
- Подключить `JobRegistry` как Spring-бин через `backend/core/src/main/java/ru/hgd/sdlc/bootstrap/CoreModuleConfiguration.java`.
- Расширить `backend/api/src/test/java/ru/hgd/sdlc/bootstrap/api/ApiModuleContextTest.java`, `backend/api/src/test/java/ru/hgd/sdlc/bootstrap/api/ApiV2ModuleContextPostgresTest.java` и `backend/worker/src/test/java/ru/hgd/sdlc/bootstrap/WorkerV2ModuleContextPostgresTest.java`.
- Расширить `backend/standalone/src/test/java/ru/hgd/sdlc/bootstrap/ApiRoleContextTest.java`, `backend/standalone/src/test/java/ru/hgd/sdlc/bootstrap/WorkerRoleContextTest.java` и `backend/standalone/src/test/java/ru/hgd/sdlc/bootstrap/OwnedStandaloneRuntimePostgresTest.java`.

**Порядок работы**

- [ ] До снятия аннотаций зафиксировать полные ожидаемые множества имён в контекстных тестах. Для исходных `@Scheduled` сверить фактические задачи через `ScheduledTaskHolder` и `ScheduledMethodRunnable`. Для программных таймеров использовать существующие регистраторы и тестовые перехваты исполнителей. Проверить `ApiApplication`, `WorkerApplication`, `HgdSdlcApplication` с `standalone`, `api` и `worker`, а также различия действующих тестовых схем. Например, в `HgdSdlcApplication` с `role=api` ожидается один `worker-route-refresh`, а в отдельном `ApiApplication` также работают `api-key-cleanup` и `assistant-chat-expiry`. Проверить условия `RuntimeRole`, `Managed`, `V2Schema` и `hgsdlc.worker.cleanup-enabled=false`.
- [ ] Задать в `SystemJobs` однократное объявление имени, вида расписания, источника и значений по умолчанию, начальной задержки, зоны cron и исполнителя. Группы и существующие Spring-конфигурации точки входа определяют, какие объявления активируются и какими ссылками на методы бинов. Для общей задачи использовать одну привязку на контекст с действующей аннотационной регистрацией этой задачи.
- [ ] В `JobRegistry` разделить сбор привязок и запуск. Проверять множество обычных задач до их запуска. Любую новую привязку проверять на уникальность во всём контексте перед её постановкой, включая привязки к другим исполнителям. Обычные задачи ставить при `ContextRefreshedEvent` своего контекста, с эффективным Spring `TaskScheduler` и текущим `spring.task.scheduling.pool.size=4`. Фазу остальных задач сохранять при их переносе. `@EnableScheduling` сохранить в текущих конфигурациях для автоконфигурации пула и исторических тестовых задач. При `ContextClosedEvent` отменять обычные регистрации, а специализированным владельцам сохранить собственную фазу остановки.
- [ ] В `JobRegistryTest` проверить cron в зоне планировщика, нулевую и заданную начальную задержку, исключение обработчика с последующим успешным тиком, обнаружение дубля между двумя исполнителями, событие своего контекста, повторный refresh, закрытие до первого тика и отсутствие новых запусков после закрытия. В контекстных тестах проверять фактическую постановку callback на нужный исполнитель.

**Проверка из `backend/`** — целевые тесты подтверждают исходную топологию и контракт нового регистратора.

```sh
./gradlew :core:test --tests '*JobRegistryTest'
./gradlew :api:test --tests '*ApiModuleContextTest' --tests '*ApiV2ModuleContextPostgresTest'
./gradlew :worker:test --tests '*WorkerV2ModuleContextPostgresTest'
./gradlew :standalone:test --tests '*ApiRoleContextTest' --tests '*WorkerRoleContextTest' --tests '*OwnedStandaloneRuntimePostgresTest'
```

### Шаг 4 — Перенести 16 задач с `@Scheduled`

- [ ] Начать с `api-key-cleanup`, `assistant-chat-expiry`, `run-schedule-dispatch` и `run-pr-state`. Подключить привязки через существующие импорты в `backend/api/src/main/java/ru/hgd/sdlc/bootstrap/api/ApiModuleConfiguration.java`, `backend/worker/src/main/java/ru/hgd/sdlc/bootstrap/worker/WorkerModuleConfiguration.java` и `backend/standalone/src/main/java/ru/hgd/sdlc/bootstrap/HgdSdlcApplication.java`. Учитывать `backend/core/src/main/java/ru/hgd/sdlc/bootstrap/AssistantConversationConfiguration.java`, `backend/worker/src/main/java/ru/hgd/sdlc/bootstrap/WorkerScheduleDispatchConfiguration.java` и фильтр роли standalone. Для календаря сохранить и путь импорта в отдельном worker, и действующий путь standalone.
- [ ] Каждую аннотацию снять в том же изменении, в котором добавлена привязка. В `JobRegistry` передавать ссылки на методы существующих бинов, включая транзакционную очистку чатов. Для методов с пакетной видимостью использовать ближайшую конфигурацию или открыть минимальный метод обработчика.
- [ ] Проверить два последовательных запуска очистки чатов в `HH:11` и очистку ключей в `03:00` в зоне планировщика. Для календаря проверить оба значения `15 с / 10 с`, явное переопределение `RUN_SCHEDULE_DISPATCH_*`, основной ключ поверх вложенного `runtime.schedule.*`, вложенный ключ без основного и `3600000` мс из `backend/standalone/src/test/resources/application-test.yml`. При сохранении `backend/app-resources/application.yml` основной ключ уже получает значение из env либо default. Для PR проверить `30 с / 20 с` и явный override. Сохранить поддержку единиц исходных свойств, включая `PT30S` и числовые миллисекунды.
- [ ] Перенести остальные задачи группами по инвентарю. Для benchmark проверить разные имена dispatch и gate dispatch при общих ключах. Для ACP сохранить различие между задачами с немедленным первым тиком и `60 с / 60 с`. Для workspace-очереди проверить роль владельца и выключенную регистрацию. Для удаления старых метрик сохранить проверку лидерства. Переключить проверки множеств из шага 3 на фактические регистрации `JobRegistry` и сверить их с исходными ожиданиями.

**Проверка из `backend/`** — после каждой группы запустить соответствующие контекстные тесты из шага 3. Дополнительно проверить обработчики и исторические таймеры.

```sh
./gradlew :worker:test --tests '*ServerMetricSamplerJobTest'
./gradlew :standalone:test --tests '*RunScheduleRuntimeIntegrationTest' --tests '*PublicationPrPollServiceTest' \
  --tests '*ExternalAdapterConfigServiceSecretLifecycleTest' --tests '*WorkerBenchmarkReportPostgresTest' \
  --tests '*BenchmarkLegacyTimersTest' --tests '*WorkerWorkspaceCleanupExecutorTest'
```

### Шаг 5 — Перенести 2 динамических расписания и 9 инфраструктурных объявлений

**Файлы**

- `backend/core/src/main/java/ru/hgd/sdlc/bootstrap/scheduling/SystemJobs.java` и `backend/core/src/main/java/ru/hgd/sdlc/bootstrap/scheduling/JobRegistry.java`.
- Для динамических задач — классы таймеров и конфигурации из шагов 1 и 2. Существующий `ReplaceableJobSchedule` продолжает управлять одним активным `ScheduledFuture` на задачу.
- Для инфраструктуры — `backend/worker/src/main/java/ru/hgd/sdlc/bootstrap/WorkerRuntimeSchedule.java`, `backend/worker/src/main/java/ru/hgd/sdlc/bootstrap/WorkerRuntimeTimersConfiguration.java`, `backend/core/src/main/java/ru/hgd/sdlc/application/execution/service/WorkerScheduleTimers.java` и `backend/api/src/main/java/ru/hgd/sdlc/bootstrap/WorkerOwnerReadConfiguration.java`.
- Для специализированных циклов — `backend/worker/src/main/java/ru/hgd/sdlc/bootstrap/WorkerSettingsPolling.java`, `WorkerSettingsConfiguration.java`, `WorkerModelDiscovery.java` и `WorkerModelCatalogConfiguration.java` в том же пакете.

**Порядок работы**

- [ ] Зарегистрировать `run-workspace-retention` и `server-metric-sample` по объявлениям из `SystemJobs`. Оставить постановку и замену `ScheduledFuture` за механизмом из шага 1. Сохранить отдельные фазы первого запуска и сверку из шага 2, включая историческую тестовую конфигурацию. Реестр учитывает имя и действующее расписание. В тесте повторить отказ и восстановление уже через эти привязки.
- [ ] Перенести семь объявлений runtime. `WorkerRuntimeSchedule` использует прежний пул `owned-worker-timer-*` из четырёх потоков. Для heartbeat, поиска просроченного heartbeat, Run, failure snapshot и refresh маршрутов сохранить немедленный первый вызов и следующее время `lastCompletion + interval`, прочитанное из БД после завершения. Отдельно сохранить порог `runtime.worker.heartbeat-stale-after`, используемый обработчиком. Для External Gate при конфигурации вычислить минимум двух Spring-свойств `runtime.external-gate.dispatch-interval-ms` и `runtime.external-gate.poll-interval-ms`. После старта этот fixed delay использует рассчитанное значение. Для `worker-operator-shutdown` сохранить fixed delay в одну секунду и обработку уже завершающего работу worker. Пул уничтожается после обработки события закрытия контекста и начала drain.
- [ ] Использовать одно объявление `worker-route-refresh` и две привязки. Worker использует `owned-worker-timer-*`, роль API использует отдельный однопоточный исполнитель из `WorkerOwnerReadConfiguration`. `ApplicationRoleContextTest` должен увидеть обновлённый маршрут после временного сбоя чтения реестра, даже без HTTP-трафика.
- [ ] Передать объявления `worker-settings-poll` и `worker-model-discovery` их существующим циклам. У первого сохранить локальный запрос после коммита, объединение запросов, сверку расписаний и постановку следующего тика после завершения. У второго сохранить первый вызов при инициализации бина, fixed delay в одну секунду и проверку готовности worker. Их однопоточные исполнители и отмена принадлежат этим циклам. Проверить, что закрытие реестра не меняет порядок drain и остановки исполнителей.

**Проверка из `backend/`** — повторить проверки части I. Проверить исполнители, немедленный первый тик, перечитывание интервалов, продолжение после сбоя маршрутов и отмену при закрытии. Оба класса `WorkerRuntimeScheduleTest` должны выполниться.

```sh
./gradlew :worker:test --tests '*WorkerRuntimeScheduleTest' --tests '*WorkerSettingsPollingTest'
./gradlew :standalone:test --tests '*ApplicationRoleContextTest' --tests '*WorkerRuntimeCompositionTest' \
  --tests '*WorkerRuntimeFenceLifecycleTest' --tests '*WorkerModelCatalogPostgresTest'
```

Операторскую остановку с активным Run проверить методом `OwnedLinuxSupervisorStopPostgresTest.operatorShutdownReapsTheDetachedTreeAndRetiresTheEmbeddedWorker` в Linux CI. Запустить команду из [сценария CI с нативным supervisor и PostgreSQL](../../../../.gitverse/workflows/ci.yml#L208). Успешный сценарий подтверждает запись завершения операторской остановки, остановку дерева процессов и отказ последующего heartbeat. Docker сам по себе этих предпосылок не обеспечивает.

### Шаг 6 — Проверить привязки в кластере и диагностику

**Файлы** — `backend/core/src/main/java/ru/hgd/sdlc/bootstrap/scheduling/JobRegistry.java`, `backend/standalone/src/test/java/ru/hgd/sdlc/runtime/RuntimeArchitectureTest.java`, `backend/standalone/src/test/java/ru/hgd/sdlc/runtime/RunScheduleLeadershipPostgresTest.java` и контекстные тесты из шага 3.

- [ ] Добавить PostgreSQL-сценарий с двумя независимо запущенными `WorkerApplication` на одной БД, с разными ID, workspace и endpoint. Использовать конфигурацию запуска и process fixture из `WorkerV2ModuleContextPostgresTest` как образец. Задать короткий интервал диспетчера поверх тестового профиля, явно дождаться готовности обоих worker и определить лидера. Создать due-окно `QUEUE_ONE` при блокирующем Run и дождаться его сохранения в `pending_fire_at` по фоновому тику. Перевести лидера в drain, дождаться вступления второго worker, завершить блокирующий Run и дождаться одного Run с исходным `scheduled_for`. Проверить, что `pending_fire_at` очищен, а следующие тики не создают дубль. Тест управляет состоянием и ожидает результат работы таймера. Сохранить существующий транзакционный тест с прямыми вызовами как отдельную проверку бизнес-логики.
- [ ] В `RuntimeArchitectureTest` проверить отсутствие производственных `@Scheduled` на перенесённых методах и зависимости `SystemJobs` и `JobRegistry` в пределах `core`. Исторические аннотации из тестовых исходников остаются доступны их контекстам. Во всех точках входа сверить ожидаемые имена, число регистраций, исполнитель и настройки.
- [ ] В журнале регистрации и замены указывать имя, роль, исполнитель и эффективный триггер. Для триггера с перечитыванием БД указывать ключ и фактически использованное значение при его изменении, включая переход на default. Лог завершения вызова показывает его длительность, а лог исключения — сбой, дошедший до планировщика. Частые успешные тики писать на низком уровне. Бизнес-результат, в том числе пропуск из-за владения или готовности, определяет обработчик.

**Проверка из `backend/`** — целевые тесты и полный backend-прогон.

```sh
./gradlew :api:test --tests '*ApiModuleContextTest' --tests '*ApiV2ModuleContextPostgresTest'
./gradlew :worker:test --tests '*WorkerV2ModuleContextPostgresTest' --tests '*WorkerRuntimeScheduleTest' \
  --tests '*WorkerSettingsPollingTest' --tests '*ServerMetricSamplerJobTest'
./gradlew :standalone:test --tests '*ApplicationRoleContextTest' --tests '*ApiRoleContextTest' \
  --tests '*WorkerRoleContextTest' --tests '*OwnedStandaloneRuntimePostgresTest' \
  --tests '*RunScheduleRuntimeIntegrationTest' --tests '*RunScheduleLeadershipPostgresTest' \
  --tests '*WorkerSettingsPostgresTest' --tests '*WorkerBenchmarkReportPostgresTest' \
  --tests '*WorkerModelCatalogPostgresTest' --tests '*RuntimeArchitectureTest'
./gradlew test
```

Отдельно зафиксировать исполнение сценариев PostgreSQL и Linux supervisor. Пропущенный Testcontainers-тест или Linux-сценарий не подтверждает кластерное поведение.

## Инвентарь объявлений

Пути обработчиков приведены относительно `backend/<модуль>/src/main/java/ru/hgd/sdlc/`. Для обычного fixed delay первое число обозначает интервал, второе — начальную задержку. Пометка «общий Spring-пул» относится к задачам в контекстах, где их регистрация действует по матрице шага 3.

| Имя | Обработчик или владелец цикла | Расписание и источник | Привязка и исполнитель |
| --- | --- | --- | --- |
| `api-key-cleanup` | `api` · `application/auth/ApiKeyCleanupJob.java` · `cleanupExpiredRevokedKeys` | `0 0 3 * * *` | API и совмещённый standalone · общий Spring-пул |
| `assistant-chat-expiry` | `core` · `application/assistant/service/AssistantChatService.java` · `sweepExpiredConversations` | `0 11 * * * *` | контексты с текущим таймером чатов · общий Spring-пул |
| `run-schedule-dispatch` | `worker` · `application/execution/service/RunScheduleDispatchJob.java` · `dispatchDueSchedules` | `runtime.scheduler.run-schedules.dispatch-{interval,initial-delay}-ms`, вложенный `runtime.schedule.dispatch-{interval,initial-delay}-ms`, 15 с / 10 с | действующие привязки календаря worker и standalone · общий Spring-пул |
| `run-pr-state` | `worker` · `application/execution/service/RunPrStateService.java` · `pollAwaitingMergeRuns` | `runtime.pr-state-poll-{interval,initial-delay}-ms`, 30 с / 20 с | `WorkerRunWorkspaceConfiguration` · общий Spring-пул |
| `publication-pr-poll` | `worker` · `application/publication/PublicationPrPollService.java` · `pollPrMergeStatus` | `publication.pr-poll-{interval,initial-delay}-ms`, 60 с / 15 с | конфигурация публикаций worker и standalone · общий Spring-пул |
| `external-adapter-secret-cleanup` | `worker` · `application/externalgate/service/ExternalAdapterSecretCleanupJob.java` · `retryPending` | `runtime.external-gate.secret-cleanup-{interval,initial-delay}-ms`, 300 с / 300 с | worker и standalone · общий Spring-пул |
| `benchmark-dispatch` | `worker` · `application/benchmark/OwnedBenchmarkDispatcher.java` · `tick` | `benchmark.dispatch-{interval,initial-delay}-ms`, 5 с / 15 с | benchmark V2 · общий Spring-пул |
| `benchmark-gate-dispatch` | `worker` · `application/benchmark/OwnedBenchmarkGateDispatch.java` · `tick` | `benchmark.dispatch-{interval,initial-delay}-ms`, 5 с / 15 с | benchmark V2 · общий Spring-пул |
| `benchmark-evidence` | `worker` · `application/benchmark/OwnedBenchmarkEvidenceService.java` · `collectPending` | `benchmark.evidence-{interval,initial-delay}-ms`, 10 с / 18 с | benchmark V2 · общий Spring-пул |
| `benchmark-judge` | `worker` · `application/benchmark/OwnedBenchmarkJudge.java` · `tick` | `benchmark.judge-{interval,initial-delay}-ms`, 10 с / 22 с | benchmark V2 · общий Spring-пул |
| `benchmark-report` | `worker` · `bootstrap/WorkerBenchmarkReportTimer.java` · `publish` | `benchmark.comparison-{interval,initial-delay}-ms`, 10 с / 25 с | `WorkerBenchmarkReportConfiguration` · общий Spring-пул |
| `acp-process-sweep` | `worker` · `adapters/plugin/agent/acp/AcpProcessSweeper.java` · `sweepStaleProcesses` | 60 с / 0 с | `WorkerRuntimeTimersConfiguration` · общий Spring-пул |
| `acp-deferred-cleanup` | `worker` · `adapters/plugin/agent/acp/AcpProcessLauncher.java` · `retryDeferredCleanup` | 60 с / 60 с | runtime с launcher · общий Spring-пул |
| `assistant-acp-session-sweep` | `worker` · `adapters/plugin/assistant/AssistantAcpSessionStore.java` · `sweepIdleAssistantSessions` | 60 с / 0 с | runtime с assistant-сессиями · общий Spring-пул |
| `workspace-cleanup-queue` | `worker` · `adapters/plugin/shared/WorkerWorkspaceCleanupExecutor.java` · `poll` | `hgsdlc.worker.cleanup-poll-interval`, `PT30S` / 0 с | `WorkerWorkspaceCleanupConfiguration` и `hgsdlc.worker.cleanup-enabled` · общий Spring-пул |
| `worker-metric-prune` | `worker` · `application/serverstate/service/ServerMetricSamplerJob.java` · `pruneWorkerSamples` | 60 с / 60 с | `WorkerMetricSamplingConfiguration` · общий Spring-пул |
| `run-workspace-retention` | `worker` · `application/execution/service/RunWorkspaceCleanupJob.java` · `cleanupWorkspaces` | `runtime.workspace_cleanup_cron` из БД, `0 0 * * * *`, зона планировщика | `WorkerWorkspacePreparationConfiguration` и историческая конфигурация очистки · общий Spring-пул |
| `server-metric-sample` | `worker` · `application/serverstate/service/ServerMetricSamplerJob.java` · `tick` | fixed rate `runtime.server_metric_interval_seconds` из БД, 10 с, первый тик сразу | `WorkerMetricSamplingConfiguration` · общий Spring-пул |
| `worker-heartbeat` | `worker` · `application/execution/service/WorkerRegistrationSession.java` · `heartbeat` | `runtime.worker.heartbeat-interval` из БД, 60 с | Managed · `owned-worker-timer-*` |
| `worker-stale-heartbeat-sweep` | `worker` · `bootstrap/WorkerRuntimeSchedule.java` · `sweepStaleHeartbeats` | `runtime.worker.heartbeat-interval` из БД, 60 с | Managed · `owned-worker-timer-*` |
| `worker-run-queue` | `worker` · `application/execution/service/OwnedRunDispatcher.java` · `poll` | `runtime.worker.queue-poll-interval` из БД, 30 с | Managed · `owned-worker-timer-*` |
| `worker-external-gate-queue` | `worker` · `application/execution/service/OwnedRunDispatcher.java` · `pollExternalGates` | минимум `runtime.external-gate.{dispatch,poll}-interval-ms`, 5 с / 0 с | Managed · `owned-worker-timer-*` |
| `worker-operator-shutdown` | `worker` · `bootstrap/WorkerRuntimeLifecycle.java` · `pollOperatorShutdown` | 1 с / 0 с | Managed · `owned-worker-timer-*` |
| `worker-failure-snapshot-recovery` | `worker` · `application/execution/service/FailureSnapshotOwnerRecovery.java` · `recover` | `runtime.worker.queue-poll-interval` из БД, 30 с | Managed · `owned-worker-timer-*` |
| `worker-route-refresh` | `core` · `application/execution/service/WorkerScheduleTimers.java` · `refreshRoutes` | `runtime.worker.registry-refresh-interval` из БД, 60 с | Managed · `owned-worker-timer-*` или API · отдельный однопоточный исполнитель |
| `worker-settings-poll` | `worker` · `bootstrap/WorkerSettingsPolling.java` · `poll` | `runtime.worker.settings-poll-interval` из БД, затем `hgsdlc.worker.settings-poll-interval`, 60 с | Managed · `owned-worker-settings-*` |
| `worker-model-discovery` | `worker` · `bootstrap/WorkerModelDiscovery.java` · `poll` | 1 с / 0 с | `WorkerModelCatalogConfiguration` · `worker-model-discovery` |

## Критерии готовности

- [ ] Сбой чтения или регистрации сохраняет последнее действующее расписание. Следующая сверка worker применяет настройку после восстановления. Обязательные настройки и назначение Run проверены независимо от сбоя таймера.
- [ ] Замена сохраняет немедленный первый тик, предотвращает параллельный замер из старой и новой регистраций и корректно останавливается при закрытии контекста.
- [ ] У всех 27 объявлений один источник в `SystemJobs`. Фактические имена, условия, расписания и исполнители соответствуют матрице точек входа. Каждый положенный таймер зарегистрирован один раз.
- [ ] В кластере смена лидера сохраняет исходный срок и создаёт один Run на окно. Refresh маршрутов восстанавливается после временного отказа. Операторская остановка завершается в действующей фазе worker.
- [ ] Диагностика показывает эффективное расписание, отложенное обновление и последующее применение. Целевые контекстные и PostgreSQL-тесты, проверка Linux supervisor и полный `./gradlew test` подтверждены выполненными прогонами.
