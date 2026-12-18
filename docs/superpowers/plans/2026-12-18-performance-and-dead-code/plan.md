# План оптимизации производительности и очистки неиспользуемого кода

## Краткое резюме

План основан на ревью от 18 декабря 2026 года на коммите `86abc4598`. Цель — ускорить начальную загрузку SPA, снизить количество SQL- и HTTP-запросов, сократить обработку данных в runtime и аналитике, удалить остаточный код и внедрить автоматическую проверку неиспользуемых модулей.

Работа состоит из 11 шагов. Первые десять можно реализовать в текущей архитектуре. Удаление исторических режимов исполнения выполняется после переноса необходимых тестовых сценариев на V2 и согласуется с текущей декомпозицией backend. Основные риски связаны с доступом к данным, порядком событий аудита, конкурентными запросами frontend и удалением функций, доступных через неявные механизмы Spring.

### Исходные измерения и цели

| Показатель | Состояние на момент ревью | Цель |
|---|---|---|
| Стартовый JS после минификации | 13 734 724 байта | Не более 3 МБ после шага 2 |
| Стартовый JS после gzip | 2 512 802 байта | Не более 0,9 МБ после шага 2 |
| Эксперимент с ленивым DBML | 2 732 706 байт JS, 829 249 байт gzip | Воспроизвести на рабочем коде |
| Получение репозиториев для `GET /api/runs` | До двух дополнительных чтений на Run | Один пакетный запрос репозиториев на страницу |
| Получение актуальных Gate | Загружаются также исторические Gate | SQL выбирает актуальные открытые Gate |
| Чтение аудита для rework и debug continuation | Полная история Run | Только необходимые типы событий и диапазоны последовательности |
| Реестр Benchmark при P проектах | `1 + P` HTTP-запросов за обновление, вложенное чтение полных объектов | Один запрос компактного реестра, постоянное количество SQL-запросов |
| Polling выбранных сущностей | Возможны параллельные запросы и устаревшие ответы | Один запрос на цикл, отмена и проверка актуальности ответа |
| TypeScript | Typecheck проходит | Typecheck проходит |
| ESLint | 0 ошибок, 19 предупреждений | 0 ошибок, без новых предупреждений |

Размеры JS получены из двух production-сборок Vite, во второй ленивый DBML был подключён экспериментально в памяти. Оценки запросов основаны на статическом анализе и подлежат измерению на шаге 1. Время ответа конкретного сервера заранее неизвестно.

## Архитектурные решения

- Сохраняем действующие публичные URI, JSON-контракты, правила авторизации, сортировку и семантику операций. Для компактного Benchmark-реестра вводим дополнительный read endpoint. Существующие операции чтения деталей продолжают обслуживать своих потребителей.
- Получение данных для списков выполняется пакетными запросами через существующие application ports и persistence adapters. SQL получает только необходимые записи. Для detail-операций сохраняются существующие проверки доступности Run, Gate и проекта.
- История аудита остаётся источником порядка стартов попыток по `sequence_no`. Оптимизация запросов сохраняет эту последовательность, трактовку повторных попыток, поведение при неполной истории и действующие транзакционные проверки.
- Тяжёлые возможности SPA загружаются через `import()` в момент первого использования. Публичные экспорты доменов сохраняют архитектурные границы ESLint. Состав стартового бандла отслеживается на основании фактического графа чанков Vite, включая их статические импорты.
- Для периодического чтения данных переиспользуем `frontend/src/shared/lib/useRunPolling.ts`. Сохраняем особенности отдельных протоколов, включая SSE, журналы с курсорами, серверные таймауты и обновление после команд пользователя.
- В аналитике вычисляем факты каждого Run один раз на запрос с сохранением существующих формул, округления и обработки отсутствующей статистики.
- Изменения persistence совместимы с PostgreSQL и H2. Новые индексы добавляем через отдельные Liquibase changeset при подтверждённой необходимости по планам запросов. Изменения данных и схемы для основных оптимизаций не требуются.
- Шаги можно переносить в соответствующие сервисы по мере выполнения [плана декомпозиции](../2026-12-17-service-decomposition/plan.md). Новая структура модулей, распределение datasource, Scheduler и изменение run tick остаются задачами существующих планов. Функции оптимизации реализуем у владельца соответствующего read-контракта один раз.

## Шаги реализации

Имена файлов указаны относительно корня репозитория. Все проверки используют локальные изолированные данные. После каждого шага компилируем затронутые модули, запускаем целевые тесты и фиксируем результат. Изменения разделяем на атомарные Conventional Commits.

### Шаг 1 — Зафиксировать исходное состояние (medium)

**Цель** — получить сравнимые результаты для frontend и backend до начала оптимизации.

**Файлы и методы**

- `frontend/vite.config.ts`, `frontend/package.json` — действующая production-сборка.
- `backend/standalone/src/test/java/ru/hgd/sdlc/runtime/RuntimeControllerTest.java` — сценарии чтения Run.
- `backend/standalone/src/test/java/ru/hgd/sdlc/application/execution/service/RuntimeRoleReviewQueryTest.java` — состояния актуальных Gate.
- `backend/standalone/src/test/java/ru/hgd/sdlc/application/analytics/TeamAnalyticsServiceTest.java` — аналитика за разные периоды.
- `frontend/src/domains/benchmark/hooks/useBenchmarkRegistry.ts` — количество запросов при открытии и обновлении реестра.

**Детали реализации**

1. Выполнить production-сборку с Node 22. Определить entry из `index.html`, измерить raw и gzip, включить в итоговый размер транзитивные статические JS-импорты. Отдельно записать условно загружаемые чанки.
2. На тестовой БД измерить число SQL-запросов и количество возвращённых записей для страниц Run размером 1, 10 и 200. Использовать текущие интеграционные fixtures и тестовый механизм сбора SQL, без включения постоянной подробной SQL-диагностики в приложении.
3. Подготовить сценарий Run с несколькими попытками, закрытыми и открытыми Gate, большим количеством посторонних событий аудита. Записать объём чтения для разрешения rework и debug continuation.
4. Для Benchmark воспроизвести набор из 1, 10 и 50 доступных проектов с различным количеством определений, Run и кейсов. Записать число HTTP- и SQL-запросов при начальном чтении и активном polling.
5. Для аналитики сохранить эталонный ответ на синтетическом наборе нескольких команд и пользователей за 7, 30 и 90 дней, включая автоматические и ручные запуски, пропущенные токены и невалидные JSON. Выполнить несколько одинаковых измерений после прогрева.

**Зависит от** — нет зависимостей.

**Проверка** — исходные результаты воспроизводятся на фиксированных данных. Разбивка SQL и контрольные JSON-ответы пригодны для сравнения последующих шагов. Записать доступность Docker, результаты frontend typecheck/lint и фактическое состояние backend suite.

### Шаг 2 — Отложить загрузку DBML-парсера (medium)

**Цель** — снизить объём JS, необходимого для входа в приложение, примерно на 80% в минифицированном виде.

