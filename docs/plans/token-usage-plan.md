# План реализации

## Краткое резюме
Добавляем сбор token usage для AI-нод и агрегированное отображение на уровне Run. План состоит из 9 шагов: сначала схема БД и value object, затем clean-architecture порт и стратегии парсинга по coding agent, после этого безопасная интеграция в runtime, API и Run Console. Основной риск - агентские JSON/JSONL форматы нестабильны, поэтому extraction должен быть best-effort и никогда не тормозить или валить run.

## Архитектурные решения
- **Run-level aggregate + node-level source of truth**: `node_executions.token_usage_json` хранит usage конкретной попытки ноды, `runs.token_usage_json` хранит материализованную сумму по run. Только run-level поле недостаточно: при retry/rework/shared session нельзя будет объяснить расхождения и безопасно пересчитать агрегат.
- **Agent-specific strategy через порт**: application layer знает о контракте `AgentTokenUsageParser`, но не знает деталей Codex/Claude/Qwen/Gigacode JSONL. Реализации стратегий живут рядом с agent adapters/log parsers и выбираются по `coding_agent`.
- **Best-effort, non-blocking**: ошибка чтения stdout, неизвестный формат или JSON parse error пишутся в audit как diagnostic event, но не меняют исход выполнения ноды и run.
- **Агрегат пересчитывается, а не инкрементируется вслепую**: после каждой попытки AI-ноды пересчитать `runs.token_usage_json` из всех `node_executions` данного run. Это дешевле и безопаснее для retry/rework, чем поддерживать дельты и rollback.
- **Нормализованная модель, raw details отдельно**: в UI и API отдаём стабильные поля `input/output/total/...`, а agent-specific поля сохраняем в `details` только для диагностики.

---

## Шаги реализации

### Шаг 1 — Миграция БД для token usage (low)
**Цель**: добавить место хранения usage на уровне node execution и run aggregate.

**Файлы**:
- `backend/src/main/resources/db/changelog/064-runtime-token-usage.sql` — новый changelog.
- `backend/src/main/resources/db/changelog/db.changelog-master.yaml` — подключить changelog после `063-outbound-hook-header-name.sql`.

**Детали реализации**:
```sql
-- liquibase formatted sql

-- changeset runtime:064
ALTER TABLE node_executions ADD COLUMN token_usage_json TEXT;

-- changeset runtime:065
ALTER TABLE runs ADD COLUMN token_usage_json TEXT;
```

**Зависит от**: нет зависимостей.

**Проверка**:
- `cd backend && ./gradlew compileJava` — JPA entity ещё не знает о полях, схема подключается без синтаксических ошибок при тестах.
- Проверить, что changelog включён в `db.changelog-master.yaml`.

---

### Шаг 2 — Доменные поля и нормализованная модель usage (medium)
**Цель**: отразить новые поля в domain entity и добавить value object для безопасной сериализации/суммирования.

**Файлы**:
- `backend/src/main/java/ru/hgd/sdlc/domain/execution/NodeExecutionEntity.java` — добавить `tokenUsageJson`.
- `backend/src/main/java/ru/hgd/sdlc/domain/execution/RunEntity.java` — добавить `tokenUsageJson`.
- `backend/src/main/java/ru/hgd/sdlc/domain/execution/TokenUsage.java` — новый immutable value object.

**Детали реализации**:
```java
public record TokenUsage(
        long inputTokens,
        long outputTokens,
        long cachedInputTokens,
        long cacheCreationInputTokens,
        long cacheReadInputTokens,
        long reasoningOutputTokens,
        long totalTokens,
        boolean known,
        int knownNodeExecutions,
        int missingNodeExecutions,
        Map<String, Object> details
) {
    public static TokenUsage unknown() { ... }
    public TokenUsage plus(TokenUsage other) { ... }
}
```

**Зависит от**: шаг 1.

**Проверка**:
- `cd backend && ./gradlew compileJava`.
- Unit-тест на `TokenUsage.plus`: суммируются числовые поля, `known=false` не ломает aggregate, `missingNodeExecutions` сохраняется.

---

### Шаг 3 — Порт и стратегии парсинга usage по coding agent (high)
**Цель**: отделить agent-specific extraction от runtime orchestration.

