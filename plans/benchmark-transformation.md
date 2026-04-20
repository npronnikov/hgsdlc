# План трансформации Benchmark в Benchmark Lab

## Краткое резюме
Трансформация в 5 шагов: добавляем version pin и rerun в backend, затем переделываем UI в Lab-workspace с Debug View-style layout. Concept кейсов (проект, скилы A/B, запуски с разными инструкциями) полностью сохраняется — меняется только интерфейс.

**Инварианты:**
- Flow benchmark остаётся hardcoded (`ai_node → approval_node → end_node`) — topology не меняется.
- Все существующие кейсы и runs работают без миграции данных.
- `mode` не вводится — весь Benchmark становится Lab.

---

## Архитектурные решения

- **Решение 1: Hardcoded benchmark flow без изменений.**
  `BenchmarkService.buildFlow()` — источник истины, в Lab меняются только входные параметры (instruction, artifact versions, coding agent).

- **Решение 2: Version pin через `artifact_version_id(_b)` в run.**
  Поля в `benchmark_runs` уже существуют, но не заполняются. Добавляем заполнение effective version при старте run.

- **Решение 3: Быстрый rerun отдельным endpoint.**
  `POST /benchmark/runs/{runId}/rerun` — повторяет запуск с теми же параметрами + overrides, без возврата на список.

- **Решение 4: Lab как единственный UI.**
  `Benchmark.jsx` (список кейсов) остаётся entry point. Клик на кейс → `/benchmark/lab/:caseId` (новый Lab workspace). Старый `BenchmarkRun.jsx` остаётся как fallback-просмотр конкретного run.

---

## Шаги реализации

### Шаг 1 — Миграция БД: source_run_id (сложность: low)
**Цель**: поддержка provenance при rerun. Version pin в `benchmark_runs.artifact_version_id(_b)` уже есть в схеме.

**Файлы**:
- `backend/src/main/resources/db/changelog/051-benchmark-rerun.sql`
- `backend/src/main/resources/db/changelog/db.changelog-master.yaml`

```sql
--liquibase formatted sql
--changeset hgd:051-benchmark-rerun
ALTER TABLE benchmark_runs ADD COLUMN source_run_id UUID;
```

**Проверка**: `./gradlew test --tests ru.hgd.sdlc.runtime.RuntimeLifecycleMigrationTest`

---

### Шаг 2 — Домен и DTO: version pin + rerun (сложность: medium)
**Цель**: синхронизировать JPA/DTO с version pin и rerun.

**Файлы**:
- `BenchmarkRunEntity.java` — добавить `sourceRunId`.
- `BenchmarkController.java` — расширить `StartRunRequest` и `RunResponse`:

```java
public record StartRunRequest(
  UUID caseId,
  String instructionOverride,
  UUID projectIdOverride,
  String codingAgent,
  UUID artifactVersionIdOverride,   // null → latest
  UUID artifactVersionIdBOverride   // null → latest
) {}

public record RerunRequest(
  String instructionOverride,
  UUID projectIdOverride,
  String codingAgent,
  UUID artifactVersionIdOverride,
  UUID artifactVersionIdBOverride
) {}
```

**Проверка**: `./gradlew compileJava` + smoke `GET /api/benchmark/runs/{id}`.

---

### Шаг 3 — Сервис: effective version + rerun endpoint (сложность: medium)
**Цель**: запуск с pinned versions и быстрый rerun.

**Файлы**: `BenchmarkService.java`, `BenchmarkController.java`

