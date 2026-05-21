# План реализации

## Краткое резюме
Меняем модель управления правилами агента на явную `rules_policy` с двумя режимами: `flow_only` и `project_only`, и полностью удаляем легаси `auto_init_when_no_rule`. Поведение материализации инструкций станет детерминированным: в `flow_only` используем только flow rules (при их отсутствии ничего не создаем), в `project_only` используем только проектные файлы (при их отсутствии ничего не создаем). Основной риск — сломать текущую quarantine-логику и случайно потерять/скрыть пользовательские `AGENT.md`/`<AGENT>.md` в рантайм-воркспейсе.

## Архитектурные решения
- **Решение 1**: вводим отдельную настройку `rules_policy`, а не переиспользуем `auto_init_when_no_rule`.
  Почему: требуется новая семантика (две строгие политики без implicit init), старый флаг ее не покрывает.
- **Решение 2**: дефолт для `rules_policy` — `flow_only`.
  Почему: это безопасный режим для исполнения flow без интерференции проектных правил.
- **Решение 3**: удалить `auto_init_when_no_rule` из backend API/UI/runtime полностью (без deprecated-перехода).
  Почему: легаси-флаг создает неоднозначность; цель — один явный механизм (`rules_policy`) без скрытого поведения.
- **Решение 4**: quarantine проектных `AGENT.md`/`<AGENT>.md` выполняем только для `flow_only`; для `project_only` не quarantin'им эти файлы.
  Почему: в `project_only` проектные файлы должны быть доступны агенту «как есть».
- **Решение 5**: явно аудитируем источник правил `rules_source=flow|project|none`.
  Почему: диагностика поведения должна быть прозрачной при разборе run.

---

## Шаги реализации

### Шаг 1 — Ввести `rules_policy` в runtime settings (сложность: medium)
**Цель**: добавить новый ключ настройки и нормализацию enum, чтобы все слои могли читать политику одинаково.

**Файлы**:
- `backend/src/main/java/ru/hgd/sdlc/application/settings/SettingsService.java` — добавить константу ключа `runtime.rules_policy.` и поле `rulesPolicy` в `RuntimeSettings`/`AgentCommandResult`.
- `backend/src/main/java/ru/hgd/sdlc/application/settings/AgentTemplateLoader.java` — добавить helper `agentRulesPolicyKey(codingAgent)`.
- `backend/src/main/java/ru/hgd/sdlc/application/settings/SettingsNormalizer.java` — добавить `normalizeRulesPolicy(...)` с допустимыми значениями `flow_only|project_only`.
- `backend/src/main/java/ru/hgd/sdlc/application/settings/SystemSettingStore.java` — добавить `getRuntimeAgentRulesPolicy(...)` и `updateRuntimeAgentRulesPolicy(...)`, дефолт `flow_only`; удалить `isRuntimeAgentAutoInitWhenNoRule(...)`, `updateRuntimeAgentAutoInitWhenNoRule(...)` и связанные методы.
- `backend/src/main/java/ru/hgd/sdlc/application/settings/RuntimeSettingsAssembler.java` — включить `rules_policy` в чтение/выдачу и update-поток; удалить обработку `auto_init_when_no_rule`.
- `backend/src/main/java/ru/hgd/sdlc/application/settings/command/UpdateRuntimeSettingsCommand.java` — добавить поле `String rulesPolicy` и удалить `Boolean autoInitWhenNoRule`.

**Детали реализации**:
```java
// SettingsNormalizer
public String normalizeRulesPolicy(String raw) {
    String value = raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
    if (value.isBlank()) return "flow_only";
    if (!value.equals("flow_only") && !value.equals("project_only")) {
        throw new ValidationException("rules_policy must be flow_only or project_only");
    }
    return value;
}
```

**Зависит от**: нет зависимостей

**Проверка**:
- `cd backend && ./gradlew compileJava` — компилируется без ошибок.
- Unit: чтение settings без ключа возвращает `flow_only`.

---

### Шаг 2 — Обновить REST-контракт settings и mapper (сложность: medium)
**Цель**: чтобы UI и API-клиенты могли читать/сохранять `rules_policy`.

**Файлы**:
- `backend/src/main/java/ru/hgd/sdlc/adapters/rest/settings/SettingsController.java` — добавить `rules_policy` в `RuntimeSettingsRequest`, `RuntimeSettingsResponse`, `AgentCommandResponse`; удалить поле `auto_init_when_no_rule` из всех runtime DTO.
- `backend/src/main/java/ru/hgd/sdlc/adapters/rest/settings/SettingsRestMapper.java` — прокинуть `rules_policy` в `UpdateRuntimeSettingsCommand` и респонсы; удалить маппинг `auto_init_when_no_rule`.
- `backend/src/main/java/ru/hgd/sdlc/application/settings/RuntimeSettingsAssembler.java` — учитывать `rules_policy` при `updateRuntimeSettings(...)`.

