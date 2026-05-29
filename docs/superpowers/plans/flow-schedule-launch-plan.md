# Flow Schedule Launch Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Добавить в систему встроенный запуск любого flow по cron-расписанию на уровне `project + flow`, с отдельным меню `Schedule`, где можно создать schedule, отменить (pause), удалить и видеть статус последнего запуска flow.

**Architecture:** Реализуем DB-backed scheduler поверх существующего runtime launch pipeline (`RunLifecycleService.createRun + dispatchStartRun`), чтобы не дублировать исполнение flow. Расписания храним в новой таблице `run_schedules`, periodic dispatcher поднимает due-записи, применяет overlap-стратегию (`SKIP | QUEUE_ONE | START_ANYWAY`) и запускает run. UI выносим в отдельную страницу `Schedule` и отдельный пункт бокового меню.

**Tech Stack:** Spring Boot 3 / Java 21 / JPA / Liquibase / H2+Postgres, React + Vite + Ant Design.

---

## File Structure

- `backend/src/main/resources/db/changelog/060-run-schedules.sql` — новая схема расписаний и расширение `runs` для трассировки запуска от schedule.
- `backend/src/main/resources/db/changelog/db.changelog-master.yaml` — подключение changeset `060`.
- `backend/src/main/java/ru/hgd/sdlc/domain/execution/RunScheduleEntity.java` — JPA-сущность schedule.
- `backend/src/main/java/ru/hgd/sdlc/domain/execution/RunScheduleStatus.java` — статус schedule (`ACTIVE`, `PAUSED`).
- `backend/src/main/java/ru/hgd/sdlc/domain/execution/RunScheduleOverlapStrategy.java` — стратегия overlap (`SKIP`, `QUEUE_ONE`, `START_ANYWAY`).
- `backend/src/main/java/ru/hgd/sdlc/domain/execution/RunEntity.java` — поля `scheduleId`, `scheduledFor`.
- `backend/src/main/java/ru/hgd/sdlc/adapters/persistence/execution/RunScheduleJpaRepository.java` — JPA-запросы schedule.
- `backend/src/main/java/ru/hgd/sdlc/adapters/persistence/execution/RunScheduleRepositoryImpl.java` — adapter к application-port.
- `backend/src/main/java/ru/hgd/sdlc/application/execution/port/out/ExecutionRunScheduleRepository.java` — порт persistence для schedule.
- `backend/src/main/java/ru/hgd/sdlc/bootstrap/PersistenceAdaptersConfig.java` — bean wiring для нового repo.
- `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunScheduleService.java` — CRUD/validate/query логика расписаний.
- `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunScheduleDispatchJob.java` — periodic dispatcher (`@Scheduled`).
- `backend/src/main/java/ru/hgd/sdlc/application/execution/support/CreateRunValidator.java` — переиспользование валидации launch-параметров в schedule.
- `backend/src/main/java/ru/hgd/sdlc/application/execution/RunStateTxService.java` — расширение createRun для записи `schedule_id`, `scheduled_for`.
- `backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RunScheduleController.java` — REST для schedule меню.
- `backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RunScheduleRestMapper.java` — mapping request/response.
- `backend/src/test/java/ru/hgd/sdlc/runtime/RunScheduleControllerTest.java` — API/integration тесты schedule endpoints.
- `backend/src/test/java/ru/hgd/sdlc/runtime/application/RunScheduleDispatchJobTest.java` — unit-тесты overlap/misfire.
- `backend/src/test/java/ru/hgd/sdlc/runtime/RunRepositoryTest.java` — обновление проверок новых nullable-полей в runs.
- `frontend/src/pages/Schedule.jsx` — отдельная страница меню Schedule.
- `frontend/src/api/schedules.js` — клиент API для schedule CRUD/actions.
- `frontend/src/components/AppShell.jsx` — новый пункт меню `Schedule`.
- `frontend/src/App.jsx` — роут `/schedule`.
- `frontend/src/styles.css` — стили таблицы/форм schedule page.

