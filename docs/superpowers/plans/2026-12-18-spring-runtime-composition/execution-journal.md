# Журнал реализации Spring Runtime Composition

Начало работ 19 декабря 2026 г. Исходная ревизия `94c6fe0be`, ветка `feature/81-cluster-configuration`. План в рабочей копии предоставлен пользователем, его содержание сохранено. Работа выполняется на текущей feature-ветке с раздельными областями ответственности параллельных агентов и проверками перед атомарными коммитами.

## Состояние этапов

| Этап | Состояние | Результат |
|---|---|---|
| 1. Исходные ролевые контракты и инвентарь | Выполнен | Baseline, characterizations, graph, JAR, review прошли |
| 2. Явные ролевые и E2E fixtures | В работе | После закрытия этапа 1 |
| 3. Общий startup/runtime фундамент | Ожидает этапа 2 | |
| 4. Переиспользуемый Control Plane | Ожидает этапа 3 | |
| 5. Переиспользуемый Worker | Ожидает этапа 4 | |
| 6. Standalone cutover | Ожидает этапов 4–5 | |
| 7. Владение и persistence | Ожидает этапа 6 | |
| 8. Gradle dependencies | Ожидает этапа 7 | |
| 9. Архитектурные границы | Ожидает этапов 6–8 | |
| 10. Полная приёмка | Ожидает этапа 9 | |

## Этап 1. Исходный эталон

