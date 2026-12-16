# Proposal: Add MCP Streamable HTTP Transport

## Why

Спецификация MCP ввела Streamable HTTP как преемника устаревшего HTTP+SSE транспорта, а draft-ревизия 2026-07-28 сделала его безсессионным и stateless. HGSDLC поддерживает только STDIO и HTTP (legacy SSE), из-за чего пользователи не могут подключить современные MCP-серверы, а генерация Claude-конфигов без явного `type` ломается на актуальных версиях Claude Code. Preflight перед запуском рана проверяет только наличие сервера в настройках, но не валидирует, что endpoint реально говорит по протоколу MCP.

## What Changes

- Новый транспорт `STREAMABLE_HTTP` в модели MCP-серверов: enum `McpTransport`, селектор в UI настроек сервера, валидация `connection.type=STREAMABLE_HTTP`, рендеринг конфигов для всех агентов (Claude получает явный `"type": "http"`).
- Существующие серверы с транспортом `HTTP` сохраняются как legacy HTTP+SSE — автоматическая миграция не выполняется, выбор режима остаётся за пользователем.
- Двухрежимный health-check подключения к удалённому MCP-серверу: сначала modern stateless-запрос (заголовки `MCP-Protocol-Version`, `Mcp-Method`), при неуспехе — fallback на legacy initialize-handshake (`initialize` → `notifications/initialized` → `tools/list`) согласно разделу Backward Compatibility спецификации. Для stateful-серверов `Mcp-Session-Id` из ответа `initialize` передаётся в последующих запросах handshake.
- Проверка доступна в двух местах: кнопка Test connection в настройках сервера и preflight перед запуском рана (блокирующая для явно невалидных серверов, мягкая — при сетевых ошибках). Форма проверяет как новые inline-секреты, так и сохранённые `secret_id` по `server_id` с проверкой области и владения, не возвращая значения секрета.
- Обновление демо-сервера `tools/mcp-server` до актуальной ревизии протокола не входит в scope.

## Capabilities

### New Capabilities

- `mcp-server-transports`: модель данных и UI выбора транспорта MCP-сервера (STDIO / HTTP / Streamable HTTP), валидация конфигурации, рендеринг конфигов coding-агентов.
- `mcp-connection-health-check`: проверка доступности удалённого MCP-сервера по протоколу с двухрежимным handshake (modern stateless, legacy initialize) и интеграция в preflight запуска рана.

### Modified Capabilities

Нет — существующие capability не меняют требований, меняется только реализация.

## Impact

- **Backend**: `McpTransport`, `McpSettingsValidator`, `McpSettingsService`, renderers (`ClaudeMcpConfigRenderer`, `CodexMcpConfigRenderer`, `QwenCompatibleMcpConfigRenderer`), новый сервис health-check (использует `JdkExternalHttpTransport`), `RunMcpPreflightService`.
- **Frontend**: тип `McpTransport`, селектор транспорта в `McpServersSection`, кнопка Test connection, отображение результата проверки.
- **API**: новый endpoint проверки подключения (`POST /settings/mcp-servers/test-connection` или аналог), расширение ответа preflight.
- **БД**: значения enum в `mcp_server_settings.transport` — новое значение `STREAMABLE_HTTP`; миграция не требуется (VARCHAR-колонка).
- **Документация**: `docs/user-guide/flow-authoring/mcp.md`.