---

## Архитектурные решения

- **Решение 1: DB-backed polling scheduler вместо Quartz/TaskScheduler registry.**
  Почему: минимальный набор новых зависимостей, нативно вписывается в текущий стиль (`@Scheduled` уже используется), проще мигрировать и поддерживать.

- **Решение 2: schedule вызывает существующий runtime launch pipeline, не отдельный runner.**
  Почему: единая бизнес-валидация запуска, одинаковые audit semantics и publish behavior для ручного и расписанного запуска.

- **Решение 3: misfire policy = skip.**
  Почему: пользователь явно выбрал “пропустить” при простое backend; исключаем лавинообразный запуск после рестарта.

- **Решение 4: “Cancel schedule” = pause (soft cancel), “Delete” = hard delete.**
  Почему: соответствует UX-требованию “отменять и удалять” и сохраняет управляемость без потери данных до явного delete.

- **Решение 5: status последнего запуска в списке schedule получаем через `runs.schedule_id` и `last_run_id` денормализацию в schedule.**
  Почему: быстрое чтение таблицы в UI без тяжелых агрегатов.

---

## Шаги реализации

### Шаг 1 — Схема БД для schedule и связи с run (сложность: high)
**Цель**: заложить хранилище расписаний и трассировку созданных run.

**Файлы:**
- Create: `backend/src/main/resources/db/changelog/060-run-schedules.sql`
- Modify: `backend/src/main/resources/db/changelog/db.changelog-master.yaml`

- [ ] **Step 1: Написать падающий integration test на отсутствие таблицы schedule**

```java
@Test
void runSchedulesTableExistsAfterLiquibase() {
    Integer count = jdbcTemplate.queryForObject(
        "select count(*) from information_schema.tables where table_name = 'RUN_SCHEDULES'",
        Integer.class
    );
    assertEquals(1, count);
}
```

- [ ] **Step 2: Добавить Liquibase changeset `060-run-schedules.sql`**

```sql
--changeset hgd:060-run-schedules
CREATE TABLE run_schedules (
  id UUID PRIMARY KEY,
  project_id UUID NOT NULL,
  flow_canonical_name VARCHAR(255) NOT NULL,
  target_branch VARCHAR(255) NOT NULL,
  feature_request TEXT NOT NULL,
  ai_session_mode VARCHAR(64) NOT NULL,
  publish_mode VARCHAR(16) NOT NULL,
  gate_mode VARCHAR(32) NOT NULL,
  work_branch VARCHAR(255),
  pr_commit_strategy VARCHAR(32),
  env_json TEXT,
  debug_mode BOOLEAN NOT NULL DEFAULT FALSE,
  cron_expr VARCHAR(128) NOT NULL,
  timezone VARCHAR(64) NOT NULL,
  overlap_strategy VARCHAR(32) NOT NULL,
  status VARCHAR(16) NOT NULL,
  queue_one_pending BOOLEAN NOT NULL DEFAULT FALSE,
  next_fire_at TIMESTAMP,
  last_fire_at TIMESTAMP,
  last_run_id UUID,
  last_run_status VARCHAR(32),
  created_by VARCHAR(128) NOT NULL,
  created_at TIMESTAMP NOT NULL,
  updated_at TIMESTAMP NOT NULL,
  resource_version BIGINT NOT NULL
);
ALTER TABLE runs ADD COLUMN schedule_id UUID;
ALTER TABLE runs ADD COLUMN scheduled_for TIMESTAMP;
CREATE INDEX idx_run_schedules_due ON run_schedules(status, next_fire_at);
CREATE INDEX idx_runs_schedule_id_created_at ON runs(schedule_id, created_at DESC);
```

- [ ] **Step 3: Подключить changeset в master changelog**

```yaml
  - include:
      file: db/changelog/060-run-schedules.sql
```

