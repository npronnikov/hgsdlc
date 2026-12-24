# human-approval-role-review Specification

## Purpose

Определить human approval с решением assignee-роли и одним добровольным параллельным циклом ролевого ревью, включая однозначные переходы, неизменяемые слоты, API, историю и runtime-интеграцию.

## Requirements

### Requirement: Role-based approval YAML contract

Нода human_approval SHALL принимать необязательный scalar assignee и необязательный reviewers — массив командных ролей PRODUCT_OWNER, TEAM_MEMBER, DEV, QA, SA. При отсутствии assignee разрешёнными assignee-ролями SHALL быть TEAM_MEMBER, DEV, QA и SA; scalar snapshot label SHALL оставаться TEAM_MEMBER. Явный assignee SHALL разрешать только указанную роль. Значения SHALL нормализоваться без учёта регистра. Указанный assignee SHALL быть непустой строкой допустимой роли; указанный reviewers SHALL быть непустым массивом непустых допустимых ролей без дублей после нормализации и без явно заданной assignee-роли либо TEAM_MEMBER при отсутствующем assignee. Глобальные роли SHALL NOT приниматься в этих полях.

#### Scenario: No assignment fields
- **WHEN** валидируется human_approval без assignee и reviewers
- **THEN** нода принимается с разрешёнными assignee-ролями TEAM_MEMBER, DEV, QA, SA и без review cycle configuration; поле assignee остаётся отсутствующим

#### Scenario: Lowercase roles
- **WHEN** assignee равен product_owner, а reviewers равен [dev, qa]
- **THEN** нормализованные роли равны PRODUCT_OWNER и [DEV, QA]

#### Scenario: Invalid assignee
- **WHEN** assignee указан как null, пустая строка, массив, ADMIN либо неизвестная роль
- **THEN** flow отклоняется с ошибкой, содержащей node id, имя assignee и недопустимое значение

#### Scenario: Invalid reviewers
- **WHEN** reviewers указан как null, scalar, пустой массив, массив с null/пустым/неизвестным элементом либо [qa, QA]
- **THEN** flow отклоняется с node id, именем reviewers и недопустимым значением

#### Scenario: Reviewers include effective assignee
- **WHEN** reviewers содержит явно заданную assignee-роль либо TEAM_MEMBER при отсутствующем assignee
- **THEN** flow отклоняется до публикации или запуска

### Requirement: Legacy approval contracts are explicitly unsupported

Система SHALL отвергать присутствие allowed_roles у human_approval, включая null и пустой массив, явной ошибкой с node id/field/value. Старые approval flow, gate payload и run snapshots SHALL NOT автоматически преобразовываться или читаться через compatibility fallback. Старые run SHALL NOT продолжаться как новые approval run только потому, что в новом YAML допустимо отсутствие assignee. Самостоятельный human_input контракт и его allowed_roles SHALL сохраняться.

#### Scenario: Legacy allowed_roles is present
- **WHEN** human_approval YAML содержит allowed_roles в любом значении
- **THEN** валидация возвращает явную ошибку поля, а не игнорирует его и не выводит assignee из первого элемента

#### Scenario: Old run reaches an approval node after update
- **WHEN** старый run без нового approval-контракта доходит до human_approval после обновления
- **THEN** система не создаёт для него новый review-сценарий и сообщает, что старый approval-контракт не поддерживается

#### Scenario: Human input still uses its own assignment field
- **WHEN** валидный human_input использует allowed_roles
- **THEN** новое ограничение human_approval не отвергает это поле и не меняет submit/input/rework поведение human_input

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
- **THEN** selector показывает полный список default assignee roles, но round-trip без пользовательского изменения не добавляет assignee в YAML
- **AND** явный выбор TEAM_MEMBER остаётся отличимым от отсутствия assignee; очистка выбора восстанавливает дефолт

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

### Requirement: Initial assignee decisions and optional review

