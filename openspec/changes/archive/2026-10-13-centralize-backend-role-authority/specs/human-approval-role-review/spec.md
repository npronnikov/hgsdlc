# Spec Delta

## MODIFIED Requirements

### Requirement: Flow editor preserves the new assignment contract

Редактор SHALL предоставлять выбор одной assignee-роли и массива reviewer-ролей и SHALL согласованно сохранять их в YAML и графе. Валидация SHALL NOT обходиться молчаливым удалением старого allowed_roles при импорте human_approval. Смена сохранённой версии SHALL сохранять существующий согласованный снимок YAML/графа/метаданных. Допустимые варианты ролей, их labels, default assignee и ограничения выбора SHALL поступать из backend role catalog; frontend SHALL NOT содержать собственный whitelist или ролевой default. Backend SHALL определять допустимость и нормализацию assignments через read-only flow validation и повторную validation при save/publish. Неизвестные значения и legacy-поля SHALL сохраняться в draft до серверного решения; устаревший validation response SHALL NOT заменять состояние другого draft/flow/version.

#### Scenario: Assignment survives YAML graph round-trip
- **WHEN** пользователь сохраняет human_approval с assignee PRODUCT_OWNER и reviewers [DEV, QA], затем открывает YAML и граф
- **THEN** assignee остаётся scalar, reviewers остаётся массивом, а allowed_roles не добавляется

#### Scenario: Legacy YAML is imported through graph editor
- **WHEN** старый approval YAML с allowed_roles открывается в редакторе
- **THEN** система показывает серверную ошибку старого поля и не превращает его молча в валидный gate с fallback TEAM_MEMBER
- **AND** legacy-поле и исходный YAML остаются доступны пользователю для исправления

#### Scenario: Absent assignee uses a server default without rewriting YAML
- **WHEN** редактор открывает ноду без assignee и получает default из backend catalog
- **THEN** selector показывает этот default, но round-trip без пользовательского изменения не добавляет assignee в YAML

#### Scenario: Server supplies a client-unknown role
- **WHEN** backend catalog и validation допускают role id, не известный предыдущей сборке frontend
- **THEN** редактор показывает вариант и сохраняет его как строку без локального отказа whitelist

#### Scenario: Server rejects an unknown or malformed assignment
- **WHEN** пользователь импортирует unknown role, reviewers с дублями после нормализации или reviewers с effective assignee
- **THEN** редактор показывает backend node/field/value ошибку, сохраняя неверные значения в draft
- **AND** не удаляет поля и не заменяет роль локальным default

#### Scenario: Validation response belongs to a previous draft
- **WHEN** пользователь изменил YAML либо переключил flow/version до завершения validation request
- **THEN** прежний response не очищает ошибки новой revision и не применяет normalization к другому YAML/graph/metadata snapshot

#### Scenario: Validation or role catalog is unavailable
- **WHEN** backend metadata или validation не загрузились
- **THEN** редактор сохраняет draft, показывает loading/error/retry и не объявляет assignments серверно проверенными
- **AND** choices/defaults не восстанавливаются из локальных role ids
