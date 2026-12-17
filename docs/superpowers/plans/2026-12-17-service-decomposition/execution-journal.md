# Журнал реализации Control Plane и Execution Plane

Начало работ: 18 декабря 2026 г. Текущая ветка `feature/81-cluster-configuration`, исходный код `9bc3af60e`. Согласованные документы зафиксированы в `6ce614cf2`.

## Состояние этапов

| Этап | Состояние | Результат / следующий шаг |
|---|---|---|
| 1. Исходный эталон и жизненный цикл тика | Реализация зафиксирована, идёт приёмка | `de2f3928c` — scope процесса, непрерывный тик, ограниченная очередь, Assistant и Gate Ask; целевые, Linux, локальные проверки прошли, full backend/E2E и Kubernetes P0 в работе |
| 1.1. Event Stream и SSE | Ожидает 1 | Инвентаризация writer, транспорт, projection, авторизация, frontend cutover, нагрузка |
| 2. Scheduling | Ожидает 1 | Проверка движка, журнал и адресные обработчики, отдельный cutover каждого задания |
| 3. Доменные контракты и разбиение core | Ожидает 1.1 и 2 | Перенос вертикалей и владения данными |
| 4. Принудительные границы | Ожидает 3 | Gradle graph, ArchUnit |
| 5. Исполнение и локальные Java-контракты | Ожидает 4 | Транзакционные use cases и физические адаптеры |
| 6. Ролевая композиция / grants | Ожидает 5 | Проверка Worker scope на PostgreSQL |
| 7. Итоговая приёмка | Ожидает 6 | Full suite, deployment, нагрузка, документация |

## Исходный эталон

- До реализации существовали модули `core`, `api`, `worker`, `standalone`, независимые роли и owner routing, локальный процессный supervisor и завершённый перенос lifecycle каталога. Непрерывное выполнение распространялось на смежные AI-ноды. Обычный wake мог напрямую подавать Run в общий MVC executor. Бизнес-таймеры, требующие переноса, Event Stream и доменные Gradle-модули отсутствовали.
- Ветка была на три коммита впереди origin, рабочая копия содержала четыре незакоммиченных документа плана. Документы включены отдельным коммитом, пользовательские изменения и данные сохраняются.
- [Инвентаризация persistence и зависимостей](baseline-inventory.md) зафиксирована по исходному коду и метаданным локальной PostgreSQL. Локальная БД существовала до миграции 150, которая добавляет `catalog_operation_lease`.

| Проверка | Фактический результат |
|---|---|
| `cd backend && JAVA_HOME=<Java 21> ./gradlew test` | BUILD SUCCESSFUL, 8m 43s; XML: API 38, core 115, Worker 202, Standalone 3909 (23 skipped), 0 ошибок/падений. API/core/Worker актуальны по Gradle cache. В логах завершения были предупреждения Hikari о закрытом тестовом контейнере; итоговые тесты прошли. |
| `cd frontend && npm test` | Первый прогон: 154 файла прошли, 1 пропущен; 2671 тест прошёл, 4 skipped, 1 unhandled `ReferenceError: window is not defined` после teardown `flowEditorHooks.test.tsx`, exit 1. Исправление fixture устраняет статические Ant Design notification timers, утверждения не изменены (`d9b92dffb`). Целевой повтор 175/175, exit 0; полный повтор 2671 прошёл, 4 skipped, exit 0, необработанных ошибок нет. |
| `cd frontend && npm run typecheck` | exit 0 |
| `cd frontend && npm run lint` | 0 ошибок, 19 исходных warnings, exit 0 |
| `cd frontend && npm run build` | exit 0, предупреждение Vite о размере отдельных чанков |
| `:standalone:postgresMigrationTest` | На независимой копии исходной ревизии 20/21 прошли. `ExternalAdapterProjectMigrationPostgresTest.preReleaseRowsAreRemovedBeforeProjectNotNullAndNewConstraintsWork`: EOF при установлении JDBC-соединения в `withPostgres` до выполнения миграции. Вероятная временная ошибка доступа к контейнеру; целевой повтор 1/1 прошёл, исходный сбой сохраняется в журнале. |
| `verifyBackendModuleGraph`, `:api:bootJar :worker:bootJar :standalone:bootJar`, `deploy/tests/verify-backend-jars.py --standalone-image` | На независимой копии исходной ревизии все проверки exit 0. SPA из результата свежего `npm run build`; JAR отмечены build commit `f0a184ae5`. |
| E2E `testing/e2e/scripts/run-local.sh --instance 9 --skip-build` | На независимой копии baseline (`f0a184ae5`), свежая H2, 108 прошли, 1 упал, 9.1m. `flow-debug-continuation.spec.ts:38`: после Stop ожидается `cancelled` за 30 с, API продолжал возвращать `stopping`. В backend log Run `2a2fcc05-910b-44a4-938b-17d267ed671f` перешёл из `waiting_gate` в Stop, одновременно owner read `findGateDiff` завершился `RunGitReviewRefs.BranchSyncException`; конечное событие Stop отсутствует. Предварительная классификация: исходная гонка исполнения/остановки, причина уточняется в этапе 1. Повторять целевой сценарий на новой реализации. `cd testing/e2e && npm run typecheck` — exit 0. |
| Kubernetes (2 API / 2 Worker), Linux supervisor | Исходный стенд `hgsdlc`: 2/2 API, 2/2 Worker, PostgreSQL и frontend READY; образы `local-d9d7d157437a` относятся к прежней ревизии. В отдельном Linux/arm64 Docker с временной PostgreSQL выполнены `LinuxSubreaperProcessLauncherTest` 19/19 и `OwnedLinuxSupervisorStopPostgresTest` 4/4 (skipped=0), supervisor self-check exit 0. Исходная ревизия, native supervisor совпадает с поставляемым исходником. Предстоит кластерная приёмка на новых образах. |
| Локальная PostgreSQL и standalone JAR | Существующая БД предварительно сохранена в локальный `pg_dump`; запуск с прежним ключом и рабочим каталогом прошёл. Readiness UP, SPA HTTP 200, документированный локальный dev seed успешно авторизовался (предоставленный пароль вернул 401), Worker `worker_solo` READY, `/api/auth/me`, `/api/runs`, `/api/overview`, `/api/system/version` HTTP 200. Сессия закрыта, baseline процесс штатно остановлен. |

