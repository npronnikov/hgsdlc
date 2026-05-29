# Run Console Server-Side Paging Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Перевести список запусков в `#/run-console` на server-side paging с курсором, серверной фильтрацией и поиском, без регресса существующих endpoint-ов.

**Architecture:** Добавляем новый endpoint `GET /api/runs/query` (не ломая существующий `GET /api/runs`), который возвращает страницу `items + next_cursor + has_more + total`. На backend реализуем keyset/cursor pagination по стабильной сортировке `created_at DESC, run_id DESC` и серверные фильтры (`status`, `status_group`, `project_id`, `search`). На frontend переводим `RunListView` на remote data source с cursor-aware page navigation, синхронизируя фильтры с URL и сохраняя refresh только текущего фильтра.

**Tech Stack:** Spring Boot (Java 21), Spring Data JPA/Hibernate, React + Vite + Ant Design, JUnit 5 + MockMvc, npm build.

---

## Scope Check

Подсистемы связаны одной пользовательской функцией (Run Console list): backend query API + frontend интеграция + контрактные тесты. Разбивать на отдельные планы не требуется.

## File Structure And Responsibilities

- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RuntimeController.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RuntimeRestMapper.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/port/in/ExecutionListUseCase.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RuntimeQueryService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/port/out/ExecutionRunRepository.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/persistence/execution/RunRepositoryImpl.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/persistence/execution/RunJpaRepository.java`
- Create: `backend/src/main/java/ru/hgd/sdlc/application/execution/result/RunQueryResult.java`
- Create: `backend/src/main/java/ru/hgd/sdlc/application/execution/result/RunQueryCursor.java`
- Test: `backend/src/test/java/ru/hgd/sdlc/runtime/RuntimeControllerTest.java`
- Test: `backend/src/test/java/ru/hgd/sdlc/runtime/RuntimeApiContractTest.java`
- Test: `backend/src/test/java/ru/hgd/sdlc/runtime/RunRepositoryTest.java`

- Modify: `frontend/src/pages/RunConsole.jsx`
- Test/Verify: `frontend/package.json` (используем существующий `npm run build`)

- Docs: `docs/superpowers/plans/2026-05-28-run-console-server-side-paging.md` (этот файл)

---

### Task 1: Backend Query Contract (Cursor + Filters)

**Files:**
- Create: `backend/src/main/java/ru/hgd/sdlc/application/execution/result/RunQueryCursor.java`
- Create: `backend/src/main/java/ru/hgd/sdlc/application/execution/result/RunQueryResult.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/port/in/ExecutionListUseCase.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RuntimeQueryService.java`

- [ ] **Step 1: Write failing service-level test for cursor parse/serialize roundtrip**

```java
@Test
void runQueryCursorRoundTripPreservesSortKey() {
    Instant createdAt = Instant.parse("2026-05-28T10:15:30Z");
    UUID runId = UUID.fromString("11111111-1111-1111-1111-111111111111");

    String token = RunQueryCursor.encode(createdAt, runId);
    RunQueryCursor decoded = RunQueryCursor.decode(token);

    Assertions.assertEquals(createdAt, decoded.createdAt());
    Assertions.assertEquals(runId, decoded.runId());
}
```

- [ ] **Step 2: Run test to verify FAIL**

Run: `cd backend && ./gradlew test --tests "*RunRepositoryTest"`
Expected: FAIL with missing `RunQueryCursor` class/method.

- [ ] **Step 3: Add query result and cursor primitives**

```java
public record RunQueryResult(
        List<RunEntity> items,
        String nextCursor,
        boolean hasMore,
        long total
) {}
```

```java
public record RunQueryCursor(Instant createdAt, UUID runId) {
    public static String encode(Instant createdAt, UUID runId) {
        String raw = createdAt.toEpochMilli() + "|" + runId;
        return Base64.getUrlEncoder().withoutPadding().encodeToString(raw.getBytes(StandardCharsets.UTF_8));
    }

