# Каталог Subagents + линковка к нодам Flow

Дата: 2026-07-07
Статус: план / pre-implementation
Автор: Nick (план подготовлен ассистентом)

## 0. TL;DR

Добавляем новый каталог **Subagent** — по устройству это почти точная копия текущего
каталога **Skill** (domain → application → rest → persistence → publication → frontend),
только вместо `SKILL.md`-инструкции на выходе получаем **файл сабагента конкретного
кодинг-агента** (`.claude/agents/*.md`, `.qwen/agents/*.md`, `.gigacode/agents/*.md`,
`.codex/agents/*.toml`). Subagent привязывается **к конкретной AI-ноде flow** (по аналогии
с `skill_refs`, новое поле `subagent_refs`), материализуется в рабочий каталог агента при
исполнении ноды, и получает **отдельный пункт меню + конструктор**, зеркальный `Skills`/`SkillEditor`.

Скоуп сознательно **не включает**: бенчмарк-артефакты для сабагентов, множественные файлы
на один сабагент (bundled scripts/templates — в отличие от Skill), поддержку вложенности/chaining
сабагентов на платформе (это уже делает сам CLI-агент внутри своего процесса — платформе
достаточно доставить файл определения в нужную директорию).

---

## 1. Референс: как устроены сабагенты во внешних CLI (research)

Кодинг-агенты запускаются как whole CLI-процессы (`ClaudeCodingAgentStrategy` /
`QwenCodingAgentStrategy` / `GigacodeCodingAgentStrategy`, плюс в перспективе Codex). Каждый
из них **сам** реализует диспетчеризацию к сабагентам внутри своего процесса — платформе не
нужно ничего оркестрировать, только **разложить файлы определений по правильным путям** до
запуска, так же как сейчас это уже делается для skills (`.{agent}/skills/...`).

| CLI | Где лежат определения | Формат файла | Как выбирается |
|-----|------------------------|--------------|-----------------|
| **Claude Code** | `.claude/agents/*.md` (project, ближайший по дереву — приоритет), `~/.claude/agents/*.md` (user), plugin `agents/` | Markdown + YAML frontmatter: `name`, `description` (обязательные), `tools`, `disallowedTools`, `model` (`sonnet`/`opus`/`haiku`/`fable`/full id/`inherit`), `permissionMode`, `maxTurns`, `skills`, `mcpServers`, `hooks`, `memory`, `color`, `isolation: worktree` и др. Тело файла = system prompt | Авто (по совпадению `description` с задачей) или явно (`@agent-<name>`, `--agent <name>`) |
| **Qwen Code** (и **Gigacode** — та же механика) | `.qwen/agents/*.md` (project, старший приоритет), `~/.qwen/agents/*.md` (user) | Markdown + YAML frontmatter: `name`, `description` (обязательные), `model` (`inherit`/`fast`/явный/`authType:modelId`), `approvalMode` (`default`/`plan`/`auto-edit`/`yolo`/`bubble`), `tools`, `disallowedTools`, `permissionMode` (алиас для совместимости с Claude Code), `maxTurns`, `color`, `mcpServers`, `hooks` | Авто или явно по имени; есть `subagent_type: "fork"` (наследует контекст, фон) |
| **Codex CLI** | `.codex/agents/*.toml` (project), `~/.codex/agents/*.toml` (personal) — **один файл = один агент, TOML, не Markdown** | TOML: `name`, `description`, `developer_instructions` (обязательные), опционально `model`, `model_reasoning_effort`, `sandbox_mode`, `mcp_servers`, `skills.config` | **Только явный вызов** — Codex не матчит по описанию автоматически |

Важные следствия для дизайна:
- **Формат файла различается по кодинг-агенту** (YAML-frontmatter-MD для claude/qwen/gigacode,
  TOML для codex) — это единственное реальное архитектурное отличие от Skill (там всегда
  один и тот же `SKILL.md`, различается только целевая директория).
  `AGENT.md`/`AGENTS.md`/`CODEX.md`-конвенция (project rules) — это отдельный механизм,
  никак не пересекается с сабагентами, не трогаем.
