# Spec Delta

## Purpose

Показывать пользователю понятную и полную причину отказа API на языке интерфейса, связывая нарушения с полями и сохраняя несохранённую работу во всех затронутых формах.

## ADDED Requirements

### Requirement: Unified compatible error decoding

Frontend SHALL сохранять HTTP status, публичный code, безопасное message, legacy errors/details и структурированные violations для обычного JSON, blob и HTTP-отказа до начала stream. Тело ответа SHALL читаться один раз; malformed/non-envelope JSON, plain text, network failure и abort SHALL обрабатываться без ошибки повторного чтения body или показа сырого JSON/HTML. Существующее строковое представление API exception и обработка 401 SHALL сохраняться для legacy consumers. ACP in-band events SHALL сохранять текущий отдельный протокол.

#### Scenario: A blob export returns a validation envelope
- **WHEN** export либо raw-file request получает JSON error вместо blob
- **THEN** UI получает тот же нормализованный error, что и при обычном API request, а не строку JSON

#### Scenario: An error response contains unexpected JSON
- **WHEN** HTTP failure содержит JSON без штатного envelope либо повреждённый JSON
- **THEN** UI показывает безопасный статус/причину или локализованный transport fallback, не заменяя отказ ошибкой уже прочитанного body

### Requirement: Localized errors independent of count

Единый renderer SHALL одинаково локализовать одиночные и множественные нарушения по стабильному rule code, field label и params на ru/en. Для legacy errors SHALL сохраняться существующие переводы, а неизвестное безопасное серверное сообщение SHALL NOT исчезать за общей фразой «Не удалось сохранить». Неизвестный новый rule code SHALL допускать безопасный message fallback с контекстом поля. Непредвиденный 5xx SHALL показывать безопасное локализованное сообщение без технического payload.

#### Scenario: A long description is rejected in either editor
- **WHEN** flow либо skill сохранение возвращает max_length description с max=1024
- **THEN** русская локаль показывает «Описание: максимум 1024 символа», а английская эквивалентное объяснение, независимо от количества других ошибок

#### Scenario: An older backend returns an unmapped safe message
- **WHEN** backend возвращает validation_error с безопасным сообщением, отсутствующим в legacy translations
- **THEN** сообщение остаётся доступно пользователю вместе с контекстом операции, а не заменяется одним fallback

### Requirement: Field feedback and accessible complete summaries

Затронутые формы SHALL показывать актуальные нарушения у доступных редактируемых полей и сводку; ошибки YAML/node SHALL указывать поле и node либо доступную позицию документа. Неизвестный path SHALL оставаться в сводке, а не отбрасываться. Краткий toast SHALL NOT быть единственным способом прочитать длинную причину или более 10 возвращённых ошибок: полный набор полученных диагностик SHALL быть доступен в раскрываемой или постоянной области. Если backend явно усёк результат, UI SHALL сообщать об этом. Секретные значения SHALL NOT попадать в отображение.

#### Scenario: Many long errors are returned
- **WHEN** ответ содержит 12 нарушений с сообщениями длиннее 100 символов
- **THEN** пользователь может прочитать все 12 полученных сообщений полностью, включая пути и параметры ограничения

#### Scenario: A nested repository field fails validation
- **WHEN** ответ указывает `/repositories/1/repo_url`
- **THEN** соответствующая строка формы получает field error, а сводка сохраняет ту же причину

### Requirement: Error feedback preserves draft ownership

Frontend SHALL сохранять введённые значения, YAML, файлы и открытый edit context при validation/conflict/transport failure. Ошибки SHALL принадлежать actor, ресурсу, версии и revision запроса; поздний ответ SHALL NOT менять draft или ошибки другого контекста. Исправление поля SHALL очищать только относящуюся к нему устаревшую диагностику. Conflict SHALL NOT вызывать молчаливое повторное сохранение с новой resource version. Backend SHALL оставаться источником истины для ролей и допустимости значений.

#### Scenario: A failed save keeps the draft
- **WHEN** сервер отклоняет сохранение flow, skill, subagent, проекта или административной формы
- **THEN** введённые данные остаются доступны для исправления, success не показывается и форма не закрывается как успешно сохранённая

#### Scenario: An obsolete response arrives after editing or navigation
- **WHEN** после отправки пользователь меняет revision либо переходит к другому actor/resource/version
- **THEN** старые field errors не назначаются новому draft и не заменяют его текущую диагностику

### Requirement: Shared feedback covers existing operation surfaces

Единый feedback SHALL применяться к сохранению/публикации/удалению draft/отзыву публикации каталога; проектам, репозиториям и project settings; пользователям/командам; SCM/API keys/MCP/webhooks/external adapters/runtime settings; форме запуска и форме сохранения расписания; benchmark validation/override/export; repair и переименованию чата. Existing error codes и специфические UI recovery actions SHALL сохраняться, но причина отказа SHALL NOT отбрасываться только из-за использования другой формы. Изменение результата ручного trigger расписания и диагностики фоновых попыток не входит в этот change.

#### Scenario: Chat rename exceeds the title limit
- **WHEN** сервер отклоняет переименование чата по ограничению title
- **THEN** UI показывает причину и лимит, сохраняет введённое имя для исправления и не заменяет отказ одним общим rename error

#### Scenario: A publication draft is locked
- **WHEN** save/delete/withdraw операция отклонена по текущему publication state
- **THEN** UI показывает локализованную причину недоступности операции, не скрывая её за общей ошибкой сохранения или удаления
