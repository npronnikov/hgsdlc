# Design: MCP Streamable HTTP Transport

## Context

HGSDLC выступает MCP-клиентом в части конфигурации: backend хранит настройки серверов (`mcp_server_settings`), валидирует `config_json` и на старте рана рендерит конфиг под coding-агента (Claude JSON, Codex TOML, Qwen/GigaCode JSON). Сейчас поддержаны STDIO и HTTP; HTTP рендерится без явного типа транспорта, что актуальные версии Claude Code трактуют как stdio — конфиг фактически сломан. Preflight (`RunMcpPreflightService`) проверяет только наличие и enabled-статус сервера, не валидируя endpoint.

Спецификация MCP находится в переходе: ревизии 2025-03-26…2025-11-25 используют stateful Streamable HTTP с initialize-handshake и `Mcp-Session-Id`; draft-ревизия 2026-07-28 убирает сессии и handshake, делая протокол stateless с per-request metadata (`MCP-Protocol-Version`, `Mcp-Method`, `Mcp-Name` заголовки). Демо-сервер проекта (`tools/mcp-server`) говорит по 2025-06-18 (legacy-эпоха).

## Goals / Non-Goals

**Goals:**
- Третий транспорт `STREAMABLE_HTTP` сквозь всю цепочку: enum → валидация → UI → renderers.
- Двухрежимный health-check удалённого сервера: modern stateless → fallback legacy initialize-handshake.
- Health-check доступен в настройках сервера и в preflight рана.
- Явный `type=http` в Claude-конфиге для streamable HTTP.

**Non-Goals:**
- Перевод демо-сервера `tools/mcp-server` на ревизию 2026-07-28.
- OAuth-авторизация MCP (только NONE и BEARER, как сейчас).
- Поддержка WebSocket-транспорта.
- Автоматическая миграция существующих HTTP-серверов в Streamable HTTP.

## Decisions

### D1: Модель транспорта — третий enum, без миграции данных

`McpTransport` получает значение `STREAMABLE_HTTP`. В `config_json` поле `connection.type` принимает третье значение `STREAMABLE_HTTP` (параллельно `LOCAL_COMMAND` / `REMOTE_ENDPOINT`). `McpSettingsValidator.resolveTransport` мапит его на новый enum.

**Альтернатива:** трактовать существующий `HTTP` как streamable HTTP и починить рендеринг. Отклонено: меняет поведение существующих серверов без согласия пользователя (решение C1) — legacy SSE-серверы перестанут работать, если их конфиг вдруг начнёт рендериться с `type=http` для Claude.

### D2: Рендеринг конфигов агентов

| Агент | STDIO | HTTP (legacy) | STREAMABLE_HTTP |
|---|---|---|---|
| Claude | `command/args/env` | `url` + `headers` (без type, текущее поведение) | `"type": "http"`, `url`, `headers` |
| Codex | TOML `command/args` | TOML `url` (Codex remote = streamable) | TOML `url` (идентично) |
| Qwen/GigaCode | `command` | `httpUrl` | `httpUrl` (идентично) |

Для Codex и Qwen HTTP и STREAMABLE_HTTP не различаются в выходном конфиге — различие только в семантике health-check. Claude — единственный, где добавление `type` меняет поведение.

### D3: Health-check — двухрежимный, с фолбэком по спецификации

Новый сервис `McpConnectionChecker` (application-слой, HTTP через существующий `JdkExternalHttpTransport` / `java.net.http.HttpClient`):

