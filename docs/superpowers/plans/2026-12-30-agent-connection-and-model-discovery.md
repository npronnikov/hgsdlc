# Единый профиль подключения агентов и каталог моделей — Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Оператор один раз задаёт адрес шлюза, файл ключа и начальную модель агента. После проверки пользователь выбирает модели через существующий интерфейс HGSDLC без ручного заполнения каталога.

**Architecture:** Воркер читает закрытый профиль, получает каталог от шлюза, готовит конфигурацию CLI и сверяет варианты выбора с ответом ACP. Один и тот же профиль применяется при диагностике и выполнении. Существующий механизм HGSDLC публикует каталог и выбирает модель Run.

**Tech Stack:** Java 21, Spring Boot, Jackson YAML/JSON, JUnit 5, ACP, Kubernetes Secret, Docker. Точка отсчёта — `master`, `c5d13d72b`.

## 1. Контракт оператора

Оставить `HGSDLC_AGENT_PROFILE_FILE=/run/secrets/hgsdlc-agents/profile.yaml` и `HGSDLC_AGENT_AUTH_MODE=profile`. В Kubernetes один Secret монтируется в контейнер worker только для чтения. Его записи — `profile.yaml`, файлы ключей и, при необходимости, сертификат. Две секции могут ссылаться на один ключ. Оператор задаёт только используемые секции.

```yaml
qwen:
  connection:
    baseUrl: https://gateway.example.org/anthropic
    apiKeyFile: gateway.key
    defaultModel: GLM-5.2
    caFile: gateway.pem
gigacode:
  connection:
    baseUrl: https://gateway.example.org/anthropic
    apiKeyFile: gateway.key
    defaultModel: GLM-5.2
    caFile: gateway.pem
claude:
  connection:
    baseUrl: https://gateway.example.org/anthropic
    apiKeyFile: gateway.key
    defaultModel: GLM-5.2
    caFile: gateway.pem
codex:
  connection:
    baseUrl: https://gateway.example.org/openai/v1
    apiKeyFile: codex.key
    defaultModel: GLM-5.2
    caFile: gateway.pem
```

| Поле в `connection` | Правило |
|---|---|
| `baseUrl` | Обязательно. Абсолютный HTTPS URL с адресом провайдера и нужным префиксом. Сохранять путь, убирать завершающий слеш. Отклонять встроенные логин и пароль, query и fragment. |
| `apiKeyFile` | Обязательно. Имя файла рядом с YAML. Ключ — одна непустая строка. Запрещены литералы ключей в YAML и передача ключа через команду запуска. |
| `defaultModel` | Обязательно. Исходный ID модели провайдера для первичной конфигурации CLI и случая, когда сервер не публикует каталог. |
| `caFile` | Необязательно. Имя PEM-файла доверия в том же каталоге. Без него работает штатная проверка TLS. |

В режиме `profile` заменить старые секции `auth` с `apiKeyFile` и `settingsFile` единым `connection`. Оставить существующий блок `settings` для разрешённых публичных настроек. Сохранить `standalone/local` и запретить ему читать ключи из `connection`. Не вводить `HGSDLC_CODEX_BASE_URL`, общий произвольный блок `env`, ручной список `models` и глобальное отключение TLS.

## 2. Что должно остаться прежним

[RunModelResolutionService](../../../backend/modules/orchestration/src/main/java/ru/hgd/sdlc/application/execution/service/RunModelResolutionService.java) и [AcpRuntimeAdapter](../../../backend/worker/src/main/java/ru/hgd/sdlc/adapters/plugin/agent/acp/AcpRuntimeAdapter.java) задают правила выбора. Проверить их тестами до работы и после неё.

| Сценарий | Ожидаемый результат |
|---|---|
| У узла задана доступная модель | Сохраняется, в том числе при другой модели Run. |
| Модель узла пуста | Подставляется модель Run. |
| Модели узла нет при подготовке | Существующая замена на модель Run с записью в список подтверждения. |
| Явная модель Run отсутствует | Ошибка выбора. |
| Модель Run не указана | Доступная модель платформы, иначе первая модель каталога. Порядок успешного каталога сохраняется. |
| После подготовки модель пропала при строгой проверке | Сохраняется `RUN_MODEL_UNAVAILABLE`. |

