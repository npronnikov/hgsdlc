# Spec Delta

## ADDED Requirements

### Requirement: Selected human input permissions are backend derived

Система SHALL предоставлять GET `/api/runtime/gates/{gateId}/permissions` для выбранного human_input с gate/run identity, phase, gate version и boolean can_view_code/can_submit/can_rework текущего actor. Эти flags SHALL использовать те же серверные access/allowed_roles/phase правила, что соответствующие операции. AWAITING_INPUT и FAILED_VALIDATION SHALL сохраняться как живые input фазы; closed, cancelled и не-current input SHALL NOT иметь write permissions. Чтение permission metadata SHALL NOT требовать workspace, изменять gate или ослаблять существующую политику сокрытия недоступного run. Human_approval SHALL продолжать использовать существующий `/review.permissions` без второй конкурирующей проекции.

#### Scenario: Failed validation still permits a new input submission
- **WHEN** допустимый actor запрашивает permissions текущего human_input в FAILED_VALIDATION
- **THEN** can_submit остаётся true при выполнении штатных input preconditions, как в AWAITING_INPUT

#### Scenario: Input role mismatch denies code and mutations
- **WHEN** DEV с доступом к run запрашивает permissions human_input с allowed_roles [PRODUCT_OWNER] без operator override
- **THEN** can_view_code, can_submit и can_rework равны false
- **AND** изменение клиентских flags не позволяет выполнить запрещённую операцию на backend

#### Scenario: Closed selected input has read-only permissions
- **WHEN** доступный actor запрашивает permissions закрытого или не-current input, в том числе без workspace
- **THEN** возвращается identity выбранного gate с write flags false и действующим серверным правилом чтения кода

#### Scenario: Foreign or disabled actor requests input permissions
- **WHEN** actor не имеет текущего run access либо account неактивен
- **THEN** endpoint не раскрывает gate metadata по действующей backend access policy

### Requirement: Gate and pipeline views consume contextual permissions

Frontend gate/pipeline представления SHALL определять доступные действия по серверным permissions выбранного gate. Они SHALL NOT сравнивать user roles с assignee_role/allowed_roles либо вычислять operator override. Auth capabilities SHALL NOT подменять gate-specific permissions. Ошибка загрузки, отсутствие flags или смена выбранного gate/actor SHALL блокировать зависимые действия, сохраняя draft и доступную историю. Поздний ответ, включая сценарий A → B → A, SHALL NOT переносить права из предыдущего контекста.

#### Scenario: Approval observer can read without becoming an assignee
- **WHEN** QA читает поддерживаемый approval с assignee DEV и сервер разрешает чтение, но запрещает assignee actions
- **THEN** UI показывает доступное чтение/историю и не предоставляет Approve/Rework/takeover по локальным предположениям о роли

#### Scenario: Input permissions are refreshed after an actor change
- **WHEN** actor либо selected gate меняется во время запроса permissions
- **THEN** прежний ответ не включает submit/rework нового контекста и UI использует только соответствующую текущую серверную проекцию

#### Scenario: Operator action remains phase constrained
- **WHEN** actor имеет общие operator capabilities, а backend запрещает assignee action в REVIEW_IN_PROGRESS
- **THEN** gate/pipeline UI не предоставляет это действие, а backend сохраняет существующий отказ при прямом запросе