**Детали реализации**:
```java
// RuntimeSettingsRequest
@JsonProperty("rules_policy") String rulesPolicy

// mapper
request.rulesPolicy(), // -> UpdateRuntimeSettingsCommand
settings.rulesPolicy() // -> RuntimeSettingsResponse
```

**Зависит от**: шаг 1

**Проверка**:
- `cd backend && ./gradlew compileJava`
- Ручная проверка: `GET /api/settings/runtime` возвращает `rules_policy`.
- Ручная проверка: `PUT /api/settings/runtime` сохраняет `rules_policy`.

---

### Шаг 3 — Переключить материализацию правил в `CodingAgentPort` на `rules_policy` (сложность: high)
**Цель**: реализовать целевую семантику двух режимов без auto-init ветки.

**Файлы**:
- `backend/src/main/java/ru/hgd/sdlc/application/execution/port/out/CodingAgentPort.java` — заменить ветвление `autoInitWhenNoRule` на ветвление по `rules_policy`.
- `backend/src/main/java/ru/hgd/sdlc/application/settings/SettingsService.java` — добавить accessor `getRuntimeAgentRulesPolicy(...)` (если нужен напрямую из runtime слоя).

**Детали реализации**:
```java
String rulesPolicy = settingsService.getRuntimeAgentRulesPolicy(codingAgent());
List<RuleVersion> rules = resolveFlowRules(flowModel);

boolean hasFlowRules = !rules.isEmpty();
if ("flow_only".equals(rulesPolicy)) {
    if (hasFlowRules) {
        writeFileOrThrow(rulesPath, renderRules(flowModel, rules).getBytes(UTF_8));
        rulesSource = "flow";
    } else {
        // ничего не создаем
        rulesSource = "none";
    }
} else if ("project_only".equals(rulesPolicy)) {
    // runtime не пишет rulesPath
    rulesSource = "project";
}

List<String> command = List.of("bash", "-lc", launchCommand); // без init-ветки
```

**Зависит от**: шаги 1-2

**Проверка**:
- `cd backend && ./gradlew compileJava`
- Unit: `flow_only + empty rule_refs` не пишет `<AGENT>.md`.
- Unit: `flow_only + non-empty rule_refs` пишет `<AGENT>.md`.
- Unit: `project_only` не пишет runtime rules-файл.

---

### Шаг 4 — Скорректировать quarantine-логику под `project_only` (сложность: high)
**Цель**: исключить удаление проектных rule-файлов в режиме `project_only`.

**Файлы**:
- `backend/src/main/java/ru/hgd/sdlc/application/execution/support/RunWorkspaceBootstrap.java` — передавать в quarantine выбранную policy.
- `backend/src/main/java/ru/hgd/sdlc/application/execution/support/AgentWorkspaceQuarantineService.java` — добавить условную quarantine-стратегию для файлов `AGENT.md`/`<AGENT>.md`.

**Детали реализации**:
```java
// RunWorkspaceBootstrap
String policy = settingsService.getRuntimeAgentRulesPolicy(resolvedAgent);
agentWorkspaceQuarantineService.quarantineCurrentAgentWorkspace(run, projectRoot, policy);

// AgentWorkspaceQuarantineService
if ("project_only".equals(policy)) {
    // quarantin'им только runtime-owned dirs (.qwen/.claude/.gigacode),
    // но не AGENT.md и не <AGENT>.md
}
```

**Зависит от**: шаг 3

**Проверка**:
- Unit: при `project_only` существующие `AGENT.md` и `<AGENT>.md` остаются в `projectRoot`.
- Unit: при `flow_only` текущая изоляция md-файлов сохраняется.

---

### Шаг 5 — Обновить аудит материализации правил (сложность: low)
**Цель**: сделать источник правил явным и не использовать старый `materialization_mode=agent_init`.

**Файлы**:
- `backend/src/main/java/ru/hgd/sdlc/application/execution/port/out/CodingAgentPort.java` — payload `rules_materialized`.

**Детали реализации**:
```java
Map.of(
  "path", rulesPath.toString(),
  "rule_refs", flowModel.getRuleRefs(),
  "rules_policy", rulesPolicy,
  "rules_source", rulesSource // flow|project|none
)
```

**Зависит от**: шаг 3

**Проверка**:
- Интеграционно: в audit event `rules_materialized` присутствуют `rules_policy` и `rules_source`.

---

### Шаг 6 — Обновить UI настроек (сложность: medium)
**Цель**: заменить `auto_init_when_no_rule` на выбор `rules_policy` и убрать легаси-поля из формы.