- Прочитаны план, AGENTS.md, [архитектурная спецификация](../../../spec/architecture/control-plane-execution-plane.md), спецификация Run Lifecycle и журналы двух предыдущих планов. Начальный HEAD совпадает с SHA, указанным в плане. В исходной working tree присутствует только untracked папка предоставленного плана.
- Предыдущая приёмка на текущей функциональной базе зафиксирована в [журнале очистки исторических режимов исполнения](../2026-12-18-worker-execution-legacy-cleanup/execution-journal.md#итоговая-проверка-шага-9). В ней 4220 passed, 33 host/live skips, 18 migration cases, 109 E2E passed, выполнены Linux supervisor/fencing и 2×2 cluster scenarios. Результаты текущего плана подтверждаются повторно на Java 21.
- Запущена baseline-команда `cd backend && ./gradlew test :verifyBackendModuleGraph :standalone:postgresMigrationTest` (Java Temurin 21.0.10, macOS ARM64, доступ к локальному Docker через разрешённое выполнение). Лог `/tmp/hgsdlc-composition-baseline.log`. Production code сохранён.
- Получен [разрешённый граф](baseline-resolved-classpaths.tsv) из Gradle resolutionResult для четырёх модулей (18 classpaths, в том числе два E2E). 2352 записи project/external components с версиями, команда `captureCompositionGraph` через временный init script, BUILD SUCCESSFUL 4s.
- Плановая матрица требует отдельной проверки native Linux и macOS, эти результаты будут фиксироваться раздельно от обычного backend suite.
- `cd backend && ./gradlew :control-plane:bootJar :worker:bootJar :standalone:bootJar` — BUILD SUCCESSFUL 4s, все 77 tasks UP-TO-DATE. `HGSDLC_EXPECTED_BUILD_COMMIT=94c6fe0be694606564f21af7d0b3003b7f417521 python3 deploy/tests/verify-backend-jars.py --standalone-image backend/control-plane/build/libs/hgsdlc-control-plane.jar backend/worker/build/libs/hgsdlc-worker.jar backend/standalone/build/libs/human-guided-sdlc-0.0.1-SNAPSHOT.jar` из корня — exit 0. [Инвентарь библиотек JAR](baseline-jar-libraries.tsv): Control Plane 118, Worker 115, Standalone 125; metadata соответствует точной исходной ревизии.

### Исходный фактический состав контекстов

Реализация тестов на исходном classpath отдельно от продолжающегося полного suite. Новые test sources предварительно скомпилированы Java 21 в `/tmp`, далее Gradle Test tasks с теми же runtime classpaths и отдельными report directories. `HGSDLC_CAPTURE_ROLE_INVENTORY=true HGSDLC_TEST_COMPOSITION_INVENTORY=true ./gradlew -I /tmp/hgsdlc-composition-characterization.init.gradle :control-plane:compositionBaselineTest :worker:compositionBaselineTest :standalone:compositionBaselineTest --continue` — BUILD SUCCESSFUL 1m14s, 27 passed, 0 failures/skips. XML `backend/{control-plane,worker,standalone}/build/test-results/compositionBaselineTest`. Дополнительные assertions после сборки временных classes подлежат повтору обычным Gradle test task до завершения этапа.

| Контекст | Application bean definitions | Spring MVC mappings приложения | Functional routers | Global/addressed handlers | Local jobs | JPA entities |
|---|---:|---:|---:|---:|---:|---:|
| CP PostgreSQL enabled | 590 | 275 | 0 | 8 | 0 | 51 |
| CP PostgreSQL disabled | 565 | 275 | 0 | 0 | 0 | 51 |
| Worker PostgreSQL enabled | 596 | 31 | 2 | 5 | 7 | 51 |
| Worker PostgreSQL disabled | 578 | 31 | 1 | 0 | 7 | 51 |
| Standalone H2 enabled | 820 | 280 | 0 | 13 | 7 | 51 |
| Standalone H2 disabled | 788 | 280 | 0 | 0 | 7 | 51 |
| Standalone PostgreSQL enabled | 820 | 280 | 0 | 13 | 7 | 51 |
| Standalone PostgreSQL disabled | 788 | 280 | 0 | 0 | 7 | 51 |

Таблицы `baseline-live-{bean,route,router,security,handler,scheduled,job,entity}.tsv` сняты с настоящих roots на Standalone test classpath, профиль `local`, отдельные БД и workspace. Split Worker использует тестовую process fixture с действительным workspace lease и binding, нативная проверка вынесена в свои suites. Зафиксированы фактические зависимости bean factory, primary, factory methods, JPA metamodel, filters, задачи; имена JVM-generated lambdas нормализованы. Для каждого режима один EMF и один writer каждого типа, engine и receiver в согласованных ролях. `RoleCompositionInventoryTest` включается через `HGSDLC_CAPTURE_ROLE_INVENTORY=true`, обычный suite намеренно пропускает этот инструмент измерения.

Собственные ролевые classpaths сравниваются по `baseline-own-classpath-beans.tsv` и `baseline-own-classpath-routes.tsv`, снятым через Actuator descriptors внутри тестов настоящих entry points. Фактический CP отдаёт 404 `not_found` с valid session на `/internal/worker/observability/disk` без Worker protocol header. Worker protocol проверен через действительный Worker context. Подробности в [контрактах собственных ролевых модулей](baseline-role-contracts.md). Standalone сохраняет все 275 публичных MVC mappings CP и дополнительно `/` для SPA и четыре технических `/internal/worker/observability/{acp,disk,jobs,logs}` (включая SSE logs). Эти четыре маршрута нужно сохранить при cutover. Worker имеет 31 приватный MVC mapping, дополнительный wake router и при enabled Scheduler приватный scheduler router. Разница between bean counts включает имена и способ регистрации конфигураций, состав Boot-generated infrastructure не используется как жёсткий acceptance snapshot.

- [Статический инвентарь](baseline-static-inventory.md) охватывает production source classes, все 65 runtime-composition файлов, источники imports/scan/bean factory declarations, persistence classes, runtime/test/E2E registrations и direct Gradle declarations.
- [Контракты Standalone](baseline-standalone-contracts.md) фиксируют baseline и целевое поведение четырёх execution ports, corrupted settings/revisions, identity/workspace/restart/fencing, реальные local Scheduler delivery и journal. `StandaloneCompositionContractTest` 8/8 (3.94s), `StandaloneTestEnvironmentIntegrationTest` 2/2 (10.86s), `RoleCompositionInventoryTest` 1/1 (25.407s). Corrupt non-capacity snapshot действительно даёт ошибку на исходной scanner-based Standalone сборке, при узком Worker capacity snapshot те же данные читаются. Это предусмотренное планом изменение границы валидации выполнения.
- Повтор тех же изолированных Gradle Test tasks с окончательной версией characterization tests и дополнительной проверкой единственного transaction manager — BUILD SUCCESSFUL 1m8s, повторно **27 passed, 0 failures, 0 skipped**. Control Plane 2/2 (14.073s), Worker 14/14, Standalone 11/11. Лог `/tmp/hgsdlc-composition-characterization-final.log`. Изменения production по-прежнему отсутствуют.
- Независимая сверка агента: все 65/65 файлов `runtime-composition` имеют запись о владении и решении. Все 50 Spring Data repository interfaces и 51 JPA entity из статического инвентаря точно совпадают с фактическим составом во всех восьми контекстах (0 missing/extra). Публичные method/path/handler множества CP и Standalone совпадают с описанными отличиями. Проверены XML изолированного characterization run. Полная матрица optional security flags и native/package startup остаются частью итоговой приёмки. Значение фиксированного тестового ключа в статической таблице аннотаций замещено `<fixture-key>`.
- Исходный полный suite `./gradlew test :verifyBackendModuleGraph :standalone:postgresMigrationTest` завершился **BUILD SUCCESSFUL 26m25s**, 169 tasks, 32 executed/137 up-to-date. Ordinary backend XML **4253 cases, 4220 passed, 33 skipped, 0 failures/errors** (Standalone 3650/3683, CP 41/41, Worker 171/171; остальные модули без пропусков). Migration XML **18/18**, Gradle graph PASS. Пропуски: native Linux supervisor/fence, native workspace retention/cleanup, делегированный cgroup, opt-in live Qwen/GitVerse. Docker PostgreSQL suites на macOS фактически выполнялись. Список skipped methods и суммы сохранены `/tmp/hgsdlc-composition-baseline-summary.txt`; исходный лог `/tmp/hgsdlc-composition-baseline.log`, XML `/tmp/hgsdlc-composition-baseline-xml`. Все characterization tests выполнялись отдельно на той же исходной production-базе.
- Штатный итоговый gate новых проверок: `HGSDLC_CAPTURE_ROLE_INVENTORY=true HGSDLC_TEST_COMPOSITION_INVENTORY=true ./gradlew :control-plane:test :worker:test :standalone:test --tests '*RoleCompositionInventoryTest' --tests '*StandaloneCompositionContractTest' --tests '*StandaloneTestEnvironmentIntegrationTest' :verifyBackendModuleGraph` — BUILD SUCCESSFUL 1m24s, 109 tasks, CP 41/41, Worker 172/172, Standalone targeted 11/11; **224 passed, 0 failures/errors/skips**, graph PASS. Лог `/tmp/hgsdlc-composition-step1-final.log`. Критерии шага 1 закрыты, production конфигурации не изменялись.
- В инвентарях конечные пустые поля TSV представлены `<none>` для корректной проверки whitespace с сохранением числа колонок.
