# План реализации

## Краткое резюме
Фикс состоит из 4 шагов: определить provider для AI node log, вынести парсинг JSONL в стратегии по coding agent, сохранить raw stream как исторический источник и покрыть Codex/Qwen regression tests. Основной риск - сломать offset-based polling: frontend offset сейчас считается в байтах raw `agent.stdout.log`, поэтому display rendering не должен переходить на offset по отрендеренному тексту без отдельной миграции API.

## Архитектурные решения
- **Не менять launch command ради истории**: `DefaultProcessExecutionAdapter` уже редиректит stdout процесса в `agent.stdout.log`. Для Codex это и есть полный raw JSONL event stream, доступный после завершения run.
- **Разделить raw log и display log**: `agent.stdout.log` остается неизменным raw-файлом. Вкладка Logs получает отрендеренный текст через parser strategy, выбранную по coding agent.
- **Выбирать parser по flow snapshot**: `RunEntity.flowSnapshotJson` содержит `coding_agent`. `NodeLogService` должен читать его для AI-нод и выбирать стратегию `qwen`/`claude`/`gigacode`/`codex`, с fallback на текущий generic parser.
- **Не писать derived display log на первом шаге**: кеш `agent.display.log` можно добавить позже, но сейчас он усложнит polling, инвалидирование и частично записанные JSONL-строки. История уже восстанавливается из raw stream.

---

## Шаги реализации

### Шаг 1 — Regression tests для Codex и существующего Qwen формата (low)
**Цель**: закрепить текущую поломку и не сломать уже работающий stream-json формат.

**Файлы**:
- `backend/src/test/java/ru/hgd/sdlc/runtime/application/service/NodeLogServicePortTest.java` — добавить/оставить тест `parsesCodexAiChunkViaWorkspacePort`.
- `backend/src/test/java/ru/hgd/sdlc/runtime/NodeLogEndpointTest.java` — добавить интеграционный тест, где `RunEntity.flowSnapshotJson` содержит `{"coding_agent":"codex"}`.

**Детали реализации**:
```java
String jsonLines = """
        {"type":"thread.started","thread_id":"..."}
        {"type":"item.completed","item":{"type":"agent_message","text":"Что делает проект"}}
        {"type":"item.completed","item":{"type":"command_execution","command":"pwd","aggregated_output":"/tmp/workspace\\n","exit_code":0,"status":"completed"}}
        """;

Assertions.assertEquals("Что делает проект\n$ pwd\n/tmp/workspace\n", result.content());
```

**Зависит от**: нет зависимостей.

**Проверка**:
- `cd backend && ./gradlew test --tests ru.hgd.sdlc.application.execution.service.NodeLogServicePortTest`
- Ожидаемо до реализации: Codex test падает, потому что `item.completed` не извлекается.

---

### Шаг 2 — Вынести parser strategy для AI logs (medium)
**Цель**: убрать agent-specific JSON формат из монолитного `NodeLogService`.

**Файлы**:
- Создать `backend/src/main/java/ru/hgd/sdlc/application/execution/log/AgentLogParser.java`
- Создать `backend/src/main/java/ru/hgd/sdlc/application/execution/log/GenericStreamJsonAgentLogParser.java`
- Создать `backend/src/main/java/ru/hgd/sdlc/application/execution/log/CodexJsonAgentLogParser.java`
- Изменить `backend/src/main/java/ru/hgd/sdlc/application/execution/service/NodeLogService.java`

**Детали реализации**:
```java
public interface AgentLogParser {
    boolean supports(String codingAgent);
    String parseChunk(String rawChunk);
}
```

```java
public final class CodexJsonAgentLogParser implements AgentLogParser {
    public boolean supports(String codingAgent) {
        return "codex".equals(TextUtil.normalize(codingAgent));
    }

    public String parseChunk(String rawChunk) {
        // JSONL:
        // item.completed + item.type=agent_message -> item.text + "\n"
        // item.completed + item.type=command_execution -> "$ " + command + "\n" + aggregated_output
        // error -> message/error text
    }
}
```

**Зависит от**: шаг 1.