- Все три CLI не требуют от платформы никакой логики роутинга к сабагенту — файл в правильном
  месте с правильным именем/frontmatter достаточен, дальше CLI сам решает, когда его вызвать.
- Codex — самый молодой из трёх (фича появилась ~март 2026), поведение может ещё меняться;
  перепроверить перед имплементацией, что `developer_instructions`/пути не переименовали.

---

## 2. Текущий паттерн Skill (что копируем практически 1:1)

### 2.1. Domain — `domain/catalog/skill/`

`SkillVersion` (`@Entity`, таблица `skills`): `id`, `skillId`, `version`, `canonicalName`
(unique, `{skillId}@{version}`), `status` (`SkillStatus`: DRAFT/PUBLISHED), `name`,
`description`, `codingAgent` (`SkillProvider`: QWEN/GIGACODE/CLAUDE/CODEX), `skillMarkdown`
(TEXT — сырое содержимое `SKILL.md`), `checksum`, `teamCode`, `platformCode`, `tags`
(`tags_json` через `StringListJsonConverter`), `skillKind`, `scope`, `approvalStatus`
(`SkillApprovalStatus`), `approvedBy/At`, `publishedAt`, `sourceRef`/`sourcePath`,
`lifecycleStatus` (`SkillLifecycleStatus`: ACTIVE/DEPRECATED/RETIRED), `publicationStatus`
(общий `domain.publication.PublicationStatus`), `publishedCommitSha`, `publishedPrUrl`,
`lastPublishError`, `forkedFrom/By`, `savedBy/At`, `resourceVersion` (`@Version`).

Отдельная таблица `skill_files` (`SkillFileEntity`) хранит **пакет файлов** одного skill-версии
(path/role/textContent/executable) — нужна, потому что Skill может нести скрипты/шаблоны/ассеты
помимо `SKILL.md`. **Subagent-у это не нужно** (см. §3.1).

### 2.2. Application — `application/catalog/skill/`

`SkillService` (`listLatest`, `queryLatestForCatalog`, `save` — draft/publish с
major/minor-версионированием, `approvePublication`, `rejectPublication`, `requestDeprecation`,
`getFileContent`). `CatalogContentResolver.resolveSkillMarkdown()` — читает markdown либо из
БД (team scope), либо из git-зеркала `skills/{skillId}/{version}/SKILL.md` (org scope).

### 2.3. REST — `adapters/rest/catalog/skill/`

`SkillController`: `GET /api/skills`, `GET /api/skills/query`, `GET /api/skills/tags`,
`GET /api/skills/pending-publication`, `POST /api/skills/{id}/versions/{v}/approve|reject`.

### 2.4. Persistence — `adapters/persistence/catalog/skill/`

`SkillJpaRepository` + `SkillRepositoryImpl` — стандартный набор `findFirstByCanonicalName`,
`findBySkillIdOrderBySavedAtDesc`, `queryLatestForCatalog` и т.д.

### 2.5. Линковка к ноде Flow

`NodeModel.skillRefs` (`application/catalog/workflow/result/NodeModel.java:40-41`):
```java
@JsonProperty("skill_refs")
private List<String> skillRefs;
```
Это **поле ноды**, не флоу (в отличие от `ruleRefs`, который был на уровне `FlowVersion`/`FlowModel`).
JSON Schema `backend/src/main/resources/schemas/node-ai.schema.json:27-30` — `skill_refs`
объявлен **только** в `node-ai.schema.json` (т.е. только AI-ноды могут иметь skill-ссылки).

Валидация в `FlowValidator.java`:
- L106: `skill_refs only allowed for AI nodes` (проверка что не-AI-нода не содержит ссылок)
- L125: `skill_refs not allowed for terminal node`

Прочие точки, где встречается `skillRefs`/`skill_refs` на бэке:
- `ExecutionTraceBuilder.java:36` — попадает в аудит-payload `prompt_package_built`
- `CodingAgentPort.java:167` — попадает в аудит `skills_materialized`
- `BenchmarkService.java:653-673` — skill как часть сравнения бенчмарка (артефакт запуска)