```
check(url, auth, headers)
  │
  ├─ 1. MODERN: POST {jsonrpc, id, method: "ping", params: {_meta: {...}}}
  │     Заголовки: Accept: application/json, text/event-stream
  │               MCP-Protocol-Version: 2026-07-28
  │               Mcp-Method: ping
  │     ├─ 200 + valid JSON-RPC            → OK (modern)
  │     ├─ 400 + recognized modern error   → OK, retry с advertised supported version → OK (modern)
  │     └─ иначе ↓
  │
  ├─ 2. LEGACY: POST initialize (protocolVersion 2025-06-18, capabilities, clientInfo)
  │     ├─ 200 + result.protocolVersion    → сохранить Mcp-Session-Id, если возвращён
  │     │                                  → POST notifications/initialized и tools/list с Mcp-Session-Id → OK (legacy)
  │     └─ иначе ↓
  │
  └─ 3. FAIL: классифицировать (401/403 auth, 404 endpoint, timeout сеть, malformed не MCP)
```

Распознавание «recognized modern JSON-RPC error» — по кодам из спецификации (`UnsupportedProtocolVersionError` со списком supported versions).

**Альтернатива:** только legacy handshake. Отклонено: не детектирует modern-серверы, противоречит спецификации (решение A3).

### D4: Интеграция в preflight — мягкая блокировка

`RunMcpPreflightService` расширяется: для серверов с HTTP/STREAMABLE_HTTP выполняется health-check.

- Структурные проблемы (`MCP_REF_NOT_FOUND`, `MCP_REF_DISABLED`, невалидный конфиг) — блокируют, как сейчас.
- Провал health-check добавляет issue с отдельным кодом (`MCP_ENDPOINT_UNREACHABLE`, `MCP_HANDSHAKE_FAILED`) — **блокирующий**, т.к. запуск рана с гарантированно мёртвым сервером бессмысленен.
- Сетевые ошибки (timeout, DNS) — **не блокируют**, добавляется warning-issue, чтобы запуск не завис от временной недоступности чужого сервера.

**Альтернатива:** жёсткая блокировка при любой ошибке. Отклонено: run с stdio-серверами не должен зависеть от чужой сети (из обсуждения B3).

### D5: API для Test connection

`POST /api/settings/mcp-servers/test-connection` и project-scoped аналог — принимают `canonical_name`, `config` и опциональный `server_id`, выполняют health-check, возвращают `{status: ok|failed, mode: modern|legacy, protocol_version, error_code?, message?}`. Реализация переиспользует `McpServerPreviewService`-паттерн.

`PLAIN` и `SECRET` с inline `value` проверяются без сохранения. Для `SECRET` с одним `secret_id` требуется `server_id`: backend проверяет, что сервер существует в запрошенной global/project scope, а секрет принадлежит этому серверу. Значение читается только для формирования исходящих заголовков и не попадает в ответ API.

### D6: Сохранение идентификатора секрета в форме редактирования

`auth_secret_id` регистрируется как скрытое поле Ant Design Form. Это включает идентификатор в `onValuesChange`, `validateFields` и PUT payload при изменении описания и других независимых полей. Маска токена не сериализуется как новое значение; существующее поведение `buildMcpValue` сохраняется.

## Risks / Trade-offs

- **Ревизия 2026-07-28 — draft.** Заголовки/коды ошибок могут измениться → изолировать версии протокола в константах, легко обновить.
- **Legacy-серверы с нестандартным поведением** (n8n-проблема из исследования — 400 после initialize) → полный fallback-цикл с `tools/list` в конце, не только initialize; нарастающий таймаут.
- **SSRF в Test connection** — endpoint может указывать внутрь сети → проверка выполняется только с правами админа, как и сохранение настроек; фиксированный таймаут (например, 10 с).
- **Preflight станет медленнее** на N HTTP-серверов → health-check в preflight кэшировать на короткое окно (например, 30 с) по `canonical_name`, параллельные проверки.

## Migration Plan

Деплой без миграции: новое значение enum допустимо в VARCHAR-колонке. Существующие серверы `HTTP` продолжают работать как раньше. Rollback — откат деплоя, данные не менялись.

## Open Questions

- Фиксировать ли в health-check конкретный список поддерживаемых ревизий протокола (2025-03-26, 2025-06-18, 2025-11-25) или доверять advertise от сервера?
- Нужен ли в UI бейдж «legacy» рядом с HTTP и подсказка про Streamable HTTP для новых серверов?