Новый approval gate SHALL открываться в AWAITING_ASSIGNEE_DECISION с сохранённой эффективной assignee-ролью. Даже при настроенных reviewers assignee/operator SHALL выбирать прямой Approve либо Rework, выполняющий соответствующий on_approve/on_rework без создания cycle. При наличии reviewers SHALL также доступны команды отправки initial APPROVE или REWORK на ревью. При отсутствии reviewers start-review SHALL отклоняться.

#### Scenario: Direct approve with configured reviewers
- **WHEN** assignee выбирает прямой Approve при reviewers [DEV, QA]
- **THEN** gate становится APPROVED и выполняется on_approve без cycle/slots

#### Scenario: Direct rework without review
- **WHEN** assignee выбирает прямой Rework с допустимыми параметрами
- **THEN** gate становится REWORK_REQUESTED и выполняется on_rework с instruction по контракту gate-review-comments без cycle/slots

#### Scenario: Review requested without reviewers
- **WHEN** start-review отправлен для gate без reviewers
- **THEN** API отклоняет команду с `409` без создания cycle

### Requirement: Single review cycle uses launch snapshot

Start-review SHALL атомарно сохранять initial verdict, initial actor id/username/time/comment и необходимые параметры initial REWORK, создавать ровно один PENDING slot на каждую reviewer-роль snapshot запуска и переводить gate в REVIEW_IN_PROGRESS. Один gate id SHALL иметь не более одного cycle. Изменение опубликованного flow после запуска SHALL NOT менять assignee или созданные slots текущего run.

#### Scenario: Initial approve starts parallel role review
- **WHEN** assignee отправляет initial APPROVE с reviewers DEV и QA
- **THEN** создаются один cycle и два одновременно доступных PENDING slots, а gate становится REVIEW_IN_PROGRESS
- **AND** on_approve не выполняется при создании cycle

#### Scenario: Initial rework saves policy without applying it
- **WHEN** assignee отправляет initial REWORK с instruction, необязательным review_comments_included, keep_changes и session_policy
- **THEN** эти параметры сохраняются после их штатной валидации, а on_rework и откат файлов ещё не выполняются

#### Scenario: Invalid initial rework parameters
- **WHEN** start-review с initial REWORK содержит недопустимые keep/discard/session параметры
- **THEN** API отклоняет запрос без частичного cycle, slots или смены gate phase

#### Scenario: Live flow is republished
- **WHEN** после запуска опубликованный flow меняет reviewers с [DEV, QA] на [SA]
- **THEN** cycle текущего run по-прежнему использует DEV и QA из launch snapshot

#### Scenario: A second review cycle is attempted
- **WHEN** новый start-review отправлен после первого cycle либо после возврата к assignee
- **THEN** API возвращает `409`, не создавая второй cycle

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

### Requirement: Aggregation waits for all reviewers and compares initial verdict

После каждого финального reviewer-решения система SHALL проверять полноту cycle. Пока хотя бы один slot незавершён, gate SHALL оставаться REVIEW_IN_PROGRESS, даже если уже есть расхождение. После завершения всех slots система SHALL автоматически применить on_approve/on_rework только если каждый reviewer verdict совпадает с initial verdict. Любое расхождение SHALL переводить gate в AWAITING_FINAL_ASSIGNEE_DECISION без применения перехода.

#### Scenario: All reviewers match initial approve
- **WHEN** initial APPROVE и все slots завершаются APPROVE
- **THEN** cycle завершается COMPLETED_UNANIMOUS, gate автоматически становится APPROVED и применяется on_approve

#### Scenario: All reviewers match initial rework
- **WHEN** initial REWORK и все slots завершаются REWORK
- **THEN** cycle завершается COMPLETED_UNANIMOUS, gate автоматически становится REWORK_REQUESTED и применяется on_rework с сохранёнными initial параметрами и режимом сборки instruction по gate-review-comments; при review_comments_included=true применяется исходный текст без дополнений

#### Scenario: Reviewers unanimously disagree with initial approve
- **WHEN** initial APPROVE и все reviewer verdicts равны REWORK
- **THEN** cycle становится RETURNED_TO_ASSIGNEE, gate становится AWAITING_FINAL_ASSIGNEE_DECISION и автоматически не закрывается