Профиль не записывает модель платформы и не создаёт новый уровень приоритета. Применённый оператором `defaultModel` не переопределяет решение платформы. Сохраняются API, UI, БД, существующий механизм подтверждения замен, команды запуска и локальный вход standalone. Каталог запрашиваем только при заданном `connection`. В задачу не входят промышленный прокси, установка GigaCode, сброс кластера, изменение runtime-команд в БД или автоматическое доверие сертификату с сервера.

## 3. Карта изменений

Пути ниже относительно `backend/worker/src/main/java/ru/hgd/sdlc/`. В таблице `agent/` означает `adapters/plugin/agent/`.

| Файл | Ответственность |
|---|---|
| `agent/profile/AgentProfileLoader.java`, `AgentProfile.java`, новый `AgentConnection.java` в той же папке | Формат, валидация, относительные ссылки на файлы, отделение секретов от публичных настроек. |
| Новые `agent/profile/GatewayModelClient.java`, `agent/profile/AgentModelCatalog.java` | Запрос каталога и сопоставление ID провайдера с ID конкретного CLI. |
| Новые `agent/profile/QwenProviderSettings.java`, `agent/profile/CodexModelCatalogWriter.java` | Подготовка приватных файлов CLI. Общий код для Qwen и GigaCode. |
| `agent/profile/AgentLaunchProfile.java`, `agent/acp/AcpProcessLauncher.java`, `agent/acp/ClaudeRunProfile.java` | Единая подготовка окружения и приватных каталогов запуска, включая диагностику. |
| `agent/acp/AcpAgentModelProbe.java`, `bootstrap/WorkerModelCatalogConfiguration.java`, `bootstrap/WorkerProcessConfiguration.java` | Подключить клиент каталога, получить подтверждённые варианты ACP и передать штатному механизму обновления. |
| `agent/acp/AcpProcessManager.java`, `agent/acp/AcpRuntimeAdapter.java` | Только если CLI требует модель до старта: передать уже разрешённый ID при создании процесса и учесть его при повторном использовании. Сохранить правила выбора и строгой проверки. |

Сначала проверить незакоммиченные правки: `git status --short` и `git diff -- backend/worker deploy`. В рабочем дереве есть черновик отдельной переменной Codex и изменения локального деплоя. При реализации отделить их от задачи. Не сбрасывать каталог и не включать посторонние правки в коммиты. Профиль, который оператор хранит вне Git, в рамках разработки не редактировать.

## 4. Реализация по шагам

### Контрольные примеры для тестов

Добавить в `AgentProfileLoaderTest` как проверку нового контракта. У класса уже есть JUnit `@TempDir Path root` и метод `load(String yaml, String mode)`. Пример использует только искусственные данные.

```java
@Test
void loadsConnectionWithoutPublishingCredentials() throws IOException {
    Files.writeString(root.resolve("gateway.key"), "test-only-a");
    var profile = load("""
            qwen:
              connection:
                baseUrl: https://gateway.example.org/anthropic
                apiKeyFile: gateway.key
                defaultModel: GLM-5.2
            """, "profile");
    assertThat(profile.apiKey("qwen")).isEqualTo("test-only-a");
    assertThat(String.valueOf(profile.settings("qwen")))
            .doesNotContain("test-only-a", "gateway.example.org", "gateway.key");
    Files.writeString(root.resolve("gateway.key"), "test-only-b");
    assertThat(profile.apiKey("qwen")).isEqualTo("test-only-b");
}
```

Контрольный набор одного HTTP-ответа для `GatewayModelClientTest`: `{"data":[{"id":"glm-4.7"},{"id":"glm-5.2"},{"id":"glm-5.2"},{"id":""}],"has_more":false}`. Ожидаемые ID в этом порядке: `glm-4.7`, `glm-5.2`. Пара `GLM-5.2` в профиле и `glm-5.2` на шлюзе должна дать `glm-5.2` в запросе агента. Для Qwen отдельный тест возвращает в ACP `glm-5.2(anthropic)`: в форме и сохранённой модели остаётся ACP ID, в HTTP-запросе — ID шлюза.