**Файлы**

- `frontend/src/domains/runtime/code/ui/FilePreview.tsx` — выделить границу ленивой загрузки DBML-превью.
- `frontend/src/domains/runtime/code/ui/DbmlPreview.tsx` — новый небольшой компонент для преобразования DBML, отображения предупреждений, ошибок и Mermaid-диаграммы.
- `frontend/src/domains/runtime/code/model/dbmlToMermaid.ts` — сохранить алгоритм и его тестируемые контракты.
- `frontend/src/domains/runtime/code/model/index.ts`, `frontend/src/domains/runtime/code/index.ts` — убрать статические реэкспорты DBML-парсера, не имеющие production-потребителей.
- `frontend/src/domains/runtime/code/codeDomain.test.ts`, `frontend/src/domains/runtime/code/ui/codeUi.test.tsx` — проверить существующие и асинхронные сценарии preview.

**Детали реализации**

```tsx
const DbmlPreview = lazy(() => import('./DbmlPreview'));

// Ветка рендеринга только для kind === 'dbml'.
<Suspense fallback={<Spin />}>
  <DbmlPreview content={content} />
</Suspense>
```

1. `DbmlPreview` импортирует `dbmlToMermaid` локально. Преобразование повторяется при изменении содержимого файла, промежуточный результат можно мемоизировать по content.
2. Сохранить локализацию предупреждений, обработку ошибки парсинга и rendering Mermaid. Обработать ошибку загрузки чанка через действующий механизм ошибок lazy import либо локальную границу с доступным повтором.
3. Убедиться, что ни один статический путь от приложения или barrel до `@dbml/core` не остался. Markdown, Mermaid, изображения и редактор продолжают открываться своими путями.
4. Проверить смену файла во время загрузки DBML, обновление `suppliedContent`, повторное открытие и ошибочный DBML.

**Зависит от** — шаг 1.

**Проверка**

- `cd frontend && npm test -- src/domains/runtime/code/codeDomain.test.ts src/domains/runtime/code/ui/codeUi.test.tsx`.
- `npm run typecheck`, `npm run lint`, `npm run build` из `frontend/`.
- Стартовый граф содержит не более 3 МБ минифицированного JS и 0,9 МБ gzip при том же способе измерения. DBML-чанк загружается только при открытии соответствующего preview.
- Добавить сценарий Playwright в существующий `testing/e2e/tests/run-code-editor.spec.ts` для отсутствия DBML-запроса при обычном просмотре, открытия `.dbml` и отображения диаграммы. Запустить через `testing/e2e/scripts/run-local.sh -- tests/run-code-editor.spec.ts`.

### Шаг 3 — Сузить стартовые импорты приложения (medium)

**Цель** — убрать из стартового графа части ассистента, Gate/workbench и полноразмерные страницы настроек, которые подключаются через общие экспорты.

**Файлы**

- `frontend/src/app/routes.tsx`, `frontend/src/app/App.tsx` — lazy-маршруты и границы Suspense.
- `frontend/src/domains/assistant/ui/AssistantOverlay.tsx`, `AssistantWindow.tsx`, `AssistantToolbar.tsx`, `frontend/src/domains/assistant/index.ts` — отделить лёгкий launcher и глобальные подписки от окна чата.
- `frontend/src/domains/runtime/gate/index.ts` — проверить зависимость ассистента от нормализации model/session options. При необходимости выделить небольшой публичный entry для общих типов и функций.
- `frontend/src/domains/platform/settings/index.ts`, `frontend/src/domains/platform/settings/first-run/FirstRunSetupEntry.tsx` — открыть лёгкий публичный entry для first-run guard отдельно от страницы Settings.
- `frontend/src/app/appMisc.test.tsx`, `frontend/src/domains/assistant/hooks/assistantHooks.test.tsx`, `frontend/src/domains/assistant/assistantDomain.test.ts`, `frontend/src/domains/platform/settings/first-run/FirstRunSetupEntry.test.tsx` — regression coverage.

**Детали реализации**

1. `AssistantOverlay` сохраняет глобальные UI-флаги, capability/proposal subscription и прогрев моделей. `AssistantWindow` лениво монтируется при открытии с собственной границей Suspense, чтобы открытый экран продолжал работать во время загрузки окна.
2. Проверить фактические статические зависимости через `@domains/runtime/gate`. Отделить общие функции выбора модели/сессии от Gate UI там, где это устраняет загрузку лишних чанков и соответствует текущим правилам импортов.
3. Перевести `FirstRunSetupEntry` на узкий публичный entry. Страницы `FirstRunSetupPage` и `SettingsPage` остаются lazy; сохранить редирект, проверку прав и повторное чтение статуса.
4. Измерить эффект каждой границы отдельно. Если Rollup продолжает объединять модуль из-за статических импортов, устранить подтверждённую цепочку. Сохранить работу `lazyWithRetry` и восстановления устаревшей вкладки после обновления приложения.

**Зависит от** — шаг 2.

**Проверка** — cold navigation Login/Overview, first-run setup, открытие Settings, ассистент в обычном режиме и на Gate, восстановление после ошибки lazy import. Целевые Vitest, typecheck, lint и production build проходят. Стартовый raw и gzip не увеличились по сравнению с шагом 2, а тяжёлые модули отсутствуют в статическом графе до использования соответствующей функции.

### Шаг 4 — Оптимизировать чтение списка Run и актуальных Gate (medium)

**Цель** — устранить N+1 при получении репозиториев и передачу исторических Gate, сохранив существующий DTO списка Run.

**Файлы**

- `backend/core/src/main/java/ru/hgd/sdlc/application/execution/port/out/RunRepositoryRepository.java`.
- `backend/core/src/main/java/ru/hgd/sdlc/adapters/persistence/execution/RunRepositoryJpaRepository.java`, `RunRepositoryRepositoryImpl.java`.
- `backend/core/src/main/java/ru/hgd/sdlc/application/execution/port/out/ExecutionGateInstanceRepository.java`.
- `backend/core/src/main/java/ru/hgd/sdlc/adapters/persistence/execution/GateInstanceJpaRepository.java`, `GateInstanceRepositoryImpl.java`.
- `backend/core/src/main/java/ru/hgd/sdlc/application/execution/port/in/ExecutionRunReadUseCase.java`, `backend/core/src/main/java/ru/hgd/sdlc/application/execution/service/RunReadQueryService.java`.
- `backend/control-plane/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RuntimeController.java`, `RuntimeReadMapper.java`.
- `backend/standalone/src/test/java/ru/hgd/sdlc/adapters/persistence/execution/RunRepositoryRepositoryTest.java` — проверить пакетную выдачу репозиториев и порядок alias.
- `backend/standalone/src/test/java/ru/hgd/sdlc/runtime/RuntimeControllerTest.java`, `backend/standalone/src/test/java/ru/hgd/sdlc/application/execution/service/RuntimeRoleReviewQueryTest.java` — проверить RBAC и состояния Gate.

**Детали реализации**

