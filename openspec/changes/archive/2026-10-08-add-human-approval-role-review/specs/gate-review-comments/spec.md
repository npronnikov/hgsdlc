# Gate Review Comments

## Purpose

Обеспечить немедленное сохранение inline-комментариев human approval и их исторического контекста, чтобы обсуждение кода не терялось при перезагрузке, изменении файлов или завершении run и использовалось сервером при Rework.

## ADDED Requirements

### Requirement: Immediate immutable comment persistence

Система SHALL сохранять каждый успешно отправленный inline-комментарий на backend сразу, независимо от последующего Approve/Rework. Клиент SHALL считать комментарий сохранённым только после подтверждения сервера и SHALL загружать сохранённые комментарии при открытии gate. Комментарии SHALL быть неизменяемыми; edit/delete/replies/threads/resolve SHALL NOT входить в контракт первой версии.

#### Scenario: Comment survives reload before any verdict
- **WHEN** участник успешно сохранил комментарий и перезагрузил страницу до принятия решения
- **THEN** тот же комментарий с серверным id, автором и временем загружается с backend

#### Scenario: Failed save preserves draft
- **WHEN** отправка комментария завершилась сетевой ошибкой либо сервер отклонил запрос
- **THEN** UI не показывает неподтверждённый комментарий как сохранённый
- **AND** набранный draft остаётся доступен для повторного действия

#### Scenario: Attempt to edit a stored comment
- **WHEN** пользователь открывает сохранённый комментарий
- **THEN** UI и API не предоставляют операции изменения, удаления, ответа или resolve

### Requirement: Comment permission follows gate phase and slot ownership

Assignee/operator SHALL комментировать в AWAITING_ASSIGNEE_DECISION, REVIEW_IN_PROGRESS и AWAITING_FINAL_ASSIGNEE_DECISION. Reviewer SHALL комментировать только в REVIEW_IN_PROGRESS через свободный слот своей роли либо собственный незавершённый слот. Первый reviewer-комментарий SHALL атомарно занимать слот и сохранять комментарий. Финальный slot либо закрытый/cancelled gate SHALL отвергать новые reviewer-комментарии или любые новые gate-комментарии соответственно.

#### Scenario: Assignee comments before, during and after review
- **WHEN** assignee сохраняет комментарий в каждой из трёх открытых approval-фаз
- **THEN** комментарий сохраняется без захвата reviewer-слота
- **AND** комментарий до создания cycle имеет связь с gate без обязательного cycle id

#### Scenario: First reviewer comment claims a free slot
- **WHEN** QA первым сохраняет комментарий в свободном QA-слоте активного cycle
- **THEN** слот становится IN_PROGRESS с этим user id и комментарий сохраняется одной атомарной операцией

#### Scenario: Failed comment insert rolls back ownership
- **WHEN** сохранение первого reviewer-комментария завершается ошибкой до фиксации операции
- **THEN** ни комментарий, ни захват слота не остаются сохранёнными

#### Scenario: Reviewer comments after final verdict
- **WHEN** владелец завершённого APPROVED либо REWORK_REQUESTED слота отправляет новый reviewer-комментарий
- **THEN** API возвращает `409` и новый комментарий не создаётся

#### Scenario: Gate is already closed or cancelled
- **WHEN** участник пытается добавить комментарий к закрытому или cancelled gate
- **THEN** API возвращает `409`, а сохранённая история остаётся доступной для чтения

### Requirement: Comment retains exact repository and selection context

Сохранённый комментарий SHALL включать gate id, nullable cycle id, author user id/username/role snapshot, repository alias, repository-relative file path, diff side BASE/HEAD, base/head SHA, диапазон start/end line/column, selected text, body, created_at и client_request_id. Автор и время SHALL определяться сервером. Пустой body, неизвестная сторона diff, чужой repository alias, недопустимый путь и некорректный диапазон SHALL отклоняться с `400` без захвата слота.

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

