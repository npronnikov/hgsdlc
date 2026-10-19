# Spec Delta

## MODIFIED Requirements

### Requirement: Gate UI reflects persisted phases and history

UI SHALL показывать initial-фазу с прямыми Approve/Rework и, только при reviewers, дополнительными действиями «Approve/Rework и отправить на ревью». В review phase SHALL показываться initial verdict, карточка каждого slot с ролью/status/owner/verdict и доступные actor действия; отдельной reviewer claim-кнопки SHALL NOT быть. Reviewer SHALL иметь только comments и Approve/Rework; takeover и другие изменяющие код reviewer операции SHALL быть запрещены. UI SHALL обновлять state во время совместной работы и сохранять read-only экран выбранного закрытого gate.


В initial-фазе при доступной отправке на ревью UI SHALL обозначать подтверждающие действия в панелях решения как «Одобрить и отправить на ревью» / «Одобрить без ревью» и «Предложить доработку и отправить на ревью» / «Отправить на доработку без ревью». Рядом с выбором отправки на ревью SHALL отображаться пояснение: «Ревьюеры проверят ваше решение. При расхождении окончательное решение останется за вами». Без reviewers прямые подтверждения SHALL называться «Одобрить» и «Отправить на доработку». В финальной assignee-фазе после ревью SHALL использоваться те же обычные подписи без «без ревью» и без предложения второго цикла. Английская локализация SHALL передавать тот же смысл. Полные подписи и пояснение SHALL оставаться читаемыми в панелях решения.

#### Scenario: Initial gate has no reviewers
- **WHEN** assignee открывает gate без reviewers
- **THEN** approval/rework панели не предлагают отправку на ревью

#### Scenario: Review is active
- **WHEN** reviewer либо assignee открывает REVIEW_IN_PROGRESS
- **THEN** UI отображает persisted initial decision и slots, а assignee не получает прямого закрытия gate

#### Scenario: Standalone gate closes while page is open
- **WHEN** другой участник завершает выбранный gate
- **THEN** UI обновляет его state и оставляет доступ к решениям/comments read-only, не подменяя историю новым current_gate

#### Scenario: Reviewer calls hidden code mutation directly
- **WHEN** reviewer пытается выполнить takeover или изменить код через прямой API вызов в review phase
- **THEN** backend запрещает действие независимо от скрытия кнопки в UI

#### Scenario: Initial approval offers two explicit outcomes
- **WHEN** assignee открывает панель одобрения initial gate с доступной отправкой на ревью
- **THEN** доступны «Одобрить и отправить на ревью» и «Одобрить без ревью» с пояснением о reviewer-проверке и окончательном решении при расхождении
- **AND** первое действие отправляет initial APPROVE на ревью, а второе применяет прямой Approve без cycle

#### Scenario: Initial rework offers two explicit outcomes
- **WHEN** assignee открывает панель доработки initial gate с доступной отправкой на ревью
- **THEN** доступны «Предложить доработку и отправить на ревью» и «Отправить на доработку без ревью» с тем же пояснением
- **AND** первое действие отправляет initial REWORK на ревью, а второе применяет прямой Rework

#### Scenario: Direct confirmation without reviewers
- **WHEN** assignee открывает панель решения gate без reviewers
- **THEN** подтверждение называется «Одобрить» либо «Отправить на доработку»
- **AND** пояснение и действия отправки на ревью не отображаются

#### Scenario: Final decision after review has accurate wording
- **WHEN** assignee открывает панель решения в AWAITING_FINAL_ASSIGNEE_DECISION
- **THEN** подтверждение называется «Одобрить» либо «Отправить на доработку» без суффикса «без ревью»
- **AND** отправка на ревью и пояснение первоначального выбора отсутствуют

#### Scenario: Localized labels remain readable
- **WHEN** пользователь открывает initial панели решения с доступным ревью на русском либо английском языке, включая узкий экран
- **THEN** полные подписи кнопок и пояснение читаемы без обрезания и наложения
- **AND** английские подписи различают немедленное решение и отправку предварительного решения на ревью
