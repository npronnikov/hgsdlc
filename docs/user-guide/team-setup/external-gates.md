# Jenkins и GitLab CI: внешние гейты

Узел `external_gate` запускает Jenkins job или GitLab CI pipeline, ждёт результат проверки и продолжает Flow по `on_success`, `on_rework` или `on_timeout`. Настройки подключения принадлежат проекту; в Flow указывается только тип провайдера. [English version](external-gates.en.md).

## Как работает провайдер

**Провайдер** (`jenkins` или `gitlab`) реализует протокол CI: формирует HTTP-запрос запуска, разбирает ответ и статусы, загружает сведения о провале проверки (evidence) и собирает причину результата. **Адаптер проекта** — сохранённые настройки конкретной job/pipeline, секрет и режим ожидания. YAML адаптера описывает подключение, а не произвольные HTTP-запросы или правила разбора ответа.

При каждом входе в гейт:

1. HG SDLC публикует рабочую ветку Run в remote и создаёт отдельную попытку гейта. Run переходит в `WAITING_EXTERNAL_GATE`.
2. Провайдер запускает CI с параметрами Run. Успешный HTTP-ответ на запуск означает только принятие задания, а не успешное прохождение проверки.
3. В `POLLING` backend опрашивает CI; в `CALLBACK` ждёт входящий результат и **не опрашивает статус**. В обоих режимах действует таймаут адаптера, отсчитываемый с открытия гейта, включая очередь и запуск CI.
4. По итоговому статусу провайдер выбирает успех или rework; для rework пытается получить артефакт/отчёт/лог. HG SDLC сохраняет `step_summary` с причиной и выполняет переход Flow.

При рестарте backend ожидающий гейт остаётся в `WAITING_EXTERNAL_GATE`: polling возобновляется, а callback принимается до дедлайна. Настройте повтор отправки callback в CI при недоступности backend; если результат не доставлен до дедлайна, применяется `on_timeout`. Если backend прервался во время POST запуска CI и приём задания не подтверждён, попытка переходит в `DELIVERY_UNKNOWN`: проверьте внешнюю job перед ручным повтором trigger.

Если терминальный результат уже сохранён, `on_success` и `on_timeout` продолжаются после рестарта. Прерванный `on_rework` останавливает Run в `CRASHED`: перед ручным восстановлением проверьте состояние рабочего каталога, поскольку откат изменений мог успеть начаться.

После доработки Flow должен снова привести Run в этот гейт: ветка обновится в remote, будет создана новая попытка и запущена новая проверка. Это не повтор доставки прежнего callback.

## Перед началом

