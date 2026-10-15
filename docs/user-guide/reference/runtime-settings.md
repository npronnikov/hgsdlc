# Runtime settings

Runtime settings влияют на все новые запуски. Изменяйте их `ADMIN` или `FLOW_CONFIGURATOR` после проверки на тестовом проекте; MCP settings доступны только `ADMIN`.

## Агент и workspace

| Настройка | Назначение |
|---|---|
| `workspace_root` | Корень временных каталогов Run |
| `coding_agent` | Агент по умолчанию |
| `default_coding_model` | Модель по умолчанию |
| `agent_launch_command` | ACP-команда запуска; поддерживает model placeholder |
| `agent_settings_json` | Настройки, материализуемые в workspace |
| `agent_settings_json_enabled` | Включает materialization settings |
| `agent_login_shell_enabled` | Запуск через login shell |
| `allow_parallel_runs` | Разрешает параллельные Run проекта |
| `prompt_language` | Язык runtime prompt |

Стандартные пути settings: `.qwen/settings.json`, `.claude/settings.json`, `.gigacode/settings.json`, `.codex/settings.json`; для OpenCode — `opencode.json`.

## Таймауты и процессы

- `ai_timeout_seconds` — предел AI-ноды.
- `acp_idle_timeout_seconds` — простой ACP во время обычной ноды.
- `acp_gate_idle_timeout_seconds` — простой ACP в gate/takeover.
- `acp_max_live_processes` — предел ACP-процессов.
- `assistant_max_sessions` и `assistant_turn_timeout_seconds` — лимиты встроенного Assistant.

Увеличение timeout маскирует проблему только тогда, когда операция действительно долгая. При зависании сначала изучите Node log и состояние ACP processes.

## Диск и очистка

- `disk_min_free_gb` — порог свободного места; `0` отключает проверку.
- `workspace_retention_days_terminal` — хранение workspace завершенных Run.
- `workspace_retention_days_active` — хранение остальных Run.
- `workspace_cleanup_cron` — Spring cron автоматической очистки.

Метаданные `.hgsdlc` сохраняются. После удаления workspace нельзя retry отдельную ноду или продолжить gate; нужен новый запуск Flow.

## Каталог и Git

Отдельно задаются catalog repo URL, default branch, checksum verification, publication mode, SCM provider, локальные Git name/email и при необходимости SSH certificate/key. Секреты не экспортируйте в документацию или Flow.

## Значения по умолчанию агента

| Агент | Launch command |
|---|---|
| Qwen | `qwen mcp approve --all && qwen --acp` |
| Claude | `npx -y @agentclientprotocol/claude-agent-acp` |
| GigaCode | `gigacode mcp approve --all && gigacode --acp` |
| Codex | `npx -y @agentclientprotocol/codex-acp` |
| OpenCode | `opencode acp` |

CLI должен быть установлен и авторизован в той среде, где работает backend.

Настройки агентов задаются в `backend/src/main/resources/application.yml`, в секции
`runtime.agent-descriptors`: команда запуска находится в `launch-command` соответствующего агента,
рядом с названием агента, путями и форматом definition subagent. Их можно переопределить внешней конфигурацией Spring Boot.
Агент по умолчанию помечается `default: true` внутри его дескриптора (изначально `qwen`).
Отсутствующий флаг означает `false`. Ровно один дескриптор должен иметь `default: true`;
при отсутствии или нескольких таких флагах backend отклоняет конфигурацию при старте.
Отдельный параметр `runtime.default-coding-agent` больше не используется.
Frontend получает справочник через `GET /api/settings/coding-agents` и использует
возможности MCP preview и форматы редактора, определённые backend, без локальных списков агентов.
Сохранённый выбор агента в `Settings → Runtime` имеет приоритет; frontend получает его через API.
Сохранённая в `Settings → Runtime` команда имеет приоритет над конфигурацией.
`Load Defaults` загружает команду из конфигурации backend; для её применения сохраните настройки.

## Добавление ACP-агента через YAML

Список поддерживаемых агентов строится из ключей `runtime.agent-descriptors`.
Новый ACP-совместимый агент регистрируется общей стратегией выполнения автоматически;
изменять Java-списки, enum провайдеров Skills/Subagents или frontend не требуется.
Например, внешняя конфигурация может добавить агента и сделать его агентом по умолчанию:

```yaml
runtime:
  agent-descriptors:
    qwen:
      default: false
    custom:
      default: true
      label: Custom ACP
      launch-command: 'custom-agent --acp'
      rules-file: AGENTS.md
      settings-path: .custom/settings.json
      skills-path: .custom/skills
      subagents-path: .custom/agents
      private-paths: [.custom]
      mcp:
        format: allowed-json
        merge-sections: [mcpServers, mcp]
      log-format: message-json
      usage-format: message-json
      subagent-language: markdown
      subagent-file-extension: .md
```

Для добавления без смены агента по умолчанию достаточно нового дескриптора с `label`
и `launch-command`: остальные показанные поля имеют общие значения по умолчанию,
а флаг `default` можно опустить. Ключи нормализуются в нижний регистр с заменой `-` на `_`;
например, `custom-acp` получает Runtime ID `custom_acp`.

