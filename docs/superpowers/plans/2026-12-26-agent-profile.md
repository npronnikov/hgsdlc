# Профиль агентов worker — Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Задавать настройки всех CLI одним файлом и выбирать общий источник авторизации двумя переменными worker, убрав настройку agent settings JSON из Runtime.

**Architecture:** Worker читает YAML при старте и выбирает секцию по фактическому агенту каждого запуска. Подготовка рабочего каталога получает только публичные настройки. Адаптер запуска ACP подключает авторизацию отдельно перед созданием процесса.

**Tech Stack:** Java 21, Spring Boot, Jackson YAML, JUnit 5, React, TypeScript, Vitest, Compose, Kubernetes.

---

## Контракт и границы

Обе переменные задаёт оператор один раз на worker. Префикс проекта — `HGSDLC_`. При выборе другого агента нужны только его ID и соответствующая секция в том же файле.

| Роль | HGSDLC_AGENT_PROFILE_FILE | HGSDLC_AGENT_AUTH_MODE | Результат |
|---|---|---|---|
| standalone | отсутствует | по умолчанию local | Локальные настройки и вход пользователя процесса |
| standalone | задан | local | Настройки из секции агента и локальный вход |
| standalone | задан | profile | Те же правила выбора учётных данных, что у отдельного worker |
| worker | обязателен | по умолчанию profile | Только авторизация из профиля. Явный local запрещён |
| api | не требуется | не требуется | Приложение запускается без доступа к файлу |

Ошибки старта — неизвестный режим, явно заданный нечитаемый файл, profile без файла, ошибочный YAML, запрещённая комбинация роли и режима. Ошибка конкретного запуска до создания процесса — в profile нет секции выбранного агента, источника или доступных учётных данных. Остальные агенты доступны. В local отсутствующая секция допустима. Пустой файл отличается от отсутствующей переменной и вызывает ошибку старта. Переход на личный вход при ошибке profile запрещён.

Из Runtime уходят редактор, шаблон, переключатель и их поля API. Сохраняются выбор агента и модели, команда запуска, настройка login shell, проверка агента, настройки узлов и привязки MCP. Проверять продолжение сессий только для Run, созданных после установки в том же режиме авторизации. Перенос и возобновление прежних Run вне задачи. Вне задачи миграция данных, индивидуальный режим агента, обновление файла на лету, изменение маршрутизации worker, общая очистка ENV, Landlock и переработка интерфейса. Не редактировать соседний план окружения и пользовательские изменения в сервисе шагов.

### Предлагаемый формат первой версии

Это проект схемы для проверки на CLI в шаге 1. Верхний уровень содержит только идентификаторы агентов. `settings` — необязательный объект в формате конкретного агента. `auth` указывает источник. У всех секций один режим. Смена агента в Runtime не меняет переменные процесса worker. Ссылки разрешаются относительно каталога YAML. В примере файлы с ключами содержат только значение ключа.

```yaml
qwen:
  auth:
    type: settingsFile
    file: qwen/settings.json
gigacode:
  auth:
    type: settingsFile
    file: gigacode/settings.json
codex:
  settings:
    sandbox_mode: workspace-write
  auth:
    type: apiKeyFile
    file: codex/api-key
claude:
  settings:
    includeGitInstructions: true
  auth:
    type: apiKeyFile
    file: claude/api-key
```

Для local достаточно секций с одним `settings`. Секция `auth` в local считается конфликтом. Для проверки кластерного запуска в standalone взять кластерный YAML и выбрать `profile`. Отсутствие `settings` отключает запись управляемого проектного JSON, сохраняя авторизацию. Внешний файл Qwen с авторизацией и генерируемый проектный JSON имеют разное назначение. Ключи и токены допускаются только во внешнем источнике. Для первого выпуска в profile проверить указанные выше варианты. Подтверждение входа по личной подписке требуется для local.

При чтении settings соблюдать приоритет явного выбора модели в узле. Для настроек поведения использовать секцию выбранного агента. Для авторизации использовать общий режим. Поддержку GigaCode проверять вместе с Qwen, сохраняя ID gigacode для собственных путей и профиля. При переключении с Qwen на Codex путь и режим остаются прежними.

## 1. Зафиксировать поведение CLI и проверить источники

Пути далее относительно корня. Сокращения для Java-пакетов

| Имя | Каталог |
|---|---|
| W | `backend/worker/src/main/java/ru/hgd/sdlc` |
| O | `backend/modules/orchestration/src/main/java/ru/hgd/sdlc/application` |
| X | `backend/modules/orchestration/execution/src/main/java/ru/hgd/sdlc/application/execution` |
| R | `backend/modules/runtime-settings/src/main/java/ru/hgd/sdlc/application/settings` |
| A | `backend/control-plane/src/main/java/ru/hgd/sdlc/adapters/rest/settings` |
| T | `backend/standalone/src/test/java/ru/hgd/sdlc` |
| U | `backend/worker/src/test/java/ru/hgd/sdlc` |
| F | `frontend/src/domains/platform/settings` |

- [x] Зафиксировать исходные результаты команд из шагов 2–5. Для воспроизведения использовать фиктивные маркеры и временный HOME. Исключить вывод реальных ключей и содержимого локальных профилей.
- [x] В `T/adapters/plugin/agent/acp/AcpProcessLauncherTest.java` расширить тестовый ACP-процесс. Проверять только наличие ожидаемого маркера, отсутствие чужого и расположение конфигурации. Две последовательные команды qwen → codex на одном worker должны получить разные настройки при неизменных переменных JVM.
- [x] Проверить Qwen 0.20.1 из `deploy/backend.Dockerfile` и фактическую поставку GigaCode через initialize и session/new. Для local проверить отдельно OAuth и пользовательский settings.json. Проверить чтение пользовательского профиля с отдельным runtime, работу с read-only файлом и сохранение истории только внутри Run. Зафиксировать поддерживаемые имена HOME и RUNTIME_DIR для обеих поставок.
- [x] Проверить мосты Codex и Claude с тестовыми ключами через управляемую точку проверки провайдера. Проверить доступ к модели после session/new. Для Codex установить, требуется ли ACP authenticate. Для Claude проверить отсутствие интерактивного запроса подтверждения ключа. Успех initialize сам по себе не подтверждает вход. При расхождении исправить способ передачи внутри соответствующего адаптера до выпуска.

