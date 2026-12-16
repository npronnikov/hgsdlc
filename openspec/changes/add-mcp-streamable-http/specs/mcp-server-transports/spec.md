# Spec: mcp-server-transports

## ADDED Requirements

### Requirement: Поддержка трёх транспортов MCP-сервера

Система SHALL поддерживать три транспорта для MCP-сервера: `STDIO`, `HTTP` (legacy HTTP+SSE) и `STREAMABLE_HTTP`. Транспорт выбирается при создании сервера и хранится в поле `transport` сущности настройки MCP-сервера.

#### Scenario: Создание сервера с транспортом Streamable HTTP

- **WHEN** администратор создаёт MCP-сервер с `connection.type = "STREAMABLE_HTTP"` и корректным `connection.url`
- **THEN** сервер сохраняется с `transport = STREAMABLE_HTTP` и проходит валидацию

#### Scenario: Невалидный тип соединения

- **WHEN** пользователь сохраняет сервер с `connection.type`, отличным от `LOCAL_COMMAND`, `REMOTE_ENDPOINT` или `STREAMABLE_HTTP`
- **THEN** система отклоняет сохранение с ошибкой валидации, указывающей допустимые типы

### Requirement: Валидация конфигурации по типу транспорта

Система SHALL валидировать обязательные поля конфигурации в зависимости от транспорта: для `LOCAL_COMMAND` — `connection.command`, для `REMOTE_ENDPOINT` и `STREAMABLE_HTTP` — `connection.url` и `connection.auth`.

#### Scenario: Streamable HTTP без URL

- **WHEN** пользователь сохраняет сервер с `connection.type = "STREAMABLE_HTTP"` без поля `connection.url`
- **THEN** система отклоняет сохранение с ошибкой «url is required»

### Requirement: Рендеринг конфигурации для Claude

Для транспорта `STREAMABLE_HTTP` система SHALL генерировать Claude-конфигурацию с явным полем `"type": "http"`, URL и заголовками. Для транспорта `HTTP` (legacy) конфигурация SHALL сохраняться без поля `type` (текущее поведение).

#### Scenario: Claude-конфиг для Streamable HTTP

- **WHEN** рендерится MCP-конфиг для агента Claude с сервером транспорта `STREAMABLE_HTTP` с URL `https://mcp.example.com/mcp`
- **THEN** секция сервера содержит `"type": "http"` и `"url": "https://mcp.example.com/mcp"`

#### Scenario: Claude-конфиг для legacy HTTP не меняется

- **WHEN** рендерится MCP-конфиг для агента Claude с сервером транспорта `HTTP`
- **THEN** секция сервера содержит `url` и не содержит поля `type`

### Requirement: Рендеринг конфигурации для Codex и Qwen-совместимых агентов

Для транспортов `HTTP` и `STREAMABLE_HTTP` система SHALL генерировать идентичный выходной конфиг для Codex (TOML `url`) и Qwen/GigaCode (`httpUrl`), так как эти агенты используют Streamable HTTP для удалённых серверов по умолчанию.

#### Scenario: Codex-конфиг идентичен для обоих HTTP-транспортов

- **WHEN** рендерится MCP-конфиг для агента Codex с сервером транспорта `STREAMABLE_HTTP`
- **THEN** в TOML-секции `[mcp_servers.<ref>]` присутствует `url`, совпадающий с `connection.url`

### Requirement: Сохранение ссылки на секрет при редактировании сервера

При редактировании сохранённого MCP-сервера UI SHALL сохранять `secret_id` токена авторизации при изменении описания или других полей, не связанных с заменой токена. Скрытое служебное поле SHALL входить в значения формы, используемые для предпросмотра и сохранения.

#### Scenario: Изменение только описания

- **GIVEN** сохранённый сервер использует Bearer-токен с `kind = SECRET` и существующим `secret_id`
- **WHEN** пользователь изменяет только описание и сохраняет сервер
- **THEN** запрос обновления содержит новое описание и исходный `secret_id`, а токен не заменяется маской и не удаляется

### Requirement: Отображение выбора транспорта в UI

UI настроек MCP-серверов SHALL предоставлять выбор из трёх транспортов: STDIO, HTTP, Streamable HTTP. Для Streamable HTTP SHALL отображаться те же поля, что для HTTP (URL, auth type, token, headers).

#### Scenario: Селектор транспорта в форме сервера

- **WHEN** пользователь открывает форму создания MCP-сервера
- **THEN** доступны опции «STDIO», «HTTP» и «Streamable HTTP», при выборе «Streamable HTTP» показываются поля URL и авторизации