Все команды Gradle ниже выполняются из `backend/` с JDK 21. Для каждого шага сначала зафиксировать ожидаемое поведение тестом, затем проверить падение по нужной причине и добиться прохождения.

### Шаг 1. Зафиксировать поведение Run и новый YAML

- [ ] Выполнить `./gradlew :standalone:test --tests '*RunModelResolutionServiceTest' --tests '*AcpRuntimeAdapterTest' -PskipFrontend=true`. Сохранить результат до правок. Пустая модель узла, недоступная модель, смена каталога после подтверждения и строгая проверка должны оставаться покрытыми.
- [ ] В `backend/worker/src/test/java/ru/hgd/sdlc/adapters/plugin/agent/profile/AgentProfileLoaderTest.java` добавить положительный тест для каждого из четырёх ID и отрицательные случаи: пропущенное обязательное поле, пустой ключ, старый `auth`, неизвестное поле, путь за пределы каталога, некорректный PEM. Проверить `./gradlew :worker:test --tests '*AgentProfileLoaderTest' -PskipFrontend=true`. До реализации новый профиль отклоняется.
- [ ] Ввести контракт подключения. Отделить его от `settings`; в публичные настройки и в каталог платформы не включать ключ или путь к нему. Файлы искать относительно каталога профиля. Проверять конечный путь после разрешения ссылок, включая штатные ссылки Kubernetes Secret через `..data`. Повторно читать ключ только для выбранного агента при запросе каталога и запуске процесса.
- [ ] Обновить `AgentProfileConfigurationTest` и связанные фикстуры режима `profile`. Проверить `./gradlew :worker:test --tests '*AgentProfile*' -PskipFrontend=true`. Включить смену ключа между запусками, сохранение режима `local` и отсутствие значения ключа в ошибке парсера.
- [ ] Зафиксировать отдельным коммитом `feat(worker): load unified agent connections from the operator profile` после проверки полного пути запуска из шага 3. Не выпускать промежуточный образ с одним новым парсером.

### Шаг 2. Получать список у шлюза

- [ ] Создать `GatewayModelClientTest.java` и `AgentModelCatalogTest.java` в тестовом пакете `backend/worker/src/test/java/ru/hgd/sdlc/adapters/plugin/agent/profile/`. Использовать локальный HTTP(S)-сервер и вымышленные ключи. Для запроса с префиксом проверить точный путь и схему авторизации:

  | Профиль | Путь каталога | Авторизация |
  |---|---|---|
  | `qwen`, `gigacode` | `/api/anthropic/v1/models` | `Authorization: Bearer …` для проверенного шлюза |
  | `claude` | `/api/anthropic/v1/models` | `x-api-key` и `anthropic-version` |
  | `codex` | `/openai/v1/models` при `baseUrl`, оканчивающемся на `/openai/v1` | `Authorization: Bearer …` |

- [ ] Выполнить `./gradlew :worker:test --tests '*GatewayModelClientTest' --tests '*AgentModelCatalogTest' -PskipFrontend=true`. Затем реализовать запрос через Java HTTP-клиент. У Anthropic добавлять `/v1` только при его отсутствии. Сохранять префикс пути, не следовать перенаправлениям с ключом, ограничить время и размер ответа. Если шлюз возвращает страницы, запрашивать их у того же маршрута с курсором, останавливать повторяющийся курсор.
- [ ] Разобрать `data[].id`, игнорировать пустые ID, удалить точные дубли с сохранением порядка. При сопоставлении с `defaultModel` сначала искать точное совпадение, далее единственное совпадение без учёта регистра. Во всех вызовах шлюза сохранять его написание ID. При двух неоднозначных совпадениях сообщать об ошибке.
- [ ] На `404/405` каталога использовать единственный `defaultModel` и зарегистрировать причину. Для `401/403`, ошибки TLS, тайм-аута, `429/5xx`, пустого или некорректного списка не выдавать встроенный список CLI за результат проверки. Сохранить действующую политику последнего успешного снимка. Если при успешном ответе отсутствует начальная модель, не дописывать её в список. Для открытия диагностической сессии выбрать первую запись, зарегистрировать предупреждение и оставить исходный порядок. Не записывать заголовки и тело ошибки шлюза в лог.
- [ ] Проверить тестами ответы с 1 и 13 моделями, разный регистр, пагинацию, ответ `200` с объектом ошибки вместо списка, все перечисленные коды и сбой сертификата. Повторить команду тестов до PASS. Коммит — `feat(worker): discover gateway models for agent profiles`.