Фронтенд (`frontend/src/utils/flowValidator.js`, `flowSerializer.js`, `hooks/useFlowEditor.js`,
`components/flow/NodeEditPanel.jsx`, `components/run/RunDetailView.jsx`, `NodeDetailPanel.jsx`,
`pages/FlowDebugger.jsx`) — 7 файлов трогают `skillRefs`/`skillsCatalog`/`skillOptions`.

### 2.6. Материализация в рабочую директорию агента

`CodingAgentPort.materializeWorkspace()` (`backend/.../port/out/CodingAgentPort.java:64-204`):

```java
Path root = projectRoot.resolve("." + codingAgent());
Path skillsRoot = root.resolve("skills");
createDirectoriesOrThrow(root);
createDirectoriesOrThrow(skillsRoot);
deleteDirectoryContents(skillsRoot);           // L78-80
...
List<SkillVersion> skills = resolveNodeSkills(flowModel, node);   // L83, L230-252
                                                                   // — резолвит по canonicalName,
                                                                   //   кидает SKILL_NOT_FOUND /
                                                                   //   SKILL_PROVIDER_MISMATCH
for (SkillVersion skill : skills) {                               // L137-157
    Path skillDir = skillsRoot.resolve(skill.getCanonicalName());
    // если есть SkillFileEntity — пишем как есть (с executable-битом);
    // если нет — пишем один SKILL.md из catalogContentResolver.resolveSkillMarkdown(skill)
}
auditTxService.appendAudit(..., "skills_materialized", ...);      // L158-169
```

`AgentWorkspaceQuarantineService` карантинит **весь** `.{agent}/`-каталог целиком
(`PathSpec(".{agent}", true)`), так что `skills/` (и будущий `agents/`) автоматически попадают
под карантин/восстановление без отдельных изменений.

### 2.7. Frontend — меню и конструктор

`AppShell.jsx:49` — пункт меню `{ key: '/skills', icon: <RobotOutlined />, label: 'Skills' }`,
плюс title-map записи (`/skills`, `/skill-editor`, L77-78). `pages/Skills.jsx` — список/каталог
с фильтрами (search, codingAgent, status, teamCode). `pages/SkillEditor.jsx` — форма создания/
редактирования (метаданные + текстовый редактор содержимого `SKILL.md`).

В `useFlowEditor.js`: `skillsCatalog` (state, фетч всех skills), `filteredSkills` (фильтр по
`flow.codingAgent` + `lifecycleStatus === 'active'`), `skillOptions` (dropdown-опции
`{name} · {version} (team)`), проброс в `validateFlow(nodes, flowMeta, rulesCatalog, skillsCatalog)`.
В `NodeEditPanel.jsx:68,971-984`: мультиселект, `value={selectedNode.data.skillRefs}`,
`onChange={(v) => updateSelectedNode({ skillRefs: v })}` + список выбранных с метаданными.

### 2.8. Публикация

`PublicationEntityType {SKILL, RULE, FLOW}` — добавляем `SUBAGENT`. `PublicationPipeline`:
team scope → публикация только в БД; org scope → git PR (`skills/{skillId}/{version}/`,
ветка `publish/skill/{skillId}/{version}`, коммит `publish(skill): {canonicalName}`).
`CatalogYamlWriter.writeSkillFiles()` пишет файлы + `metadata.yaml`.

---

## 3. Целевая модель Subagent

### 3.1. Domain — `domain/catalog/subagent/`

Новая сущность `SubagentVersion` (таблица `subagents`) — **копия полей `SkillVersion`**,
за вычетом `skillKind` (не нужен) и с одним переименованием:

```java
@Column(name = "definition_content", nullable = false, columnDefinition = "TEXT")
private String definitionContent;   // НЕ "markdown" — для codex это TOML, не MD
```