```java
// Effective version: override → latest by artifact reference
UUID effectiveA = req.artifactVersionIdOverride() != null
    ? req.artifactVersionIdOverride()
    : resolveLatestVersionId(typeA, artifactRefA);
// Аналогично для B
// Записываем в run:
run.setArtifactVersionId(effectiveA);
run.setArtifactBVersionId(effectiveB);

// Rerun endpoint:
// POST /benchmark/runs/{runId}/rerun
public BenchmarkRunEntity rerun(UUID sourceRunId, RerunRequest req, String actor) {
  BenchmarkRunEntity src = getById(sourceRunId);
  BenchmarkRunEntity next = startRun(new StartRunRequest(
      src.getCaseId(),
      req.instructionOverride() != null ? req.instructionOverride() : src.getInstructionOverride(),
      req.projectIdOverride() != null ? req.projectIdOverride() : src.getProjectIdOverride(),
      req.codingAgent() != null ? req.codingAgent() : src.getCodingAgent(),
      req.artifactVersionIdOverride(),
      req.artifactVersionIdBOverride()
  ), actor);
  next.setSourceRunId(sourceRunId);
  return runRepository.save(next);
}
```

**Проверка**:
- `./gradlew test --tests ru.hgd.sdlc.benchmark.application.BenchmarkServiceTest`
- `benchmark_runs.artifact_version_id(_b)` заполнены после старта.

---

### Шаг 4 — Новая страница Benchmark Lab UI (сложность: high)
**Цель**: единый workspace с Debug View-style layout, сохраняющий концепцию кейсов.

**Файлы**:
- `frontend/src/pages/BenchmarkLab.jsx` — новая страница.
- `frontend/src/pages/Benchmark.jsx` — добавить кнопку «Open Lab» в строку кейса (клик по строке → Lab).
- `frontend/src/App.jsx` — маршрут `/benchmark/lab/:caseId`.
- `frontend/src/components/AppShell.jsx` — route meta + breadcrumb `Benchmark / {case-name}`.

**Layout**:
```
┌─ Header ─────────────────────────────────────────────────────────────────────┐
│  SDLC / Benchmark / {case-name}        [▶ Run]  [Rerun]  [Panels ▾]         │
└──────────────────────────────────────────────────────────────────────────────┘
┌─ Left (260px) ──────────┐  ┌─ Center (flex 1) ──────────────────────┐  ┌─ Right (320px) ─────┐
│ Run form                │  │ Tabs: Graph | Diff | Edit A | Edit B    │  │ Run info            │
│  Instruction [textarea] │  │ ───────────────────────────────────── │  │ A: skill @ v1.3     │
│  Version A  [ v1.3 ▾ ] │  │ Graph: live flow с пульсацией нод      │  │ B: skill @ v1.1     │
│  Version B  [ draft ▾ ] │  │   — или —                              │  │ Project / Agent     │
│  Project    [ proj ▾ ]  │  │ Edit A/B:                              │  │ ─────────────────   │
│  Agent      [ claude ▾ ]│  │   version selector + Monaco editor     │  │ Scorecard           │
│  [▶ Run Comparison]     │  │   [Save Draft]                         │  │ Verdict             │
│ ───────────────────────  │  │   — или —                              │  │ Node timings        │
│ Runs history            │  │ Diff: tree + Monaco DiffEditor         │  │                     │
│  run#3 v1.3vs1.1 ✓     │  │ ───────────────────────────────────── │  │                     │
│  run#2 draft vs1.2 ✗   │  │ Execution Timeline (скрываемая)        │  │                     │
│  run#1 v1.1vs1.1 ●     │  │                                        │  │                     │
└─────────────────────────┘  └────────────────────────────────────────┘  └─────────────────────┘
```

**Left panel — Run form + Runs history**:
- **Run form** (вверху): instruction (textarea, prefilled из кейса), Version A/B selector, Project, Agent, кнопка Run.
- **Runs history** (внизу, скроллируемый список): все runs для кейса. Каждый показывает: статус, `A@vX vs B@vY`, timing, verdict. Выбранный run → подсвечен, все панели центра/правой панели отображают его данные. Активный run мигает.

