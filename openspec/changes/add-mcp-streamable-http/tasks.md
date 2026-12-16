# Tasks: Add MCP Streamable HTTP Transport

## 1. Модель данных и валидация (backend)

- [x] 1.1 Добавить значение `STREAMABLE_HTTP` в enum `McpTransport`
- [x] 1.2 Расширить `McpSettingsValidator`: принимать `connection.type = STREAMABLE_HTTP`, требовать `url` и `auth` по аналогии с `REMOTE_ENDPOINT`
- [x] 1.3 Обновить `McpSettingsValidator.resolveTransport` — маппинг `STREAMABLE_HTTP` → `McpTransport.STREAMABLE_HTTP`
- [x] 1.4 Проверить `McpRunSnapshot` / `McpRunSnapshotService` — проброс нового транспорта в снимок конфигурации рана

## 2. Рендеринг конфигов агентов (backend)

- [x] 2.1 `AgentMcpJson.toClaudeServer`: для `STREAMABLE_HTTP` добавлять `"type": "http"` в выходной объект
- [x] 2.2 Проверить `CodexMcpConfigRenderer` и `QwenCompatibleMcpConfigRenderer` — убедиться, что `STREAMABLE_HTTP` рендерится идентично `HTTP` (url/httpUrl)
- [x] 2.3 Обновить/добавить unit-тесты renderers: Claude (type=http), Codex, Qwen, Gigacode

## 3. Health-check сервис (backend)

- [x] 3.1 Создать `McpConnectionChecker` (application-слой): модель результата `{status, mode, protocolVersion, errorCode, message}`
- [x] 3.2 Реализовать modern-режим: POST с заголовками `Accept`, `MCP-Protocol-Version`, `Mcp-Method`, разбор modern JSON-RPC ошибок (`UnsupportedProtocolVersionError` со supported versions)
- [x] 3.3 Реализовать legacy-режим: `initialize` → `notifications/initialized` → `tools/list`, фиксация `protocolVersion` из ответа
- [x] 3.4 Реализовать классификацию ошибок: 401/403 → auth, timeout/DNS → network, malformed → not-mcp
- [x] 3.5 Unit-тесты checker с заглушками HTTP (modern OK, legacy OK, fallback, auth error, timeout, non-MCP)

## 4. API и интеграция (backend)

- [x] 4.1 Добавить endpoint проверки подключения `POST /settings/mcp-servers/test-connection` (config без сохранения), переиспользуя `McpConnectionChecker`
- [x] 4.2 Интегрировать health-check в `RunMcpPreflightService`: блокирующий issue при провале handshake, warning при сетевой ошибке
- [x] 4.3 Добавить кэш результатов health-check по `canonical_name` (TTL ≤ 60 с) в preflight
- [x] 4.4 Интеграционные тесты: endpoint test-connection, preflight с живым демо-сервером (`tools/mcp-server`, legacy-режим)

## 5. UI (frontend)

- [x] 5.1 Расширить тип `McpTransport` значением `STREAMABLE_HTTP`, добавить опцию в селектор транспорта `McpServersSection`
- [x] 5.2 Обновить `mcpConfigBuilder`: `STREAMABLE_HTTP` в `connection.type`, идентичная валидация полей как у `REMOTE_ENDPOINT`
- [x] 5.3 Добавить кнопку «Test connection» в форму сервера с отображением результата (режим modern/legacy, версия протокола или класс ошибки)
- [x] 5.4 Обновить тесты `McpServersSection.test.tsx`, `mcpConfigBuilder.test.ts`

## 6. Документация

- [x] 6.1 Обновить `docs/user-guide/flow-authoring/mcp.md`: описать Streamable HTTP, отличие от legacy HTTP, двухрежимную проверку
- [x] 6.2 Проверить `tools/mcp-server/README.md` — при необходимости уточнить, какой транспорт выбирать в настройках

## 7. Совместимость stateful Streamable HTTP

- [x] 7.1 Передавать `Mcp-Session-Id` из ответа `initialize` в `notifications/initialized` и `tools/list`; добавить регрессионный тест
- [x] 7.2 Обновить спецификацию health-check, дизайн и руководство пользователя

## 8. Проверка MCP с сохранёнными секретами

- [x] 8.1 Разрешать inline `SECRET` при первой проверке и безопасно разрешать `secret_id` сохранённого сервера по `server_id` с проверкой scope и владения
- [x] 8.2 Передавать `server_id` из формы редактирования; добавить backend и frontend регрессионные тесты
- [x] 8.3 Обновить спецификацию health-check, дизайн и руководство пользователя

## 9. Сохранение секретов при редактировании метаданных

- [x] 9.1 Воспроизвести и исправить потерю `secret_id` при изменении описания сохранённого MCP-сервера
- [x] 9.2 Обновить спецификацию и руководство пользователя