Остальные поля — как у `SkillVersion` (id, subagentId, version, canonicalName, status, name,
description, codingAgent, checksum, teamCode, platformCode, tags, scope, approvalStatus,
approvedBy/At, publishedAt, sourceRef/sourcePath, lifecycleStatus, publicationStatus,
publishedCommitSha, publishedPrUrl, lastPublishError, forkedFrom/By, savedBy/At, resourceVersion).

Новые enum'ы (по конвенции — каждый catalog-подпакет имеет свой Provider, `RuleProvider` ≠
`SkillProvider`, не шарим):
- `SubagentProvider` { QWEN, GIGACODE, CLAUDE, CODEX } — идентичен `SkillProvider` по значениям,
  но отдельный класс (сохраняет пакетную независимость `domain.catalog.*`)
- `SubagentStatus` { DRAFT, PUBLISHED }
- `SubagentApprovalStatus` { DRAFT, PENDING_APPROVAL, APPROVED, REJECTED, PUBLISHED }
- `SubagentLifecycleStatus` { ACTIVE, DEPRECATED, RETIRED }
- `domain.publication.PublicationStatus` — переиспользуем как есть (уже generic)

**Решение (нужно подтвердить с заказчиком): без bundled-файлов.** В отличие от Skill,
Subagent — всегда **один файл** (frontmatter/TOML + system prompt в одном документе, как и
устроено во всех трёх CLI). Отдельная таблица `subagent_files` не нужна — упрощает модель
относительно Skill.

`definitionContent` хранит **сырой, полностью готовый к записи на диск текст** — пользователь
пишет его целиком (YAML-frontmatter + Markdown-тело для claude/qwen/gigacode, либо TOML для
codex) в конструкторе, платформа его не парсит и не рендерит из отдельных полей. Это зеркалит
подход Skill (`skillMarkdown` — тоже сырой, руками написанный текст) и минимизирует новую
логику: не нужен рендерер "структурные поля → YAML/TOML", не нужно тащить разную валидацию
frontmatter для 4 разных агентов. Хинт формата (YAML-frontmatter пример / TOML пример) в UI
как подсказка/шаблон-заглушка — см. §3.5.

> Альтернатива (не выбрана в этом плане, но стоит обсудить): структурные поля (`model`, `tools`,
> `color`, `maxTurns`, system-prompt) + рендер на сервере под нужный формат агента. Плюс —
> явная валидация и единый UX независимо от таргет-агента. Минус — 4 разных рендерера/схемы
> (YAML для claude/qwen/gigacode так же отличаются полями: `approvalMode` vs `permissionMode`,
> TOML для codex — вообще другой синтаксис), больше кода без явного запроса от пользователя.
> Если заказчик впоследствии попросит форму вместо raw-текста — расширить `definitionContent`
> до пары «structured fields + generated preview», сохранив raw-текст как fallback/advanced-режим.

### 3.2. Application — `application/catalog/subagent/`

`SubagentService` — зеркало `SkillService` (`listLatest`, `queryLatestForCatalog`, `save`,
`approvePublication`, `rejectPublication`, `requestDeprecation`). Без `getFileContent` (нет
множественных файлов). `CatalogContentResolver.resolveSubagentDefinition()` — аналог
`resolveSkillMarkdown` (team scope → БД, org scope → git `subagents/{subagentId}/{version}/{ext}`).

### 3.3. REST — `adapters/rest/catalog/subagent/`

`SubagentController`: `GET /api/subagents`, `GET /api/subagents/query`, `GET /api/subagents/tags`,
`GET /api/subagents/pending-publication`, `POST /api/subagents/{id}/versions/{v}/approve|reject`,
`POST /api/subagents/{id}/save`. Response-записи: `SubagentResponse`, `SubagentSummaryResponse`,
`SubagentCatalogQueryResponse`.

### 3.4. Persistence — `adapters/persistence/catalog/subagent/`

`SubagentJpaRepository` + `SubagentRepositoryImpl` — тот же набор методов, что у `SkillJpaRepository`.

### 3.5. Целевой файл и путь материализации по агенту

