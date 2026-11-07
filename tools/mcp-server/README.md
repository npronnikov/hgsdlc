# MCP-сервер для проверки Flow и демонстрационных тикетов

Небольшой stdio MCP-сервер на Node.js 20+ без npm-зависимостей. Инструмент `validate_flow` принимает полный текст `FLOW.yaml` и вызывает существующий `POST /api/flows/validate`. Инструмент `get_ticket` возвращает демонстрационную задачу по номеру тикета. Он используется в [Qwen Flow](../../docs/aidlc/flows/ticket-over-mcp/README.md).

## Запуск

Запустите [`mcp-server.sh`](mcp-server.sh): скрипт сам переходит в свой каталог и запускает Node.js. Нужен Node.js 20+; устанавливать npm-зависимости не требуется. Сервер работает через stdin/stdout, поэтому запускайте его как MCP-команду, а не в отдельном терминале для HTTP-запросов.

В **Project Settings → MCP servers** добавьте включённый сервер:

- **Name / canonical_name:** `demo-ticket`
- **Connection type:** `STDIO` (`LOCAL_COMMAND`)
- **Command:** `/Users/nick/IdeaProjects/hgsdlc/tools/mcp-server/mcp-server.sh`
- **Arguments:** пусто

Для поля **Configuration JSON** готов файл [`project-config.json`](project-config.json):

```json
{
  "connection": {
    "type": "LOCAL_COMMAND",
    "command": "/Users/nick/IdeaProjects/hgsdlc/tools/mcp-server/mcp-server.sh"
  }
}
```

Путь в JSON соответствует этому checkout. Если приложение запускает агента на другой машине или в контейнере, замените `connection.command` на абсолютный путь, доступный в среде агента. Название `demo-ticket` должно совпадать с `mcp_refs` в Flow.

Для `get_ticket` backend и токен не нужны. Для `validate_flow` нужны работающий backend и Bearer-токен пользователя с правом просмотра каталога. Получите токен через `POST /api/auth/login` или используйте действующий токен своей сессии. В настройках сервера задайте `HGSDLC_TOKEN` как секретную переменную окружения; не записывайте токен в JSON-файл. По умолчанию `HGSDLC_BASE_URL` равен `http://127.0.0.1:8080`; если агент запущен в контейнере, задайте адрес backend, доступный из контейнера.

Вызов инструмента:

```json
{"name":"validate_flow","arguments":{"flow_yaml":"id: example\n..."}}
```

Ответ содержит `valid`, `errors` и `normalized_assignments`. Невалидный Flow возвращает `valid: false`; ошибки соединения и авторизации возвращаются как ошибка инструмента.

## Демонстрационные тикеты

`get_ticket` принимает `ticket_number` и возвращает `ticket_number`, `task`, `output_path` и `content`. Доступны `DEMO-101` и `DEMO-102`; обе задачи требуют записать соответствующий текст в `docs/ticket-result.txt`. Неизвестный номер возвращает ошибку инструмента. Тикеты определены в `server.js` для локальной проверки, сервер не обращается к внешнему трекеру задач.

```json
{"name":"get_ticket","arguments":{"ticket_number":"DEMO-101"}}
```

Проверка сервера: `cd tools/mcp-server && npm test`.
