# Спецификация: Инициализация workspace + материализация Rules/Skills между нодами

## 1. Цель

Реализовать детерминированный механизм:

1. Подготовка project workspace выполняется один раз перед началом run.
2. На входе в каждую AI-ноду правила (`AGENT.md`/`<AGENT>.md`) и скиллы материализуются по единым правилам.
3. Материализация между нодами должна быть предсказуемой: flow-level rules выбираются по `rules_policy`, skill-набор всегда пересобирается под текущую ноду.

## 2. Термины

1. **Project workspace**: `.../runs/<runId>/project`, рабочее дерево git для выполнения run.
2. **Run scope**: `.../runs/<runId>/run`, служебные runtime-артефакты (`context`, `nodes`, `logs`).
3. **Rules source**:
   1. `flow` — runtime пишет `<AGENT>.md` из `flow.rule_refs`.
   2. `project` — используются проектные `AGENT.md`/`<AGENT>.md`, runtime их не перезаписывает.
   3. `init` — выполняется `agent_init_command`, затем проверяется появление rules-файлов.
   4. `none` — rules-файлы не создаются и не найдены (допустимо только для `flow_only`/`project_only`).
4. **Skills root**: `.<agent>/skills` внутри project workspace.

## 3. Хранение

1. Project checkout:
   `.../runs/<runId>/project/.git`
2. Runtime служебные директории:
   1. `.../runs/<runId>/run/context`
   2. `.../runs/<runId>/run/nodes`
   3. `.../runs/<runId>/run/logs`
3. Materialized rules:
   `<projectRoot>/<AGENT>.md` (например `QWEN.md`, `CLAUDE.md`, `GIGACODE.md`)
4. Materialized skills:
   `<projectRoot>/.<agent>/skills/<skillCanonicalName>/...`

## 4. Алгоритм выполнения

### 4.1 Инициализация project workspace (один раз на run)

1. Создать `runWorkspaceRoot`, `projectRoot`, `runScopeRoot`.
2. Если `projectRoot/.git` отсутствует:
   1. Выполнить checkout репозитория/ветки проекта.
3. Создать `run/context`, `run/nodes`, `run/logs`.
4. Записать `context-manifest.json`.

### 4.2 Вход в AI-ноду: rules materialization

1. Подготовить `.<agent>` и `.<agent>/skills`.
2. Разрешить flow rules из `flow.rule_refs` (с валидацией провайдера).
3. Выбрать источник rules по `rules_policy`:
   1. `flow_only`:
      1. если flow rules есть -> `rules_source=flow`, записать `<AGENT>.md`;
      2. если flow rules нет -> `rules_source=none`, ничего не писать.
   2. `project_only`:
      1. если найден `AGENT.md` или `<AGENT>.md` -> `rules_source=project`;
      2. иначе `rules_source=none`.
   3. `smart`:
      1. если flow rules есть -> `rules_source=flow`, записать `<AGENT>.md`;
      2. иначе если найден `AGENT.md` или `<AGENT>.md` -> `rules_source=project`;
      3. иначе `rules_source=init`, выполнить `agent_init_command`, затем проверить наличие `AGENT.md` или `<AGENT>.md`;
      4. если после init files не появились -> завершить ноду ошибкой `RULES_NOT_FOUND_AFTER_INIT`.
4. Зафиксировать выбранный `rules_source` для выполнения текущей ноды.

### 4.3 Вход в AI-ноду: skills materialization

1. Полностью очистить содержимое `.<agent>/skills`.
2. Разрешить `node.skill_refs` (с валидацией провайдера).
3. Для каждого скилла:
   1. создать `.<agent>/skills/<canonicalName>`;
   2. если есть package-файлы в БД -> записать каждый файл по его path;
   3. если package-файлов нет -> создать `SKILL.md` из skill markdown.
4. Зафиксировать итоговый набор materialized skills для текущей ноды.

## 5. Поведение между нодами

### 5.1 Rules (flow-level)

1. Rules переоцениваются на каждом входе в AI-ноду.
2. Для `flow` источника `<AGENT>.md` перезаписывается runtime-контентом flow rules.
3. Для `project` источника runtime не пишет rules-файл.
4. Для `init` источника runtime сначала выполняет init, затем запускает агента только при наличии rules-файлов.

### 5.2 Skills (node-level)

1. Набор skills всегда пересобирается с нуля на входе в AI-ноду.
2. Skills из предыдущей ноды не сохраняются автоматически.
3. На следующей ноде остаются только skills, явно перечисленные в `node.skill_refs`.

## 6. Кейс: `AI1 -> AI2`

### 6.1 `rules_policy=smart`, у flow есть `rule_refs`

1. `AI1`: `rules_source=flow`, пишется `<AGENT>.md`; skills собираются из `AI1.skill_refs`.
2. `AI2`: снова `rules_source=flow`, `<AGENT>.md` обновляется; skills пересобираются уже из `AI2.skill_refs`.

### 6.2 `rules_policy=smart`, у flow нет `rule_refs`

1. Если в проекте есть `AGENT.md`/`<AGENT>.md`: `AI1` и `AI2` используют `rules_source=project`, без runtime-перезаписи rules.
2. Если проектных rules нет: на входе в AI-ноду выполняется init; при отсутствии files после init нода завершается ошибкой `RULES_NOT_FOUND_AFTER_INIT`.

## 7. Ограничения и инварианты

1. Материализация rules/skills выполняется только для AI-нод.
2. Skills всегда materialize-per-node и не протекают между нодами без явных `skill_refs`.
3. `smart` гарантирует порядок fallback: `flow -> project -> init -> fail`.
4. Ошибка после init должна быть однозначной и диагностируемой (`RULES_NOT_FOUND_AFTER_INIT`).
