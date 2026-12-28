# Qwen Code API key Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [x]`) syntax for tracking.

**Goal:** Передавать ключ Qwen через OPENAI_API_KEY без копирования секрета в настройки.

**Architecture:** Профиль воркера задаёт источник секрета. Запускатель очищает унаследованное окружение, затем устанавливает ключ только дочернему процессу.

**Tech Stack:** Java 21, JUnit 5, Qwen Code 0.20.1, ACP.

---

Сохранить settingsFile для старых профилей, локальный вход и поведение GigaCode, Claude Code и Codex. Команды выполнять от корня проекта в отдельных оболочках.

### Проверено на Qwen Code 0.20.1

В реальном запуске `qwen --acp` прошли `initialize`, `session/new` и `session/prompt`. Выбранная модель вернула точный контрольный ответ. После остановки значение ключа отсутствовало в проверенных файлах временного HOME и workspace.

1. Из копии пользовательского settings.json удалить `security.auth.apiKey`. Сохранить `security.auth.selectedType=anthropic`, адреса, модель и остальные настройки провайдера.
2. У записи `modelProviders.anthropic[]` с `id == model.name` установить `envKey: "OPENAI_API_KEY"`. Секцию `model` оставить как есть. В проверенной копии осталась исходная настройка `env.NODE_TLS_REJECT_UNAUTHORIZED="0"`.
3. До старта CLI передать в окружение дочернего процесса `OPENAI_API_KEY` и для этого сервера `NODE_TLS_REJECT_UNAUTHORIZED=0`. Адрес и модель CLI прочитал из файла. Значение 0 отключает проверку сертификатов для всех TLS-соединений процесса. Включать только явно для выбранного профиля.

Без переназначения envKey с одним OPENAI_API_KEY исходный профиль вернул Authentication required. Смена протокола на openai дала HTTP 404. Унифицируем передачу секрета, сохраняя протокол провайдера.

### Предлагаемый контракт воркера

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

Оператор задаёт настройки в существующей секции `qwen.settings` профиля YAML. Файл keys/qwen содержит только ключ. Адрес и модель в примере вымышленные. Команда запуска при необходимости — `NODE_TLS_REJECT_UNAUTHORIZED=0 qwen --acp`. Значение "0" отключает проверку сертификатов в процессе Qwen.

Повторная проверка на реальном API прошла с одной моделью. В примере выше подставили рабочие URL, id и имя модели, записали и прочитали YAML, вынесли env в окружение процесса и записали оставшиеся settings во временный QWEN_HOME/settings.json. Ключ прочитали из отдельного файла. Без env в JSON и без дополнительных полей исходного профиля CLI выбрал нужную модель и вернул точный контрольный ответ. После остановки ключ найден только в исходном файле ключа. Пробу выполнял отдельный скрипт. Поддержку YAML в AgentProfileLoader и запуск через воркер проверяют задачи 2 и 3.

Только для qwen + apiKeyFile при загрузке отделить из settings параметры подключения для временного QWEN_HOME. В profile.settings(agent) оставить публичную часть для workspace, проверки проекта и диагностики. Остальные поля проверять существующим validateSettings. Ограничить исключения точными путями и типами из примера, разрешить только OPENAI_API_KEY как envKey, одинаковый адрес провайдера и запретить env в YAML. Сохранить запрет на встроенные секреты, произвольные env и подмену адреса проектом. Старый settingsFile работает по прежним правилам.

### План приёмки

- [x] Сначала CLI 0.20.1 без settings с вымышленным ключом в изоляции от внешней сети, затем минимальный Anthropic и две модели на loopback. Проверить ACP и файлы до и после выхода.
- [x] Загрузчик проверяет источник, путь, пустой файл, обязательные поля, адреса и секреты. Повторный запуск перечитывает файл. Проект не управляет подключением.
- [x] Проверить путь команды от настроек через Run, ассистента, судью, список моделей, MCP и supervisor. Обёртка проверяет обе формы TLS с env и без него, --acp --example "two words", повторный запуск и отказ подмены.
- [x] Через диагностику и запускатель проверить список, выбор и два ответа ACP с подтверждением модели и ключа сервером.
- [x] Linux worker-runtime с Landlock и HTTPS с самоподписанным сертификатом, отказ по умолчанию и успех с TLS=0 в команде. Проверить аргументы, вывод, каталоги и очистку HOME.
- [x] Обновить руководство, записать команды, счётчики и границы проверок, включая MCP, четыре агента и git diff --check.

### Результаты приёмки

Числа в порядке «прошло / упало / пропущено». Сервер на loopback принимал только вымышленный ключ. Реальный внешний API в этой проверке не использовался.