**Файлы**:
- `frontend/src/pages/Settings.jsx` — загрузка/сохранение `rules_policy`, UI control (`Select`), тексты подсказок; удалить чтение/запись `auto_init_when_no_rule`.

**Детали реализации**:
```jsx
<Form.Item name="rules_policy" noStyle>
  <Select options={[
    { value: 'flow_only', label: 'flow_only' },
    { value: 'project_only', label: 'project_only' },
  ]} />
</Form.Item>
```

**Зависит от**: шаг 2

**Проверка**:
- `cd frontend && npm run build` — успешная сборка.
- Ручная проверка: Runtime Settings сохраняет/перезагружает `rules_policy`.

---

### Шаг 7 — Актуализировать тесты и совместимость (сложность: medium)
**Цель**: закрепить новое поведение и убрать легаси-контракты.

**Файлы**:
- `backend/src/test/java/ru/hgd/sdlc/application/settings/SettingsServiceTest.java` — заменить тесты `auto_init_when_no_rule` на `rules_policy`, добавить default-case `flow_only`; удалить assertions по `auto_init_when_no_rule`.
- `backend/src/test/java/ru/hgd/sdlc/runtime/application/AgentWorkspaceQuarantineServiceTest.java` — добавить сценарии `project_only` vs `flow_only`.
- `backend/src/test/java/...` (новый тест для `CodingAgentPort`) — проверить ветвления materialization.
- `docs/...` (runtime/settings docs) — удалить упоминания `auto_init_when_no_rule`, описать только `rules_policy`.
- `frontend/src/pages/Settings.jsx` snapshot/behavior tests (если есть) — удалить ожидание поля `auto_init_when_no_rule`.

**Детали реализации**:
```java
// SettingsServiceTest
Assertions.assertEquals("flow_only", service.getRuntimeSettings().rulesPolicy());

// quarantine test
service.quarantineCurrentAgentWorkspace(runForAgent("qwen"), projectRoot, "project_only");
Assertions.assertTrue(Files.exists(projectRoot.resolve("QWEN.md")));
```

**Зависит от**: шаги 3-6

**Проверка**:
- `cd backend && ./gradlew test`
- `cd frontend && npm run build`
- Smoke: run с `flow_only` и пустым `rule_refs` стартует без генерации `<AGENT>.md`.

---

## Риски и способы их снижения

| Риск | Вероятность | Воздействие | Способ снижения |
|------|-------------|-------------|-----------------|
| Неконсистентная semantics между backend и UI (UI шлет старое поле) | med | high | Сделать backend+frontend изменения в одном релизе; добавить контракт-тесты на отсутствие `auto_init_when_no_rule` |
| Ошибка в quarantine и потеря пользовательских файлов в run-workspace | low | high | Расширить `AgentWorkspaceQuarantineServiceTest` кейсами `project_only`; не менять restore-механику без тестов |
| Скрытая зависимость runtime на `auto_init_when_no_rule` останется в коде | med | med | Поиск по репозиторию + ревью всех вызовов, unit-тесты на отсутствие init-ветки в materialization |
| Регрессия существующих интеграций `/api/settings/runtime` из-за удаления поля | med | med | Выпустить как breaking change: синхронно обновить frontend, добавить release notes и migration note для API-клиентов |
| Неочевидность поведения при отсутствии проектных файлов в `project_only` | med | med | Явный audit `rules_source=none`, UI hint в Settings |

## Критические точки

- Шаг 4 (quarantine policy): ошибка здесь может сломать оба режима сразу.
- Шаг 3 (materialization ветвление): здесь определяется основная бизнес-семантика `flow_only/project_only`.
- Граница совместимости API (шаг 2 + шаг 6): backend и frontend должны быть согласованы по полю `rules_policy`.

## Итоговые критерии готовности

- [ ] `cd backend && ./gradlew test` — все backend тесты проходят
- [ ] `cd frontend && npm run build` — frontend собирается без ошибок
- [ ] `rules_policy=flow_only` + пустой `flow.rule_refs` — run не падает и не создает `<AGENT>.md`
- [ ] `rules_policy=flow_only` + непустой `flow.rule_refs` — создается runtime `<AGENT>.md` из flow rules
- [ ] `rules_policy=project_only` + проектные файлы есть — runtime не перезаписывает их и не quarantin'ит md-файлы
- [ ] `rules_policy=project_only` + проектных файлов нет — run не падает и не создает rules-файлы
- [ ] В `rules_materialized` audit есть `rules_policy` и `rules_source`
- [ ] `auto_init_when_no_rule` полностью удален из backend DTO/service/mapper/UI и не используется в runtime
