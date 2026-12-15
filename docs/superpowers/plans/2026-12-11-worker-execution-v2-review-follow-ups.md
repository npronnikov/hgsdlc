# План реализации доработок Worker Execution v2

> Реализовать по шагам с проверкой на каждом этапе. Для выполнения плана подходят `executing-plans` и `subagent-driven-development`.

**Цель** — защитить открытые PR каталога при смене SCM, завершать бенчмарки при архивации проекта и дать оператору штатно остановить выбранный воркер.

**Архитектура** — решения о допуске принимаются в транзакциях PostgreSQL. API и воркер обмениваются состоянием через БД. Для остановки Run используется существующий протокол Stop с подтверждением выхода процессов.

**Стек** — Java 21, Spring Boot, PostgreSQL, Liquibase, React, TypeScript, JUnit 5, Testcontainers и Vitest.

## Краткое резюме

Пункты 1 и 2 можно реализовать независимо. Пункт 3 использует из пункта 2 завершение бенчмарка после перехода всех кейсов в конечные статусы. Самый рискованный шаг — сохранение работающего Stop между `DRAINING` и выключением исполнителя.

## Архитектурные решения

- **Каталог.** Запрет применяется к смене назначения публикации, пока платформа ведёт открытый PR или ещё выясняет исход его создания. К назначению относятся текущий SCM-провайдер, его API-адрес, репозиторий и целевая ветка каталога. Сохранённая привязка `CatalogPrTarget` продолжает определять источник опроса существующего PR.
- **Бенчмарк.** Создание любого нового Run требует активного проекта. Архивация завершает ожидающие кейсы без созданного Run с причиной `PROJECT_ARCHIVED`. Кейсы с Run завершают исполнение и оценку. Бенчмарк становится терминальным вместе с последним кейсом и отображает причину отмены.
- **Воркер.** Кнопка останавливает исполнитель выбранного поколения. Подтверждение выхода включает завершение Stop и проверку процессов. В `standalone` API продолжает работать. В Kubernetes штатное выключение исполнителя оставляет контейнер доступным для проверки состояния, а удалением или перезапуском Pod управляет развёртывание.

## Шаги реализации

### Шаг 1 — Защитить назначение PR каталога (medium)

**Зависимости** — текущие статусы публикации, сохранённый `CatalogPrTarget` и блокировка строки `_internal.settings_revision`.

**Файлы**

