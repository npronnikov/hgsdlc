# HG MCP

Локальный stdio-сервер для HG External API v1. Требуется Python 3.11+.

В каталоге `tools/hg-mcp` выполните

```sh
python3 -m venv .venv
.venv/bin/python -m pip install -c requirements-test.lock '.[test]'
.venv/bin/python -m pytest -q
```

В MCP-клиенте укажите абсолютный путь к `.venv/bin/hg-mcp` и передайте переменные среды процесса.

- `HG_BASE_URL` — адрес HG по HTTPS, например `https://hg.example.org`. HTTP разрешён для локальных проверок на loopback.
- `HG_API_KEY` — секрет ключа USER из хранилища секретов клиента. Храните его вне общего конфига проекта.

Список инструментов доступен без сети и ключа. Вызовите `list_projects`, чтобы проверить подключение и увидеть пересечение разрешённых проектов ключа и действующих прав пользователя. Для SYSTEM используйте прямой HTTP.