1. Убедитесь, что backend может обращаться к Jenkins/GitLab, а выбранная job или pipeline может проверить ветку Run. При входе в гейт HG SDLC публикует рабочую ветку в remote. Настройте передачу URL репозитория и имени ветки в YAML адаптера, как показано ниже.
2. Настройте обязательный `HGSDLC_SECRET_STORE_ENCRYPTION_KEY`, чтобы секреты адаптеров сохранялись зашифрованными в БД после перезапуска backend. Без ключа backend не запустится. Для режима `CALLBACK` задайте также `HGSDLC_EXTERNAL_GATE_CALLBACK_BASE_URL`, доступный внешней системе. См. [локальную установку](../getting-started/local-installation.md#настроить-callback-для-external-gates) или [Docker Compose](../getting-started/docker-installation.md).
3. Подготовьте Jenkins username и API token либо GitLab access token с доступом к нужному проекту и запуску pipeline. Секрет вводится отдельно от YAML и повторно не показывается.

## Создать и проверить адаптер

Участник команды проекта (кроме `PRODUCT_OWNER`), `ADMIN` или `FLOW_CONFIGURATOR` открывает **настройки проекта → External Gates**, нажимает добавление адаптера и выбирает **Jenkins** или **GitLab CI**. Задайте имя, YAML подключения, секрет, режим завершения и таймаут. Для `POLLING` форма показывает общий интервал между обходами воркера. Сохраните адаптер и запустите **Проверить подключение**; для использования при запуске он должен иметь статус `ACTIVE`.

Пример Jenkins YAML (секрет — API token пользователя `svc-hgsdlc`):

```yaml
connection:
  baseUrl: https://jenkins.example.internal
  username: svc-hgsdlc
job:
  path: folder/job-name
```

`job.path` — путь к job, а не полный URL. Старые `job.parameters` передаются
буквально, в том числе строки с `${...}`. Имена параметров, включая `HGSDLC_*`, задаются явно.

### Явные параметры Jenkins и GitLab

На вкладке «Исходящий вызов» добавьте параметры прямо в YAML. Под редактором
находится одна закрытая по умолчанию секция «Пример YAML и доступные переменные»:
пример `request.parameters` для `body`, `header` и `query` и справка `run`/`env`. Значение — обычный текст,
плейсхолдер или их сочетание.

![Настройка дополнительных параметров Jenkins](../../images/external-gates/jenkins-request-parameters.ru.png)

```yaml
request:
  parameters:
    - name: ENVIRONMENT
      value: '${env.ENVIRONMENT!"staging"}'
      in: body
    - name: X-Run-Id
      value: '${run.id}'
      in: header
    - name: label
      value: 'build-${run.id}'
      in: query
```

Секция `request` находится рядом с `connection` и `job` (Jenkins) или `project` (GitLab). Доступны
`run.id`, `run.flow`, `run.target_branch`, `run.feature_request`, `run.created_by`
и `env`: `${env.NAME}` или `${env["KEY"]}`. Отдельный `${repositories}` содержит
список `{repo_url, work_branch}` выбранных репозиториев Run без alias.
`${gate.id}` и `${gate.callback_url}` относятся к текущей попытке гейта.
История шагов недоступна. Формы запуска, Debug и расписаний показывают
поля env выбранного адаптера. Отсутствующее значение без fallback отклоняет
запуск; `!"staging"` задаёт значение по умолчанию.

Если существующий env содержит список или объект, `${env.OPTIONS}` передаёт его
одной компактной JSON-строкой. Список не разворачивается в несколько параметров;
`body` остаётся `application/x-www-form-urlencoded`. JSON-текст из env передаётся
без повторного JSON-кодирования. Коллекцию нельзя вставлять в составной текст.

Заголовки допускают печатный ASCII; Authorization, PRIVATE-TOKEN,
Content-Type и crumb защищены. Дубли body/query и заголовков отклоняются.
Новые параметры добавляются только к trigger-запросу и маскируются в его журнале.
Секреты подключения по-прежнему задаются в отдельном поле адаптера.

Настройки фиксируются при создании Run. Повторная отправка вычисляет те же
значения из сохранённых run/env и настроек; редактирование адаптера действует
на новые Run. Текущее время, исполняемые директивы и повторный рендер env
не поддерживаются. Новые колонки и миграции не требуются.

### GitLab CI

Пример GitLab CI YAML (секрет — access token):

```yaml
connection:
  baseUrl: https://gitlab.example.internal
project:
  id: group/project
  ref: main
```

`project.id` принимает числовой ID или `namespace/project`. `project.ref` выбирает ref конфигурации pipeline; проверяемую ветку Run берите из переданных переменных, а не из этого значения. Дополнительные переменные можно задать в `project.variables`, как буквальные значения. Для выражений используйте `request.parameters`.

## Добавить узел в Flow

```yaml
- id: ci_check
  title: Проверить изменения в CI
  type: external_gate
  adapter:
    type: gitlab # или jenkins
  on_success:
    transition: done
  on_rework:
    transition: implement
    max_loop_count: 2
    keep_changes: true
    session_policy: new_session
  on_timeout:
    transition: failed
```

Замените `implement`, `done` и `failed` на ID узлов своего Flow. Все три перехода обязательны; `on_rework` ведёт к AI/command-узлу. ID адаптера, секрет и режим завершения в YAML Flow не помещаются. Запустите Flow: при одном активном адаптере нужного типа в проекте он выбирается автоматически, при нескольких выберите нужный в форме запуска. Без активного адаптера Run не создаётся. Расписание закрепляет выбор адаптеров при сохранении и повторно проверяет его перед каждым запуском.

Параметры больше не передаются автоматически. Следующий пример явно задаёт
значения для приведённых ниже shell-сценариев. Все имена можно изменить под job;
обязателен только параметр со значением `${gate.callback_url}` в режиме CALLBACK.

```yaml
request:
  parameters:
    - name: HGSDLC_RUN_ID
      value: '${run.id}'
      in: body
    - name: REPOSITORIES
      value: '${repositories}'
      in: body
    - name: HGSDLC_RUN_BRANCH
      value: '${repositories[0].work_branch}'
      in: body
    - name: HGSDLC_GATE_ID
      value: '${gate.id}'
      in: body
    - name: HGSDLC_CALLBACK_URL
      value: '${gate.callback_url}'
      in: body
```

`REPOSITORIES` — JSON-строка, например
`[{"repo_url":"ssh://git@example.com/backend.git","work_branch":"run/123"}]`.
Job должна разобрать JSON и выполнить checkout каждого URL/ветки; Jenkins не
делает это автоматически. `HGSDLC_RUN_BRANCH` в примере берёт первую ветку,
поэтому подходит для однорепозиторного shell-примера ниже.
В Jenkins объявите строковые параметры job. В GitLab `in: body` передаёт
переменные pipeline, а header/query остаются на уровне HTTP-запроса.

При переходе со старой версии добавьте нужные значения в YAML существующих
адаптеров. Завершите активные Run до обновления: их снимки YAML не переписываются.
Старый callback-снимок без явного URL будет отклонён до отправки запроса.

## Как получить результат

| Режим | Что настроить во внешней системе |
| --- | --- |
| `POLLING` | Дополнительный callback не нужен. HG SDLC сам опрашивает очередь/build Jenkins или pipeline GitLab до результата либо таймаута. |
| `CALLBACK` | Сохраните однократно показанный callback token адаптера в секретах Jenkins/GitLab. На завершающем шаге job/pipeline отправьте результат на полученный `HGSDLC_CALLBACK_URL` с `Authorization: Bearer hgdcb_…` и уникальным `X-HGSDLC-Event-Id`. |

При выборе `CALLBACK` интерфейс добавляет в YAML параметр `HGSDLC_CALLBACK_URL` со значением `${gate.callback_url}`. Имя и место передачи можно изменить; удаление выражения отклоняется при сохранении. Для общего callback отдельный gate ID не нужен — он уже включён в URL. Токен не передаётся при запуске: внешняя система берёт его из своих секретов. Для общего callback отправьте JSON `{"status":"success","details":{}}` или `{"status":"failure","details":{}}`; [контракт HTTP и коды ответов](../reference/api-and-webhooks.md#external-gate-callback). Если токен потерян, ротируйте его в настройках проекта и обновите секрет job/pipeline. Смена режима завершения действующего адаптера может привести уже ожидающие гейты к таймауту.

### Что провайдер ожидает от API CI в POLLING

Эти ответы отдаёт сам Jenkins/GitLab; генерировать их внутри job не требуется.

| Этап | Jenkins | GitLab CI |
| --- | --- | --- |
| Аутентификация | Basic: `connection.username` + API token | `PRIVATE-TOKEN`: access token адаптера |
| Запуск | `POST <job URL>/buildWithParameters`, form-параметры; ожидается HTTP `200`/`201` с `Location` очереди | `POST /api/v4/projects/<project>/pipeline`, JSON с `ref` и массивом `variables: [{key, value}]`; ожидается `200`/`201` с положительным `id` pipeline |
| Ожидание | `GET <queue URL>/api/json` до появления `executable.number/url`, затем API build до `building: false` и непустого `result` | `GET /api/v4/projects/<project>/pipelines/<id>` с полем `status`; `created`, `waiting`, `waiting_for_resource`, `preparing`, `pending`, `running`, `manual`, `scheduled` означают продолжение ожидания |

У Jenkins `connection.crumb` по умолчанию `AUTO`: backend пробует получить CSRF crumb и добавить его к запуску; `OFF` отключает этот запрос. Не удаляйте `Location` на reverse proxy Jenkins. `manual` в GitLab не означает rework: если pipeline не завершится, например из-за незапущенной manual job, ожидание закончится по таймауту.

HG SDLC следует за одним HTTP-перенаправлением на каждый запрос к Jenkins или GitLab.
Если сервер снова возвращает 3xx, укажите конечный адрес в `connection.baseUrl`.
Переход разрешён в пределах той же схемы, хоста и порта, а также с HTTP на HTTPS
на том же хосте со стандартного порта 80 на 443.
При перенаправлении POST параметры `request.parameters` сохраняются, включая значения
в query. При ответе `303` HG SDLC запрашивает результат через GET без переноса этих параметров.

Если Jenkins работает за обратным прокси, включите его внешний префикс в `connection.baseUrl`,
например `https://ci.example.internal/jenkins`. Для опроса HG SDLC берёт номера очереди
и сборки из ответа Jenkins и использует адрес из настроек, даже если Jenkins вернул
относительную ссылку или внутреннее имя сервера.

| Итоговый результат | Маршрут |
| --- | --- |
| Jenkins `SUCCESS`; GitLab `success` | `on_success` |
| Jenkins `FAILURE`/`UNSTABLE`; GitLab `failed` | `on_rework` |
| Отмена Jenkins **в очереди** (`cancelled: true`) | `on_rework`, причина `JENKINS_BUILD_CANCELLED` |
| Jenkins `ABORTED`/`NOT_BUILT` или неизвестный result; GitLab `canceled`/`skipped` или неизвестный status | Техническая ошибка → `failure_node_id`, не rework |
| Истёк таймаут | `on_timeout`; Run завершается как `FAILED`, даже при переходе в terminal-узел |

Ошибки авторизации, некорректный ответ API и потерянный queue/build/pipeline также не являются задачей на исправление кода: они обрабатываются как технические ошибки. Не добавляйте `on_failure` к `external_gate`: используется общий `failure_node_id` Flow.

### Общий callback: отправить Run в rework

Переданный `HGSDLC_CALLBACK_URL` — **общий** маршрут `/api/external-gates/callback/{runId}/{gateId}`. Он принимает `status`, а не Jenkins `result`:

```json
{
  "status": "failure",
  "details": {
    "message": "Упал OrderServiceTest.rejectsInvalidOrder",
    "report_url": "https://ci.example.internal/report/42"
  }
}
```

`success`/`succeeded`/`ok` ведут по `on_success`, `failure`/`failed`/`error` — по `on_rework`. Остальные непустые значения лишь регистрируются: например, `running` не завершает гейт. Для другого события нужен другой `X-HGSDLC-Event-Id`; при повторе доставки одного события ID должен оставаться прежним.

**Ограничение:** `details` сохраняются в журнале callback, но не переносятся в `step_summary.reason` и не становятся инструкцией AI. Даже `details.code`, `details.message` или ID сборки внутри `details` не меняют этого. Общий callback не передаёт провайдеру номер build/pipeline для загрузки evidence. Если нужно не только выбрать rework, но и передать узлу доработки, **что именно упало**, используйте polling либо provider-specific callback ниже вместе с опубликованным артефактом.

Пример шага shell для Jenkins job или GitLab pipeline: передайте `HGSDLC_CALLBACK_TOKEN` из Jenkins Credentials или защищённой переменной GitLab. `origin` должен указывать на репозиторий Run; для нескольких репозиториев разберите явно переданный `REPOSITORIES` и выполните checkout каждого URL/ветки. В `POLLING` блок отправки callback пропускается.

```bash
git fetch origin "$HGSDLC_RUN_BRANCH"
git checkout --detach FETCH_HEAD
set +e
./gradlew test
result=$?
set -e
if [ -n "${HGSDLC_CALLBACK_URL:-}" ]; then
  status=success
  [ "$result" -eq 0 ] || status=failure
  curl --fail-with-body -X POST "$HGSDLC_CALLBACK_URL" \
    -H "Authorization: Bearer $HGSDLC_CALLBACK_TOKEN" \
    -H "X-HGSDLC-Event-Id: ${HGSDLC_GATE_ID}:completed" \
    -H 'Content-Type: application/json' \
    -d "{\"status\":\"$status\",\"details\":{}}"
fi
exit "$result"
```

### Provider-specific callback: результат с привязкой к CI

Для загрузки evidence в callback-режиме отправляйте результат на **отдельный** публичный маршрут backend, не на `HGSDLC_CALLBACK_URL`:

- Jenkins: `POST /api/external-gates/callback/jenkins`.
- GitLab: `POST /api/external-gates/callback/gitlab`.

Заголовки те же: `Authorization: Bearer <callback token адаптера>`, `Content-Type: application/json`, `X-HGSDLC-Event-Id`. `gate_id` берётся из `HGSDLC_GATE_ID`. Пример тела Jenkins:

```json
{
  "gate_id": "00000000-0000-0000-0000-000000000001",
  "building": false,
  "result": "FAILURE",
  "build_number": 42,
  "build_url": "https://jenkins.example.internal/job/folder/job/job-name/42/"
}
```

Пример тела GitLab:

```json
{
  "gate_id": "00000000-0000-0000-0000-000000000001",
  "building": false,
  "result": "failed",
  "pipeline_id": 123,
  "pipeline_url": "https://gitlab.example.internal/group/project/-/pipelines/123"
}
```

Замените значения на данные текущей попытки CI. Для Jenkins передавайте `build_number` (или URL build на настроенном Jenkins); для GitLab нужен числовой `pipeline_id`, чтобы найти jobs и скачать их артефакты. Не передавайте GitLab `failure` вместо `failed` — это разные контракты. `building: true` означает промежуточное событие без перехода. Итоговые `result` обрабатываются по таблице выше.

**Сначала публикуйте артефакт и отчёты, потом отправляйте callback:** backend пытается скачать evidence при обработке результата и не ждёт появления файлов. Для GitLab учитывайте, что из ещё работающей job её итоговые artifacts могут быть недоступны: используйте завершающий notifier после публикации либо `POLLING`. Не отправляйте одновременно generic и provider-specific terminal callback: первый принятый результат завершит гейт.

## Как передать в rework, что именно упало

### 1. Сформировать и опубликовать причину

Предпочтительный источник — JSON-файл **`hgsdlc-gate-result.json` в корне артефактов** build/job:

```json
{
  "code": "ORDER_VALIDATION_TEST_FAILED",
  "message": "OrderServiceTest.rejectsInvalidOrder: ожидался HTTP 400, получен 500",
  "failures": [
    {
      "test": "OrderServiceTest.rejectsInvalidOrder",
      "file": "src/test/java/example/OrderServiceTest.java",
      "message": "Expected 400 but was 500"
    }
  ]
}
```

Для распознавания нужен непустой `code`; `message` задаёт краткое описание (если пусто, провайдер подставит общее). Остальные поля — произвольный JSON вашей команды: пример `failures` не является обязательной схемой. Весь объект попадает в `reason.contract`, а `code`/`message` — также в `reason.code`/`reason.message`. Не кладите туда секреты и полные многомегабайтные логи.

Артефакт **не выбирает маршрут**: сначала CI должен завершиться с `FAILURE`/`UNSTABLE` (Jenkins) или `failed` (GitLab). При успешной сборке файл не превращает результат в rework. Скрипт-обёртка, сформировавший JSON после провала тестов, должен сохранить ненулевой exit code проверки.

Jenkins: архивируйте файл даже при провале и опубликуйте JUnit XML. Пример блока Declarative Pipeline:

```groovy
post {
  always {
    junit testResults: '**/build/test-results/test/*.xml', allowEmptyResults: true
    archiveArtifacts artifacts: 'hgsdlc-gate-result.json', allowEmptyArchive: true
  }
}
```

GitLab: добавьте к проверяющей job публикацию, в том числе при провале (файл должен создать ваш скрипт проверки):

```yaml
artifacts:
  when: always
  paths:
    - hgsdlc-gate-result.json
```

В GitLab провайдер выбирает первую `failed` job из полученного списка jobs pipeline и скачивает файл и trace **этой job**. Это не объединение причин всех упавших jobs: при нескольких проверках публикуйте нужную диагностику в проверяющих jobs и учитывайте выбор одной из них.

### 2. Дать провайдеру получить диагностику

Используйте `POLLING` или provider-specific callback с идентификатором CI. Backend использует исходящий секрет адаптера; у него должны быть права на чтение build/job, артефактов, отчётов и логов.

| Провайдер | Приоритет источников причины |
| --- | --- |
| Jenkins | `hgsdlc-gate-result.json` → Test Report API (счётчики и список упавших тестов) → console excerpt → общая причина `JENKINS_BUILD_FAILED` |
| GitLab | jobs pipeline → артефакт выбранной job → trace → общая причина `GITLAB_PIPELINE_FAILED` |

Без контрактного артефакта Jenkins формирует `JENKINS_TEST_FAILURE`, если Test Report содержит провалы: `reason.tests.failures` включает не более 20 тестов с `class_name`, `test_name`, `message` (до 4096 байт сообщения на тест). Для console используются последние 100 строк прочитанного ответа; для GitLab trace — до 100 строк и примерно 8 КиБ. Это ограниченные выдержки, не замена полному логу CI. Отсутствующий/невалидный контрактный артефакт не отменяет rework — используются другие источники.

### 3. Передать причину узлу доработки

Маршрут и причина сохраняются в `step_summary` гейта. В инструкциях AI/command-узлов последняя успешная попытка узла доступна как `step.<node_id>`; обработанный отрицательный вердикт CI тоже имеет summary со `status: done`, но `route: on_rework`.

Добавьте в `instruction` узла `implement` FreeMarker-блок (для гейта с ID `ci_check` и артефакта из примера):

```yaml
instruction: |
  Реализуй изменения и исправь замечания CI, если они есть.
  <#if (step.ci_check.reason)??>
  <#if step.ci_check.route == "on_rework">
  CI: ${step.ci_check.reason.code}: ${step.ci_check.reason.message}
  <#list (step.ci_check.reason.contract.failures)![] as failure>
  - ${failure.test!""}: ${failure.message!""} (${failure.file!""})
  </#list>
  <#list (step.ci_check.reason.tests.failures)![] as failure>
  - ${failure.class_name!""}.${failure.test_name!""}: ${failure.message!""}
  </#list>
  ${(step.ci_check.reason.console_excerpt)!""}
  ${(step.ci_check.reason.trace_excerpt)!""}
  </#if>
  </#if>
```

Проверка `??` нужна: на первом входе в `implement` результата CI ещё нет. Поля `contract.failures` должны соответствовать вашему JSON. Не полагайтесь только на историю AI-сессии: при `session_policy: new_session` причина должна явно попадать в новую инструкцию.

Для исправления поверх текущих изменений используйте `on_rework.keep_changes: true`, как в примере Flow. `false` откатывает workspace к checkpoint целевого узла и инвалидирует последующие результаты; это не обычное «починить текущую ветку». `max_loop_count` ограничивает возвраты: при исчерпании возникает `MAX_LOOP_COUNT_EXCEEDED` и переход к `failure_node_id`, а не бесконечный rework. Успех узла доработки должен снова вести к `ci_check`.

## Проверить и исправить проблему

Откройте Run → External Gates: там видны попытки и журнал HTTP-обменов с замаскированными секретами. При `AUTH_FAILURE` проверьте token/права; при `JOB_NOT_FOUND` или `PROJECT_NOT_FOUND` — `job.path` или `project.id`; при недоступности — сеть и `baseUrl`. Если результат отправки триггера неизвестен (`DELIVERY_UNKNOWN`), сначала проверьте внешнюю систему: job/pipeline могла запуститься. Затем используйте ручной Retry dispatch. При `CALLBACK` проверьте доступность callback URL извне и секрет; при `POLLING` — интервал и таймаут.

Если rework произошёл, но AI не знает причины, проверьте: не использован ли generic callback только с `details`; доступен ли артефакт к моменту callback; передан ли номер build/pipeline; есть ли `reason.contract` или `reason.tests` в summary; использует ли `instruction` целевого узла эти поля. `Retry dispatch` повторяет запуск CI при проблеме доставки, а не передаёт упавшие тесты в rework.

[К настройке команды](README.md) · [К Flow YAML](../reference/flow-yaml.md) · [К спецификации](../../spec/execution/external_gate/spec.md)
