# Порядок рефакторинга God Classes и чек-листы

## Цель
Провести декомпозицию 6 god-классов (`RunStepService`, `SettingsService`, `PublicationService`, `RunLifecycleService`, `GateDecisionService`, `RuntimeStepTxService`) с минимальным риском регрессий и с контролируемыми шагами по PR.

## Рекомендуемый порядок (dependency-first)

### Этап 0 — Baseline и защита от регрессий
**Зачем:** зафиксировать текущий behavior перед рефакторингом.

1. Снять baseline по тестам и ключевым сценариям runtime/publish.
2. Добавить/актуализировать точечные regression-тесты для рисковых сценариев:
   - `retry/give_up`;
   - `human_input submit/validation`;
   - `publish failed -> retry`;
   - `checkpoint + rework discard`.
3. Зафиксировать шаблон PR и матрицу проверок.

### Этап 1 — SettingsService (низкий риск, слабые внешние зависимости)
**Почему первым:** почти не зависит от execution runtime и дает стабильную основу для publish/runtime конфигурации.

1. Выделить normalization/policy/read-write компоненты.
2. Оставить `SettingsService` фасадом совместимости.
3. Проверить legacy migration (`git.password_or_pat -> scm.api_token`).

### Этап 2 — PublicationService (средний риск, зависит от Settings)
**Почему после Settings:** использует catalog/scm/git настройки; лучше сначала стабилизировать источник конфигурации.

1. Вынести lifecycle, git client, scm client, yaml serializer.
2. Сохранить совместимость payload и metadata.
3. Покрыть integration-тестами публикацию `skill/rule/flow`.

### Этап 3 — Общие execution-компоненты (foundation)
**Почему до Run/Gate:** это общая база, которую переиспользуют `RunLifecycleService`, `GateDecisionService`, `RunStepService`.

1. Ввести shared-компоненты:
   - path resolver;
   - workspace file service;
   - json/payload/text utils;
   - step-summary service;
   - artifact scope policy.
2. Подключить их без изменения поведения (extract only).

### Этап 4 — RunLifecycleService (средний риск)
**Почему раньше Gate/RunStep:** уменьшает размер оркестрации запуска и изолирует git/workspace bootstrap.

1. Выделить `RunCreationService`, `RunRetryService`, `RunRecoveryService`, `RunGitWorkspaceService`.
2. Оставить `RunLifecycleService` фасадом.
3. Проверить сценарии create/start/retry/recover.

### Этап 5 — RuntimeStepTxService (высокий риск, но локальный слой)
**Почему до RunStep/Gate финализации:** после разбиения tx-слоя проще и безопаснее упрощать оркестраторы.

1. Разделить по агрегатам: `RunTxService`, `NodeExecutionTxService`, `GateTxService`, `PublishTxService`, `ArtifactVersionTxService`, `AuditEventTxService`.
2. Сохранить `RuntimeStepTxService` как фасад совместимости на переходный период.
3. Проверить транзакционные инварианты и sequence audit.

### Этап 6 — GateDecisionService (средне-высокий риск)
**Почему перед RunStep:** часть артефактной и path-логики будет уже shared, а tx слой уже стабилен.

1. Вынести submit/approve/rework в отдельные use-case сервисы.
2. Вынести rollback/checkpoint policy и human-input artifact validation.
3. Проверить rework/session/checkpoint сценарии.

### Этап 7 — RunStepService (самый высокий риск, последним)
**Почему последним:** самый крупный и связанный класс; зависит от стабильности всех предыдущих этапов.

1. Вынести AI/command pipelines, artifact validation, gate payload, checkpoint, git change report.
2. Свести `RunStepService` к thin orchestrator.
3. Прогнать полный регресс и e2e runtime цепочку.

---

## Чек-лист перед каждым этапом
- [ ] Синхронизирован `main`, нет конфликтующих долгоживущих веток по тем же файлам.
- [ ] Актуальны regression-тесты для затрагиваемого домена.
- [ ] Определен scope этапа (что переносим, что не трогаем).
- [ ] Определены инварианты поведения (статусы, audit events, payload contract).
- [ ] Зафиксированы критерии done для этапа.

## Чек-лист выполнения этапа
- [ ] Extract делается малыми PR (1 ответственность на PR).
- [ ] На этапе extract не меняется внешний API/DTO/контракты ошибок без отдельного решения.
- [ ] Добавлены unit-тесты на вынесенные сервисы.
- [ ] Сохранены существующие `@Transactional` границы там, где это критично.
- [ ] Удалены дубли helper-методов в исходном god-классе.
- [ ] Фасадный класс компилируется и делегирует в новые сервисы.

## Чек-лист PR (обязательный)
- [ ] `cd backend && ./gradlew compileJava`
- [ ] `cd backend && ./gradlew test`
- [ ] Проверены целевые smoke-сценарии вручную/интеграционно.
- [ ] Приложен список затронутых инвариантов и подтверждение, что они сохранены.
- [ ] В описании PR указаны риски и как они покрыты тестами.
- [ ] PR ограничен одним этапом (без смешивания unrelated refactor).

## Чек-лист по high-risk инвариантам

### Runtime / Execution
- [ ] `RunStatus` переходы не изменились (`CREATED/RUNNING/WAITING_GATE/WAITING_PUBLISH/FAILED/COMPLETED/CANCELLED`).
- [ ] Поведение `retry/give_up/on_failure` осталось эквивалентным.
- [ ] `step-summary` extraction и schema validation сохраняют прежние правила.

### Gate / Human Input
- [ ] `expected_gate_version` optimistic lock работает как раньше.
- [ ] Required human_input artifacts валидируются как раньше.
- [ ] Rework с `keep/discard` и `session_policy` не изменил semantics.

### Tx / Audit
- [ ] `REQUIRES_NEW` сохранен для критичных tx методов.
- [ ] `audit.sequence_no` монотонный без пропусков на run.
- [ ] Типы audit-событий и ключи payload не изменены неожиданно.

### Publish
- [ ] Порядок git-команд (clone/fetch/checkout/add/commit/push/pr) сохранен.
- [ ] Формат `metadata.yaml` совместим.
- [ ] Обработка non-2xx SCM ответов эквивалентна.

### Settings
- [ ] Defaults и normalize-правила не изменили наблюдаемое поведение API.
- [ ] Legacy token migration идемпотентна.

---

## Рекомендованный размер PR и ветвление
- Размер PR: `300-800` строк полезных изменений (кроме тестовых фикстур).
- Ветка: `codex/refactor-<phase>-<area>`.
- Коммиты: атомарные (`refactor(execution): extract StepSummaryService`).

## Финальный чек-лист завершения всей программы
- [ ] Все 6 классов уменьшены до целевых размеров (фасады + специализированные сервисы).
- [ ] Нет новых классов >500 строк.
- [ ] Полный backend-regression зеленый.
- [ ] Проведен smoke для сквозного сценария: `create run -> execute -> gate -> publish`.
- [ ] Обновлена архитектурная документация по новым сервисам и зонам ответственности.
