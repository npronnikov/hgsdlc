# Jenkins emulator для External Gate

Автономный HTTP-сервер на Node.js 20+ без npm-зависимостей. Имитирует только тот Jenkins API, который использует HGSDLC: проверку подключения, crumb, запуск job, очередь, опрос build и evidence. Хранит всё в памяти до остановки процесса. Код основного приложения не меняется.

## Запуск

По умолчанию сервер слушает `127.0.0.1:8089`, job `e2e/gate-job` и работает в режиме polling. Первый build через 1 секунду завершается Jenkins `FAILURE` с одним упавшим тестом, второй и последующие — `SUCCESS`. Запуск:

```bash
cd testing/tools/jenkins-emulator
./polling.sh
```

В другом терминале настройте адаптер в **Settings → External Gates**:

```yaml
connection:
  baseUrl: http://127.0.0.1:8089
  username: demo
  crumb: auto
job:
  path: e2e/gate-job
```

В форме выберите **Polling**, таймаут 300 секунд и интервал опроса 5 секунд. Эти поля не входят в YAML провайдера. Укажите любой исходящий API token: по умолчанию эмулятор принимает любые Basic credentials. После сохранения нажмите **Проверить подключение**. Для полного запуска можно использовать [тестовый flow с external_gate](../../e2e/fixtures/flows/external-gate.yaml). Состояние запросов и build доступно по адресу `http://127.0.0.1:8089/__admin/state`.

## Проверка параметров запроса

При каждом запуске `buildWithParameters` эмулятор печатает в свой терминал номер build и полученные имена и значения отдельно для `body` (form-urlencoded), `headers` и `query`. Можно передавать любые дополнительные параметры из run и env: они необязательны, пустой body или query выводится как `(empty)`. Значения URL-декодируются; повторяющиеся body/query-параметры выводятся отдельными строками. Имена headers отображаются в нижнем регистре.

Например, после настройки параметров адаптера в терминале будет видно:

```text
[Jenkins emulator] Build #1: received request parameters
body:
  "RUN_VALUE" = "значение из run"
headers:
  "x-env-value" = "значение из env"
  ...
query:
  "example" = "проверочное значение"
```

Значения полей, в имени которых есть `authorization`, `cookie`, `token`, `password`, `secret` или `jenkins-crumb` (без учёта регистра), заменяются на `[REDACTED]`. Для проверки подстановки используйте обычные несекретные значения. Перезапустите эмулятор, чтобы включить новый вывод.

## Сценарии

По умолчанию первый build возвращает Jenkins `FAILURE` и ведёт flow по `on_rework`; следующий возвращает `SUCCESS` и ведёт по `on_success`. Счётчик build сбрасывается при перезапуске эмулятора. Для следующих build результат можно переопределить без перезапуска:

```bash
curl -X POST http://127.0.0.1:8089/__admin/config \
  -H 'Content-Type: application/json' \
  -d '{"mode":"failure"}'
```

Чтобы вернуть автоматическую последовательность, отправьте `{"mode":"sequence"}` тем же запросом. Для упавшего build сервер отдаёт `result: "FAILURE"` из Jenkins build API, тестовый отчёт с `failCount: 1` и console log.

Чтобы вручную удержать build в состоянии `building: true`, поставьте задержку `0` **до** запуска flow:

```bash
curl -X POST http://127.0.0.1:8089/__admin/config \
  -H 'Content-Type: application/json' \
  -d '{"autoCompleteMs":0,"mode":"success"}'
```

Посмотрите номер в `/__admin/state`, затем завершите build:

```bash
curl -X POST http://127.0.0.1:8089/__admin/builds/1/complete \
  -H 'Content-Type: application/json' \
  -d '{"mode":"failure"}'
```

Номер build растёт в течение жизни процесса. Если при ручном завершении не указать `mode`, используется режим, выбранный на момент запуска build. Изменение `autoCompleteMs` влияет на новые build; уже запланированные таймеры сохраняются.

## Callback