#### Scenario: Reviewers unanimously disagree with initial rework
- **WHEN** initial REWORK и все reviewer verdicts равны APPROVE
- **THEN** gate возвращается assignee без автоматического on_approve

#### Scenario: Reviewer verdicts are mixed
- **WHEN** все slots завершены и среди verdicts есть APPROVE и REWORK
- **THEN** gate возвращается assignee независимо от initial verdict

#### Scenario: One disagreeing slot finishes early
- **WHEN** один reviewer уже дал verdict, отличный от initial, но другой slot ещё PENDING или IN_PROGRESS
- **THEN** gate остаётся REVIEW_IN_PROGRESS до завершения второго slot

### Requirement: Final assignee decision cannot restart review

В AWAITING_FINAL_ASSIGNEE_DECISION assignee/operator SHALL выбирать только окончательный Approve или Rework и SHALL видеть initial/reviewer verdict matrix. Конкретный gate SHALL закрываться одним финальным переходом. Новое посещение ноды после on_rework SHALL создавать новый gate instance, сохраняя историю предыдущего; это SHALL NOT считаться вторым cycle прежнего gate.

#### Scenario: Assignee resolves disagreement
- **WHEN** gate вернулся assignee и допустимый actor выбирает окончательный Approve
- **THEN** выполняется on_approve, gate закрывается и reviewer history сохраняется

#### Scenario: Rework reaches approval node again
- **WHEN** on_rework завершил текущий gate и flow вновь дошёл до той же approval ноды
- **THEN** создаётся новый gate id с собственным возможным cycle, а решения и комментарии старого gate остаются отдельно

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

#### Scenario: Pipeline approval retries an uncertain request
- **WHEN** pipeline-клиент не получил определённого результата approve, а polling обновил version того же gate
- **THEN** явный повтор использует исходные Idempotency-Key и тело, включая expected_gate_version
- **AND** поле комментария остаётся read-only до разрешения неопределённой отправки; смена gate/actor сбрасывает сохранённый запрос

### Requirement: Assignee takeover preserves phase outside active review

Существующий takeover SHALL оставаться доступным уполномоченному assignee/operator в AWAITING_ASSIGNEE_DECISION и AWAITING_FINAL_ASSIGNEE_DECISION при выполнении штатных takeover preconditions. В REVIEW_IN_PROGRESS takeover SHALL быть запрещён всем. Возврат из takeover без продолжения run SHALL восстанавливать исходную approval-фазу; takeover из финальной фазы SHALL NOT открывать возможность второго review cycle. Продолжение с одобрением SHALL сохранять штатный конечный on_approve путь и историю review/comments.

#### Scenario: Takeover returns to initial decision
- **WHEN** assignee начал takeover из AWAITING_ASSIGNEE_DECISION и завершил его возвратом к gate
- **THEN** gate снова находится в AWAITING_ASSIGNEE_DECISION и сохраняет доступный начальный сценарий

#### Scenario: Takeover returns to final decision
- **WHEN** assignee начал takeover после расхождения и завершил его возвратом к gate
- **THEN** gate возвращается в AWAITING_FINAL_ASSIGNEE_DECISION, а второй start-review остаётся запрещённым

#### Scenario: Takeover is attempted during role review
- **WHEN** assignee, operator либо reviewer отправляет takeover start в REVIEW_IN_PROGRESS
- **THEN** API возвращает `409` для actor, имеющего assignee-права, либо отказ в доступе для actor без таких прав
- **AND** slots и gate phase не изменяются

#### Scenario: Takeover resumes with approval
- **WHEN** допустимый assignee/operator завершает takeover штатным действием продолжения с одобрением
- **THEN** выполняется единственный on_approve переход, сохраняя cycle verdicts и inline-комментарии в истории

### Requirement: Recoverable automatic outcome and cancellation

