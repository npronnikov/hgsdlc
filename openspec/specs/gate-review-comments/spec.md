# gate-review-comments Specification

## Purpose

Обеспечить немедленное сохранение inline-комментариев human approval и их исторического контекста, чтобы обсуждение кода не терялось при перезагрузке, изменении файлов или завершении run и использовалось сервером при Rework.

## Requirements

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

### Requirement: Comment retains exact repository and selection context

CODE-комментарий SHALL включать gate id, nullable cycle id, author user id/username/role snapshot, repository alias, repository-relative file path, diff side BASE/HEAD, base/head SHA, диапазон start/end line/column, selected text, body, created_at и client_request_id. GENERAL-комментарий SHALL включать те же gate/author/message metadata, но весь контекст кода SHALL отсутствовать и возвращаться как null. Ответ SHALL содержать context_type CODE либо GENERAL. Автор и время SHALL определяться сервером. Пустой body, частичный контекст кода, неизвестная сторона diff, чужой repository alias, недопустимый путь и некорректный диапазон SHALL отклоняться с `400` без захвата слота.

#### Scenario: Same path exists in two repositories
- **WHEN** пользователь комментирует `src/main.ts` репозиториев backend и frontend
- **THEN** система сохраняет разные repository alias и не смешивает комментарии этих файлов

#### Scenario: Selection is on BASE side
- **WHEN** пользователь выделил диапазон в исходной стороне diff
- **THEN** сохраняются BASE, координаты и snippet исходной стороны, а не modified-side selection

#### Scenario: Selection is on HEAD side
- **WHEN** пользователь выделил диапазон в новой стороне diff
- **THEN** сохраняются HEAD, координаты и snippet новой стороны

#### Scenario: Selected file changes while modal is open
- **WHEN** пользователь открыл форму комментария для одного файла, затем переключил выбранный файл и отправил форму
- **THEN** запрос сохраняет repository/path/side/SHA/range/snippet исходного выделения формы

#### Scenario: Invalid selection or repository
- **WHEN** запрос содержит отрицательную координату, end перед start, пустой body либо repository alias вне run
- **THEN** API возвращает `400`, не создаёт комментарий и не занимает reviewer-слот

### Requirement: Historical comments do not depend on current files

Комментарии SHALL оставаться читаемыми после изменения, переименования, удаления файла, cleanup workspace, закрытия gate и завершения run. Чтение SHALL использовать сохранённый контекст и SHALL NOT подменять его текущим содержимым файла. CODE-комментарии SHALL показывать путь/диапазон ссылкой и сохранённый snippet блоком кода; raw BASE/HEAD/SHA rows SHALL быть скрыты в UI, но сохранены в данных. UI SHALL связывать decoration/jump с текущим diff только при совпадении сохранённого контекста; при отсутствии точного соответствия SHALL показывать исторический snippet. GENERAL-комментарии SHALL читаться без file-context и SHALL NOT создавать code decoration/jump.

#### Scenario: File is renamed or deleted
- **WHEN** файл комментария переименован либо удалён
- **THEN** история показывает сохранённые repository alias, старый путь, диапазон и snippet; сторона и SHA сохраняются в данных без raw BASE/HEAD rows в UI

#### Scenario: Workspace is cleaned after run completion
- **WHEN** пользователь с доступом к run открывает comments после завершения run и cleanup его workspace
- **THEN** комментарии загружаются без необходимости восстановить workspace или прочитать Git-файл

#### Scenario: Current line has different content
- **WHEN** текущая строка по тем же координатам отличается от сохранённого выделения
- **THEN** UI не показывает её как исходный фрагмент комментария и предоставляет исторический snippet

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

### Requirement: Server composes the final rework instruction

При окончательном REWORK backend SHALL детерминированно собрать instruction из общей инструкции assignee и всех CODE/GENERAL-комментариев и ответов текущего gate в порядке created_at,id. Корни SHALL упорядочиваться по created_at,id, ответы внутри корня — по created_at,id. Ответ SHALL включать автора, роль, время, текст и связь с корневым замечанием; контекст кода SHALL браться из корня. CODE comment block SHALL содержать repository alias, file path, diff side, диапазон, selected text и body. GENERAL block SHALL содержать атрибутированный текст без выдуманного или null file-context. Все сообщения SHALL быть обозначены как цитируемый контекст обсуждения отдельно от управляющей инструкции assignee. Для автоматического REWORK SHALL использоваться общая инструкция и keep/discard/session policy, сохранённые при initial REWORK; для прямого либо окончательного решения assignee SHALL использоваться явно переданные им параметры. Клиент SHALL NOT склеивать persisted comments в общий instruction повторно.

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

