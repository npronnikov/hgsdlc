# team-role-review-access Specification

## Purpose

Определить командные роли и серверные права участников ролевого ревью, чтобы решения, захват слотов и чтение истории выполнялись только уполномоченными пользователями в пределах доступного run.

## Requirements

### Requirement: Single team role assignment

Система SHALL поддерживать командные роли `PRODUCT_OWNER`, `TEAM_MEMBER`, `DEV`, `QA`, `SA`. Командный пользователь SHALL иметь ровно одну командную роль и одну команду; глобальные роли `ADMIN` и `FLOW_CONFIGURATOR` SHALL сохраняться отдельно. Система SHALL сохранять `PRODUCT_OWNER` как самостоятельную роль и SHALL NOT вводить специализации или массив специализаций пользователя.

#### Scenario: Administrator assigns a new team role
- **WHEN** администратор создаёт пользователя или меняет его роль на DEV, QA либо SA с существующей командой
- **THEN** API и формы управления пользователями принимают и отображают эту роль и команду
- **AND** авторизационные сведения пользователя содержат точную назначенную командную роль

#### Scenario: Multiple team roles or missing team
- **WHEN** назначение задаёт несколько командных ролей либо командную роль без команды
- **THEN** система отклоняет назначение и сохраняет прежнее состояние пользователя

#### Scenario: Existing product owner remains a product owner
- **WHEN** новая версия включена для существующего пользователя PRODUCT_OWNER
- **THEN** его роль остаётся PRODUCT_OWNER и не преобразуется в TEAM_MEMBER

### Requirement: New roles share general team member capabilities

DEV, QA и SA SHALL иметь общие командные возможности TEAM_MEMBER в пределах своей команды: просмотр каталога/run, создание проекта, работу с run console, настройки проекта и расписания в рамках существующих правил TEAM_MEMBER. Они SHALL NOT получать операторские возможности редактирования каталога, управления пользователями или benchmark и SHALL NOT запускать product UI как PRODUCT_OWNER. Их effective role SHALL оставаться DEV/QA/SA; набор общих возможностей SHALL NOT предоставлять чужую assignee/reviewer-роль.

#### Scenario: Developer uses technical launch and project settings
- **WHEN** DEV, QA либо SA работает с проектом своей команды
- **THEN** frontend и backend предоставляют те же общие командные действия, которые доступны TEAM_MEMBER для этого проекта
- **AND** запросы к проекту другой команды не становятся доступными

#### Scenario: General capability does not imply operator or product owner role
- **WHEN** DEV, QA либо SA пытается управлять пользователями, редактировать каталог, запускать benchmark либо запускать flow через product UI
- **THEN** действие отвергается по тем же ограничениям, которые действуют для TEAM_MEMBER

### Requirement: Exact assignee role authorization

Прямое решение, отправка на ревью и окончательное решение SHALL быть доступны активному пользователю с доступом к run и точной явно заданной assignee-ролью либо платформенному оператору. При отсутствии assignee в сохранённом flow snapshot эти действия SHALL быть доступны TEAM_MEMBER, DEV, QA и SA. Assignee SHALL обозначать роль, а не назначенного человека; начальное и финальное действия SHALL допускать разных пользователей разрешённых ролей. Явный assignee TEAM_MEMBER SHALL NOT совпадать с DEV, QA или SA. Этот же выбор между дефолтом и явным назначением SHALL применяться к takeover, комментариям, редактированию файлов, assistant mutation и inbox.

#### Scenario: Different product owners make initial and final decisions
- **WHEN** один PRODUCT_OWNER отправил gate с assignee PRODUCT_OWNER на ревью, а другой доступный PRODUCT_OWNER принимает окончательное решение после расхождения
- **THEN** система принимает финальное действие и сохраняет каждого actor отдельно

#### Scenario: Team member cannot replace another assignee role
- **WHEN** TEAM_MEMBER пытается выполнить assignee-действие gate с assignee QA
- **THEN** API возвращает `403` без изменения gate

#### Scenario: Default assignee includes general team roles
- **WHEN** TEAM_MEMBER, DEV, QA либо SA выполняет assignee-действие gate без явно заданного assignee
- **THEN** система разрешает действие при соблюдении ограничений команды, фазы, активности аккаунта и режима запуска

#### Scenario: Explicit team member remains exact
- **WHEN** DEV, QA либо SA пытается выполнить assignee-действие gate с явным assignee TEAM_MEMBER
- **THEN** система отклоняет действие с `403`

#### Scenario: Input inbox uses the complete role list
- **WHEN** human_input не содержит allowed_roles либо содержит несколько явно разрешённых ролей
- **THEN** inbox применяет тот же дефолт TEAM_MEMBER/DEV/QA/SA либо полный явный список, что и submit permissions, а не только scalar assignee_role гейта

### Requirement: Reviewer candidate eligibility

Захват свободного слота SHALL быть доступен только активному участнику команды проекта с точной требуемой reviewer-ролью и доступом к run. Платформенный override SHALL NOT предоставлять reviewer-роль. Чтение run, кода или комментариев SHALL NOT само по себе давать право занять слот или принять reviewer-решение.

#### Scenario: Eligible QA claims QA slot
- **WHEN** активный QA из команды проекта первым принимает решение в свободном QA-слоте
- **THEN** система допускает захват этого слота