1. Добавить запрос репозиториев по коллекции Run с порядком `runId`, `selectionOrder`, `alias`. Пустой список обрабатывается до обращения к БД. Добавить пакетный метод именно в порт чтения списка `ExecutionRunReadUseCase`.

```java
List<RunRepositoryEntity> findByRunIdInOrderByRunIdAscSelectionOrderAscAliasAsc(Collection<UUID> runIds);
Map<UUID, List<RunRepositoryEntity>> findRunRepositoriesByRunIds(Collection<UUID> runIds);
```

2. `RunReadQueryService` группирует один результат по `runId`. `RuntimeController.toRunResponses` передаёт только идентификаторы из уже авторизованной страницы Run и использует подготовленную карту. Отсутствие репозиториев отображается существующим образом. Detail-метод по одному `runId` сохраняет проверку существования и свою сигнатуру.
3. Добавить выборку актуальных Gate по `runId` и набору `OPEN_GATE_STATUSES`. Выбор последнего Gate выполнять в БД по `openedAt` с согласованным детерминированным разрешением равенства времени. Предпочтителен JPQL с коррелированным условием по последнему открытому событию, либо SQL с `row_number()` при подтверждённой совместимости в обеих БД. Проверить single-run и batch-выдачу для одинаковых timestamps. Исторический метод `findByRunIdInOrderByOpenedAtDesc` нужен cleanup/analytics и сохраняется.
4. Проверить, что payload актуального Gate, данные репозиториев, failure snapshot availability и сокрытие ACP metadata от непривилегированных пользователей остаются эквивалентными исходному REST-ответу.
5. Проверить существующие индексы `idx_gate_instances_run`, `idx_gate_instances_status_role`, `idx_run_repositories_run` на реалистичных данных. Для новых запросов использовать `EXPLAIN (ANALYZE, BUFFERS)` на изолированном PostgreSQL. Отдельный changeset добавлять, если индекс действительно необходим.

**Зависит от** — шаг 1, независимо от шагов 2–3.

**Проверка**

- `cd backend && ./gradlew :standalone:test --tests '*RunRepositoryRepositoryTest' --tests '*RuntimeRoleReviewQueryTest' --tests '*RuntimeControllerTest'`.
- Добавить проверку SQL-бюджета для страниц 1/10/200. Чтение репозиториев выполняется одним запросом, чтение Gate — одним запросом, число дополнительных запросов к Run не растёт со страницей. Проверить Run с нулём/несколькими repo, с закрытыми Gate, с несколькими открытыми Gate (если такие данные существуют), фильтрами и team scope.
- PostgreSQL и H2 дают одинаковый REST-результат. Проверить новые запросы PostgreSQL-тестом `RunListReadPostgresTest` по существующему шаблону Testcontainers. Запросы списка сохраняют текущую пагинацию, сортировку и 404 для существующих detail-проверок.

### Шаг 5 — Сузить чтение аудита для операций Runtime (high)

**Цель** — сократить чтение истории Run внутри rework, восстановления, продолжения и отклонения команд Gate, сохранив все проверки порядка попыток и конкурентных изменений.

**Файлы**

- `backend/core/src/main/java/ru/hgd/sdlc/application/execution/port/out/ExecutionAuditEventRepository.java`.
- `backend/core/src/main/java/ru/hgd/sdlc/adapters/persistence/execution/AuditEventJpaRepository.java`, `AuditEventRepositoryImpl.java`.
- `backend/core/src/main/java/ru/hgd/sdlc/application/execution/support/CurrentRunLineService.java`, `CheckpointAudit.java`.
- `backend/worker/src/main/java/ru/hgd/sdlc/application/execution/support/ReworkAuditSourceResolver.java`, `DebugContinuationOptionsService.java`.
- `backend/worker/src/main/java/ru/hgd/sdlc/application/execution/RunNodeTransitionTxService.java`.
- `backend/worker/src/main/java/ru/hgd/sdlc/application/execution/service/DebugContinuationTxService.java`, `OwnedGateInputTransitions.java`.
- `backend/standalone/src/test/java/ru/hgd/sdlc/application/execution/support/CurrentRunLineServiceTest.java`, `DebugContinuationOptionsTest.java`, `backend/standalone/src/test/java/ru/hgd/sdlc/runtime/PerAttemptReworkIntegrationTest.java`, `PerAttemptReworkTransitionIntegrationTest.java`, семейство `DebugContinuation*Test`.

**Детали реализации**

1. Для каждого внутреннего потребителя полной истории описать реально используемые `eventType`, границы `sequenceNo`, `nodeExecutionId`, `gateId` и поля payload. Добавить минимальный набор параметризованных repository-методов под эти запросы.

```java
List<AuditEventEntity> findByRunIdAndEventTypeOrderBySequenceNoAsc(UUID runId, String eventType);
List<AuditEventEntity> findByRunIdAndEventTypeAndSequenceNoGreaterThanOrderBySequenceNoAsc(
        UUID runId, String eventType, long sequenceNo);
```

2. `ReworkAuditSourceResolver` сохраняет выбор последнего `revisit_requested`, а последующие старты попыток читает по типу и `sequenceNo > latest.sequenceNo`. Проверка `node_id` и соответствия попытки остаётся прежней.
3. `CurrentRunLineService` работает только со стартами `node_execution_started`. Сохранить выявление отсутствующего anchor/source, порядок по аудиту, исключённые попытки, пакетное получение NodeExecution и соответствующие конфликты.
4. В `RunNodeTransitionTxService` искать старт источника и более поздние события целевыми запросами. Для проверки последующих попыток получать необходимые NodeExecution пакетом. Отсутствующая попытка по-прежнему приводит к конфликту согласно текущему контракту.
5. Остальные перечисленные потребители мигрировать по одному после сверки их правил. Для `OwnedGateInputTransitions.reportBlocked` выбрать события указанного Gate нужного типа, сохранив дедупликацию по `command_id` и `code` внутри текущей транзакции. `DebugContinuationOptionsService`, `DebugContinuationTxService`, `CheckpointAudit` сохраняют правила разрешения checkpoint и восстановления истории исполнения. Публичные операции чтения аудита и потребители полной истории сохраняют действующие API.
6. Оценить индекс `(run_id, event_type, sequence_no)` на PostgreSQL относительно существующих индексов `uq_audit_events_run_seq` и `idx_audit_events_run_type_time`. При необходимости добавить Liquibase changeset вместе с запросами. Существующую транзакционную изоляцию и порядок блокировок не изменять.

**Зависит от** — шаг 1. Согласовать файлы переходов Run с [планом run tick lifecycle](../2026-12-16-run-tick-lifecycle/plan.md) при объединении изменений.

**Проверка**