- [ ] **Step 4: Прогнать миграции в тестовом контексте**

Run: `cd backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.RunRepositoryTest"`
Expected: PASS, schema поднимается с новым changeset.

- [ ] **Step 5: Commit**

```bash
git add backend/src/main/resources/db/changelog/060-run-schedules.sql backend/src/main/resources/db/changelog/db.changelog-master.yaml
git commit -m "feat(runtime): add db schema for run schedules"
```

---

### Шаг 2 — Domain + persistence adapters для schedule (сложность: high)
**Цель**: добавить типобезопасную модель расписаний и репозиторий доступа.

**Файлы:**
- Create: `backend/src/main/java/ru/hgd/sdlc/domain/execution/RunScheduleEntity.java`
- Create: `backend/src/main/java/ru/hgd/sdlc/domain/execution/RunScheduleStatus.java`
- Create: `backend/src/main/java/ru/hgd/sdlc/domain/execution/RunScheduleOverlapStrategy.java`
- Create: `backend/src/main/java/ru/hgd/sdlc/adapters/persistence/execution/RunScheduleJpaRepository.java`
- Create: `backend/src/main/java/ru/hgd/sdlc/adapters/persistence/execution/RunScheduleRepositoryImpl.java`
- Create: `backend/src/main/java/ru/hgd/sdlc/application/execution/port/out/ExecutionRunScheduleRepository.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/bootstrap/PersistenceAdaptersConfig.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/domain/execution/RunEntity.java`

- [ ] **Step 1: Написать падающий unit test на enum parsing/validation overlap strategy**

```java
@Test
void overlapStrategyFromApiValueRejectsUnknown() {
    assertThrows(IllegalArgumentException.class,
        () -> RunScheduleOverlapStrategy.fromApiValue("parallel_everything"));
}
```

- [ ] **Step 2: Добавить entity и enums schedule + расширить RunEntity**

```java
@Entity
@Table(name = "run_schedules")
public class RunScheduleEntity {
  @Id UUID id;
  @Column(name = "project_id", nullable = false) UUID projectId;
  @Column(name = "flow_canonical_name", nullable = false) String flowCanonicalName;
  @Enumerated(EnumType.STRING)
  @Column(name = "overlap_strategy", nullable = false) RunScheduleOverlapStrategy overlapStrategy;
  @Enumerated(EnumType.STRING)
  @Column(nullable = false) RunScheduleStatus status;
  @Version long resourceVersion;
}
```

```java
@Column(name = "schedule_id")
private UUID scheduleId;
@Column(name = "scheduled_for")
private Instant scheduledFor;
```

- [ ] **Step 3: Добавить JPA repository + application port + adapter impl**

```java
public interface RunScheduleJpaRepository extends JpaRepository<RunScheduleEntity, UUID> {
    List<RunScheduleEntity> findByStatusAndNextFireAtLessThanEqualOrderByNextFireAtAsc(
        RunScheduleStatus status,
        Instant now,
        Pageable pageable
    );
}
```

- [ ] **Step 4: Зарегистрировать bean в `PersistenceAdaptersConfig`**

```java
@Bean
public ExecutionRunScheduleRepository executionRunScheduleRepository(RunScheduleJpaRepository repository) {
    return new RunScheduleRepositoryImpl(repository);
}
```

- [ ] **Step 5: Прогнать компиляцию**

Run: `cd backend && ./gradlew compileJava`
Expected: PASS.

- [ ] **Step 6: Commit**

```bash
git add backend/src/main/java/ru/hgd/sdlc/domain/execution backend/src/main/java/ru/hgd/sdlc/adapters/persistence/execution backend/src/main/java/ru/hgd/sdlc/application/execution/port/out backend/src/main/java/ru/hgd/sdlc/bootstrap/PersistenceAdaptersConfig.java
git commit -m "feat(runtime): add run schedule domain and persistence adapters"
```

