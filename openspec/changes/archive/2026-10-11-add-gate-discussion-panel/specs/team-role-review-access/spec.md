# Spec Delta

## MODIFIED Requirements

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
