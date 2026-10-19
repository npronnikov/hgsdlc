# human-approval-role-review Specification

## Purpose

Определить human approval с решением assignee-роли и одним добровольным параллельным циклом ролевого ревью, включая однозначные переходы, неизменяемые слоты, API, историю и runtime-интеграцию.

## Requirements

### Requirement: Role-based approval YAML contract

Нода human_approval SHALL принимать необязательный scalar assignee и необязательный reviewers — массив командных ролей PRODUCT_OWNER, TEAM_MEMBER, DEV, QA, SA. При отсутствии assignee эффективной ролью SHALL быть TEAM_MEMBER. Значения SHALL нормализоваться без учёта регистра. Указанный assignee SHALL быть непустой строкой допустимой роли; указанный reviewers SHALL быть непустым массивом непустых допустимых ролей без дублей после нормализации и без эффективной assignee-роли. Глобальные роли SHALL NOT приниматься в этих полях.

#### Scenario: No assignment fields
- **WHEN** валидируется human_approval без assignee и reviewers
- **THEN** нода принимается с эффективным assignee TEAM_MEMBER и без review cycle configuration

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

### Requirement: Initial assignee decisions and optional review

Новый approval gate SHALL открываться в AWAITING_ASSIGNEE_DECISION с сохранённой эффективной assignee-ролью. Даже при настроенных reviewers assignee/operator SHALL выбирать прямой Approve либо Rework, выполняющий соответствующий on_approve/on_rework без создания cycle. При наличии reviewers SHALL также доступны команды отправки initial APPROVE или REWORK на ревью. При отсутствии reviewers start-review SHALL отклоняться.

#### Scenario: Direct approve with configured reviewers
- **WHEN** assignee выбирает прямой Approve при reviewers [DEV, QA]
- **THEN** gate становится APPROVED и выполняется on_approve без cycle/slots

#### Scenario: Direct rework without review
- **WHEN** assignee выбирает прямой Rework с допустимыми параметрами
- **THEN** gate становится REWORK_REQUESTED и выполняется on_rework с серверной инструкцией без cycle/slots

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
- **WHEN** assignee отправляет initial REWORK с instruction, keep_changes и session_policy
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
- **THEN** cycle завершается COMPLETED_UNANIMOUS, gate автоматически становится REWORK_REQUESTED и применяется on_rework с сохранёнными initial параметрами и комментариями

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

Сохранённое полное единогласие SHALL оставаться воспроизводимым после сбоя до окончательного перехода. После восстановления система SHALL применить недоприменённый исход через ту же финальную оркестрацию, не требуя новых reviewer verdicts и не повторяя уже сохранённый transition. Cancelled gate/run SHALL NOT финализироваться или принимать review mutations. Очистка workspace SHALL сохранять историю, а окончательный purge run SHALL удалять её согласованно.

#### Scenario: Failure follows last persisted verdict
- **WHEN** все matching verdicts сохранены, но сбой произошёл до применения итогового перехода
- **THEN** восстановление продолжает сохранённый outcome без нового review cycle или нового голоса

#### Scenario: Recovery sees a closed gate
- **WHEN** recovery повторно обнаруживает уже применённый outcome закрытого gate
- **THEN** on_approve/on_rework не применяется повторно

#### Scenario: Cancel races with reviewer completion
- **WHEN** отмена run зафиксирована до попытки финализировать reviewer outcome
- **THEN** финализация не продолжает run, а gate остаётся CANCELLED с читаемой историей

### Requirement: Review API exposes state and actor permissions

Система SHALL предоставлять GET `/api/runtime/gates/{gateId}/review`, POST `/start-review` и POST `/review-decision` под тем же gate URL prefix, сохраняя POST `/approve` и `/request-rework` для assignee. JSON SHALL использовать snake_case. Review state SHALL содержать выбранный gate/run id, phase, versions, initial verdict/payload/actor, slots/owners/verdicts, финальное решение, permissions текущего actor и summary комментариев, включая закрытый gate.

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

UI SHALL показывать initial-фазу с прямыми Approve/Rework и, только при reviewers, дополнительными действиями «Approve/Rework и отправить на ревью». До старта review вместо подписи «Решение assignee» SHALL отображаться строка маршрута из сохранённых ролей assignee и reviewers: assignee с синими часами текущего этапа, reviewers с серыми часами ожидания. В review phase SHALL показываться initial verdict, одна строка с ролями, текущими отображаемыми именами пользователей и значками статуса и доступные actor действия; отдельной reviewer claim-кнопки SHALL NOT быть. Reviewer SHALL иметь только comments и Approve/Rework; takeover и другие изменяющие код reviewer операции SHALL быть запрещены. UI SHALL обновлять state во время совместной работы и сохранять read-only экран выбранного закрытого gate.


