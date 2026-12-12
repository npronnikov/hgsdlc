# Runtime settings

Runtime settings влияют на все новые запуски. Изменяйте их `ADMIN` или `FLOW_CONFIGURATOR` после проверки на тестовом проекте; MCP settings доступны только `ADMIN`.

`PRODUCT_OWNER` может открыть общесистемные настройки для чтения, но не менять
их и не управлять проектными External Gate адаптерами. Настройки адаптеров
доступны `ADMIN` и `FLOW_CONFIGURATOR` в разделе конкретного проекта.

## Агент и workspace

| Настройка | Назначение |
|---|---|
| Корень workspace | В интерфейсе показан путь зарегистрированного воркера. Путь задаётся при развёртывании через `HGSDLC_WORKER_WORKSPACE_ROOT`. |
| `coding_agent` | Агент по умолчанию |
| `default_coding_model` | Модель по умолчанию |
| `agent_launch_command` | ACP-команда запуска; поддерживает model placeholder |
| `agent_settings_json` | Настройки, материализуемые в workspace |
| `agent_settings_json_enabled` | Включает materialization settings |
| `agent_login_shell_enabled` | Запуск через login shell |
| `allow_parallel_runs` | Разрешает параллельные Run проекта |
| `prompt_language` | Язык runtime prompt |

Стандартные пути settings: `.qwen/settings.json`, `.claude/settings.json`, `.gigacode/settings.json`, `.codex/settings.json`; для OpenCode — `opencode.json`.

## Мониторинг воркеров

В «Настройки → Воркеры» выберите воркер, чтобы увидеть его состояние, очередь, активные Run и загрузку пула ACP. Логи приложения также доступны по воркерам. При раздельном развёртывании порядок вывода реплики из работы и действия при недоступности описаны в [инструкции эксплуатации worker](../../../deploy/k8s-split/README.md#наблюдение).

## Таймауты и процессы

- `ai_timeout_seconds` — предел AI-ноды.
- `acp_idle_timeout_seconds` — простой ACP во время обычной ноды.
- `acp_gate_idle_timeout_seconds` — простой ACP в gate/takeover.
- `acp_max_live_processes` — предел ACP-процессов для запусков, ассистента и бенчмарков. У проверки каталога моделей есть отдельный слот на воркер.
- `assistant_max_sessions` и `assistant_turn_timeout_seconds` — лимиты встроенного Assistant.

Увеличение timeout маскирует проблему только тогда, когда операция действительно долгая. При зависании сначала изучите Node log и состояние ACP processes.

## Диск и очистка

- `disk_min_free_gb` — порог свободного места; `0` отключает проверку.
- `workspace_retention_days_terminal` — хранение workspace завершенных Run.
- `workspace_retention_days_active` — хранение остальных Run.
- `workspace_cleanup_cron` — расписание автоматической очистки в формате Spring cron. По умолчанию задача срабатывает ежедневно в 03:00 по часовому поясу планировщика воркера. Воркеры подхватывают сохранённое расписание без перезапуска.

Метаданные `.hgsdlc` сохраняются. После удаления workspace нельзя retry отдельную ноду или продолжить gate; нужен новый запуск Flow.

Штатная очистка workspace удаляет локальные сессии Qwen, GigaCode, Codex и Claude. Все пути ниже отсчитываются от корня Run.

| Агент | Каталог в Run | Переменные окружения процесса |
|---|---|---|
| Qwen | `.qwen/runtime` | `QWEN_RUNTIME_DIR` |
| GigaCode | `.gigacode/runtime` | `GIGACODE_RUNTIME_DIR` и `QWEN_RUNTIME_DIR` |
| Codex | `.codex-home` | `CODEX_HOME` |
| Claude | `.claude-profile` | `CLAUDE_CONFIG_DIR` |

HGSDLC задаёт эти переменные при запуске процесса. Если переопределить их в самой команде запуска, история может оказаться вне Run.

Claude использует исходное хранилище авторизации. При создании и загрузке сессии HGSDLC читает пользовательский `settings.json` из исходного `CLAUDE_CONFIG_DIR` или `~/.claude` и передаёт настройки через ACP. Фильтрация происходит в памяти. Исходный файл остаётся без изменений, копия в Run не создаётся.

Из пользовательского `env` HGSDLC исключает `CLAUDE_CONFIG_DIR`, `CLAUDE_SECURESTORAGE_CONFIG_DIR`, `CLAUDE_CODE_PROJECT_DIR_NAME` и ключи, заданные в `.claude/settings.json` или `.claude/settings.local.json` текущего Run. Для совпадающих ключей действуют значения проекта. Остальные настройки, включая `permissions`, `hooks` и `apiKeyHelper`, сохраняются.

Приоритет применяется к каждому ключу отдельно. Если проект меняет только `ANTHROPIC_BASE_URL`, Claude может отправить пользовательский `ANTHROPIC_AUTH_TOKEN` на новый адрес. При смене провайдера проверьте адрес и укажите соответствующий токен.

## Каталог и Git

Отдельно задаются catalog repo URL, default branch, checksum verification, publication mode, SCM provider, локальные Git name/email и при необходимости SSH certificate/key. Секреты не экспортируйте в документацию или Flow.

## Значения по умолчанию агента

| Агент | Launch command |
|---|---|
| Qwen | `qwen --acp` |
| Claude | `npx -y @agentclientprotocol/claude-agent-acp` |
| GigaCode | `gigacode --acp` |
| Codex | `npx -y @agentclientprotocol/codex-acp` |
| OpenCode | `opencode acp` |

CLI должен быть установлен и авторизован в среде `standalone` или worker. [Подключение coding agent](../getting-started/coding-agents.md)

[Назад: Flow YAML](flow-yaml.md) · [Далее: API и webhooks](api-and-webhooks.md) · [К справочнику](README.md)