- [x] До включения обязательного profile обновить тестовые контексты с ролью worker. Передать им временный YAML с фиктивным источником через тестовый Environment. Отдельно оставить отрицательный тест старта без файла для роли worker.

### Журнал шага 1

Ветка `feature/agent-profile`, исходный HEAD `4400052b97aefa1ed31f974fd881f31a618b4cdf`. Ветка старта опережала удалённую на один коммит. Изменений отслеживаемых файлов не было. Исходные неотслеживаемые файлы и контрольная сумма сервиса шагов приведены ниже.

- `1c91962a8204e785feabbe829ceb8856704a46d9` docs/superpowers/plans/2026-12-26-agent-env.md
- `1c6d253c019fb7a4e6d71887c4bcda0a9893f890` docs/superpowers/plans/2026-12-26-agent-landlock.md
- `f68ab847d6f7a5be0400f1b7d918165195285edc` docs/concepts/digital-employees.md
- `af32ff5c14fb3391efe30039775bb808f01a514a` backend/modules/orchestration/execution/src/main/java/ru/hgd/sdlc/application/execution/service/RunStepService.java

- На исходной реализации 88 тестов worker, 122 standalone и 18 PostgreSQL прошли при `JAVA_TOOL_OPTIONS=-Djava.io.tmpdir=/private/tmp`. До этого в AgentMcpDiagnosticsAdapterTest пути /var и /private/var одного каталога сравнивались как строки. В настройках frontend прошли 208 тестов. Проверка последовательного запуска входит в 122 теста standalone.
- Изолированный HOME, случайные маркеры и HTTP-имитатор на loopback. Qwen 0.20.1 прошёл initialize, session/new и session/prompt с ответом SSE. В обоих случаях (личный settings.json и QWEN_HOME) имитатор принял нужный ключ, история jsonl появилась в QWEN_RUNTIME_DIR. С фиктивным oauth_creds.json пройдена только инициализация сессии. Qwen заменяет settings.json даже при правах 0400 в доступном для записи каталоге, включая замену симлинка. При режиме каталога 0500 процесс завершился до initialize. При `"$version": 4` ссылка на read-only settings.json сохранилась, права и содержимое остались прежними, история записана только в runtime. Для старого формата требуется подготовить временную копию вне проекта с правами доступа только для владельца и сохранить источник read-only.
- codex-acp 1.1.4 с пустым CODEX_HOME и CODEX_API_KEY вернул -32000 при session/new. Отдельно проверены authenticate с методом api-key и DEFAULT_AUTH_REQUEST с methodId api-key. В обоих случаях получен запрос /v1/responses с ожидаемым ключом. Для локального имитатора понадобился openai_base_url в config.toml. Мост создаёт auth.json в CODEX_HOME.
- claude-agent-acp 0.117.0 с ANTHROPIC_API_KEY отправил запрос /v1/messages без подтверждения. После проверки заголовков имитатор сначала отвечал HTTP 400, затем с ответами SSE оба моста завершили session/prompt. Проверки через worker остаются открытыми.
- По уточнению заказчика GigaCode проверяется через Qwen 0.20.1. Имена переменных GIGACODE_HOME и GIGACODE_RUNTIME_DIR образуются заменой префикса. Отдельной поставки нет. Проверка адаптера с разными ID остаётся в шаге 3.
- Запуск ./gradlew postgresTest пересёкся с пересборкой тестов standalone. У BenchmarkCommandReceiptsPostgresTest Spring не нашёл ресурс класса. Нужен изолированный повтор. В проверке контекстов 81 тест прошёл, один ожидаемо упал из-за успешного старта без профиля.
- До реализации `./gradlew test --continue` с JAVA_TOOL_OPTIONS дал два падения из-за строки JVM в stderr дочерних процессов и четыре в AssistantStreamJournalIntegrationTest (ответ done вместо error, журнал SUCCESS вместо FAILURE и расхождение списка событий). Параллельная запись XML второго Gradle помешала сформировать часть отчётов. Повтор с TMPDIR=/private/tmp устранил ошибки stderr. Отдельный старт worker без YAML до реализации прошёл, отрицательный тест закономерно красный. В тестах окружения и процесса 100 прошли, два пропущены по ОС, один ожидаемо красный.
- Frontend: npm test — 3121 прошёл, 4 пропущены. npm run typecheck, lint (17 предупреждений), build прошли. Обе проверки bash -n, git diff --check и docker-compose -f deploy/compose.split.yaml config --quiet прошли. Для Compose использовано изолированное окружение, заполненное временными значениями.


## 2. Загрузить профиль на стороне worker

**Файлы.** Создать `W/adapters/plugin/agent/profile/AgentProfile.java`, `AgentProfileLoader.java` в том же каталоге, тесты `U/adapters/plugin/agent/profile/AgentProfileLoaderTest.java` и `U/bootstrap/AgentProfileConfigurationTest.java`. Подключить в `W/bootstrap/WorkerProcessConfiguration.java`. Jackson YAML уже подключён в `backend/worker/build.gradle.kts`.

- [x] Написать параметризованные тесты по таблице ролей. Включить неизвестный режим, пустой путь, дубликат ключа, неизвестного агента, список вместо объекта, пустой secret и отсутствие секции. Проверить, что API не открывает файл, а worker с пустой секцией Claude по-прежнему может запустить настроенный Qwen.
- [x] Из `backend/` выполнить `./gradlew :worker:test --tests '*AgentProfile*'`. Сначала подтвердить отсутствие реализации, затем получить зелёные тесты после следующих пунктов.
- [x] В конфигурации роли использовать `ApplicationRole.read(environment)` и действующий `RuntimeRole`. Явно прочитать обе переменные в отдельном методе с @Bean, получающем Environment. Первой строкой метода задать `var role = ApplicationRole.read(environment);`. Оставить в загрузчике только признак отдельного worker, чтобы он не зависел от bootstrap. Проверять обязательность файла при старте до готовности worker.