**Файлы**:
- `backend/src/main/java/ru/hgd/sdlc/application/execution/usage/AgentTokenUsageParser.java` — application port.
- `backend/src/main/java/ru/hgd/sdlc/application/execution/usage/AgentTokenUsageParseRequest.java` — request DTO.
- `backend/src/main/java/ru/hgd/sdlc/application/execution/usage/AgentTokenUsageParseResult.java` — result DTO.
- `backend/src/main/java/ru/hgd/sdlc/adapters/plugin/agent/usage/CodexTokenUsageParser.java`.
- `backend/src/main/java/ru/hgd/sdlc/adapters/plugin/agent/usage/ClaudeTokenUsageParser.java`.
- `backend/src/main/java/ru/hgd/sdlc/adapters/plugin/agent/usage/QwenTokenUsageParser.java`.
- `backend/src/main/java/ru/hgd/sdlc/adapters/plugin/agent/usage/GigacodeTokenUsageParser.java`.
- `backend/src/main/java/ru/hgd/sdlc/adapters/plugin/agent/usage/FallbackTokenUsageParser.java`.
- `backend/src/test/java/ru/hgd/sdlc/runtime/application/usage/*Test.java` — parser unit tests.

**Детали реализации**:
```java
public interface AgentTokenUsageParser {
    boolean supports(String codingAgent);

    AgentTokenUsageParseResult parse(AgentTokenUsageParseRequest request);
}

public record AgentTokenUsageParseRequest(
        String codingAgent,
        String stdout,
        String stderr,
        Integer exitCode,
        String agentSessionId
) {}

public record AgentTokenUsageParseResult(
        TokenUsage usage,
        String source,
        List<String> warnings
) {}
```

Strategy notes:
- `CodexTokenUsageParser`: искать JSONL event `turn.completed.usage`; fallback на `token_count.info.last_token_usage`, если такой event появился в stdout. Не использовать cumulative `total_token_usage` для node-level значения.
- `ClaudeTokenUsageParser`: искать финальные result/metadata usage поля в stream-json; поддержать варианты `usage.input_tokens/output_tokens` и cache fields.
- `QwenTokenUsageParser`: искать финальные `stats.models[].tokens` / usage metadata в JSONL. Если текущий `stream-json` не содержит stats, вернуть unknown с warning.
- `GigacodeTokenUsageParser`: отдельная стратегия, даже если сначала реализована как Qwen-like parser. Важно не смешивать provider в одном классе.
- `FallbackTokenUsageParser`: always supports, возвращает `TokenUsage.unknown()` без исключения.

**Зависит от**: шаг 2.

**Проверка**:
- Unit-тесты на успешный parse для Codex/Claude/Qwen sample JSONL.
- Unit-тесты на malformed JSONL: parser возвращает unknown/warnings, не бросает exception.
- Unit-тест на Gigacode unknown path, пока нет подтверждённого формата.

---

### Шаг 4 — Сервис безопасного capture и пересчёта run aggregate (high)
**Цель**: собрать чтение логов, выбор стратегии, запись node usage и пересчёт run usage в одном application service.

**Файлы**:
- `backend/src/main/java/ru/hgd/sdlc/application/execution/TokenUsageCaptureService.java` — новый сервис.
- `backend/src/main/java/ru/hgd/sdlc/application/execution/NodeExecutionTxService.java` — методы записи usage.
- `backend/src/main/java/ru/hgd/sdlc/application/execution/port/out/ExecutionNodeExecutionRepository.java` — использовать/добавить `findByRunIdOrderByStartedAtAsc`.
- `backend/src/main/java/ru/hgd/sdlc/application/execution/port/out/ExecutionRunRepository.java` — save run aggregate уже есть через `save`, проверить контракт.
- `backend/src/test/java/ru/hgd/sdlc/runtime/application/TokenUsageCaptureServiceTest.java`.

**Детали реализации**:
```java
public void captureAfterAiInvocation(
        RunEntity run,
        NodeExecutionEntity execution,
        String codingAgent,
        Path stdoutPath,
        Path stderrPath,
        Integer exitCode
) {
    try {
        // read logs if present
        // resolve parser
        // persist node_executions.token_usage_json
        // recompute runs.token_usage_json from all AI node executions
        // append audit token_usage_captured or token_usage_unavailable
    } catch (Exception ex) {
        // append audit token_usage_capture_failed
        // never rethrow
    }
}
```

Important:
- Метод не должен участвовать в принятии решения о success/failure ноды.
- Внутренние записи лучше делать `REQUIRES_NEW`, как текущие node status updates, чтобы usage сохранился даже перед выбросом `NodeFailureException`.
- Пересчёт run aggregate должен читать все AI node executions и суммировать только валидные `token_usage_json`; невалидные помечать как missing.

**Зависит от**: шаги 2-3.

**Проверка**:
- Если parser падает RuntimeException, сервис пишет diagnostic audit и возвращает управление.
- Если stdout отсутствует, run не падает, aggregate содержит `known=false` или увеличенный `missing_nodes`.
- Если одна из трёх нод имеет usage, а две unknown, run aggregate показывает сумму известной ноды и `missing_nodes=2`.

---

### Шаг 5 — Интеграция capture в AI node execution без влияния на runtime flow (medium)
**Цель**: вызывать capture после каждой попытки AI-ноды на success, failure и cancel path, не меняя state machine.