---

### Шаг 3 — Сервис CRUD и валидация schedule payload (сложность: high)
**Цель**: создать application-слой для `create/list/update(pause/resume)/delete` расписаний, используя те же launch-поля, что и в Run Launch.

**Файлы:**
- Create: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunScheduleService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/CreateRunValidator.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/command/CreateRunCommand.java`

- [ ] **Step 1: Написать падающий unit test на create schedule validation**

```java
@Test
void createScheduleFailsWhenCronInvalid() {
    assertThrows(ValidationException.class,
      () -> service.createSchedule(commandWithCron("bad cron"), user));
}
```

- [ ] **Step 2: Реализовать нормализацию cron/timezone/overlap и reuse run-launch validation**

```java
CronExpression cron = CronExpression.parse(command.cronExpr());
ZoneId zone = ZoneId.of(command.timezone());
createRunValidator.validateCreateRunCommand(new CreateRunCommand(
    command.projectId(),
    command.targetBranch(),
    command.flowCanonicalName(),
    command.featureRequest(),
    command.aiSessionMode(),
    command.publishMode(),
    command.gateMode(),
    command.workBranch(),
    command.prCommitStrategy(),
    command.env(),
    command.debugMode()
));
```

- [ ] **Step 3: Рассчитать `next_fire_at` как first execution strictly after now (misfire skip)**

```java
ZonedDateTime now = ZonedDateTime.ofInstant(clockPort.now(), zone);
ZonedDateTime next = cron.next(now);
entity.setNextFireAt(next != null ? next.toInstant() : null);
```

- [ ] **Step 4: Добавить операции pause/resume/delete/list и optimistic-lock update**

```java
if (action == PAUSE) entity.setStatus(RunScheduleStatus.PAUSED);
if (action == RESUME) {
  entity.setStatus(RunScheduleStatus.ACTIVE);
  entity.setNextFireAt(computeNextFire(entity.getCronExpr(), entity.getTimezone(), clockPort.now()));
}
```

- [ ] **Step 5: Прогнать unit tests сервиса**

Run: `cd backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.application.RunScheduleServiceTest"`
Expected: PASS.

- [ ] **Step 6: Commit**

```bash
git add backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunScheduleService.java backend/src/main/java/ru/hgd/sdlc/application/execution/support/CreateRunValidator.java backend/src/main/java/ru/hgd/sdlc/application/execution/command/CreateRunCommand.java
git commit -m "feat(runtime): add run schedule CRUD service and validation"
```

---

### Шаг 4 — Dispatcher job и overlap стратегии (сложность: high)
**Цель**: добавить периодическую обработку due schedules и запуск run с нужной стратегией overlap.