### Шаг 3. Qwen и GigaCode одним кодом

- [ ] В новом `QwenProviderSettingsTest.java` в том же тестовом пакете проверить идентичный JSON для обоих агентов и различия окружения. Запустить `./gradlew :worker:test --tests '*QwenProviderSettingsTest' -PskipFrontend=true`. Сценарий с двумя моделями должен ожидать две записи у обоих агентов.
- [ ] В `QwenProviderSettings` генерировать приватный `settings.json` для Anthropic-совместимого подключения. Минимальный ожидаемый результат для одной модели:

  ```json
  {
    "$version": 4,
    "security": {"auth": {"selectedType": "anthropic", "baseUrl": "https://gateway.example.org/anthropic"}},
    "model": {"name": "glm-5.2", "baseUrl": "https://gateway.example.org/anthropic"},
    "modelProviders": {
      "anthropic": [
        {"id": "glm-5.2", "name": "glm-5.2", "envKey": "OPENAI_API_KEY", "baseUrl": "https://gateway.example.org/anthropic"}
      ]
    }
  }
  ```

- [ ] Передать дочернему процессу `OPENAI_API_KEY` и при наличии сертификата `NODE_EXTRA_CA_CERTS`. Для `gigacode` заменить `QWEN_HOME` и `QWEN_RUNTIME_DIR` на `GIGACODE_HOME` и `GIGACODE_RUNTIME_DIR`. Оставить общие имена без префикса Qwen. Не наследовать переменные второго CLI.
- [ ] Подключить подготовку к `AcpProcessLauncher` и `AgentLaunchProfile`. Для проверки, Run и ассистента формировать один и тот же набор моделей из последнего успешного каталога воркера. Для пустого локального кеша после рестарта получить каталог заново. Не запрашивать его перед каждым сообщением. Обновлять локальный снимок только после успешной проверки, разделять его по агенту и подключению. Данные разных шлюзов не объединять.
- [ ] Проверить `./gradlew :worker:test --tests '*QwenProviderSettingsTest' --tests '*AgentProfile*' :standalone:test --tests '*AcpProcessLauncherTest' -PskipFrontend=true`. Отдельные фикстуры для обоих префиксов, отсутствие ключей в JSON и сохранение ID ACP с суффиксом `(anthropic)`. GigaCode проверять только на уровне данных без CLI. Коммит — `feat(worker): prepare shared Qwen and GigaCode provider settings`.

### Шаг 4. Claude Code

- [ ] Расширить `backend/worker/src/test/java/ru/hgd/sdlc/adapters/plugin/agent/acp/ClaudeRunProfileTest.java`. Проверить приватный HOME для диагностики и Run, адрес и модель до старта, приоритет выбранной модели. Выполнить `./gradlew :worker:test --tests '*ClaudeRunProfileTest' -PskipFrontend=true`.
- [ ] В `ClaudeRunProfile` и `AgentLaunchProfile` передать `ANTHROPIC_API_KEY`, `ANTHROPIC_BASE_URL`, `ANTHROPIC_MODEL` и при необходимости `NODE_EXTRA_CA_CERTS`. Пользовательский вход и посторонние ключи в режиме `profile` не наследовать.
- [ ] Через подставной CLI воспроизвести встроенные псевдонимы Claude и одну модель шлюза, доступную только при запуске с `ANTHROPIC_MODEL`. Публиковать только варианты, которые удаётся выбрать. Проверить, что следующий запуск с явной моделью использует её, даже если исходный список CLI содержал только встроенные имена.
- [ ] Повторить тесты `ClaudeRunProfileTest`, `AcpProcessLauncherTest`, `AgentMcpDiagnosticsAdapterTest` в их модулях. Коммит — `feat(worker): configure Claude gateway and initial model`.

### Шаг 5. Codex

