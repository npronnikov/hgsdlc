# План реализации

## Краткое резюме
Переделываем project rules из режима `PROJECT_DEFINED` / `REPO_DEFINED` в единую модель bootstrap-шаблона. Пользователь редактирует только верхнюю часть runtime rules file, а обязательная секция со ссылками на repository rules генерируется системой для выбранных репозиториев конкретного run. План состоит из 8 шагов; основной риск — не сломать подготовку workspace и совместимость API/БД при удалении старой policy-колонки.

## Архитектурные решения
- **Один редактируемый шаблон вместо режимов**: `rules_markdown` становится bootstrap template, но в коде и БД переименовывается в `rules_bootstrap_markdown`, чтобы старая семантика не осталась в схеме.
- **Policy удаляется полностью**: `rules_materialization_policy` больше не участвует в домене, REST, UI и runtime; БД-колонка удаляется отдельной Liquibase-миграцией.
- **Runtime всегда создает root bootstrap file**: в `{runRoot}/{agentRulesFile}` пишется пользовательский bootstrap template плюс системная секция repository rules.
- **Repository rules section универсальная**: она перечисляет все поддерживаемые rule-файлы (`AGENTS.md`, `CLAUDE.md`, `QWEN.md`, `GIGACODE.md`) для каждого selected repository, а не зависит от coding agent. От coding agent зависит только имя root-файла.
- **Preview в UI использует проектный каталог репозиториев**: в реальном run секция строится только по selected repositories, а на странице настроек показывается preview по доступным repositories проекта с явной подсказкой.

---

## Шаги реализации

### Шаг 1 — Миграция БД и чистка доменной модели (medium)
**Цель**: убрать старую policy-модель из схемы и переименовать хранимый markdown под новую семантику.

**Файлы**:
- `backend/src/main/resources/db/changelog/077-project-rules-bootstrap.sql` — добавить migration:
  - rename `projects.rules_markdown` -> `projects.rules_bootstrap_markdown`;
  - drop `projects.rules_materialization_policy`.
- `backend/src/main/resources/db/changelog/db.changelog-master.yaml` — подключить `077-project-rules-bootstrap.sql`.
- `backend/src/main/java/ru/hgd/sdlc/domain/project/Project.java` — заменить `rulesMarkdown` на `rulesBootstrapMarkdown`, удалить `rulesMaterializationPolicy`.
- `backend/src/main/java/ru/hgd/sdlc/domain/project/ProjectRulesMaterializationPolicy.java` — удалить файл.
- `backend/src/main/java/ru/hgd/sdlc/application/project/result/ProjectResult.java` — заменить поле результата на `rulesBootstrapMarkdown`.
- `backend/src/main/java/ru/hgd/sdlc/application/project/command/UpdateProjectRulesCommand.java` — заменить `rulesMarkdown` на `rulesBootstrapMarkdown`, удалить policy.

**Детали реализации**:
```sql
-- liquibase formatted sql

-- changeset project:077-01
alter table projects rename column rules_markdown to rules_bootstrap_markdown;

-- changeset project:077-02
alter table projects drop column if exists rules_materialization_policy;
```

Если тестовая БД или повторный bootstrap требуют idempotency для rename, использовать precondition-совместимый подход или SQL, который поддерживают текущие Postgres/H2 профили.

**Зависит от**: нет зависимостей.

**Проверка**:
- `cd backend && ./gradlew compileJava` — после обновления всех ссылок проект компилируется.
- `rg "rules_materialization_policy|ProjectRulesMaterializationPolicy|rulesMarkdown" backend/src/main/java` — не находит runtime/domain ссылок.

---

### Шаг 2 — REST API project rules под bootstrap template (medium)
**Цель**: API должен возвращать и сохранять только редактируемый bootstrap template, а также данные для UI preview.

