# Зацикливание AI-нод: writer/critic loop

## Задача

Поддержать сетап, где одна AI-нода пишет код, вторая — ревьюит. Если критик находит критичные замечания — flow возвращается к writer-у на доработку. Цикл продолжается до чистого ревью либо лимита итераций.

---

## Рассмотренные варианты

### A — `on_rework` на AI-ноде

Минимальные изменения: разрешить поле `on_rework.next_node` на AI-критике. Runtime читает `verdict` из `step-summary.json` и при `rework` — стейджит `pending_rework_instruction` + меняет `current_node_id`.

**Плюсы:** минимум кода, переиспользует весь rework-плюминг (session policy, checkpoint, taskIsRework в промпте).
**Минусы:** политика маршрутизации зашита в промпт критика, не тестируется без LLM, не переиспользуется для test-as-gate / metric-gate.

### B — новый kind `ai_review`

Явный gate-подобный тип с `on_approve`, `on_rework`, `max_iterations`, обязательным `response_schema`. Отдельный executor, отдельная JSON-схема, UI-компонент.

**Плюсы:** явная семантика, declarative `review_rules`, первый consumer `response_schema`.
**Минусы:** ~2–3× больше кода, дублирует executor; покрывает только AI-автогейты.

### C — условные переходы в YAML

`transitions: [{when: JSONPath, target}]` — generic data-driven ветвление. Максимально гибко, но превращается в недо-DSL. Избыточно для одного юзкейса.

### D — router-нода ★ выбрано

Критик — обычная AI-нода с `produced_artifacts: review.json`. Следующая за ним `router`-нода читает этот файл и по набору `when`-правил (JMESPath) выбирает следующий переход.

**Почему D:**
- Разделение ответственностей: критик анализирует, router маршрутизирует.
- Политика итераций — в YAML, не в промпте. Детерминистична и unit-тестируема без LLM.
- Generic: те же роутеры работают для test-as-gate, metric-gate, multi-branch classification.

---

## Архитектура router-ноды

### YAML-пример

```yaml
nodes:
  - id: ai-write-code
    type: ai
    checkpoint_before_run: true
    instruction: "Реализуй фичу. Если есть замечания — исправь их."
    produced_artifacts:
      - scope: project
        path: src/main/java/App.java
        required: true
    on_success: ai-review-code
    on_failure: terminal-fail

  - id: ai-review-code
    type: ai
    execution_context:
      - type: artifact_ref
        node_id: ai-write-code
        path: src/main/java/App.java
        scope: project
        transfer_mode: by_ref
    instruction: |
      Ты критик-ревьюер. Прочитай код.
      В файл review.json запиши:
        verdict: "approve" | "rework"
        issues: [{severity: "critical"|"minor", file, line, message}]
        rework_instruction: "конкретика для writer-а" (если verdict=rework)
      Критично: баги, нарушение контрактов, утечки, security.
      Стиль/именование: minor.
    skill_refs:
      - code-review-critic@1.0
    produced_artifacts:
      - scope: run
        path: review.json
        required: true
    on_success: route-review
    on_failure: terminal-fail

  - id: route-review
    type: router                              # ← новый kind
    execution_context:
      - type: artifact_ref
        node_id: ai-review-code
        path: review.json
        scope: run
        transfer_mode: by_value              # читаем содержимое файла
    routes:
      - name: approve
        when: "artifact.verdict == 'approve'"
        target: terminal-done
      - name: exhausted
        when: "run.iterations.\"ai-write-code\" >= 5"
        target: human-escalation
      - name: rework
        when: "artifact.verdict == 'rework'"
        target: ai-write-code
        rework_instruction: "artifact.rework_instruction"
        session_policy: resume_previous
    default_route:
      target: terminal-fail
      reason: unexpected_verdict

  - id: human-escalation
    type: human_approval
    instruction: "AI-критик не сошёлся за 5 итераций. Посмотри сам."
    on_approve: terminal-done
    on_rework:
      next_node: ai-write-code

  - id: terminal-done
    type: terminal
  - id: terminal-fail
    type: terminal
```

### Execution context — структура JSON для JMESPath

Router собирает единый JSON и прогоняет `when`-выражения против него:

```json
{
  "artifact": {
    "verdict": "rework",
    "issues": [
      { "severity": "critical", "file": "App.java", "line": 42, "message": "NPE" }
    ],
    "rework_instruction": "Добавь null-check на строке 42"
  },
  "run": {
    "iterations": { "ai-write-code": 1, "ai-review-code": 1, "route-review": 1 },
    "attempts":   { "ai-write-code": 1, "ai-review-code": 1, "route-review": 1 },
    "elapsed_seconds": 47,
    "current_node_id": "route-review"
  },
  "flow": {
    "id": "writer-critic-loop",
    "version": "1.0",
    "start_node_id": "ai-write-code"
  }
}
```

- `artifact` — JSON-контент файла из `execution_context[0]` (`by_value`). Если файл не является JSON — кладётся `{"text": "...", "_parseError": "..."}`.
- `run.iterations.<nodeId>` — количество **успешных** выполнений ноды в текущем run.
- `run.attempts.<nodeId>` — общее количество попыток (включая неудачные).

### Семантика выполнения

1. Evaluation order: routes проверяются **по порядку**, побеждает первый `when == truthy`.
2. При совпадении с route, у которого есть `rework_instruction`:
   - вычисляется JMESPath-выражение → строка;
   - записывается в `run.pending_rework_instruction`;
   - `AgentPromptBuilder` автоматически включит `taskIsRework`-режим для target-ноды (замечания критика станут основной задачей, исходная `instruction` — контекстом).
3. Если `session_policy: resume_previous` — writer продолжит тот же Claude-session (помнит свои предыдущие правки).
4. Если ни одно `when` не сработало и `default_route` отсутствует → run падает с `ROUTER_NO_MATCH`.
5. Требуется `name` у каждого route (обязательно в валидаторе) — для читаемости audit trail.

### Полная трассировка цикла

```
Итерация 1:
  ai-write-code  attempt=1 → написал код           → on_success: ai-review-code
  ai-review-code attempt=1 → verdict=rework         → on_success: route-review
  route-review   attempt=1 → "rework" совпал        → pending_rework_instruction staged
                             → applyTransition: ai-write-code

Итерация 2:
  ai-write-code  attempt=2 → taskIsRework промпт ("исправь NPE") → on_success: ai-review-code
  ai-review-code attempt=2 → verdict=approve        → on_success: route-review
  route-review   attempt=2 → "approve" совпал       → applyTransition: terminal-done

Run завершён. ai-write-code: 2 успешных выполнения, ai-review-code: 2, route-review: 2.
```

При превышении лимита (`run.iterations.writer >= 5`):
```
  route-review   attempt=5 → "exhausted" совпал     → applyTransition: human-escalation
  + audit event: router_matched {name: "exhausted"}
```

---

## Примеры `when`-выражений (JMESPath)

```yaml
# Approve если нет critical issues
when: "length(artifact.issues[?severity == 'critical']) == `0`"

# Rework если score ниже 7 и ещё есть итерации
when: "artifact.overall_score < `7` && run.iterations.writer < `3`"

# Soft-approve начиная с 3-й итерации (лимит терпения)
when: "run.iterations.writer >= `3`"
target: terminal-done   # принудительно пропускаем

# По типу severity: major-замечания допустимы, critical — нет
when: "length(artifact.issues[?severity == 'critical']) > `0`"
target: ai-write-code

# По времени (slow run → escalate)
when: "run.elapsed_seconds > `3600`"
target: human-escalation
```

**Важно:** в JMESPath числа записываются в backticks: `` `5` ``, строки — в одинарных кавычках: `'rework'`. Ключи с дефисами экранируются: `run.iterations.\"ai-write-code\"`.

---

## Будущие юзкейсы router-а

### Test-as-gate

```yaml
- id: run-tests
  type: command
  command_spec: {run: "./gradlew test --info 2>&1 | tail -50 > test-summary.json || true"}
  on_success: route-tests
  on_failure: route-tests

- id: route-tests
  type: router
  execution_context:
    - type: artifact_ref
      node_id: run-tests
      path: test-summary.json
      scope: run
      transfer_mode: by_value
  routes:
    - name: tests-pass
      when: "artifact.failed == `0`"
      target: terminal-done
    - name: retry
      when: "artifact.failed > `0` && run.iterations.\"ai-write-code\" < `3`"
      target: ai-write-code
      rework_instruction: "artifact.failing_tests"
    - name: escalate
      when: "artifact.failed > `0`"
      target: human-escalation
  default_route: {target: terminal-fail}
```

### Multi-branch по типу задачи

