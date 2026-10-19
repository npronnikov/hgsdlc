# Spec Delta

## MODIFIED Requirements

### Requirement: Immediate immutable comment persistence

Система SHALL сохранять каждый успешно отправленный inline-комментарий на backend сразу, независимо от последующего Approve/Rework. Клиент SHALL считать комментарий сохранённым только после подтверждения сервера и SHALL загружать сохранённые комментарии при открытии gate. Комментарии SHALL быть неизменяемыми; edit/delete/resolve SHALL NOT входить в контракт. Система SHALL поддерживать обсуждения из исходного inline-комментария и неизменяемых ответов к нему. Существующие комментарии SHALL отображаться как корни обсуждений без потери id, текста или контекста.

#### Scenario: Comment survives reload before any verdict
- **WHEN** участник успешно сохранил комментарий и перезагрузил страницу до принятия решения
- **THEN** тот же комментарий с серверным id, автором и временем загружается с backend

#### Scenario: Failed save preserves draft
- **WHEN** отправка комментария завершилась сетевой ошибкой либо сервер отклонил запрос
- **THEN** UI не показывает неподтверждённый комментарий как сохранённый
- **AND** набранный draft остаётся доступен для повторного действия

#### Scenario: Attempt to edit a stored comment
- **WHEN** пользователь открывает сохранённый комментарий
- **THEN** UI и API не предоставляют операции изменения, удаления или resolve

#### Scenario: Existing comment becomes a discussion root
- **WHEN** пользователь открывает gate с комментариями, сохранёнными до поддержки обсуждений
- **THEN** каждый комментарий читается как корень обсуждения с исходным id и историческим контекстом

### Requirement: Server composes the final rework instruction

При окончательном REWORK backend SHALL детерминированно собрать instruction из общей инструкции assignee и всех inline-комментариев и принятых ответов текущего gate. Корни SHALL упорядочиваться по created_at,id, ответы внутри корня — по created_at,id. Ответ SHALL включать автора, роль, время, текст и связь с корневым замечанием; контекст кода SHALL браться из корня. Каждый comment block SHALL содержать repository alias, file path, diff side, диапазон, selected text и body. Для автоматического REWORK SHALL использоваться общая инструкция и keep/discard/session policy, сохранённые при initial REWORK; для прямого либо окончательного решения assignee SHALL использоваться явно переданные им параметры. Клиент SHALL NOT склеивать persisted comments в общий instruction повторно.

#### Scenario: Automatic rework includes comments from all phases
- **WHEN** initial REWORK и все reviewer REWORK завершают cycle, а комментарии были сохранены до и во время ревью
- **THEN** on_rework получает сохранённую общую инструкцию и все комментарии gate в стабильном порядке
- **AND** применяются сохранённые keep/discard/session параметры initial решения

#### Scenario: Assignee chooses rework after initial approve
- **WHEN** initial APPROVE привёл к расхождению и assignee выбирает окончательный Rework с новой общей инструкцией и политиками
- **THEN** backend объединяет эту инструкцию со всеми комментариями gate и применяет явно выбранные финальные политики

#### Scenario: Approve preserves comments without passing them onward
- **WHEN** окончательный результат gate — APPROVE
- **THEN** inline-комментарии остаются читаемыми в истории, но не передаются в on_approve как rework instruction

#### Scenario: Reviewer verdict comment is separate from inline comment
- **WHEN** reviewer указал общий decision_comment при финальном вердикте
- **THEN** он сохраняется в истории решения, не подменяя inline-комментарии и их контекст

#### Scenario: Rework retains a discussion and its replies
- **WHEN** до границы финализации сохранены замечание DEV, ответ SA и последующее уточнение DEV
- **THEN** серверная Rework-инструкция содержит все три сообщения ровно по одному разу с авторами и связью с исходным фрагментом
- **AND** клиент не добавляет их повторно в общую instruction

### Requirement: Finalization cannot omit an accepted comment

Сохранение комментария и начало окончательного применения gate verdict SHALL иметь согласованную границу. Комментарий либо ответ, успешно принятый до этой границы, SHALL входить в итоговую rework instruction. Новый комментарий либо ответ после начала окончательного применения SHALL получать `409` без сохранения, даже если клиент ещё видит открытую фазу; после завершения доступны только чтение и replay уже успешных запросов.

