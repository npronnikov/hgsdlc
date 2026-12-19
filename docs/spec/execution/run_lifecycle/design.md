---
version: "2.0"
status: implemented
last_updated: 2026-12-19
---

# Дизайн: Run Lifecycle (Жизненный цикл запуска)

[Спецификация поведения](spec.md) · [История проектирования](worker-execution-design-v2.html) · [Приёмка backend-модулей](../../../releases/backend-module-release-acceptance.md) · [Проверки в Kubernetes](../../../releases/worker-execution-v2-kubernetes-baseline.md)

## Роли backend

| Модуль | Ответственность |
| --- | --- |
| `api` | Принимает публичные команды, проверяет права, управляет Git-импортом и публикациями каталога, читает сохранённые данные из PostgreSQL и направляет файловые операции владельцу Run |
| `modules:orchestration`, `modules:orchestration-api`, `modules:orchestration:execution` | Владеют Run, приёмом команд, очередью, транзакционными переходами, публичными контрактами и правилами автономного тика |
| `runtime-composition`, `database-schema` | Общая ролевая композиция, адаптеры взаимодействия доменов и единственная история Liquibase |
| `worker` | Предоставляет физические адаптеры ACP, Git, Shell и workspace, управляет процессами, локальным допуском и очисткой файлов |
| `standalone` | Собирает API и worker в одной JVM. По умолчанию регистрирует `worker_solo` и обслуживает операции владельца локально |

Раздельные API и worker используют общую PostgreSQL. API обращается к владельцу для дерева и файлов Run, diff, содержимого артефактов и логов попыток. Маршрут привязан к актуальному поколению владельца `(worker_id, incarnation_id)`. Если владелец недоступен, файловый запрос получает `503 run_worker_unavailable`. Сохранённые в БД метаданные остаются доступны через API. [Маршрутизация workspace](../../../../backend/control-plane/src/main/java/ru/hgd/sdlc/adapters/internal/worker/WorkerHttpClient.java) · [Локальная композиция](../../../../backend/standalone/src/main/java/ru/hgd/sdlc/bootstrap/LocalRunOwnerLifecycle.java)

## Назначение и очередь

После фиксации пользовательского запуска или Stop в PostgreSQL API отправляет владельцу `wake` через тот же HTTP-клиент, который обслуживает файлы Run. Запрос передаёт пользовательский `Authorization`, и воркер проверяет доступ к Run. Сохранённая работа доступна опросу очереди при отсутствии пользовательских учётных данных или при потере сигнала. В standalone используется прямой вызов диспетчера. [HTTP-клиент](../../../../backend/control-plane/src/main/java/ru/hgd/sdlc/adapters/internal/worker/WorkerHttpClient.java) · [Обработчик wake](../../../../backend/worker/src/main/java/ru/hgd/sdlc/adapters/internal/worker/WorkerWakeEndpoint.java)

