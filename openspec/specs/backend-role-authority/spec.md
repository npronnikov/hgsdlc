# backend-role-authority Specification

## Purpose

Определить backend как единственный источник ролей, их metadata/defaults и разрешений пользователя, чтобы frontend отображал серверные данные и не поддерживал собственную ролевую модель доступа.

## Requirements

### Requirement: Backend publishes the canonical role catalog

Система SHALL предоставлять активному аутентифицированному пользователю GET `/api/auth/role-catalog` с role descriptors, наборами допустимых назначений для global/team user, approval assignee/reviewers и human_input allowed_roles, а также серверными defaults и constraints. Descriptor SHALL содержать id, scope, непустой label и необходимые категории существующих user statistics; presentation color SHALL быть необязательным и SHALL NOT определять права. Каталог SHALL формироваться из текущей серверной модели ролей без отдельно поддерживаемого whitelist. Назначения и defaults SHALL соответствовать серверной валидации; legacy aliases SHALL NOT предлагаться как новые назначения. Labels SHALL поддерживать ru/en по Accept-Language с en fallback.

#### Scenario: Technical input role is available
- **WHEN** backend поддерживает DEV, QA и SA как допустимые human_input роли и клиент загружает каталог
- **THEN** selector human_input предлагает эти роли из ответа сервера вместе с остальными допустимыми вариантами
- **AND** selector не ограничивается прежним локальным списком четырёх ролей

#### Scenario: Catalog includes defaults and localized labels
- **WHEN** авторизованный клиент запрашивает каталог с русской локалью
- **THEN** получает серверные labels и default approval assignee, соответствующий действующей backend модели
- **AND** запрос с неподдерживаемой локалью возвращает непустые en labels

#### Scenario: Anonymous or inactive actor requests catalog
- **WHEN** клиент не имеет действующей авторизации или account неактивен
- **THEN** каталог не выдаётся согласно существующей auth policy

### Requirement: Auth responses expose backend-derived capabilities

Успешные login и me SHALL содержать permissions текущего actor для просмотра/редактирования каталога, публикации, settings/MCP settings, users, product launch, run console/list, benchmark, создания/настроек/назначения команды проекта, cross-team views и flow debug. Permissions SHALL вычисляться по тем же серверным правилам, что проверяются соответствующими операциями. Общие capabilities SHALL NOT заменять проверку доступа к конкретному project/run/gate. Existing auth role fields SHALL сохраняться аддитивно совместимыми.

#### Scenario: Login and me describe the same current actor
- **WHEN** активный actor входит в систему и запрашивает me без изменения его назначения
- **THEN** обе проекции возвращают согласованные permissions при сохранении прежних auth fields

#### Scenario: Operator cannot edit administrator-only settings
- **WHEN** FLOW_CONFIGURATOR получает auth permissions
- **THEN** доступные ему operator actions разрешены, а administrator-only MCP/users actions запрещены по текущим backend guards

#### Scenario: General capability does not grant foreign project access
- **WHEN** пользователь с project/run capability выполняет действие над недоступным проектом другой команды
- **THEN** backend отклоняет действие по существующим scope checks независимо от capability в auth response

### Requirement: Frontend treats role identifiers as opaque server data

Production frontend SHALL получать role ids, options, defaults, labels и categories только из backend. Он SHALL NOT содержать собственные role-id enums/whitelists, role-to-capability таблицы, role-specific predicates, role-based defaults или role-id comparisons для прав, маршрутов, группировки пользователей и настройки flow. Frontend SHALL использовать серверные capabilities для navigation/guards/buttons, серверную category metadata для user groups и selected-gate permissions для gate actions. Role ids из snapshots, истории и API SHALL сохраняться и отображаться как непрозрачные строки; отсутствующий descriptor SHALL допускать plain-text id fallback только для отображения.

#### Scenario: Server returns a role unknown to the client build
- **WHEN** API fixture возвращает допустимый новый role descriptor и явные capabilities без обновления frontend bundle
- **THEN** форма показывает role option, navigation использует capabilities и role id не отвергается локальным whitelist

#### Scenario: Permission contradicts an old role assumption
- **WHEN** API запрещает action, который старый frontend разрешал бы по известному role id
- **THEN** новый frontend запрещает action независимо от roles field
- **AND** разрешённый сервером action не скрывается из-за отсутствия знакомой frontend роли

#### Scenario: Historical role is absent from the catalog
- **WHEN** читаемая история содержит сохранённый role id без descriptor в текущем каталоге
- **THEN** id отображается как plain text без потери записи и без предоставления прав