### Requirement: General comments are persisted discussion roots

The system SHALL accept a nonempty general comment without repository, file, diff, revision, range or selected-text context through the existing comment endpoint. Responses SHALL identify CODE or GENERAL context, and GENERAL context fields SHALL be null. Partial code context SHALL be rejected with 400. General roots SHALL share the implemented discussion authorization, immutable replies, stable ordering, idempotency and finalization boundary; they SHALL NOT claim reviewer slots. Current access remains required on replay.

#### Scenario: General root survives reload and accepts replies
- **WHEN** an eligible participant submits only body and client_request_id and reloads the gate
- **THEN** the same persisted GENERAL root appears without file metadata and can receive persisted replies while discussion is permitted

#### Scenario: Partial file context is invalid
- **WHEN** a comment request supplies only some file context
- **THEN** the server returns 400 without creating a root or changing slot ownership

#### Scenario: Retry after uncertain acceptance
- **WHEN** a general root was committed but its response was lost and the exact request is retried
- **THEN** the original root is returned without duplicates, including after closure, subject to current access

#### Scenario: General context participates in final Rework
- **WHEN** general roots and replies are accepted before finalization
- **THEN** Rework includes them in deterministic attributed discussion context separately from the assignee instruction, without null or invented file metadata

### Requirement: Discussion presentation prioritizes code and conversation

Discussion roots SHALL show a readable author/role/time header, message body and flat replies. CODE roots SHALL render the saved snippet as a distinct code block and expose repository/path/range as an accessible navigation link. Raw BASE/HEAD revision rows SHALL be hidden in discussion cards and inline-comment forms. Navigation SHALL open the correct repository/file and highlight only an exact revision/side/range/text match; historical snippets SHALL remain available otherwise.

#### Scenario: Navigate to an exact saved selection
- **WHEN** a participant activates a CODE root's file/range link
- **THEN** the file opens and the commented lines are selected only when saved context matches exactly

#### Scenario: Historical source changed
- **WHEN** a participant activates the link after the source changed or disappeared
- **THEN** navigation does not mislabel current lines and the saved snippet remains readable

### Requirement: General composer retains drafts and exposes saved results

The discussion panel SHALL provide a general-comment composer after all visible discussion threads and replies in the panel scroll flow, without requiring code selection. With a long discussion list, reaching the composer SHALL require scrolling to the bottom. Drafts SHALL survive file changes, panel collapse, filtering and failed sends within the selected gate. Successful saves SHALL expose the confirmed general root in the All filter. File-only filtering SHALL restrict code roots to the selected repository and file, while keeping general roots visible even without a selected file. Closed gates SHALL allow history reading and exact uncertain replay while disabling fresh comments and retaining drafts. General and inline drafts and retries SHALL not overwrite each other.

#### Scenario: General draft survives collapse and failed send
- **WHEN** a participant drafts a general comment, changes file or collapses the panel and receives a failed send
- **THEN** the draft remains editable and an unchanged uncertain retry uses the original request id

#### Scenario: General roots stay visible under file filtering
- **WHEN** a participant enables the selected-file filter, including without a selected file
- **THEN** general roots and their replies remain visible while only code roots matching the selected repository and file are shown

#### Scenario: General submission from a file-only view
- **WHEN** a general comment is successfully submitted while the selected-file filter is active
- **THEN** the panel returns to All and shows the confirmed root

#### Scenario: Gate closes with a general draft
- **WHEN** a gate closes before a general draft is accepted
- **THEN** the draft remains visible with fresh sending disabled, while an uncertain original request can still be replayed exactly

### Requirement: Discussion authors use their current profile display names

Review discussion headers SHALL show the author's current profile display name for CODE roots, GENERAL roots and replies. The server SHALL resolve that name from the persisted author user id, independently of the viewer's identity. Successful root creation, reply creation and discussion reads SHALL include a nonblank `author_display_name` alongside the existing `author_user_id`, saved `author_username` and saved `author_role`. When the author is missing or the profile display name is null, empty or whitespace-only, `author_display_name` SHALL fall back to that message's saved username. Disabled authors with a usable profile display name SHALL retain that display name in history. Clients SHALL prefer nonblank `author_display_name` and SHALL fall back to saved `author_username` for older responses without a usable display name. Display names SHALL be rendered as plain text.

