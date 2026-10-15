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
рядом с названием, форматом и шаблоном definition subagent. Их можно переопределить внешней конфигурацией Spring Boot.
Агент по умолчанию помечается `default: true` внутри его дескриптора (изначально `qwen`).
Отсутствующий флаг означает `false`. Ровно один дескриптор должен иметь `default: true`;
при отсутствии или нескольких таких флагах backend отклоняет конфигурацию при старте.
Отдельный параметр `runtime.default-coding-agent` больше не используется.
Шаблоны находятся в `backend/src/main/resources/runtime/subagent-templates/`.
Frontend получает справочник через `GET /api/settings/coding-agents` и использует
возможности MCP preview и project rules, определённые backend, без локальных списков агентов.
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
      subagent-language: markdown
      subagent-file-extension: .md
      subagent-template-resource: runtime/subagent-templates/markdown.md
```

Для добавления без смены агента по умолчанию достаточно нового дескриптора с `label`
и `launch-command`: остальные показанные поля имеют общие значения по умолчанию,
а флаг `default` можно опустить. Ключи нормализуются в нижний регистр с заменой `-` на `_`;
например, `custom-acp` получает Runtime ID `custom_acp`.

Общие соглашения: rules — `AGENTS.md`, settings — `.<id>/settings.json`,
skills — `.<id>/skills`, subagents — `.<id>/agents`, Markdown definition с расширением `.md`.
`rules-file`, `settings-path`, формат и расширение definition можно переопределить.
Пути файлов задаются относительно workspace и не могут выходить за его пределы.

Дополнительные `settings-template-resource`, `skill-template-resource` и
`rules-template-resource` ссылаются на ресурсы backend в classpath; можно переиспользовать
существующие шаблоны. Без settings-шаблона используется пустой JSON-объект;
для skills есть общий Markdown-шаблон. Без rules-шаблона кнопка его загрузки недоступна,
но пользовательские Project Rules продолжают записываться в указанный `rules-file`.
Поддержка MCP preview/config зависит от имеющегося renderer формата агента и отражается в API каталога.

CLI/ACP server должен быть установлен и авторизован на runtime host. После изменения YAML
перезапустите backend. Уже сохранённые выбор агента и команды остаются приоритетными;
для перехода выберите нового агента в `Settings → Runtime` и сохраните настройки.

[Назад: Flow YAML](flow-yaml.md) · [Далее: API и webhooks](api-and-webhooks.md) · [К справочнику](README.md)