### Requirement: Missing authorization metadata fails closed without losing drafts

При отсутствии, ошибке загрузки или невалидной форме auth permissions, role catalog либо selected-gate permissions frontend SHALL запрещать зависящие от них действия и предоставлять видимый loading/error/retry. Только explicit boolean true SHALL разрешать capability. Клиент SHALL NOT восстанавливать права или defaults из известных ему role ids. Ошибка загрузки, отказ 403, смена actor и поздний ответ SHALL NOT уничтожать пользовательский draft или переносить permissions на другой actor/gate/version. Logout SHALL очищать actor-specific данные.

#### Scenario: New frontend receives an older auth response
- **WHEN** ответ содержит roles, но не содержит permissions
- **THEN** защищённые действия остаются недоступными и клиент предлагает повторно загрузить authorization data
- **AND** роли не используются как compatibility fallback

#### Scenario: Catalog request fails during editing
- **WHEN** запрос каталога не удался при наличии YAML или user-form draft
- **THEN** draft остаётся доступен, зависимые selectors не подставляют локальные defaults, а retry восстанавливает выбор из backend

#### Scenario: Late response belongs to a previous session
- **WHEN** после смены actor приходит ответ предыдущего auth/catalog/gate запроса
- **THEN** он не заменяет разрешения текущего actor и не разрешает прежние actions

#### Scenario: Permission value is malformed
- **WHEN** capability отсутствует либо имеет значение строки, числа или объекта вместо boolean true
- **THEN** соответствующее действие не становится доступным

### Requirement: Backend validates role assignments without editor persistence

Система SHALL предоставлять read-only POST `/api/flows/validate` с flow_yaml, доступный по текущей catalog-view policy. Ответ SHALL содержать valid, errors и normalized_assignments по node id для валидного YAML. Некорректный YAML/assignments SHALL давать valid false с серверной ошибкой; malformed HTTP request SHALL сохранять отказ 400. Операция SHALL применять существующую YAML/graph validation, включая role normalization/defaults, duplicate reviewers, overlap assignee/reviewers и legacy approval rejection, без сохранения flow versions, публикации, audit mutation либо запуска agents. Save/publish SHALL повторно выполнять соответствующую validation и сохранять свои дополнительные metadata/reference/access checks.

#### Scenario: Editor validates a lowercase assignment
- **WHEN** клиент проверяет YAML с assignee product_owner и reviewers [dev, qa]
- **THEN** получает valid true и normalized assignments PRODUCT_OWNER / [DEV, QA] без новой сохранённой версии

#### Scenario: Unknown role is rejected by the server
- **WHEN** клиент проверяет YAML с неизвестной backend ролью
- **THEN** получает valid false и node/field/value ошибку, не заменяя неизвестное значение fallback ролью

#### Scenario: Validation does not bypass publication checks
- **WHEN** YAML успешно прошёл read-only validation, но publish request имеет недопустимые metadata, references или текущий доступ
- **THEN** publish отклоняется штатной серверной проверкой без публикации

### Requirement: Role metadata and schema validation stay aligned

Серверные approval assignment options/defaults и resolved approval schemas SHALL опираться на один канонический набор текущих team roles. Изменение серверного набора SHALL NOT требовать правки отдельно поддерживаемых approval enum lists или frontend. Global roles SHALL оставаться недопустимыми approval assignments; human_input SHALL сохранять собственный allowed_roles контракт. Existing snapshots, reviewer ownership, saved role/username attribution и command receipts SHALL NOT переписываться при загрузке актуальных metadata/permissions/profile names.

#### Scenario: Catalog and resolved approval schemas agree
- **WHEN** проверяются допустимые approval роли текущего backend
- **THEN** role catalog, YAML validation и resolved node/flow schemas принимают один и тот же набор и отвергают global roles

#### Scenario: AI clarification assignee uses team roles
- **WHEN** автор сохраняет `clarification.assignee` у AI-ноды
- **THEN** сервер принимает скалярную роль из `team_roles` каталога и нормализует регистр
- **AND** отсутствие `assignee` сохраняется отдельно от явно выбранного `TEAM_MEMBER`

#### Scenario: Existing review history is read after a profile or permission change
- **WHEN** backend формирует текущую проекцию review history или точного command replay
- **THEN** текущие display names и permissions определяются сервером, а сохранённые ids, roles, usernames, decisions, versions и receipts остаются неизменными