```java
String mode = environment.getProperty("HGSDLC_AGENT_AUTH_MODE",
        role == ApplicationRole.WORKER ? "profile" : "local");
String file = environment.getProperty("HGSDLC_AGENT_PROFILE_FILE");
return AgentProfileLoader.load(file, mode, role == ApplicationRole.WORKER);
```

- [x] Разобрать YAML один раз. Включить строгую проверку повторных ключей и лишних документов. Для секции разрешить только settings и auth, для auth только type и file. Проверить совместимость типа с агентом. Разрешать относительные ссылки внутри каталога профиля с проверкой реального пути, включая проекцию Kubernetes Secret. Пустой и недоступный источник проверять перед запуском выбранного агента.
- [x] Разделить доступ к публичным настройкам и к источнику авторизации. Возвращать копию объекта settings. Исключить из него ключи, токены, выбор иного источника авторизации и произвольное переназначение путей профиля. Проверить поля провайдеров, env, envKey, apiKeyHelper, endpoint и их вложенные варианты по фактической схеме CLI. Для неподдерживаемой комбинации вернуть код ошибки и ID агента. Исключить ввод парсера и значения секретов из исключений и toString.
- [x] Повторить тесты шага 2. Зафиксировать изменение отдельным коммитом `feat(worker): load a shared agent profile and authentication mode`.

Проверка шага 2. Сначала compileTestJava остановился на отсутствии AgentProfile и метода agentProfile. После реализации прошли 48 тестов AgentProfile и 13 тестов контекстов standalone. В том числе подтверждён отказ отдельного worker без файла. При повторном запуске использован TMPDIR=/private/tmp.

## 3. Применить настройки и авторизацию при каждом запуске

**Файлы.** `O/settings/AgentWorkspaceConfiguration.java`, `X/support/RunWorkspaceBootstrap.java`, `X/service/AiNodeExecutionService.java`, `W/bootstrap/WorkerRunWorkspaceConfiguration.java`, `W/bootstrap/WorkerSettingsConfiguration.java`, `W/adapters/plugin/agent/acp/{AcpProcessLauncher,ClaudeRunProfile,AcpAgentModelProbe}.java`, `W/adapters/plugin/agent/mcp/AgentMcpProbe.java`. Создать `W/adapters/plugin/agent/profile/AgentLaunchProfile.java`. Сохранить границу зависимостей между orchestration и worker.

- [x] В `T/runtime/application/RunWorkspaceBootstrapTest.java` заменить источник тестовых JSON на профиль. Проверить четыре ID, отсутствие секции, удаление старого управляемого файла при повторе, защиту от симлинков, отсутствие секретов в workspace и удаление посторонних MCP-серверов. Сохранить проверку отсутствия файла до подготовки AI-узла.
- [x] В `T/adapters/plugin/agent/acp/{AcpProcessLauncherTest,AcpAgentModelProbeTest}.java`, `U/adapters/plugin/agent/acp/ClaudeRunProfileTest.java` и `U/adapters/plugin/agent/mcp/AgentMcpDiagnosticsAdapterTest.java` задать конфликтующие маркеры для окружения, локального профиля и выбранного файла. Проверить local, profile, отсутствие источника при действующем локальном входе и отсутствие запуска CLI после ошибки.
- [x] Запустить из `backend/` и подтвердить, что новые проверки выявляют текущие расхождения.

```sh
./gradlew :standalone:test --tests '*RunWorkspaceBootstrapTest' --tests '*AcpProcessLauncherTest' --tests '*AcpAgentModelProbeTest' --tests '*AssistantAcpAdapterChatModelCatalogTest'
./gradlew :worker:test --tests '*ClaudeRunProfileTest' --tests '*AgentMcpDiagnosticsAdapterTest' --tests '*McpWorkspaceMaterializerTest' --tests '*NativeAgentMcpProbeTest' --tests '*AcpMcpSessionTest'
```

- [x] Заменить чтение JSON и флага из БД в `RunWorkspaceBootstrap.runtimeSettings` портом в `O/settings/AgentProjectSettings.java`. Реализацию зарегистрировать в worker. Сохранить выбор агента из Run, атомарную запись, проверку путей, список обязательных артефактов и фильтр MCP. Подключить один порт в обоих местах записи в bootstrap и при вызове перед AI-узлом. Удалить из AgentWorkspaceConfiguration методы получения старого флага и JSON в шаге 4. Для рабочего каталога возвращать только JSON настроек.

```java
@FunctionalInterface
public interface AgentProjectSettings {
    // null означает отсутствие управляемого файла для этого агента.
    String settingsJson(String codingAgent);
}
```

- [x] В `AcpProcessLauncher` перед созданием процесса использовать одну подготовку профиля для startRun, startTransient и startDiagnostic. Передавать ID фактически запускаемого агента, включая Assistant, проверку моделей, MCP и Judge. Для Assistant и проверки моделей подготовить временные settings до чтения конфигурации CLI. В диагностике подключать необходимые параметры провайдера через изолированный пользовательский профиль, сохраняя проверку отсутствия проектных файлов в AcpMcpSessionTest. Сохранить отдельные временные каталоги и ограничения диагностики MCP. В `AgentMcpProbe.Request.start` передавать секреты только в карту окружения конкретного процесса. В строке команды допустимы только несекретные пути.
- [x] В `AgentLaunchProfile` формировать окружение заново для каждого запуска. В profile исключить альтернативные учётные данные из наследуемого окружения, домашнего каталога, login shell, настроек проекта и старых файлов сессии. Проверить итоговый результат после Bash. Для теста login shell использовать временный профиль с фиктивным ключом. Убедиться, что CLI получает исключительно ключ выбранной секции либо запуск прерывается до старта CLI. Для неподдерживаемой команды, переопределяющей авторизацию, завершать проверку до запуска. Сохранить настройку команды и login shell в Runtime. Общие правила окружения Git, shell-задач и супервизора находятся за рамками плана.
- [x] Qwen и GigaCode используют общий адаптер с разными ID. В `AcpProcessLauncher.modelProbeEnvironment` распространить подготовку хранилища Qwen на `gigacode`. В `AcpAgentModelProbeTest` проверить оба ID в local и profile с разными маркерами провайдера и раздельными каталогами. Сохранить пары переменных QWEN и GIGACODE и отдельное хранилище каждого Run. В local дать доступ к пользовательским настройкам и OAuth при изолированной истории. В profile подключить только указанный settingsFile как пользовательскую конфигурацию CLI за пределами workspace. Для Qwen после очистки в `configureQwenStorage` подготовить из `qwen.auth.file` доступный только для чтения файл `$QWEN_HOME/settings.json` за пределами workspace. В `QWEN_HOME` передать каталог этого файла, в `QWEN_RUNTIME_DIR` — отдельный каталог Run. Проверить, что файл с ключом не попал в проектный JSON, архив и журнал.
- [x] Codex в local сохраняет ссылку Run и копию для ассистента по `openspec/specs/assistant-acp-launch/spec.md`. В profile исключить обращение к личному auth.json. Передавать ключ через CODEX_API_KEY с учётом результата шага 1. Сохранить CODEX_HOME, CODEX_CONFIG и проверку `R/CodexRuntimeSettings.java`.
- [x] В `ClaudeRunProfile.configure` применить выбранный режим для основного Run. В `ClaudeRunProfileTest` проверить оба режима с действующим личным входом, в `AcpProcessLauncherTest` проверить окружение процесса Claude через `startRun`. Claude в local сохраняет secure storage, primaryApiKey и пользовательские правила, команды, skills и agents. В profile подготовить отдельный каталог авторизации, исключить чтение глобального входа и передать ANTHROPIC_API_KEY из файла только процессу Claude. Сохранить очистку settings.local.json и порядок применения settingSources.
- [x] Повторить команды шага 3. Убедиться, что две параллельные сессии имеют разные пути, а session/load того же Run находит прежнюю историю. Проверить возобновление после Gate, отсутствие подмены авторизации при повторе и отсутствие запуска при пропавшем источнике. Коммит `feat(worker): apply the selected agent profile across ACP launches`.