- `cd backend && ./gradlew :standalone:test --tests '*CurrentRunLineServiceTest' --tests '*PerAttemptRework*Test' --tests '*DebugContinuation*Test' --tests '*AiNodeExecutionServiceTest'`.
- Проверить SQL-тестом много посторонних событий, повторный revisit одного узла, пропущенный start, одинаковое время событий, заблокированную команду и изменение Run между подготовкой workspace и фиксацией перехода. Количество возвращаемых записей для выборки стартов зависит от количества стартов, а не от общего количества событий аудита.
- `testing/e2e/scripts/run-local.sh -- tests/flow-debug-continuation.spec.ts tests/gate-human-input.spec.ts tests/gate-multireview.spec.ts`.

### Шаг 6 — Удалить подтверждённый неиспользуемый код и зависимости (medium)

**Цель** — устранить остатки предыдущих рефакторингов, сократить поверхность поддерживаемого кода и число тестов устаревшей реализации.

**Backend**

| Файл | Действие |
|---|---|
| `backend/core/src/main/java/ru/hgd/sdlc/domain/shared/util/SemverUtil.java` | Удалить после повторного поиска вызовов |
| `backend/core/src/main/java/ru/hgd/sdlc/domain/execution/ReworkSessionPolicyConverter.java` | Проверить отсутствие ссылок в entity, `orm.xml` и persistence metadata, удалить конвертер с `autoApply = false` |
| `backend/control-plane/src/main/java/ru/hgd/sdlc/application/settings/CatalogValidationService.java` | Удалить `validateRule()` совместно с единственным потребляемым ею `backend/core/src/main/resources/schemas/rule.schema.json` после сверки оставшихся ссылок |
| `backend/core/src/main/java/ru/hgd/sdlc/application/settings/SystemSettingStore.java` | Удалить `getPromptLanguageSetting`, `getBenchJudgeFlow`, `getCatalogRepoUrlSetting`, `getCatalogDefaultBranchSetting`, `getCatalogVerifyChecksumSetting`, `getCatalogPublishModeSetting`, подтвердив отсутствие reflective callers |
| `backend/worker/src/main/java/ru/hgd/sdlc/application/execution/service/AiNodeExecutionService.java` | Удалить неиспользуемый `capitalize()` |
| `backend/standalone/build.gradle.kts` | Удалить `spring-shell-starter`, если нет команд и внешнего контракта CLI |
| `backend/app-resources/application.yml` | После удаления Spring Shell убрать `spring.shell.*` |
| `backend/standalone/src/test/java/ru/hgd/sdlc/bootstrap/SpringShellStartupConfigurationTest.java` | Удалить вместе с зависимостью тест отключения её runners |

Вызовы settings для чтения/записи тех же параметров и схемы других видов ресурсов остаются рабочими. Исторические Liquibase changeset к очистке данного шага не относятся.

**Frontend**

| Файл | Действие |
|---|---|
| `frontend/src/domains/catalog/editor/hooks/catalogEditorReducer.ts` | Удалить 223 строки реализации, не подключённой к `useCatalogEditor`, и собственный `catalogEditorReducer.test.ts` после проверки покрытия рабочего редактора |
| `frontend/src/domains/runtime/run-detail/ui/AdapterSummary.tsx` | Сверить с `ExternalGatePanel.tsx` и актуальным UX. Принять решение о ненужности или восстановлении требуемых деталей результата (список падений тестов, ссылки, console excerpt). Удалять только подтверждённый остаток и изолированные тесты на него |
| `frontend/src/domains/runtime/lib/flowSerializer.ts` | Удалить `alignMainEdgeContinuations()` и локальные функции, используемые только ею, сохранив действующий ELK layout и маршрутизацию |
| `frontend/src/domains/benchmark/api/benchmarkApi.ts` | Удалить клиентские функции `getBasket`, `listBenchmarkRuns`, `getBenchmarkRun` при отсутствии вызовов. Публичные серверные endpoints сохраняются |
| `frontend/package.json`, `frontend/package-lock.json` | Удалить прямую devDependency `@types/js-yaml`, если повторные typecheck и сборка подтверждают её ненужность |

**Детали реализации**

1. Повторить поиск использований каждого кандидата в Java, TS, ресурсах, тестах, схемах, конфигурации Spring и публичных реэкспортах на актуальном HEAD. Если появился рабочий потребитель, уточнить решение применительно к нему.
2. Удалять код и его неактуальные тесты вместе, сохраняя проверку действующих пользовательских сценариев. Например, тесты `AdapterSummary` удалить только после определения, какие из них проверяют ещё действующие требования внешнего Gate.
3. Отдельно проверить запуск standalone JAR после исключения Spring Shell. Проверка должна включать обычный старт приложения, а также существующий launch process для command nodes, который реализован независимо от Spring Shell.
4. Разделить изменения по backend, frontend и зависимостям. Lockfile обновить штатным менеджером пакетов и проверить чистую установку `npm ci`.

**Зависит от** — шаг 1, frontend-очистку удобно завершить после шагов 2–3. Изменения в тех же файлах с шагом 5 выполнять последовательно.

**Проверка** — `cd backend && ./gradlew test :standalone:bootJar -PskipFrontend=true`. `cd frontend && npm ci && npm run typecheck && npm run lint && npm test && npm run build`. Пройти целевые `testing/e2e/scripts/run-local.sh -- tests/catalog-lifecycle.spec.ts tests/flow-authoring-ui.spec.ts tests/external-gate-jenkins.spec.ts`. Состав готового JAR и npm manifest соответствует списку удалённых зависимостей, схема и публичные контракты не изменились.

### Шаг 7 — Унифицировать HTTP polling и отмену запросов (medium)

**Цель** — исключить накопление параллельных запросов и применение ответа от устаревшей сущности. При этом сохранить немедленное начальное чтение, обновление после команд и действующие интервалы.

**Файлы**

- `frontend/src/shared/lib/useRunPolling.ts`, `useRunHooksPolling.ts`, `useRunHooksPolling.test.ts`.
- `frontend/src/shared/api/request.ts` — проверить прохождение `AbortSignal` через GET и OIDC retry.
- `frontend/src/domains/project/pipeline/hooks/useProductPipeline.ts`, `frontend/src/domains/project/pipeline/api/pipelineApi.ts`.
- `frontend/src/domains/runtime/run-detail/ui/ExternalGatePanel.tsx`.
- `frontend/src/domains/overview/OverviewPage.tsx`.
- `frontend/src/domains/benchmark/hooks/useBenchmarkCase.ts`, `useBenchmarkDefinition.ts`, `useBenchmarkRun.ts`, `useBenchmarkRegistry.ts`, `frontend/src/domains/benchmark/api/benchmarkApi.ts`.
- `frontend/src/domains/project/pipeline/hooks/useProductPipeline.test.tsx`, `frontend/src/domains/runtime/run-detail/ui/runDetailUi.test.tsx`, `frontend/src/domains/benchmark/ui/Benchmark*Page*.test.tsx`.

**Детали реализации**