**Файлы**:
- `backend/src/main/java/ru/hgd/sdlc/adapters/rest/project/ProjectRulesUpdateRequest.java` — заменить JSON поле на `rules_bootstrap_markdown`, удалить `rules_materialization_policy`.
- `backend/src/main/java/ru/hgd/sdlc/adapters/rest/project/ProjectRestMapper.java` — обновить `toUpdateProjectRulesCommand` и `ProjectRulesResponse`.
- `backend/src/main/java/ru/hgd/sdlc/application/project/ProjectService.java` — `create` выставляет `rulesBootstrapMarkdown = null`; `updateRules` сохраняет только markdown; generic update не трогает bootstrap.
- `backend/src/main/java/ru/hgd/sdlc/application/project/result/ProjectRepositoryResult.java` — использовать существующий result без изменений, если достаточно alias/url/branch.
- `backend/src/main/java/ru/hgd/sdlc/adapters/rest/project/ProjectController.java` — оставить route `/projects/{projectId}/rules`, но response расширить repository metadata.

**Детали реализации**:
```java
public record ProjectRulesResponse(
    @JsonProperty("id") UUID id,
    @JsonProperty("rules_bootstrap_markdown") String rulesBootstrapMarkdown,
    @JsonProperty("project_type") String projectType,
    @JsonProperty("repositories") List<ProjectRepositoryResponse> repositories,
    @JsonProperty("resource_version") long resourceVersion
) {}
```

`project_type` вычислять как:
- `MONOREPO`, если доступен только `main`;
- `MULTIREPO`, если repositories больше одного.

**Зависит от**: Шаг 1.

**Проверка**:
- Обновить `ProjectControllerTest`:
  - PATCH принимает `rules_bootstrap_markdown`;
  - response не содержит `rules_materialization_policy`;
  - response содержит `project_type` и `repositories`.
- `cd backend && ./gradlew test --tests "ru.hgd.sdlc.adapters.rest.project.ProjectControllerTest"`.

---

### Шаг 3 — Генератор системной repository rules section (medium)
**Цель**: вынести сборку неизменяемой секции в отдельный тестируемый компонент, чтобы UI preview и runtime использовали одинаковую логику или одинаковый формат.

**Файлы**:
- `backend/src/main/java/ru/hgd/sdlc/application/execution/support/RepositoryRulesBootstrapSection.java` — новый helper/service.
- `backend/src/test/java/ru/hgd/sdlc/application/execution/support/RepositoryRulesBootstrapSectionTest.java` — unit tests.

**Детали реализации**:
```java
public final class RepositoryRulesBootstrapSection {
    public static final List<String> UNIVERSAL_RULE_FILES = List.of(
        "AGENTS.md", "CLAUDE.md", "QWEN.md", "GIGACODE.md"
    );

    public String render(List<String> aliases) {
        // stable order, trim, skip blanks, output markdown section
    }
}
```

Expected output:
```markdown
## Repository rules

Before editing code, inspect the repository rule files listed below when they exist.
Follow files that are relevant to your coding agent. If multiple files apply, prefer the file matching your agent, and treat AGENTS.md as shared/default guidance.

Use repository rules if they exist:

- main:
  - main/AGENTS.md
  - main/CLAUDE.md
  - main/QWEN.md
  - main/GIGACODE.md
```

**Зависит от**: нет жесткой зависимости, но удобнее после Шага 1.

**Проверка**:
- Unit tests на mono, multi, пустой список, стабильный порядок.
- `cd backend && ./gradlew test --tests "ru.hgd.sdlc.application.execution.support.RepositoryRulesBootstrapSectionTest"`.

---

### Шаг 4 — Runtime bootstrap file вместо project-defined materialization (high)
**Цель**: заменить текущее `materializeProjectRules` на создание итогового root `{agent}.md` для каждого run.

**Файлы**:
- `backend/src/main/java/ru/hgd/sdlc/application/execution/support/RunWorkspaceBootstrap.java` — заменить `materializeProjectRules(...)` на `materializeBootstrapRules(...)`.
- `backend/src/main/java/ru/hgd/sdlc/application/execution/support/AgentRulesFile.java` — оставить как источник имени root-файла по coding agent.
- `backend/src/test/java/ru/hgd/sdlc/runtime/application/RunWorkspaceBootstrapTest.java` — обновить и расширить тесты.