Сохранённое полное единогласие SHALL оставаться воспроизводимым после сбоя до окончательного перехода. После восстановления система SHALL применить недоприменённый исход через ту же финальную оркестрацию, не требуя новых reviewer verdicts и не повторяя уже сохранённый transition. Cancelled gate/run SHALL NOT финализироваться или принимать review mutations. Для Run с историческим маркером файловой очистки `cleared_at` история SHALL оставаться доступной до полного purge. Ручной и автоматический purge SHALL удалять её согласованно со всеми данными Run.

#### Scenario: Failure follows last persisted verdict
- **WHEN** все matching verdicts сохранены, но сбой произошёл до применения итогового перехода
- **THEN** восстановление продолжает сохранённый outcome без нового review cycle или нового голоса

#### Scenario: Recovery sees a closed gate
- **WHEN** recovery повторно обнаруживает уже применённый outcome закрытого gate
- **THEN** on_approve/on_rework не применяется повторно

#### Scenario: Benchmark tick resumes a reserved approval
- **WHEN** benchmark auto-approve сохранил операцию, но окончательный переход завершился конфликтом, а следующий tick видит новую version gate
- **THEN** tick возобновляет исходную сохранённую команду с прежним ключом вместо изменения её тела

#### Scenario: Recovery continues a benchmark run
- **WHEN** recovery применяет сохранённую benchmark approval-операцию
- **THEN** после освобождения workflow lock запускается следующий шаг run
- **AND** обычный auto-approve продолжает запуск через benchmark dispatcher, а replay завершённой операции в recovery не запускает шаг повторно

#### Scenario: Recovery wins before a stale benchmark tick
- **WHEN** benchmark tick уже прочитал открытый gate, а recovery завершает его до вызова auto-approve этим tick
- **THEN** под workflow lock auto-approve обнаруживает закрытый gate и возвращает conflict
- **AND** устаревший tick не запускает следующий шаг повторно и не помечает benchmark cell ошибочной
- **AND** точный replay пользовательского решения с явным Idempotency-Key сохраняет прежний контракт

#### Scenario: Cancel races with reviewer completion
- **WHEN** отмена run зафиксирована до попытки финализировать reviewer outcome
- **THEN** финализация не продолжает run, а gate остаётся CANCELLED с читаемой историей

### Requirement: Review API exposes state and actor permissions

Система SHALL предоставлять GET `/api/runtime/gates/{gateId}/review`, POST `/start-review` и POST `/review-decision` под тем же gate URL prefix, сохраняя POST `/approve` и `/request-rework` для assignee. JSON SHALL использовать snake_case. Review state SHALL содержать выбранный gate/run id, phase, versions, initial verdict/payload/actor, slots/owners/verdicts, финальное решение, permissions текущего actor и summary комментариев, включая закрытый gate. Review state SHALL также содержать role_candidates с user_id, role, username и display_name допустимых участников команды проекта для настроенных approval-ролей; чтение SHALL NOT назначать пользователей или занимать slots.

Start-review SHALL принимать initial_verdict, expected_gate_version, comment, nullable rework и client_request_id; review-decision SHALL принимать reviewer_role, verdict, expected_cycle_version, comment и client_request_id. Reviewer decision SHALL NOT требовать keep/discard/session policy; это параметры assignee REWORK. Некорректный body SHALL возвращать `400`, недопустимый actor — `403`, несуществующий gate/cycle — `404`, version/phase/claim conflict — `409`.

Новые review mutations SHALL использовать UUID client_request_id; при наличии Idempotency-Key он SHALL совпадать с этим UUID. Прямые approve/request-rework SHALL использовать Idempotency-Key, сохраняя существующее тело команд.

#### Scenario: Reviewer submits rework without assignee policy
- **WHEN** владелец открытого reviewer slot отправляет REWORK с comment и versions без keep/discard/session параметров
- **THEN** verdict сохраняется, а штатные assignee rework параметры не запрашиваются у reviewer