1. `node testing/tools/qwen-env-smoke.mjs` с каталогом CLI первым в PATH. Для исходной версии задать `QWEN_TEST_VERSION=0.20.1`. Результаты CLI 0.20.1 и 0.33.1 по 8/0/0. С одним ключом, без протокола, без адреса записи, без ключа или с чужим envKey сессия не открылась, успешных запросов 0. Достаточно security.auth.selectedType=anthropic и одной записи modelProviders.anthropic с id, baseUrl и envKey. Без model CLI выбрал единственную запись. В профиле воркера model.name обязателен для однозначного выбора. Дополнительные baseUrl и отображаемое имя записи опциональны. Файлы проверены при работе и после выхода. AgentProfileLoaderTest 51/0/0.
2. Из backend `QWEN_TEST_CLI=/absolute/path/to/qwen ./gradlew :standalone:test --tests '*AcpProcessLauncherTest.qwenLoopback' --rerun`. На 0.33.1 1/0/0. Реальные AcpAgentModelProbe и AcpProcessLauncher с тестовым источником команд увидели обе модели, текущую A, ответы OK и переход на B через setModel. Сервер подтвердил ключ и обе модели. Версия 0.20.1 прошла два запроса, затем на macOS обнаружилось повторное создание файла статистики после очистки. Добавлена задержка удаления после подтверждения выхода. Повторная локальная проверка прошла на 0.33.1. AcpAgentModelProbeTest 23/0/0 с тестовым CLI и моками.
3. `cd backend && ./gradlew :worker:test :standalone:test --tests '*AcpProcessLauncherTest' --tests '*AcpAgentModelProbeTest'` прошла. Расширенный запуск с фильтрами worker AgentProfileLoaderTest, AgentMcp*Test, QwenMcp*Test, AcpMcpSessionTest, NativeAgentMcpProbeTest, ClaudeRunProfileTest и дополнительным RunWorkspaceBootstrapTest в standalone дал 238/0/4. Из них AcpProcessLauncherTest 65/0/4, AgentMcpDiagnosticsAdapterTest 17/0/0. Пропущены две условные проверки CLI, системная проба JVM и nativeSandbox. Обе проверки CLI запущены отдельно. Четыре агента, Run, ассистент, судья, повторный запуск и MCP проверены тестовыми процессами. Настройки идут через getRuntimeAgentLaunchCommand и startRun/startJudge/startTransient, MCP через AgentMcpDiagnosticsAdapter и Request.start с добавлением фильтра сервера. Bash получает строку целиком, supervisor передаёт argv через exec. Правки команд для работы TLS не понадобились.

Linux с Landlock. В worker-runtime 0.20.1 и производном образе с установленной в /usr/local/lib/node_modules версией 0.33.1 запущен JUnit через LauncherFactory с текущим testRuntimeClasspath, локальным Node HTTPS и сетевой изоляцией Docker. Для каждой версии 1/0/0. Повторить внутри образа из backend с доступными compiled test classes и testing/tools, writable /var/cache/hgsdlc/dependencies и `HGSDLC_TEST_SUPERVISOR_BINARY=/usr/local/bin/hgsdlc-process-supervisor QWEN_TEST_CLI=/usr/local/bin/qwen ./gradlew :standalone:test --tests '*AcpProcessLauncherTest.qwenLandlock'`. Реальные WorkerRunProcesses, supervisor и CLI. По умолчанию запрос отклонён, с NODE_TLS_REJECT_UNAUTHORIZED=0 только в команде получены ответы. Проверены HOME, workspace с runtime, команда, доступные аргументы и stderr, удаление HOME после остановки. Подключение бинарника из внешнего тома давало Permission denied. Установка в образ устранила отказ. Запуск сервиса через очередь задач не проводился.

Версия npm latest по `npm view @qwen-code/qwen-code version` — 0.33.1. Обновлены Dockerfile, Compose и проверка версии. `git diff --check` выполнен.

### Повторная проверка собранного worker-runtime

Собран локальный linux/arm64 из текущего рабочего дерева командой `docker build -f deploy/backend.Dockerfile --target worker-runtime --build-arg HGSDLC_BUILD_COMMIT=$(git rev-parse HEAD) -t hgsdlc-worker-runtime:qwen-0331-check .`. ID образа начинается с `87c02a8a46f0`. Установка через npm из Dockerfile, `qwen --version` вернул 0.33.1, UID 10001.

Оба запуска прошли с `docker run --rm --network none`. Прямой `node testing/tools/qwen-env-smoke.mjs` в контейнере с подключёнными скриптом и Dockerfile дал 8/0/0. В JUnit для qwenLandlock использованы распакованные BOOT-INF/classes и BOOT-INF/lib из /app/app.jar перед тестовым classpath, штатный supervisor и tmpfs для кеша зависимостей. Получено 1/0/0, включая отказ TLS по умолчанию, успех с явной командой, переключение моделей, проверку утечек и удаление HOME.