### Проверочная матрица запуска

Один и тот же тестовый профиль должен дать одинаковый источник входа во всех столбцах. Использовать тестовые значения, сверять только идентификатор ожидаемого источника.

| Сценарий | Run и повтор | Ассистент | Проверка моделей | Диагностика MCP |
|---|---|---|---|---|
| local без YAML | Личный вход, отдельная история | Личный вход | Личный вход | Личный вход с изоляцией диагностики |
| local с settings | Свои настройки и личный вход | Та же секция | Модели этой секции | Тот же провайдер |
| profile с конфликтующим личным входом | Источник профиля | Источник профиля | Источник профиля | Источник профиля |
| profile без источника выбранного агента | Ошибка до старта | Ошибка до старта | Ошибка проверки | Ошибка проверки |

Повторить для каждого ID, проверяя выбор секции фактически запускаемого агента. Для Qwen и GigaCode задать разные маркеры. Для Claude проверить отдельно все три переменные, для Codex — ссылку и копию auth.json. Проверить отсутствие значений из auth в JSON, аргументах, stderr и сообщении API. Проверку утечек выполнять на фиктивных маркерах.

### Сквозная проверка авторизации в profile

- [x] Запустить через worker реальные Qwen, Codex и Claude с поставляемыми ACP-мостами. Для каждого агента подготовить временный HOME и разные фиктивные ключи в личном профиле, унаследованном окружении и файле выбранной секции YAML. Направить запросы только на локальный имитатор провайдера. После `session/new` отправить запрос к модели. Имитатор должен принять ключ выбранной секции и отклонить остальные. Сверять источник в памяти, записывать только результат и версию CLI и моста.
- [x] Для Qwen проверить, что `$QWEN_HOME/settings.json` читается из выбранного read-only источника, а история пишется в каталог Run. Для Codex начать с пустого `CODEX_HOME` и проверить выбор входа по `CODEX_API_KEY`, включая `authenticate`, если он нужен по результатам шага 1. Для Claude проверить использование `ANTHROPIC_API_KEY` без интерактивного подтверждения.
- [x] Для каждого агента повторить проверку с новым Run и отсутствующим файлом авторизации при сохранённых личных настройках. Проверить отказ worker до создания процесса CLI и отсутствие запросов к провайдеру. Зафиксировать команду воспроизведения и результаты обеих проверок для каждого агента.

Проверка шага 3. Оба прогона до реализации упали на отсутствии конструктора ClaudeRunProfile с параметром профиля. При первом запуске новых тестов 185 прошли, три упали. Изменён порядок подготовки локального профиля Qwen и GigaCode при проверке моделей. Для устранения расхождения /var и /private/var передан java.io.tmpdir только тестовым JVM через init script Gradle. При проверке диагностики четыре теста остановили процесс до записи маркера. Исправлена синхронизация через initialize. Итоговый расширенный прогон с тестами Gate и продолжения сессии — 214 standalone и 92 worker, все прошли.

Сквозной прогон выполнялся через собранный класс AcpProcessLauncher worker, с локальным имитатором SSE и временной обёрткой для направления запросов на loopback. Использованы поставка Qwen 0.20.1 и установленные для проверки codex-acp 1.1.4 и claude-agent-acp 0.117.0. В образе по умолчанию есть только Qwen. Для каждого CLI запускался `python3 resume.py <agent>` из временного каталога проверки. Скрипт создаёт временные HOME, профиль и конфликтующие учётные данные, компилируемый стенд запускает startRun, session/new, session/prompt, останавливает процесс, запускает его повторно с session/load, удаляет файл и проверяет новый Run. Qwen получил ответ /v1/chat/completions, Codex — /v1/responses и Claude — /v1/messages. Все три запроса использовали выбранный источник. Все три CLI восстановили идентификатор сессии. После удаления источника ни один CLI не запустился. Отдельно проверены ссылка на исходный settings.json Qwen версии 4 с правами 0400 и история в .qwen/runtime. Фиктивные маркеры не обнаружены в выводе стенда и файлах проекта. Проверка GigaCode выполнена на уровне общего адаптера по согласованию с заказчиком.

## 4. Удалить старый источник настроек и элементы интерфейса

