# Кодинг-агенты платформы

> Обзор поддерживаемых кодинг-агентов (OpenCode и аналогичных), как они подключаются, конфигурируются и используются во флоу.

---

## Содержание

- [Что такое кодинг-агент](#что-такое-кодинг-агент)
- [Поддерживаемые агенты](#поддерживаемые-агенты)
- [Как агент конфигурируется](#как-агент-конфигурируется)
- [Как агент используется во флоу](#как-агент-используется-во-флоу)
- [OpenCode — детали](#opencode--детали)
- [Готовые примеры в каталоге](#готовые-примеры-в-каталоге)
- [Как добавить нового агента](#как-добавить-нового-агента)

---

## Что такое кодинг-агент

Кодинг-агент — это внешний **CLI**, который платформа запускает как **subprocess** (`bash -c "..."`) для выполнения AI-нод флоу. Никакого SDK: интеграция идёт через запуск процесса и разбор его stdout.

На каждой AI-ноде платформа:
1. материализует в workspace проекта правила (`<AGENT>.md` + общий `AGENTS.md`) и skills;
2. собирает промпт (`prompt.md`) из инструкции ноды, контекста и feature request;
3. запускает launch-команду агента;
4. парсит stdout (текст ассистента, расход токенов) и валидирует объявленные артефакты.

Все стратегии наследуют абстрактный `CodingAgentPort`
([application/execution/port/out/CodingAgentPort.java](../../backend/src/main/java/ru/hgd/sdlc/application/execution/port/out/CodingAgentPort.java))
и регистрируются бинами в
[bootstrap/PluginAdaptersConfig.java](../../backend/src/main/java/ru/hgd/sdlc/bootstrap/PluginAdaptersConfig.java).
Диспетчеризация — по `Map<String, CodingAgentPort>` с ключом `codingAgent()`.

---

## Поддерживаемые агенты

| Агент | `coding_agent` | CLI (по умолчанию) | Файл правил | Класс стратегии |
|-------|:---:|--------------------|:---:|-----------------|
| **Claude Code** | `claude` | `claude --model {{MODEL}} --dangerously-skip-permissions --output-format stream-json --verbose -p {{PROMPT}}` | `CLAUDE.md` | `ClaudeCodingAgentStrategy` |
| **Codex** | `codex` | `CODEX_MODEL={{MODEL}} codex exec --yolo --json {{PROMPT}}` | `CODEX.md` | `CodexCodingAgentStrategy` |
| **Gigacode** | `gigacode` | `gigacode -p {{PROMPT}} --approval-mode auto-edit --output-format stream-json --include-partial-messages` | `GIGACODE.md` | `GigacodeCodingAgentStrategy` |
| **OpenCode** | `opencode` | `opencode run --model {{MODEL}} --format json --dangerously-skip-permissions {{PROMPT}}` | `OPENCODE.md` | `OpencodeCodingAgentStrategy` |
| **Qwen Coder** | `qwen` | `qwen --model {{MODEL}} --approval-mode yolo --channel CI --output-format stream-json --include-partial-messages {{PROMPT}}` | `QWEN.md` | `QwenCodingAgentStrategy` |

- Стратегии — в [adapters/plugin/agent/](../../backend/src/main/java/ru/hgd/sdlc/adapters/plugin/agent/).
- Имя файла правил выводится автоматически: `codingAgent().toUpperCase() + ".md"`; дополнительно материализуется общий `AGENTS.md`.
- Дефолты команд — в [AgentTemplateLoader](../../backend/src/main/java/ru/hgd/sdlc/application/settings/AgentTemplateLoader.java); все они **переопределяемы в Settings** без пересборки.

---

## Как агент конфигурируется

Через **Settings → Runtime** (значения хранятся в `system_settings`):

| Настройка | Назначение |
|-----------|-----------|
| `Coding agent` | агент по умолчанию; **должен совпадать** с `coding_agent` флоу |
| `Launch command` | команда запуска (плейсхолдеры: `{{PROMPT}}`, `{{PROMPT_FILE}}`, `{{MODEL}}`, `{{PROJECT_ROOT}}`) |
| `Init command` | бутстрап, когда у флоу нет правил (зависит от `rules_policy`) |
| `Rules policy` | `flow_only` \| `project_only` \| `smart` |
| `Agent settings.json` | контент `settings.json`, кладётся в `.<agent>/` workspace |

---

## Как агент используется во флоу

- В YAML флоу — поле `coding_agent` (см. [docs/aidlc/flows/](../aidlc/flows/)).
- Модель задаётся на AI-ноде в поле `model` (формат зависит от агента, напр. `opencode/north-mini-code-free`). Глобального дефолта модели нет — пустое `{{MODEL}}` сломает команду.
- `coding_agent` ноды/флоу **должен совпадать** с runtime-настройкой, иначе прогон падает с `CODING_AGENT_MISMATCH`.
- Skills и rules **привязаны к провайдеру** (`RuleProvider`/`SkillProvider`) и должны быть того же агента, что и флоу.

---

## OpenCode — детали

[OpenCode](https://github.com/anomalyco/opencode) — open-source агент-CLI.

- **Запуск:** `opencode run [message]`; модель `-m/--model provider/model`; структурный вывод `--format json`; авто-апрув `--dangerously-skip-permissions`.
- **Сессии:** `-s/--session <id>` (продолжить конкретную), `-c/--continue` (последнюю).
- **Бесплатные модели** opencode zen (`opencode/north-mini-code-free`, `opencode/deepseek-v4-flash-free` и др.) работают **без авторизации**; платные — через `opencode auth login` или `opencode.json`.
- **Формат stdout (`--format json`):** текст ассистента — событие `type=="text"` → `part.text`; расход токенов — `type=="step_finish"` → `part.tokens{total,input,output,...}`. Под это написаны
  [OpencodeAgentLogParser](../../backend/src/main/java/ru/hgd/sdlc/application/execution/log/OpencodeAgentLogParser.java) и
  [OpencodeTokenUsageParser](../../backend/src/main/java/ru/hgd/sdlc/adapters/plugin/agent/usage/OpencodeTokenUsageParser.java).
- **Правила/init — важно:** `opencode run "/init"` **не генерирует** `AGENTS.md` (создаёт `opencode.json`). Поэтому при `rules_policy=smart` и пустых правилах прогон падает с `RULES_NOT_FOUND_AFTER_INIT`. Правила для OpenCode задавай через `AGENTS.md` в корне проекта **или** `rule_refs` во флоу.
- **Конфиг `opencode.json`** опционален и кладётся в корень проекта (не в `.opencode/`, там только скаффолд плагинов). Платформе он не нужен — модель передаётся флагом `--model`.

---

## Готовые примеры в каталоге

В [docs/aidlc/](../aidlc/) лежат версионированные flow/skill/rule, часть — под конкретного агента:

- **Codex-флоу:** `flows/hgdlc-light-development-flow-codex`, `flows/restore-architecture-codex-flow`.
- **Codex skills/rules:** `skills/hgdlc-implementation-plan-codex`, `skills/hgdlc-code-review-codex`, `rules/java-backend-coding-standards-codex` и др.
- **Claude:** `flows/restore-architecture-claude-code-flow`.

Механизм одинаков для всех агентов — отличаются только CLI-команда, файл правил и провайдер skills/rules.

---

## Как добавить нового агента

Минимальный набор изменений (на примере уже добавленного OpenCode):

1. **Стратегия** `adapters/plugin/agent/<Name>CodingAgentStrategy.java` — `codingAgent()` + `appendSessionCommand()`.
2. **Бин** в `bootstrap/PluginAdaptersConfig.java`.
3. **Парсеры:** log-parser в `application/execution/log/` (проводка в `NodeLogService`) и token-parser `@Component` в `adapters/plugin/agent/usage/`.
4. **Allowlist'ы:** enum'ы `RuleProvider`/`SkillProvider`, switch в `AgentWorkspaceQuarantineService`, guard в `RunWorkspaceBootstrap`.
5. **Дефолты** в `AgentTemplateLoader` + ресурсы `runtime/agent-settings-json/<agent>.settings.json`, `rule-templates/<agent>.md`, `skill-templates/<agent>.md`.
6. **Деплой:** установка CLI в `deploy/backend.Dockerfile`, проверка в `deploy/backend-entrypoint.sh`.
7. **Фронт:** агент в дропдаунах Flow/Skill/Rule/Settings.

Существующие классы менять не нужно — новый бин подхватывается автоматически через `Map<String, CodingAgentPort>`.