Новый util (в духе изолированной, легко тестируемой функции — не завязываем на pending-план
удаления Rules, у него другая цель):

```java
// application/execution/support/SubagentFileTarget.java
public final class SubagentFileTarget {
    public static String directoryFor(String codingAgent) { return "agents"; } // одинаково у всех
    public static String fileNameFor(String codingAgent, String subagentId) {
        return "codex".equals(codingAgent) ? subagentId + ".toml" : subagentId + ".md";
    }
}
```

| coding_agent | директория | имя файла | формат |
|---|---|---|---|
| `claude` | `.claude/agents/` | `{subagentId}.md` | MD + YAML frontmatter |
| `qwen` | `.qwen/agents/` | `{subagentId}.md` | MD + YAML frontmatter |
| `gigacode` | `.gigacode/agents/` | `{subagentId}.md` | MD + YAML frontmatter (та же механика, что qwen) |
| `codex` | `.codex/agents/` | `{subagentId}.toml` | TOML |

### 3.6. Линковка к ноде Flow

`NodeModel` (`application/catalog/workflow/result/NodeModel.java`, рядом с `skillRefs`):
```java
@JsonProperty("subagent_refs")
private List<String> subagentRefs;
```

`node-ai.schema.json` — новое свойство рядом с `skill_refs` (L27-30):
```json
"subagent_refs": {
  "type": "array",
  "items": { "type": "string" }
}
```
Как и `skill_refs`, объявляется **только** в `node-ai.schema.json` — subagent имеет смысл
только для AI-ноды (нода, которая реально запускает CLI кодинг-агента).

`FlowValidator.java` — по образцу L106/L125:
```java
if (node.getSubagentRefs() != null && !node.getSubagentRefs().isEmpty() && !NodeKind.AI.equals(nodeKind)) {
    errors.add("subagent_refs only allowed for AI nodes: " + node.getId());
}
// ...
if (node.getSubagentRefs() != null && !node.getSubagentRefs().isEmpty()) {
    errors.add("subagent_refs not allowed for terminal node: " + node.getId());
}
```

`ExecutionTraceBuilder.java:36` — добавить `payload.put("subagent_refs", ...)` рядом со `skill_refs`.

### 3.7. Материализация в рабочую директорию агента

В `CodingAgentPort.materializeWorkspace()`, симметрично блоку skills (L71-83, L137-169):

```java
Path agentsRoot = root.resolve("agents");
createDirectoriesOrThrow(agentsRoot);
deleteDirectoryContents(agentsRoot);

List<SubagentVersion> subagents = resolveNodeSubagents(flowModel, node); // копия resolveNodeSkills,
                                                                          // SUBAGENT_NOT_FOUND /
                                                                          // SUBAGENT_PROVIDER_MISMATCH
for (SubagentVersion subagent : subagents) {
    String fileName = SubagentFileTarget.fileNameFor(codingAgent(), subagent.getSubagentId());
    Path file = agentsRoot.resolve(fileName);
    writeFileOrThrow(file, catalogContentResolver.resolveSubagentDefinition(subagent).getBytes(UTF_8));
}
auditTxService.appendAudit(..., "subagents_materialized", ActorType.SYSTEM, "runtime",
    Map.of("agents_root", agentsRoot.toString(),
           "subagent_refs", node.getSubagentRefs() == null ? List.of() : node.getSubagentRefs()));
```

`.{agent}/` уже квартинится целиком существующим `AgentWorkspaceQuarantineService` — новая
поддиректория `agents/` попадает под тот же `PathSpec` без изменений в карантине.

Обязательно **до** записи проверить провайдер-матчинг (`SUBAGENT_PROVIDER_MISMATCH`) —
как и для skill, subagent с `coding_agent=qwen` нельзя привязать к flow с `coding_agent=claude`.

### 3.8. Публикация