```yaml
- id: classify
  type: ai
  produced_artifacts: [{scope: run, path: classification.json, required: true}]
  on_success: route-by-kind

- id: route-by-kind
  type: router
  execution_context:
    - type: artifact_ref
      node_id: classify
      path: classification.json
      scope: run
      transfer_mode: by_value
  routes:
    - name: bug
      when: "artifact.kind == 'bug'"
      target: bugfix-flow-node
    - name: feature
      when: "artifact.kind == 'feature'"
      target: feature-flow-node
  default_route: {target: terminal-fail, reason: unknown_kind}
```

### Metric gate (coverage / performance)

```yaml
routes:
  - name: coverage-ok
    when: "artifact.line_coverage >= `0.80` && artifact.branch_coverage >= `0.70`"
    target: terminal-done
  - name: needs-tests
    when: "artifact.line_coverage < `0.80`"
    target: ai-add-tests
    rework_instruction: "artifact.uncovered_files"
default_route: {target: terminal-fail}
```

---

## Ограничения v1

- Один входной артефакт на router-ноду (первый `execution_context` entry). Multi-artifact в backlog.
- Workspace rollback при `session_policy: new_session` не выполняется — только сессия пересоздаётся. Если нужен `git reset`, добавьте `command`-ноду перед writer-ом.
- JMESPath выражения не имеют доступа к содержимому файлов за пределами явно объявленного артефакта.
- Размер артефакта ограничен 256 KB при чтении в контекст.

---

## Реализация (Phase Plan)

### Phase 1 — Backend foundation

**Новые файлы:**
- `backend/src/main/resources/schemas/node-router.schema.json`
- `backend/src/main/java/ru/hgd/sdlc/runtime/application/service/RouterNodeExecutor.java`
- `backend/src/main/java/ru/hgd/sdlc/runtime/application/service/RouterExpressionEvaluator.java` — JMESPath wrapper с Caffeine-кэшем
- `backend/src/main/java/ru/hgd/sdlc/runtime/application/service/RouterContextBuilder.java` — сборка `{artifact, run, flow}` JSON

**Изменения:**
- `backend/build.gradle.kts` — `implementation("io.burt:jmespath-jackson:0.6.0")`
- `NodeModel.java` — поля `routes: List<RouteDefinition>`, `defaultRoute: DefaultRoute`
- `FlowYamlParser.java` — ветка `router → node-router.schema.json`
- `FlowValidator.java` — `validateRouter()`, расширение `ALLOWED_KINDS`, `collectTargets`
- `RunStepService.java` — метод `executeRouterNode()`

**Unit-тесты:** `FlowValidatorRouterTest`, `RouterExpressionEvaluatorTest`, `RouterContextBuilderTest`, `RouterNodeExecutorTest`, `FlowYamlParserRouterTest`

### Phase 2 — Integration

**Новые файлы:**
- `backend/src/test/resources/flows/writer-critic-router-loop.yaml` — test flow
- `backend/src/test/java/ru/hgd/sdlc/runtime/WriterCriticRouterLoopTest.java` — approve после 2 итераций
- `backend/src/test/java/ru/hgd/sdlc/runtime/WriterCriticRouterCapTest.java` — exhausted после 3

**Опциональный рефакторинг:** `WorkspaceCheckpointService` — извлечь rollback-логику из `GateDecisionService` для будущего переиспользования из router.

### Phase 3 — Frontend

- `RouterNode.jsx` — компонент в FlowEditor с N+1 портами
- `RouterPropertyPanel.jsx` — editable-таблица routes
- `NodePalette.jsx` — добавить тип Router

### Phase 4 — Docs

- `docs/aidlc/flows/ai-loop-demo/1.0/FLOW.yaml` — рабочий пример
- `docs/create-flow-instruction.md` — ссылка в секцию "Conditional flows"

**Эстимейт:** 8–12 дней (Phase 1+2 = ~7 дней, Phase 3 = ~3 дня, Phase 4 = ~1 день).

---

## Файлы для переиспользования (без изменений)

| Метод | Используется router-ом для |
|---|---|
| `RuntimeStepTxService.replacePendingReworkInstruction` | staging rework instruction |
| `RuntimeStepTxService.stagePendingReworkSessionPolicy` | session policy для target-ноды |
| `RuntimeStepTxService.applyTransition` | смена `current_node_id` |
| `AgentPromptBuilder.taskIsRework` | автоматически включается через `pending_rework_instruction` |
| `NodeExecutionRepository.countByRunIdAndNodeIdAndStatus` | `run.iterations` в context |
| `RunStepService.resolveArtifactRefPath` | резолв пути к review.json |

Миграций Liquibase не требуется — `pending_rework_instruction` и `pending_rework_session_policy` в `runs` уже существуют.