**Файлы:**
- Create: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunScheduleDispatchJob.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunLifecycleService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/RunStateTxService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/persistence/execution/RunJpaRepository.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/persistence/execution/RunRepositoryImpl.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/port/out/ExecutionRunRepository.java`

- [ ] **Step 1: Написать падающий unit test на SKIP strategy**

```java
@Test
void dueScheduleSkipStrategySkipsWhenActiveRunExists() {
  when(runRepository.existsActiveByScheduleIdAndStatuses(eq(scheduleId), any())).thenReturn(true);
  job.dispatchDueSchedules();
  verify(runStateTxService, never()).createRun(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), anyBoolean(), anyBoolean());
  verify(scheduleRepository).save(argThat(s -> s.getNextFireAt() != null));
}
```

- [ ] **Step 2: Добавить query для активных run по `schedule_id`**

```java
@Query("""
select (count(r) > 0) from RunEntity r
where r.scheduleId = :scheduleId and r.status in :statuses
""")
boolean existsActiveByScheduleIdAndStatuses(UUID scheduleId, Collection<RunStatus> statuses);
```

- [ ] **Step 3: Реализовать dispatcher tick (batch due schedules + стратегия)**

```java
@Scheduled(
  fixedDelayString = "${runtime.schedule.dispatch-interval-ms:15000}",
  initialDelayString = "${runtime.schedule.dispatch-initial-delay-ms:10000}"
)
public void dispatchDueSchedules() {
  List<RunScheduleEntity> due = repository.findDueActive(now, PageRequest.of(0, 50));
  due.forEach(this::dispatchSingleScheduleSafely);
}
```

- [ ] **Step 4: Реализовать стратегии**

```java
switch (schedule.getOverlapStrategy()) {
  case SKIP -> skipIfActive(schedule);
  case QUEUE_ONE -> queueOneIfActiveElseLaunch(schedule);
  case START_ANYWAY -> launchNow(schedule);
}
```

- [ ] **Step 5: Привязать создаваемый run к schedule (`schedule_id`, `scheduled_for`)**

```java
RunEntity run = runStateTxService.createRun(
    runId,
    schedule.getProjectId(),
    schedule.getTargetBranch(),
    schedule.getFlowCanonicalName(),
    flowSnapshotJson,
    aiSessionMode,
    runSessionId,
    publishMode,
    workBranch,
    prCommitStrategy,
    publishStatus,
    pushStatus,
    prStatus,
    startNodeId,
    featureRequest,
    environmentJson,
    contextManifestJson,
    workspaceRoot,
    "scheduler",
    now,
    gateMode,
    gateMode == RunGateMode.SKIP_ALL_GATES,
    debugMode
);
schedule.setLastRunId(run.getId());
schedule.setLastRunStatus(run.getStatus().name());
```

- [ ] **Step 6: Обновить `next_fire_at` после каждого обработанного окна**

```java
schedule.setLastFireAt(windowInstant);
schedule.setNextFireAt(computeNextFire(schedule.getCronExpr(), schedule.getTimezone(), clockPort.now()));
```

- [ ] **Step 7: Прогнать unit + targeted integration tests**

Run: `cd backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.application.RunScheduleDispatchJobTest" --tests "ru.hgd.sdlc.runtime.RunRepositoryTest"`
Expected: PASS.

- [ ] **Step 8: Commit**

```bash
git add backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunScheduleDispatchJob.java backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunLifecycleService.java backend/src/main/java/ru/hgd/sdlc/application/execution/RunStateTxService.java backend/src/main/java/ru/hgd/sdlc/adapters/persistence/execution/RunJpaRepository.java backend/src/main/java/ru/hgd/sdlc/adapters/persistence/execution/RunRepositoryImpl.java backend/src/main/java/ru/hgd/sdlc/application/execution/port/out/ExecutionRunRepository.java
git commit -m "feat(runtime): dispatch scheduled flow runs with overlap strategies"
```

---

### Шаг 5 — REST API для меню Schedule (сложность: medium)
**Цель**: открыть CRUD/action API для UI: создать, список, pause/cancel, resume, delete, trigger-now.

**Файлы:**
- Create: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RunScheduleController.java`
- Create: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RunScheduleRestMapper.java`

- [ ] **Step 1: Написать падающий controller test на `POST /api/run-schedules`**

```java
mockMvc.perform(post("/api/run-schedules")
    .header("Authorization", "Bearer " + token)
    .contentType(MediaType.APPLICATION_JSON)
    .content(body))
  .andExpect(status().isCreated());
```

- [ ] **Step 2: Реализовать endpoint-ы и DTO records**

```java
@PostMapping("/run-schedules")
@ResponseStatus(HttpStatus.CREATED)
public RunScheduleResponse create(@RequestBody RunScheduleCreateRequest request,
                                  @AuthenticationPrincipal User user) {
    var created = runScheduleService.create(mapper.toCreateCommand(request), user);
    return mapper.toResponse(created);
}

@GetMapping("/run-schedules")
public List<RunScheduleResponse> list(@RequestParam(required = false) UUID projectId) {
    return runScheduleService.list(projectId).stream().map(mapper::toResponse).toList();
}

@PostMapping("/run-schedules/{id}/pause")
@PostMapping("/run-schedules/{id}/resume")
@PostMapping("/run-schedules/{id}/trigger")
@DeleteMapping("/run-schedules/{id}")
```

