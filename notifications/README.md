# Notification webhook adapter

Небольшой HTTP-адаптер принимает исходящий вебхук HG SDLC, явно
перекладывает его поля в новое JSON-тело и отправляет его в другой сервис.
Внешние Python-зависимости не требуются.

## Настройка

1. Откройте `server.py` и задайте адрес получателя в константе:

   ```python
   TARGET_URL = "https://example.com/api/notifications"
   ```

   Для HTTPS-адресов адаптер всегда принимает любой сертификат и не
   проверяет совпадение hostname. Соединение шифруется, но его подлинность
   не подтверждается, поэтому такой режим следует использовать только в
   доверенной сети.

2. Задайте статичный peer в `server.py`:

   ```python
   PEER = "20b35cace2d611ef"
   ```

3. Настройте команды, проекты и участников в соседнем файле `teams.json`:

   ```json
   {
     "DEMO1": {
       "projects": ["project1", "project2"],
       "members": [
         {"login": "member1", "email": "member1@example.com"},
         {"login": "member2", "email": "member2@example.com"}
       ]
     },
     "DEMO2": {
       "projects": ["project3", "project4"],
       "members": [
         {"login": "member3", "email": "member3@example.com"},
         {"login": "member4", "email": "member4@example.com"}
       ]
     }
   }
   ```

   По входящему `projectName` адаптер находит команду, берёт email всех её
   участников и отправляет их массив в `to`. Email инициатора `triggeredBy`
   ищется среди участников всех команд и вместе с названием найденной по
   проекту команды добавляется в текст сообщения.

   `teams.json` читается и проверяется заново при каждом запросе на
   `/webhook`, поэтому после его изменения сервер перезапускать не нужно.
   Проект может принадлежать только одной команде. Один логин, встретившийся
   в разных командах, должен иметь одинаковый email. Повторяющиеся ключи JSON
   также запрещены. Неизвестный проект или инициатор отклоняется с HTTP `400`,
   а отсутствующий, повреждённый или неоднозначный `teams.json` — с HTTP `503`.

4. Задайте статическую основу ссылки на запуск:

   ```python
   RUN_CONSOLE_URL = "http://myservice/#/run-console?runId="
   ```

5. При необходимости измените таблицы `EVENT_TO_TARGET` и
   `EVENT_TO_RUSSIAN`. Поле `status` и строка «Статус запуска» формируются
   только по входящему `event`. Поле `runStatus` игнорируется: его отсутствие,
   неизвестное значение или противоречие с `event` не влияют на результат.
   Отсутствующий или неизвестный `event` отклоняется с HTTP `400`.

   | `event` | `status` | Статус запуска |
   |---|---|---|
   | `RUN_STARTED` | `OK` | запущен |
   | `RUN_COMPLETED` | `SUCCESS` | завершён успешно |
   | `RUN_FAILED` | `FAILURE` | завершён с ошибкой |
   | `RUN_CRASHED` | `FAILURE` | аварийно завершён |
   | `RUN_CANCELLED` | `ABORTED` | отменён |
   | `GATE_WAITING` | `UNSTABLE` | ожидает решения по гейту |
   | `GATE_DECIDED` | `OK` | решение по гейту принято |
   | `WAITING_PUBLISH` | `OK` | ожидает публикации |
   | `PUBLISH_STARTED` | `OK` | публикация начата |
   | `PUBLISH_COMPLETED` | `SUCCESS` | публикация завершена |
   | `PUBLISH_FAILED` | `FAILURE` | ошибка публикации |

6. Запустите адаптер из корня проекта:

   ```bash
   python3 notifications/server.py
   ```

7. В настройках исходящего вебхука HG SDLC укажите:

   ```text
   http://<адрес-машины>:8081/webhook
   ```

По умолчанию сервер слушает только `127.0.0.1:8081`. Если HG SDLC запущен
на другой машине или в отдельном контейнере, измените `HOST`, например на
`0.0.0.0`, и ограничьте сетевой доступ с помощью firewall.
Порт задаётся константой `PORT`.

## Исходящее тело

В target всегда отправляются только следующие поля:

```json
{
  "peer": "20b35cace2d611ef",
  "status": "SUCCESS",
  "text": "0J/RgNC+0LXQutGCOiAuLi4=",
  "url": "http://myservice/#/run-console?runId=<runId>&=/777/",
  "in_utf8": false,
  "to": ["member1@example.com", "member2@example.com"]
}
```

`text` содержит Base64 от UTF-8 текста:

```text
Команда: <team>
Проект: <projectName>
Ветка: <workBranch> → <targetBranch>
Статус запуска: <русскоязычный статус по event>
Запущено пользователем: <triggeredBy> (<email инициатора>)
[Ссылка на запуск] (http://myservice/#/run-console?runId=<runId>)
```

## Ручная проверка

После запуска сервера и настройки `TARGET_URL` отправьте тестовое событие:

```bash
curl --fail-with-body --request POST \
  --url http://127.0.0.1:8081/webhook \
  --header 'Content-Type: application/json' \
  --data '{
    "event": "RUN_COMPLETED",
    "runId": "f566a922-21b4-4509-a919-7a768e0f45b0",
    "runStatus": "COMPLETED",
    "flowId": "release-flow@1.0.0",
    "projectName": "project1",
    "publishMode": "PR",
    "prCommitStrategy": "SQUASH",
    "targetBranch": "main",
    "workBranch": "feature/manual-notification-test",
    "startedAt": "2026-09-02T10:00:00Z",
    "finishedAt": "2026-09-02T10:05:00Z",
    "triggeredBy": "member1"
  }'
```

Для проверки приоритета события замените `runStatus` на `FAILED` или удалите
это поле: при `event: RUN_COMPLETED` исходящий `status` останется `SUCCESS`,
а строка «Статус запуска» — «завершён успешно».

## Ответы сервера

- при успехе адаптер возвращает статус и тело ответа целевого сервиса;
- `400` — входящее тело не является корректным JSON-объектом вебхука;
- `404` — использован путь, отличный от `/webhook`;
- `411` — отсутствует заголовок `Content-Length`;
- `413` — тело запроса превышает лимит `MAX_REQUEST_BYTES`;
- `502` — целевой сервис недоступен или вернул HTTP-ошибку;
- `503` — константа `TARGET_URL` ещё не настроена или `teams.json` не может
  быть прочитан и однозначно проверен.

Ответ целевого сервиса ограничивается `MAX_TARGET_RESPONSE_BYTES`, чтобы
адаптер не загружал в память неограниченный объём данных. Для публичного
доступа рекомендуется ставить сервер за reverse proxy с TLS и лимитами
числа соединений.

## Тесты

```bash
python3 -m unittest discover -s notifications -v
```