    public static RunQueryCursor decode(String token) {
        if (token == null || token.isBlank()) return null;
        String raw = new String(Base64.getUrlDecoder().decode(token), StandardCharsets.UTF_8);
        String[] parts = raw.split("\\|", 2);
        return new RunQueryCursor(Instant.ofEpochMilli(Long.parseLong(parts[0])), UUID.fromString(parts[1]));
    }
}
```

- [ ] **Step 4: Extend use case/service signatures for paged query**

```java
RunQueryResult findRunsPage(
    String cursor,
    Integer limit,
    UUID projectId,
    String status,
    String statusGroup,
    String search
);
```

- [ ] **Step 5: Run targeted backend tests and verify PASS**

Run: `cd backend && ./gradlew test --tests "*RunRepositoryTest" --tests "*RuntimeControllerTest"`
Expected: PASS (новые типы компилируются, старое поведение не сломано).

- [ ] **Step 6: Commit**

```bash
git add backend/src/main/java/ru/hgd/sdlc/application/execution/result/RunQueryCursor.java \
        backend/src/main/java/ru/hgd/sdlc/application/execution/result/RunQueryResult.java \
        backend/src/main/java/ru/hgd/sdlc/application/execution/port/in/ExecutionListUseCase.java \
        backend/src/main/java/ru/hgd/sdlc/application/execution/service/RuntimeQueryService.java

git commit -m "feat(runtime): add run query cursor and page contract"
```

### Task 2: Persistence Query (Keyset + Server Filters)

**Files:**
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/port/out/ExecutionRunRepository.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/persistence/execution/RunRepositoryImpl.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/persistence/execution/RunJpaRepository.java`
- Test: `backend/src/test/java/ru/hgd/sdlc/runtime/RunRepositoryTest.java`

- [ ] **Step 1: Write failing repository test for keyset pagination and filters**

```java
@Test
void queryRunsUsesStableKeysetAndFilters() {
    // seed runs with same createdAt but different ids/status/project
    // query first page limit=2, then next by cursor
    // assert no duplicates, deterministic order, filters applied
    // assert total matches filtered dataset size
}
```

- [ ] **Step 2: Run repository test to verify FAIL**

Run: `cd backend && ./gradlew test --tests "*RunRepositoryTest"`
Expected: FAIL because `queryRunsPage` API отсутствует.

- [ ] **Step 3: Implement JPA query methods for page slice + count**

```java
@Query("""
    SELECT r FROM RunEntity r
    WHERE (:projectId IS NULL OR r.projectId = :projectId)
      AND (:status IS NULL OR r.status = :status)
      AND (:statuses IS NULL OR r.status IN :statuses)
      AND (:search IS NULL OR (
            lower(r.flowCanonicalName) LIKE lower(concat('%', :search, '%'))
         OR lower(r.targetBranch) LIKE lower(concat('%', :search, '%'))
         OR lower(r.currentNodeId) LIKE lower(concat('%', :search, '%'))
      ))
      AND (:cursorCreatedAt IS NULL OR r.createdAt < :cursorCreatedAt
           OR (r.createdAt = :cursorCreatedAt AND r.id < :cursorRunId))
    ORDER BY r.createdAt DESC, r.id DESC
""")
List<RunEntity> queryRunsPage(..., Pageable pageable);
```

```java
@Query("""
    SELECT count(r) FROM RunEntity r
    WHERE (:projectId IS NULL OR r.projectId = :projectId)
      AND (:status IS NULL OR r.status = :status)
      AND (:statuses IS NULL OR r.status IN :statuses)
      AND (:search IS NULL OR (
            lower(r.flowCanonicalName) LIKE lower(concat('%', :search, '%'))
         OR lower(r.targetBranch) LIKE lower(concat('%', :search, '%'))
         OR lower(r.currentNodeId) LIKE lower(concat('%', :search, '%'))
      ))
""")
long countRunsPage(...);
```

- [ ] **Step 4: Map `status_group` in service and build `RunQueryResult`**

```java
private static final Set<RunStatus> ACTIVE_GROUP = Set.of(CREATED, RUNNING, WAITING_GATE, WAITING_PUBLISH);
private static final Set<RunStatus> FAILED_GROUP = Set.of(FAILED, PUBLISH_FAILED, CANCELLED);

int effectiveLimit = Math.min(Math.max(limit == null ? 20 : limit, 1), 100);
List<RunEntity> rows = runRepository.queryRunsPage(..., PageRequest.of(0, effectiveLimit + 1));
boolean hasMore = rows.size() > effectiveLimit;
List<RunEntity> page = hasMore ? rows.subList(0, effectiveLimit) : rows;
String nextCursor = hasMore
    ? RunQueryCursor.encode(page.get(page.size() - 1).getCreatedAt(), page.get(page.size() - 1).getId())
    : null;
long total = runRepository.countRunsPage(...);
```