Общие соглашения: rules — `AGENTS.md`, settings — `.<id>/settings.json`,
skills — `.<id>/skills`, subagents — `.<id>/agents`, Markdown definition с расширением `.md`.
`rules-file`, `settings-path`, `skills-path`, `subagents-path`, формат и расширение definition можно переопределить.
Пути файлов задаются относительно workspace и не могут выходить за его пределы.
`private-paths` задаёт дополнительные приватные каталоги/файлы агента (по умолчанию `.<id>`).
Пути skills, subagents, settings, MCP и изолированного home также автоматически исключаются
из git-review и добавляются в локальные Git excludes; пользовательские Project Rules остаются видимыми.
Эти пути относятся к корню Run workspace. Вложенный репозиторий не скрывает свои файлы с таким же
относительным именем. Первые компоненты путей зарезервированы как repository aliases;
backend проверяет пересечения при сохранении проекта и запуске, включая ранее сохранённые проекты.

Примеры flow, skills и subagents берутся из репозиториев каталога, например
[hgsdlc-catalog](https://gitverse.ru/kakvsbere/hgsdlc-catalog), с выбором ветки нужного агента.
Пользователи адаптируют эти примеры; платформа не поддерживает параллельную библиотеку
встроенных шаблонов skills, subagents и Project Rules. Дескриптор определяет интеграцию
с агентом, а `coding_agent` ресурса по-прежнему задаётся в метаданных, независимо от имени ветки.
Редакторы сохраняют пользовательское содержимое при смене агента.
При импорте и запросе публикации Skill применяется один `SkillContentValidator`: он
проверяет YAML-object frontmatter и общую `skill.schema.json`. Поля `id`, `version`,
`canonical_name`, `name` и `description` обязательны и должны быть строками длиной
от одного символа; `description` ограничено 1024 символами. Отсутствующие, null или пустые
текстовые значения дополняются из метаданных каталога. Остальные поля разрешены;
их специфические требования остаются ответственностью coding agent. При публикации
валидация выполняется после расчёта версии и `canonical_name`, до сохранения сущности
и запроса публикации. Для черновиков проверка frontmatter и схемы не выполняется:
незавершённый текст можно сохранить при корректных полях формы и структуре пакета.
Проверки метаданных, путей, версий и целостности пакета сохраняются.
Пользовательские Project Rules продолжают записываться в указанный `rules-file`.

`settings-template-resource` остаётся ссылкой на classpath-образец Runtime Settings JSON:
это настройка запуска агента, а не содержимое каталога. Без образца используется пустой
JSON-объект. Образец не применяется автоматически: JSON записывается при включённой
соответствующей настройке Runtime.
Поддержка MCP preview/config выбирается через `mcp.format` и отражается в API каталога:

| `mcp.format` | Формат |
|---|---|
| `none` | MCP materialization и preview отключены; значение по умолчанию |
| `allowed-json` | JSON `mcpServers` с allowlist `mcp.allowed` (как Qwen/GigaCode) |
| `strict-json` | JSON `mcpServers` для отдельного config-файла (как Claude) |
| `toml` | TOML `mcp_servers` (как Codex) |

`mcp.path` переопределяет путь MCP-файла; без него используется `settings-path`.
Preview и runtime используют один путь. `mcp.merge-sections` перечисляет верхнеуровневые
JSON-секции, которые заменяются в существующем файле с сохранением остальных настроек.
Для TOML слияние JSON-секций недоступно.
`mcp.cli-args` — аргументы запуска; `{config_path}` заменяется путём сформированного конфига.
Например, для отдельного строгого JSON-конфига:

```yaml
mcp:
  format: strict-json
  path: .custom/mcp.json
  cli-args: ["--mcp-config", "{config_path}", "--strict-mcp-config"]
```

`log-format` и `usage-format` выбирают существующий обработчик независимо от Runtime ID:

| Значение | Обработчик |
|---|---|
| `plain` | Не преобразовывать raw log; usage неизвестен (по умолчанию) |
| `message-json` | Message/stream JSON и `stats.models` usage, как Qwen |
| `content-json` | Content blocks/stream JSON и result usage, как Claude |
| `item-json` | Item events и `turn.completed`/`token_count` usage, как Codex |
| `event-json` | Event JSON и usage, как GigaCode |
| `acp` | Только для `log-format`: нормализованные ACP-события |

Нормализованные ACP logs/usage распознаются прежде выбранного обработчика.
Для исторического Run с удалённым из YAML агентом raw log остаётся читаемым;
при отсутствии агента в snapshot используется YAML-default.

Окружение и изолированный home настраиваются через `process`:

```yaml
process:
  environment:
    CUSTOM_MODE: workspace
  home-env: CUSTOM_HOME
  home-path: .custom-home
  inherited-home: .custom
  inherit-files: [auth.json]
```

`environment` дополняет окружение процесса. `home-env` и `home-path` задаются вместе:
агент получает workspace-local home через указанную переменную. Для наследования файлов
исходный home берётся из той же переменной окружения, затем из `inherited-home` относительно
домашнего каталога пользователя backend. Копируются только `inherit-files`, только если
целевого файла ещё нет. Секреты в YAML не записывайте: используйте окружение или credential files.

При старте backend проверяет форматы, пути, имена environment-переменных,
ресурсы образцов Runtime Settings и единственность default. Новый агент с поддерживаемыми форматами требует
только descriptor; новый формат протокола или конфигурации требует Java-обработчика.

CLI/ACP server должен быть установлен и авторизован на runtime host. После изменения YAML
перезапустите backend. Уже сохранённые выбор агента и команды остаются приоритетными;
для перехода выберите нового агента в `Settings → Runtime` и сохраните настройки.

[Назад: Flow YAML](flow-yaml.md) · [Далее: API и webhooks](api-and-webhooks.md) · [К справочнику](README.md)