#### Scenario: Review state is read for a closed gate
- **WHEN** доступный пользователь запрашивает review закрытого gate, который больше не является current_gate
- **THEN** API возвращает state этого gate и read-only permissions

#### Scenario: Start-review body contains invalid verdict
- **WHEN** initial_verdict или reviewer verdict отличается от APPROVE/REWORK
- **THEN** API возвращает `400` без изменения state

#### Scenario: Command starts review but not run continuation
- **WHEN** start-review либо промежуточное reviewer-решение успешно сохранено
- **THEN** run остаётся на approval ноде; его выполнение продолжается только после окончательного перехода

#### Scenario: Request id and header disagree
- **WHEN** новая review mutation содержит разные UUID в client_request_id и Idempotency-Key
- **THEN** API возвращает `400` без mutation или дополнительного replay namespace

### Requirement: Gate modes and operational views include review phases

Current-gate queries, inbox, cancellation и recovery SHALL учитывать все три новые открытые approval-фазы. Reviewer action inbox SHALL показывать свободный slot точной роли и собственный незавершённый slot по user id в доступных run. require_po_gates_only SHALL ждать human_approval только с effective assignee PRODUCT_OWNER; наличие PO лишь в reviewers SHALL NOT делать gate PO-assigned. skip_all_gates SHALL пропускать approval без cycle/slots, выполняя штатный on_approve. Scheduled run SHALL использовать роль без персонального назначения; существующий benchmark auto/manual режим SHALL сохранять свои ограничения.

#### Scenario: QA discovers its reviewer task
- **WHEN** PO gate находится в REVIEW_IN_PROGRESS с доступным PENDING QA slot
- **THEN** QA соответствующей команды видит его в reviewer inbox

#### Scenario: Another QA no longer has an action item
- **WHEN** QA slot закреплён за первым пользователем
- **THEN** другой QA не получает этот slot как доступное действие, но может читать историю при доступе к run

#### Scenario: Product owner gate mode waits for assignee role
- **WHEN** require_po_gates_only встречает human_approval с assignee PRODUCT_OWNER
- **THEN** gate открывается по новому контракту независимо от reviewers

#### Scenario: Product owner is only a reviewer
- **WHEN** require_po_gates_only встречает human_approval с assignee DEV и reviewers [PRODUCT_OWNER]
- **THEN** gate пропускается согласно mode, без создания review cycle

#### Scenario: Skip all gates mode
- **WHEN** skip_all_gates встречает human_approval с reviewers
- **THEN** применяется auto on_approve без назначений, slot claims или голосов

#### Scenario: Scheduled and benchmark launches
- **WHEN** scheduled run открывает approval либо benchmark обрабатывает gate в существующем auto/manual режиме
- **THEN** scheduled gate не требует назначения конкретного assignee, а benchmark продолжает работать в рамках своего режима и новой фазовой модели

### Requirement: Gate UI reflects persisted phases and history

Approval UI SHALL начинаться со сводки файлов/изменений и действий без отдельного блока заголовка страницы. Значок участников SHALL непосредственно предшествовать зелёному dropdown Actions. Все доступные assignee/reviewer действия SHALL находиться в этом dropdown и учитывать серверные permissions. Popover участников SHALL показывать аватар, profile display name с username fallback, роль и статус. Отдельные заголовок «Ревью по ролям», кнопка «Подробности ревью» и панель подробностей SHALL отсутствовать.

В initial-фазе SHALL быть доступны прямые Approve/Rework и, только при reviewers, отправка initial APPROVE/REWORK на ревью. Панели подтверждения SHALL различать «Одобрить и отправить на ревью» / «Одобрить без ревью» и «Предложить доработку и отправить на ревью» / «Отправить на доработку без ревью», поясняя, что при расхождении окончательное решение остаётся за assignee. Без reviewers и в финальной assignee-фазе SHALL использоваться обычные «Одобрить» / «Отправить на доработку», без предложения второго цикла. Английская локализация SHALL передавать тот же смысл; полные подписи SHALL оставаться читаемыми на узком экране. Footer действий SHALL оставаться в одной строке и доступным при прокрутке drawer.