**Backend.** `A/{SettingsController,SettingsRestMapper}.java`, `R/command/UpdateRuntimeSettingsCommand.java`, `R/{SettingsService,RuntimeSettingsAssembler,AgentWorkspaceSettings,SystemSettingStore,SettingsNormalizer,AgentTemplateLoader}.java`, `W/application/assistant/service/AdminPageContextResolver.java`. Удалить неиспользуемые шаблоны из `backend/modules/runtime-settings/src/main/resources/runtime/agent-settings-json/`. Сохранить загрузку команд запуска. В AgentTemplateLoader оставить agentLaunchCommandKey и defaultAgentLaunchCommand с их зависимостями.

**Frontend.** `F/ui/RuntimeSettingsSection.tsx`, `F/hooks/useSettings.tsx`, `F/first-run/useFirstRunAgent.ts`, `F/lib/settingsDefaults.ts`, `F/model/types.ts`, `F/api/settingsApi.ts`, `frontend/src/shared/i18n/locales/{ru,en}.json`.

- [x] В `SettingsRestMapperTest`, `RuntimeSettingsAssemblerTest` и `SettingsServiceTest` проверить отсутствие трёх полей в Runtime и ответе команды агента, сохранение выбора модели и команды, отсутствие чтения старых ключей. В `F/hooks/useSettings.test.tsx` и `F/first-run/FirstRunSetupEntry.test.tsx` проверить загрузку, смену агента, Load Defaults, сохранение и первый запуск.
- [x] Из `backend/` выполнить `./gradlew :standalone:test --tests '*SettingsRestMapperTest' --tests '*RuntimeSettingsAssemblerTest' --tests '*SettingsServiceTest'`. Из `frontend/` выполнить `npm test -- src/domains/platform/settings`. Убедиться, что новые проверки фиксируют старые поля.
- [x] Удалить `agent_settings_json`, `agent_settings_json_enabled`, `agent_settings_json_template` из DTO, сборки ответов, команд записи и контекста ассистента. Удалить только связанные с ними операции хранения и шаблоны. Прежние строки БД не читать. Сохранить ключи команд запуска и login shell. Обновить конструкторы и тестовые фикстуры всех модулей.
- [x] В `RuntimeSettingsAssembler.ModelCatalogFingerprint` убрать зависимость от удалённых полей. Сохранить реакцию на смену агента, команды и login shell. Для применения изменённого файла предусмотреть перезапуск worker и штатное действие «Проверить агента» после обновления всех worker. В `T/bootstrap/WorkerModelCatalogPostgresTest.java` проверить обновление списка моделей после такой проверки. Сохранить текущий общий каталог. При наличии Docker из `backend/` выполнить `./gradlew :standalone:postgresTest --tests '*WorkerModelCatalogPostgresTest'` и убедиться, что тест выполнился.
- [x] Удалить редактор, переключатель, вставку шаблона, локальные значения по умолчанию, зависимость проверки моделей от JSON и связанный текст на двух языках. Проверить в мастере первого запуска, что запросы выбора агента и модели формируются без удалённых полей. Сохранить загрузку стандартной команды.
- [x] Повторить обе команды и проверить `rg -n 'agent_settings_json|agentSettingsJson|AgentSettingsJson|enableSettingsInit' frontend/src backend -g '*.java' -g '*.ts' -g '*.tsx' -g '*.json'`. Разобрать каждое совпадение, отдельно проверить аудит материализации и исторические записи. Коммит `refactor(settings): remove runtime agent JSON editing and storage`.

Шаг 4. До удаления настроек три новые проверки backend упали из 38, в интерфейсе пять из 211. После удаления прошли все 37 тестов трёх указанных масок (включая McpSettingsServiceTest), 212 тестов настроек frontend и 204 теста расширенной выборки. Проверка Codex перенесена из устаревшей команды в тесты YAML. Устаревший вызов конструктора RuntimeSettings в PublicationServiceTest исправлен. Первое выполнение PostgreSQL упало на неподдерживаемом составном имени метода Spring Data. Явный JPQL с locate исключает старые строки при чтении. После этого 17 из 18 проверок прошли, при удалённой проверке моделей Qwen ответил 503. В фикстуре worker был только codex и тестовая команда с source. Добавлены тестовые настройки Qwen и отдельный исполняемый мост. Повтор WorkerModelCatalogPostgresTest прошёл 18 из 18, пропусков нет.

Поиск старых полей оставил отрицательные проверки API, тестовые фикстуры старых ответов, исключение исторических строк из запроса и код события аудита agent_settings_json_materialized. Это событие фиксирует путь и ID агента при подготовке рабочего каталога. Исторический аудит и данные БД не переписывались.

## 5. Подключить профиль в развёртывании и проверить результат

**Файлы.** `deploy/install-local.sh`, `deploy/backend-entrypoint.sh`, `deploy/compose.split.yaml`, `deploy/.env.split.example`, `deploy/k8s-split/roles/worker.yaml`, `deploy/k8s-split/README.md`, `deploy/k8s/stand-worker.yaml`, `deploy/k8s/README.md`, `docs/user-guide/getting-started/coding-agents.md`, `docs/user-guide/reference/runtime-settings.md`, `docs/spec/execution/workspace_initialization/spec.md` (REQ-004), `docs/spec/execution/acp_runtime.md`, `backend/standalone/src/main/resources/assistant/skills/settings.md`.

- [x] В `deploy/install-local.sh` для Compose и Kubernetes подготовить каталог с `profile.yaml` и указанными в нём файлами. В Compose передать путь к каталогу через `.env` и экспорт при запуске. В Kubernetes создать из каталога версионированный Secret с `immutable: true` и подставить его имя в манифест worker. При повторной установке той же версии использовать существующий Secret. Если содержимое изменилось, потребовать новую версию. Обновить справку скрипта. Проверить обе установки с чистым каталогом состояния и повторный запуск с тем же профилем. Для профиля только с Codex проверить готовность двух worker без файла Qwen.
- [x] Проверить старт общего entrypoint с фиктивным Codex-профилем без файла Qwen и обычный standalone с локальным Qwen. Заменить обязательную проверку settings.json Qwen для worker и standalone с профилем проверкой выбранного файла. Сохранить действующий запуск standalone с локальным монтированием Qwen. Проверить итоговый манифест обоих вариантов Kubernetes с учётом общих ресурсов.
- [x] Закрепить тестом старта worker на чистой БД профиль только с `codex`. До сохранения выбора агента в Runtime дождаться регистрации worker в `READY`. Проверить, что значение по умолчанию `qwen` само по себе не запускает CLI и не требует секции Qwen. Запрос проверки моделей для отсутствующего Qwen должен завершиться ошибкой до старта процесса. Worker остаётся в `READY` и принимает проверку Codex без перезапуска.
- [x] В Compose split заменить прежний mount Qwen каталогом только для чтения. В Kubernetes монтировать весь Secret с `profile.yaml` и файлами из его секций только в worker, без subPath одного settings.json. В примере Secret использовать плоские имена файлов и соответствующие ссылки YAML. Исключить обязательность Qwen при наличии только Codex. Пример окружения контейнера worker