1. Добавить необязательный `AbortSignal` к используемым GET-функциям и передавать его в `apiRequest`. Сохранить сигнатуры для существующих вызовов без signal.
2. Перевести регулярные асинхронные запросы из `setInterval` на общий `useRunPolling`. Начальная загрузка выполняется один раз. После ответа пересчитывается `enabled` в соответствии с актуальным статусом Run, Benchmark или Gate. Скрытая вкладка приостанавливает polling, возвращение вкладки возобновляет обновление.
3. Для ручной загрузки и обновления после действия использовать ту же идентичность сущности и поколение запроса. Позднее завершение GET старого `runId`, `caseId`, определения, Gate или предыдущего поколения не меняет state, loading или error текущего объекта. Отмена запроса не порождает пользовательское сообщение об ошибке.
4. Сохранить особый протокол `useJudgeAttemptLog` с offsets, paging, обработкой обрезанного файла и защитой от перекрытия. Изменять транспорт журнала только при обнаружении конкретной проблемы. Аналогично оставить отдельными SSE/NDJSON и таймеры UI-анимаций.
5. Исправить обнаруженные предупреждения hooks в изменяемых участках, если они относятся к stale closure или cleanup. Для остальных предупреждений сохранить текущий baseline до отдельного подтверждения правил использования ref.

**Зависит от** — шаг 1. Выполнить перед переходом Benchmark Registry на новый контракт.

**Проверка** — Vitest c fake timers и deferred promises проверяет, что при ответе через время дольше интервала одновременно существует только один polling-запрос. Дополнительные сценарии проверяют переключение сущности до ответа, unmount, отмену, stop при terminal status, ошибку и восстановление, обновление после mutation, отсутствие запросов в скрытой вкладке и начальную загрузку в каждом режиме. Запустить typecheck, lint и `testing/e2e/scripts/run-local.sh -- tests/product-owner-profile-journey.spec.ts tests/external-gate-callback.spec.ts`.

### Шаг 8 — Компактный серверный реестр Benchmark (high)

**Цель** — устранить HTTP fan-out `1 + P` и вложенные SQL-вызовы `BenchmarkDefinitionService.list() → get() → listForBenchmark() → get() → cases()`, формирующие тяжёлые DTO списка.

**Файлы**

- `backend/control-plane/src/main/java/ru/hgd/sdlc/adapters/rest/benchmark/BenchmarkDefinitionController.java` — дополнительный `GET /api/benchmark/benchmarks/registry`.
- `backend/core/src/main/java/ru/hgd/sdlc/application/benchmark/BenchmarkDefinitionService.java`, `BenchmarkRunQueries.java` — пакетные read queries для реестра и вычисление итогов. Выделить локальный сервис чтения только если размер/ответственность текущего класса этого требуют.
- `backend/core/src/main/java/ru/hgd/sdlc/application/authz/AuthorizationService.java` — существующий `listAccessibleProjects(User)` и проверки проектного scope.
- `frontend/src/domains/benchmark/api/benchmarkApi.ts`, `frontend/src/domains/benchmark/model/benchmarkTypes.ts`, `frontend/src/domains/benchmark/hooks/useBenchmarkRegistry.ts`, `frontend/src/domains/benchmark/ui/BenchmarkRegistryPage.tsx` — новый компактный контракт и обновление списка.
- `backend/standalone/src/test/java/ru/hgd/sdlc/application/benchmark/BenchmarkDefinitionServiceTest.java`, `WorkerBenchmarkPostgresTest.java`, `frontend/src/domains/benchmark/api/benchmarkApi.test.ts`, `frontend/src/domains/benchmark/ui/BenchmarkRegistryPage.navigation.test.tsx`.

**Детали реализации**

1. Контроллер получает авторизованные проекты через существующий сервис доступа. Передаёт только их идентификаторы в query service. При пустом scope вернуть пустой реестр. Сохранить действующий `@PreAuthorize` для ADMIN/FLOW_CONFIGURATOR и существующий endpoint с `projectId` для прежних потребителей. Возвращать список доступных проектов в новом ответе, чтобы все значения для фильтра обновлялись с актуальным scope за один запрос.
2. DTO строки реестра содержит только используемые экраном данные.

```java
record RegistryRow(UUID id, UUID projectId, Instant updatedAt,
                   String referenceFlow, String challengerFlow, String gateMode,
                   long basketCaseCount, long runCount, long completedRunCount,
                   long runCaseCount, long assistanceRequiredRunCount,
                   Instant latestHealthCheck, String lastRunStatus, boolean hasRunningRun) {}
```

3. Использовать `benchmarks`, `benchmark_baskets`, `benchmark_basket_cases`, `benchmark_runs`, `benchmark_run_cases`. Получать определения и предагрегированные показатели пакетно по всем разрешённым project IDs с ограниченным числом запросов. Использовать отдельные агрегаты корзины, Run и кейсов перед объединением, чтобы исключить умножение строк при JOIN. `config_json` читать один раз для `challengerFlow` и `gateMode`, без передачи полного конфига и env в DTO.
4. Сохранить смысл текущих метрик. `assistanceRequiredRunCount` — число Run, имеющих хотя бы один кейс `ASSISTANCE_REQUIRED`. `runCaseCount` — все кейсы Run. `basketCaseCount` — текущие кейсы корзины. `lastRunStatus` соответствует самому позднему Run по текущему `created_at DESC`, с согласованным разрешением равного времени. `latestHealthCheck` — максимальный `health_checked_at` среди кейсов. Пустые связи дают нулевые счётчики и null статуса/времени.
5. `useBenchmarkRegistry` получает реестр одним HTTP-вызовом, использует polling шага 7 при наличии активных Run. `BenchmarkRegistryPage` сохраняет сортировку по `updatedAt`, фильтр проекта, ссылки, локализацию, показатели карточек и пагинацию. Действия на detail-страницах продолжают получать полный контракт по существующим URI.
6. Проверить существующие индексы `idx_benchmarks_project`, `idx_benchmark_runs_definition` и `uq_benchmark_case_ordinal`. Для нового чтения добавить индексы только на основе измерения SQL.

**Зависит от** — шаги 1 и 7. При декомпозиции backend разместить read query у владельца Benchmark, получать разрешённые проекты пакетным контрактом Platform.

**Проверка**

- Сравнить значения таблиц и карточек старого и нового реестров на исходных данных. Проверить Benchmark без Run, завершённые и активные Run, несколько кейсов помощи в одном Run, пустой проект и изменение разрешённых проектов.
- Один HTTP-вызов на первичную загрузку и один на цикл обновления при 1/10/50 проектах. SQL-бюджет постоянен при увеличении числа проектов и определений на тестовом наборе. Новый JSON не содержит конфиги, сырые кейсы, env, verdicts и остальные detail-поля.
- Запустить целевые Java/Vitest тесты из списка файлов. Проверить H2/PostgreSQL одинаковым набором данных и запрет доступа для неподходящей роли и проекта.

### Шаг 9 — Оптимизировать вычисление командной аналитики (medium)

**Цель** — исключить повторные проходы по общему набору Run и повторный разбор `tokenUsageJson` при вычислении метрик summary, team, member и automation.

**Файлы**

