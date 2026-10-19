# Spec Delta

## MODIFIED Requirements

### Requirement: Read access and server-derived permissions

Любой пользователь с правом просмотра run SHALL читать review state, историю решений и комментарии, включая закрытый gate и завершённый run. Backend SHALL выдавать permissions текущего пользователя по тем же правилам, что проверяются при mutation; изменение клиентских flags SHALL NOT расширять права. Все новые approval-действия SHALL проверять доступ к соответствующему run.

Активный пользователь с правом просмотра run SHALL читать список изменений и diff поддерживаемого human approval независимо от assignee-роли. Это право SHALL одинаково действовать для существующих записей ноды через `type: human_approval` и через `node_kind: human_approval`, в том числе в snapshots уже запущенных run с поддерживаемым approval-контрактом. Чтение SHALL NOT требовать добавления TEAM_MEMBER пользователю либо изменения YAML/snapshot. Доступ к коду SHALL NOT обходить ограничения команды, активности аккаунта или поддерживаемого approval-контракта и SHALL NOT расширять права mutation. Самостоятельный human_input SHALL сохранять существующую проверку `allowed_roles`.

#### Scenario: Read-only participant opens completed review
- **WHEN** доступный участник без assignee/reviewer прав открывает закрытый gate
- **THEN** система показывает решения, slots и comments read-only
- **AND** чтение не требует совпадения с assignee-ролью

#### Scenario: Forged client permission
- **WHEN** клиент отправляет reviewer-действие после локального изменения can_review_decide
- **THEN** backend проверяет настоящую роль, владельца, фазу и текущий доступ и отклоняет недопустимое действие

#### Scenario: Reviewer reads a product owner gate diff
- **WHEN** QA с доступом к run открывает код gate с assignee PRODUCT_OWNER
- **THEN** разрешено чтение diff независимо от assignee-роли
- **AND** разрешение чтения не предоставляет право редактирования кода или takeover

#### Scenario: Developer opens approval represented by type
- **WHEN** активный DEV с доступом к run открывает human approval с `assignee: DEV`, snapshot задаёт `type: human_approval` без `node_kind`, а run и gate имеют поддерживаемый approval-контракт
- **THEN** запросы списка изменений и diff разрешены и возвращают соответствующие данные
- **AND** система не возвращает `Actor role is not allowed for this gate` из-за отсутствия `allowed_roles`

#### Scenario: Explicit node kind preserves the same read behavior
- **WHEN** активный участник с доступом к run открывает поддерживаемый human approval, заданный через `node_kind: human_approval`
- **THEN** список изменений и diff доступны по той же политике чтения, что для `type: human_approval`

#### Scenario: Another team role reads a developer approval
- **WHEN** активный QA с доступом к run читает список изменений и diff поддерживаемого human approval с `assignee: DEV` и `type: human_approval`
- **THEN** чтение разрешено
- **AND** точная роль DEV по-прежнему требуется для assignee-действий без платформенного override

#### Scenario: Inaccessible or disabled actor requests approval code
- **WHEN** пользователь без доступа к run либо с неактивным аккаунтом запрашивает список изменений или diff approval с `type: human_approval`
- **THEN** данные не выдаются согласно действующей политике авторизации и сокрытия недоступного run

#### Scenario: Existing supported run needs no snapshot rewrite
- **WHEN** уже запущенный run с поддерживаемым approval-контрактом содержит human approval через `type: human_approval` без `node_kind` и backend обновлён с исправлением
- **THEN** допустимый участник читает список изменений и diff без нового запуска или изменения snapshot

#### Scenario: Human input keeps allowed role restriction
- **WHEN** DEV запрашивает список изменений или diff human_input с `allowed_roles: [PRODUCT_OWNER]` без платформенного override
- **THEN** чтение отклоняется по прежней проверке роли
- **AND** активный PRODUCT_OWNER с доступом к соответствующему run сохраняет доступ к этим данным