- Изменить транзакцию сохранения настроек и операции изменения и удаления провайдера. [RuntimeSettingsAssembler.java](../../../backend/src/main/java/ru/hgd/sdlc/application/settings/RuntimeSettingsAssembler.java#L398) · [ScmProviderConfigService.java](../../../backend/src/main/java/ru/hgd/sdlc/application/settings/ScmProviderConfigService.java#L94)
- Переиспользовать проверку незавершённых публикаций и синхронизировать допуск публикации с изменением настроек. [CatalogMirrorCleanup.java](../../../backend/src/main/java/ru/hgd/sdlc/application/settings/CatalogMirrorCleanup.java#L53) · [CatalogMirrorCleanupStoreImpl.java](../../../backend/src/main/java/ru/hgd/sdlc/adapters/persistence/execution/CatalogMirrorCleanupStoreImpl.java#L48) · [SystemSettingStore.java](../../../backend/src/main/java/ru/hgd/sdlc/application/settings/SystemSettingStore.java#L527) · [PublicationTxService.java](../../../backend/src/main/java/ru/hgd/sdlc/application/publication/PublicationTxService.java#L455)
- Передать конфликт в настройки каталога и SCM-провайдера. [GlobalExceptionHandler.java](../../../backend/core/src/main/java/ru/hgd/sdlc/adapters/http/GlobalExceptionHandler.java#L81) · [useSettings.tsx](../../../frontend/src/domains/platform/settings/hooks/useSettings.tsx#L214) · [SettingsPage.tsx](../../../frontend/src/domains/platform/settings/ui/SettingsPage.tsx)

- [ ] Зафиксировать сценарий PostgreSQL, в котором PR из старой записи без `CatalogPrTarget` открыт, а изменение SCM сейчас проходит. Добавить сценарий для новой привязки и проверки удаления или изменения API-адреса выбранного провайдера. После merge и после подтверждённого закрытия PR настройки успешно меняются.
- [ ] В транзакциях редактирования сравнивать фактическое текущее и запрошенное назначение после нормализации. Проверять блокировку до записи настроек, изменения ревизии и постановки очистки зеркала. Сохранение того же назначения, изменение имени провайдера, ротация его токена и редактирование несвязанных провайдеров проходят обычным путём.
- [ ] В `startSkillPublish`, `startSubagentPublish` и `startFlowPublish` для публикации уровня организации взять ту же блокировку строки ревизии перед переходом запроса в `PUBLISHING`. Сохранить резервирование в job с шагом `catalog_prepare` в той же короткой транзакции. Чтение назначения и Git/SCM выполняются после commit. Публикация уровня команды через БД использует собственный путь.
- [ ] В проверке смены SCM учитывать актуальную попытку публикации. Защищены ожидающий PR с сохранённым URL, `RUNNING` с `catalog_prepare` или текущими Git-шагами и незавершённое создание PR, которое штатная сверка ещё может подтвердить. Переиспользовать признаки `hasUnresolvedPublication`. Проверить, что подтверждённое закрытие PR и ошибка до запроса на его создание освобождают смену после записи конечного результата. Отдельно проверить оба порядка гонки между транзакцией смены и началом публикации. При победе смены новая публикация берёт новое назначение. При победе публикации смена получает конфликт.
- [ ] Возвращать HTTP 409 с кодом `catalog_pr_pending` и сообщением «Завершите или закройте открытые PR каталога и дождитесь обновления их статусов». Локализовать сообщение на русском и английском. При конфликте проверить прежние настройки и ревизию, а также отсутствие новой задачи очистки. Для уже зависших записей описать адресную сверку по сохранённому URL и исходной ветке. Если назначение успело измениться, подтверждённое исходное назначение восстанавливают до включения защиты. [ru.json](../../../frontend/src/shared/i18n/locales/ru.json) · [en.json](../../../frontend/src/shared/i18n/locales/en.json)

**Проверка** — расширить [CatalogMirrorCleanupProducerPostgresTest](../../../backend/src/test/java/ru/hgd/sdlc/bootstrap/CatalogMirrorCleanupProducerPostgresTest.java), [SettingsControllerTest](../../../backend/src/test/java/ru/hgd/sdlc/adapters/rest/settings/SettingsControllerTest.java) и [useSettings.test.tsx](../../../frontend/src/domains/platform/settings/hooks/useSettings.test.tsx). Сохранить проверку опроса по привязке в [PublicationPrPollServiceTest](../../../backend/src/test/java/ru/hgd/sdlc/application/publication/PublicationPrPollServiceTest.java#L53).

```bash
(cd backend && ./gradlew test --tests '*CatalogMirrorCleanupProducerPostgresTest' --tests '*SettingsControllerTest' --tests '*PublicationPrPollServiceTest')
(cd frontend && npm test -- src/domains/platform/settings/hooks/useSettings.test.tsx)
```

### Шаг 2 — Завершать бенчмарк при архивации проекта (medium)

**Зависимости** — проект с `ARCHIVED`, существующее закрытие кейсов и подсчёт состояния родительского запуска.

**Файлы**

- Проверять состояние проекта при запуске бенчмарка, при подготовке Run и в транзакции его создания. [BenchmarkDefinitionService.java](../../../backend/src/main/java/ru/hgd/sdlc/application/benchmark/BenchmarkDefinitionService.java#L101) · [BenchmarkRunService.java](../../../backend/src/main/java/ru/hgd/sdlc/application/benchmark/BenchmarkRunService.java#L218) · [RunLifecycleService.java](../../../backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunLifecycleService.java#L150) · [RunCreationGuard.java](../../../backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunCreationGuard.java#L31)
- Обработать результат в диспетчере и вывести причину в отчёте. [OwnedBenchmarkDispatcher.java](../../../backend/src/main/java/ru/hgd/sdlc/application/benchmark/OwnedBenchmarkDispatcher.java#L76) · [OwnedBenchmarkDispatchRepository.java](../../../backend/src/main/java/ru/hgd/sdlc/application/benchmark/OwnedBenchmarkDispatchRepository.java#L60) · [BenchmarkRunPage.tsx](../../../frontend/src/domains/benchmark/ui/BenchmarkRunPage.tsx)

- [ ] Добавить регрессии в [WorkerBenchmarkPostgresTest](../../../backend/src/test/java/ru/hgd/sdlc/application/benchmark/WorkerBenchmarkPostgresTest.java). Покрыть бенчмарк с кейсами на двух воркерах, архивацию до первой попытки создать Run, архивацию между подготовкой и сохранением Run, а также повтор подготовки уже созданного Run после истечения аренды.
- [ ] Ввести `ProjectArchivedException extends ValidationException` с причиной `PROJECT_ARCHIVED`. Выдать её из `RunLifecycleService.prepareRun` и транзакционного `RunCreationGuard`. При новом старте бенчмарка проверить проект внутри транзакции записи до создания кейсов. Соблюсти порядок блокировок `project → worker → benchmark → case`. Проверку проекта поставить перед блокировкой владельцев в `launchLocked`. При архивном проекте API отклоняет запуск до появления записи `RUNNING`.
- [ ] В `claim` под блокировками перечитать связанный Run. Проверка `ACTIVE` применяется в ветке создания нового Run. Если кандидат уже создан, восстановить его подготовку с действующей арендой воркера. Для отказа из предварительной проверки и для отказа из `claim` диспетчер вызывает одну транзакционную операцию `cancelUnstartedCasesForArchivedProject(benchmarkRunId, projectId, owner)`.
- [ ] В этой операции повторно проверить `ARCHIVED` по заблокированной строке проекта, актуальность поколения воркера и статус родителя. Отменить ожидающие кейсы всего бенчмарка на всех воркерах, у которых отсутствуют и `candidate_run_id`, и `candidate_run_uuid`. Записать `CANCELLED`, `error_code = 'PROJECT_ARCHIVED'`, причину, время завершения и снять аренду. Вызвать `finishParentIfTerminal` в той же транзакции с условием `b.status = 'RUNNING'`, чтобы повторы сохраняли время и версию уже завершённого бенчмарка. Если проект восстановлен к моменту транзакции, очередной опрос продолжит подготовку.

```sql
UPDATE benchmark_run_cases
SET status = 'CANCELLED', error_code = 'PROJECT_ARCHIVED',
    error_message = 'Project was archived', finished_at = clock_timestamp(),
    dispatch_token = NULL, dispatch_lease_until = NULL, resource_version = resource_version + 1
WHERE benchmark_run_id = :benchmarkRunId AND status = 'PENDING'
  AND candidate_run_id IS NULL AND candidate_run_uuid IS NULL
```

- [ ] Оставить кейсы с созданным Run в их жизненном цикле через сбор материалов и Judge. Пока такие кейсы выполняются, родитель имеет `RUNNING`. После последнего кейса все отменённые дают `CANCELLED`, а смешанные результаты дают `COMPLETED` и стандартный отчёт по выполненным кейсам. В отчёте сформировать общую локализованную причину из сохранённых `errorCode` кейсов. Показать её и во время завершения остальных кейсов, и в конечном состоянии.
- [ ] Обработать `JsonProcessingException` при чтении замороженной конфигурации в `OwnedBenchmarkDispatcher.prepare`. В этом случае закрыть только затронутый кейс без Run как `FAILED` с `PREPARATION_FAILED` через те же блокировки поколения и родителя и запустить пересчёт. Временная недоступность воркера откладывает попытку. Для уже созданного Run проверить путь ошибки подготовки через `failPreparation`. Запросы для PostgreSQL и H2 используют действующий выбор часов БД и блокировок. [RuntimePersistenceDialect.java](../../../backend/src/main/java/ru/hgd/sdlc/adapters/persistence/RuntimePersistenceDialect.java)

**Проверка** — для полностью отменённого бенчмарка нет новых Run, причина видна в карточке. Для смешанного набора работающий кейс проходит оценку, отчёт появляется, результаты сохранены. Повтор, восстановление проекта во время гонки и устаревшее поколение проверяются отдельно. Добавить оба итоговых состояния в [BenchmarkRunPage.test.tsx](../../../frontend/src/domains/benchmark/ui/BenchmarkRunPage.test.tsx).

```bash
(cd backend && ./gradlew test --tests '*WorkerBenchmarkPostgresTest' --tests '*WorkerBenchmarkReportPostgresTest' --tests '*RunLifecycleServiceTest')
(cd frontend && npm test -- src/domains/benchmark/ui/BenchmarkRunPage.test.tsx)
```

### Шаг 3 — Добавить штатный выход воркера (high)

**Зависимости** — `finishParentIfTerminal` из шага 2, существующий Stop и проверка завершения процессов воркера.

#### 3.1 Запрос оператора и состояние в БД

- [ ] Создать `backend/src/main/resources/db/changelog/144-worker-operator-shutdown.sql` с nullable-полями `operator_shutdown_requested_at`, `operator_shutdown_requested_by`, `operator_shutdown_completed_at` и `platform_shutdown_started_at` в `run_workers`. Подключить после создания таблицы в DB2 и в тестовой схеме. Проверить обновление существующей DB2 и пустую БД на PostgreSQL, а также старт тестовой H2. Пустые поля означают регистрацию без команды оператора. Использовать текущий режим `WorkerExecutionMode.V2Schema`. [Changelog DB2](../../../backend/src/main/resources/db/changelog/db.changelog-worker-execution-v2.yaml) · [Тестовый changelog](../../../backend/src/test/resources/db/changelog/test-worker-execution-v2-schema.yaml)
- [ ] Добавить `POST /api/runtime/server-state/workers/shutdown` с `worker_id` и `incarnation_id` и правом платформенного оператора. Записывать команду атомарно для текущего поколения. Она ставит `DRAINING`, снимает право лидера расписаний и сохраняет первого инициатора. Ответ `202` подтверждает приём, в том числе при повторе для того же поколения. `404` означает отсутствующего воркера, `409` — устаревшее поколение или недоступное для остановки состояние. Маршрут `/drain` используется для вывода из назначения при плановых работах, кнопка вызывает `/shutdown`. [WorkerDrainController.java](../../../backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/WorkerDrainController.java#L25) · [WorkerRegistryRepository.java](../../../backend/src/main/java/ru/hgd/sdlc/application/execution/port/out/WorkerRegistryRepository.java) · [WorkerRegistryRepositoryImpl.java](../../../backend/src/main/java/ru/hgd/sdlc/adapters/persistence/execution/WorkerRegistryRepositoryImpl.java#L143)
- [ ] Проверить на двух воркерах гонку между назначением и командой выхода. Назначение, получившее блокировку раньше, попадает в перечень на Stop. После фиксации `DRAINING` новые назначения идут на другие `READY`-воркеры. Для существующего каталога воркеров отдавать признаки `state` и `shutdown_state` со значениями `STOPPING` и `STOPPED` для команды оператора. `STOPPED` определяется подтверждённым завершением в БД, включая случаи, когда heartbeat уже отсутствует. [RuntimeController.java](../../../backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RuntimeController.java#L411) · [WorkerMetricSampleRepositoryImpl.java](../../../backend/src/main/java/ru/hgd/sdlc/adapters/persistence/serverstate/WorkerMetricSampleRepositoryImpl.java#L33)

#### 3.2 Штатный Stop и выключение исполнителя

- [ ] Через существующий опрос воркера читать команду по своему поколению. Добавить обработку в [WorkerRuntimeSchedule.java](../../../backend/src/main/java/ru/hgd/sdlc/application/execution/service/WorkerRuntimeSchedule.java#L45) и подключить её в [WorkerRuntimeConfiguration.java](../../../backend/src/main/java/ru/hgd/sdlc/bootstrap/WorkerRuntimeConfiguration.java#L142). Локальная сессия закрывает допуск к новому исполнению и оставляет heartbeat, доступ для Stop и его отдельный control executor. `OwnedRunDispatcher` умеет направлять `STOPPING` в управление процессами до проверки обычного допуска. [WorkerRegistrationSession.java](../../../backend/src/main/java/ru/hgd/sdlc/application/execution/service/WorkerRegistrationSession.java#L121) · [OwnedRunDispatcher.java](../../../backend/src/main/java/ru/hgd/sdlc/application/execution/service/OwnedRunDispatcher.java#L101)
- [ ] Страницами брать `RunStatus.activeStatuses()` только выбранного воркера, включая очередь, гейты и публикацию, и вызывать штатный `OwnedRunStopService` для каждого. Обычный Stop и команда оператора используют одну запись `STOPPING` и одну финализацию. В транзакции запроса Stop записать `WORKER_OPERATOR_SHUTDOWN` и причину «Воркер остановлен оператором» в существующие поля причины у Run, а в аудите зафиксировать и инициатора. При повторе продолжать существующий Stop с его первоначальной причиной. При остановке публикации сохранить зафиксированные результаты удалённых операций, в том числе при гонке с завершением. [OwnedRunStopService.java](../../../backend/src/main/java/ru/hgd/sdlc/application/execution/service/OwnedRunStopService.java#L34) · [RunStateTxService.java](../../../backend/src/main/java/ru/hgd/sdlc/application/execution/RunStateTxService.java#L339) · [OwnedRunStopHandler.java](../../../backend/src/main/java/ru/hgd/sdlc/application/execution/service/OwnedRunStopHandler.java#L59)
- [ ] Закрыть незавершённые benchmark-кейсы только этого воркера. Связанный активный Run сначала проходит Stop. Для этапов evidence и Judge остановить работу по идентификатору кейса и дождаться подтверждения выхода. Под проверкой поколения, родительской строки, статуса и аренды записать `CANCELLED` с той же причиной, завершить незакрытую попытку Judge как `INTERRUPTED`, снять аренду и пересчитать родителя. Запретить позднему результату checkout, evidence или Judge переписать исход. Кейсы других воркеров продолжают выполняться, ранее оценённые кейсы входят в итоговый отчёт. [OwnedBenchmarkDispatchRepository.java](../../../backend/src/main/java/ru/hgd/sdlc/application/benchmark/OwnedBenchmarkDispatchRepository.java#L215) · [OwnedBenchmarkEvidenceService.java](../../../backend/src/main/java/ru/hgd/sdlc/application/benchmark/OwnedBenchmarkEvidenceService.java#L109) · [OwnedBenchmarkJudge.java](../../../backend/src/main/java/ru/hgd/sdlc/application/benchmark/OwnedBenchmarkJudge.java#L73)
- [ ] После завершения Stop и кейсов подтвердить выход управляемых процессов и завершение операций записи. Использовать текущую проверку билетов процессов и журнал поколений Linux supervisor. Для standalone macOS и Linux cgroup использовать подтверждение платформенного адаптера. Записать `operator_shutdown_completed_at`, `state = 'UNREACHABLE'` и `capacity = 0` одной транзакцией с проверкой поколения. По отметке завершения API показывает `STOPPED` и исключает это поколение из маршрутизации. Локальная сессия завершает heartbeat, а SQL heartbeat допускает восстановление доступности только записи без отметки завершения. Штатный внешний перезапуск создаёт новое поколение после проверки workspace и сбрасывает завершённую команду. [WorkerRuntimeLifecycle.java](../../../backend/src/main/java/ru/hgd/sdlc/bootstrap/WorkerRuntimeLifecycle.java#L118) · [WorkerRunProcesses.java](../../../backend/worker/src/main/java/ru/hgd/sdlc/adapters/plugin/shared/WorkerRunProcesses.java#L145)
- [ ] При временном сбое продолжать по сохранённой команде. При неподтверждённом выходе сохранить видимое незавершённое состояние и применить действующую защиту workspace. Если процесс перезапущен посреди остановки, перенести незавершённую команду в текущее поколение при регистрации с тем же workspace и возобновить только после доказательства выхода предыдущего поколения, до `READY`. Проверить гонку с `preStop`. При завершённой команде повторный `preStop` использует уже подтверждённый результат. [WorkerDrainConfiguration.java](../../../backend/src/main/java/ru/hgd/sdlc/bootstrap/WorkerDrainConfiguration.java#L29) · [OwnedRunStartupRecovery.java](../../../backend/src/main/java/ru/hgd/sdlc/application/execution/service/OwnedRunStartupRecovery.java#L26)

#### 3.3 Мониторинг и проверка выхода

- [ ] В «Настройки → Мониторинг» добавить кнопку «Остановить воркер» для выбранного воркера и платформенного оператора. В подтверждении показать ID и предупредить об остановке активных Run и незавершённых кейсов этой реплики. Передать пару ID из подтверждения. До ответа кнопка показывает отправку. После `202` опрос каталога отображает `DRAINING`, затем подтверждённый `STOPPED`. При `409` обновить каталог, чтобы оператор видел новое поколение. Обновить RU и EN. [SettingsPage.tsx](../../../frontend/src/domains/platform/settings/ui/SettingsPage.tsx#L259) · [WorkerTabs.tsx](../../../frontend/src/domains/platform/settings/ui/WorkerTabs.tsx) · [useWorkerSelection.ts](../../../frontend/src/domains/platform/settings/hooks/useWorkerSelection.ts#L15) · [settingsApi.ts](../../../frontend/src/domains/platform/settings/api/settingsApi.ts#L289) · [RunInfoTab.tsx](../../../frontend/src/domains/runtime/run-detail/ui/RunInfoTab.tsx#L134)
- [ ] В [WorkerObservabilityPostgresTest](../../../backend/src/test/java/ru/hgd/sdlc/runtime/WorkerObservabilityPostgresTest.java), [WorkerRegistryPostgresTest](../../../backend/src/test/java/ru/hgd/sdlc/runtime/WorkerRegistryPostgresTest.java) и [OwnedRunStopPostgresTest](../../../backend/src/test/java/ru/hgd/sdlc/runtime/OwnedRunStopPostgresTest.java) покрыть права, повтор, устаревшее поколение, гонку назначения, перезапуск в середине Stop, оба статуса Run и причину. В [WorkerBenchmarkPostgresTest](../../../backend/src/test/java/ru/hgd/sdlc/application/benchmark/WorkerBenchmarkPostgresTest.java) проверить остановку во время подготовки, сборки evidence и Judge при живом кейсе другого воркера. На Linux провести проверку с реальным supervisor и долгоживущим дочерним процессом. Заблокированный процесс должен удерживать Run в `STOPPING` и состояние выхода воркера незавершённым. [OwnedLinuxSupervisorStopPostgresTest](../../../backend/src/test/java/ru/hgd/sdlc/bootstrap/OwnedLinuxSupervisorStopPostgresTest.java)
- [ ] Проверить форму, смену выбора и отсутствие действия у пользователя с правом просмотра. Проверить обе формы развёртывания. В split API назначает Run на второй воркер и показывает результат остановки первого. В standalone после выхода исполнителя остаются доступными API и мониторинг. Обновить [инструкцию запуска](../../../deploy/k8s-split/README.md) с различием между остановкой исполнителя, выводом из назначения и удалением Pod.

```bash
(cd backend && ./gradlew test --tests '*OwnedRunStopPostgresTest' --tests '*WorkerRegistryPostgresTest' --tests '*WorkerObservabilityPostgresTest' --tests '*WorkerBenchmarkPostgresTest' --tests '*WorkerRuntimeFenceLifecycleTest')
(cd backend && ./gradlew postgresMigrationTest --tests '*ClusterConfigurationMigrationPostgresTest')
(cd frontend && npm test -- src/domains/platform/settings/ui/SettingsPage.monitoring.test.tsx)
testing/e2e/scripts/run-local.sh -- tests/settings-worker-monitoring.spec.ts
```

Для [нативной проверки на Linux](2026-12-08-worker-execution-v2.md#L351) использовать собранный supervisor и отдельный тестовый PostgreSQL. Playwright проверяет UI через изолированный стенд. Проверку реальных остановок процессов обеспечивает PostgreSQL-тест на Linux.

## Риски и способы их снижения

| Риск | Вероятность | Воздействие | Способ снижения |
|---|---|---|---|
| Смена назначения между сохранением задания и созданием PR | Средняя | Высокое | Одна транзакционная блокировка и запись резерва до Git/SCM. Проверить оба порядка гонки. |
| Архивация одновременно с созданием Run | Средняя | Высокое | Заблокировать проект и родителя перед выбором ветки выполнения. Отменять только кейсы без связанного Run. |
| Завершение родителя до последней оценки | Средняя | Высокое | Использовать единый пересчёт по всем кейсам и публиковать частичный отчёт после последнего терминального исхода. |
| Отключение Stop или преждевременный `STOPPED` | Средняя | Высокое | Сохранить control executor и heartbeat до доказательства выхода процессов, проверить повтор и смену поколения. |
| Остановка воркера, владеющего зеркалом каталога | Средняя | Среднее | Доступность публикации и опроса PR зависит от возврата закреплённого владельца. Отразить это в инструкции оператора. |

## Критические точки

- Общий порядок блокировок и совместимость DB2 проверяются до подключения кнопки.
- Изменения каталога и публикации должны выйти вместе на API и владельце каталога, иначе старый воркер может начать публикацию без нового резерва.
- Проверка завершения на двух воркерах и реальном Linux supervisor обязательна для приёмки выхода.

## Итоговые критерии готовности

- [ ] SCM каталога меняется только после завершения открытых PR и подтверждения исхода начатой публикации. Отказ объясняет оператору, как снять блокировку.
- [ ] Архивный проект отклоняет новые Run. Не начатые кейсы отменяются с причиной, уже созданные Run доигрывают, а бенчмарк закрывается с корректным итогом и объяснением.
- [ ] Действие «Остановить воркер» работает для выбранного поколения. После перехода в `DRAINING` новые назначения исключены, активные Run проходят `STOPPING → CANCELLED` с причиной, а `STOPPED` публикуется после подтверждённого выхода. На другом воркере выполнение продолжается.
- [ ] Пройдены `./gradlew test`, миграционный прогон DB2 с Docker, H2-проверка `WorkerRuntimeH2PersistenceTest`, `npm test`, `npm run typecheck`, `npm run lint` и целевая браузерная проверка. В результатах указаны пропуски тестов, если они были.