- `backend/core/src/main/java/ru/hgd/sdlc/application/analytics/TeamAnalyticsService.java`.
- `backend/core/src/main/java/ru/hgd/sdlc/application/analytics/port/out/AnalyticsRunRepository.java`.
- `backend/core/src/main/java/ru/hgd/sdlc/adapters/persistence/analytics/AnalyticsRunJpaRepository.java`.
- `backend/standalone/src/test/java/ru/hgd/sdlc/application/analytics/TeamAnalyticsServiceTest.java`.
- `backend/standalone/src/test/java/ru/hgd/sdlc/adapters/rest/analytics/AnalyticsControllerTest.java`.

**Детали реализации**

1. После чтения `findFinished()` однократно сгруппировать Run по teamId, внутри команды — по automation/username. Аналогично сгруппировать активных пользователей по команде. Сохранить список бывших участников с запусками, активных участников без запусков, сортировку и scopes.
2. Для каждого Run один раз разобрать JSON статистики токенов. Сформировать небольшой внутренний record фактов с total/input/output, известностью отдельных показателей, рассчитанными интервалами и intervention counts. Переиспользовать эти факты в расчёте каждого уровня. Учесть различия текущей валидации `tokens()` и `tokenComponent()`, включая Long range, `known`, `missing_node_executions` и альтернативные cache aliases.
3. Сохранить семантику percentile/median, округления, периодов UTC, null при отсутствии данных, coverage и разделения автоматических/ручных запусков. SQL-агрегацию percentiles и интервенций переиспользовать.
4. Для `memberRuns` добавить узкую DB-выборку по `username` и признаку ручного запуска, сохранив обязательные фильтры project IDs, режима debug, benchmark, статусов и окна времени. Переиспользовать общий projection `AnalyticsRun`; порядок карточек/деталей остаётся прежним.
5. Ограничить объём изменений текущим read use case и сверить результат с эталоном шага 1. Расширение аналитики через materialized views или отдельное хранилище потребуется только при подтверждённой нагрузке после оптимизации.

**Зависит от** — шаг 1. Можно реализовать независимо от шагов frontend и Benchmark.

**Проверка** — `cd backend && ./gradlew :standalone:test --tests '*TeamAnalyticsServiceTest' --tests '*AnalyticsControllerTest'`. Дополнить сценарии невалидным JSON, частично известными токенами, нулевыми значениями, исключёнными Run, бывшими пользователями, автоматизацией и границами периодов. Публичные JSON-ответы на эталоне совпадают. На больших наборах нет повторного парсинга одного Run на каждом уровне, а выборка memberRuns не материализует запуски других участников. Записать сравнимые измерения времени и объёма данных после прогрева.

### Шаг 10 — Автоматизировать контроль неиспользуемого кода и размера frontend (medium)

**Цель** — обнаруживать появление остаточных модулей и случайные eager imports в последующих изменениях.

**Файлы**

- `frontend/package.json`, `frontend/package-lock.json` — devDependency Knip и команда `npm run check:unused`.
- `frontend/knip.json` (новый) — entry points, плагины и необходимая конфигурация проекта.
- `frontend/vite.config.ts` и/или небольшой проверочный скрипт в `frontend/scripts/` — измерение статического графа entry из фактической Vite-сборки.
- `.gitverse/workflows/ci.yml` — `frontend-checks` и `frontend-build`.
- `backend/standalone/build.gradle.kts` — синхронизировать исключения общего тестового task и включения `postgresMigrationTest` в соответствии с назначением каждого теста. `AiClarificationMigrationPostgresTest` сейчас включён в отдельный task, но отсутствует среди трёх исключений общего task. Зафиксировать единственный источник списка при подтверждении отдельного режима выполнения.

**Детали реализации**

1. Подобрать версию Knip, совместимую с Node 22 и установленной версией TypeScript. Конфигурация распознаёт `src/app/main.tsx`, Vite config, tsconfig aliases, worker imports, lazy routes, CSS/assets и Vitest fixture entry points. Вывод анализируется отдельно для production-only и test-only модулей.
2. Проверить кандидатов из первого отчёта вручную. Удалять доказанный dead code. Для framework entry point, runtime import или test fixture настроить адресное правило с короткой причиной. Скрипт проверки должен выявлять неиспользуемые экспорты и зависимости, а не просто скрывать вывод.
3. После получения воспроизводимого baseline добавить `npm run check:unused` в `frontend-checks`. Проверить, что искусственный неиспользуемый экспорт и неиспользуемая прямая dependency распознаются анализатором, а существующие динамические entry не вызывают ложного отказа CI.
4. В `frontend-build` сохранять минимальный отчёт raw/gzip и граф статических чанков. После шагов 2–3 установить измеренный baseline с небольшим запасом и проверку отсутствия DBML в статическом графе. Изменение бюджета сопровождается объяснением причины и новым измерением.
5. Сверить Gradle task миграций с `.gitverse/workflows/ci.yml`. При исключении `AiClarificationMigrationPostgresTest` из общего task сохранить его обязательный запуск в `:standalone:postgresMigrationTest` и обновить описание команд в репозитории. Проверить отсутствие случайных пропусков остальных миграционных сценариев.

**Зависит от** — шаги 2, 3 и 6. Итоговый бюджет проверяется также после шагов 7–8.

**Проверка** — чистая установка, `npm run typecheck`, `npm run lint`, `npm run check:unused`, `npm test`, `npm run build` и проверка размера завершаются успешно. Миграционные тесты PostgreSQL запускаются соответствующим task при доступном Docker. Новые проверки выполняются существующими CI jobs.

### Шаг 11 — Очистить исторические режимы исполнения (high)

Детальный порядок выполнения после завершения декомпозиции backend, включая реестр переноса и удаления исторических тестов, описан в [плане удаления исторических режимов исполнения](../2026-12-18-worker-execution-legacy-cleanup/plan.md).

**Цель** — исключить production-ветвления, существующие для старых тестовых реализаций, после подтверждения эквивалентного покрытия актуальной модели исполнения.

**Файлы и области**

- `backend/shared-kernel/src/main/java/ru/hgd/sdlc/application/execution/support/WorkerExecutionMode.java`.
- `backend/runtime-composition/src/main/java/ru/hgd/sdlc/bootstrap/WorkerSchemaRuntimeConfiguration.java`, `WorkerSchemaAdmission.java`, `WorkerSchemaMarkers.java`.
- `backend/standalone/src/main/java/ru/hgd/sdlc/bootstrap/ApplicationRoleComponentFilter.java`, `RuntimeSchedulingConfig.java`, `WorkerRuntimeConfiguration.java`, `StandaloneV2RunConfiguration.java`.
- `backend/modules/orchestration/execution/src/main/java/ru/hgd/sdlc/application/execution/service/AiNodeExecutionService.java` и другие production-потребители `WorkerExecutionMode`, `PreviousSchema`, `Managed`, `V2Schema` и `*_EXPRESSION`.
- `backend/standalone/src/test/resources/worker-execution-test-fixtures`, исторические конфигурации и тестовые реализации в `backend/standalone/src/test/java`.
- `backend/standalone/src/test/java/ru/hgd/sdlc/ArchitectureTest.java`, `runtime/RuntimeArchitectureTest.java`, role/split PostgreSQL suites.