**Детали реализации**:
```java
private void materializeBootstrapRules(
    RunEntity run,
    Project project,
    Path runWorkspaceRoot,
    List<RunRepositoryWorkspace> repositories
) {
    String codingAgent = resolveRunCodingAgent(run);
    String userTemplate = project == null ? null : project.getRulesBootstrapMarkdown();
    String generatedSection = repositoryRulesBootstrapSection.render(
        repositories.stream().map(RunRepositoryWorkspace::alias).toList()
    );
    String content = composeRuntimeRules(userTemplate, generatedSection);
    Path rulesPath = runWorkspaceRoot.resolve(AgentRulesFile.forAgent(codingAgent));
    workspaceFs.writeFile(rulesPath, content.getBytes(StandardCharsets.UTF_8));
}
```

Композиция:
```markdown
# HGSDLC Runtime Rules

<rules_bootstrap_markdown if nonblank>

<generated repository rules section>
```

Audit event переименовать с `project_rules_materialized` на `bootstrap_rules_materialized` и писать:
- `coding_agent`;
- `path`;
- `repositories`;
- `user_template_present`.

**Зависит от**: Шаги 1 и 3.

**Проверка**:
- Monorepo run всегда получает root `QWEN.md`/`AGENTS.md` даже при пустом template.
- Multirepo run получает секцию только по selected repositories from `repositoriesForRun(run)`.
- Старое поведение `PROJECT_DEFINED` больше не заменяет repo-local rules file.
- `cd backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.application.RunWorkspaceBootstrapTest"`.

---

### Шаг 5 — Frontend: страница rules из двух секций без режимов (medium)
**Цель**: убрать selector policy и показать editable template + immutable generated preview.

**Файлы**:
- `frontend/src/pages/ProjectRules.jsx` — удалить `MATERIALIZATION_OPTIONS`, состояние policy и кнопки выбора режима.
- `frontend/src/pages/ProjectRules.test.jsx` — переписать тесты под новую модель.
- `frontend/src/pages/ProjectSettings.test.jsx` — обновить mock `/projects/:id/rules`.
- `frontend/src/styles.css` — переиспользовать текущие классы или добавить read-only preview styles без вложенных card-in-card.

**Детали реализации**:
UI layout:
```text
Project type: Monorepo | Multirepo
Runtime rules file: created for the selected coding agent

[Editable] Bootstrap template
[Read-only] Generated repository rules section
```

State:
```js
const [rulesBootstrapMarkdown, setRulesBootstrapMarkdown] = useState('');
const [repositories, setRepositories] = useState([]);
const [projectType, setProjectType] = useState('MONOREPO');
```

PATCH body:
```js
{
  rules_bootstrap_markdown: rulesBootstrapMarkdown,
  resource_version: resourceVersion,
}
```

Preview generator on frontend should mirror backend text exactly, or consume backend-rendered preview if added to response. Preferred simple version: backend returns `generated_repository_rules_markdown`, frontend displays it read-only. This avoids duplicated markdown formatting.

**Зависит от**: Шаг 2. If backend returns rendered preview, also depends on Шаг 3.

**Проверка**:
- No “Materialization policy”, “Repo defined”, “Project defined” in DOM.
- Editor saves `rules_bootstrap_markdown`.
- Read-only preview contains all repository aliases returned by API.
- `cd frontend && npm run build`.

---

### Шаг 6 — Project rules templates become bootstrap templates (low)
**Цель**: template loading should no longer imply agent-specific repo rules replacement.

**Файлы**:
- `backend/src/main/java/ru/hgd/sdlc/application/project/ProjectRulesTemplateService.java` — update template copy to describe bootstrap instructions, not materialized repo rules.
- `backend/src/test/java/ru/hgd/sdlc/application/project/ProjectRulesTemplateServiceTest.java` — update if present; otherwise add focused unit test if service has nontrivial behavior.
- `frontend/src/pages/ProjectRules.jsx` — rename dropdown labels from “rules template” to “bootstrap template” if keeping provider templates.

**Детали реализации**:
Provider-specific templates can stay for convenience, but they should produce optional guidance only. The system repository section is not part of saved template and is always appended by runtime.

**Зависит от**: Шаг 5.

**Проверка**:
- Loading a template changes only editable markdown.
- Preview section remains unchanged and read-only.

---