1. Создание Run проверяет параметры запуска и права, затем сохраняет снимок Flow и других входов. В транзакции создания `OwnedRunAdmission` выбирает доступного воркера и записывает назначение в `runs.worker_id`. В этой же транзакции сохраняются вложения запуска. [Приём Run](../../../../backend/modules/orchestration/src/main/java/ru/hgd/sdlc/application/execution/service/OwnedRunAdmission.java)
2. Кандидат на новое назначение должен быть в `READY`, иметь свежий heartbeat, положительную ёмкость, подходящий профиль исполнения и применённую ревизию настроек. При равной длине очереди выбор определяется `worker_id`. Benchmark Run закрепляется за владельцем эталона. [Выбор владельца](../../../../backend/modules/orchestration/src/main/java/ru/hgd/sdlc/application/execution/service/WorkerPlacementService.java) · [Реестр](../../../../backend/modules/orchestration/src/main/java/ru/hgd/sdlc/adapters/persistence/execution/WorkerRegistryRepositoryImpl.java)
3. `OwnedRunDispatcher` выбирает работу по состоянию назначенных ему Run. В `CREATED` владелец готовит checkout и входные файлы, затем переводит Run в `QUEUED`. В `QUEUED` выполняется очередная нода или принятая команда гейта. Для публикации, внешних гейтов и остановки предусмотрены отдельные стадии диспетчера. [Очередь](../../../../backend/modules/orchestration/src/main/java/ru/hgd/sdlc/adapters/persistence/execution/RunWorkerQueueRepositoryImpl.java) · [Стадии](../../../../backend/modules/orchestration/execution/src/main/java/ru/hgd/sdlc/application/execution/service/OwnedRunDispatchStages.java)
4. `RunStepService.processOwnedTickStep` проверяет точный queued fence, выбирает ноду из сохранённого Flow и попытку, вызывает специализированный сервис и преобразует его `StepResult` в `Outcome` диспетчера. Перед выполнением AI/command-ноды соответствующий исполнитель фиксирует попытку с checkpoint. Тик продолжает доступную работу на том же потоке после каждого подтверждённого перехода. Ожидание Gate, недоступный ACP-слот и отсутствие продвижения заканчивают тик. Даже быстрый ответ на Gate обрабатывается новой задачей после закрытия прежней. [Координатор нод](../../../../backend/modules/orchestration/execution/src/main/java/ru/hgd/sdlc/application/execution/service/RunStepService.java)
5. Опрос, wake и освобождение места будят общий асинхронный обход очереди. SQL упорядочивает начало тиков по приоритету Stop, обычного Run и Benchmark, затем по времени создания и идентификатору. Отдельный пул Run принимает задачи только в пределах своей ёмкости. При нехватке ACP-слота неизменившаяся работа ожидает сигнала освобождения ACP, очередного опроса или новой версии. [Диспетчер](../../../../backend/modules/orchestration/execution/src/main/java/ru/hgd/sdlc/application/execution/service/OwnedRunDispatcher.java)
6. Тик регистрирует собственные запуски по `launchId` перед разрешением START. При выходе подтверждается остановка всех принадлежавших ему процессов до освобождения регистрации задачи. Перед подготовкой checkpoint shell-ноды подтверждается выход ACP предыдущей AI-ноды. Неопределённый исход остановки сохраняет защиту workspace. [Процессы задачи](../../../../backend/worker/src/main/java/ru/hgd/sdlc/adapters/plugin/shared/WorkerRunProcesses.java)

`StepResult` выражает подтверждённый исход шага и границу тика. `ROUTED`, `REVISITED`, `RETRY_QUEUED` и `GATE_DECISION_APPLIED` позволяют продолжить работу, если она доступна диспетчеру. `WAITING_FOR_GATE`, `WAITING_EXTERNAL_GATE` и `TERMINAL_HANDLED` завершают тик. `FAILURE_RECORDED` сохраняет границу, определённую конкретной операцией. Для `NO_CONFIRMED_ADVANCE` диспетчер сверяет сохранённое состояние Run. Например, clarification Gate может быть уже зафиксирован в БД, пока остановка ACP ещё не подтверждена. Исполнитель AI сообщает `WAITING_FOR_GATE` после фиксации clarification Gate и подтверждения остановки ACP. [Результат шага](../../../../backend/modules/orchestration/execution/src/main/java/ru/hgd/sdlc/application/execution/result/StepResult.java)

При назначении Run в `runs.workspace_root` записывается абсолютный путь `<workspaceRoot>/runs/<runId>`. После фиксации транзакции воркер создаёт каталог, включая родительский `runs/` при первом запуске. Retention и purge сверяют сохранённый путь с расположением Run на томе владельца. [Вычисление пути](../../../../backend/modules/orchestration/src/main/java/ru/hgd/sdlc/application/execution/support/RunWorkspaceRoot.java)

