# Spec Delta

## MODIFIED Requirements

### Requirement: Gate UI reflects persisted phases and history

UI SHALL показывать initial-фазу с прямыми Approve/Rework и, только при reviewers, дополнительными действиями «Approve/Rework и отправить на ревью». В review phase SHALL показываться initial verdict, карточка каждого slot с ролью/status/owner/verdict и доступные actor действия; отдельной reviewer claim-кнопки SHALL NOT быть. Reviewer SHALL иметь только comments и Approve/Rework; takeover и другие изменяющие код reviewer операции SHALL быть запрещены. UI SHALL обновлять state во время совместной работы и сохранять read-only экран выбранного закрытого gate.


В initial-фазе при доступной отправке на ревью UI SHALL обозначать подтверждающие действия в панелях решения как «Одобрить и отправить на ревью» / «Одобрить без ревью» и «Предложить доработку и отправить на ревью» / «Отправить на доработку без ревью». Рядом с выбором отправки на ревью SHALL отображаться пояснение: «Ревьюеры проверят ваше решение. При расхождении окончательное решение останется за вами». Без reviewers прямые подтверждения SHALL называться «Одобрить» и «Отправить на доработку». В финальной assignee-фазе после ревью SHALL использоваться те же обычные подписи без «без ревью» и без предложения второго цикла. Английская локализация SHALL передавать тот же смысл. Полные подписи и пояснение SHALL оставаться читаемыми в панелях решения.

Система SHALL предоставлять сворачиваемую панель «Обсуждения» рядом с файлами и кодом. История, reviewer-слоты и длинные тексты SHALL NOT сжимать рабочую область кода до нуля или делать список файлов недоступным. Области подробностей ревью, обсуждений и кода SHALL иметь независимую прокрутку. На широком экране SHALL сохраняться одновременно видимые файлы и код с боковыми обсуждениями; на узком экране обсуждения SHALL открываться отдельно и возвращать пользователя к выбранному файлу при закрытии. Поведение SHALL поддерживаться standalone и compact/fullscreen режимами. Обсуждения SHALL показывать корни и ответы с формой ответа только при действующих comment permissions; закрытая история SHALL читаться без доступного workspace. Выбор обсуждения SHALL открывать связанный файл, подсвечивая диапазон только при точном совпадении сохранённого контекста; иначе SHALL оставаться виден исторический snippet.

Верхняя сводка SHALL показывать initial verdict assignee и роли/status reviewers, иметь ограниченную высоту и открывать полные детали отдельно. Пользователь SHALL сворачивать файлы и обсуждения, менять ширину обсуждений и фильтровать их по выбранному файлу. Черновики ответов SHALL принадлежать конкретным gate/root и переживать смену файла, фильтра и сворачивание панели; ошибочная отправка SHALL NOT удалять текст. На узком экране SHALL отображаться не более одной вспомогательной панели одновременно, включая первоначальное открытие и изменение ширины окна.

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

#### Scenario: Review and long history leave the code usable
- **WHEN** reviewer открывает REVIEW_IN_PROGRESS с двумя или более slots, decision form и длинной историей обсуждений
- **THEN** список файлов, выбранный файл и область кода остаются доступными на экране
- **AND** прокрутка истории не требует сжимать код; сворачивание обсуждений освобождает ширину кода

#### Scenario: Discussion opens a different file
- **WHEN** пользователь выбирает обсуждение из другого файла
- **THEN** открывается соответствующий файл
- **AND** выделение показывается только при совпадении контекста; при несовпадении показывается исторический snippet

#### Scenario: Narrow and compact views remain usable
- **WHEN** пользователь открывает gate на узком экране или в compact/fullscreen режиме и затем открывает и закрывает обсуждения
- **THEN** он может вернуться к выбранному файлу, читать код и создавать допустимый inline-комментарий
- **AND** все controls доступны без наложения и обрезания

### Requirement: First reviewer action claims an immutable slot

Свободный PENDING slot SHALL атомарно закрепляться за первым допустимым пользователем только при сохранении явного финального решения. Комментарии и ответы SHALL NOT закреплять slot; APPROVE/REWORK SHALL сразу делать его APPROVED/REWORK_REQUESTED. Только владелец незавершённого slot SHALL продолжать reviewer decision-действия. Slot SHALL NOT освобождаться, передаваться, отменяться или переназначаться ни одним пользователем; финальный reviewer verdict SHALL быть неизменяемым.

#### Scenario: Decision is the first reviewer action
- **WHEN** DEV первым выбирает APPROVE в PENDING DEV slot
- **THEN** одной операцией сохраняются owner и APPROVED verdict без отдельного claim действия

#### Scenario: Two users claim one role concurrently
- **WHEN** два QA одновременно действуют на одном ранее свободном QA slot с актуальной исходной version
- **THEN** один запрос занимает slot и сохраняет decision, второй получает `409`
- **AND** нет второго owner, второго verdict

#### Scenario: Different roles work concurrently
- **WHEN** DEV и QA обсуждают код до отправки вердиктов
- **THEN** сообщения сохраняются, а оба slots остаются свободными

#### Scenario: Final verdict is changed or slot is reassigned
- **WHEN** владелец пытается изменить финальный verdict либо assignee/operator пытается освободить или передать slot
- **THEN** verdict не изменяется, а операции освобождения/переназначения не предоставляются API или UI

#### Scenario: Reviewer confirms an immutable verdict
- **WHEN** reviewer выбирает Approve либо Rework
- **THEN** UI предлагает подтвердить вердикт и предупреждает, что изменить его нельзя


### Requirement: Version checks and idempotent commands

Start-review SHALL проверять expected_gate_version, review-decision — expected_cycle_version. Discussion commands SHALL NOT требовать slot version. Новый запрос с устаревшей version или недопустимой фазой SHALL получать `409` без mutation. Точный повтор успешного запроса с тем же idempotency key SHALL возвращать сохранённый результат до проверки устаревшей version, сохраняя проверку текущего доступа. Повтор key с другим телом SHALL получать `409`. Переход конкретного gate SHALL применяться не более одного раза.

#### Scenario: Two final decisions share a cycle version
- **WHEN** два разных reviewer одновременно отправляют решения с одной expected_cycle_version и первое уже увеличило version
- **THEN** второе получает `409` без записи решения
- **AND** после чтения актуальной version допустимый явный повтор с новым request id может завершить оставшийся slot

#### Scenario: Final request response is lost
- **WHEN** успешный approve, rework, start-review либо reviewer-decision повторён с исходным телом и key после потери ответа
- **THEN** система возвращает исходный сохранённый результат без второго cycle, verdict или transition

#### Scenario: Client handles conflict
- **WHEN** UI получает `409` из-за захвата slot, version или фазы
- **THEN** он перечитывает state, показывает причину и сохраняет draft
- **AND** он не пересылает решение молча с новой version