**Проверка**:
- `cd backend && ./gradlew test --tests ru.hgd.sdlc.application.execution.service.NodeLogServicePortTest`
- Codex unit test проходит, существующий generic/Qwen test проходит.

---

### Шаг 3 — Provider-aware выбор стратегии в NodeLogService (medium)
**Цель**: выбирать parser не по форме JSON угадыванием, а по `coding_agent` run/flow.

**Файлы**:
- `backend/src/main/java/ru/hgd/sdlc/application/execution/service/NodeLogService.java` — прочитать `run.getFlowSnapshotJson()` и получить `coding_agent`.
- `backend/src/main/java/ru/hgd/sdlc/bootstrap/PluginAdaptersConfig.java` или Spring `@Component` классы — зарегистрировать стратегии, если используется DI list.

**Детали реализации**:
```java
private String resolveCodingAgent(RunEntity run) {
    try {
        JsonNode root = objectMapper.readTree(run.getFlowSnapshotJson());
        return root.path("coding_agent").asText("qwen");
    } catch (JsonProcessingException ex) {
        return "qwen";
    }
}

private AgentLogParser resolveParser(String codingAgent) {
    return parsers.stream()
            .filter(parser -> parser.supports(codingAgent))
            .findFirst()
            .orElse(genericParser);
}
```

**Зависит от**: шаг 2.

**Проверка**:
- `cd backend && ./gradlew test --tests ru.hgd.sdlc.runtime.NodeLogEndpointTest`
- В integration test Codex log endpoint возвращает display text, offset остается raw byte offset.

---

### Шаг 4 — End-to-end проверка run-console Logs (low)
**Цель**: убедиться, что UI не требует изменений и исторический просмотр работает после завершения run.

**Файлы**:
- `frontend/src/pages/RunConsole.jsx` — скорее всего без изменений.
- При необходимости только добавить `source`/`format` позже, но не в этом фиксе.

**Детали реализации**:
```text
Manual check:
1. Запустить AI node с coding_agent=codex.
2. Открыть /run-console?runId=<runId>.
3. Выбрать AI node -> Logs.
4. Убедиться, что видны agent_message и command_execution output.
5. Дождаться завершения run, обновить страницу, снова открыть Logs.
6. Убедиться, что история восстановилась из agent.stdout.log.
```

**Зависит от**: шаг 3.

**Проверка**:
- `cd backend && ./gradlew test --tests ru.hgd.sdlc.application.execution.service.NodeLogServicePortTest --tests ru.hgd.sdlc.runtime.NodeLogEndpointTest`
- `cd backend && ./gradlew test`

---

## Риски и способы их снижения

| Риск | Вероятность | Воздействие | Способ снижения |
|------|-------------|-------------|-----------------|
| Offset polling сломается из-за parsed log | med | high | Offset всегда считать по raw bytes из `agent.stdout.log`, как сейчас. |
| Codex события окажутся богаче примера | med | med | Parser должен пропускать неизвестные события и иметь fallback на error/message поля. |
| Старые runs без `coding_agent` в snapshot | low | med | Fallback на generic parser и default `qwen`. |
| Большие logs дорого перепарсить при истории | med | low | Текущий API читает chunk 256 KiB; display cache вынести в отдельный будущий шаг только при реальной проблеме производительности. |

## Критические точки

- Не заменять `agent.stdout.log` на отрендеренный текст: это потеряет raw события, которые нужны для отладки разных агентов.
- Не делать shell-level `tee` как основной механизм: процесс adapter уже пишет stdout в файл, а дополнительная shell-обвязка усложнит quoting prompt/session resume.
- Не менять frontend polling contract без необходимости: `offset` сейчас raw byte offset.

## Итоговые критерии готовности

- [ ] Codex JSONL из примера пользователя отображается во вкладке Logs как человекочитаемый текст.
- [ ] Qwen/Claude-like `stream_event` продолжает отображаться как раньше.
- [ ] `agent.stdout.log` остается raw историческим event log и читается после завершения run.
- [ ] Offset-based polling корректно работает на незавершенной последней строке.
- [ ] `cd backend && ./gradlew test` проходит.
