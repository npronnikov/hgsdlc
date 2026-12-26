# Подключение coding agent

HG SDLC запускает агентов как дочерние ACP-процессы. В `standalone` устанавливайте CLI и настраивайте авторизацию на машине, где работает backend. При раздельном запуске агент выполняется в контейнере worker. Qwen остаётся агентом по умолчанию и уже входит в образ `worker-runtime`.

## Поддерживаемые агенты

| Agent | Runtime ID | Команда по умолчанию | Root rules | Settings в Workspace | Поставка |
|---|---|---|---|---|---|
| Qwen | `qwen` | `qwen --acp` | `QWEN.md` | `.qwen/settings.json` | `@qwen-code/qwen-code` на хосте или встроенный CLI в `worker-runtime`. [Qwen Code](https://qwenlm.github.io/qwen-code-docs/en/users/overview/) |
| Claude Code | `claude` | `npx -y @agentclientprotocol/claude-agent-acp` | `CLAUDE.md` | `.claude/settings.json` | Установите `@agentclientprotocol/claude-agent-acp` на хосте или в своём образе worker. [Claude ACP bridge](https://github.com/agentclientprotocol/claude-agent-acp) |
| GigaCode | `gigacode` | `gigacode --acp` | `GIGACODE.md` | `.gigacode/settings.json` | Установите CLI из дистрибутива вашей организации. В образ worker добавьте дистрибутив с `cli.js`. |
| Codex | `codex` | `npx -y @agentclientprotocol/codex-acp` | `AGENTS.md` | `.codex/settings.json` | Установите `@agentclientprotocol/codex-acp`. Npm-пакет включает совместимый Codex CLI. Чтобы выбрать собственный бинарник, задайте `CODEX_PATH`. [Codex ACP bridge](https://github.com/agentclientprotocol/codex-acp#installation) |

## Настройка

1. Установите выбранный CLI или адаптер в среде исполнения. Для npm-пакетов из таблицы используйте `npm install --global <package>@<version>`.
2. Настройте авторизацию поставщика через служебный файл, переменную окружения или корпоративный профиль.
3. Проверьте доступность команды и авторизации от имени пользователя, который запускает агента.
4. В HG SDLC откройте `Settings → Runtime`.
5. Выберите `coding_agent`.
6. Нажмите `Load Defaults`, чтобы синхронно загрузить launch command и шаблон settings JSON.
7. Проверьте JSON, настройте нужные environment bindings и сохраните изменения.
8. Нажмите «Проверить агента». После успешной проверки выберите модель из списка и запустите тестовый Run. Список обновляется автоматически перед истечением срока действия. Изменение конфигурации запуска удаляет прежний список.

Укажите один Runtime ID в Flow и в настройках среды. Если адаптер установлен в образе заранее, задайте `claude-agent-acp` или `codex-acp` как launch command. Тогда версия определяется образом и запуск готового worker обходится без загрузки пакета через `npx`.

## Собрать образ worker с другим агентом

Соберите базовый `worker-runtime` из той же ревизии, что и API и frontend. Для установки npm-адаптера поверх него в отдельном Dockerfile используйте версию пакета, которую будете проверять на стенде. Пример для Codex ACP 2.6.0. [Сборка базовых образов](../../../deploy/k8s/README.md#образы)

```dockerfile
FROM hgsdlc-worker-v2/worker-runtime:dev
USER root
RUN npm install -g @agentclientprotocol/codex-acp@2.6.0 \
    && npm cache clean --force
USER app
```

Сохраните пример как `Dockerfile` в отдельном каталоге `agent-image/` и выполните сборку.

```bash
docker build -t hgsdlc-worker-v2/worker-runtime:codex agent-image/
```

Для Claude Code замените пакет на `@agentclientprotocol/claude-agent-acp` с закреплённой версией. Для GigaCode положите распакованный дистрибутив в `agent-image/gigacode/`. В Dockerfile замените шаг установки npm-пакета следующими строками.

```dockerfile
COPY gigacode/ /opt/gigacode/
RUN printf '%s\n' '#!/bin/sh' 'exec node /opt/gigacode/cli.js "$@"' > /usr/local/bin/gigacode \
    && chmod 0755 /usr/local/bin/gigacode \
    && test -f /opt/gigacode/cli.js
```

Назначьте полученный образ контейнеру worker, затем настройте Runtime ID и команду агента. Текущий `backend-entrypoint.sh` проверяет наличие Qwen и его `settings.json` также в производном образе. При использовании этого entrypoint сохраните штатный маунт настроек Qwen и добавьте авторизацию выбранного агента. [Проверки entrypoint](../../../deploy/backend-entrypoint.sh#L4-L18) · [Настройки контейнеров Kubernetes](../../../deploy/k8s/README.md#postgresql-workspace-и-secret)

## Совместимость ожидания сабагентов

Для AI-нод требуется совместимый механизм ожидания дочерней работы. Qwen/GigaCode
должны поддерживать `qwen/status/session/tasks` v1; Claude bridge — версию не ниже
0.59.0; Codex bridge — не ниже 2.6.0.
Несовместимая интеграция возвращает `ACP_COMPLETION_UNSUPPORTED` до отправки задачи.
В журнале приёмки есть реальные прогоны Qwen 0.21.1 и Codex CLI 0.146.0 с `codex-acp` 2.6.0. Для каждого нового образа проверьте фактически запущенный CLI, ACP `initialize`, preflight модели и тестовый Run. Claude Code и GigaCode имеют протокольные тесты. Их выбранные поставки требуют прогона с реальной моделью. [Контракт ACP runtime](../../spec/execution/acp_runtime.md#ai-completion-acp-v1)

## Авторизация и секреты

На хосте задайте авторизацию в окружении backend или в личном конфигурационном файле агента. В контейнерах передавайте профиль и ключи только воркеру, через файлы с ограниченными правами, Docker Compose secrets или Kubernetes Secret. Для Qwen штатный путь профиля в образе `/home/app/.qwen/settings.json`. Для Claude Code подходит `ANTHROPIC_API_KEY`, если используется Anthropic API. Codex и GigaCode используют авторизацию выбранной поставки и провайдера. Храните реальные значения вне Git и слоёв образа.

## Файлы сессий агента

### Запуск (Run)

Для каждого запуска воркер задаёт агенту каталог хранения сессий внутри рабочего каталога Run. Все пути в таблице указаны относительно корня этого запуска.

| Агент | Каталог сессий | Переменные окружения процесса |
|---|---|---|
| Qwen | `.qwen/runtime` | `QWEN_RUNTIME_DIR` указывает на каталог сессий, `QWEN_HOME` — на его подкаталог `profile`. |
| GigaCode | `.gigacode/runtime` | `GIGACODE_RUNTIME_DIR` и `QWEN_RUNTIME_DIR` указывают на каталог сессий, `GIGACODE_HOME` и `QWEN_HOME` — на его подкаталог `profile`. |
| Claude Code | `.claude-profile` | `CLAUDE_CONFIG_DIR` указывает на профиль запуска. Для доступа к учётным данным используется `CLAUDE_SECURESTORAGE_CONFIG_DIR` воркера. |
| Codex | `.codex-home` | `CODEX_HOME` указывает на каталог запуска с профилем Codex. Воркер связывает `auth.json` с файлом авторизации своего профиля. |

Чтобы возобновить сессию после замены контейнера, храните рабочий каталог Run на постоянном томе и монтируйте его по прежнему абсолютному пути. Сохраните доступ воркера к учётным данным агента. Для проверки запишите ID сессии и рабочий каталог процесса до замены, затем загрузите сессию по тому же ID через `session/load`, если ACP-адаптер поддерживает этот вызов.

### Ассистент

Для каждой ACP-сессии ассистента воркер создаёт временный каталог `<корень воркера>/assistant/<UUID беседы>/session-…` и удаляет его при завершении сессии. Codex хранит локальную историю в `.codex-home` внутри этого каталога. Для Qwen, GigaCode и Claude Code путь к истории определяют настройки окружения воркера и самой CLI.

Ассистент может продолжить беседу по истории из PostgreSQL после создания новой ACP-сессии. Чтобы проверить, возобновилась ли прежняя сессия агента, сравните её внешний ID до и после перезапуска.

## Login shell

Если CLI установлен через shell profile и backend не видит его в `PATH`, параметр `agent_login_shell_enabled` может запустить agent command через login shell. В production предпочтительнее явный стабильный `PATH` и фиксированные версии CLI.

## Совместимость каталога

Поле `coding_agent` Flow, metadata его Skills/Subagents, текущий runtime agent и ветка тестового каталога должны совпадать. Flow другого агента не появится в совместимом Product Pipeline либо завершит preflight ошибкой.

[Назад: Docker Compose](docker-installation.md) · [Далее: проверка запуска](first-run.md)
