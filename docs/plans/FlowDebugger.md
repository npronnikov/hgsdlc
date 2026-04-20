# План реализации: Flow Debugger

## Обзор архитектуры

```
FlowEditor ──[Debug]──→ /flow-debug?flowId=...
                              │
                    ┌─────────┴──────────┐
                    │   FlowDebugger     │
                    ├────────┬───────────┤
                    │Version │  LiveGraph│  NodeDetail / GateInput / GateReview
                    │History │  Timeline │  (правая панель переключается по режиму)
                    │+ Runs  │           │
                    └────────┴───────────┘
                         [Run Draft]  → создаёт ран с debug_mode=true
                         [Publish]    → POST /flows/{flowId}/save?publish=true
```

---

## Phase 1: Backend

### Шаг 1 — Миграция `049-runtime-debug-mode.sql`

Файл: `backend/src/main/resources/db/changelog/049-runtime-debug-mode.sql`

```sql
--liquibase formatted sql
--changeset hgd:049-runtime-debug-mode
ALTER TABLE runs ADD COLUMN debug_mode BOOLEAN NOT NULL DEFAULT FALSE;
```

Зарегистрировать в `backend/src/main/resources/db/changelog/db.changelog-master.yaml`.

---

### Шаг 2 — `RunEntity`: добавить поле `debugMode`

Файл: `backend/src/main/java/ru/hgd/sdlc/runtime/domain/RunEntity.java`

```java
@Column(name = "debug_mode", nullable = false)
private boolean debugMode = false;
```

---

### Шаг 3 — `CreateRunCommand`: добавить `debugMode`

Файл: `backend/src/main/java/ru/hgd/sdlc/runtime/application/command/CreateRunCommand.java`

Добавить последним полем:
```java
Boolean debugMode
```

---

### Шаг 4 — `RuntimeController`: `RunCreateRequest` и маппинг

Файл: `backend/src/main/java/ru/hgd/sdlc/runtime/api/RuntimeController.java`

В `RunCreateRequest` добавить:
```java
@JsonProperty("debug_mode") Boolean debugMode
```

В методе `createRun` при построении `CreateRunCommand` добавить `request.debugMode()`.

---

### Шаг 5 — `RunLifecycleService.createRun`: логика debug_mode

Файл: `backend/src/main/java/ru/hgd/sdlc/runtime/application/service/RunLifecycleService.java`

Изменения после `findFirstByCanonicalName`:
```java
boolean debugMode = Boolean.TRUE.equals(command.debugMode());

if (flowVersion.getStatus() != FlowStatus.PUBLISHED) {
    boolean draftDebugOk = debugMode && flowVersion.getStatus() == FlowStatus.DRAFT;
    if (!draftDebugOk) {
        throw new ValidationException("Flow is not published: " + command.flowCanonicalName());
    }
}
```

Передать `debugMode` в `runtimeStepTxService.createRun(...)` последним параметром.

---

### Шаг 6 — `RuntimeStepTxService.createRun`: принять и сохранить `debugMode`

Файл: `backend/src/main/java/ru/hgd/sdlc/runtime/application/RuntimeStepTxService.java`

Добавить параметр `boolean debugMode` последним, проставить в builder:
```java
.debugMode(debugMode)
```

---

### Шаг 7 — `RunResponse`: добавить `debug_mode` и `flow_snapshot`

Файл: `backend/src/main/java/ru/hgd/sdlc/runtime/api/RuntimeController.java`

В record `RunResponse` добавить два поля:
```java
@JsonProperty("debug_mode") boolean debugMode,
@JsonProperty("flow_snapshot") Object flowSnapshot   // nullable
```

Добавить перегрузку `from`:
```java
static RunResponse from(RunEntity run, GateSummaryResponse currentGate) {
    return from(run, currentGate, null);
}

static RunResponse from(RunEntity run, GateSummaryResponse currentGate, Object flowSnapshot) {
    return new RunResponse(..., run.isDebugMode(), flowSnapshot);
}
```