```yaml
environment:
  HGSDLC_AGENT_PROFILE_FILE: /run/secrets/hgsdlc-agents/profile.yaml
  HGSDLC_AGENT_AUTH_MODE: profile
```

### Чистая установка и первый запуск в Kubernetes

- [x] Использовать `export KUBECONFIG=/Users/nick/.kube/config`. Перед установкой сверить `kubectl config current-context` и `kubectl --context hgsdlc-local get nodes`. Целевой контекст — `hgsdlc-local`. Для повторного создания локального тестового кластера зафиксировать способ его создания, параметры сети, узла и хранилища. Убедиться, что он выделен под эту проверку. Пересоздать тестовый кластер с чистыми томами и повторно проверить контекст и готовность узла. Если в кластере есть посторонние ресурсы, создать отдельный одноразовый кластер с собственным контекстом в том же kubeconfig и явно указывать его в командах.
- [x] В `deploy/install-local.sh` и тестовом overlay учесть фактический контекст, имя узла, способ загрузки свежесобранных образов и доступный StorageClass. Проверить также вызовы provisioning и port-forward. Сохранить стандартные значения для Docker Desktop. Развернуть по очереди `deploy/k8s` и `deploy/k8s-split` с отдельными пустыми БД и workspace для каждого варианта. Использовать профиль только с Codex и тестовый источник авторизации. Не заполнять настройки агента через API или начальные данные.
- [x] Для каждого варианта до открытия мастера дождаться готовности двух Pod worker и регистрации обоих worker в `READY` через API. Проверить чтение непустого файла профиля в обоих контейнерах worker и отсутствие монтирования Secret профиля у API. Зафиксировать UID Pod и счётчики перезапусков.
- [x] В мастере первого запуска проверить предложенный по умолчанию Qwen. Убедиться, что ошибка отсутствующей секции позволяет выбрать Codex. Выбрать Codex, выполнить «Проверить агента», получить список моделей, сохранить модель и завершить мастер. После обновления страницы убедиться, что выбор сохранён. Выполнить новый тестовый Run с Codex. Сверить UID Pod, счётчики перезапусков и состояние обоих worker с исходными. Зафиксировать команды, версии образов и результаты по каждому варианту без значений секретов.

### Ротация и итоговая проверка

- [x] В обеих инструкциях Kubernetes описать ротацию профиля и ключей. Создать новый Secret с `immutable: true` (например, `hgsdlc-agents-v2`) со всеми файлами профиля. Заменить `volumes[].secret.secretName` в шаблоне Pod StatefulSet `hgsdlc-worker` и применить манифест. Дождаться `kubectl rollout status statefulset/hgsdlc-worker` в нужном namespace и выполнить «Проверить агента». До успешной проверки сохранить прежний Secret и действующий ключ для отката. При ошибке вернуть прежнее имя Secret и дождаться готовности всех worker. После успешной проверки отозвать заменённый ключ и удалить прежний Secret.
- [x] Проверить ротацию на двух worker с фиктивными маркерами. В версии v2 сменить имя файла ключа и ссылку на него в YAML. Пока обновлён один Pod, проверить выбор источника в каждом Pod по маркеру. Старый Pod должен использовать v1, новый — v2. После завершения обновления оба должны использовать v2. Проверить откат до отзыва ключа. Значения ключей в отчёт не выводить.
- [x] Обновить инструкции подключения, REQ-004 и подсказки ассистента. Описать три сценария standalone, обязательный профиль worker, поведение при отсутствии секции, перезапуск и повторную проверку моделей. Привести пример локального запуска с тем же YAML и `profile`. Сохранить прежние инструкции выбора модели и запуска диагностики.
- [x] Из `backend/` выполнить `./gradlew test`, при наличии Docker — `./gradlew postgresTest`. Из `frontend/` выполнить по отдельности `npm test`, `npm run typecheck`, `npm run lint`, `npm run build`. Проверить `bash -n deploy/backend-entrypoint.sh`, `bash -n deploy/install-local.sh` и `git diff --check`. Ожидается успешное завершение каждой команды.
- [x] Из корня в тестовом окружении с заполненными переменными Compose выполнить `docker compose -f deploy/compose.split.yaml config --quiet`. Проверить запуск отдельного worker с профилем и отказ при local. В standalone повторить тот же профиль с profile и затем настройки без auth с local. Для каждого поставляемого CLI сверить выбранную модель, источник входа, Run, ассистента, список моделей и проверку MCP. Отдельно записать версии и фактически проверенные варианты GigaCode. Не сохранять значения секретов.
- [x] Проверить итоговый diff. В нём должны быть только изменения, обслуживающие две переменные, выбор секции, удаление старой настройки, тесты и соответствующие инструкции. Коммит `chore(deploy): mount the worker agent profile and document launch modes`.

### Приёмка шага 5

Установщик проверен на Docker Desktop с новым каталогом состояния для каждого варианта. `bash deploy/install-local.sh compose "$state"`, повтор с `--skip-build`, `bash deploy/install-local.sh kubernetes "$state"` и повтор с `--skip-build`. Для профиля передан путь `HGSDLC_AGENT_PROFILE_FILE`. Профиль содержит одну секцию Codex. При повторном запуске установка применяет ту же версию, изменение содержимого без смены имени отклонено. Оба worker в Compose готовы. Проверены `docker compose --env-file "$state/.env" -f deploy/compose.split.yaml config --quiet`, read-only mount каталога и отсутствие профиля у API. В шести проверках entrypoint в Docker worker с профилем прошёл, без файла и с local отказал. Standalone прошёл с тем же каталогом в profile и local и отдельно с личным тестовым профилем Qwen без YAML. В этом тесте запуск JVM проверялся через `JAVA_OPTS=-version`.