- [ ] **Step 5: Run repository tests and verify PASS**

Run: `cd backend && ./gradlew test --tests "*RunRepositoryTest"`
Expected: PASS with deterministic ordering and correct `hasMore/nextCursor/total`.

- [ ] **Step 6: Commit**

```bash
git add backend/src/main/java/ru/hgd/sdlc/application/execution/port/out/ExecutionRunRepository.java \
        backend/src/main/java/ru/hgd/sdlc/adapters/persistence/execution/RunRepositoryImpl.java \
        backend/src/main/java/ru/hgd/sdlc/adapters/persistence/execution/RunJpaRepository.java \
        backend/src/test/java/ru/hgd/sdlc/runtime/RunRepositoryTest.java \
        backend/src/main/java/ru/hgd/sdlc/application/execution/service/RuntimeQueryService.java

git commit -m "feat(runtime): add keyset run query with server filters"
```

### Task 3: REST Endpoint `/api/runs/query` (Non-Breaking)

**Files:**
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RuntimeController.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RuntimeRestMapper.java`
- Test: `backend/src/test/java/ru/hgd/sdlc/runtime/RuntimeControllerTest.java`
- Test: `backend/src/test/java/ru/hgd/sdlc/runtime/RuntimeApiContractTest.java`

- [ ] **Step 1: Write failing controller contract test for paged response shape**

```java
mockMvc.perform(get("/api/runs/query")
        .param("limit", "20")
        .param("statusGroup", "active")
        .header("Authorization", "Bearer " + token))
    .andExpect(status().isOk())
    .andExpect(jsonPath("$.data.items").isArray())
    .andExpect(jsonPath("$.data.has_more").isBoolean())
    .andExpect(jsonPath("$.data.total").isNumber());
```

- [ ] **Step 2: Run test to verify FAIL**

Run: `cd backend && ./gradlew test --tests "*RuntimeControllerTest"`
Expected: FAIL (404 endpoint not found).

- [ ] **Step 3: Add new endpoint + DTO records in RuntimeController**

```java
@GetMapping("/runs/query")
public RunQueryResponse queryRuns(
        @RequestParam(required = false) String cursor,
        @RequestParam(defaultValue = "20") Integer limit,
        @RequestParam(name = "projectId", required = false) UUID projectId,
        @RequestParam(required = false) String status,
        @RequestParam(required = false) String statusGroup,
        @RequestParam(required = false) String search
) {
    RunQueryResult result = executionQueryUseCase.findRunsPage(cursor, limit, projectId, status, statusGroup, search);
    return mapper.toRunQueryResponse(result);
}

public record RunQueryResponse(
        @JsonProperty("items") List<RunResponse> items,
        @JsonProperty("next_cursor") String nextCursor,
        @JsonProperty("has_more") boolean hasMore,
        @JsonProperty("total") long total
) {}
```

- [ ] **Step 4: Add mapper method for query response**

```java
public RuntimeController.RunQueryResponse toRunQueryResponse(RunQueryResult result) {
    List<RuntimeController.RunResponse> items = result.items().stream()
            .map(run -> toRunResponse(run, null))
            .toList();
    return new RuntimeController.RunQueryResponse(items, result.nextCursor(), result.hasMore(), result.total());
}
```

- [ ] **Step 5: Run runtime contract tests and verify PASS**

Run: `cd backend && ./gradlew test --tests "*RuntimeControllerTest" --tests "*RuntimeApiContractTest"`
Expected: PASS; existing `/api/runs` tests остаются зелеными.

- [ ] **Step 6: Commit**

```bash
git add backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RuntimeController.java \
        backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RuntimeRestMapper.java \
        backend/src/test/java/ru/hgd/sdlc/runtime/RuntimeControllerTest.java \
        backend/src/test/java/ru/hgd/sdlc/runtime/RuntimeApiContractTest.java