`PublicationEntityType` — добавить `SUBAGENT`. `PublicationPipeline.publishSubagent()` —
зеркало `publishSkill()` (team scope → DB-only; org scope → git PR, путь
`subagents/{subagentId}/{version}/`, ветка `publish/subagent/{subagentId}/{version}`, коммит
`publish(subagent): {canonicalName}`). `CatalogYamlWriter.writeSubagentFiles()` — пишет
единственный файл (`{subagentId}.md` или `.toml`, см. §3.5) + `metadata.yaml`
(entity_type: subagent, + те же поля, что у skill metadata, минус `skill_kind`).

`PublicationPrPollService` — добавить ветку `case SUBAGENT` по образцу `case SKILL`.

---

## 4. Frontend — меню и конструктор

### 4.1. Меню

`AppShell.jsx:49` (рядом со Skills) — новый пункт:
```jsx
{ key: '/subagents', icon: <UserSwitchOutlined />, label: 'Subagents' },
```
(иконка — любая, отличная от `RobotOutlined`, чтобы визуально не путать со Skills; кандидат
`UserSwitchOutlined` или `TeamOutlined` из `@ant-design/icons`). Title-map (L77-78 по образцу):
```js
'/subagents': { title: 'Subagents', menuKey: '/subagents' },
'/subagent-editor': { title: 'Subagent Editor', menuKey: '/subagents' },
```

`App.jsx` — lazy-роуты `subagents`, `subagents/create`, `subagents/:subagentId`
(по образцу текущих `skills`/`skills/create`/`skill-editor`/`:skillId` роутов).

### 4.2. Каталог + конструктор

`pages/Subagents.jsx` — список/каталог, точная копия `Skills.jsx` (фильтры search/codingAgent/
status/teamCode, карточки, kebab-меню approve/reject/deprecate по правам).

`pages/SubagentEditor.jsx` — форма, зеркало `SkillEditor.jsx`:
- метаданные: `name`, `description`, `coding_agent` (select CLAUDE/QWEN/GIGACODE/CODEX),
  `team_code`, `platform_code`, `tags`, `scope`
- редактор содержимого (`definitionContent`) — тот же Monaco-редактор, что у Skill, но с
  подсказкой формата в зависимости от выбранного `coding_agent`:
  - claude/qwen/gigacode → плейсхолдер/шаблон YAML-frontmatter + MD (пример: `name:`,
    `description:`, `model:`, `tools:`, затем `---` и тело системного промпта)
  - codex → плейсхолдер TOML (`name = "..."`, `description = "..."`, `developer_instructions = """..."""`)
  - синтаксис-хайлайт Monaco переключать по `coding_agent` (`yaml`/`markdown` vs `toml`)
- publish-флоу — идентичен Skill (draft → save → publish → approve/reject).

### 4.3. Линковка в редакторе Flow

`useFlowEditor.js` (по образцу L116-181):
```js
const [subagentsCatalog, setSubagentsCatalog] = useState([]);
// fetch /api/subagents аналогично skillsCatalog
const filteredSubagents = subagentsCatalog.filter(
  (s) => s.codingAgent === flowMeta.codingAgent && (s.lifecycleStatus == null || s.lifecycleStatus === 'active')
);
const subagentOptions = filteredSubagents.map((s) => ({
  value: s.canonicalName, label: `${s.name} · ${s.version} (${s.teamCode})`,
}));
```
Проброс в `validateFlow(nodes, flowMeta, rulesCatalog, skillsCatalog, subagentsCatalog)` и в
возвращаемый объект хука (рядом с `skillOptions`/`skillsCatalog`, см. L1306-1308).

`NodeEditPanel.jsx` (рядом с блоком skills, L68, L971-984) — второй мультиселект:
```jsx
<Select mode="multiple" options={subagentOptions}
  value={selectedNode.data.subagentRefs || []}
  onChange={(value) => updateSelectedNode({ subagentRefs: value })} />
```
+ список выбранных с лукапом в `subagentsCatalog` (аналог L978-984). Показывать блок **только**
когда `selectedNode.data.type === 'ai'` (тот же guard, что уже используется для skill-блока).

