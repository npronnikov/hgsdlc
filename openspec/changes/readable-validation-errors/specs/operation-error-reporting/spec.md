# Spec Delta

## Purpose

Сделать результаты составных и отложенных операций достоверными: пользователь должен отличать успешное выполнение, частичный результат и отказ, сохраняя безопасную причину проблемы.

## ADDED Requirements

### Requirement: Manual schedule triggers expose actual outcomes

Ответ ручного trigger расписания SHALL явно сообщать, создан ли новый run, и SHALL содержать его ID только для подтверждённого создания. При отказе SHALL предоставляться безопасный публичный code/message/violations; существующие schedule response fields SHALL сохраняться. Frontend SHALL показывать success только для подтверждённого создания, не для одного HTTP 2xx. Неудача SHALL сохранять schedule и ранее известные run IDs, не выдавая старый run за результат нового trigger.

#### Scenario: Creating the scheduled run fails validation
- **WHEN** ручной trigger не создаёт run из-за отсутствующих env variables, невалидных bindings либо недоступного flow
- **THEN** ответ содержит явный failed outcome с действительной безопасной причиной, UI показывает отказ и не сообщает, что run запущен

#### Scenario: A trigger creates a run
- **WHEN** создание run подтверждено
- **THEN** outcome содержит новый run ID и UI может сообщить об инициированном запуске, не утверждая завершение исполнения

### Requirement: Scheduled failures retain safe diagnostics

При фоновом и ручном отказе создания run schedule SHALL сохранять безопасную причину последней попытки и предоставлять её в последующих чтениях наряду с существующим last_launch_error_code. Успешная последующая попытка SHALL очищать устаревшую ошибку. Сбой записи diagnostics SHALL NOT маскировать исходный отказ, создавать ложный success или повторять launch mutation автоматически. Расписание SHALL сохранять текущую overlap/dispatch semantics.

#### Scenario: The page is reloaded after a failed scheduled attempt
- **WHEN** пользователь повторно загружает расписание после неудачного создания run
- **THEN** он видит безопасную причину последней попытки, а не только общий SCHEDULE_RUN_CREATE_FAILED

#### Scenario: A later attempt succeeds
- **WHEN** после исправления конфигурации очередная попытка создаёт run
- **THEN** last launch diagnostics очищаются и UI не показывает старую ошибку как текущую

### Requirement: Repair reports retain structured item errors

Catalog repair SHALL сохранять существующие статусы и счётчики, дополняя ошибки элементов безопасными rule codes и путями полей. Partial success SHALL отличаться от полного успеха; frontend SHALL предоставлять доступ ко всем возвращённым item errors, а не только необратимо обрезанному preview. Файл SHALL обозначаться относительно каталога без раскрытия внутреннего абсолютного пути. Ошибка одного элемента SHALL сохранять существующую изоляцию от валидных независимых элементов.

#### Scenario: One catalog item violates a storage limit
- **WHEN** repair импортирует валидный элемент и элемент с длинным metadata description
- **THEN** отчёт показывает частичный результат, относительный файл и нарушение description без SQL; UI не показывает полный success

### Requirement: Benchmark indexing reports skipped invalid tasks

Операция настройки каталога benchmark tasks с запросом отчёта SHALL возвращать статус, число обработанных/успешных/пропущенных задач и безопасные ошибки каждой обнаруженной невалидной задачи, включая invalid YAML, превышение лимита, невалидные attachments и отсутствие reference. Existing clients без запроса отчёта SHALL сохранять текущий успешный 204 response. Frontend SHALL запрашивать отчёт и отличать частичную/полную неудачу от полного успеха. Задачи, сохранённые для связанных исторических cells, SHALL NOT удаляться либо считаться повторно валидными только из-за ошибки нового чтения.

#### Scenario: Indexing skips a task with malformed YAML
- **WHEN** каталог содержит одну валидную задачу и одну задачу с ошибкой task.yaml
- **THEN** запрашивающий отчёт клиент получает partial outcome с ключом задачи и безопасной причиной; UI не ограничивается исчезновением задачи из списка

#### Scenario: An older client configures a valid tasks directory
- **WHEN** клиент вызывает существующую операцию без opt-in отчёта
- **THEN** успешный ответ остаётся 204 и не требует нового формата тела

#### Scenario: All candidate tasks are invalid
- **WHEN** ни одна обнаруженная задача не проходит проверку
- **THEN** запрашивающий отчёт клиент получает явно неуспешный результат индексации и причины, без полного success toast
