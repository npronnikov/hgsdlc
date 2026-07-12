# Правила на уровне проекта + политика материализации

Дата: 2026-07-06
Статус: superseded
Автор: Nick (план подготовлен ассистентом)

> Superseded 2026-07-12: модель `PROJECT_DEFINED` / `REPO_DEFINED` заменена на единый
> project rules bootstrap template. Runtime всегда создаёт root rules file выбранного
> coding agent и добавляет generated repository rules section по selected repositories
> конкретного run. Этот документ сохранён как исторический контекст и не является
> актуальной спецификацией.

## 0. TL;DR

Убираем **весь каталог Rules** (сущность, REST, публикация, ссылки во Flow),
**материализацию flow-правил** и **rules_policy из системных настроек**. Взамен правила
становятся **атрибутом проекта** (поле в карточке) с **политикой материализации из двух
значений**:

> **ВАЖНО (уточнение заказчика):** **карантин рабочего каталога агента убирать НЕ надо.**
> `AgentWorkspaceQuarantineService` **сохраняется** — он продолжает карантинить директорию
> агента (`.claude/`, `.qwen/`, `.gigacode/`, `.codex/`). Мы лишь **упрощаем** его: убираем
> из него обработку markdown-правил (`CLAUDE.md` / `QWEN.md` / `GIGACODE.md` / `CODEX.md` /
> `AGENT.md` / `AGENTS.md`) и зависимость от `rules_policy`. См. §2.3.

- **`PROJECT_DEFINED` — «Правила проекта» (заданные в карточке на платформе HGD)** — платформа
  при подготовке workspace **перетирает** файл правил в репозитории содержимым из карточки
  проекта и даёт ему **закоммититься** обычным publish-коммитом (если файл специально не в
  `.gitignore`). Никакого карантина.
- **`REPO_DEFINED` — «Правила из репозитория» (из удалённого git-репо)** — платформа
  **не трогает** правила; используется то, что уже лежит в репозитории. **Дефолт.**

Целевой файл (`CLAUDE.md` / `QWEN.md` / `AGENTS.md` / `GIGACODE.md`) определяется **выбранным
кодинг-агентом**; в UI карточки при редактировании правил показываем, **в какой файл** они
материализуются.

**Пункт 0 задачи — «без миграции старого функционала»**: существующие данные каталога Rules
и flow-level `rule_refs` **не переносятся**. Чистый разрыв: старые правила просто исчезают,
новые правила задаются заново на проектах.

---

## 1. Ключевые находки по коду (определяют объём и корректность)

### 1.1. Карантин обрабатывает два класса путей — режем только один