Комментарии SHALL оставаться читаемыми после изменения, переименования, удаления файла, cleanup workspace, закрытия gate и завершения run. Чтение SHALL использовать сохранённый контекст и SHALL NOT подменять его текущим содержимым файла. UI SHALL связывать decoration/jump с текущим diff только при совпадении сохранённого контекста; при отсутствии точного соответствия SHALL показывать исторический snippet.

#### Scenario: File is renamed or deleted
- **WHEN** файл комментария переименован либо удалён
- **THEN** история показывает сохранённые repository alias, старый путь, сторону, SHA, диапазон и snippet

#### Scenario: Workspace is cleaned after run completion
- **WHEN** пользователь с доступом к run открывает comments после завершения run и cleanup его workspace
- **THEN** комментарии загружаются без необходимости восстановить workspace или прочитать Git-файл

#### Scenario: Current line has different content
- **WHEN** текущая строка по тем же координатам отличается от сохранённого выделения
- **THEN** UI не показывает её как исходный фрагмент комментария и предоставляет исторический snippet

### Requirement: Deterministic ordering and idempotent comment creation

Чтение и сборка инструкции SHALL упорядочивать комментарии по created_at и id. Повтор успешно завершённой отправки с тем же actor/gate/client_request_id и тем же телом SHALL возвращать исходный результат без второй записи или повторного claim; тот же ключ с изменённым телом SHALL возвращать `409`. Проверка replay SHALL сохранять текущую проверку доступа к run и SHALL предшествовать проверке устаревшей slot version.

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

При окончательном REWORK backend SHALL детерминированно собрать instruction из общей инструкции assignee и всех inline-комментариев текущего gate в порядке created_at,id. Каждый comment block SHALL содержать repository alias, file path, diff side, диапазон, selected text и body. Для автоматического REWORK SHALL использоваться общая инструкция и keep/discard/session policy, сохранённые при initial REWORK; для прямого либо окончательного решения assignee SHALL использоваться явно переданные им параметры. Клиент SHALL NOT склеивать persisted comments в общий instruction повторно.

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

### Requirement: Finalization cannot omit an accepted comment

Сохранение комментария и начало окончательного применения gate verdict SHALL иметь согласованную границу. Комментарий, успешно принятый до этой границы, SHALL входить в итоговую rework instruction. Новый комментарий после начала окончательного применения SHALL получать `409` без сохранения, даже если клиент ещё видит открытую фазу; после завершения доступны только чтение и replay уже успешных запросов.

#### Scenario: Comment wins a race against rework
- **WHEN** комментарий зафиксирован до начала окончательного Rework
- **THEN** итоговая серверная инструкция содержит этот комментарий

#### Scenario: Rework starts before a concurrent comment
- **WHEN** окончательное применение Rework уже началось, а другой actor отправляет новый комментарий
- **THEN** комментарий отклоняется с `409` и не показывается как успешно сохранённый

### Requirement: Create and read comment API

Система SHALL предоставлять `GET /api/runtime/gates/{gateId}/review-comments` и `POST /api/runtime/gates/{gateId}/review-comments` со snake_case полями. POST SHALL принимать контекст комментария, client_request_id и, для reviewer, reviewer_role/expected_slot_version. GET SHALL работать по конкретному gate id без требования, чтобы он был current gate. Ответ POST SHALL содержать сохранённую запись, позволяющую перечитать актуальный slot state.

#### Scenario: Assignee comment has no reviewer role
- **WHEN** assignee создаёт комментарий без reviewer_role и expected_slot_version в открытой разрешённой фазе
- **THEN** система сохраняет assignee-комментарий без попытки reviewer claim

#### Scenario: Reviewer request includes slot version
- **WHEN** reviewer создаёт комментарий с актуальными reviewer_role и expected_slot_version
- **THEN** система проверяет этот слот, сохраняет комментарий и при необходимости занимает его

#### Scenario: Historical gate differs from current gate
- **WHEN** GET comments запрашивает закрытый gate, а run уже ожидает другой gate
- **THEN** возвращаются комментарии запрошенного gate без подмены текущим gate и без перенаправления