До старта review popover SHALL показывать assignee и reviewer-роли из сохранённого payload с текущим/ожидающим статусом. После старта SHALL показываться сохранённый initial verdict и slots без дублирования предварительного маршрута. Реальные cycle/slot actors SHALL иметь приоритет над кандидатами. До захвата роли SHALL отображаться все соответствующие `role_candidates` — включённые team users команды проекта с настроенными approval-ролями, с текущими profile names и username fallback. Кандидаты SHALL NOT считаться назначенными владельцами slot; чтение SHALL NOT создавать cycle, slots или команды. При отсутствии владельца и кандидатов SHALL отображаться роль, ожидающий статус и отсутствие назначения без выдуманного имени. Закрытое прямое HUMAN-решение SHALL показывать фактического actor, даже если он отключён или больше не в команде, без подмены кандидатами assignee-роли. Ожидание применения единогласного решения SHALL оставаться видимым в статусах участников.

Reviewer SHALL иметь только comments и Approve/Rework; takeover и другие изменяющие код reviewer операции SHALL быть запрещены. UI SHALL обновлять persisted state во время совместной работы и сохранять read-only экран выбранного закрытого gate. Ошибки, draft и точный повтор неопределённой отправки SHALL сохраняться по контрактам решений и комментариев.

#### Scenario: Initial gate has no reviewers
- **WHEN** assignee открывает gate без reviewers
- **THEN** Actions и панели подтверждения не предлагают отправку на ревью
- **AND** popover показывает assignee-роль с текущим статусом и доступными именами кандидатов

#### Scenario: Review is active
- **WHEN** reviewer либо assignee открывает REVIEW_IN_PROGRESS
- **THEN** popover отображает persisted initial decision и reviewer slots
- **AND** assignee не получает прямого закрытия gate

#### Scenario: Standalone gate closes while page is open
- **WHEN** другой участник завершает выбранный gate
- **THEN** UI обновляет state и оставляет историю решений/comments выбранного gate без подмены новым current_gate
- **AND** новые mutations отключены, а сохранённые drafts и точные повторы неопределённых отправок остаются доступны

#### Scenario: Reviewer calls hidden code mutation directly
- **WHEN** reviewer пытается выполнить takeover или изменить код через прямой API вызов в review phase
- **THEN** backend запрещает действие независимо от скрытия кнопки в UI

#### Scenario: Initial decision offers two explicit outcomes
- **WHEN** assignee открывает approval либо rework drawer initial gate с reviewers
- **THEN** доступны явно различимые отправка initial решения на ревью и немедленное решение без ревью с пояснением последствий

#### Scenario: Final decision after review has accurate wording
- **WHEN** assignee открывает drawer в AWAITING_FINAL_ASSIGNEE_DECISION
- **THEN** подтверждение называется «Одобрить» либо «Отправить на доработку» без суффикса «без ревью» и без отправки на второй цикл

#### Scenario: Candidates are visible before a slot is claimed
- **WHEN** reviewer slot не занят и review GET возвращает нескольких role_candidates этой роли
- **THEN** popover показывает их profile names с ролью и ожидающим статусом без записи slot owner
- **AND** после решения одного кандидата отображается фактический владелец вместо списка кандидатов

#### Scenario: Direct closed decision has a known actor
- **WHEN** закрытый gate имеет прямое HUMAN-решение пользователя, который отключён либо вышел из команды
- **THEN** popover показывает имя реального actor с fallback на его сохранённый username, без приписывания решения другим кандидатам

### Requirement: Code review uses inline discussions

Обсуждения CODE SHALL отображаться в Monaco inline view zones с раскрываемыми корнями, аватарами, ролями, ответами и разрешённой формой ответа. Отдельная правая панель обсуждений и переключатели Files/Discussions SHALL отсутствовать. История и длинные обсуждения SHALL NOT делать файлы и код недоступными; раскрытие ветки SHALL обновлять высоту зоны. Содержимое ветки и reply controls SHALL оставаться в видимой ширине редактора при горизонтальной прокрутке и resize. Standalone, compact/fullscreen и узкий экран SHALL сохранять доступность controls.