- [ ] **Step 3: Отдать в response данные для UI статуса последнего запуска**

```java
public record RunScheduleResponse(
  UUID id,
  String flow_canonical_name,
  String cron_expr,
  String timezone,
  String overlap_strategy,
  String status,
  UUID last_run_id,
  String last_run_status,
  Instant last_fire_at,
  Instant next_fire_at
) {}
```

- [ ] **Step 4: Прогнать API tests**

Run: `cd backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.RunScheduleControllerTest"`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RunScheduleController.java backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RunScheduleRestMapper.java backend/src/test/java/ru/hgd/sdlc/runtime/RunScheduleControllerTest.java
git commit -m "feat(api): add run schedule management endpoints"
```

---

### Шаг 6 — Отдельный пункт меню и роут страницы Schedule (сложность: low)
**Цель**: добавить новый раздел `Schedule` в основную навигацию.

**Файлы:**
- Modify: `frontend/src/components/AppShell.jsx`
- Modify: `frontend/src/App.jsx`

- [ ] **Step 1: Написать падающий smoke test/проверку роутинга (если frontend tests отсутствуют — manual smoke checklist)**

```text
Checklist: route /schedule must render Schedule page and left nav highlight must be '/schedule'.
```

- [ ] **Step 2: Добавить nav item и route meta**

```jsx
{ key: '/schedule', icon: <CalendarOutlined />, label: 'Schedule' }
{ key: '/run-console', icon: <DeploymentUnitOutlined />, label: 'Runs' }
'/schedule': { title: 'Schedule', menuKey: '/schedule' },
```

- [ ] **Step 3: Подключить роут в `App.jsx`**

```jsx
import Schedule from './pages/Schedule.jsx';
<Route path="schedule" element={<Schedule />} />
```

- [ ] **Step 4: Проверить сборку frontend**

Run: `cd frontend && npm run build`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add frontend/src/components/AppShell.jsx frontend/src/App.jsx
git commit -m "feat(frontend): add Schedule menu and route"
```

---

### Шаг 7 — Страница Schedule (create/cancel/delete/status) (сложность: high)
**Цель**: реализовать UI управления расписаниями в отдельном меню.

**Файлы:**
- Create: `frontend/src/api/schedules.js`
- Create: `frontend/src/pages/Schedule.jsx`
- Modify: `frontend/src/styles.css`

- [ ] **Step 1: Написать UI acceptance checklist (падающий до реализации)**

```text
1) Можно создать schedule с теми же launch полями, что Run Launch.
2) Можно cancel (pause) schedule.
3) Можно delete schedule.
4) В списке видно last_run_status и переход в Run Console по last_run_id.
```

- [ ] **Step 2: Реализовать API client для schedule endpoints**

```js
export const listSchedules = (projectId) => apiRequest(`/run-schedules${projectId ? `?projectId=${projectId}` : ''}`);
export const createSchedule = (payload) => apiRequest('/run-schedules', { method: 'POST', body: JSON.stringify(payload) });
export const pauseSchedule = (id) => apiRequest(`/run-schedules/${id}/pause`, { method: 'POST' });
export const resumeSchedule = (id) => apiRequest(`/run-schedules/${id}/resume`, { method: 'POST' });
export const deleteSchedule = (id) => apiRequest(`/run-schedules/${id}`, { method: 'DELETE' });
```

- [ ] **Step 3: Реализовать страницу со списком и modal создания**