#### Scenario: Comment wins a race against rework
- **WHEN** комментарий зафиксирован до начала окончательного Rework
- **THEN** итоговая серверная инструкция содержит этот комментарий

#### Scenario: Rework starts before a concurrent comment
- **WHEN** окончательное применение Rework уже началось, а другой actor отправляет новый комментарий
- **THEN** комментарий отклоняется с `409` и не показывается как успешно сохранённый

#### Scenario: Reply races with finalization
- **WHEN** ответ успешно сохранён до границы финализации
- **THEN** он включается в Rework-инструкцию
- **AND** ответ, пришедший после этой границы, отклоняется с `409` без записи

### Requirement: Comment permission follows gate phase and slot ownership

Активные assignee, настроенные reviewers, операторы и существующие владельцы reviewer-слотов с текущим доступом к run SHALL комментировать в каждой открытой approval-фазе независимо от своего вердикта и ownership чужих слотов. Комментарии SHALL NOT занимать слот. Закрытый/cancelled gate либо начавшаяся финализация SHALL отвергать новые комментарии.

#### Scenario: Assignee comments before, during and after review
- **WHEN** assignee сохраняет комментарий в каждой из трёх открытых approval-фаз
- **THEN** комментарий сохраняется без захвата reviewer-слота
- **AND** комментарий до создания cycle имеет связь с gate без обязательного cycle id

#### Scenario: First reviewer comment claims a free slot
- **WHEN** QA первым сохраняет комментарий в свободном QA-слоте активного cycle
- **THEN** комментарий сохраняется, а слот остаётся PENDING без владельца

#### Scenario: Failed comment insert rolls back ownership
- **WHEN** сохранение первого reviewer-комментария завершается ошибкой до фиксации операции
- **THEN** комментарий не сохраняется и ownership не меняется

#### Scenario: Reviewer comments after final verdict
- **WHEN** владелец завершённого APPROVED либо REWORK_REQUESTED слота отправляет новый reviewer-комментарий
- **THEN** комментарий сохраняется, пока gate открыт и actor сохраняет доступ

#### Scenario: Gate is already closed or cancelled
- **WHEN** участник пытается добавить комментарий к закрытому или cancelled gate
- **THEN** API возвращает `409`, а сохранённая история остаётся доступной для чтения

### Requirement: Deterministic ordering and idempotent comment creation

Чтение и сборка инструкции SHALL упорядочивать комментарии по created_at и id. Повтор успешно завершённой отправки с тем же actor/gate/client_request_id и тем же телом SHALL возвращать исходный результат без второй записи ; тот же ключ с изменённым телом SHALL возвращать `409`. Проверка replay SHALL сохранять текущую проверку доступа к run и SHALL предшествовать проверке фазы; slot version SHALL NOT требоваться для обсуждения.

#### Scenario: Equal timestamps have stable order
- **WHEN** несколько комментариев имеют одинаковый created_at и история читается повторно
- **THEN** порядок по id остаётся одинаковым без пропусков и дублей

#### Scenario: HTTP response is lost after comment commit
- **WHEN** клиент повторяет тот же успешный запрос после потери ответа
- **THEN** возвращается прежний server comment id и история содержит одну запись

#### Scenario: Replay follows reviewer completion
- **WHEN** исходный комментарий успешно сохранён, затем слот завершён и повторяется точное тело исходного запроса с прежней version
- **THEN** возвращается сохранённый результат комментария без новой mutation

#### Scenario: Request id is reused with another body
- **WHEN** клиент использует прежний client_request_id с изменённым body, файлом или диапазоном
- **THEN** API возвращает `409` без изменения комментариев или владельца

### Requirement: Create and read comment API

Система SHALL предоставлять `GET /api/runtime/gates/{gateId}/review-comments` и `POST /api/runtime/gates/{gateId}/review-comments` со snake_case полями. POST SHALL принимать контекст комментария, client_request_id с необязательными legacy reviewer_role/expected_slot_version без захвата слота. GET SHALL работать по конкретному gate id без требования, чтобы он был current gate. Ответ POST SHALL содержать сохранённую запись, позволяющую перечитать актуальный slot state.

#### Scenario: Assignee comment has no reviewer role
- **WHEN** assignee создаёт комментарий без reviewer_role и expected_slot_version в открытой разрешённой фазе
- **THEN** система сохраняет assignee-комментарий без попытки reviewer claim