`AgentWorkspaceQuarantineService` карантинит два класса путей
([resolveAgentPaths](../../backend/src/main/java/ru/hgd/sdlc/application/execution/support/AgentWorkspaceQuarantineService.java#L514-L539)):

1. **директорию агента** `.claude` / `.qwen` / `.gigacode` / `.codex` (скелет: skills,
   `settings.json`) — `quarantineOriginal=true` **всегда**, независимо от политики;
2. **markdown-правила** — под флагом `includeMarkdownRules`, который зависит от `rules_policy`
   и наличия flow-правил. Полный набор по агентам: `qwen` → `QWEN.md` + `AGENT.md`;
   `claude` → `CLAUDE.md` + `AGENT.md`; `gigacode` → `GIGACODE.md` + `AGENT.md`;
   `codex` → `CODEX.md` + `AGENTS.md` + `AGENT.md`.

**По уточнению заказчика оставляем (1) и убираем (2).** То есть карантин директории агента —
как есть; markdown-ветку и `rules_policy`-плюмбинг вырезаем. Технически это значит: из
`resolveAgentPaths` остаётся только `PathSpec(".{agent}", true)`, а `includeMarkdownRules`,
`shouldQuarantineMarkdownRules`, `hasFlowRules`, `normalizeRulesPolicy` и параметр `rulesPolicy`
удаляются.

**Следствие для новой материализации:** проектные правила `PROJECT_DEFINED` пишутся в `CLAUDE.md`
(или файл агента) и **карантином больше не трогаются** (markdown-ветка удалена) → файл остаётся
в рабочем дереве и коммитится обычным publish-коммитом. Ровно то поведение, что требует ТЗ.

> Замечание: `.{agent}/`-директории также добавляются в `.git/info/exclude`
> [RunWorkspaceBootstrap.ensureRuntimeMetadataIgnored](../../backend/src/main/java/ru/hgd/sdlc/application/execution/support/RunWorkspaceBootstrap.java#L178-L229) —
> это **дополняет** карантин (защита от коммита), а не заменяет его. Обе механики сохраняются.

### 1.2. markdown-правила сейчас прячутся от git, а нам нужно наоборот

Для flow-правил рантайм пишет `CLAUDE.md` и **прячет** его от коммита через
[RuntimeRulesGitExclude](../../backend/src/main/java/ru/hgd/sdlc/application/execution/support/RuntimeRulesGitExclude.java)
(managed-блок в `.git/info/exclude`). В новой модели правила `PROJECT_DEFINED` **должны
коммититься** — значит, `RuntimeRulesGitExclude` удаляется целиком, а файл правил остаётся
обычным трекнутым файлом рабочего дерева, который подхватит `git add -A` на publish.
«Если они не игнорируются специально» из ТЗ выполняется само собой: если у пользователя в
`.gitignore` стоит `CLAUDE.md`, `git add -A` его не добавит.

> `RuntimeRulesGitExclude` вызывается из двух мест: `CodingAgentPort.ensureRuntimeRulesExcluded`
> (уходит вместе с flow-правилами) и `AgentWorkspaceQuarantineService.clearRuntimeRulesExclude`
> (в `restoreInternal`). Поскольку блок больше никто не пишет, из **сохраняемого** карантина
> нужно **убрать вызов** `clearRuntimeRulesExclude` — тогда класс удаляется без осиротевших ссылок.

### 1.3. Материализация правил ≠ ArtifactMaterializer

`ArtifactMaterializer` (produced-артефакты нод) к правилам отношения не имеет — **не трогаем**.
«Материализация rules» в ТЗ — это блок в
[CodingAgentPort.materializeWorkspace](../../backend/src/main/java/ru/hgd/sdlc/application/execution/port/out/CodingAgentPort.java#L82-L135)
(`resolveFlowRules` → `renderRules` → запись `rulesFileName`) плюс `rules_policy`-ветвление.

---

## 2. Инвентаризация «как есть» (что удаляем/меняем)

### 2.1. Каталог Rules (полное удаление)

| Слой | Файлы |
|------|-------|
| domain | `domain/catalog/rule/`: `RuleVersion`, `RuleStatus`, `RuleLifecycleStatus`, `RuleApprovalStatus`, `RuleProvider` |
| application | `application/catalog/rule/`: `RuleService`, `RuleTemplateService`, `result/*`, `command/*`, `query/RuleCatalogQuery`, `port/in/*`, `port/out/RuleRepository` |
| adapters.rest | `adapters/rest/catalog/rule/`: `RuleController`, `RuleTemplateController`, `RuleRestMapper`, `RuleSaveRequest`, `RuleResponse`, `RuleSummaryResponse`, `RuleCatalogQueryResponse`, `RuleTemplateResponse` |
| adapters.persistence | `adapters/persistence/catalog/rule/`: `RuleJpaRepository`, `RuleRepositoryImpl` |
| ресурсы | `resources/rule-templates/` |
| bootstrap (DI) | `bootstrap/PluginAdaptersConfig`, `bootstrap/PersistenceAdaptersConfig` (бины rule-репозитория/сервиса) |

REST-эндпоинты, которые исчезнут: `GET /api/rules`, `/api/rules/query`, `/api/rules/{id}`,
`/api/rules/{id}/versions[...]`, `POST /api/rules/{id}/save`, `/deprecate`,
`DELETE /api/rules/{id}/versions/{v}/draft`, `GET /api/rule-templates/{provider}`.

### 2.2. Ссылки на правила во Flow (`rule_refs`)

- [FlowVersion.ruleRefs](../../backend/src/main/java/ru/hgd/sdlc/domain/catalog/workflow/FlowVersion.java#L47-L48) (колонка `rule_refs`)
- [FlowModel.ruleRefs](../../backend/src/main/java/ru/hgd/sdlc/application/catalog/workflow/result/FlowModel.java#L34-L35)
- [FlowService](../../backend/src/main/java/ru/hgd/sdlc/application/catalog/workflow/FlowService.java#L340) (`setRuleRefs`) и валидация ссылок (строка ~489)
- `FlowYamlParser` (парсинг `rule_refs`)
- [FlowResponse](../../backend/src/main/java/ru/hgd/sdlc/adapters/rest/catalog/workflow/FlowResponse.java#L17) + `FlowSummaryResponse`
- [CatalogUpsertService](../../backend/src/main/java/ru/hgd/sdlc/application/settings/CatalogUpsertService.java#L115) (`parseStringList(rule_refs)`, `applyFlowFields(... ruleRefs ...)`)
- [ExecutionTraceBuilder](../../backend/src/main/java/ru/hgd/sdlc/application/execution/ExecutionTraceBuilder.java#L23-L39) (`rulesPath`, `rule_refs`, `rules_path` в payload `prompt_package_built`)
- [CatalogContentResolver.resolveRuleMarkdown](../../backend/src/main/java/ru/hgd/sdlc/application/execution/CatalogContentResolver.java#L47-L58)

### 2.3. Материализация flow-правил в рантайме + упрощение карантина

**Карантин НЕ удаляем** (уточнение заказчика) — упрощаем. Убираем только материализацию
flow-правил и `rules_policy`.

| Файл | Что делаем |
|------|-----------|
| `application/execution/support/AgentWorkspaceQuarantineService.java` | **сохранить, упростить.** В `resolveAgentPaths` оставить только `PathSpec(".{agent}", true)`; убрать markdown-`PathSpec`’и и параметр `includeMarkdownRules`. Удалить `shouldQuarantineMarkdownRules`, `hasFlowRules`, `normalizeRulesPolicy` и перегрузку/параметр `rulesPolicy` в `quarantineCurrentAgentWorkspace`/`prepareGitCleanView`. Убрать вызов `clearRuntimeRulesExclude` (см. §1.2). Убрать зависимость от `SettingsService.getRuntimeAgentRulesPolicy`. Карантин `.{agent}/` и весь manifest/restore-механизм — **как есть** |
| `application/execution/support/RuntimeRulesGitExclude.java` | **удалить целиком** (единственные вызовы — flow-правила в `CodingAgentPort` и `clearRuntimeRulesExclude` в карантине; оба уходят) |
| [CodingAgentPort](../../backend/src/main/java/ru/hgd/sdlc/application/execution/port/out/CodingAgentPort.java) | убрать `RuleRepository`, `resolveFlowRules`, `renderRules`, `hasProjectRules`, блок материализации правил (L82-L135), `ensureRuntimeRulesExcluded`, `rulesFileName()`→**перенести** в общий util (нужен и рантайму, и UI-хинту), поле `rulesPolicy` из `MaterializationRequest`, ветку `runInitBeforeLaunch`/`composeInitAndLaunchCommand` (см. §5, решение D) |
| [AiNodeExecutionService](../../backend/src/main/java/ru/hgd/sdlc/application/execution/service/AiNodeExecutionService.java) | **карантин-вызовы оставить.** Убрать только `resolveRulesPolicy` и передачу `rulesPolicy` в `quarantineWorkspace(...)` и `MaterializationRequest`. `quarantineWorkspace`/`restoreProjectView`/`runtimeWorkspacePrepared`/`finally` и зависимость `agentWorkspaceQuarantineService` — **сохранить** |
| [RunStateTxService](../../backend/src/main/java/ru/hgd/sdlc/application/execution/RunStateTxService.java#L839) | **без изменений** — `restoreQuarantineBestEffort` остаётся |
| [RunPublishService](../../backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunPublishService.java#L248) | **без изменений** — `restoreQuarantinedAgentWorkspace` остаётся |
| [RunCodeViewService](../../backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunCodeViewService.java#L346-L355) | **без изменений** — фильтр `quarantine.json` остаётся (карантин по-прежнему пишет манифест) |
| `AgentInvocationContext` | убрать поле `rulePath` (flow-правил больше нет) + подчистить `ExecutionTraceBuilder` (см. §2.2, §4.3) |

`prepareGitCleanView` — **остаётся**, но упрощается (без параметра `includeMarkdownRules`:
проверяет чистоту только `.{agent}/`-путей).

### 2.4. rules_policy в системных настройках

- [SettingsService](../../backend/src/main/java/ru/hgd/sdlc/application/settings/SettingsService.java): константа `AGENT_RULES_POLICY_KEY_PREFIX`, методы `getRuntimeAgentRulesPolicy`/`getRuntimeAgentRulesPolicySetting`/`updateRuntimeAgentRulesPolicy`, поле `rulesPolicy` в записях `RuntimeSettings` и `AgentCommandResult`, параметр `rulesPolicy` во всех перегрузках `updateRuntimeSettings`
- [RuntimeSettingsAssembler](../../backend/src/main/java/ru/hgd/sdlc/application/settings/RuntimeSettingsAssembler.java#L69) (`rulesPolicyKey`, нормализация, запись в `RuntimeSettings`, `rulesPolicySetting` в `updateRuntimeSettings`)
- [SettingsNormalizer.normalizeRulesPolicy](../../backend/src/main/java/ru/hgd/sdlc/application/settings/SettingsNormalizer.java#L127-L133)
- [SystemSettingStore](../../backend/src/main/java/ru/hgd/sdlc/application/settings/SystemSettingStore.java#L95-L104) (`getRuntimeAgentRulesPolicy*`, `updateRuntimeAgentRulesPolicy` L316)
- [AgentTemplateLoader.agentRulesPolicyKey](../../backend/src/main/java/ru/hgd/sdlc/application/settings/AgentTemplateLoader.java#L29)
- `UpdateRuntimeSettingsCommand.rulesPolicy`
- `SettingsController` + `SettingsRestMapper` (поле `rules_policy` в запросе/ответе)

### 2.5. Публикационный конвейер (rule-ветки)

Публикация generic по `PublicationEntityType {SKILL, RULE, FLOW}`. Убираем ветку `RULE`:

- [PublicationEntityType](../../backend/src/main/java/ru/hgd/sdlc/domain/publication/PublicationEntityType.java) — убрать `RULE`
- [PublicationPrPollService](../../backend/src/main/java/ru/hgd/sdlc/application/publication/PublicationPrPollService.java#L145-L199) — `case RULE` (успех/провал)
- [PublicationTxService](../../backend/src/main/java/ru/hgd/sdlc/application/publication/PublicationTxService.java) — rule-ветки
- [CatalogYamlWriter.writeRuleFiles](../../backend/src/main/java/ru/hgd/sdlc/application/publication/CatalogYamlWriter.java#L104-L130)
- `PublicationService`, `PublicationPipeline`, `PublicationController`, `PublicationRestMapper`, `port/in/PublicationCommandUseCase` — все rule-ветки

### 2.6. Бенчмарк (rule как артефакт сравнения)

- [ArtifactType.RULE](../../backend/src/main/java/ru/hgd/sdlc/domain/benchmark/ArtifactType.java#L5)
- [BenchmarkService](../../backend/src/main/java/ru/hgd/sdlc/application/benchmark/BenchmarkService.java): `RuleRepository`, `resolveRuleByReference`, `ruleRefs`, ветка `ArtifactType.RULE` (L567-L732)

Решение: см. §5-C (рекомендуется убрать rule как тип артефакта бенчмарка).

### 2.7. Frontend

| Файл | Что делаем |
|------|-----------|
| `pages/Rules.jsx`, `pages/RuleEditor.jsx` | удалить |
| `pages/RuleEditor.publication.test.jsx` | удалить |
| [App.jsx](../../frontend/src/App.jsx#L24-L186) | убрать `lazy` импорты и роуты `rules`, `rules/create`, `rules/:ruleId`, `rule-editor` |
| [AppShell.jsx](../../frontend/src/components/AppShell.jsx#L48-L159) | убрать пункт меню `/rules`, title-map записи, ветки `isRuleEditorRoute`/`ruleIdFromPath` |
| [FlowMetaPanel.jsx](../../frontend/src/components/flow/FlowMetaPanel.jsx#L225-L252) | убрать секцию «Linked rules» + пропсы `ruleOptions`/`rulesCatalog` |
| [useFlowEditor.js](../../frontend/src/hooks/useFlowEditor.js) | убрать `ruleRefs`, `rulesCatalog`, `ruleOptions`, `filteredRules`, fetch `/rules` (L518) |
| [flowValidator.js](../../frontend/src/utils/flowValidator.js#L118-L133) | убрать валидацию `ruleRefs` + параметр `rulesCatalog` |
| [Settings.jsx](../../frontend/src/pages/Settings.jsx) | убрать `defaultRulesPolicy`, поле формы `rules_policy` (L896/925/961/1001/1215) |
| `data/mock.js` | убрать rule-данные |
| `pages/Benchmark.jsx`, `pages/BenchmarkLab.jsx`, `utils/benchmarkLabFormat.js` | убрать rule как тип артефакта (если §5-C = «убрать») |
| тесты `CatalogDraftCardMenu.test.jsx`, `App.productOwnerCatalogAccess.test.jsx`, `useFlowEditor.test.jsx`, `Settings.readonly.test.jsx` | обновить (снять rule-ожидания) |

> В `errorMessages.js`, `monacoTheme.js`, `FileEditorPane.jsx`, `NodeEditPanel.jsx`,
> `NodeDetailPanel.jsx`, `ArtifactViewer.jsx`, `Users.jsx`, `Schedule.jsx`, `RunLaunch.jsx`,
> `Login.jsx`, `FlowDebugger.jsx` слово «rule» встречается в контексте валидаторов
> Ant Design (`rules={[...]}`) — **не трогаем**, это не про каталог правил. Проверить grep’ом
> при имплементации, чтобы не задеть.

---

### 2.8. Демо/seed-контент каталога (`docs/aidlc/`)

Помимо кода, в репозитории лежит собственный dogfood-контент каталога — исходники, которые
сканирует/апсертит `CatalogUpsertService` (формат `RULE.md` + `metadata.yaml`, тот же, что пишет
[CatalogYamlWriter.writeRuleFiles](../../backend/src/main/java/ru/hgd/sdlc/application/publication/CatalogYamlWriter.java#L104-L130)).
Проверено по факту наличия файлов:

**Удалить целиком:**
```
docs/aidlc/rules/java-backend-coding-standards/1.0/{RULE.md,metadata.yaml}
docs/aidlc/rules/java-backend-coding-standards-claude-code/1.0/{RULE.md,metadata.yaml}
docs/aidlc/rules/java-backend-coding-standards-codex/1.0/{RULE.md,metadata.yaml}
```
(вся директория `docs/aidlc/rules/` — 3 rule-пакета, 6 файлов.)

**Обновить — `rule_refs` во всех `docs/aidlc/flows/*/*/FLOW.yaml`.**
Проверены все FLOW.yaml в дереве; поле `rule_refs` встречается в 15 файлах:

- **12 файлов с `rule_refs: []`** (пусто, безобидно, но поле уходит из формата — почистить для
  консистентности): `questions-md-flow/0.1`, `glob-test/1.0`, `qwen-command-node-template-demo/1.0`,
  `bmad-quick-dev/1.0`, `openspec-DeepSeek-V4-Flash-131k/1.0`, `openspec-full-cycle/1.0`,
  `openspec-Qwen3-Coder-Next-262k/1.0`, `gate-workbench-smoke-test/1.0`,
  `questions-form-flow/1.1`, `openspec-DeepSeek-V4-Flash-262k/1.0`,
  `openspec-GigaCode-Agentic-v1.6-131k/1.0`.
  → удалить строку `rule_refs: []`.
- **3 файла с реальной ссылкой на удаляемые правила** (**поведенческое изменение**, не просто
  косметика):
  - `restore-architecture-flow/1.0/FLOW.yaml` → `rule_refs: [java-backend-coding-standards@1.0]`
  - `restore-architecture-codex-flow/1.0/FLOW.yaml` → `rule_refs: [java-backend-coding-standards-codex@1.0]`
  - `restore-architecture-claude-code-flow/1.0/FLOW.yaml` → `rule_refs: [java-backend-coding-standards-claude-code@1.0]`

  Для этих трёх удалить блок `rule_refs:` целиком (ключ парситься больше не будет — `FlowYamlParser`
  и `FlowModel` теряют поле). Сами правила (стандарты кодирования Java-бэкенда) при этом
  **не переносятся** ни во flow, ни в проект автоматически (п.0 задачи — «без миграции старого
  функционала»). Если содержание этих трёх `RULE.md` всё ещё нужно — перенести его вручную в
  `rules_markdown` конкретного проекта (`PROJECT_DEFINED`) уже после раскатки фичи; это ручное
  действие вне кода, в план не включаем как обязательный шаг.

> При обновлении публикации/re-seed каталога после этого изменения `CatalogUpsertService`
> перестанет находить эти 3 rule-пакета при скане — ожидаемо (каталог правил снят), убедиться,
> что скан не падает на отсутствии `docs/aidlc/rules/`, а просто не находит rule-записей.

---

## 3. Целевая модель (что добавляем)

### 3.1. Проект получает правила и политику

Проект (`projects`) получает два новых атрибута:

```
projects.rules_markdown                 TEXT           null   -- содержимое правил
projects.rules_materialization_policy   VARCHAR(32)    not null default 'REPO_DEFINED'
```

Enum `ProjectRulesMaterializationPolicy` (`domain/project/`):
- `PROJECT_DEFINED` — правила из карточки материализуются в репо и коммитятся;
- `REPO_DEFINED` — платформа ничего не делает (дефолт — сохраняет текущее поведение).

> Дефолт `REPO_DEFINED` выбран сознательно: для существующих проектов, у которых
> `rules_markdown = null`, поведение = «ничего не материализуем» = как сейчас после удаления
> flow-правил. Это и есть «без миграции старого функционала».

### 3.2. Целевой файл правил зависит от кодинг-агента

Маппинг агент → файл (единая точка правды — новый util `AgentRulesFile`, вынесенный из
`CodingAgentPort.rulesFileName()`):

| coding_agent | файл правил |
|--------------|-------------|
| `claude` | `CLAUDE.md` |
| `qwen` | `QWEN.md` |
| `gigacode` | `GIGACODE.md` |
| `codex` | `AGENTS.md` (у CLI Codex своя конвенция — не `CODEX.md`) |

Кодинг-агент сейчас — **глобальная runtime-настройка** (`runtime.coding_agent`), проверяемая
на равенство с `flow.coding_agent`
([AiNodeExecutionService.resolveCodingAgentStrategy](../../backend/src/main/java/ru/hgd/sdlc/application/execution/service/AiNodeExecutionService.java#L715-L733)).
Проект агент не пинует. Поэтому:
- **в рантайме** файл выбирается по кодинг-агенту run’а (снапшот флоу / runtime-настройка,
  логика как в `resolveRunCodingAgent`);
- **в UI-хинте** карточки показываем файл для **текущего** `runtime.coding_agent`
  (тянем из `GET /api/settings/runtime`). См. §5-B.

### 3.3. Где и когда материализуем

Материализация — **один раз на run, на этапе bootstrap workspace**, сразу после checkout, в
[RunWorkspaceBootstrap.ensureWorkspacePrepared](../../backend/src/main/java/ru/hgd/sdlc/application/execution/support/RunWorkspaceBootstrap.java#L77-L145)
(а не в AI-ноде): правила проектные, а не нодовые, и должны попасть в publish-коммит.

Псевдокод нового шага:
```java
// после успешного checkout, до записи runtime-метаданных
Project project = projectRepository.findById(run.getProjectId());          // новый порт
if (project != null
        && project.getRulesMaterializationPolicy() == PROJECT_DEFINED
        && isNotBlank(project.getRulesMarkdown())) {
    String agent = resolveRunCodingAgent(run);                             // уже есть в bootstrap
    Path rulesFile = projectRoot.resolve(AgentRulesFile.forAgent(agent));  // CLAUDE.md / QWEN.md / ...
    workspaceFs.writeFile(rulesFile, project.getRulesMarkdown().getBytes(UTF_8)); // ПЕРЕТИРАЕМ
    auditTxService.appendAudit(run.getId(), null, null,
        "project_rules_materialized", SYSTEM, "runtime",
        mapOf("path", rulesFile.toString(), "coding_agent", agent, "policy", "system_defined"));
}
// REPO_DEFINED → ничего
```

Файл — обычный файл рабочего дерева, **не** добавляется в `.git/info/exclude`, значит
[RunBranchSyncService](../../backend/src/main/java/ru/hgd/sdlc/application/execution/service/) закоммитит его на publish (`git add -A`), кроме случая, когда он в `.gitignore` репозитория.

> Замечание про `.git/info/exclude`: `ensureRuntimeMetadataIgnored` исключает `.{agent}/`, но
> **не** сам markdown-файл правил — то есть `CLAUDE.md`/`QWEN.md` не исключён и корректно
> коммитится. Проверить, что имя файла правил не совпадает с исключаемыми паттернами (не
> совпадает).

### 3.4. Зависимость application→application

`RunWorkspaceBootstrap` (пакет `application.execution.support`) начнёт читать проект. Вариант:
- добавить зависимость на `ProjectRepository` (порт `application.project.port.out`) — это
  application→application, `ArchitectureTest` такое допускает (запрещены только
  domain→spring/application и application→adapters). **Проверить** правила ArchUnit, при
  необходимости завести узкий порт `port/out/ProjectRulesReader` в пакете execution.

---

## 4. Изменения по слоям (add-часть)

### 4.1. Миграции Liquibase

Текущий максимум на диске — **069** (не 051, как в `CLAUDE.md`; и не 072 — те из другого
концепта ещё не созданы). **Перед созданием — проверить `ls changes | tail` и занять
следующие свободные номера.** Ориентировочно:

- `070-project-rules.sql` — добавить `rules_markdown TEXT`, `rules_materialization_policy VARCHAR(32) NOT NULL DEFAULT 'REPO_DEFINED'` в `projects`.
- `071-drop-rules-catalog.sql` — (cleanup, forward-only) `DROP TABLE` таблиц каталога правил
  (по `003-rules.sql`/`010`/`015`/`028`/`032` — уточнить финальные имена таблиц rule/rule_version)
  **и** соответствующих publication-строк.
- `072-flows-drop-rule-refs.sql` — `ALTER TABLE flows DROP COLUMN rule_refs`.
- `073-drop-rules-policy-settings.sql` — `DELETE FROM system_settings WHERE setting_key LIKE 'runtime.rules_policy.%'`.

Каждый файл регистрируем в
[db.changelog-master.yaml](../../backend/src/main/resources/db/changelog/db.changelog-master.yaml)
(иначе Hibernate `validate` не стартует). Формат:
```sql
--liquibase formatted sql
--changeset hgd:070-project-rules
ALTER TABLE projects ADD COLUMN rules_markdown TEXT;
ALTER TABLE projects ADD COLUMN rules_materialization_policy VARCHAR(32) NOT NULL DEFAULT 'REPO_DEFINED';
```

> Про Hibernate `validate`: **лишние** таблицы (осиротевшие rule-таблицы) валидацию не ломают —
> ломает только **отсутствие** таблицы под существующей @Entity. Поэтому `071` (drop
> rule-таблиц) технически **необязателен** для старта после удаления @Entity, но рекомендуется
> для чистоты. Колонку `flows.rule_refs` (`072`) можно тоже оставить — но чистим для гигиены.

### 4.2. Domain / application / rest проекта

- `domain/project/Project.java` — поля `rulesMarkdown`, `rulesMaterializationPolicy` (`@Enumerated(STRING)`, `@Column length=32`).
- `domain/project/ProjectRulesMaterializationPolicy.java` — новый enum + `from(String)`.
- `application/project/command/CreateProjectCommand.java`, `UpdateProjectCommand.java` — новые поля.
- `application/project/ProjectService.java` — проброс/валидация (нормализация политики, дефолт `REPO_DEFINED`, trim rules).
- `application/project/result/ProjectResult.java` — новые поля.
- `adapters/rest/project/ProjectCreateRequest.java`, `ProjectUpdateRequest.java`, `ProjectResponse.java` — JSON-поля `rules_markdown`, `rules_materialization_policy`.
- `adapters/rest/project/ProjectRestMapper.java` — маппинг в обе стороны.

> `ProjectUpdateRequest` — частичный PATCH (см. [ProjectController.update](../../backend/src/main/java/ru/hgd/sdlc/adapters/rest/project/ProjectController.java#L69-L83)). Сохранить семантику «null = не менять» для новых полей, чтобы не затирать правила при апдейте других атрибутов.

### 4.3. Рантайм-материализация

- Новый util `application/execution/support/AgentRulesFile.java` (или в `shared`): `static String forAgent(String codingAgent)` — маппинг из §3.2. `CodingAgentPort.rulesFileName()` начинает делегировать сюда (или удаляется, если после чистки flow-правил больше не нужен внутри `CodingAgentPort`).
- `RunWorkspaceBootstrap` — шаг §3.3 + новая зависимость (см. §3.4).
- `AgentInvocationContext.rulePath` — переосмыслить: сейчас указывает на flow-rules файл и уходит в аудит `prompt_package_built`. После удаления flow-правил — либо убрать поле (и подчистить `ExecutionTraceBuilder`/снапшоты), либо направить на project-rules файл. **Рекомендация:** убрать поле и связанные ключи аудита (`rule_refs`, `rules_path`), чтобы не тащить мёртвый контракт.

### 4.4. Frontend — карточка проекта: опция «Rules» в kebab-меню

Правила выносим **не** в общую модалку проекта (name/repo/branch), а в **отдельную опцию меню
с тремя точками** на карточке проекта. Это отдельная модалка «Rules», чтобы не смешивать
редактирование метаданных проекта и правил.

Точка входа — [Projects.jsx](../../frontend/src/pages/Projects.jsx):

1. **Пункт меню.** В `projectMenuItems(project)`
   ([L143-L152](../../frontend/src/pages/Projects.jsx#L143-L152)) добавить пункт **между** `edit`
   и `delete`:
   ```jsx
   { key: 'rules', label: 'Rules', icon: <FileTextOutlined /> },
   ```
   (иконку импортировать из `@ant-design/icons`).
2. **Обработчик.** В `handleMenuClick`
   ([L154-L169](../../frontend/src/pages/Projects.jsx#L154-L169)) добавить ветку
   `if (key === 'rules') { openRules(project); return; }`.
3. **Отдельный стейт и форма правил** (не переиспользуем `form`/`isModalOpen` проекта):
   `rulesProject`, `isRulesOpen`, `rulesSubmitting`, отдельная `Form.useForm()` (`rulesForm`).
   `openRules(project)` — `setRulesProject(project)`, заполнить `rulesForm` из
   `project.rules_markdown` / `project.rules_materialization_policy`, `setIsRulesOpen(true)`.
4. **Модалка «Rules»** (новая, рядом с существующей `Modal` проекта):
   - `Form.Item name="rules_materialization_policy"` — `Select` из двух опций:
     - «Правила проекта (из карточки)» → `PROJECT_DEFINED`
     - «Правила из репозитория» → `REPO_DEFINED` (дефолт)
   - `Form.Item name="rules_markdown"` — `Input.TextArea` (много строк), активна/видима при
     `PROJECT_DEFINED` (следить через `Form.useWatch('rules_materialization_policy')`).
   - **Хинт целевого файла** под полем: «Будет материализовано в `CLAUDE.md`», где имя берётся
     из текущего `runtime.coding_agent` (`GET /api/settings/runtime`, маппинг на клиенте —
     константа-дубликат §3.2). Обновлять при смене агента.
5. **Сохранение.** `submitRules` шлёт `PATCH /projects/{id}` **только** с полями правил +
   `resource_version` (частичный PATCH — остальные поля не трогаем, см. §4.2 семантику
   «null = не менять»), обновляет карточку в `projects`, закрывает модалку.

> Права: пункт «Rules» показываем/разрешаем по той же логике, что и `edit`
> (`authorizationService.requireProjectEdit` на бэке уже покрывает PATCH). При `archived`
> проекте — по аналогии с `edit` (сейчас `edit` не дизейблится; согласовать, нужно ли
> дизейблить «Rules» для архивных).

> (Опционально) На карточке можно показать бейдж политики правил (`system`/`project`) в
> `resource-card-footer`, если заказчик захочет видеть её без открытия модалки — вне
> обязательного объёма.

---

## 5. Решения (согласованы с заказчиком)

**A. Именование политик — ПРИНЯТО.**
Два значения `ProjectRulesMaterializationPolicy`:
- `PROJECT_DEFINED` — «правила проекта», заданные в карточке на платформе HGD → платформа
  материализует их в репо и коммитит;
- `REPO_DEFINED` — «правила из репозитория» (из удалённого git-репо) → платформа не вмешивается.

Семантика прежняя, изменены только имена (ранее в черновике были `SYSTEM_DEFINED`/`PROJECT_DEFINED`).

**B. Кодинг-агент — ГЛОБАЛЬНЫЙ (согласовано).**
Остаётся `runtime.coding_agent`. Проект агент не пинует; UI-хинт показывает файл для текущего
глобального агента. Пиннинг агента на проект — отдельная будущая фича (вне scope).

**C. Rule как тип артефакта бенчмарка — УБИРАЕМ (согласовано).**
`ArtifactType.RULE` и rule-ветки в `BenchmarkService` + бенчмарк-UI удаляются; сравнение
остаётся для skills/flows.

**D. init-команда агента — УДАЛЯЕМ ВЕТКУ (согласовано).**
Убираем `runInitBeforeLaunch`/`composeInitAndLaunchCommand` + guard-скрипт
«RULES_NOT_FOUND_AFTER_INIT» из `CodingAgentPort` в рамках этого плана.
> Примечание к имплементации: проверить остальных потребителей `getRuntimeAgentInitCommand`;
> если после удаления ветки настройка `runtime.agent_init_command` больше нигде не вызывается —
> убрать её вместе с прочими rules-полями настроек (§2.4). Если есть другие вызовы — оставить.

**E. Дефолт политики — `REPO_DEFINED` (согласовано).**
Безопасно и совпадает с текущим поведением (платформа не трогает правила репо).

**F. Cleanup-миграции — ДЕЛАЕМ (согласовано).**
Дропаем rule-таблицы, `flows.rule_refs` и `runtime.rules_policy.*` в этой же итерации
(миграции `071`–`073`, см. §4.1).

---

## 6. Тесты

### Удалить
- `catalog/RuleServiceTest`, `catalog/RuleControllerTest`, `catalog/RuleTemplateControllerTest`
- `runtime/application/CodingAgentPortRulesPolicyTest` (rules_policy как понятие уходит; если
  есть кейсы про `.{agent}/`-карантин — перенести в `AgentWorkspaceQuarantineServiceTest`)
- frontend `RuleEditor.publication.test.jsx`

### Обновить
- `runtime/application/AgentWorkspaceQuarantineServiceTest` — **оставить**, снять кейсы про
  markdown-правила/`rules_policy`; проверки карантина `.{agent}/` сохранить.
- `runtime/application/CheckpointServiceQuarantineTest` — **оставить** (карантин жив).
- `application/settings/SettingsServiceTest` — снять `rules_policy`.
- `application/publication/PublicationServiceTest`, `catalog/PublicationServiceTest` — убрать RULE-кейсы.
- `benchmark/application/BenchmarkServiceTest` — убрать rule-артефакты.
- `catalog/FlowYamlParserTest`, `catalog/FlowServiceTest`, `catalog/FlowControllerTest`, `catalog/DirectPublishPersistenceTest` — убрать `rule_refs`.
- `runtime/RuntimeApiContractTest`, `runtime/application/AiNodeExecutionServiceTest` — контракт аудита `prompt_package_built` (ушли `rule_refs`/`rules_path`).
- `runtime/RuntimeBaselineSnapshotTest`, `runtime/RuntimeRegressionFlowTest` — **регенерировать снапшоты**: `./gradlew test -Druntime.snapshot.update=true` (изменились аудиты `rules_materialized`→`project_rules_materialized`, пропали rule-ключи).
- `ArchitectureTest` / `RuntimeArchitectureTest` — если ссылались на rule-пакеты; проверить, что новая зависимость `RunWorkspaceBootstrap→ProjectRepository` не нарушает слоёвые правила.
- Многочисленные runtime-тесты из грепа (`ReworkKeepProducedArtifactsTest`, `RunPublishServiceTest`, `RunStepServiceTest`, `RunWorkspaceBootstrapTest`, и т.д.) — конструкторы `AgentWorkspaceQuarantineService`/`RunStateTxService`/`RunPublishService` **не теряют** карантин-зависимость (она остаётся), но у `AgentWorkspaceQuarantineService`/`quarantineCurrentAgentWorkspace` меняется сигнатура (ушёл `rulesPolicy`) и пропал конструкторный `SettingsService` (если он был только для политики) — поправить вызовы/моки. Снять любые `rules_policy`-ожидания.

### Добавить
- `ProjectService`/`ProjectController` тест: CRUD с `rules_markdown` + политикой, PATCH-семантика «null = не менять».
- `RunWorkspaceBootstrapTest`: `PROJECT_DEFINED` + непустые правила → файл `CLAUDE.md`/`QWEN.md` записан и не в exclude; `REPO_DEFINED` → файл не тронут; пустые правила → no-op; маппинг файла по каждому агенту.
- (интеграционно) правила `PROJECT_DEFINED` попадают в publish-коммит; при `CLAUDE.md` в `.gitignore` — не попадают.

---

## 7. Порядок выполнения (рекомендованная последовательность)

1. **Backend removal-1 (рантайм):** упростить карантин (убрать markdown-ветку + `rulesPolicy`),
   удалить `RuntimeRulesGitExclude`, вычистить материализацию flow-правил в `CodingAgentPort`,
   снять `rulesPolicy`-плюмбинг в `AiNodeExecutionService`, убрать `rules_policy` из настроек.
   Карантин-вызовы в `RunStateTxService`/`RunPublishService`/`RunCodeViewService` — не трогаем.
   Компиляция + прогон рантайм-тестов (со снапшот-апдейтом).
2. **Backend removal-2 (каталог/публикация/бенчмарк/flow):** удалить пакет rule, `rule_refs`,
   rule-ветки публикации и бенчмарка. Компиляция.
3. **Backend add:** миграция `070` + поля проекта + материализация в bootstrap + util `AgentRulesFile`.
4. **Контент (`docs/aidlc/`):** удалить `docs/aidlc/rules/` (3 rule-пакета), почистить/удалить
   `rule_refs` во всех 15 `docs/aidlc/flows/*/*/FLOW.yaml` (§2.8). Делать вместе с
   removal-2 — иначе seed/scan каталога временно ссылается на несуществующий тип сущности.
5. **Frontend removal:** роуты/меню Rules, RuleEditor, flow linked-rules, settings rules_policy, mock, benchmark rule.
6. **Frontend add:** поля в карточке проекта + хинт файла.
7. **Cleanup-миграции** `071-073` (§5-F, делаем).
8. Полный прогон `./gradlew test` + `npm test`, регенерация снапшотов, ручная проверка (§8).

Removal-1 и removal-2 держать отдельными коммитами — так проще ревьюить и откатывать.

---

## 8. Ручная проверка (acceptance)

- Раздел Rules и Rule Editor отсутствуют в UI; прямые URL `/rules`, `/rule-editor` не резолвятся.
- В редакторе Flow нет секции «Linked rules»; сохранение/публикация flow работает.
- В Settings нет поля «Rules policy».
- Карточка проекта: в меню с тремя точками есть опция «Rules»; она открывает отдельную модалку
  с селектором политики + полем правил; хинт показывает верный файл под текущего агента; сохранение
  идёт частичным PATCH и не затирает name/repo/branch.
- Run с проектом `PROJECT_DEFINED` + правилами: в рабочем дереве появляется `CLAUDE.md` (или файл агента) с содержимым из карточки; после publish он в коммите; `.claude/` в коммит не попал.
- Run с проектом `REPO_DEFINED`: файл правил репозитория не изменён платформой.
- `docs/aidlc/rules/` отсутствует; ни один `docs/aidlc/flows/*/*/FLOW.yaml` не содержит `rule_refs`;
  скан/апсерт демо-каталога (кнопка «Scan» в Settings) отрабатывает без ошибок на почищенном контенте.
- Приложение стартует на профиле `postgres` (миграции применились, `validate` прошёл).

---

## 9. Риски

- **Снапшот-тесты рантайма**: аудиты изменились (`rules_materialized`/`rule_refs`/`rules_path`
  ушли, добавился `project_rules_materialized`) — обязательный ре-baseline, иначе красная сборка.
- **Изменение сигнатуры карантина**: у `quarantineCurrentAgentWorkspace`/`prepareGitCleanView`
  уходит `rulesPolicy`/`includeMarkdownRules` — зацепит вызовы в `AiNodeExecutionService` и юнит-тесты
  карантина (обновить сигнатуры/моки). Сам карантин и его вызовы из publish/state — на месте.
- **`.gitignore` пользователя**: если репо игнорирует `CLAUDE.md`, `PROJECT_DEFINED` не закоммитит
  правила — это by design («если не игнорируются специально»), но задокументировать в UI-хинте.
- **Взаимодействие карантина и project-rules**: убедиться, что после упрощения карантин
  **не** трогает markdown-файл правил (`CLAUDE.md`/`QWEN.md`) — иначе `PROJECT_DEFINED`-правила
  «уедут» в карантин и не закоммитятся. Покрыть тестом (§6).
- **ArchUnit**: новая зависимость `RunWorkspaceBootstrap → ProjectRepository` — проверить, что не
  падает слоёвый тест; при необходимости — узкий порт `ProjectRulesReader`.