**Файлы**:
- `backend/src/main/java/ru/hgd/sdlc/application/execution/service/AiNodeExecutionService.java` — вызвать `TokenUsageCaptureService`.
- `backend/src/main/java/ru/hgd/sdlc/bootstrap/*Config.java` — если сервис/стратегии не поднимаются component scan автоматически, зарегистрировать beans.
- `backend/src/test/java/ru/hgd/sdlc/runtime/application/service/AiNodeExecutionServiceTest.java` или существующие runtime integration tests — добавить regression tests.

**Детали реализации**:
```java
try {
    agentResult = runProcess(...);
} catch (ProcessCancelledException ex) {
    tokenUsageCaptureService.captureAfterAiInvocation(
        run, execution, strategy.codingAgent(), stdoutPath, stderrPath, null);
    markCancelled(...);
    return false;
} catch (IOException ex) {
    tokenUsageCaptureService.captureAfterAiInvocation(
        run, execution, strategy.codingAgent(), stdoutPath, stderrPath, null);
    throw ...
}

tokenUsageCaptureService.captureAfterAiInvocation(
    run, execution, strategy.codingAgent(), stdoutPath, stderrPath, agentResult.exitCode());

if (agentResult.exitCode() != 0) {
    throw ...
}
```

Important:
- Capture должен выполняться сразу после `runProcess`, до `validateNodeOutputs`, чтобы usage сохранился даже если outputs невалидны.
- В non-zero exit path capture вызывается до `NodeFailureException`.
- Любой failure capture не должен менять `agentResult.exitCode` handling.

**Зависит от**: шаг 4.

**Проверка**:
- Тест: agent exits `1`, runtime status остаётся `FAILED`, `token_usage_json` на node/run заполнен, если stdout содержал usage.
- Тест: parser throws, runtime всё равно падает исходной ошибкой агента, а не ошибкой parser.
- Тест: success path не меняет route/step-summary поведение.

---

### Шаг 6 — API DTO для run/node token usage (medium)
**Цель**: отдать aggregate в `GET /api/runs/{runId}` и списках, а node-level usage в `GET /api/runs/{runId}/nodes`.

**Файлы**:
- `backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RuntimeController.java` — расширить `RunResponse` и `NodeExecutionResponse`.
- `backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RuntimeRestMapper.java` — parse JSON fields в Object.
- `docs/analytics/api/openapi.yaml` — обновить контракт, если OpenAPI поддерживается вручную.
- `backend/src/test/java/ru/hgd/sdlc/runtime/RuntimeControllerTest.java` или baseline snapshot tests — обновить/добавить coverage.

**Детали реализации**:
```java
public record RunResponse(
    ...,
    @JsonProperty("token_usage") Object tokenUsage,
    @JsonProperty("flow_snapshot") Object flowSnapshot
) {}

public record NodeExecutionResponse(
    ...,
    @JsonProperty("token_usage") Object tokenUsage,
    @JsonProperty("resource_version") long resourceVersion
) {}
```

**Зависит от**: шаги 1-5.

**Проверка**:
- `GET /api/runs/{runId}` возвращает `token_usage`.
- Старые runs с `null` usage сериализуются с `token_usage: null` или отсутствием значения по принятому Jackson поведению; frontend не ломается.
- Baseline snapshots обновлены осознанно.

---

### Шаг 7 — Run Console UI для aggregate usage (medium)
**Цель**: показывать usage в run panel без дополнительных запросов.

**Файлы**:
- `frontend/src/pages/RunConsole.jsx` — добавить formatter и summary item.
- `frontend/src/styles.css` — если нужно компактное оформление metric/warning.
- Опционально `frontend/src/components/run/NodeDetailPanel.jsx` — показать node-level usage в node details.

**Детали реализации**:
```jsx
function formatTokenCount(value) {
  if (!Number.isFinite(Number(value))) return '—';
  return new Intl.NumberFormat('en-US').format(Number(value));
}

function renderTokenUsageSummary(tokenUsage) {
  if (!tokenUsage) return <Text type="secondary">—</Text>;
  return (
    <Space size={6} wrap>
      <span className="mono">in {formatTokenCount(tokenUsage.input_tokens)}</span>
      <span className="mono">out {formatTokenCount(tokenUsage.output_tokens)}</span>
      <span className="mono">total {formatTokenCount(tokenUsage.total_tokens)}</span>
      {tokenUsage.missing_node_executions > 0 && <Tag color="warning">partial</Tag>}
    </Space>
  );
}
```

Add to `runSummaryItems` near `Audit Events`:
```jsx
{ key: 'token-usage', label: 'Token Usage', tone: 'metric', value: renderTokenUsageSummary(run.token_usage) }
```

**Зависит от**: шаг 6.