```jsx
<Table
  rowKey="id"
  columns={[
    { title: 'Project', dataIndex: 'project_name' },
    { title: 'Flow', dataIndex: 'flow_canonical_name' },
    { title: 'Cron', dataIndex: 'cron_expr' },
    { title: 'Overlap', dataIndex: 'overlap_strategy' },
    { title: 'Last run', render: (_, r) => r.last_run_id ? <a onClick={() => navigate(`/run-console?runId=${r.last_run_id}`)}>{r.last_run_status || 'unknown'}</a> : '—' },
  ]}
/>
```

- [ ] **Step 4: В форме создания включить все ключевые поля Run Launch + schedule поля**

```jsx
<Form.Item name="project_id" label="Project" rules={[{ required: true }]}><Select /></Form.Item>
<Form.Item name="flow_canonical_name" label="Flow" rules={[{ required: true }]}><Select /></Form.Item>
<Form.Item name="feature_request" label="Feature request" rules={[{ required: true }]}><Input.TextArea rows={4} /></Form.Item>
<Form.Item name="target_branch" label="Target branch" rules={[{ required: true }]}><Input /></Form.Item>
<Form.Item name="publish_mode" label="Publish mode" initialValue="branch"><Select /></Form.Item>
<Form.Item name="gate_mode" label="Gate mode" initialValue="require_all_gates"><Select /></Form.Item>
<Form.Item name="ai_session_mode" label="AI session mode" initialValue="isolated_attempt_sessions"><Select /></Form.Item>
<Form.Item name={['env', 'ticket']} label="env.ticket"><Input /></Form.Item>
<Form.Item name="cron_expr" label="Cron" rules={[{ required: true }]}><Input placeholder="0 */30 * * * *" /></Form.Item>
<Form.Item name="timezone" label="Timezone" initialValue="Europe/Moscow" rules={[{ required: true }]}><Input /></Form.Item>
<Form.Item name="overlap_strategy" label="Overlap strategy" initialValue="skip" rules={[{ required: true }]}><Select /></Form.Item>
```

- [ ] **Step 5: Добавить кнопки действий cancel/pause, resume, delete**

```jsx
<Dropdown menu={{ items: [
  { key: 'pause', label: 'Cancel (pause)' },
  { key: 'resume', label: 'Resume' },
  { key: 'delete', label: 'Delete', danger: true },
] }} />
```

- [ ] **Step 6: Прогнать frontend build**

Run: `cd frontend && npm run build`
Expected: PASS.

- [ ] **Step 7: Commit**

```bash
git add frontend/src/api/schedules.js frontend/src/pages/Schedule.jsx frontend/src/styles.css
git commit -m "feat(frontend): implement Schedule page with create pause delete and last run status"
```

---

### Шаг 8 — Сквозная верификация и регрессия (сложность: medium)
**Цель**: убедиться, что schedule реально создает run и не ломает существующий runtime.

**Файлы:**
- Modify: `backend/src/test/java/ru/hgd/sdlc/runtime/RuntimeControllerTest.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/runtime/RunRepositoryTest.java`
- Create: `backend/src/test/java/ru/hgd/sdlc/runtime/RunScheduleRuntimeIntegrationTest.java`

- [ ] **Step 1: Написать integration test на полный happy-path schedule -> run created**

```java
@Test
void activeDueScheduleCreatesRunAndStoresLastRunStatus() {
    UUID scheduleId = createActiveDueSchedule(projectId, flowCanonicalName);
    dispatchJob.dispatchDueSchedules();
    RunEntity run = runRepository.findLatestByScheduleId(scheduleId).orElseThrow();
    assertEquals(scheduleId, run.getScheduleId());
    RunScheduleEntity schedule = runScheduleRepository.findById(scheduleId).orElseThrow();
    assertEquals(run.getId(), schedule.getLastRunId());
}
```

- [ ] **Step 2: Добавить integration test на misfire skip**

