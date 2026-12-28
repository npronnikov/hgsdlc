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
7. Нажмите «Проверить агента». После успешной проверки выберите модель из списка и запустите тестовый Run. Список обновляется автоматически перед истечением срока действия. Изменение конфигурации запуска удаляет прежний список.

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

Контейнер standalone без профиля использует штатный маунт локального Qwen. В режиме `local` можно оставить в YAML только `settings` или задать пустую секцию, например `codex: {}`. Секция `auth` в этом режиме вызывает ошибку запуска приложения. Для проверки локального входа используйте свою тестовую учётную запись CLI на хосте.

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
домашний каталог и использует файл ключа Codex или Claude либо настройки
провайдера Qwen или GigaCode из секции агента. Если выбранный файл недоступен,
исправьте монтирование и права на него. Личный вход не служит запасным вариантом.

Воркер сохраняет локаль (`LANG`, `LC_CTYPE`, `LC_ALL`), часовой пояс `TZ`
и абсолютные пути из `HOME`, `TMPDIR`, `JAVA_HOME`, `SystemRoot`, `TEMP`, `TMP`,
`USERPROFILE`. Для локальной установки добавьте каталог CLI в `PATH` абсолютным
путём. В штатном образе установите CLI в `/usr/local/bin`. Для задания задайте
необходимые параметры явно, для сервера MCP используйте его настройки окружения.

### Пример profile.yaml

```yaml
codex:
  settings:
    sandbox_mode: workspace-write
  auth: {type: apiKeyFile, file: codex-v1}
claude:
  auth: {type: apiKeyFile, file: claude-v1}
qwen:
  auth: {type: settingsFile, file: qwen.json}
gigacode:
  auth: {type: settingsFile, file: gigacode.json}
```

В режиме `profile` укажите путь относительно каталога YAML. Для GigaCode и старых профилей Qwen с `settingsFile` используйте JSON с `security.auth.selectedType` и `security.auth.apiKey`. Для Qwen Code 0.33.1 можно вынести ключ в отдельный файл. Пример секции в `profile.yaml` с вымышленными данными

```yaml
qwen:
  auth: {type: apiKeyFile, file: keys/qwen}
  settings:
    security:
      auth: {selectedType: anthropic, baseUrl: "https://gateway.example.org"}
    model: {name: example-model, baseUrl: "https://gateway.example.org"}
    modelProviders:
      anthropic:
        - {id: example-model, name: Example, baseUrl: "https://gateway.example.org", envKey: OPENAI_API_KEY}
```

При каждом запуске воркер читает только ключ из `keys/qwen` и заменяет унаследованный `OPENAI_API_KEY`. Прямое присваивание ключа в команде вызывает отказ. В режиме `local` действует локальный вход CLI.

Укажите `security.auth.selectedType: anthropic` и выберите модель по её `id` в `model.name`. Для каждой модели требуется свой уникальный `id`, общий `baseUrl` и `envKey: OPENAI_API_KEY`. Адрес в `model` и `security.auth` можно опустить. Все указанные адреса должны совпадать. Воркер помещает параметры подключения во временный `QWEN_HOME/settings.json`. В проект попадают публичные настройки, включая имя модели. Встроенный ключ и `env` в YAML запрещены.

Штатная команда `qwen --acp` сохраняет проверку сертификатов. Для тестового сервера с самоподписанным сертификатом можно задать команду `NODE_TLS_REJECT_UNAUTHORIZED=0 qwen --acp` или `env NODE_TLS_REJECT_UNAUTHORIZED=0 qwen --acp`. Значение `0` отключает проверку сертификатов для всех TLS-соединений процесса Qwen.

При старте worker проверяет YAML. Пустой файл и неизвестный режим останавливают запуск. При каждой попытке worker выбирает секцию фактического агента. Если в `profile` отсутствует его секция или файл входа, запуск этого CLI завершается до создания процесса. В мастере можно закрыть ошибку Qwen, выбрать установленный Codex, нажать «Проверить агента» и сохранить модель. После изменения YAML или ключа перезапустите все worker и повторите проверку, чтобы обновить список моделей.

Для диагностики MCP нужен CLI с поддержкой статуса подключённых серверов. В образе закреплён Qwen Code 0.33.1.

## Файлы сессий агента

### Запуск (Run)

Для каждого запуска воркер задаёт агенту каталог хранения сессий внутри рабочего каталога Run. Все пути в таблице указаны относительно корня этого запуска.

В режиме `profile` каждый CLI получает временный HOME. Для Qwen и GigaCode только переменная выбранного CLI указывает на временный профиль с `settings.json`. Claude связывает `projects`, Codex — `sessions` и `archived_sessions` с историей Run.

| Агент | Каталог сессий | Переменные окружения процесса |
|---|---|---|
| Qwen | `.qwen/runtime` | `QWEN_RUNTIME_DIR` указывает на каталог сессий, `QWEN_HOME` — на его подкаталог `profile`. |
| GigaCode | `.gigacode/runtime` | `GIGACODE_RUNTIME_DIR` указывает на каталог сессий, `GIGACODE_HOME` — на его подкаталог `profile` в отсутствие личного профиля в режиме `local`. |
| Claude Code | `.claude-profile` | `CLAUDE_CONFIG_DIR` указывает на профиль запуска. В режиме `local` для доступа к учётным данным используется `CLAUDE_SECURESTORAGE_CONFIG_DIR` воркера. |
| Codex | `.codex-home` | `CODEX_HOME` указывает на каталог запуска с профилем Codex. Воркер связывает `auth.json` с файлом авторизации своего профиля в режиме `local`. В режиме `profile` CLI получает ключ из выбранной секции через отдельный каталог входа. |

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