**Детали реализации**

1. Актуализировать инвентарь 79 production-файлов, использующих условия/выражения `WorkerExecutionMode`. Различить обязательную ролевую конфигурацию API/Worker, актуальные ограничения схемы V2 и ветки, активируемые только test resource `worker-execution-test-fixtures`. Удаление прежних Scheduler-регистраций принято в объём этого шага.
2. Составить таблицу соответствия действующих LEGACY/FOUNDATION сценариев и V2 тестов с обязательными проверками по Run lifecycle, переходам Gate, публикации, rework, OIDC/ролевой авторизации, Benchmark, Scheduler и recovery. При отсутствии V2 эквивалента сначала перенести проверку на реальный V2 путь.
3. Сохранить проверки применения master, целостности действующей схемы и повторного старта V2. Перенос данных из выведенных режимов исполнения больше не является требованием, допустима переинициализация их баз. Удалить старые production branches по типу компонента после переноса его проверок. Сохранить актуальный формат долговечных Run, fencing и текущий контракт запуска. Применённые production changesets и checksums сохраняются.
4. После устранения всех нужных старых зависимостей снять условия `V2Schema`/`Managed`, упростить соответствующие injection settings и убрать production-проверку test fixture marker. Сохранить эквивалентные ограничения роли приложения и admission актуальной схемы.
5. Выполнить этот шаг как последовательность небольших изменений (по компонентам). При активной декомпозиции включить его в соответствующие этапы переноса модулей, чтобы те же branches и fixtures не очищать дважды.

**Зависит от** — доступная V2 реализация каждого сценария и перенос его интеграционных проверок. Согласуется с планами [Run Lifecycle](../2026-12-16-run-tick-lifecycle/plan.md), [Scheduler](../2026-12-17-scheduler-module/plan.md) и [декомпозиции](../2026-12-17-service-decomposition/plan.md). Шаги 1–10 можно завершить независимо от полного перехода тестов.

**Проверка** — `cd backend && ./gradlew test :verifyBackendModuleGraph`, актуальные role/split PostgreSQL integration suites, миграционные проверки по принятому контракту релиза и E2E в изолированной среде. Автоматическими тестами проверяются реальный V2 runtime, повторный старт с данными V2, авторизация по ролям, обслуживание workspace, единственная актуальная модель Scheduler и отсутствие исторических runtime-ветвей на production classpath. Зафиксировать таблицу переноса тестов и результаты исполнения новых сценариев по матрице детального плана.

## Риски и способы их снижения

| Риск | Вероятность | Воздействие | Способ снижения |
|---|---|---|---|
| DBML оказался в entry через сторонний barrel | medium | high | Измерить транзитивный статический граф и проверять его в CI |
| Ленивый UI сбрасывает состояние, падает после deployment или блокирует основной экран | medium | medium | Локальный Suspense, действующее восстановление чанков, тесты переключений |
| Batch-запрос расширяет видимость Run или Benchmark | low | high | Передавать только авторизованные IDs, проверять team scope и роли, сравнить API |
| Выбор последнего Gate или порядка попыток меняется при совпадающем времени | medium | high | Детерминированный порядок Gate, `sequence_no` для попыток, проверки повторов и исключений |
| Уменьшение SQL-выборки меняет обработку неполной истории | medium | high | Сценарии пропущенных, исключённых и устаревших попыток в исходных интеграционных тестах |
| Polling позже обнаруживает terminal status или перезаписывает результат команды | medium | high | Единое поколение request+entity, AbortSignal и проверки deferred responses |
| Компактный Benchmark DTO меняет подсчёт Run/кейсов или теряет пустые проекты | medium | medium | Сверка старого и нового ответа, предварительная агрегация связей, role regression |
| Оптимизация аналитики меняет покрытие метрик или округление | medium | high | Сохранение эталонного JSON и тесты с пропусками, null и неверными источниками |
| Удаление компонента скрывает недостающую возможность UI, а tests-only реализация маскирует регрессию | medium | medium | Сверить требования и реальный UI перед удалением, перенести требуемые проверки |
| Очистка LEGACY/FOUNDATION одновременно с переносом модулей создаёт длительные конфликты и пропуск сценариев | high | high | Перенос проверок V2 по компонентам, выполнение у владельца в целевой архитектуре |
| Индекс замедляет запись событий или несовместим с H2 | low | medium | Проверить PostgreSQL план, объём индекса на типовых данных и применимость Liquibase в обеих БД |

## Критические точки

1. Ранний результат — шаг 2. Эффект уже подтверждён экспериментальной сборкой, поэтому этот этап имеет максимальный приоритет и минимальную зависимость от backend.
2. Шаг 4 завершает изменение пути чтения списка Run и должен включать проверку SQL-бюджета. Оба запроса, репозиториев и открытых Gate, необходимы для достижения цели.
3. Шаг 5 включает критические проверки согласованности Runtime. Пакетное чтение и SQL-фильтры проходят отдельную приёмку на V2 rework/continuation до объединения с изменениями жизненного цикла Run.
4. Шаг 7 предшествует шагу 8, чтобы новый Benchmark endpoint использовался через корректный цикл запросов. Изменения DTO проходят по отдельному коммиту от миграции polling.
5. Решение об `AdapterSummary` принимается по действующим требованиям External Gate. Если подробная сводка нужна пользователю, подключить её к рабочему UI с тестом, охватывающим реальный маршрут.
6. Шаг 11 — долгосрочная часть работы, согласованная с декомпозицией. До удаления production-веток должен существовать соответствующий V2 тестовый контракт для каждого защищаемого сценария.

## Итоговые критерии готовности

- [ ] Есть отчёт сравнения исходных и итоговых измерений, выполненных одинаковым способом и на одних данных.
- [x] Стартовый фронтенд-бандл укладывается в бюджет шага 2. DBML загружается при открытии preview, ассистент и настройки используют отдельные ленивые границы. Обычный вход, маршрутизация и переключение файлов работают.
- [x] `GET /api/runs` получает репозитории и актуальные Gate пакетно. REST-представление, сортировка, visibility, RBAC и детальное чтение совпадают с текущими контрактами. SQL-бюджет подтверждён.
- [x] Rework/continuation читают только необходимые события аудита и сохраняют порядок, проверки конфликтов, восстановление и isolation.
- [x] Подтверждённый неиспользуемый код и зависимости удалены. Сценарии, функциональность которых требуется, имеют рабочих потребителей и соответствующие тесты.
- [x] Polling выбранных экранов имеет один активный запрос, останавливается/возобновляется по действующей семантике и игнорирует устаревшие ответы.
- [x] Benchmark Registry получает один компактный ответ за цикл и сохраняет все показатели и права доступа. Его SQL-бюджет проверен.
- [x] Значения командной аналитики совпадают с результатами существующих и новых сценариев, повторной обработки одного Run по уровням нет.
- [x] Проверка Knip и автоматический контроль размера/состава frontend включены в CI.
- [x] В актуальной архитектуре очищены production-ветки исторического исполнения после переноса необходимых V2 тестов. Приёмка выполнена по [детальному плану](../2026-12-18-worker-execution-legacy-cleanup/plan.md).
- [x] `cd backend && ./gradlew test :verifyBackendModuleGraph` проходит, `:standalone:postgresMigrationTest` выполнен с Docker. Подтверждены PostgreSQL role/split сценарии, затронутые оптимизациями.
- [x] `cd frontend && npm ci && npm run typecheck && npm run lint && npm run check:unused && npm test && npm run build` проходит. Нет новых предупреждений TypeScript/ESLint.
- [x] Выполнен изолированный E2E прогон `testing/e2e/scripts/run-local.sh` на Java 21. Результаты и пропуски задокументированы, причины всех выявленных отказов установлены. Полное время Suite и объём сборки зафиксированы для итогового сравнения.

