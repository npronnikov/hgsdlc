# MCP-сервер для проверки Flow и демонстрационных тикетов

Небольшой MCP-сервер на Node.js 20+ без npm-зависимостей. Поддерживает Streamable HTTP и stdio. Инструмент `validate_flow` принимает полный текст `FLOW.yaml` и вызывает существующий `POST /api/flows/validate`. Инструмент `get_ticket` возвращает демонстрационную задачу по номеру тикета. Он используется в [Qwen Flow](../../docs/aidlc/flows/ticket-over-mcp/README.md).

## Удалённое подключение через HTTP

Запустите [`mcp-http.sh`](mcp-http.sh):

```bash
cd tools/mcp-server && ./mcp-http.sh
```

По умолчанию он слушает `127.0.0.1:3333`, MCP endpoint — `http://127.0.0.1:3333/mcp`. Сервер запускается отдельно от Qwen и может обслуживать несколько клиентов. В **Project Settings → MCP servers** создайте включённый сервер с именем `demo-ticket`, выберите `Streamable HTTP` (`REMOTE_ENDPOINT` для legacy-совместимости) и вставьте [`project-config.json`](project-config.json) в поле Configuration JSON. Имя должно совпадать с `mcp_refs` в Flow. Кнопка **Test connection** проверит handshake до запуска рана.

Для доступа с другой машины запустите сервер с адресом нужного сетевого интерфейса и токеном, например:

```bash
MCP_HTTP_HOST=0.0.0.0 MCP_HTTP_PORT=3333 MCP_HTTP_TOKEN='<secret>' ./mcp-http.sh
```

В конфиге проекта замените `connection.url` на адрес, доступный агенту, например `https://mcp.example.com/mcp`. При работе за пределами локальной машины используйте HTTPS через reverse proxy и в настройках сервера задайте **Bearer** с тем же токеном как секрет. Сервер требует `MCP_HTTP_TOKEN` при привязке к нелокальному адресу. Запросы с браузерным заголовком `Origin` отклоняются.

Локальный конфиг:

```json
{
  "connection": {
    "type": "REMOTE_ENDPOINT",
    "url": "http://127.0.0.1:3333/mcp",
    "auth": { "type": "NONE" }
  }
}
```

Если агент запускается в контейнере, `127.0.0.1` означает сам контейнер: укажите URL сервера, доступный из контейнера.

## Локальное подключение через stdio

Прежний [`mcp-server.sh`](mcp-server.sh) и [`project-config.stdio.json`](project-config.stdio.json) сохранены для запуска MCP как локальной команды.

Для `get_ticket` backend и токен не нужны. Для `validate_flow` нужны работающий backend и Bearer-токен пользователя с правом просмотра каталога. Получите токен через `POST /api/auth/login` или используйте действующий токен своей сессии. Задайте `HGSDLC_TOKEN` в окружении **процесса MCP-сервера**, не в конфиге проекта. По умолчанию `HGSDLC_BASE_URL` равен `http://127.0.0.1:8080`; при запуске MCP-сервера в контейнере задайте адрес backend, доступный из контейнера.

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