## Подготовительная проверка Scheduling

- Утверждённая кандидатура `db-scheduler:17.0.0` проверена в изолированном Java 21/Gradle 8.8/Spring Boot 3.3.0 проекте, JDBC PostgreSQL 42.7.3 и H2 2.2.224. Официальный PostgreSQL DDL работает без корректировки в H2 `MODE=PostgreSQL`.
- Проверены два движка на одной БД, единственный подбор, `scheduleIfNotExists`, JSON task_data, атомарное перепланирование срока и нового invocationId, fixed delay после завершения, cron/time zone/DST и восстановление task_data после SIGKILL и рестарта JVM. В Spring context lifecycle движок запускается и останавливается до закрытия DataSource. Временный PostgreSQL-контейнер удалён.

Существующий E2E-тест параметров внешнего гейта всегда создавал изображения, несмотря на выключенные screenshots в конфигурации Playwright. Удалены только два вызова сохранения изображений (`f9df0e3aa`), оставлены все UI/API-утверждения, E2E typecheck прошёл.

## Жизненный цикл тика

- `de2f3928c feat(runtime): execute bounded mixed run ticks with confirmed task cleanup`: Run tick проходит AI/AI/shell/AI до паузы Gate или отсутствия ресурса в одной задаче. Отдельный Run pool с зарезервированной ёмкостью и общим асинхронным обходом сохраняет порядок очереди и отдельный контрольный путь Stop. Сохранена динамическая настройка MVC executor. Выполняется подтверждение дерева ACP до checkpoint shell. Длительный permit удерживается через подтверждение выхода. Assistant и Gate Ask получили scope одного запроса и подтверждённое завершение, LRU не вытесняет ACP активного запроса.
- Независимое spec/code review выявило и проверило исправления гонок Stop/retirement/interrupt, вытеснения ACP до prompt, Gate Ask с быстрым Gate reply, общего timeout, размера MVC, пропуска wake и повторного завершения pending retirement. Добавлены регрессионные тесты, в том числе смешанная цепочка с последней записью дочернего ACP при TERM и проверкой содержимого Git checkpoint.
- `:worker:test`, `:standalone:test` целевые v2 — 149/149, PostgreSQL целевой прогон 136/136. Дополнительные v3 regression tests (dispatcher, sizing, start admission, controller) — 33/33. Linux v3 — 35/35 применимых (`LinuxSubreaperProcessLauncherTest` 19, `OwnedLinuxSupervisorStopPostgresTest` 4, `WorkerRunStartAdmissionTest` 12), 6 тестов `ManagedWorkerExecutionTest` пропущены на Linux по условию ОС.
- `verifyBackendModuleGraph`, все три role JAR и `verify-backend-jars.py --standalone-image` — exit 0. Кандидат, соответствующий исходникам коммита, проверен локально на существующей PostgreSQL: readiness UP, SPA, auth, Run list, Overview и Worker API HTTP 200, `worker_solo` READY. Использован документированный dev seed, предоставленный пароль не прошёл исходную проверку.
- E2E целевой повтор исходного сбоя `tests/flow-debug-continuation.spec.ts` — 1/1, сценарий полностью завершился за 15.1 с. Полный isolated E2E на финальном кандидате в работе.
- Кластерный кандидат `42702f90e-tick-v3` с актуальными JAR и native supervisor развернут в отдельном namespace `hgsdlc-tick-accept-42702f90e-v3`: свежая БД, 2/2 API, 2/2 Worker, отдельные grants. P0 harness выполняется. Исходные namespace не изменены.
- Full backend v2 после основных изменений и дополнительная регрессия v3 находятся в проверке. После завершения P0 и регрессии перейти к событийной доставке.