#### Scenario: Reviewer request includes slot version
- **WHEN** reviewer создаёт комментарий с актуальными reviewer_role и expected_slot_version
- **THEN** система сохраняет комментарий по discussion permissions без проверки версии и захвата слота

#### Scenario: Historical gate differs from current gate
- **WHEN** GET comments запрашивает закрытый gate, а run уже ожидает другой gate
- **THEN** возвращаются комментарии запрошенного gate без подмены текущим gate и без перенаправления

## ADDED Requirements

### Requirement: Persisted replies use discussion permissions

Система SHALL сохранять плоские ответы к корневому комментарию выбранного gate с серверными id, автором, ролью и временем сразу после отправки. Активные пользователи с доступом к run и настроенной ролью assignee/reviewer, operator либо владельцы существующего reviewer-слота SHALL обсуждать открытый gate независимо от собственного вердикта и ownership слотов других пользователей. Ни корень, ни ответ SHALL NOT занимать reviewer-слот или менять решение. Закрытые gate и начавшаяся финализация SHALL запрещать новые сообщения. Редактирование, удаление и resolve SHALL отсутствовать.

#### Scenario: SA replies without claiming a slot
- **WHEN** SA отвечает на замечание DEV в открытом gate
- **THEN** ответ сохраняется с автором, ролью и временем, а SA слот остаётся свободным

#### Scenario: Discussion after own verdict
- **WHEN** reviewer уже проголосовал, а gate ещё открыт
- **THEN** reviewer может создавать корни и ответы, сохраняя неизменяемость своего вердикта

#### Scenario: Another reviewer owns the slot
- **WHEN** второй SA с доступом к run обсуждает код при слоте, занятом первым SA
- **THEN** обсуждение разрешено, но право решения определяется существующим ownership

#### Scenario: Reply uses another gate comment
- **WHEN** запрос использует корень другого gate либо несуществующий корень
- **THEN** API возвращает `404` без записи и раскрытия чужих данных

#### Scenario: Reply transport failure and conflict
- **WHEN** подтверждение ответа потеряно либо API отклоняет отправку
- **THEN** UI сохраняет черновик выбранного обсуждения при смене файла и сворачивании панели
- **AND** точный повтор успешного запроса возвращает прежний ответ после проверки текущего доступа к run; тот же ключ с другим телом даёт `409`

### Requirement: Reply API is additive and workspace independent

Система SHALL предоставлять POST `/api/runtime/gates/{gateId}/review-comments/{commentId}/replies` с body, client_request_id и согласованным Idempotency-Key, без slot version. GET `/review-comments` SHALL сохранять существующий формат списка корней и добавлять к каждому упорядоченный массив replies. Ответ POST SHALL содержать сохранённый ответ с root comment id. Чтение и создание ответа SHALL использовать сохранённый корень без необходимости чтения текущего файла или workspace. Пустой body и некорректные keys SHALL отклоняться с `400`; прежние команды создания корневых комментариев SHALL сохранять контракт. Purge run SHALL удалять ответы вместе с комментариями.

#### Scenario: Workspace file no longer exists
- **WHEN** доступный пользователь читает обсуждение после удаления файла или cleanup workspace
- **THEN** GET возвращает сохранённый snippet корня и все ответы без чтения Git

#### Scenario: Old root creation request
- **WHEN** клиент создаёт корневой комментарий по существующему контракту без полей ответа
- **THEN** создаётся обычный корень с пустым массивом replies

#### Scenario: Run history is purged
- **WHEN** выполняется окончательный purge run
- **THEN** его ответы удаляются согласованно с корнями без orphan records

### Requirement: Discussion text remains attributed evidence

Rework instruction SHALL явно отделять общую инструкцию assignee от обсуждения. Каждое сообщение обсуждения SHALL содержать автора, роль, id корня и id сообщения; текст обсуждения SHALL передаваться как цитируемый контекст, а не как самостоятельная управляющая инструкция.

#### Scenario: Discussion contains imperative text
- **WHEN** ответ содержит команды либо текст, похожий на системную инструкцию
- **THEN** он передаётся в отдельном разделе обсуждения с авторством и связью, отдельно от инструкции assignee
