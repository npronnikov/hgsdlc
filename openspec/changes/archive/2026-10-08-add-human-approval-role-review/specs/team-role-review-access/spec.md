# Team Role Review Access

## Purpose

Определить командные роли и серверные права участников ролевого ревью, чтобы решения, захват слотов и чтение истории выполнялись только уполномоченными пользователями в пределах доступного run.

## ADDED Requirements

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

Прямое решение, отправка на ревью и окончательное решение SHALL быть доступны активному пользователю с доступом к run и точной эффективной assignee-ролью либо платформенному оператору. Assignee SHALL обозначать роль, а не назначенного человека; начальное и финальное действия SHALL допускать разных пользователей этой роли. Права общих командных операций SHALL NOT делать DEV, QA или SA совпадающими с assignee TEAM_MEMBER.

#### Scenario: Different product owners make initial and final decisions
- **WHEN** один PRODUCT_OWNER отправил gate с assignee PRODUCT_OWNER на ревью, а другой доступный PRODUCT_OWNER принимает окончательное решение после расхождения
- **THEN** система принимает финальное действие и сохраняет каждого actor отдельно

#### Scenario: Team member cannot replace another assignee role
- **WHEN** TEAM_MEMBER пытается выполнить assignee-действие gate с assignee QA
- **THEN** API возвращает `403` без изменения gate

#### Scenario: Fallback role is still exact
- **WHEN** DEV пытается выполнить assignee-действие gate без явно заданного assignee
- **THEN** система применяет assignee TEAM_MEMBER и отклоняет действие DEV с `403`

### Requirement: Reviewer candidate eligibility

Захват свободного слота SHALL быть доступен только активному участнику команды проекта с точной требуемой reviewer-ролью и доступом к run. Платформенный override SHALL NOT предоставлять reviewer-роль. Чтение run, кода или комментариев SHALL NOT само по себе давать право занять слот или принять reviewer-решение.

#### Scenario: Eligible QA claims QA slot
- **WHEN** активный QA из команды проекта первым комментирует или принимает решение в свободном QA-слоте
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
- **WHEN** другой QA пытается комментировать или принимать решение в слоте, уже принадлежащем первому пользователю
- **THEN** API возвращает `403`, а слот и его решения доступны только для чтения при наличии доступа к run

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

### Requirement: Read access and server-derived permissions

Любой пользователь с правом просмотра run SHALL читать review state, историю решений и комментарии, включая закрытый gate и завершённый run. Backend SHALL выдавать permissions текущего пользователя по тем же правилам, что проверяются при mutation; изменение клиентских flags SHALL NOT расширять права. Все новые approval-действия SHALL проверять доступ к соответствующему run.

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
