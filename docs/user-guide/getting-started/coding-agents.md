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
2. Выберите [режим и источник авторизации](#выбор-режима) для пользователя процесса.
3. Проверьте доступность команды и авторизации от имени пользователя, который запускает агента.
4. В HG SDLC откройте `Settings → Runtime`.
5. Выберите `coding_agent`.
6. Загрузите стандартную команду или укажите команду установленного ACP-моста и сохраните настройки.
7. Нажмите «Проверить агента». После успешной проверки выберите модель из списка и запустите тестовый Run. По умолчанию список действует 24 часа. Первый запрос списка после истечения срока запускает новую проверку. Изменение конфигурации запуска удаляет прежний список.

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

Назначьте полученный образ контейнеру worker, затем настройте Runtime ID и команду агента. Для worker с профилем только Codex достаточно настроить Codex. [Проверки entrypoint](../../../deploy/backend-entrypoint.sh#L4-L18) · [Настройки контейнеров Kubernetes](../../../deploy/k8s/README.md#postgresql-workspace-и-secret)

## Совместимость ожидания сабагентов

Для AI-нод требуется совместимый механизм ожидания дочерней работы. Qwen/GigaCode
должны поддерживать `qwen/status/session/tasks` v1; Claude bridge — версию не ниже
0.59.0; Codex bridge — не ниже 2.6.0.
Несовместимая интеграция возвращает `ACP_COMPLETION_UNSUPPORTED` до отправки задачи.
В журнале приёмки есть реальные прогоны Qwen 0.21.1 и Codex CLI 0.146.0 с `codex-acp` 2.6.0. Для каждого нового образа проверьте фактически запущенный CLI, ACP `initialize`, preflight модели и тестовый Run. Claude Code и GigaCode имеют протокольные тесты. Их выбранные поставки требуют прогона с реальной моделью. [Контракт ACP runtime](../../spec/execution/acp_runtime.md#ai-completion-acp-v1)

## Авторизация и секреты

### Выбор режима

В standalone можно использовать вход пользователя процесса, настроить поведение CLI через YAML или проверить кластерный профиль на хосте. Выберите один из трёх вариантов перед запуском. Команды рассчитаны на запуск JVM из каталога `backend/` с подготовленным окружением приложения.

```bash
# Личный вход и настройки CLI по умолчанию
unset HGSDLC_AGENT_PROFILE_FILE HGSDLC_AGENT_AUTH_MODE
./gradlew :standalone:bootRun

# Личный вход и публичные настройки из YAML
HGSDLC_AGENT_PROFILE_FILE="$LOCAL_DIR/profile.yaml" HGSDLC_AGENT_AUTH_MODE=local ./gradlew :standalone:bootRun

# Тот же каталог и режим, что на worker
HGSDLC_AGENT_PROFILE_FILE="$AGENT_DIR/profile.yaml" HGSDLC_AGENT_AUTH_MODE=profile ./gradlew :standalone:bootRun
```

Контейнер standalone без профиля использует штатный маунт локального Qwen. В режиме `local` можно оставить в YAML только `settings` или задать пустую секцию, например `codex: {}`. Секция `connection` вызывает ошибку до чтения ключа. Для проверки локального входа используйте свою тестовую учётную запись CLI на хосте.

Для отдельного worker обязателен `HGSDLC_AGENT_PROFILE_FILE`. По умолчанию `HGSDLC_AGENT_AUTH_MODE=profile`. Worker отклоняет `local`. API запускается без файла. Установщик Compose и Kubernetes принимает путь к `profile.yaml` и копирует обычные файлы из его каталога. Для Compose split укажите каталог в `AGENT_PROFILE_DIR`, он монтируется в worker только для чтения. Храните весь каталог вне Git, образа, рабочего каталога проекта и журналов. Дайте пользователю worker право чтения.

### Окружение и локальный вход

Если после обновления CLI запрашивает вход, выполните вход от имени пользователя
воркера в режиме `local`. Проверьте владельца файлов и задайте абсолютные пути
к нестандартным каталогам до запуска JVM. Ключи и токены из окружения JVM,
`SSH_AUTH_SOCK`, параметры Java и произвольные переменные хоста больше не
передаются автоматически. Bash в режиме `local` с флагом `-l` читает
login-профиль. Его экспорты могут менять выбранный вход и доступны также вложенным процессам.

- Codex использует `$CODEX_HOME/auth.json` или `$HOME/.codex/auth.json`. Run
  связывает этот файл с рабочим каталогом Codex, Assistant копирует его.
- Claude читает пользовательские настройки из `CLAUDE_CONFIG_DIR` и данные
  входа из `CLAUDE_SECURESTORAGE_CONFIG_DIR`. По умолчанию используется
  личный профиль в домашнем каталоге. Диагностика работает в отдельном каталоге.
- Qwen и GigaCode читают `QWEN_HOME` и `GIGACODE_HOME` соответственно.
  Если каталог не задан, проверьте `~/.qwen` и `~/.gigacode`.

В режиме `profile` Bash пропускает login-профиль. Воркер создаёт временный
домашний каталог и читает файл ключа выбранного агента для каждого запуска. Если выбранный файл недоступен,
исправьте монтирование и права на него. Личный вход не служит запасным вариантом.

Воркер сохраняет локаль (`LANG`, `LC_CTYPE`, `LC_ALL`), часовой пояс `TZ`
и абсолютные пути из `HOME`, `TMPDIR`, `JAVA_HOME`, `SystemRoot`, `TEMP`, `TMP`,
`USERPROFILE`. Для локальной установки добавьте каталог CLI в `PATH` абсолютным
путём. В штатном образе установите CLI в `/usr/local/bin`. Для задания задайте
необходимые параметры явно, для сервера MCP используйте его настройки окружения.

### Пример profile.yaml

В режиме `profile` создайте закрытый каталог. Поместите в него `profile.yaml`, по одному файлу на каждый отдельный ключ и при необходимости PEM-файл доверенного центра сертификации. Оставьте в YAML только нужные секции. В примере три агента используют один ключ.

```yaml
qwen:
  connection:
    baseUrl: https://gateway.example.org/anthropic
    apiKeyFile: gateway.key
    defaultModel: GLM-5.2
gigacode:
  connection:
    baseUrl: https://gateway.example.org/anthropic
    apiKeyFile: gateway.key
    defaultModel: GLM-5.2
claude:
  connection:
    baseUrl: https://gateway.example.org/anthropic
    apiKeyFile: gateway.key
    defaultModel: GLM-5.2
codex:
  connection:
    baseUrl: https://gateway.example.org/openai/v1
    apiKeyFile: codex.key
    defaultModel: GLM-5.2
```

- `baseUrl` — HTTPS-адрес шлюза с префиксом API, без логина, пароля, query и fragment. Qwen, GigaCode и Claude используют Anthropic Messages. Для Codex нужен Responses API с потоковой выдачей. Шлюз только с Messages не подходит для Codex.
- `apiKeyFile` — имя файла рядом с `profile.yaml`. Поместите в него один ключ в одну строку. Передавайте ключ только через файл. Удалите прежний блок `auth` и настройки провайдера из `settings`. Блок `settings` подходит для общедоступных параметров CLI.
- `defaultModel` — ID модели на шлюзе для начальной настройки CLI. В мастере нажмите «Проверить агента» и выберите нужную модель из списка, который подтвердил ACP. Модели Run и узла имеют приоритет при выполнении. Если шлюз возвращает 404 или 405 для списка моделей, проверка ограничится `defaultModel`. При ошибке авторизации или TLS исправьте профиль и повторите проверку. Если CLI добавил к ID суффикс, например `(anthropic)`, сохраните вариант из списка целиком.
- `caFile` — необязательное имя PEM-файла рядом с YAML. Получите его от администратора шлюза по доверенному каналу. При использовании публичного удостоверяющего центра обычно достаточно системного хранилища доверия.

Для Kubernetes создайте неизменяемый Secret из каталога, содержащего только эти файлы. Установите `HGSDLC_AGENT_PROFILE_FILE=/run/secrets/hgsdlc-agents/profile.yaml`. Том доступен только для чтения контейнеру worker. При ротации переключите все реплики на новую версию Secret, перезапустите их и проверьте каталог. [Порядок обновления и отката](../../../deploy/k8s/README.md#ротация-профиля-и-ключа)

При старте worker проверяет YAML. Пустой файл и неизвестный режим останавливают запуск. При каждой попытке worker выбирает секцию фактического агента. Если в `profile` отсутствует его секция или файл входа, запуск этого CLI завершается до создания процесса. В мастере можно закрыть ошибку Qwen, выбрать установленный Codex, нажать «Проверить агента» и сохранить модель. После изменения YAML или ключа перезапустите все worker и повторите проверку, чтобы обновить список моделей.

При обновлении образа замените старые секции `auth` с `apiKeyFile` или `settingsFile` на `connection`. Сохраните прежний образ и его Secret для отката. Режим `local` сохраняет личный вход.

Для диагностики MCP нужен CLI с поддержкой статуса подключённых серверов. В образе закреплён Qwen Code 0.33.1.

## Файлы сессий агента

### Запуск (Run)

Для каждого запуска воркер задаёт агенту каталог хранения сессий внутри рабочего каталога Run. Все пути в таблице указаны относительно корня этого запуска.

В режиме `profile` каждый процесс CLI получает временный домашний каталог. При проверке агента и при запуске процесса worker передаёт модели шлюза в формате выбранного CLI. Claude Code читает `availableModels` из `$CLAUDE_CONFIG_DIR/settings.json`, Qwen и GigaCode — `modelProviders.anthropic` из своего `settings.json`. Codex читает `models.json` по пути `model_catalog_json` из `config.toml`. После завершения процесса worker удаляет временный каталог. История Run хранится отдельно. Claude связывает с ней `projects`, Codex — `sessions` и `archived_sessions`.

Если на шлюзе появились или исчезли модели, нажмите «Проверить агента», чтобы сразу обновить список. После успешной проверки другие worker увидят новую версию каталога при следующем запуске процесса агента. Уже открытые сессии сохраняют прежний список. Если шлюз возвращает 404 или 405 для списка моделей, доступна только `defaultModel`.

| Агент | Каталог сессий | Переменные окружения процесса |
|---|---|---|
| Qwen | `.qwen/runtime` | `QWEN_RUNTIME_DIR` указывает на каталог сессий, `QWEN_HOME` — на его подкаталог `profile`. |
| GigaCode | `.gigacode/runtime` | `GIGACODE_RUNTIME_DIR` указывает на каталог сессий, `GIGACODE_HOME` — на его подкаталог `profile` в отсутствие личного профиля в режиме `local`. |
| Claude Code | `.claude-profile` | `CLAUDE_CONFIG_DIR` указывает на профиль запуска. В режиме `local` для доступа к учётным данным используется `CLAUDE_SECURESTORAGE_CONFIG_DIR` воркера. |
| Codex | `.codex-home` | `CODEX_HOME` указывает на каталог запуска с профилем Codex. Воркер связывает `auth.json` с файлом авторизации своего профиля в режиме `local`. В режиме `profile` воркер передаёт ключ через `CODEX_API_KEY` и записывает параметры Responses API во временный `config.toml`. |

Чтобы возобновить сессию после замены контейнера, храните рабочий каталог Run на постоянном томе и монтируйте его по прежнему абсолютному пути. Сохраните доступ воркера к учётным данным агента. Для проверки запишите ID сессии и рабочий каталог процесса до замены, затем загрузите сессию по тому же ID через `session/load`, если ACP-адаптер поддерживает этот вызов.

### Ассистент

Для каждой ACP-сессии ассистента воркер создаёт временный каталог `<корень воркера>/assistant/<UUID беседы>/session-…` и удаляет его при завершении сессии. Codex хранит локальную историю в `.codex-home` внутри этого каталога. В режиме `local` Qwen и GigaCode записывают историю в каталог сессии, Claude Code использует настройки личного профиля. В режиме `profile` CLI получает отдельный временный домашний каталог.

Ассистент может продолжить беседу по истории из PostgreSQL после создания новой ACP-сессии. Чтобы проверить, возобновилась ли прежняя сессия агента, сравните её внешний ID до и после перезапуска.

## Login shell

В режиме `profile` укажите исполняемый файл и поддерживаемые опции моста. Команды, которые меняют источник входа через shell, отклоняются.

Если в режиме `local` CLI установлен через shell profile и backend не видит его в `PATH`, параметр `agent_login_shell_enabled` может запустить agent command через login shell. В режиме `profile` worker пропускает пользовательские файлы инициализации shell. В production предпочтительнее явный стабильный `PATH` и фиксированные версии CLI.

## Совместимость каталога

Поле `coding_agent` Flow, metadata его Skills/Subagents, текущий runtime agent и ветка тестового каталога должны совпадать. Flow другого агента не появится в совместимом Product Pipeline либо завершит preflight ошибкой.

[Назад: Docker Compose](docker-installation.md) · [Далее: проверка запуска](first-run.md)

## Файловые права отдельных worker

При `HGSDLC_WORKER_AGENT_SANDBOX=landlock` агент и Shell могут менять весь
свой Run, включая каталоги соседних репозиториев, `.git`, историю и
`.hgsdlc/acp/process.json`. Открытые в Run учётные данные доступны и командам
сборки. Judge читает оба входных дерева целиком, результат пишет в `judge/`.
Assistant получает только текущую сессию и подготовленные для неё материалы.

В режиме `profile` Bash запускается с `--noprofile --norc -lc`. В режиме
`local` команда `bash -lc` читает login-профиль и может получить из него
дополнительные переменные. Очистка окружения действует и при `off`.
Landlock оставляет сетевые подключения под контролем сети контейнера.
Распределяйте доступ к моделям и MCP с учётом этого ограничения.

Устанавливайте ACP-адаптеры и их зависимости в образ и проверяйте запуск из
чистого HOME. Наличие глобальной команды не гарантирует, что `npx` найдёт
пакет в пустом приватном кеше без сети.
