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
| `run_events_enabled` | Обновление прогонов в реальном времени (SSE), по умолчанию выключено |

Стандартные пути settings: `.qwen/settings.json`, `.claude/settings.json`, `.gigacode/settings.json`, `.codex/settings.json`; для OpenCode — `opencode.json`.

## Обновление Run Console

Переключатель «Обновление прогонов в реальном времени (SSE)» действует на весь кластер. При включении Run Console и Flow Debugger получают компактные изменения через общую подписку Run, а открытые панели запрашивают актуальные Gate, Audit, External Gate, Hooks и PR при изменении их данных.

При выключенном переключателе или недоступном соединении интерфейс продолжает обновлять списки и активные панели через REST-polling. Повторное включение обнаруживается автоматически, обычно в течение 30 секунд. Логи исполнения обновляются через REST в видимом просмотрщике в обоих режимах.

При раздельном обновлении установки держите переключатель выключенным до завершения миграции, обновления PostgreSQL grants и готовности всех API и Worker. [Порядок обновления](../operations/upgrading.md#обновление-событийного-чтения-run)

## Мониторинг воркеров

В «Настройки → Воркеры» выберите воркер, чтобы увидеть его состояние, очередь, активные Run и загрузку пула ACP. Логи приложения также доступны по воркерам. При раздельном развёртывании порядок вывода реплики из работы и действия при недоступности описаны в [инструкции эксплуатации worker](../../../deploy/k8s-split/README.md#наблюдение).

## Таймауты и процессы

- `ai_timeout_seconds` — предел AI-ноды.
- `acp_max_live_processes` — предел ACP-процессов для запусков, ассистента и бенчмарков. У проверки каталога моделей есть отдельный слот на воркер.
- `assistant_max_sessions` и `assistant_turn_timeout_seconds` — лимиты встроенного Assistant.

ACP-процесс освобождается при завершении тика или запроса Assistant, а также перед Shell-нодой. Во время ожидания гейта ACP-слот освобождён. Аварийный повтор подтверждения остановки выполняет задача `acp-deferred-cleanup`.

Увеличение timeout маскирует проблему только тогда, когда операция действительно долгая. При зависании сначала изучите Node log и состояние ACP processes.

## Диск и очистка

- `disk_min_free_gb` — порог свободного места; `0` отключает проверку.
- `workspace_retention_days_terminal` — хранение workspace завершенных Run.
- `workspace_retention_days_active` — хранение остальных Run.
- `workspace_cleanup_cron` — расписание автоматической очистки в формате Spring cron. По умолчанию задача срабатывает ежедневно в 03:00 по часовому поясу планировщика воркера. Воркеры подхватывают сохранённое расписание без перезапуска.

Метаданные `.hgsdlc` сохраняются. После удаления workspace нельзя retry отдельную ноду или продолжить gate; нужен новый запуск Flow.

## Каталог и Git

Отдельно задаются catalog repo URL, default branch, checksum verification, publication mode, SCM provider, локальные Git name/email и при необходимости SSH certificate/key. Секреты не экспортируйте в документацию или Flow.

API импортирует содержимое каталога из Git в БД и публикует organization-версии через PR. `pull_remote` добавляет версии, а `full_repair` полностью пересоздаёт каталог и сбрасывает незавершённые публикации. Team-версии и черновики при полном восстановлении удаляются. Существующие PR остаются в SCM, а принятые Run и Benchmark продолжают работать со своими слепками ресурсов.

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
