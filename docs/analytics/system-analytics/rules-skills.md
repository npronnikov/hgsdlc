# Функциональность: Rules и Skills — каталог инструкций для агента

## Что это

### Rules (Правила)

Rule — набор глобальных инструкций и ограничений, которые включаются в системный промпт агента для каждого Run, использующего этот Flow. Задаёт «как работать»: стиль кода, запрещённые паттерны, требования к документации. Ссылается в Flow через `rule_refs`.

### Skills (Скиллы)

Skill — набор инструкций, описывающих конкретную технику или возможность. Подключается к конкретной ai-ноде через `skill_refs`. Skill может содержать несколько файлов (markdown + дополнительные ресурсы). Задаёт «что именно делать» на конкретном шаге.

## Пользовательские сценарии

### Создание и редактирование

- `RuleEditor.jsx` / `SkillEditor.jsx` — WYSIWYG-редактор с markdown-превью
- Пользователь задаёт name, canonical_name, description, контент (Markdown)
- Skill дополнительно: coding_agent, tags, scope, skill_kind, team_code
- При сохранении создаётся новая версия (immutable) — предыдущие версии не перезаписываются

### Публикация в каталог

1. Пользователь нажимает "Опубликовать" в редакторе
2. Создаётся `PublicationRequest` со статусом PENDING_APPROVAL
3. Апруверы (TECH_APPROVER) видят запрос в `PublicationQueue.jsx`
4. При накоплении нужного числа апрувов (`required_approvals`) запускается `PublicationJob`
5. Job создаёт ветку в каталог-репозитории, коммитит контент, создаёт PR
6. Статус skill.publication_status / rule.publication_status обновляется: PUBLISHED / FAILED

### Просмотр каталога

- `Skills.jsx` / `Rules.jsx` — список с фильтрацией по статусу, тегам, кодинг-агенту
- Отображаются lifecycle_status (ACTIVE, DEPRECATED, ARCHIVED) и publication_status
- Fork: создание производной версии скилла/правила для кастомизации

## Версионирование и lifecycle

| lifecycle_status | Описание |
|---|---|
| ACTIVE | Текущая рабочая версия, используется в Run |
| DEPRECATED | Устаревшая, но ещё доступна |
| ARCHIVED | Недоступна для новых Run |

| status (SkillStatus / RuleStatus) | Описание |
|---|---|
| DRAFT | Черновик, не опубликован в каталог |
| PUBLISHED | Опубликован в внешний git-репозиторий |

## Структура Skill

Skill хранит:
- **skill_markdown** — основной markdown-контент (SKILL.md или основной файл)
- **SkillFileEntity** — дополнительные файлы скилла (конфиги, примеры)
- **coding_agent** (SkillProvider: CLAUDE, QWEN, GIGACODE) — для какого агента предназначен
- **tags** — теги для поиска и фильтрации
- **forked_from** — canonical_name родительского скилла при форке

## Materialization (материализация в workspace)

Перед запуском ai-ноды `CodingAgentStrategy.materializeWorkspace()`:
1. Создаёт директорию `.<agent>/skills/<canonical_name>/` в workspace
2. Если у скилла есть SkillFile-записи — записывает каждый файл по своему пути
3. Если нет SkillFile-записей — записывает `SKILL.md` с skill_markdown
4. Rules записываются в `<AGENT_NAME>.md` (CLAUDE.md, QWEN.md) в корне workspace

## Package (Skill Package)

`SkillPackageService` формирует packaged-версию скилла для распространения. Версия пакета хранится в БД и используется для верификации checksums при загрузке из каталога.

## Бизнес-правила

- `canonical_name` уникален в таблице skills (unique index) — нельзя создать два скилла с одинаковым именем
- После публикации (PUBLISHED) контент **immutable** — изменение требует создания новой версии
- При материализации workspace старые скиллы в `skills/` удаляются (`deleteDirectoryContents`) — только актуальные скиллы из ноды
- `catalog.verify_checksum=true` в настройках включает проверку контрольной суммы при загрузке из git-каталога
- `rules_policy` для кодинг-агента: `smart` (дефолт) использует `flow.rule_refs`, иначе проектные `AGENT.md`/`<AGENT>.md`, иначе запускает `init`; `flow_only` использует только `flow.rule_refs`; `project_only` использует только проектные `AGENT.md`/`<AGENT>.md`

## Связи с другими функциями

- **Flow** — ссылается на Rules через `rule_refs` и на Skills через `skill_refs` на ai-нодах
- **Runtime** — при выполнении ai-ноды материализует скиллы и правила в workspace
- **Benchmark** — BenchmarkCase может содержать ссылку на конкретный Skill или Rule для сравнения двух версий
- **Publication** — Rule и Skill участвуют в одном и том же publication pipeline через `PublicationService`
