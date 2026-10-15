# Подключение coding agent

HG SDLC запускает coding agents как ACP server processes. CLI или ACP adapter должен быть установлен и авторизован на том же runtime host, где работает backend.

## Агенты в стандартной конфигурации

| Agent | Runtime ID | Команда по умолчанию | Root rules | Settings в Workspace | Docker image |
|---|---|---|---|---|---|
| Qwen | `qwen` | `qwen mcp approve --all && qwen --acp` | `QWEN.md` | `.qwen/settings.json` | Да |
| Claude | `claude` | `npx -y @agentclientprotocol/claude-agent-acp` | `CLAUDE.md` | `.claude/settings.json` | Нет |
| GigaCode | `gigacode` | `gigacode mcp approve --all && gigacode --acp` | `GIGACODE.md` | `.gigacode/settings.json` | Нет |
| Codex | `codex` | `npx -y @agentclientprotocol/codex-acp` | `AGENTS.md` | `.codex/settings.json` | Нет |
| OpenCode | `opencode` | `opencode acp` | `AGENTS.md` | `opencode.json` | Нет |

Справочник формируется из `runtime.agent-descriptors` в конфигурации backend.
Новый ACP-совместимый агент добавляется через YAML; описание полей и пример — в
[справочнике runtime settings](../reference/runtime-settings.md#добавление-acp-агента-через-yaml).

## Настройка

1. Установите CLI/adapter выбранного агента на runtime host.
2. Выполните авторизацию способом, поддерживаемым поставщиком агента: локальный credential file, API key через environment либо корпоративная конфигурация.
3. Проверьте, что команда доступна тому же OS-пользователю, который запускает backend.
4. В HG SDLC откройте `Settings → Runtime`.
5. Выберите `coding_agent`.
6. Нажмите `Load Defaults` отдельно возле launch command и возле settings JSON, чтобы загрузить их значения по умолчанию.
7. Проверьте JSON, настройте нужные environment bindings и сохраните изменения.
8. Запустите preflight/получение списка моделей либо создайте тестовый Run.

Не меняйте только launch command, оставляя прежний `coding_agent`: Flow и runtime должны использовать один и тот же Runtime ID.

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