```java
@Test
void startupAfterDowntimeDoesNotBackfillMissedWindows() {
   RunScheduleEntity schedule = createScheduleWithLastFireAt(now.minus(3, DAYS));
   dispatchJob.dispatchDueSchedules();
   RunScheduleEntity updated = runScheduleRepository.findById(schedule.getId()).orElseThrow();
   assertTrue(updated.getNextFireAt().isAfter(now));
}
```

- [ ] **Step 3: Добавить integration test на `QUEUE_ONE`**

```java
@Test
void queueOneKeepsSinglePendingWindowWhileRunActive() {
   UUID scheduleId = createActiveRunAndQueueOneSchedule();
   dispatchJob.dispatchDueSchedules();
   dispatchJob.dispatchDueSchedules();
   RunScheduleEntity updated = runScheduleRepository.findById(scheduleId).orElseThrow();
   assertTrue(updated.isQueueOnePending());
   assertEquals(1, countPendingWindows(scheduleId));
}
```

- [ ] **Step 4: Прогнать полный backend suite**

Run: `cd backend && ./gradlew test`
Expected: PASS.

- [ ] **Step 5: Финальная проверка frontend**

Run: `cd frontend && npm run build`
Expected: PASS.

- [ ] **Step 6: Commit**

```bash
git add backend/src/test/java/ru/hgd/sdlc/runtime backend/src/test/java/ru/hgd/sdlc/runtime/application frontend/src/pages/Schedule.jsx frontend/src/api/schedules.js
git commit -m "test(runtime): cover scheduled flow launch end-to-end"
```

---

## Риски и способы их снижения

| Риск | Вероятность | Воздействие | Способ снижения |
|------|-------------|-------------|-----------------|
| Дублирующий запуск одного окна при параллельных backend-инстансах | med | high | `@Version` optimistic locking в `run_schedules`, обновлять `next_fire_at` до dispatchStartRun, ловить `OptimisticLockingFailureException` |
| Неподдерживаемые cron/timezone значения | med | medium | валидация через `CronExpression.parse` + `ZoneId.of`, понятные `ValidationException` |
| Расхождение ручного Launch и Schedule launch payload | med | high | reuse `CreateRunValidator` и формальные поля payload one-to-one |
| `QUEUE_ONE` может породить сложное состояние | med | medium | хранить только boolean `queue_one_pending`, не копить очередь >1 |
| Тяжелый запрос списка schedule с last run status | low | medium | денормализация `last_run_id`, `last_run_status` в `run_schedules` |
| UX-путаница между cancel и delete | med | low | явные подписи в UI: `Cancel (pause)` и `Delete permanently` + confirm модалка |

## Критические точки

- Критическая точка 1: корректный расчет `next_fire_at` с учетом timezone и политики misfire=skip.
- Критическая точка 2: транзакционные границы dispatcher (не потерять окно и не запустить дубль).
- Критическая точка 3: расширение `RunStateTxService.createRun` без регрессии всех текущих call-sites.
- Критическая точка 4: UI-форма Schedule должна покрывать все поля Run Launch, иначе функционал будет неполным.

## Итоговые критерии готовности

- [ ] В левом меню есть отдельный пункт `Schedule`, роут `/schedule` работает.
- [ ] На странице Schedule можно создать расписание с полями из Run Launch + `cron/timezone/overlap`.
- [ ] На странице Schedule есть действия `Cancel (pause)`, `Resume`, `Delete`.
- [ ] На странице Schedule отображается `last_run_status` и ссылка на `last_run_id`.
- [ ] Scheduler job запускает due schedules и создает `runs` через существующий runtime pipeline.
- [ ] Misfire policy соответствует требованию: пропущенные окна не догоняются.
- [ ] Overlap strategy выбирается пользователем и корректно отрабатывает для `SKIP`, `QUEUE_ONE`, `START_ANYWAY`.
- [ ] `cd backend && ./gradlew test` проходит.
- [ ] `cd frontend && npm run build` проходит.
