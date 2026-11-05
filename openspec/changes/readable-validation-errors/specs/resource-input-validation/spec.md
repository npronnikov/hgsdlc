# Spec Delta

## Purpose

Предотвращать отказы хранения и исполнения на исправимом пользовательском вводе, согласуя проверки фактически используемых значений во всех ресурсах API и путях импорта.

## ADDED Requirements

### Requirement: Validate normalized and derived catalog values

Сохранение и публикация flow, skill и subagent SHALL проверять действующие ограничения хранения после существующей нормализации и до записи. Проверки SHALL охватывать description, name/title, identifier, производный canonical name, team/source/fork metadata, skill/subagent tags, skill file paths и flow start node. Лимиты SHALL сохраняться: description flow/skill 1024, subagent 512; name/title/identifier/canonical name 255; team_code/source_ref/forked_by 128; source_path 512; forked_from 255; tag code 128; skill file path 1024; flow coding_agent 64 и risk_level 32. Невалидный ввод SHALL NOT обрезаться или частично сохраняться. Действующие проверки пакетов, frontmatter, графа, references и publication locks SHALL возвращать диагностируемые отказы по общему контракту.

#### Scenario: Boundary lengths are accepted and overflow is rejected
- **WHEN** нормализованное значение поля равно его лимиту либо превышает лимит на одну единицу
- **THEN** первое значение проходит проверку длины, а второе возвращает 400 с путём поля и лимитом без изменения сохранённого ресурса

#### Scenario: Version suffix overflows canonical name
- **WHEN** identifier сам помещается в 255 символов, но итоговое `id@version` превышает 255
- **THEN** сохранение отклоняется с нарушением итогового ограничения, связанным с identifier, до записи версии

#### Scenario: Skill package or publication is invalid
- **WHEN** package file слишком велик, путь небезопасен, frontmatter невалиден, reference недоступен для публикации либо draft заблокирован
- **THEN** ответ содержит безопасную причину, правило и путь доступного входного поля или operation-level нарушение

### Requirement: Validate all audited management resources

API SHALL проверять до записи следующие действующие ограничения: project name 255/description 2000; repository URL 512/default branch 255; team name 255; user display_name 255 при create/update; SCM provider name/username 255 и api_base_url 1024; API key name 255; webhook name/header_name 128, display_name 255, URL/token 2048; external adapter display_name 160; MCP canonical_name 255 и итоговый secret binding key 512. Существующие format/required/access правила SHALL сохраняться, а нарушения секретных полей SHALL NOT раскрывать их значения.

#### Scenario: A display name exceeds a storage limit
- **WHEN** пользователь создаёт либо обновляет пользователя, команду, проект или адаптер со слишком длинным именем
- **THEN** API возвращает 400 с соответствующим полем и точным лимитом вместо 500 либо ложного сообщения о дубликате

#### Scenario: A secret-derived key exceeds its limit
- **WHEN** имя SECRET environment entry либо header создаёт MCP binding key длиннее 512
- **THEN** API отклоняет входное имя до сохранения server/secrets и не возвращает секрет

### Requirement: Validate collection elements before transformation

API SHALL проверять `null` внутри обязательных списков и map values до преобразования в immutable collections или разыменования mapper. Проверки SHALL охватывать skill files, project repositories, run/schedule outbound_hooks и repository_aliases, repository_alias_mapping и repository_branch_overrides, run external_gate_bindings и API key allowed_project_ids. Пустое необязательное поле коллекции SHALL сохранять существующее значение по умолчанию; ошибка элемента SHALL указывать индекс или ключ и не приводить к NPE.

#### Scenario: A skill file or project repository is null
- **WHEN** запрос содержит `files: [null]` либо `repositories: [null]`
- **THEN** API возвращает 400 с путём `/files/0` либо `/repositories/0`, не изменяя ресурс

#### Scenario: A launch mapping contains null
- **WHEN** run или schedule содержит `repository_branch_overrides: {"main": null}` либо другой перечисленный невалидный элемент коллекции
- **THEN** API возвращает 400 с путём элемента до создания run/workspace/schedule

