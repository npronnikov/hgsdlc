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

## Подключение клиента

Запускайте MCP под тем же пользователем ОС, что и клиент. Замените путь в примерах абсолютным путём к установленному `hg-mcp`. Если клиент фильтрует окружение, используйте его хранилище секретов или локальную обёртку, читающую ключ перед запуском.

### Qwen

Передайте `HG_API_KEY` процессу Qwen через секреты окружения. В локальном файле `.qwen/settings.json` задайте адрес сервера.

```json
{
  "mcpServers": {
    "hg": {
      "command": "/opt/hg-mcp/bin/hg-mcp",
      "args": [],
      "env": {"HG_BASE_URL":"https://hg.example.org"}
    }
  }
}
```

Проверьте соединение командой `qwen mcp list`.

### Codex

В `~/.codex/config.toml` перечислите имена переменных, которые Codex передаст серверу из окружения. Переменную `HG_DOWNLOAD_DIR` задаёт оператор для загрузки файлов.

```toml
[mcp_servers.hg]
command = "/opt/hg-mcp/bin/hg-mcp"
args = []
env_vars = ["HG_BASE_URL", "HG_API_KEY", "HG_DOWNLOAD_DIR"]
```

Проверьте регистрацию командой `codex mcp get hg`.

### Проверка каталога

В каждом клиенте выполните `tools/list` при выключенном HG. Затем подключитесь с ключом USER и вызовите `list_projects`. Выберите два разных `id` из доступных проектов и найдите один `flow_canonical_name` через `list_flows`. У `list_flows`, `list_skills`, `list_subagents` и `list_rules` общий каталог. Для запуска укажите выбранный `project_id` и то же каноническое имя Flow. В `list_rules` возвращаются шаблоны для провайдеров с `kind=template` и `version=null`.