`flowValidator.js`, `flowSerializer.js` — добавить обработку `subagentRefs`/`subagent_refs`
рядом с существующей `skillRefs`/`skill_refs` (сериализация в YAML, валидация существования
ссылки в каталоге + провайдер-матчинг на клиенте — зеркало текущей skill-логики).

`RunDetailView.jsx`, `NodeDetailPanel.jsx`, `pages/FlowDebugger.jsx` — там, где сейчас
отображаются `skillRefs` использованной ноды (просмотр рана/аудита), добавить аналогичное
отображение `subagentRefs`.

---

## 5. Миграции Liquibase

**Проверить перед реализацией** `ls backend/src/main/resources/db/changelog | sort -V | tail`
— на момент этого плана максимум **069** (`069-team-default-flag.sql`), но в репозитории
параллельно есть план `2026-07-06-project-rules-materialization.md`, который резервирует
`070-073`; если он попадёт в master раньше — занять следующие свободные номера.

Планируемая миграция (номер уточнить на месте, здесь как `NNN`):

```sql
--liquibase formatted sql
--changeset hgd:NNN-subagents-catalog
CREATE TABLE subagents (
    id UUID PRIMARY KEY,
    subagent_id VARCHAR(255) NOT NULL,
    version VARCHAR(32) NOT NULL,
    canonical_name VARCHAR(255) NOT NULL UNIQUE,
    status VARCHAR(32) NOT NULL,
    name VARCHAR(255) NOT NULL,
    description VARCHAR(512) NOT NULL,
    coding_agent VARCHAR(64) NOT NULL,
    definition_content TEXT NOT NULL,
    checksum VARCHAR(128),
    team_code VARCHAR(128),
    platform_code VARCHAR(32),
    tags_json TEXT,
    scope VARCHAR(32),
    approval_status VARCHAR(32),
    approved_by VARCHAR(128),
    approved_at TIMESTAMP,
    published_at TIMESTAMP,
    source_ref VARCHAR(128),
    source_path VARCHAR(512),
    lifecycle_status VARCHAR(32),
    publication_status VARCHAR(32),
    published_commit_sha VARCHAR(64),
    published_pr_url VARCHAR(1024),
    last_publish_error TEXT,
    forked_from VARCHAR(255),
    forked_by VARCHAR(128),
    saved_by VARCHAR(128) NOT NULL,
    saved_at TIMESTAMP NOT NULL,
    resource_version BIGINT NOT NULL DEFAULT 0
);
CREATE INDEX idx_subagents_subagent_id ON subagents (subagent_id);
```

Зарегистрировать в `db.changelog-master.yaml` (иначе `Hibernate validate` не стартует).

Отдельная таблица `subagent_files` — **не создаём** (см. решение §3.1).

---

## 6. Тесты

### Добавить (backend)
- `SubagentServiceTest` — CRUD, draft/publish, версии, approve/reject (по образцу `SkillServiceTest`)
- `SubagentControllerTest` — эндпоинты, права доступа
- `SubagentRepositoryImplTest` (если есть аналог для skill)
- `CodingAgentPortSubagentMaterializationTest` — по одному кейсу на агент: правильная
  директория/расширение файла (`.claude/agents/x.md`, `.codex/agents/x.toml` и т.д.),
  `SUBAGENT_NOT_FOUND`, `SUBAGENT_PROVIDER_MISMATCH`, аудит `subagents_materialized`
- `FlowValidatorTest` — `subagent_refs` только для AI-ноды, не для terminal
- `PublicationServiceTest`/`PublicationPrPollServiceTest` — ветка SUBAGENT

### Добавить (frontend)
- `useFlowEditor.test.jsx` — `subagentsCatalog`/`subagentOptions`/`filteredSubagents`
- `NodeEditPanel` тесты — мультиселект subagent_refs, guard на AI-ноду
- `flowValidator.test.js` — валидация subagent_refs

### Обновить
- `RuntimeBaselineSnapshotTest`/`RuntimeRegressionFlowTest` — новый аудит-ключ
  `subagents_materialized` в снапшотах (`./gradlew test -Druntime.snapshot.update=true`)