**Проверка**:
- `cd frontend && npm run build`.
- Run panel показывает `—` для старых runs.
- Run panel показывает `partial`, если aggregate содержит missing nodes.

---

### Шаг 8 — Audit events и диагностируемость (low)
**Цель**: сделать failures extraction видимыми, но не шумными.

**Файлы**:
- `backend/src/main/java/ru/hgd/sdlc/application/execution/TokenUsageCaptureService.java`.
- `frontend/src/pages/RunConsole.jsx` / audit views — без обязательных UI изменений, события уже видны в audit.
- `docs/onboarding/developer-onboarding.md` или `docs/analytics/system-analytics/runtime.md` — кратко описать best-effort token usage.

**Детали реализации**:
Audit event types:
- `token_usage_captured`: node usage known, aggregate recomputed.
- `token_usage_unavailable`: parser отработал, но не нашёл usage.
- `token_usage_capture_failed`: exception при чтении/парсинге/сохранении.

Payload:
```json
{
  "node_id": "implement",
  "coding_agent": "codex",
  "source": "stdout:turn.completed.usage",
  "warnings": [],
  "run_aggregate_known": true,
  "missing_node_executions": 0
}
```

**Зависит от**: шаг 4.

**Проверка**:
- Audit содержит событие успеха или unavailable для каждой AI-ноды.
- При parser exception в audit нет полного stdout, только source/warning/error message, чтобы не раздувать payload.

---

### Шаг 9 — Финальная проверка и regression coverage (medium)
**Цель**: подтвердить, что feature не меняет runtime behavior и корректно показывает данные.

**Файлы**:
- `backend/src/test/java/ru/hgd/sdlc/runtime/*` — integration coverage.
- `frontend/src/pages/RunConsole.jsx` — build check.

**Детали реализации**:
Test scenarios:
- Codex stdout with `turn.completed.usage` -> node usage + run aggregate.
- Claude stdout with final usage event -> node usage + run aggregate.
- Qwen stdout without stats -> run continues, usage partial/unknown.
- AI process exit code `1` with usage in stdout -> usage captured before run failure.
- Parser exception -> original runtime failure/success unaffected.
- Retry same node attempt 1 + attempt 2 -> run aggregate sums both attempts unless product decision says only latest attempt; default plan is sum all executed attempts because user asked "сумма по всем нодам" and retries also spend tokens.

**Зависит от**: шаги 1-8.

**Проверка**:
- `cd backend && ./gradlew test`.
- `cd frontend && npm run build`.
- Manual run panel check with mocked/seeded run response.

---

## Риски и способы их снижения

| Риск | Вероятность | Воздействие | Способ снижения |
|------|-------------|-------------|-----------------|
| Agent JSONL format changes | high | medium | Strategy parsers tolerate unknown fields, malformed lines, and return unknown instead of throwing |
| Usage extraction slows node completion | med | low | Read only local stdout file after process exits; no network calls; cap processing if log is huge |
| Parser failure changes run outcome | med | high | `TokenUsageCaptureService` catches all exceptions and never rethrows |
| Double-counting shared/resumed sessions | med | high | Store node attempt usage from per-invocation/final-turn fields; avoid cumulative session totals |
| Aggregate drift after retry/rework | med | medium | Recompute run aggregate from node rows after every capture, not incremental update |
| Gigacode format unknown | high | low | Dedicated Gigacode strategy initially returns unknown with warning; later update in isolation |
| Frontend breaks on old runs | low | medium | Treat missing `token_usage` as `—`; no required fields on client |

## Критические точки

- **Parser contract**: стратегии должны возвращать unknown, а не исключение, для любого непонятного формата.
- **Integration point in `AiNodeExecutionService`**: capture должен быть до throw на non-zero exit и до output validation, иначе потеряем usage на failed нодах.
- **Shared session semantics**: нельзя суммировать cumulative session totals. Для node-level usage использовать только per-turn/per-invocation поля.
- **Transaction boundary**: запись usage должна быть независимой от последующего failure handling, иначе ошибка ноды может откатить уже извлечённый usage.

## Итоговые критерии готовности

- [ ] `cd backend && ./gradlew test` — все backend тесты проходят.
- [ ] `cd frontend && npm run build` — frontend собирается.
- [ ] `node_executions.token_usage_json` заполняется после AI-ноды, если agent stdout содержит usage.
- [ ] `runs.token_usage_json` пересчитывается после каждой AI-ноды и доступен в `GET /api/runs/{runId}`.
- [ ] Non-zero exit AI-ноды не мешает capture usage.
- [ ] Ошибка чтения/парсинга usage не меняет статус run/node и не маскирует исходную ошибку агента.
- [ ] Run Console показывает aggregate token usage и корректно отображает partial/unknown состояние.
- [ ] Для каждого поддерживаемого coding agent есть отдельная strategy и unit-test хотя бы на known или unknown сценарий.