### Шаг 7 — Удалить остатки старой policy-модели и обновить документацию (medium)
**Цель**: убрать старые термины из кода, тестов и onboarding/plans, чтобы новая модель была однозначной.

**Файлы**:
- `docs/onboarding/developer-onboarding.md` — заменить описание `PROJECT_DEFINED` / `REPO_DEFINED` на bootstrap template + generated repository section.
- `docs/plans/2026-07-06-project-rules-materialization.md` — пометить как superseded или обновить ключевые решения.
- `backend/src/test/java/**` — удалить imports/assertions старого enum.
- `frontend/src/**/*.test.*` — удалить ожидания старых API fields.

**Детали реализации**:
Финальный grep должен быть чистым по runtime/API:
```text
rg "PROJECT_DEFINED|REPO_DEFINED|rules_materialization_policy|ProjectRulesMaterializationPolicy"
```

Допустимы только historical docs, если явно помечены as superseded. Лучше убрать из активной документации полностью.

**Зависит от**: Шаги 1-6.

**Проверка**:
- `rg "Materialization policy|Project defined|Repo defined" frontend/src backend/src/main/java` — нет активных UI/runtime совпадений.
- Docs describe final model.

---

### Шаг 8 — Полная проверка и регрессии (medium)
**Цель**: подтвердить, что backend, frontend и runtime workspace поведение согласованы.

**Файлы**:
- Изменений нет, только проверка.

**Проверка**:
- `cd backend && ./gradlew test`
- `cd frontend && npm run build`
- Ручной smoke:
  - открыть `#/projects/:id/settings`;
  - убедиться, что rules page показывает project type;
  - сохранить bootstrap template;
  - запустить run с одним repo: root `{agent}.md` содержит `main`;
  - запустить run с несколькими selected repos: root `{agent}.md` содержит только selected aliases.

**Зависит от**: Шаги 1-7.

---

## Риски и способы их снижения

| Риск | Вероятность | Воздействие | Способ снижения |
|------|-------------|-------------|-----------------|
| Liquibase rename column ломается на тестовой БД | medium | high | Проверить поддержку H2/Postgres; при необходимости использовать conditional migration или add-copy-drop вместо rename |
| Старые API clients отправляют `rules_markdown` / `rules_materialization_policy` | medium | medium | Если нужна мягкая совместимость, временно принимать legacy `rules_markdown` как alias в request, но не возвращать policy |
| Runtime перестанет создавать rules file при пустом user template | medium | high | Тестом закрепить: root file создается всегда, потому что generated repository section обязательна |
| Preview в UI расходится с runtime section | medium | medium | Предпочтительно возвращать `generated_repository_rules_markdown` из backend `/rules` response |
| Multirepo preview показывает все repos проекта, а run использует selected repos | high | low | Явная подсказка в UI и runtime test на selected repositories |
| Агент не читает repo-local files несмотря на bootstrap | medium | medium | Bootstrap text сделать императивным: “Before editing code, inspect…”; root file создается в файле, который агент точно читает |

## Критические точки

- Миграция `rules_markdown` -> `rules_bootstrap_markdown`: если сделать неаккуратно, потеряем существующие правила проектов.
- `RunWorkspaceBootstrap`: должен использовать `repositoriesForRun(run)`, а не все repositories проекта, иначе нарушится требование “только выбранные репозитории под конкретный запуск”.
- UI/API contract: frontend должен перестать отправлять policy в тот же PR, где backend удаляет поле.

## Итоговые критерии готовности

- [ ] `cd backend && ./gradlew test` — все backend тесты проходят.
- [ ] `cd frontend && npm run build` — production build проходит.
- [ ] В БД больше нет `projects.rules_materialization_policy`.
- [ ] В домене больше нет `ProjectRulesMaterializationPolicy`.
- [ ] Страница project rules не показывает режимы `Project defined` / `Repo defined`.
- [ ] Страница project rules показывает editable bootstrap template и read-only generated repository rules section.
- [ ] Runtime всегда создает root `{agent}.md` для выбранного coding agent.
- [ ] Generated repository rules section содержит только repositories, выбранные для конкретного run.
- [ ] Existing project markdown сохранен миграцией как `rules_bootstrap_markdown`.