Навигация и привязка SHALL учитывать repository, path, revision, side, range и selected text. В side-by-side diff BASE/HEAD SHALL размещаться на точной стороне; в Inline mode BASE-обсуждение удалённого кода SHALL показывать точный сохранённый excerpt после соответствующего hunk. При несовпадении контекста SHALL быть доступен исторический snippet без ложной привязки к текущим строкам. Закрытая история SHALL читаться без workspace. Черновики и точные повторы SHALL сохраняться по gate/root при смене файла, сворачивании ветки и закрытии gate.

Фильтр файлов с комментариями SHALL различать одинаковые relative paths разных repositories. Diff/Source и существующие diff modes SHALL сохраняться; Viewed SHALL отслеживаться автоматически без ручного checkbox. Approval Rework SHALL предоставлять выбор CODE-веток/ответов и reviewer reasons с preview по контракту gate-review-comments.

#### Scenario: Long discussions leave code usable
- **WHEN** участник раскрывает длинную CODE-ветку или прокручивает длинную строку горизонтально
- **THEN** текст и reply controls остаются в видимой ширине редактора и код доступен через прокрутку
- **AND** сворачивание ветки освобождает её вертикальное место

#### Scenario: Same file path appears in two repositories
- **WHEN** включён фильтр файлов с комментариями и одинаковый relative path есть в двух repositories
- **THEN** фильтр, навигация и Rework сохраняют различие repositories

#### Scenario: Historical source no longer matches
- **WHEN** сохранённый контекст комментария не совпадает с текущим файлом или workspace отсутствует
- **THEN** доступен сохранённый snippet без ложного выделения текущих строк

#### Scenario: Narrow and compact views remain usable
- **WHEN** пользователь открывает gate на узком экране либо в compact/fullscreen и раскрывает обсуждение или decision drawer
- **THEN** он может читать код, пользоваться разрешёнными reply controls и подтверждать решения без наложения и обрезания

### Requirement: Human Approval supports isolated HTML preview

Human Approval SHALL предоставлять визуальный Preview `.html` и `.htm` из существующего дерева Git-изменений или зарегистрированных Run-артефактов. Preview SHALL использовать авторизованное чтение текущего источника, поддерживать локальные стили, изображения, шрифты, относительные ссылки на доступные HTML-файлы и режимы Desktop, Tablet, Mobile. Недоверенный HTML SHALL выполняться только в изолированном контексте с фильтрацией разметки и CSS, запрещающей пользовательские скрипты, отправку форм, внешние запросы и доступ к host. Source, Diff, просмотр Markdown, Human Input и обычные действия гейта SHALL оставаться доступными.

#### Scenario: Project HTML is reviewed without registering a Run artifact
- **WHEN** участник открывает изменённый HTML из обычного Human Approval
- **THEN** он может визуально просмотреть файл, перейти к связанным экранам и выбрать блок для обсуждения
- **AND** доступны существующие режимы просмотра и решения гейта

#### Scenario: Typed visual feedback is scoped to the reviewed HTML
- **WHEN** пользователь предлагает изменить текст, цвет или отступ HTML-элемента
- **THEN** платформа сохраняет типизированное предложение в `visual_context_json` и показывает результат только в Preview открытого гейта при совпадении файла и ревизии
- **AND** выбранные предложения передаются агенту через Rework с файлом, XPath и требуемым значением, исходный файл при сохранении и закрытии гейта остаётся неизменным
- **AND** при отсутствии доступных токенов свойства можно указать цвет в HEX или расстояние в пикселях

#### Scenario: HTML tries to load an external or unauthorized resource
- **WHEN** разметка, CSS либо сообщение iframe запрашивает внешний адрес, служебный файл или файл вне разрешённого источника
- **THEN** запрос блокируется, пользователь сохраняет доступ к Source/Diff и действиям гейта
