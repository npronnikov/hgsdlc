# gate-review-comments Delta

## ADDED Requirements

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

## MODIFIED Requirements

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

### Requirement: Server composes the final rework instruction

При окончательном REWORK backend SHALL детерминированно собрать instruction из общей инструкции assignee и всех CODE/GENERAL-комментариев и ответов текущего gate в порядке created_at,id. CODE comment block SHALL содержать repository alias, file path, diff side, диапазон, selected text и body. GENERAL block SHALL содержать атрибутированный текст без выдуманного или null file-context. Все сообщения SHALL быть обозначены как цитируемый контекст обсуждения отдельно от управляющей инструкции assignee. Для автоматического REWORK SHALL использоваться общая инструкция и keep/discard/session policy, сохранённые при initial REWORK; для прямого либо окончательного решения assignee SHALL использоваться явно переданные им параметры. Клиент SHALL NOT склеивать persisted comments в общий instruction повторно.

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