Выполнены `kubectl config current-context`, `kubectl --context hgsdlc-local get nodes` с указанным KUBECONFIG. В исходном кластере уже шли приложения и БД. Для проверки создан одноразовый стенд `kind create cluster --name agent-profile-check --image kindest/node:v1.36.4 --wait 120s`. Контекст `kind-agent-profile-check`, узел `agent-profile-check-control-plane`, arm64, kind 0.31.0, containerd 2.3.4, сеть Docker kind, Pod CIDR 10.244.0.0/24, `rancher.io/local-path` и класс `hgsdlc-local-retain`. В установщике указаны KUBE_CONTEXT, KIND_CLUSTER и KUBE_NODE. Базовые номера ревизии для обоих вариантов — da1e6746dbf12664ced07088a01357e52fe8ad52. Запись образов через kind load не сработала с форматом конфигурации containerd формата v4. Использована передача `docker image save --platform linux/arm64` в `ctr --namespace k8s.io images import` на выбранном узле. Provisioning PostgreSQL и port-forward выполнены в том же контексте.

Для `deploy/k8s` применён установщик, для `deploy/k8s-split` последовательно применены namespace, database, smoke, workloads и frontend через `kubectl --context kind-agent-profile-check -n "$ns" kustomize` и `apply -f -`. В тестовом overlay изменены адрес узла, теги и префикс ID, число worker split увеличено до двух. Для каждого варианта созданы пустые БД и отдельные PVC. API sha256:610d0099d7f6c8b9fa415afea755c3a34d9815cec6349c99ff72ab8986c3f2f7, frontend sha256:c418b466cb72db6f8114919063a484db3414ab8f0dd48e409168bed61335ff2c, worker с тестовым мостом sha256:8df4dee694f2187acbcf31175d61305aca92a3f8e0cf0d428c18176522e31dac. Над базовым worker собран временный образ с codex-acp 2.6.0 и маршрутизацией к имитатору внутри namespace. Для запуска базового моста настроена тестовая обёртка npx. Git и SSE работали внутри стенда. Перед первым открытием Playwright прочитан профиль в двух worker, Secret отсутствовал у API, оба worker зарегистрировались в READY.

| Развёртывание | UID worker-0 и worker-1 при открытии и после нового Run | Перезапуски | Новый Run |
|---|---|---|---|
| hgsdlc | 97b85d07-8508-4b52-8c6c-05ff0c511ee0, 1d97a4a3-8b00-47d2-969a-9fcc0a6d747f | 0 и 0 | completed |
| hgsdlc-worker-v2-split-check | 244bdf17-59b2-4e4f-8752-f637836b0bae, 4f46437c-ac0c-41af-b6ec-5d97a54c9194 | 0 и 0 | completed |

Контекст пользователя восстановлен после создания кластера. В ходе работы выполнен `kubectl --context kind-agent-profile-check get nodes`. Узел Ready. Установщик работает с тем же kubeconfig. Чистая установка основной конфигурации с загрузкой образов заняла 74 с. При пересоздании ожидание удаления namespace превысило 60 с из-за drain двух worker. До повторного запуска подтверждены удаление namespace и состояние Released прежних PV. Сравнение привязок PVC подтвердило разные тома.

В обоих мастерах через Chromium введены параметры тестового Git, загружен сценарий с одной AI-нодой. Предложенный по умолчанию Qwen дал ACP_START_FAILED до старта CLI. В каждой паре без перезапуска выбраны Codex и модель gpt-5.4 из 10 вариантов. После сохранения модели и обновления страницы статус завершён, выбор сохранён, оба worker READY. Новый Run прошёл обе ноды и локальную публикацию. До ротации повторно проверены чтение YAML, отсутствие Secret у API, UID и restartCount. Проверка статуса моделей выполнена через `POST /api/settings/coding-agent/check` и чтение состояния проверки. Первый запрос Run сразу после сохранения в Runtime получил 503 до применения новой ревизии настроек. Повтор после синхронизации выполнился успешно.

В тестовый каталог добавлена контрольная сумма после отказа импорта. Первый Run с codex-acp 1.1.4 остановился с ACP_COMPLETION_UNSUPPORTED. Для контрольного опыта основной namespace создан заново с новыми PVC и мостом 2.6.0 с Codex CLI 0.166.0. На стенде split имитатор принял скрытый каталог Kubernetes `..data` за файл. Исправлен отбор обычных источников. После этого запросы прошли и Run завершился. Эти изменения затронули только стенд.

Проверены отдельные Run через API проекта на исходной паре worker до ротации. В каждом варианте успешно выполнены обе ноды.

В каждом namespace создан immutable Secret v2 с новой ссылкой и именем файла. При `kubectl patch sts hgsdlc-worker` с partition=1 старый Pod использовал v1, новый v2. При partition=0 оба использовали v2. Имитатор подтвердил это отдельными запросами с каждого Pod. После `kubectl rollout status sts/hgsdlc-worker` запрошена проверка Codex и новый Run. Сделан откат до отзыва, оба worker вернулись к v1, повторная проверка вернула 10 моделей. После повторного rollout v2, проверки моделей и удаления v1 имитатор принимал только v2, оба новых Run завершились. Значения источников в отчёт не записывались.

### Сверка режимов и диагностики

Во временном стенде `python3 variants.py <agent> <worker|profile|local|none>` запускает один и тот же Java launcher с режимами отдельного worker, standalone с профилем, standalone с секцией settings и standalone без файла. Тестовые HOME и HTTP-провайдер изолированы. Для каждого варианта выполнены запуск Run, временный процесс ассистента, отдельный запрос моделей и ACP-сеанс с локальным stdio-сервером. Имитатор сверяет источник маркера только в памяти. Поведение личного входа проверено с синтетическими учетными данными. Для local Qwen OAuth проверена только инициализация с синтетическим oauth_creds.json. Вход по реальной подписке не использовался.