#### Scenario: Wrong role attempts reviewer action
- **WHEN** DEV с доступом к run пытается занять QA-слот
- **THEN** API возвращает `403` и слот остаётся свободным

#### Scenario: User from another team attempts access
- **WHEN** пользователь другой команды запрашивает gate, его review state или comments
- **THEN** система не выдаёт данные и не допускает mutation в соответствии с существующей политикой сокрытия недоступного run

#### Scenario: Operator attempts reviewer override
- **WHEN** ADMIN либо FLOW_CONFIGURATOR без соответствующей командной роли пытается занять QA-слот
- **THEN** API возвращает `403` и оператор не становится reviewer

### Requirement: Stable reviewer ownership

После захвата владельцем слота SHALL считаться сохранённый user id. Изменение логина или командной роли SHALL NOT освобождать или передавать слот; повторная проверка точной роли нужна только для нового захвата. Для дальнейших действий владелец SHALL оставаться активным и сохранять доступ к run. Владение слотом SHALL NOT обходить ограничение команды либо disabled account.

#### Scenario: Owner changes role and username
- **WHEN** владелец QA-слота сменил роль на DEV и логин, но сохранил user id, активность и доступ к run
- **THEN** он может завершить свой незавершённый QA-слот
- **AND** исторический snapshot владельца при захвате остаётся неизменным

#### Scenario: Another QA sees an owned slot
- **WHEN** другой QA пытается принимать решение в слоте, уже принадлежащем первому пользователю
- **THEN** API возвращает `403`, а слот и его решения доступны только для чтения при наличии доступа к run; обсуждение открытого gate доступно по отдельным discussion permissions

#### Scenario: Owner loses current access
- **WHEN** владелец стал disabled или переведён в другую команду и утратил доступ к run
- **THEN** reviewer mutation не принимается, а слот не освобождается и не переназначается

### Requirement: Assignee override does not bypass review phase

ADMIN и FLOW_CONFIGURATOR SHALL выполнять assignee-действия только в допустимой для этих действий фазе. Во время REVIEW_IN_PROGRESS assignee и операторы SHALL иметь право комментария, но SHALL NOT закрывать gate прямым Approve/Rework, занимать чужую reviewer-роль, освобождать или переназначать слот.

#### Scenario: Operator resolves a disputed review
- **WHEN** gate находится в AWAITING_FINAL_ASSIGNEE_DECISION и оператор выбирает окончательный Approve либо Rework
- **THEN** система принимает assignee-действие и сохраняет оператора как actor

#### Scenario: Operator attempts to close unfinished review
- **WHEN** gate находится в REVIEW_IN_PROGRESS и оператор отправляет прямой Approve либо Rework
- **THEN** API возвращает `409`, а gate продолжает ждать reviewer-слоты

### Requirement: Product owner gate visibility

Для PRODUCT_OWNER сервер SHALL разрешать открытие Gate по роли assignee, текущему слоту ревью, списку allowed_roles для human_input или адресату AI-уточнения. В ходе ревью assignee сохраняет доступ к своему Gate. Для чужого Gate сервер SHALL возвращать только сводку с can_open=false и waiting_roles без payload и ссылки на чат. Прямые запросы деталей, обсуждений, изменений, diff и чата SHALL получать 403.

#### Scenario: Product owner waits for developer approval
- **WHEN** Run своей команды ожидает решения DEV
- **THEN** владелец продукта видит «Требуется согласование разработчика» без кнопки открытия Gate
- **AND** при переходе к следующей фазе консоль обновляет доступные действия и ожидаемые роли

### Requirement: Read access and server-derived permissions

Пользователь с правом просмотра run и доступом к Gate SHALL читать review state, историю решений и комментарии, включая закрытый gate и завершённый run. Backend SHALL выдавать permissions текущего пользователя по тем же правилам, что проверяются при mutation; изменение клиентских flags SHALL NOT расширять права. Все новые approval-действия SHALL проверять доступ к соответствующему run.

Активный пользователь с правом просмотра run и доступом к Gate SHALL читать список изменений и diff поддерживаемого human approval независимо от assignee-роли. Это право SHALL одинаково действовать для существующих записей ноды через `type: human_approval` и через `node_kind: human_approval`, в том числе в snapshots уже запущенных run с поддерживаемым approval-контрактом. Чтение SHALL NOT требовать добавления TEAM_MEMBER пользователю либо изменения YAML/snapshot. Доступ к коду SHALL NOT обходить ограничения команды, активности аккаунта или поддерживаемого approval-контракта и SHALL NOT расширять права mutation. Самостоятельный human_input SHALL сохранять существующую проверку `allowed_roles`.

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

### Requirement: Fullscreen Human Approval follows contextual access

Run Console в простом режиме и Gates Inbox SHALL предоставлять переход в полноэкранный Human Approval при подтверждённом праве чтения соответствующего гейта. Доступ к файлам, визуальным комментариям, ответам и решениям SHALL определяться существующими контекстными правами. Переход обратно после решения SHALL вести на доступную участнику поверхность.

#### Scenario: Product owner opens design documents from Simple Mode
- **WHEN** PO открывает доступный Human Approval с проектными изменениями
- **THEN** он может пользоваться общим деревом файлов и разрешёнными действиями
- **AND** после решения может вернуться в Run Console к тому же запуску
