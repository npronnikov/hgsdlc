# Подключение coding agent

HG SDLC запускает coding agents как ACP server processes. CLI или ACP adapter должен быть установлен и авторизован на том же runtime host, где работает backend.

## Поддерживаемые агенты

| Agent | Runtime ID | Команда по умолчанию | Root rules | Settings в Workspace | Docker image |
|---|---|---|---|---|---|
| Qwen | `qwen` | `qwen --acp` | `QWEN.md` | `.qwen/settings.json` | Да |
| Claude | `claude` | `npx -y @agentclientprotocol/claude-agent-acp` | `CLAUDE.md` | `.claude/settings.json` | Нет |
| GigaCode | `gigacode` | `gigacode --acp` | `GIGACODE.md` | `.gigacode/settings.json` | Нет |
| Codex | `codex` | `npx -y @agentclientprotocol/codex-acp` | `AGENTS.md` | `.codex/settings.json` | Нет |
| OpenCode | `opencode` | `opencode acp` | `AGENTS.md` | `opencode.json` | Нет |

## Настройка

1. Установите CLI/adapter выбранного агента на runtime host. Для локальной установки HGSDLC используйте `hgsdlc setup` или `hgsdlc setup --agent <id>` ([подробности и ограничения](cli-installation.md#подготовить-runtime)). Команда не меняет Runtime и сохраняет ранее установленных агентов.
2. Выполните авторизацию способом, поддерживаемым поставщиком агента: локальный credential file, API key через environment либо корпоративная конфигурация.
3. Проверьте, что команда доступна тому же OS-пользователю, который запускает backend.
4. В HG SDLC откройте `Settings → Runtime`.
5. Выберите `coding_agent`.
6. Нажмите `Load Defaults`, чтобы синхронно загрузить launch command и шаблон settings JSON.
7. Проверьте JSON, настройте нужные environment bindings и сохраните изменения.
8. Запустите preflight/получение списка моделей либо создайте тестовый Run.

Не меняйте только launch command, оставляя прежний `coding_agent`: Flow и runtime должны использовать один и тот же Runtime ID.

## Совместимость ожидания сабагентов

Для AI-нод требуется совместимый механизм ожидания дочерней работы. Qwen/GigaCode
должны поддерживать `qwen/status/session/tasks` v1; Claude bridge — версию не ниже
0.59.0; Codex bridge — не ниже 2.6.0. OpenCode должен объявлять capability
`opencode/child-session-updates`: одних метаданных дочерних сессий недостаточно.
Несовместимая интеграция возвращает `ACP_COMPLETION_UNSUPPORTED` до отправки задачи.
Реальными прогонами проверены Qwen 0.21.1 и Codex CLI 0.146.0 с codex-acp 2.6.0;
остальные пути проверены протокольными
тестами и требуют проверки выбранной поставки с её моделью и авторизацией.
Подробности — в [контракте ACP runtime](../../spec/execution/acp_runtime.md#ai-completion-acp-v1).

## Авторизация и секреты

Репозиторий фиксирует команды запуска ACP, но не определяет универсальные login-команды внешних продуктов. Используйте официальную авторизацию установленной версии агента и проверьте её до запуска backend.

Безопасные варианты:

- API key в environment backend-процесса;
- credential file вне Git с минимальными правами;
- secret manager deployment-платформы;
- read-only bind mount для контейнера.

Не помещайте токены в Flow, Project Rules, Skills, Subagents или открытый `settings.json` в репозитории.

## Login shell

Если CLI установлен через shell profile и backend не видит его в `PATH`, параметр `agent_login_shell_enabled` может запустить agent command через login shell. В production предпочтительнее явный стабильный `PATH` и фиксированные версии CLI.

## Совместимость каталога

Поле `coding_agent` Flow, metadata его Skills/Subagents, текущий runtime agent и ветка тестового каталога должны совпадать. Flow другого агента не появится в совместимом Product Pipeline либо завершит preflight ошибкой.

[Назад: Docker Compose](docker-installation.md) · [Далее: проверка запуска](first-run.md)