---

### Шаг 8 — `GET /runs/{runId}`: вернуть `flow_snapshot`

В `RuntimeController.getRun`:
```java
return RunResponse.from(run, currentGate, parseJson(run.getFlowSnapshotJson()));
```

`parseJson` уже есть в контроллере (строка 417).

---

### Шаг 9 — `RuntimeQueryService.findGatesByRunId`

Файл: `backend/src/main/java/ru/hgd/sdlc/runtime/application/service/RuntimeQueryService.java`

Добавить метод (`gateInstanceRepository.findByRunIdOrderByOpenedAtDesc` уже есть):
```java
public List<GateInstanceEntity> findGatesByRunId(UUID runId) {
    return gateInstanceRepository.findByRunIdOrderByOpenedAtDesc(runId);
}
```

---

### Шаг 10 — `GET /runs/{runId}/gates`

Файл: `backend/src/main/java/ru/hgd/sdlc/runtime/api/RuntimeController.java`

```java
@GetMapping("/runs/{runId}/gates")
public List<GateSummaryResponse> listGates(@PathVariable UUID runId) {
    return runtimeQueryService.findGatesByRunId(runId).stream()
            .map(this::toGateSummary).toList();
}
```

---

### Шаг 11 — `RunRepository`: фильтр по `canonicalName` + `debugMode` + лимит

Файл: `backend/src/main/java/ru/hgd/sdlc/runtime/infrastructure/RunRepository.java`

```java
List<RunEntity> findByFlowCanonicalNameAndDebugModeOrderByCreatedAtDesc(
        String flowCanonicalName, boolean debugMode, Pageable pageable);
```

---

### Шаг 12 — `GET /runs/debug`: новый endpoint

В `RuntimeQueryService` добавить:
```java
public List<RunEntity> findDebugRuns(String canonicalName, int limit) {
    int effectiveLimit = Math.min(Math.max(limit, 1), 200);
    return runRepository.findByFlowCanonicalNameAndDebugModeOrderByCreatedAtDesc(
            canonicalName, true, PageRequest.of(0, effectiveLimit));
}
```

В `RuntimeController`:
```java
@GetMapping("/runs/debug")
public List<RunResponse> listDebugRuns(
        @RequestParam String canonicalName,
        @RequestParam(name = "limit", defaultValue = "50") int limit
) {
    return runtimeQueryService.findDebugRuns(canonicalName, limit).stream()
            .map(run -> RunResponse.from(run,
                    runtimeQueryService.findCurrentGate(run.getId())
                            .map(this::toGateSummary).orElse(null)))
            .toList();
}
```

---

## Phase 2: Frontend

### Шаг 13 — `useRunPolling.js` — новый хук

Файл: `frontend/src/hooks/useRunPolling.js`

Полинг трёх эндпоинтов параллельно: `/runs/{id}`, `/runs/{id}/nodes`, `/runs/{id}/gates`.
Интервал 2 сек (активный ран) / 10 сек (завершённый).

```js
const ACTIVE_STATUSES = ['created', 'running', 'waiting_gate', 'waiting_publish', 'publish_failed'];

export function useRunPolling(runId) {
  // load: Promise.all([getRun, getNodes, getGates])
  // interval: isActive ? 2000 : 10000
  // returns: { run, nodeExecutions, gates, isActive, loading, error, refresh }
}
```

---

### Шаг 14 — `flowLayout.js` — утилита построения графа

Файл: `frontend/src/utils/flowLayout.js`

Строит `{ nodes, edges }` для ReactFlow из `flowSnapshot` (FlowModel).
Поддерживает направления LR/TB. ReactFlow уже в зависимостях (`reactflow ^11.11.3`).

---

### Шаг 15 — `LiveGraph.jsx` — граф с реалтайм-статусами

Файл: `frontend/src/components/run/LiveGraph.jsx`