#### Scenario: An API key project identifier is null
- **WHEN** обновление allowed_project_ids содержит null
- **THEN** API возвращает 400 с индексом элемента вместо исключения преобразования UUID

### Requirement: Validate launch and downstream storage boundaries early

Создание/обновление run и schedule SHALL проверять пользовательские ветки до записи и исполнения Git: длина target/work/override branch не более 255 и допустимый Git branch format при сохранении текущего default `main`. Schedule SHALL проверять cron_expr 128 и flow_repository_alias 64. Flow validation/save/publish SHALL проверять node IDs не более 255, IDs external_gate не более 160 и известные на этом этапе логические пути артефактов не более 2048. Фактически вычисленные runtime paths и artifact keys SHALL проверяться до их записи по действующим лимитам 2048 и 255 соответственно, включая добавленные runtime prefixes. Исторический flow, прочитанный для нового запуска, SHALL повторно проходить применимые runtime boundary checks без переписывания истории.

#### Scenario: A non-start node identifier is too long
- **WHEN** YAML содержит обычную node с ID длиной 256 или external_gate с ID длиной 161
- **THEN** read-only validation сообщает `valid=false`, а save/publish возвращают 400 с путём node ID, не откладывая отказ до запуска

#### Scenario: A long but syntactically valid cron is submitted
- **WHEN** cron_expr допустим синтаксически, но длиннее 128
- **THEN** schedule не записывается и ответ указывает ограничение cron_expr

#### Scenario: An invalid or oversized branch is submitted
- **WHEN** project repository, run override или schedule содержит недопустимое имя ветки либо более 255 символов
- **THEN** API отклоняет значение до Git/persistence side effects, сохраняя default `main` для разрешённого пустого значения

### Requirement: Validate headers cursor values and storage-incompatible text

Idempotent endpoints SHALL отклонять Idempotency-Key длиннее 128 как ошибку header до reservation и бизнес-операции. Catalog pagination SHALL возвращать 400 для cursor с некорректным timestamp либо UUID. Пользовательские текстовые значения, которые сохраняются в PostgreSQL text/varchar и содержат U+0000, SHALL отклоняться до записи с безопасным путём поля без изменения прочих правил whitespace/Unicode.

#### Scenario: An oversized idempotency key is sent
- **WHEN** новый запрос idempotent endpoint содержит key длиной 129
- **THEN** API возвращает 400 с `location=header`, `path=/Idempotency-Key` и лимитом 128 без reservation или mutation

#### Scenario: Cursor timestamp cannot be parsed
- **WHEN** cursor содержит `not-a-date` перед разделителем и корректный UUID после него
- **THEN** query отклоняется с 400 и нарушением формата cursor вместо internal_error

#### Scenario: Description contains a null character
- **WHEN** сохраняемое description содержит U+0000
- **THEN** API возвращает 400 с нарушением допустимости текста до записи, одинаково независимо от используемой тестовой БД

### Requirement: Apply equivalent checks to imports and read-only validation

Catalog import/repair SHALL применять ограничения к фактически сохраняемым metadata, content и производным значениям, а не только к одноимённым frontmatter fields. Ошибки импорта SHALL идентифицировать относительный файл и поле без SQL. Read-only flow validation SHALL оставаться без mutations, сохранять `valid`, строковые `errors`, `normalized_assignments` и аддитивно предоставлять `violations`; save/publish SHALL повторять проверки и сохранять свои дополнительные metadata/reference/access checks. При старом успешном ответе без violations клиент SHALL сохранять совместимость.

#### Scenario: Frontmatter is valid but imported metadata description is oversized
- **WHEN** frontmatter skill содержит короткое description, а сохраняемое metadata description длиннее 1024
- **THEN** import отклоняет элемент с нарушением metadata description до записи и включает диагностику в repair report

#### Scenario: Validation precedes save
- **WHEN** YAML прошёл read-only validation, но metadata, references или текущая версия изменились перед save/publish
- **THEN** backend повторно проверяет операцию, возвращает её действительную причину отказа и не считает read-only validation разрешением на mutation