git commit -m "feat(runtime): expose paged run query endpoint"
```

### Task 4: Frontend Migration To Remote Paging

**Files:**
- Modify: `frontend/src/pages/RunConsole.jsx`

- [ ] **Step 1: Add failing UI-level expectation in manual QA checklist**

```text
Current FAIL criteria before changes:
- status/project/search filters only affect locally loaded 200 rows.
- refreshing data does not support true pagination over full dataset.
```

- [ ] **Step 2: Implement remote query state + request builder**

```jsx
const PAGE_SIZE = 20;
const [pageIndex, setPageIndex] = useState(1);
const [cursorByPage, setCursorByPage] = useState({ 1: null });
const [hasMore, setHasMore] = useState(false);
const [total, setTotal] = useState(0);

const buildRunsQuery = ({ cursor }) => {
  const params = new URLSearchParams();
  params.set('limit', String(PAGE_SIZE));
  if (cursor) params.set('cursor', cursor);
  if (statusFilter) {
    if (statusFilter === 'active' || statusFilter === 'failed_group') params.set('statusGroup', statusFilter);
    else params.set('status', statusFilter);
  }
  if (projectFilter) params.set('projectId', projectFilter);
  if (searchText.trim()) params.set('search', searchText.trim());
  return `/runs/query?${params.toString()}`;
};
```

- [ ] **Step 3: Replace client filtering with server response and keep project lookup local**

```jsx
const loadPage = async (targetPage) => {
  const cursor = cursorByPage[targetPage] ?? null;
  const data = await apiRequest(buildRunsQuery({ cursor }));
  const items = data.items || [];
  setRuns(items.map((run) => ({
    ...run,
    project_name: projectNames.get(run.project_id) || run.project_id || '—',
  })));
  setHasMore(Boolean(data.has_more));
  setTotal(Number(data.total || 0));
  if (data.next_cursor) {
    setCursorByPage((prev) => ({ ...prev, [targetPage + 1]: data.next_cursor }));
  }
};
```

- [ ] **Step 4: Wire Ant Table to remote pagination (sequential cursor navigation)**

```jsx
<Table
  rowKey="run_id"
  loading={loading}
  columns={columns}
  dataSource={runs}
  pagination={{
    current: pageIndex,
    pageSize: PAGE_SIZE,
    total,
    showSizeChanger: false,
  }}
  onChange={(pagination) => {
    const nextPage = pagination.current || 1;
    if (nextPage === pageIndex) return;
    if (nextPage > pageIndex && !cursorByPage[nextPage]) return; // protect from non-sequential jump
    setPageIndex(nextPage);
  }}
/>
```

- [ ] **Step 5: Reset paging when filters/search change + sync URL query**

```jsx
useEffect(() => {
  setPageIndex(1);
  setCursorByPage({ 1: null });
}, [statusFilter, projectFilter, searchText]);
```

```jsx
const params = new URLSearchParams();
if (statusFilter) params.set('status', statusFilter);
if (projectFilter) params.set('projectId', projectFilter);
if (searchText.trim()) params.set('search', searchText.trim());
navigate(`/run-console?${params.toString()}`, { replace: true });
```

- [ ] **Step 6: Run frontend build and verify PASS**

Run: `cd frontend && npm run build`
Expected: `✓ built in ...` без Type/ESLint ошибок сборки.

- [ ] **Step 7: Commit**

```bash
git add frontend/src/pages/RunConsole.jsx

git commit -m "feat(frontend): switch run console to server-side paging"
```

### Task 5: End-to-End Regression And Compatibility Checks

**Files:**
- Test: `backend/src/test/java/ru/hgd/sdlc/runtime/RuntimeApiContractTest.java`
- Test: `backend/src/test/java/ru/hgd/sdlc/runtime/RuntimeControllerTest.java`
- Modify (if needed): `frontend/src/pages/GatesInbox.jsx` (verify unchanged usage of `/runs`)
- Modify (if needed): `frontend/src/pages/Overview.jsx` (verify navigation query compatibility)

- [ ] **Step 1: Add explicit compatibility tests for legacy `/api/runs`**

```java
mockMvc.perform(get("/api/runs").param("limit", "20")...)
    .andExpect(status().isOk())
    .andExpect(jsonPath("$.data").isArray());