Ключевые поведения:
- Обогащает ноды статусами из `nodeExecutions` (latest per node_id)
- Автозум на активную ноду при смене `activeNodeId` (с анимацией 400ms)
- `fitView` при завершении рана
- Переключатель направления LR/TB

Props: `{ flowSnapshot, nodeExecutions, activeNodeId, isActive, onNodeClick }`

Зависимости: ReactFlow, `FlowNode` из `components/flow/FlowNode.jsx` (уже есть), `flowLayout.js`.

---

### Шаг 16 — `GateInputPanel.jsx` и `GateReviewPanel.jsx` — встроенные гейты

Файлы:
- `frontend/src/components/run/GateInputPanel.jsx`
- `frontend/src/components/run/GateReviewPanel.jsx`

**GateInputPanel** — форма для `human_input` гейтов.
Props: `{ gate, onSubmitted }`
Вызывает `POST /gates/{gateId}/submit-input`.

**GateReviewPanel** — ревью изменений для `human_approval` гейтов.
Props: `{ runId, gate, gates, onDecision, onRefresh }`
Функциональность:
- Список изменённых файлов (`GET /gates/{gateId}/changes`)
- Monaco diff editor для просмотра диффа (`GET /gates/{gateId}/diff?path=...`)
- Кнопки: **Approve** (`POST /gates/{gateId}/approve`), **Request Rework** (`POST /gates/{gateId}/request-rework`)
- Chat (`GET /gates/{gateId}/chat`, `POST /gates/{gateId}/ask`)

Monaco Editor и все нужные API endpoints уже есть в main.

---

### Шаг 17 — `NodeDetailPanel.jsx` — детали ноды

Файл: `frontend/src/components/run/NodeDetailPanel.jsx`

Три вкладки:
- **Config** — инструкция ноды в Monaco Editor (read-only), execution_context, produced_artifacts
- **Log** — лог выполнения (фильтрация `nodeExecutions` по node_id + polling лога)
- **Info** — статус, attempt_no, started_at, error_code

Props: `{ nodeModel, nodeExecution, runId }`

Monaco Editor (`@monaco-editor/react ^4.6.0`) уже в зависимостях.

---

### Шаг 18 — `FlowDebugger.jsx` — новая страница

Файл: `frontend/src/pages/FlowDebugger.jsx`

URL: `/flow-debug?flowId=order-processing`

**Инициализация:**
- `GET /flows/{flowId}` → текущая версия (DRAFT или PUBLISHED) + метаданные
- `GET /flows/{flowId}/versions` → список версий для левой панели
- вычислить `debugCanonicalName` (приоритет: `latest DRAFT canonical_name`, fallback: canonical из query)
- `GET /runs/debug?canonicalName=...&limit=50` → история debug-ранов

**Три колонки:**

```
┌──────────────┬──────────────────────┬──────────────────────────┐
│ LEFT         │ CENTER               │ RIGHT (mode-switched)    │
│              │                      │                          │
│ Versions:    │ [LiveGraph]          │ mode=execute:            │
│ ▶ DRAFT v1.3│                      │   NodeDetailPanel        │
│   saved 2м   │ ──────────────────── │   Instruction/Log/Info   │
│ ── runs ──   │ [ExecutionTimeline]  │                          │
│ • #3 ✗      │                      │ mode=gate:input:          │
│ • #2 ✗      │                      │   GateInputPanel         │
│ • #1 ✓      │                      │   (форма ввода)          │
│              │                      │                          │
│ v1.2 PUBL.  │                      │ mode=gate:approval:       │
└──────────────┴──────────────────────┘   GateReviewPanel        │
                                          (Monaco diff + решение) │
                                      └──────────────────────────┘
```

**Режимы правой панели (`workspaceMode`):**
- `execute` — показывает `NodeDetailPanel` для выбранной/активной ноды
- `gate:input` — показывает `GateInputPanel` когда `run.current_gate.gate_kind === 'human_input'`
- `gate:approval` — показывает `GateReviewPanel` когда `run.current_gate.gate_kind === 'human_approval'`