Для callback backend должен быть запущен с `HGSDLC_EXTERNAL_GATE_CALLBACK_BASE_URL`, доступным эмулятору. Например, при локальном запуске backend на порту 8080 задайте `HGSDLC_EXTERNAL_GATE_CALLBACK_BASE_URL=http://127.0.0.1:8080` перед его запуском. В форме адаптера выберите **Callback** и сохраните его: HGSDLC выпустит callback-токен и покажет его один раз. Если окно уже закрыто, кнопка **Ротировать токен** выпустит новый токен и отменит прежний. Запустите или перезапустите эмулятор с полученным токеном:

```bash
cd testing/tools/jenkins-emulator
HGSDLC_CALLBACK_TOKEN='<токен из окна>' ./callback.sh
```

В callback-режиме каждый build по умолчанию завершается `SUCCESS`. Параметры
задаются явно в YAML адаптера; неявных `HGSDLC_*` больше нет:

```yaml
request:
  parameters:
    - name: REPOSITORIES
      value: '${repositories}'
      in: body
    - name: HGSDLC_CALLBACK_URL
      value: '${gate.callback_url}'
      in: body
```

Эмулятор получает callback URL из `HGSDLC_CALLBACK_URL` в body. Отдельный
`HGSDLC_GATE_ID` не нужен. Для другого имени/места задайте `CALLBACK_URL_PARAMETER`
и `CALLBACK_URL_IN=body|header|query`. После завершения build эмулятор отправляет
на полученный URL `Authorization: Bearer <токен>` и JSON статуса. Сам токен
настраивается через окружение эмулятора и не передаётся в запросе запуска.
В `/__admin/state` поле `callbackAttempts` показывает результат доставки.

В консоли и Jenkins console log (`logText/progressiveText`) выводятся все
полученные body/headers/query. JSON-значения, включая `REPOSITORIES`, форматируются
по строкам: видны URL и рабочая ветка каждого репозитория. Секретные поля
маскируются, в том числе внутри JSON. `requestLog` в `/__admin/state` содержит
тот же безопасный вывод. Обновите YAML старых адаптеров и перезапустите эмулятор.

## Параметры окружения

| Переменная | По умолчанию | Назначение |
| --- | --- | --- |
| `HOST` | `127.0.0.1` | Интерфейс прослушивания |
| `PORT` | `8089` | Порт (`0` — случайный свободный) |
| `PUBLIC_URL` | Адрес из `HOST` и `PORT` | URL, который попадёт в `Location` и ответы API; нужен при доступе из Docker |
| `JOB_PATH` | `e2e/gate-job` | Путь job для YAML адаптера |
| `EMULATOR_MODE` | `polling` | Доставка результата: `polling` или `callback` |
| `MODE` | `sequence` для polling, `success` для callback | Результат build: `sequence` (первый `FAILURE`, остальные `SUCCESS`), `success` или `failure` |
| `AUTO_COMPLETE_MS` | `1000` | Задержка завершения build; `0` — вручную |
| `JENKINS_USER`, `JENKINS_TOKEN` | пусто | Если заданы, проверять Basic credentials |
| `CALLBACK_URL_PARAMETER` | `HGSDLC_CALLBACK_URL` | Имя параметра callback URL |
| `CALLBACK_URL_IN` | `body` | Место callback URL: body, header или query |
| `HGSDLC_CALLBACK_TOKEN` | пусто | Токен, показанный после сохранения адаптера в режиме Callback; используется для входящего callback в HGSDLC |
| `REQUIRE_CRUMB` | `false` | Требовать `Jenkins-Crumb` для запуска |
| `ADMIN_TOKEN` | пусто | Если задан, admin API требует `X-Admin-Token` |

При доступе с другого компьютера или контейнера задайте `HOST=0.0.0.0`, `PUBLIC_URL` с адресом, доступным backend, и `ADMIN_TOKEN`. Не публикуйте этот эмулятор в открытой сети: он предназначен для локальной проверки.
