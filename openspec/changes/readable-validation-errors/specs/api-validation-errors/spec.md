# Spec Delta

## Purpose

Обеспечить единый безопасный контракт публичных ошибок API, позволяющий клиенту определить причину отказа и поле для исправления без разбора технических исключений.

## ADDED Requirements

### Requirement: Additive structured validation errors

Публичный API SHALL сохранять envelope `status/error/meta`, существующие error codes и текстовый `message`, дополняя ошибки ввода `error.details.violations`. Каждое нарушение SHALL содержать стабильный `code`, `location` (`body`, `query` или `header`), `path`, безопасный `message` и объект `params`. `path` SHALL быть JSON Pointer относительно логического входа соответствующей location; вложенный документ `flow_yaml` SHALL адресоваться как `/flow_yaml/...`. Ошибка операции без конкретного поля SHALL использовать пустой path. Существующий `details.errors`, если он предоставлялся, SHALL оставаться массивом строк, а существующие field-key details SHALL сохраняться аддитивно. Клиент SHALL NOT нуждаться в разборе английского текста для распознавания новых правил.

#### Scenario: Oversized flow description identifies the field and limit
- **WHEN** сохранение flow отклонено из-за description длиннее 1024 допустимых единиц длины
- **THEN** API возвращает 400 с `error.code=validation_error` и нарушением `code=max_length`, `location=body`, `path=/flow_yaml/description`, `params.max=1024`
- **AND** `message` содержит безопасное объяснение, доступное и клиенту без поддержки violations

#### Scenario: Existing clients still read error lists
- **WHEN** ошибка графа раньше предоставляла несколько строк в `details.errors`
- **THEN** эти строки остаются массивом строк в том же поле, а структурированные нарушения добавляются отдельно

### Requirement: Correct failure classification

API SHALL возвращать 400 для невалидного ввода и отсутствующего обязательного параметра, 409 для известного конфликта состояния/версии/уникальности, 405 для неподдерживаемого метода, 415 для неподдерживаемого content type и 413 для превышения установленного ограничения размера запроса. Существующие 401/403/404 и специальные публичные коды SHALL сохранять свой смысл. Непредвиденные технические сбои SHALL оставаться 5xx с безопасным общим сообщением, а не маскироваться под ошибку пользователя.

#### Scenario: A required query parameter is missing
- **WHEN** запрос удаления MCP server не содержит обязательного `resource_version`
- **THEN** API возвращает 400 с нарушением `required`, `location=query`, `path=/resource_version`, а не internal_error

#### Scenario: HTTP protocol errors retain their standard status
- **WHEN** клиент использует неподдерживаемый HTTP method, content type либо превышает лимит request body
- **THEN** API возвращает соответственно 405, 415 либо 413 с безопасной причиной, не заменяя статус на 500

#### Scenario: An unexpected database failure is not a duplicate-name error
- **WHEN** запись адаптера не удалась по причине, не классифицированной как известный конфликт имени
- **THEN** API не сообщает, что имя занято; нарушение входных ограничений возвращается как validation error, а неклассифицированный технический сбой остаётся 5xx

### Requirement: Preserve actionable parsing and validation details

API SHALL сохранять пути ошибочных JSON/query/header значений и все обнаруженные независимые нарушения одного этапа проверки в детерминированном порядке. Структурно невалидный документ SHALL NOT передаваться на зависимые семантические проверки. Несколько нарушений одного поля и object-level violations SHALL NOT перезаписывать друг друга. При ограничении количества диагностик API SHALL явно сообщать об усечении; молчаливый выбор только первой schema error SHALL NOT считаться полным результатом.

#### Scenario: Multiple schema and field errors are returned
- **WHEN** один документ содержит несколько независимых ошибок schema либо несколько ограничений одного поля
- **THEN** ответ содержит каждую обнаруженную ошибку с её путём либо явный признак установленного ограничения количества диагностик

#### Scenario: A value has the wrong type
- **WHEN** поле UUID, enum, timestamp либо number не может быть разобрано
- **THEN** API сообщает код типа `invalid_type` или `invalid_format` и путь поля вместо одного общего текста про malformed request

### Requirement: Safe diagnostic content

Публичные сообщения и params SHALL NOT содержать SQL, stack traces, пароль, API token, содержимое секретных полей, исходный request body либо внутренние абсолютные пути. Для параметров локализации SHALL использоваться allowlist безопасных значений: ограничения, типы, публичные identifiers и разрешённые enum values. Ошибка секретного поля SHALL указывать его путь без отражения введённого значения. Полная техническая причина SHALL оставаться только в защищённой серверной диагностике.

#### Scenario: Invalid configuration contains a secret
- **WHEN** JSON/YAML parsing или сохранение невалидной конфигурации завершается ошибкой рядом с секретом
- **THEN** ответ позволяет определить поле или расположение ошибки, но не включает token, фрагмент исходного документа или SQL

#### Scenario: Unknown internal exception reaches the boundary
- **WHEN** сервер получает непредвиденное исключение с техническими деталями
- **THEN** клиент получает безопасный 5xx без содержимого исключения, а сервер сохраняет исходную причину в логе

### Requirement: Known persistence races are actionable conflicts

API SHALL классифицировать подтверждённый optimistic-lock conflict и известные нарушения уникальности пользовательских ресурсов как 409 даже при гонке после предварительной проверки. Ссылка на отсутствующий доступный пользователю ресурс SHALL отклоняться штатной проверкой до записи; ожидаемая ошибка ссылки SHALL NOT превращаться в generic 500. Неклассифицированные нарушения целостности SHALL NOT автоматически считаться дубликатами либо validation errors.

#### Scenario: Two requests update the same draft version
- **WHEN** два сохранения проходят предварительную проверку одной resource version и одно проигрывает при фиксации
- **THEN** проигравший получает 409 с безопасной причиной и без частично сохранённой версии

#### Scenario: A project is reassigned to a nonexistent team
- **WHEN** уполномоченный actor обновляет project team на отсутствующий UUID
- **THEN** API возвращает штатный отказ отсутствующей ссылки до сохранения, а существующий project остаётся неизменным