Между IO и фиксацией результата отдельные транзакции сверяют владельца, поколение воркера, статус и версию Run, активную ноду и попытку. Локальная регистрация работы защищает workspace от параллельных операций, а проверка поколения в БД отсеивает запоздалый результат прежнего владельца. [Блокировка перехода](../../../../backend/modules/orchestration/src/main/java/ru/hgd/sdlc/adapters/persistence/execution/RunWorkerQueueRepositoryImpl.java) · [Фиксация переходов](../../../../backend/modules/orchestration/execution/src/main/java/ru/hgd/sdlc/application/execution/RunNodeTransitionTxService.java)

## Повтор ноды и публикация

- Межпопыточный автоматический retry применяется для AI-ноды. `AiNodeRetry` определяет политику `retry_policy`, применимость кода ошибки и оставшийся бюджет. `OwnedStepTransitions` координирует остановку ACP, восстановление checkpoint, фиксацию неудачной попытки и постановку повтора в очередь на действующем fence. Исчерпание лимита сохраняется в аудите как `node_auto_retry_exhausted`, код ошибки остаётся кодом исходного сбоя. [Политика retry](../../../../backend/modules/orchestration/execution/src/main/java/ru/hgd/sdlc/application/execution/service/AiNodeRetry.java) · [Общие переходы](../../../../backend/modules/orchestration/execution/src/main/java/ru/hgd/sdlc/application/execution/service/OwnedStepTransitions.java) · [Транзакция retry](../../../../backend/modules/orchestration/execution/src/main/java/ru/hgd/sdlc/application/execution/RunNodeTransitionTxService.java)
- Ручной Retry возвращает разрешённую failed-ноду в очередь того же владельца после восстановления checkpoint. Recover — отдельная команда для допустимого `CRASHED` Run. Для Debug Run применяется продолжение с выбранной попытки. [Пользовательские команды](../../../user-guide/reference/run-lifecycle.md#retry-recover-repeat)
- Успешная терминальная нода ставит публикацию в `WAITING_PUBLISH`. Владелец фиксирует результат для каждого репозитория. Для группы PR Run переходит в `AWAITING_MERGE`, затем в `COMPLETED` после слияния всех PR. Ошибка публикации ведёт в `PUBLISH_FAILED`, откуда возможен ручной Retry publish. [Транзакции публикации](../../../../backend/modules/orchestration/execution/src/main/java/ru/hgd/sdlc/application/execution/PublishPipelineTxService.java)

## Остановка и восстановление

`POST /api/runs/{runId}/cancel` сохраняет `STOPPING` и отвечает `202`, пока остановка ожидает подтверждения. Владелец закрывает допуск новой работы по Run, дожидается подтверждённого выхода процессов и завершает остановку. Финализация закрывает открытые гейты и фиксирует `CANCELLED`. Если воркер временно недоступен, принятый Stop остаётся в БД. [Приём Stop](../../../../backend/modules/orchestration/src/main/java/ru/hgd/sdlc/application/execution/service/OwnedRunStopService.java) · [Подтверждение Stop](../../../../backend/modules/orchestration/execution/src/main/java/ru/hgd/sdlc/application/execution/service/OwnedRunStopFinalizer.java)

Стабильный `worker_id` сохраняет назначения, `incarnation_id` меняется при каждом старте. Воркер проверяет UUID и привязку workspace, применяет текущую ревизию настроек и сверяет остаточную работу прежних поколений перед переходом в `READY`. На Linux неподтверждённый выход прежних процессов удерживает воркер в `STARTING`. После штатной остановки достаточно локального `CLEAN`. После аварии в Kubernetes оператор проверяет остановку прежних писателей или прекращение их доступа к workspace и подтверждает каждое ожидающее поколение. API сохраняет подтверждение в PostgreSQL, где его читает воркер при следующей проверке допуска. [Допуск воркера](../../../../backend/worker/src/main/java/ru/hgd/sdlc/bootstrap/WorkerRuntimeLifecycle.java) · [Восстановление воркера](../../../../deploy/k8s/README.md#аварийное-восстановление)

| Сохранённое состояние | Действие при восстановлении |
| --- | --- |
| `CREATED`, `QUEUED` | Остаются работой назначенного воркера после его готовности |
| `RUNNING` | Прерванные Run и активная попытка переходят в `CRASHED` с кодом `RUNTIME_CRASHED`. Допустимый Recover требует явной команды |
| `STOPPING` | После подтверждения остановки завершается в `CANCELLED` |
| `WAITING_PUBLISH` | Публикация в `PENDING` остаётся в очереди. Прерванная публикация переходит в `PUBLISH_FAILED` с `PUBLISH_INTERRUPTED` |
| `WAITING_GATE`, `HUMAN_TAKEOVER` | Состояние ожидания сохраняется |
| `WAITING_EXTERNAL_GATE` | Диспетчер обрабатывает сохранённый результат. Прерванная отправка с неизвестным результатом сверяется без автоматического повторного trigger |

[Сверка при старте](../../../../backend/modules/orchestration/execution/src/main/java/ru/hgd/sdlc/application/execution/service/OwnedRunStartupRecovery.java) · [Переход в CRASHED](../../../../backend/modules/orchestration/src/main/java/ru/hgd/sdlc/application/execution/RunRecoveryTxService.java) · [Восстановление внешней отправки](../../../../backend/modules/orchestration/execution/src/main/java/ru/hgd/sdlc/application/externalgate/service/ExternalGateDispatchRecovery.java)

## Данные и очистка

- `runs` хранит владельца, версию, статус, текущую ноду, снимок Flow и `catalog_snapshot_json` с полным содержимым Skills и Subagents. `benchmark_runs.catalog_snapshot_json` фиксирует challenger Flow и ресурсы кандидатов и Judge. Слепки формируются при принятии Run или старте Benchmark и материализуются воркером независимо от текущего каталога. [Слепки каталога](../../../../backend/modules/orchestration/src/main/java/ru/hgd/sdlc/application/execution/CatalogExecutionSnapshots.java)
- API управляет временным Git checkout для импорта и публикации каталога. Общая строка `catalog_operation_lease` сериализует операции разных API-реплик и защищает короткие транзакции создания слепков и замены каталога. Ожидание merge выполняется задачей `catalog-pr-queue` в API; `pr-queue` worker обслуживает PR самих Run.
- `node_executions` хранит попытки и checkpoint, `run_repositories` — состояние checkout и публикации по каждому репозиторию.
- `run_workers` хранит поколение, маршрут, состояние регистрации, heartbeat и применённую ревизию настроек. Документы воркера на томе подтверждают его привязку к workspace между рестартами.
- При purge метаданные и задания в `workspace_cleanup_jobs` фиксируются транзакционно. После коммита API будит каждого затронутого воркера. Файлы удаляет владелец на проверенном томе после остановки писателей. Задача `workspace-cleanup-queue` подбирает оставшиеся задания и очищает workspace по настроенным срокам хранения. Расписание хранится в `runtime.workspace_cleanup_cron`. После коммита API посылает доступным воркерам HTTP-сигнал, по которому они перечитывают cron из БД. Если сигнал потерян, расписание обновляется при очередной сверке настроек. [Очередь очистки](../../../../backend/modules/orchestration/src/main/java/ru/hgd/sdlc/adapters/persistence/execution/WorkspaceCleanupQueueImpl.java) · [Исполнитель очистки](../../../../backend/worker/src/main/java/ru/hgd/sdlc/adapters/plugin/shared/WorkerWorkspaceCleanupExecutor.java)

## Переход на кластерную конфигурацию

При первом штатном старте с прежней БД Liquibase удаляет Run всех статусов и связанную историю исполнения. Проекты и определения расписаний сохраняются. Миграция очищает ссылки на прежние Run, приостанавливает расписания и сохраняет отметку о переходе. При последующем старте новая история сохраняется. [Миграция очистки](../../../../backend/database-schema/src/main/resources/db/changelog/140-worker-execution-v2-cutover.sql) · [Порядок перехода](../../../user-guide/operations/upgrading.md#переход-на-кластерную-конфигурацию)
