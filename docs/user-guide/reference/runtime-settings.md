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

### Сессии кодинговых агентов

HGSDLC сохраняет рабочий каталог Run при создании и загрузке сессий. Для новых Run worker задаёт следующие пути в окружении дочернего процесса. Все пути в таблице отсчитываются от корня Run.

| Агент | Каталог в Run | Переменные окружения процесса |
|---|---|---|
| Qwen | `.qwen/runtime` | `QWEN_RUNTIME_DIR` |
| GigaCode | `.gigacode/runtime` | `GIGACODE_RUNTIME_DIR` и `QWEN_RUNTIME_DIR` |
| Codex | `.codex-home` | `CODEX_HOME` |
| Claude | `.claude-profile` | `CLAUDE_CONFIG_DIR` |
| OpenCode с включённым локальным хранением | `.opencode-run/opencode.db` | `OPENCODE_DB` |

Штатная очистка workspace удаляет эти каталоги. Не меняйте пути профилей через MCP, команду запуска или login shell. Worker отклоняет конфликтующие переменные MCP. Изменения окружения внутри shell могут вывести сессии за пределы Run.

**Qwen** может продолжать записывать статистику использования в `usage_record.jsonl` в профиле worker. В ней могут остаться ID сессии и путь проекта после удаления истории диалога.

**Codex** использует ссылку на исходный `auth.json` из `CODEX_HOME` worker или `.codex` в домашнем каталоге JVM. Обновления файла доступны другим Run. При очистке удаляется только ссылка. Для обновления OAuth нужны поддержка симлинков и доступ CLI на запись к исходному профилю. Авторизация через окружение без файла остаётся доступна. Чат ассистента по-прежнему получает отдельную копию файла.

**Claude** использует исходное хранилище авторизации через `CLAUDE_SECURESTORAGE_CONFIG_DIR`. Если `/login` сохранил `primaryApiKey` в `.claude.json` и нет настроенной авторизации через окружение, `apiKeyHelper` или OAuth Claude, worker передаёт ключ процессу через `ANTHROPIC_API_KEY`. Перед стартом ACP worker записывает в `.claude-profile/settings.json` только пользовательский `permissions.defaultMode`, чтобы сохранить исходный режим, например `plan`.

При создании и загрузке сессии HGSDLC читает исходный пользовательский `settings.json` и передаёт настройки через ACP в памяти. Приоритет имеют `model`, `apiKeyHelper` и отдельные ключи `env` из `.claude/settings.json` и `.claude/settings.local.json` проекта. Служебные ключи путей исключаются из пользовательского `env`. Если проект меняет только `ANTHROPIC_BASE_URL`, Claude может отправить пользовательский `ANTHROPIC_AUTH_TOKEN` на новый адрес. При смене провайдера проверьте адрес и укажите соответствующий токен.

**OpenCode по умолчанию** использует профиль worker с имеющимися учётными записями, включая OAuth. При очистке worker запускает временный процесс OpenCode, запрашивает все страницы `session/list`, удаляет через `session/delete` только сессии с точным рабочим каталогом Run и проверяет результат. Общая БД, сохранённый вход и прочие сессии остаются. В БД могут сохраниться инструкции и другие служебные данные. Размер файла SQLite может не уменьшиться.

При обычной очистке worker сначала освобождает место для всех выбранных Run, затем удаляет их сессии OpenCode. При нехватке места перед запуском следующего Run worker сразу освобождает диск, а удаление сессий из общей БД откладывает до обычной очистки. В случае ошибки остаётся служебный файл `.opencode-shared-*`, задача повторяется при следующем проходе. При отключённом расписании нужен обычный проход очистки. До его завершения сохраняйте исходную команду, пути профиля worker и саму БД. Worker проверяет пути и цели ссылок. Замену самой БД другим файлом по прежнему пути он распознать не может. Если они изменились, восстановите их и повторите очистку.

**Локальная БД OpenCode** включается переменной `HGSDLC_OPENCODE_RUN_DB=true` на выделенном worker, где вход выполняется исключительно через переменные окружения. Уберите глобальный `OPENCODE_DB` перед включением. Сохранённые в общей БД учётные записи в локальную БД не переносятся. Режим выбирается при первом запуске OpenCode в Run и сохраняется при перезапуске процесса.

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
