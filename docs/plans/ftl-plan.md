# План реализации

## Краткое резюме
Реализуем безопасную шаблонизацию существующего поля `instruction` для AI-нод с поддержкой условных конструкций и подстановок из `step_summary.json` ранее успешно выполненных нод текущего run. Внедрение разбито на 6 шагов: контракт, renderer, контекст, интеграция в prompt, валидация и тесты. Основной риск — регрессия текущего AI rework-потока и ошибки рендера при отсутствующих данных.

## Архитектурные решения
- **Шаблонизатор**: использовать FreeMarker как стандартный Java-движок в ограниченном режиме (только data-model, без доступа к Java API).
- **Источник шаблона**: отдельное поле не вводим; шаблон пишется прямо в `instruction`.
- **Контекст данных**: в шаблон передаётся `step.<nodeId>.<jsonPath>`, где `nodeId` — нода из текущего flow, а данные берутся из последней `SUCCEEDED` попытки.
- **Политика ошибок**: по умолчанию strict (`TEMPLATE_VAR_UNRESOLVED`), fallback выполняется явно через FTL (`??`, `!default`).
- **Совместимость**: если в `instruction` нет FTL-конструкций, поведение идентично текущему.

---

## Шаги реализации

### Шаг 1 — Зафиксировать контракт данных для шаблонов (сложность: medium)
**Цель**: определить, какие данные доступны из `step_summary`, не меняя формат AI-ноды.

**Файлы**:
- `backend/src/main/resources/schemas/node-ai.schema.json` — оставить `instruction` как единственное поле инструкции, без новых template-полей.
- `backend/src/main/java/ru/hgd/sdlc/application/catalog/workflow/result/NodeModel.java` — без новых полей для шаблона; использовать существующий `instruction`.
- `docs/plans/dynamic-transitions.md` — зафиксировать синтаксис FTL в `instruction` и правила доступа к `step.*`.

**Детали реализации**:
```yaml
instruction: |
  <#if step.ai_review.verdict == "rework">
  Fix: ${step.ai_review.rework_instruction!"(empty)"}
  <#else>
  Proceed.
  </#if>
```

**Зависит от**: нет зависимостей

**Проверка**:
- Ручная проверка схем: существующие flow YAML валидируются без изменений.

---

### Шаг 2 — Добавить FreeMarker и безопасный renderer (сложность: high)
**Цель**: рендерить `instruction` как шаблон в безопасном режиме.

**Файлы**:
- `backend/build.gradle.kts` — добавить зависимость `org.freemarker:freemarker`.
- `backend/src/main/java/ru/hgd/sdlc/application/execution/service/InstructionTemplateRenderer.java` — новый сервис рендера.

**Детали реализации**:
```java
String renderInstruction(String instruction, Map<String, Object> model) {
    // Configuration:
    // - TemplateExceptionHandler.RETHROW_HANDLER
    // - api_builtin_enabled=false
    // - strict syntax, no class resolver access
}
```

**Зависит от**: шаг 1

**Проверка**:
- `cd backend && ./gradlew compileJava`
- Юнит-тест: `if/elseif/else`, `??`, `!default`, missing var в strict-режиме.

---

### Шаг 3 — Сформировать контекст `step.*` из step_summary (сложность: high)
**Цель**: обеспечить доступ к данным прошлых AI-нод в шаблоне.

**Файлы**:
- `backend/src/main/java/ru/hgd/sdlc/application/execution/service/StepSummaryContextResolver.java` — новый сервис контекста.
- `backend/src/main/java/ru/hgd/sdlc/application/execution/port/out/ExecutionNodeExecutionRepository.java` — использовать `findFirstByRunIdAndNodeIdAndStatusOrderByAttemptNoDesc`.
- `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunStepService.java` — вызов resolver перед построением prompt.

**Детали реализации**:
```java
Map<String, Object> model = Map.of(
  "step", Map<String, Object> // nodeId -> parsed step_summary_json map
);
```

**Зависит от**: шаг 2

**Проверка**:
- Тест: выбирается именно последняя `SUCCEEDED` попытка.
- Тест: отсутствующая нода/поле в strict-режиме -> `TEMPLATE_VAR_UNRESOLVED`.

---