- [ ] Создать `CodexModelCatalogWriterTest.java` в тестовом пакете профиля. Проверить файл из трёх внешних ID, явный адрес Responses API, наличие одного провайдера и отсутствие ключа в файлах. Выполнить `./gradlew :worker:test --tests '*CodexModelCatalogWriterTest' -PskipFrontend=true`.
- [ ] До запуска `codex-acp` создать в приватном `CODEX_HOME` файл `config.toml`, указать в нём `model_catalog_json` на приватный JSON-каталог. Сохранить действующие параметры запуска и настройки MCP. Для провайдера указать `wire_api = "responses"`, `base_url` и `env_key = "CODEX_API_KEY"`. Значение ключа передавать только через окружение дочернего процесса. При наличии PEM передать `CODEX_CA_CERTIFICATE`.
- [ ] Каталог составлять из полученных ID и метаданных, которые реально поддерживает закреплённая версия CLI. Не копировать возможности одной GPT-модели всем другим. Не объявлять неподтверждённые уровни рассуждения, контекст или инструменты. Если CLI требует обязательные метаданные, подтвердить их на тестовой модели до публикации соответствующих вариантов. Сохранить исходные ID и явное соответствие вариантам ACP.
- [ ] Проверить обычный запуск через `config.toml`. В тестах воспроизвести два случая: встроенный список при отказе шлюза и пустое пересечение при `providers/set`. Эти ответы не должны подменить каталог шлюза. Проверить выбор модели и потоковый ответ через тестовый Responses API. Прототип Messages ↔ Responses использовать только во внешней проверке.
- [ ] Для теста передать три внешних ID. Сверить число разных базовых ID и варианты ACP раздельно: 18 вариантов при шести уровнях рассуждения — это три модели. Повторить `CodexModelCatalogWriterTest`, `AcpProcessLauncherTest` и `AcpAgentModelProbeTest`. Коммит — `feat(worker): prepare Codex Responses provider and model catalog`.

### Шаг 6. Включение в существующую проверку агента

- [ ] В `backend/standalone/src/test/java/ru/hgd/sdlc/adapters/plugin/agent/acp/AcpAgentModelProbeTest.java` проверить цепочку «HTTP-каталог → приватная конфигурация → ACP session/new → доступные варианты». Клиент с 13 ID, агент с одним вымышленным ID и встроенными моделями не должны создавать 14-ю модель. Запустить `./gradlew :standalone:test --tests '*AcpAgentModelProbeTest' -PskipFrontend=true`.
- [ ] В `AcpAgentModelProbe` использовать подготовленный для конкретного подключения каталог и фактические ACP ID. Подключить зависимости через `WorkerModelCatalogConfiguration` и `WorkerProcessConfiguration`. Сохранить действующие тайм-ауты, освобождение слотов и временных каталогов. Новый долгоживущий процесс или периодический опрос не добавлять.
- [ ] Проверить, что один и тот же ID из мастера проходит до Run. Для Claude передавать уже выбранную модель до запуска процесса, если требуется. При повторном использовании ACP-процесса учитывать привязку к модели. Не изменять решение `RunModelResolutionService`, механизм подтверждения замен и строгий отказ `RUN_MODEL_UNAVAILABLE`.
- [ ] Сначала использовать существующие категории ошибок и журнал воркера. Если для отдельного сообщения пользователю понадобится изменение REST-контракта или интерфейса, вынести это в отдельное согласование. Проверить `WorkerModelCatalogPostgresTest` с Docker, `AcpRuntimeAdapterTest` и `RunModelResolutionServiceTest`. Коммит — `feat(worker): publish selectable gateway models through ACP discovery`.

### Шаг 7. Secret и документация

Каталог, который оператор передаёт установщику, должен содержать только необходимые файлы. Пример создания новой версии Secret для отдельного тестового namespace из заранее заполненного каталога:

```bash
: "${TEST_CONTEXT:?Укажите тестовый контекст}" "${TEST_NAMESPACE:?Укажите тестовый namespace}"
: "${AGENT_DIR:?Укажите закрытый каталог с профилем, ключами и PEM}"
kubectl --context "$TEST_CONTEXT" -n "$TEST_NAMESPACE" create secret generic hgsdlc-agents-v2 \
  --from-file="$AGENT_DIR" --dry-run=client -o json |
  jq '.immutable = true' | kubectl --context "$TEST_CONTEXT" -n "$TEST_NAMESPACE" create -f -
```