#### Scenario: Administrator renames an author before a new message
- **WHEN** an administrator changes the author's display name to "Иван Петров" while the login remains `ivan`, and that author posts a code comment, general comment or reply
- **THEN** the successful response contains `author_display_name: "Иван Петров"` and `author_username: "ivan"`
- **AND** the discussion header shows "Иван Петров"

#### Scenario: Different authors in one discussion
- **WHEN** a reader loads a root and replies written by different users with display names different from their logins
- **THEN** each message shows its own author's current display name, including when authors share the same display name
- **AND** author identity continues to be determined by user id

#### Scenario: Author is deleted or has an unusable display name
- **WHEN** a readable discussion contains a message whose author no longer exists or whose profile display name is blank
- **THEN** the response and header use the message's saved username and the discussion remains readable

#### Scenario: Author is disabled
- **WHEN** an authorized reader opens a message written by a disabled author with a nonblank display name
- **THEN** the header shows that display name without granting the author any new access

#### Scenario: Older backend response has no display name
- **WHEN** the client receives a root or reply without a usable `author_display_name`
- **THEN** the header shows the saved `author_username`

### Requirement: Profile renames refresh existing discussion attribution

Subsequent successful discussion reads SHALL resolve current display names for existing roots and replies, including messages created before this capability, closed gates and completed runs without a workspace. The client SHALL use refreshed server attribution for message ids included in a successful reload or active-gate polling response, even when those messages were acknowledged locally before the rename. It SHALL retain locally accepted messages and replies absent from that response and SHALL preserve drafts and deterministic message ordering. A rename SHALL NOT alter stored message identity, role snapshots, content, selection context, timestamps or request keys. Refreshing closed-gate history SHALL require only reopening or explicitly reloading it; continuous polling of closed gates SHALL NOT be required.

#### Scenario: Existing comments reflect a later rename
- **WHEN** an administrator changes an author's display name after roots and replies were saved and a participant successfully reloads the discussion
- **THEN** all returned messages by that author show the new display name with the original ids, bodies and timestamps

#### Scenario: Polling replaces locally acknowledged names
- **WHEN** a participant saves a root and reply, the author is renamed, and active-gate polling returns those ids with updated names
- **THEN** updated names replace locally cached attribution for both the root and reply
- **AND** messages are not duplicated, accepted messages absent from the response are retained, and drafts remain intact

#### Scenario: Closed history has no workspace
- **WHEN** an authorized participant reopens a closed gate after an author rename and workspace cleanup
- **THEN** its saved discussion is readable with current author display names and historical code context

### Requirement: Display name projection preserves discussion replay identity

An exact successful root or reply replay SHALL return the same saved message id and immutable message data without creating a duplicate, subject to existing access checks. Its `author_display_name` SHALL be resolved from the current profile when forming the response and SHALL be allowed to differ from the earlier acknowledgment after a profile rename. Display names SHALL be server-derived response metadata, SHALL NOT participate in the request fingerprint, and SHALL NOT change message permissions, reviewer slot ownership, gate state or stored receipts.

#### Scenario: Rename between acceptance and exact replay
- **WHEN** a root or reply is accepted, the author's display name changes, and the identical request is replayed with the original request key
- **THEN** the original message is returned once with the current display name
- **AND** persisted message data and the saved request receipt remain unchanged

#### Scenario: Access is revoked before replay
- **WHEN** the author loses run access and retries a previously accepted request after a rename
- **THEN** the existing access policy rejects the replay rather than exposing a message through display-name resolution

### Requirement: Role review status headers use current participant names

The manual gate role status header SHALL show the current profile display name for the initial decision author and each claimed reviewer, including visible tags, accessible status labels and tooltips. Review reads and successful start/decision responses SHALL include cycle.initiated_by_display_name and slots[].reviewer_display_name, resolved by saved user id with saved username fallback for missing or blank profiles. Unclaimed roles SHALL remain without an actor name. Renames SHALL appear after existing polling or reopening closed history. Persisted cycle/slot attribution, versions, decisions and command receipts SHALL remain unchanged; exact replay SHALL project current names after existing access checks. Older responses SHALL fall back to saved usernames.

#### Scenario: Role participants are renamed
- **WHEN** an administrator renames the initial decision author and a reviewer after their decisions
- **THEN** the next review read and exact command replay expose their current display names
- **AND** the header and tooltips use those names with unchanged roles and statuses
- **AND** saved decisions, usernames, ids and receipt payloads remain unchanged

#### Scenario: Role is unclaimed or has no usable profile name
- **WHEN** a role is unclaimed or its saved actor has a missing/blank profile name
- **THEN** an unclaimed role shows no actor and a claimed role falls back to its saved username