В initial-фазе при доступной отправке на ревью UI SHALL обозначать подтверждающие действия в панелях решения как «Одобрить и отправить на ревью» / «Одобрить без ревью» и «Предложить доработку и отправить на ревью» / «Отправить на доработку без ревью». Рядом с выбором отправки на ревью SHALL отображаться пояснение: «Ревьюеры проверят ваше решение. При расхождении окончательное решение останется за вами». Без reviewers прямые подтверждения SHALL называться «Одобрить» и «Отправить на доработку». В финальной assignee-фазе после ревью SHALL использоваться те же обычные подписи без «без ревью» и без предложения второго цикла. Английская локализация SHALL передавать тот же смысл. Полные подписи и пояснение SHALL оставаться читаемыми в панелях решения.

Система SHALL предоставлять сворачиваемую панель «Обсуждения» рядом с файлами и кодом. История, reviewer-слоты и длинные тексты SHALL NOT сжимать рабочую область кода до нуля или делать список файлов недоступным. Области файлов, обсуждений и кода SHALL иметь независимую прокрутку. На широком экране SHALL сохраняться одновременно видимые файлы и код с боковыми обсуждениями; на узком экране обсуждения SHALL открываться отдельно и возвращать пользователя к выбранному файлу при закрытии. Поведение SHALL поддерживаться standalone и compact/fullscreen режимами. Обсуждения SHALL показывать корни и ответы с формой ответа только при действующих comment permissions; закрытая история SHALL читаться без доступного workspace. Выбор обсуждения SHALL открывать связанный файл, подсвечивая диапазон только при точном совпадении сохранённого контекста; иначе SHALL оставаться виден исторический snippet.

Верхняя сводка SHALL показывать initial verdict assignee и роли/status reviewers одной строкой с доступными кнопками решений. Заголовок «Ревью по ролям», кнопка «Подробности ревью», выдвижная панель подробностей и связанное с ней состояние SHALL отсутствовать. Рядом с initial verdict SHALL отображаться текущее отображаемое имя автора отправки на ревью; рядом с reviewer status SHALL отображаться текущее отображаемое имя reviewer. При отсутствующем или пустом имени профиля SHALL использоваться сохранённый username соответствующего участника. Ожидающий slot без владельца SHALL показывать роль и часики без выдуманного имени. Tooltip статуса SHALL включать текущее отображаемое имя с тем же fallback на сохранённый username, если участник известен. Ожидание применения согласованного решения SHALL оставаться видимым в строке статусов. Пользователь SHALL сворачивать файлы и обсуждения, менять ширину обсуждений и фильтровать их по выбранному файлу. Черновики ответов SHALL принадлежать конкретным gate/root и переживать смену файла, фильтра и сворачивание панели; ошибочная отправка SHALL NOT удалять текст. На узком экране SHALL отображаться не более одной вспомогательной панели одновременно, включая первоначальное открытие и изменение ширины окна.

#### Scenario: Initial gate has no reviewers
- **WHEN** assignee открывает gate без reviewers
- **THEN** approval/rework панели не предлагают отправку на ревью
- **AND** строка статусов показывает только роль assignee с синими часами текущего этапа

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

#### Scenario: Initial approval route is visible before review starts
- **WHEN** участник с правом чтения открывает AWAITING_ASSIGNEE_DECISION без review cycle
- **THEN** вместо подписи «Решение assignee» отображаются роль assignee с синими часами и все reviewers из сохранённого payload гейта в заданном порядке с серыми часами ожидания
- **AND** предварительный маршрут не зависит от права принимать решение, не создаёт слоты, не назначает пользователей и не отправляет команды
- **AND** после старта ревью отображаются сохранённые initial verdict и reviewer slots без дублирования предварительного маршрута

#### Scenario: Statuses identify their saved actors
- **WHEN** gate имеет initial verdict и сохранённые reviewer verdicts
- **THEN** строка отображает роль, текущее отображаемое имя автора с fallback на сохранённый username и соответствующий значок для каждого статуса
- **AND** pending slot без владельца отображается с ролью и часиками без имени

#### Scenario: Review summary has no details flow
- **WHEN** пользователь открывает gate в standalone или compact/fullscreen режиме
- **THEN** сводка содержит одну строку статусов и доступных кнопок решений без заголовка или кнопки подробностей
- **AND** подтверждение решения, обработка ошибок и повторы остаются доступны без панели подробностей
