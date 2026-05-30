---
version: "1.0"
last_updated: 2026-05-31
---

# Дизайн: Workspace Initialization (Инициализация рабочего пространства)

## Обзор

Инициализация рабочего пространства выполняется один раз для запуска в `WorkspaceInitService`. Материализация правил и навыков выполняется при каждом входе в AI-ноду внутри стратегии агента (`QwenCodingAgentStrategy`, `ClaudeCodingAgentStrategy` и т.д.). Файловые операции опосредованы `WorkspacePort` для соблюдения гексагональных границ.

---

## Ключевые классы

| Класс | Ответственность |
|-------|----------------|
| `WorkspaceInitService` | Единовременная настройка рабочего пространства: checkout, создание директорий, манифест контекста |
| `QwenCodingAgentStrategy` | `materializeWorkspace()` — записывает `QWEN.md` + навыки |
| `ClaudeCodingAgentStrategy` | `materializeWorkspace()` — записывает `CLAUDE.md` + навыки |
| `GigacodeCodingAgentStrategy` | `materializeWorkspace()` — записывает `GIGACODE.md` + навыки |
| `WorkspacePort` | Интерфейс: `writeFile`, `readFile`, `fileExists`, `resolveProjectRoot` и др. |
| `DefaultWorkspaceAdapter` | NIO-реализация `WorkspacePort` |

---

## Структура директорий

```
<workspaceRoot>/
└── runs/
    └── <runId>/
        ├── project/                  ← Рабочее пространство проекта (git checkout)
        │   ├── .git/
        │   ├── <AGENT>.md            ← Материализованные правила (например, QWEN.md, CLAUDE.md)
        │   ├── .<agent>/
        │   │   └── skills/
        │   │       └── <canonicalName>/
        │   │           └── SKILL.md  (или файлы пакета)
        │   └── <исходный код проекта>
        └── run/                      ← Артефакты области запуска
            ├── context/              ← context-manifest.json, файлы контекста выполнения
            ├── nodes/
            │   └── <nodeId>/
            │       └── attempt-<n>/  ← step-summary.json, логи агента
            └── logs/
```

---

## Алгоритм инициализации рабочего пространства

```
WorkspaceInitService.initWorkspace(runId, projectId, targetBranch):

1. Разрешить пути:
   runWorkspaceRoot = <workspaceRoot>/runs/<runId>
   projectRoot      = runWorkspaceRoot/project
   runScopeRoot     = runWorkspaceRoot/run

2. Если projectRoot/.git не существует:
   git clone <projectRepoUrl> projectRoot
   git checkout <targetBranch>

3. Создать директории:
   runScopeRoot/context
   runScopeRoot/nodes
   runScopeRoot/logs

4. Записать context-manifest.json в runScopeRoot/context
```

---

## Алгоритм материализации правил

```
materializeRules(projectRoot, flowModel, rulesPolicy):

1. Подготовить директорию .<agent>/

2. Разрешить правила flow из flow.rule_refs (проверить совместимость провайдера)

3. Применить rules_policy:

   flow_only:
     если правила flow существуют → записать <AGENT>.md из объединённого содержимого правил
                                      rules_source = "flow"
     иначе                         → rules_source = "none"  (файл не записывается)

   project_only:
     если <AGENT>.md или AGENT.md существует в projectRoot
                          → rules_source = "project"  (без записи)
     иначе                → rules_source = "none"

   smart:
     если правила flow существуют → записать <AGENT>.md; rules_source = "flow"
     иначе если <AGENT>.md или AGENT.md существует → rules_source = "project"
     иначе:
       выполнить agent_init_command (блокирующий вызов)
       если <AGENT>.md или AGENT.md теперь существует → rules_source = "init"
       иначе → завершить ноду с RULES_NOT_FOUND_AFTER_INIT

4. Аудит: rules_materialized (со значением rules_source)
```

Имя файла правил по агенту:

| Агент | Файл правил |
|-------|-----------|
| Qwen | `QWEN.md` |
| Claude | `CLAUDE.md` |
| Gigacode | `GIGACODE.md` |
| Codex | `CODEX.md` |

---

## Алгоритм материализации навыков

```
materializeSkills(projectRoot, nodeModel):

1. Полностью очистить директорию .<agent>/skills/

2. Разрешить node.skill_refs (проверить совместимость провайдера)

3. Для каждого навыка:
   a. Создать .<agent>/skills/<canonicalName>/
   b. Если у навыка есть файлы пакета в БД:
        записать каждый файл по его объявленному относительному пути
   c. Иначе:
        записать SKILL.md из markdown-содержимого навыка

4. Аудит: skills_materialized (со списком канонических имён)
```

---

## Проектные решения

### Решение: Навыки полностью пересоздаются для каждой ноды, без инкрементального diff
**Выбор:** Полностью очищать директорию навыков и записывать с нуля при каждом входе в AI-ноду.  
**Обоснование:** Инкрементальный diff (добавить отсутствующие, удалить устаревшие) потребовал бы отслеживания того, какие навыки присутствовали в предыдущей ноде — дополнительное состояние, которое может устареть при доработке. Чистая пересборка всегда корректна, а файлы навыков малы (Markdown), поэтому затраты на I/O пренебрежимы.  
**Альтернативы:** Diff и патч — отклонено из-за добавленной сложности и риска управления состоянием.

### Решение: Файл правил перезаписывается при каждом входе из источника flow
**Выбор:** Для `rules_source = flow` `<AGENT>.md` всегда перезаписывается, даже если содержимое не изменилось.  
**Обоснование:** Содержимое правил могло измениться между входами в ноды, если бы снимок flow был обновлён (маловероятно на практике, но возможно при горячей перезагрузке или draft-flow). Всегда перезаписывая, гарантируем, что агент получает текущее содержимое без проверки устаревания.  
**Альтернативы:** Записывать только если содержимое изменилось (сравнение контрольных сумм) — отклонено, так как выгода минимальна и вводит источник путаницы.

### Решение: Политика `smart` использует `agent_init_command` как fallback перед ошибкой
**Выбор:** Выполнять настроенную shell-команду для начальной загрузки конфигурации агента перед объявлением сбоя.  
**Обоснование:** Некоторые агенты (например, Qwen Code) требуют шага инициализации при первом запуске, создающего их конфигурационный файл. Без этого fallback эти агенты не могли бы использоваться с проектами, которые их предварительно не настраивали. Источник `init` делает путь начальной загрузки явным и проверяемым.  
**Альтернативы:** Всегда требовать предсуществующей конфигурации проекта (поведение `project_only`) — отклонено, так как нарушает онбординг агента для новых проектов.