Переключение автоматическое при изменении `run.current_gate` (через `useRunPolling`). Баннер в шапке центральной колонки сигнализирует о наличии активного гейта с кнопкой «Dismiss» — позволяет вернуться к `execute` без ответа на гейт.

**Кнопки в шапке:**

| Кнопка | Условие показа | Действие |
|---|---|---|
| **Run Draft** | выбран проект + есть DRAFT версия | `POST /runs` с `debug_mode: true`, `publish_mode: local` и `Idempotency-Key` header → `useRunPolling` |
| **Publish Draft** | `selectedRun.status === 'completed'` | `GET /flows/{flowId}/versions/{draftVersion}` → `POST /flows/{flowId}/save` с `publish: true` |
| **Retry AI node** | `run.status === 'failed'` и `error_code === 'NODE_VALIDATION_FAILED'` | `POST /runs/{runId}/retry` |

**Левая панель:**
- Версии из `GET /flows/{flowId}/versions`: статус (DRAFT/PUBLISHED), дата сохранения
- Debug-раны из `GET /runs/debug?canonicalName=...&limit=50`: клик переключает активный ран

**Центр:**
- `LiveGraph` с `useRunPolling(selectedRunId)` — автообновление пока ран активен
- `ExecutionTimeline` под графом

**Правая панель:**
- `NodeDetailPanel` в режиме `execute` — реагирует на клик по ноде в графе
- `GateInputPanel` в режиме `gate:input`
- `GateReviewPanel` в режиме `gate:approval`

**Publish flow:**
```js
const publishDraft = async () => {
  const flow = await apiRequest(`/flows/${flowId}/versions/${draftVersion.version}`);
  await apiRequest(`/flows/${flowId}/save`, {
    method: 'POST',
    headers: { 'Idempotency-Key': crypto.randomUUID() },
    body: JSON.stringify({
      flow_id: flow.flow_id,
      flow_yaml: flow.flow_yaml,
      coding_agent: flow.coding_agent,
      platform_code: flow.platform_code,
      scope: flow.scope,
      flow_kind: flow.flow_kind,
      lifecycle_status: flow.lifecycle_status,
      resource_version: flow.resource_version,
      publish: true,
    }),
  });
};
```

---

### Шаг 19 — `App.jsx`: зарегистрировать маршрут

Файл: `frontend/src/App.jsx`

```jsx
import FlowDebugger from './pages/FlowDebugger.jsx';
// ...
<Route path="/flow-debug" element={<FlowDebugger />} />
```

---

### Шаг 20 — `FlowEditor.jsx`: кнопка Debug

Файл: `frontend/src/pages/FlowEditor.jsx`

Добавить рядом с кнопкой **Test Run**, показывать только при `currentStatus === 'draft'`:

```jsx
<Button
  icon={<BugOutlined />}
  onClick={() => navigate(`/flow-debug?flowId=${flowMeta.flowId}`)}
>
  Debug
</Button>
```

---

## Порядок реализации

```
Шаг 1-2   → миграция + RunEntity                  (~15 мин)
Шаг 3-6   → команда + сервисы                     (~30 мин)
Шаг 7-8   → RunResponse + flow_snapshot           (~15 мин)
Шаг 9-10  → /gates endpoint                       (~15 мин)
Шаг 11-12 → RunRepository + /runs/debug           (~20 мин)
───────────────────────────────────────────────────────────
Шаг 13-14 → хук + утилита графа                   (~30 мин)
Шаг 15    → LiveGraph                             (~30 мин)
Шаг 16    → GateInputPanel + GateReviewPanel      (~60 мин)
Шаг 17    → NodeDetailPanel                       (~30 мин)
Шаг 18    → FlowDebugger страница                 (~90 мин)
Шаг 19-20 → роут + кнопка в редакторе            (~10 мин)
```

**Итого:** ~6 часов. Backend и Frontend независимы — можно вести параллельно.
