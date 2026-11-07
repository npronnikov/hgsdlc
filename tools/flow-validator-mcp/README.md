# MCP-сервер для проверки Flow

Небольшой stdio MCP-сервер на Node.js 20+ без npm-зависимостей. Инструмент `validate_flow` принимает полный текст `FLOW.yaml` и вызывает существующий `POST /api/flows/validate`. Он проверяет YAML по той же схеме и правилам графа, что и приложение; ничего не сохраняет.

## Запуск

Нужны работающий backend и Bearer-токен пользователя с правом просмотра каталога. Получите токен через `POST /api/auth/login` или используйте действующий токен своей сессии. Не записывайте его в конфигурацию MCP открытым текстом.

Пример настройки stdio-клиента:

```json
{
  "command": "node",
  "args": ["/absolute/path/to/hgsdlc/tools/flow-validator-mcp/server.js"],
  "env": {
    "HGSDLC_BASE_URL": "http://127.0.0.1:8080",
    "HGSDLC_TOKEN": "<bearer-token>"
  }
}
```

Для **Settings → MCP servers** в HGSDLC выберите `LOCAL_COMMAND`, команду `node` и аргумент с абсолютным путём к `server.js`. Задайте `HGSDLC_TOKEN` как секретную переменную окружения сервера. По умолчанию `HGSDLC_BASE_URL` равен `http://127.0.0.1:8080`; если агент запущен в контейнере, укажите адрес backend, доступный из этого контейнера.

Вызов инструмента:

```json
{"name":"validate_flow","arguments":{"flow_yaml":"id: example\n..."}}
```

Ответ содержит `valid`, `errors` и `normalized_assignments`. Невалидный Flow возвращает `valid: false`; ошибки соединения и авторизации возвращаются как ошибка инструмента.

Проверка сервера: `cd tools/flow-validator-mcp && npm test`.