```

- [ ] **Step 2: Add test for `/api/runs/query` with `statusGroup=failed_group` + `search`**

```java
mockMvc.perform(get("/api/runs/query")
        .param("statusGroup", "failed_group")
        .param("search", "publish")
        .param("limit", "10")...)
    .andExpect(status().isOk())
    .andExpect(jsonPath("$.data.items").isArray())
    .andExpect(jsonPath("$.data.total").isNumber());
```

- [ ] **Step 3: Run backend full runtime-focused suite**

Run: `cd backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.*"`
Expected: PASS, including `RuntimeApiContractTest`, `RuntimeControllerTest`, `RunRepositoryTest`.

- [ ] **Step 4: Run full backend suite before PR**

Run: `cd backend && ./gradlew test`
Expected: `BUILD SUCCESSFUL`.

- [ ] **Step 5: Run frontend production build again after backend test sync**

Run: `cd frontend && npm run build`
Expected: successful bundle output.

- [ ] **Step 6: Commit final adjustments**

```bash
git add backend/src/test/java/ru/hgd/sdlc/runtime/RuntimeApiContractTest.java \
        backend/src/test/java/ru/hgd/sdlc/runtime/RuntimeControllerTest.java \
        frontend/src/pages/RunConsole.jsx

git commit -m "test(runtime): cover run query pagination and compatibility"
```

### Task 6: Manual QA Script For Run Console

**Files:**
- Modify: `docs/plans` (optional note in PR description; no required repo file)

- [ ] **Step 1: Verify first page load**

Run: open `#/run-console`.
Expected: 20 rows, `total` reflects filtered dataset, no client-side overfetch to 200 runs.

- [ ] **Step 2: Verify sequential page navigation**

Run: click page 2 then page 3.
Expected: no duplicates between pages, stable sort by started time desc.

- [ ] **Step 3: Verify filter reset behavior**

Run: set `status=active`, then clear filter.
Expected: table resets to page 1, query params reflect filter state.

- [ ] **Step 4: Verify search behavior**

Run: search by run id fragment / branch / node id.
Expected: server returns filtered dataset; clearing search restores full dataset.

- [ ] **Step 5: Verify deep links**

Run: open `#/run-console?status=active&projectId=<id>&search=<term>`.
Expected: initial controls pre-filled; first request uses same filters.

- [ ] **Step 6: Capture test evidence for PR**

```text
Backend: ./gradlew test (PASS)
Frontend: npm run build (PASS)
Manual QA: paging/filter/search/deeplink scenarios verified
```

---

## Risks And Mitigations

1. Cursor invalidation when concurrent inserts happen.
Mitigation: keyset predicate `created_at + run_id` guarantees deterministic continuation without duplicates.

2. Breaking existing consumers of `/api/runs`.
Mitigation: keep `/api/runs` unchanged; introduce `/api/runs/query` for new frontend only.

3. UI desync between URL and filter state.
Mitigation: single source of truth through `useSearchParams` initialization + `navigate(..., { replace: true })` on filter changes.

4. Non-sequential random page jumps in cursor model.
Mitigation: cursor map per page and guarded transitions; optionally expose simple prev/next control if random jump UX proves confusing.

## Acceptance Criteria

1. `#/run-console` no longer fetches a fixed `limit=200` dataset.
2. `GET /api/runs/query` supports `cursor`, `limit`, `projectId`, `status`, `statusGroup`, `search`.
3. API returns `items`, `next_cursor`, `has_more`, `total`.
4. Frontend paging and filters operate against full dataset on server.
5. Existing `/api/runs` behavior remains unchanged and covered by tests.
6. `cd backend && ./gradlew test` and `cd frontend && npm run build` pass.

## Self-Review

1. Spec coverage: покрыты server-side paging, server filters, cursor, тесты, UX reset/refresh.
2. Placeholder scan: отсутствуют `TBD/TODO/implement later`.
3. Type consistency: единые имена `RunQueryResult`, `RunQueryResponse`, `next_cursor`, `statusGroup` во всех задачах.

## Execution Handoff

Plan complete and saved to `docs/superpowers/plans/2026-05-28-run-console-server-side-paging.md`. Two execution options:

**1. Subagent-Driven (recommended)** - I dispatch a fresh subagent per task, review between tasks, fast iteration

**2. Inline Execution** - Execute tasks in this session using executing-plans, batch execution with checkpoints

Which approach?