В тестовом overlay поменять только ссылку тома `agent-profile` на `hgsdlc-agents-v2`. Не импортировать локальную авторизацию CLI из домашнего каталога.

- [ ] Обновить примеры в `deploy/k8s/README.md`, `deploy/k8s-split/README.md`, `deploy/k8s-agents/README.md`, `docs/user-guide/getting-started/coding-agents.md` и контракт профиля в `docs/spec/execution/acp_runtime.md`. Указать протокол каждого агента, обязательные поля, доверенный PEM и перезапуск воркеров после замены профиля.
- [ ] В `deploy/install-local.sh` убрать генерацию старого `auth.settingsFile` и пустого профиля для режима `profile`. Проверять входной профиль до начала установки. Если в поставку входит локальный `deploy/reset-local-kind.sh`, валидировать внешний профиль до удаления кластера; не запускать сброс для проверки. Перенести только необходимые изменения профиля, сохранив прочие локальные правки.
- [ ] Обновить старые YAML-фикстуры в `backend/standalone/src/test/java/ru/hgd/sdlc/` и `backend/worker/src/test/java/ru/hgd/sdlc/`. Для инвентаризации выполнить `git grep -lE 'apiKeyFile|type: settingsFile|qwen: \\{\\}' -- backend deploy`. В примерах использовать вымышленные ключи, в тестах — файлы из временного каталога.
- [ ] С существующим путём монтирования проверить Secret на двух воркерах изолированного стенда. Убедиться, что он доступен только для чтения и что все файлы читаются под штатным UID с Landlock. При смене профиля создать новую версию Secret и переключить обе реплики. Откат — предыдущий образ с соответствующим ему Secret. Коммит — `docs(deploy): describe unified agent profiles and secret rotation`.

## 5. Приёмка

- [ ] Запустить из `backend/` на Java 21:

  ```bash
  ./gradlew :worker:test :standalone:test -PskipFrontend=true
  ./gradlew :standalone:postgresTest --tests '*WorkerModelCatalogPostgresTest' -PskipFrontend=true
  ```

  Ожидается успешное прохождение, включая выбор модели узла, замены с подтверждением, отсутствие модели платформы, ошибку недоступной модели и очистку ACP-процессов. Проверить в отчёте Gradle, что PostgreSQL-тест реально выполнился.

- [ ] На тестовом шлюзе: каталог из 13 ID → мастер Qwen → выбор второй модели → сохранение → Run → контрольный ответ от выбранной модели. При одном ID видна одна позиция. При ответе 401, просроченном сертификате или чужом CA интерфейс не показывает успешную проверку подключения.
- [ ] На Claude проверить фактическую модель ответа в первой сессии. На Codex проверить совместимый Responses API с потоковым текстом и вызовом одного MCP-инструмента. Появление ID в каталоге само по себе не подтверждает генерацию. На шлюзе, который принимает только Messages API, зафиксировать ограничение Codex отдельно.
- [ ] Проверить, что ключ, PEM и приватные данные подключения отсутствуют в проекте, логе команды, снимке каталога и REST-ответах. Ключ выбранного агента не должен передаваться другим CLI.
- [ ] Из корня выполнить `git diff --check` и `git status --short`. Отдельно сверить отсутствие изменений в логике выбора модели, UI, схеме БД и Kubernetes-монтировании.

## 6. Решение о готовности

| Клиент | Необходимое доказательство |
|---|---|
| Qwen | Каталог из 13 тестовых ID без ручного списка, ACP-переключение, ответ второй модели в Run. |
| GigaCode | Сравнение JSON и окружения с Qwen с заменой только префикса. В отчёте указать отсутствие живой проверки. |
| Claude Code | Реальный ответ выбранной модели. Указать, какие ID можно выбрать при запуске и какие поддерживают смену в сессии. |
| Codex | Отдельные результаты для каталога ACP, ответа через Responses, потока и инструмента. При отсутствии прямого Responses API на целевом шлюзе так и отметить ограничение стенда. |

Единица выпуска — новый образ воркера и соответствующая версия Secret. Перед обновлением остановить назначение новых задач на обновляемую реплику. Возвращать её в работу после проверки подключения и сверки каталога с остальными репликами. Смена формата профиля не требует удаления БД или workspace.