| ID | Версия CLI или моста | Модель запроса | Число моделей | Результат |
|---|---|---|---:|---|
| qwen | 0.32.0 | probe | 1 | Все четыре запуска прошли |
| gigacode | Qwen 0.32.0 с отдельным ID и путями | probe | 1 | Все четыре запуска прошли, при profile в секции qwen был отсутствующий источник |
| codex | CLI 0.166.0 и codex-acp 2.6.0 | gpt-5.4 | 10 | Все четыре запуска прошли |
| claude | claude-agent-acp 0.117.0 и SDK 0.3.341 | claude-opus-5-5 | 5 | Все четыре запуска прошли |

Условие успеха — ответ CLI, успешное сравнение каждого запроса с ожидаемым источником, доступность моделей и отсутствие фиктивного ключа в stdout и stderr. Все 16 вариантов прошли. Для GigaCode через `python3 giga.py qwen <mode>` дополнительно проверены переменные GIGACODE_HOME и QWEN_HOME. Для отдельной диагностики использованы `python3 cli-mcp.py <agent> <mode>` и рабочий AcpMcpSession с локальным MCP-сервером. В первой версии временного стенда пропущен initialize в диагностике, после добавления сессия открывается. Codex 1.1.4 не подтвердил подключение через /mcp. На 2.6.0, Claude 0.117.0 и Qwen 0.32.0 проверены инициализация сервера, tools/list и успешный отчёт ACP во всех трёх вариантах standalone. Штатный Qwen 0.20.1 и дополнительная проверка 0.21.1 вернули Method not found для qwen/status/session/resources. Такое же ограничение относится к ID GigaCode на этой поставке. Протокольные методы Qwen и GigaCode различаются. Отдельный дистрибутив GigaCode не предоставлен. В матрице поставок такой результат фиксируется как несовместимая версия.

После удаления v1 оба worker в каждом namespace работают с v2. Последняя проверка вернула 10 моделей. В каждом namespace после неё завершился новый Run, локальный провайдер принял запросы с v2.

Для отдельного теста CLI использованы временные сценарии `python3 variants.py <agent> <worker|profile|local|none>` и `python3 cli-mcp.py <agent> <profile|local|none>`. Уточнение по режимам: worker по умолчанию использует profile. Остальные три варианта выполняются с настройками standalone. Для каждого варианта режим задан через AgentProfileLoader, CLI запущен через AcpProcessLauncher. Проверены startRun, startTransient, modelProbeEnvironment и startDiagnostic. Модель сверена по запросу к локальному HTTP-серверу. В local использованы временные настройки CLI с фиктивным провайдером, в profile — отдельный файл внутри каталога YAML. `python3 giga.py qwen <mode>` повторил эти четыре запуска с ID gigacode и поставкой Qwen. Проверены разные секции, пути и переменные GIGACODE_HOME и QWEN_HOME. Для GigaCode диагностические методы реальной поставки не проверялись. В итоговой матрице использовался совместимый CLI для Qwen.

### Итоговые команды шага 5

| Команда | Прошло | Ошибок | Пропущено |
|---|---:|---:|---:|
| `cd backend && ./gradlew test` | 5601 | 0 | 19 |
| `cd backend && ./gradlew postgresTest` | 663 | 0 | 6 |
| `cd frontend && npm test` | 3125 | 0 | 4 |

Результат Gradle рассчитан по XML всех модулей, включая актуальные отчёты модулей со статусом UP-TO-DATE. В PostgreSQL прошли 19 проверок WorkerModelCatalogPostgresTest, 13 WorkerSplitOwnerHttpPostgresTest и 1 WorkerRolePostgresTest. В Gradle через временный init script для тестовых JVM установлен java.io.tmpdir=/private/tmp, а PATH тестов указывает на системные программы и инструменты сборки без личного CLI хоста. Делать это через JAVA_TOOL_OPTIONS нельзя из-за строки в stderr дочерних процессов. Выполнены `npm run typecheck`, `npm run lint` (0 ошибок, 17 предупреждений), `npm run build`, `bash -n deploy/backend-entrypoint.sh`, `bash -n deploy/install-local.sh` и `git diff --check`. В сборке Vite было предупреждение о размере чанков. В успешной сборке Gradle при остановке тестовой БД осталась ошибка фоновой доставки журнала после закрытия пула.

В первом полном прогоне после изменений упали WorkerModuleContextTest, четыре сценария AssistantStreamJournalIntegrationTest, один сценарий JournalOwnedPathIntegrationTest и проверка разрешённых ошибок AssistantStreamHandlerTest. Тест worker теперь явно проверяет отсутствие устаревшего шаблона, AGENT_PROFILE_INVALID включён в словарь безопасных сообщений. Ассистент видел Qwen реального пользователя через PATH. Изолированная конфигурация тестового процесса восстановила ожидаемую ошибку запуска агента. На следующем прогоне JournalMaskingIntegrationTest прочитал событие Runtime раньше события каталога. Повторный запуск полного набора прошёл, включая все 13 тестов класса. В пользовательском аудите изменений нет. В первом postgresTest WorkerRolePostgresTest запрашивал профиль при старте, а два сценария запуска WorkspaceWorkerProcess не получили бин AgentProfile. Первому передан временный профиль только Codex, во втором контексте зарегистрирован штатный загрузчик. Повтор `postgresTest` прошёл. В тесте чистой БД после настройки через PUT инициировано штатное применение новой ревизии в тестовом контексте, так как фоновые таймеры выключены.

В коде профиля, диагностике и документации сохранена изоляция CLI. Новая ошибка включена в безопасный список, проверены контексты без старого JSON и с обязательным входом worker. Итоговый diff просмотрен относительно исходного HEAD. Проверены контрольные суммы трёх соседних файлов и Git blob сервиса шагов. Соседние файлы остаются неотслеживаемыми.

Для моста Claude использован клиент Claude Code 2.1.341, поставляемый в SDK. Для GigaCode проверены реальные вызовы Qwen с другим ID по согласованию с заказчиком. Для фиксации ошибок не нужны запросы к платным провайдерам. На Docker Desktop собрано ядро worker по ревизии шага 4 и текущему рабочему дереву. Идентификатор исходного Docker-образа worker — sha256:c73a50fd4aaa0d34f5bb4630d7053d9c1675fa4addab4c7d218ed658d8f68ec3. Полная версия Docker-тега указывает на HEAD до коммита шага 5, так как он создаётся после приёмки.