**Version selector (в Run form и в Edit A/B)**:
- Загружается через `/skills/{id}/versions` или `/rules/{id}/versions`.
- Опции: `draft`, `v1.3 (published)`, `v1.2 (published)`, ...
- В Edit A/B: выбор версии меняет контент редактора (published → readonly, draft → editable).
- Выбранная версия синхронизируется с полями Version A/B в Run form.

**Center tabs**:
- **Graph** — live ReactFlow граф (`ai_node → approval_node → end_node`) с пульсацией по `runStatus`.
- **Diff** — дерево изменённых файлов + Monaco DiffEditor (паттерн из HumanGatePanel).
- **Edit A / Edit B** — Monaco editor исходника skill/rule:
  - Version selector в заголовке.
  - `Save Draft` → `POST /skills/{id}/save` или `/rules/{id}/save`.

**Right panel — Run info**:
- Artifact A/B с resolved версиями, project, coding agent.
- Scorecard из `benchmark_run_scores`.
- Verdict + timing по нодам.

**Panels dropdown**:
```js
const [visiblePanels, setVisiblePanels] = useState(['runs', 'timeline', 'info']);
```

**Ключевые сценарии**:

*Итерация над промптом:*
1. Edit A → изменить skill prompt → Save Draft.
2. Run form: Version A = `draft`, Version B = `v1.3` → Run.
3. Graph оживает, Diff показывает изменения после завершения.

*Регрессия:*
1. Run form: Version A = `v1.1`, Version B = `v1.3` → Run.
2. Runs list пополняется — история сравнений версий.

*Rerun с override:*
1. Выбрать run из истории → нажать Rerun.
2. Изменить instruction → Run — новый run со ссылкой на source.

**Проверка**:
- Клик на кейс в `Benchmark.jsx` → открывается Lab.
- Version selector загружает версии, смена меняет редактор.
- Run с `artifact_version_id(_b)` создаётся и отображается в истории.
- Все панели скрываются/показываются без поломки layout.

---

### Шаг 5 — Тесты и регрессия (сложность: medium)

**Файлы**:
- `BenchmarkServiceTest.java` — startRun с version ids; rerun наследует параметры; `source_run_id` заполняется.
- `RuntimeLifecycleMigrationTest.java` — миграция шага 1.

```java
// Примеры assertions
assertNotNull(run.getArtifactVersionId());
assertEquals(sourceRunId, rerun.getSourceRunId());
// Topology benchmark flow не изменилась:
assertEquals("ai", flow.getNodes().get(0).getKind());
```

**Проверка**:
- `./gradlew compileJava`
- `./gradlew test --tests ru.hgd.sdlc.benchmark.application.BenchmarkServiceTest`
- Ручной e2e: создать кейс → открыть Lab → Edit A → Save Draft → Run → Rerun с override.

---

## Риски

| Риск | Воздействие | Снижение |
|------|-------------|----------|
| Рассинхрон `artifact_id` и `artifact_version_id` | high | Валидация в сервисе: version принадлежит нужному artifact |
| Потеря воспроизводимости при fallback на latest | high | Всегда записывать effective version id, даже если выбрана latest |
| Регрессия benchmark flow topology | high | Инвариант в тестах: `buildFlow` topology неизменна |
| Конкурентные правки draft из Lab | med | `resource_version` + idempotency key при save |

---

## Критерии готовности

- [ ] Клик на кейс в Benchmark → открывается Lab workspace.
- [ ] Version selector в Edit A/B загружает версии skill/rule.
- [ ] `Save Draft` сохраняет изменения в артефакте.
- [ ] Run с pinned `artifact_version_id(_b)` создаётся и виден в истории.
- [ ] Live граф с пульсацией нод работает во время run.
- [ ] Rerun создаёт новый run с `source_run_id` и optonally изменёнными параметрами.
- [ ] Panels dropdown скрывает/показывает панели без поломки layout.
- [ ] Benchmark flow topology не изменилась (`./gradlew test` проходит).
- [ ] Нет регрессий в `BenchmarkRun.jsx` (diff, comments, verdict, report).