## Результаты реализации

Изменения внедрены в `feature/81-cluster-configuration` поверх исходного `86abc4598`. Production-сборки измерены одним методом на локальном Node 24, поскольку Node 22 на машине недоступен. Целевая версия CI остаётся Node 22. Значения SQL до оптимизации получены из исходного кода, исходная БД под прежним коммитом отдельно не запускалась.

| Этап | Результат |
|---|---|
| Шаги 2–3 | Финальная сборка — 1 700 754 байта raw и 515 555 байт gzip против 13 734 724 и 2 512 802 байт (−87,6% и −79,5%). DBML и окно ассистента загружаются лениво, first-run guard вынесен в лёгкий entry. |
| Шаг 4 | H2 и PostgreSQL. Ровно по одному SQL-запросу для репозиториев и актуальных Gate на 1, 10 и 200 Run, 0 запросов для пустого списка. 19 целевых тестов прошли. |
| Шаг 5 | SQL фильтрует внутренние audit readers по типу, последовательности, узлу или Gate. В проверочном наборе из 1008 событий извлекаются 3 нужных старта. 117 тестов прошли. PostgreSQL EXPLAIN ANALYZE на 200 тыс. событий подтвердил достаточность существующих индексов. |
| Шаг 6 | Удалены подтверждённые Java/TS-реализации, Spring Shell, прямой `@types/js-yaml`, остаточный UI `AdapterSummary` и 19 неиспользуемых файлов реэкспорта. Актуальный External Gate сохраняет показатели тестов и журнал обменов. |
| Шаг 7 | Общий polling поддерживает однократное чтение, повторение, ручное обновление и отмену. При остановке опроса Gate и outbound records читают финальное состояние. Проверки медленных, отменённых и ручных запросов проходят. |
| Шаг 8 | Реестр Benchmark получает проекты и компактные агрегаты одним HTTP-вызовом, сервис формирует строки одним SQL-запросом. 5 целевых тестов H2/PostgreSQL/REST прошли, включая ограничения ролей. Дополнительный тест подтверждает один вызов JDBC-запроса при 1, 10 и 50 проектах. |
| Шаг 9 | Факты Run группируются и разбираются один раз. Запуски участника выбираются целевым запросом SQL. 42 целевых теста прошли. |
| Шаг 10 | CI проверяет Knip в двух режимах. Явный baseline содержит 78 известных замечаний в общем режиме и 96 в production (алиасы, типы, экспорты и тестовые функции). Новые замечания блокируют CI. Бюджет entry установлен в 2,1 МБ raw / 0,65 МБ gzip. Миграционные тесты используют единый список. |

Изменений схемы БД, новых колонок, таблиц и индексов нет. Новый Benchmark registry endpoint использует компактные records в существующем сервисе и контроллере. Последовательность переходов runtime и исторический публичный API аудита сохранены.

### Итоговые проверки

| Команда | Результат |
|---|---|
| `cd backend && ./gradlew --offline test :verifyBackendModuleGraph :standalone:postgresMigrationTest :standalone:bootJar -PskipFrontend=true` | `BUILD SUCCESSFUL`, 12 мин 18 с. Основной suite — 4241 прошёл, 23 пропущены, 0 упало. Миграционный suite — 21 прошёл, 0 упало/пропущено. Границы модулей и standalone JAR проверены. |
| `cd backend && ./gradlew --offline :standalone:test --tests '*BenchmarkDefinitionServiceTest.registryAggregatesCasesAndRunsIndependentlyAndRespectsProjectScope'` | 1 прошёл, SQL-бюджет 1/10/50 проектов подтверждён после полного suite. |
| `cd frontend && npm test` | 2671 прошёл, 4 пропущены, 0 упало. 154 test files прошли, 1 пропущен. |
| `cd frontend && npm run typecheck && npm run check:unused` | Успешно, Knip 0 новых замечаний в обоих режимах. |
| `cd frontend && npm run lint` | 0 ошибок, 19 прежних предупреждений. |
| `npm ci --offline --no-audit --no-fund` | Успешно в изолированном каталоге с актуальным manifest и lockfile. |
| `testing/e2e/scripts/run-local.sh` | 109 прошли, 0 упало, 8,9 мин Playwright. |
| `testing/e2e/scripts/run-local.sh -- tests/run-code-editor.spec.ts tests/run-webhook-analytics.spec.ts tests/external-gate-callback.spec.ts` | 4 прошли, 0 упало, 20,4 с Playwright. Повторный фокус после финальных исправлений polling, с пересборкой. Подтверждены DBML preview и отсутствие ранней загрузки чанка, webhook/analytics, External Gate callback. |

Пропущенные backend-тесты относятся к локальному окружению, Linux supervisor/workspace и live-интеграциям. В ходе завершения PostgreSQL test contexts встречались сообщения о закрытых соединениях фоновых задач. JUnit не зарегистрировал упавших тестов. Исходная нагрузочная модель старых SQL-запросов не была запущена на прежней ревизии отдельно, поэтому сравнение до/после подтверждено исполнением итоговых SQL-тестов и анализом предыдущего пути чтения без заявления о полученном ускорении в миллисекундах для всего HTTP endpoint.

Шаг 11 завершён 18.12.2026 по [детальному плану удаления исторических режимов исполнения](../2026-12-18-worker-execution-legacy-cleanup/plan.md). В [журнале реализации](../2026-12-18-worker-execution-legacy-cleanup/execution-journal.md) зафиксированы все девять этапов, атомарные коммиты и результаты приёмочной матрицы. Backend suite — 4220 успешных тестов, 33 предусмотренных пропуска, 0 ошибок. Миграции — 18/18, PostgreSQL CI gate — 132/132, Linux native gate — 180/180, E2E — 109/109. Все три ролевых JAR проверены, production changesets и checksums сохранены. Реестр: 1863 перенесённых, 527 сохранённых, 95 объединённых, 32 удалённых сценария (2517 записей).