### Шаг 4 — Интегрировать рендер в AI runtime (сложность: high)
**Цель**: использовать отрендеренный `instruction` при построении prompt, не ломая текущую бизнес-логику.

**Файлы**:
- `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunStepService.java` — рендер `instruction` перед `strategy.materializeWorkspace(...)`.
- `backend/src/main/java/ru/hgd/sdlc/application/execution/AgentPromptBuilder.java` — использовать уже отрендеренный текст инструкции (без изменений контрактов prompt).

**Детали реализации**:
```java
String renderedInstruction = instructionTemplateRenderer.renderInstruction(node.getInstruction(), model);
NodeModel effectiveNode = copyWithInstruction(node, renderedInstruction);
```

**Зависит от**: шаг 3

**Проверка**:
- При отсутствии FTL-токенов prompt идентичен текущему.
- При наличии FTL-токенов в prompt попадает отрендеренный текст.

---

### Шаг 5 — Добавить guardrails и понятные ошибки (сложность: medium)
**Цель**: сделать диагностику шаблонных ошибок предсказуемой и пригодной для пользователя.

**Файлы**:
- `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunStepService.java` — маппинг ошибок рендера в `NodeFailureException`.
- `frontend/src/utils/errorMessages.js` — человекочитаемые сообщения для `TEMPLATE_VAR_UNRESOLVED`, `TEMPLATE_SYNTAX_ERROR`.
- `docs/aidlc/flows/README.md` — рекомендации по `??` и `!default`.

**Детали реализации**:
```java
throw new NodeFailureException(
  "TEMPLATE_VAR_UNRESOLVED",
  "Instruction template variable is unresolved: step.ai_review.verdict",
  true
);
```

**Зависит от**: шаг 4

**Проверка**:
- Ошибки шаблона отражаются в audit и в UI без stacktrace-шума.

---

### Шаг 6 — Покрыть тестами и сделать smoke-check (сложность: medium)
**Цель**: зафиксировать поведение шаблонизации и исключить регрессии.

**Файлы**:
- `backend/src/test/java/ru/hgd/sdlc/runtime/application/service/InstructionTemplateRendererTest.java` — unit-тесты FTL.
- `backend/src/test/java/ru/hgd/sdlc/runtime/application/RunStepServiceTest.java` — интеграция рендера в AI execution.
- `backend/src/test/java/ru/hgd/sdlc/catalog/FlowYamlParserTest.java` — проверить, что новые поля не требуются.

**Детали реализации**:
```java
// Cases:
// - plain instruction (no template) -> unchanged
// - if/else by step.ai_review.verdict
// - missing variable strict failure
// - default fallback via ! operator
```

**Зависит от**: шаги 2-5

**Проверка**:
- `cd backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.application.service.InstructionTemplateRendererTest"`
- `cd backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.application.RunStepServiceTest"`
- `cd backend && ./gradlew test`

---

## Риски и способы их снижения

| Риск | Вероятность | Воздействие | Способ снижения |
|------|-------------|-------------|-----------------|
| FreeMarker-конфиг даст доступ к Java API | med | high | Жёстко ограничить конфиг, отключить API builtins, добавить security-тесты |
| Регрессия текущего AI rework flow | med | high | Не менять routing-логику, покрыть regression-тестами |
| Missing поля в `step_summary` будут часто валить шаг | high | med | Документировать `??`/`!default`, добавить понятные сообщения |
| Доп. запросы в БД при рендере | med | med | Кешировать summaries в рамках одного execution |

## Критические точки

- Шаг 2: безопасная конфигурация FreeMarker.
- Шаг 3: корректный выбор последней `SUCCEEDED` попытки.
- Шаг 4: интеграция рендера без изменения текущей runtime-логики переходов.

## Итоговые критерии готовности

- [ ] `cd backend && ./gradlew compileJava` проходит без ошибок
- [ ] `cd backend && ./gradlew test` — все тесты проходят
- [ ] `instruction` поддерживает `if/elseif/else` и подстановки из `step.<nodeId>.*`
- [ ] plain `instruction` (без FTL) работает как раньше
- [ ] missing variable в strict режиме даёт `TEMPLATE_VAR_UNRESOLVED`
- [ ] синтаксические ошибки шаблона дают `TEMPLATE_SYNTAX_ERROR`