- `RuntimeApiContractTest` — `prompt_package_built` payload получает `subagent_refs`
- `ArchitectureTest` — новый пакет `domain.catalog.subagent`/`application.catalog.subagent`
  должен пройти те же слоевые правила, что и `skill` (без доп. усилий, если структура зеркальна)

---

## 7. Порядок выполнения

1. **Backend domain+persistence**: `SubagentVersion` + enum'ы, миграция `NNN`, JPA-репозитории.
2. **Backend application+rest**: `SubagentService`, `CatalogContentResolver.resolveSubagentDefinition`,
   `SubagentController` + response-мапперы.
3. **Flow linking**: `NodeModel.subagentRefs`, JSON-схема, `FlowValidator`, `ExecutionTraceBuilder`.
4. **Материализация**: `SubagentFileTarget` util, блок в `CodingAgentPort.materializeWorkspace()`,
   `resolveNodeSubagents`, аудит `subagents_materialized`.
5. **Публикация**: `PublicationEntityType.SUBAGENT`, `PublicationPipeline.publishSubagent`,
   `CatalogYamlWriter.writeSubagentFiles`, `PublicationPrPollService` ветка.
6. **Frontend меню + конструктор**: `AppShell.jsx`, `App.jsx` роуты, `Subagents.jsx`,
   `SubagentEditor.jsx`.
7. **Frontend линковка**: `useFlowEditor.js`, `NodeEditPanel.jsx`, `flowValidator.js`,
   `flowSerializer.js`, отображение в `RunDetailView.jsx`/`NodeDetailPanel.jsx`/`FlowDebugger.jsx`.
8. Полный прогон `./gradlew test` (со снапшот-апдейтом) + `npm test`, ручная проверка (§8).

---

## 8. Ручная проверка (acceptance)

- В меню появляется пункт «Subagents» с отдельной иконкой; каталог открывается, можно создать
  черновик сабагента для каждого из 4 `coding_agent`, сохранить/опубликовать (team и org scope).
- В редакторе Flow на AI-ноде появляется мультиселект «Subagents» (рядом со «Skills»), список
  фильтруется по `coding_agent` флоу и `lifecycle_status = active`; на не-AI-ноде блок не
  показывается / сохранение с `subagent_refs` на не-AI-ноде даёт ошибку валидации.
- Запуск flow с привязанным сабагентом: в рабочем дереве появляется `.{agent}/agents/{id}.md`
  (или `.toml` для codex) с содержимым из каталога; при не совпадающем `coding_agent` —
  `SUBAGENT_PROVIDER_MISMATCH` и нода падает с понятной ошибкой.
- Карантин: после restore рабочего дерева `.{agent}/agents/` не протекает в git-снимок (как и
  `.{agent}/skills/` сейчас).
- Приложение стартует на профиле `postgres` (миграция применилась, `validate` прошёл).

---

## 9. Открытые вопросы (нужно решение заказчика)

**A. Raw-текст vs структурные поля в конструкторе.** Этот план предполагает raw-текст
(§3.1) — минимальный скоуп, зеркалит Skill. Если нужен управляемый UX (отдельные поля
`model`/`tools`/`color`/`maxTurns` с валидацией и генерацией frontmatter на сервере) — это
отдельная, более крупная итерация поверх этого плана.

**B. Нужен ли Subagent как артефакт бенчмарка** (по аналогии с `BenchmarkService.java:653-673`
для skill)? В этом плане — нет, вне скопа; при необходимости добавляется отдельно.

**C. Множественные файлы на сабагент** (аналог `skill_files` для bundled-скриптов/шаблонов).
В этом плане — нет (все три CLI ожидают один файл на агента); если появится потребность —
расширяется по образцу `SkillFileEntity`.

**D. Пересечение номеров миграций** с параллельным планом
`2026-07-06-project-rules-materialization.md` (резервирует `070-073`) — проверить актуальный
`tail` каталога `db/changelog` перед стартом реализации.
