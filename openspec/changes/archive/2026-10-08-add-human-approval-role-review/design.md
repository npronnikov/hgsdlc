# Design

## Context

Мотивация и scope описаны в [proposal.md](proposal.md); требования — в [team-role-review-access](specs/team-role-review-access/spec.md), [human-approval-role-review](specs/human-approval-role-review/spec.md) и [gate-review-comments](specs/gate-review-comments/spec.md). Исходники: [HTML 06.10.2026](../../../docs/superpowers/specs/2026-10-06-human-approval-role-review-design.html) и [план 07.10.2026](../../../docs/superpowers/plans/2026-10-07-human-approval-role-review-implementation.md). Уточнение пользователя: общие права DEV/QA/SA равны TEAM_MEMBER в своей команде, assignee takeover сохраняется вне активного review.

Проверка текущего checkout выявила ограничения подхода:

- `Role`/`TeamRole`, `User` и `UserManagementService` вручную отображают командные роли в effective roles; добавления enum недостаточно.
- `FlowYamlParser` работает с JSON tree до typed модели. Это позволяет отличить отсутствующее поле от null и отвергнуть allowed_roles, несмотря на `additionalProperties: true`.
- `HumanApprovalNodeExecutor` открывает AWAITING_DECISION; `RunGateOrchestrationService` выводит assignee и PO gate mode из allowed_roles.
- `GateDecisionService` уже делает commit/revisit под `RunWorkflowLockService`, а `GateTxService`/`RunStateTxService` имеют проверки старого статуса. Его нельзя вызывать на каждом reviewer verdict.
- Workflow lock — `ReentrantLock` на run внутри одной JVM; DB optimistic versions дополнительно защищают состояние, но не внешние Git side effects между несколькими backend instances.
- `RuntimeQueryService` использует собственный open-status list и assignee-only inbox filter; `GitReviewService` отдельно проверяет allowed_roles при чтении кода.
- `useGateRun` требует current_gate и скрывает diff чужой assignee-роли; comments пока находятся в локальном `ReworkRequest[]` и собираются `composeReworkInstruction` на клиенте.
- Общий `IdempotencyService` резервирует запрос отдельно от supplier и удаляет marker после ошибки. Гейтам нужны атомарные command receipts, а финализации — durable intent, связанный с transition.
- `returnHumanTakeoverToGate` всегда восстанавливает AWAITING_DECISION; новый путь должен сохранять исходную initial/final фазу. `RunLifecycleService.cancelRun` сейчас не берёт workflow lock.

## Goals / Non-Goals

**Goals:**

- Сохранить один существующий исполнитель окончательных commit/revisit/transition и отдельные короткие транзакции reviewer-действий.
- Зафиксировать права, версии, lock order, command replay и recovery до кода, чтобы UI и backend использовали один persisted state.
- Предоставить read history без зависимости от current_gate, действующего пользователя автора либо существующего workspace.

**Non-Goals:**

- Реорганизация всей runtime/domain архитектуры и замена общей idempotency логики других API.
- Distributed workflow coordination, новый чат, специализации и compatibility старых approval run.
- Создание immutable копии всего незакоммиченного workspace для каждого комментария. Историческая достоверность обеспечивается сохранённым snippet и фактическим repository контекстом; это не обещание восстановить полный незакоммиченный diff по HEAD SHA.

## Decisions

### 1. Отдельные review services и существующий окончательный исполнитель

Ввести `ExecutionGateReviewUseCase`, `GateReviewService`, `GateReviewCommentService`, `GateReviewQueryService`, `GateReviewFinalizationService` и тонкие `GateReviewController`/`GateReviewRestMapper`. Review management не добавлять в крупный RuntimeController; существующие approve/request-rework URLs сохранить.

`GateDecisionService` получает внутренний `applyReviewOutcome(gateId, cycleId)` и общие private helpers окончательных Approve/Rework. SYSTEM aggregation допускается только после проверки полного persisted matching outcome, текущего gate/run и versions. Она сохраняет initiator отдельно от SYSTEM finalization actor и не выдаёт последнему reviewer assignee-права. Не подменять пользователя null/system-admin для обхода policy.

Альтернатива — отдельные commit/revisit implementations для reviewer outcomes — отклонена: они быстро разойдутся с существующими checkpoints, session policies, audit и transition preconditions.

### 2. Общие возможности и точные gate-роли

Добавить DEV/QA/SA в `Role` и `TeamRole`, mappings `User`/`UserManagementService`, frontend Role/TEAM_ROLES и admin filters/forms. Общие права проверять как capabilities командной группы `TEAM_MEMBER, DEV, QA, SA`; effective roles остаются точными enum значениями.

| Действие | DEV/QA/SA | PRODUCT_OWNER | ADMIN/FLOW_CONFIGURATOR |
| --- | --- | --- | --- |
| Каталог/run view в своей команде | Как TEAM_MEMBER | Существующее поведение | Существующий глобальный доступ |
| Create project/run console/settings/schedules | Как TEAM_MEMBER в своей команде | Существующие ограничения PO | Существующие operator права |
| Product UI launch | Нет | Да по существующему контракту | Да |
| Catalog edit/user management/benchmark | Как TEAM_MEMBER: нет | Существующие ограничения | Штатные полномочия каждой глобальной роли |
| Assignee decision | Точное совпадение с assignee | Точное совпадение | Override в разрешённой фазе |
| Reviewer claim | Точная требуемая роль | Точная требуемая роль | Глобальная роль сама права claim не даёт |

Проверка slot owner после claim — сохранённый user UUID плюс текущая активность/доступ. Username/role snapshots нужны истории. Изменение роли не передаёт слот другому пользователю.

Альтернатива — добавить TEAM_MEMBER в effective roles всех DEV/QA/SA — отклонена: тогда DEV сможет ошибочно решать gate с assignee TEAM_MEMBER.

### 3. YAML presence validation и immutable launch contract

На raw JSON tree human_approval явно отвергать allowed_roles при любом присутствии; проверять assignee/reviewers type/null/empty до model conversion. Case normalization выполнять до schema enum/unique checks. Semantic validator исключает effective assignee из reviewers. Ошибка включает node id, field и value. Оба frontend YAML пути сериализуют scalar assignee и array reviewers; human_input продолжает свой allowed_roles contract.

В `NodeModel` добавить `String assignee`, `List<String> reviewers`; runtime сохраняет effective assignee_role и configured reviewers из launch snapshot. Internal `human_approval_contract: "role_review_v1"` записать в `RunLaunchSnapshot` новых запусков и новый gate payload. Marker не является YAML-полем. Snapshot/gate без marker не читается через новый approval fallback; это важно для старого run, ещё не дошедшего до gate.

Альтернатива — определить новый run лишь по отсутствию allowed_roles — отклонена: старый flow без этого поля неотличим от нового простого gate с default TEAM_MEMBER.

### 4. Хранение трёх видов review данных

Liquibase создаёт таблицы/сущности по разделу 8 HTML:

| Хранилище | Основные данные и ограничения |
| --- | --- |
| `gate_review_cycles` | UUID, unique gate_id, initial verdict/payload, initiator UUID/username, IN_PROGRESS/COMPLETED_UNANIMOUS/RETURNED_TO_ASSIGNEE, timestamps, `@Version resource_version` |
| `gate_review_slots` | UUID/review_cycle_id FK, snapshot reviewer_role, owner UUID/username, PENDING/IN_PROGRESS/APPROVED/REWORK_REQUESTED, decision_comment, timestamps/version, unique(review_cycle_id,reviewer_role) |
| `gate_review_comments` | UUID/gate/cycle, author snapshots, repository_alias/path/side/SHA/range/snippet/body/time/request UUID; index(gate_id,created_at,id); unique(gate_id,author_user_id,client_request_id) |

`gate_instances.assignee_role` уже существует; новая колонка не нужна. В GateStatus добавить три открытые approval-фазы; TAKEOVER_IN_PROGRESS сохранить для согласованного assignee сценария. Пользовательские FK не должны cascade-delete snapshots истории. Gate/run purge удаляет dependents в правильном порядке либо через ограниченный каскад gate→review; workspace cleanup ничего из этих таблиц не удаляет.

Альтернатива — хранить изменяемый массив всех review данных в gate payload — отклонена: общий JSON усложняет независимые claims, уникальность ролей и стабильную выборку комментариев.

### 5. Фазы и сохранение takeover происхождения

```text
AWAITING_ASSIGNEE_DECISION
  +-- direct APPROVE/REWORK ------------> closed gate
  +-- start review --------------------> REVIEW_IN_PROGRESS
                                          +-- all match ---> closed gate
                                          +-- disagreement -> AWAITING_FINAL_ASSIGNEE_DECISION
                                                                 +-- final APPROVE/REWORK -> closed gate
```

Takeover доступен только assignee/operator из initial/final фаз и сохраняет `takeover.origin_approval_phase` в gate payload. Return-to-gate восстанавливает эту фазу вместо AWAITING_DECISION. Completion with approval продолжает штатный on_approve, сохраняя cycle/comments; второй cycle после final return запрещён unique gate/cycle и фазовой policy. В активном review takeover запрещён и в service, и в UI.

Альтернатива — возвращать takeover всегда в initial phase — отклонена: она открыла бы повторное ревью gate после расхождения.

### 6. Координация коротких mutations и финализации

Общая DB граница для lifecycle операций — gate row guard. Для комментария gate читается под shared guard, затем обновляется только конкретный slot/CAS и вставляется comment. Для reviewer verdict gate берётся под exclusive guard, затем cycle lock, затем slot; запись immutable verdict, completeness/outcome и receipt коммитятся вместе. Проверка role/ownership/version повторяется в этой транзакции.

Lock order: DB gate → cycle → slot; для shared comment — gate → slot. Финализация/cancel сначала берут workflow run lock, затем gate → cycle в короткой DB-транзакции. Reviewer transaction никогда не ждёт workflow lock, удерживая DB locks. Отдельные roles имеют независимые slots и slot versions; краткая сериализация aggregation не превращает review в последовательное назначение ролей.

При расхождении cycle+gate atomically становятся RETURNED_TO_ASSIGNEE/AWAITING_FINAL_ASSIGNEE_DECISION. При совпадении сохраняется COMPLETED_UNANIMOUS, а фактическое окончательное применение вызывается после commit. Финальные решения с одинаковой expected_cycle_version могут дать одному `409`; UI не повторяет их с новой version без явного действия.

Альтернатива — удерживать cycle lock во время Git commit/revisit — отклонена: долгий I/O задерживал бы другие операции и создавал lock-order races.

### 7. Durable command receipts и граница комментариев

`GateReviewRequestReceiptService` использует существующий `IdempotencyRepository`/`idempotency_keys` с отдельным scope операции, gate UUID и actor UUID (строка scope не длиннее существующего лимита 128). Request hash охватывает исходное тело, включая expected versions. Review state mutations и completed immutable application-result receipt пишутся одной DB-транзакцией; payload serialization failure откатывает всю mutation. Concurrent unique violation разрешать вне rollback-only транзакции: перечитать сохранённый receipt в новой транзакции либо вернуть in-progress `409`.

Для reviewer commands exact completed replay возвращается до проверки stale version и immutable slot status, после проверки текущего доступа. Другой payload с тем же key — `409`. Client_request_id — UUID; присланный Idempotency-Key совпадает с ним. Direct approve/rework сохраняют API body и получают key через header. Общий REST IdempotencyAspect для остальных endpoints не менять.

Для окончательных Approve/Rework перед Git/revisit выполнить отдельную короткую reservation transaction под run workflow lock и exclusive gate guard. Она сохраняет finalization intent в gate payload и pending receipt: operation/key/hash, actor snapshots, outcome, original phase, зафиксированные rework parameters/собранную instruction и список включённых comment ids. Для automated outcome key детерминирован от cycle id. Reservation проверяет versions, затем увеличивает gate version; дальнейший общий executor использует полученную internal version. При активном intent permissions не допускают новых comments/decisions/takeover.

Comment-first транзакция попадает в instruction snapshot; finalization-first возвращает новому comment `409` без записи. Это устраняет окно между сборкой инструкции и фактическим закрытием. API history/replay остаются доступными.

Окончательная transition transaction дополняет receipt immutable результатом вместе с gate/node/run/audit update; Rework передаёт receipt context через `RevisitOrchestrationService` в `RunStateTxService.commitGateReworkTransition`. Pending intent не удаляется после ошибки внешнего I/O. Он содержит входные данные, необходимые для retry/recovery, а UI видит, что операция применения ещё не завершилась.

Альтернатива — только завершить REST receipt после возврата controller — отклонена: сбой после DB transition оставил бы успешную mutation без replay результата.

### 8. Recovery и границы однократности

`GateReviewFinalizationService` ищет COMPLETED_UNANIMOUS cycles с ещё открытым gate и незавершённые direct/final intents. Использует тот же guarded executor, что обычный запрос. Добавить этот проход в startup/runtime recovery после разрешения существующих run состояний; после исправимой ошибки возможность повторить сохранённый intent не требует нового reviewer решения. Closed/cancelled gate не исполняется повторно; отмена сериализуется с финализацией через тот же workflow lock и DB guard.

Перед началом внешнего действия повторно проверить run/current node/workspace/versions и уже применённый transition. Persisted verdict/outcome/receipt не теряются при ошибке финализации. Применённый DB transition не повторяется.

DB и Git не являются общей транзакцией. Single-instance run lock исключает одновременное исполнение в одной JVM; авария после Git до DB требует reconciliation уже выполненного side effect, а не слепого второго применения. Для Approve фиксировать/распознавать repository commit результаты в existing checkpoint/audit path; для Rework retry должен сверять целевой checkpoint и сохранённый intent. Fault tests до/после Git и до/после transition обязательны. Distributed exactly-once не заявляется и не входит в данный change.

Альтернатива — снова вызвать reviewer-decision после сбоя — отклонена: финальный reviewer verdict уже immutable, а первоначальная response version может быть устаревшей.

### 9. API и читаемая история

Новые URLs/поля описаны в specs. `GET /review` является источником конкретного gate: gate/run id, phase, gate/cycle/slot versions, initial verdict/payload/initiator, slots, final decision, permissions и comment_summary. Read history не требует active workspace или совпадения с current_gate. GateReviewQueryService использует policy predicates общие с mutation services; permissions включают can_approve/can_rework/can_start_review/can_comment/can_review_decide и assignee takeover capability.

Reviewer-decision response фиксирует результат конкретного решения; актуальный общий state перечитывается GET, поэтому replay не подменяет исходный ответ поздним состоянием. Только actual final transition вызывает dispatch process step; start/comment/промежуточный verdict не dispatch.

`GitReviewService` view policy для нового approval следует run view, без старого assignee-role фильтра. Write code и assistant mutation paths отдельно проверяются, чтобы reviewer view не дал code edit/takeover. Historical comments не вызывают load diff для прочтения.

### 10. Контекст diff и серверная instruction

Расширить `GateDiffResult`/REST и code adapter metadata: repository_alias, file_path, diff_side, base_sha/head_sha. `DiffViewer` читает selection/model стороны, где возник event; форма фиксирует контекст при открытии. Backend проверяет repository принадлежность run, относительный путь, допустимую сторону, положительные line/column и end>=start; author/time не доверяются клиенту.

Фактические base/head SHA идентифицируют repository revisions. Незакоммиченный текст идентифицируется сохранённым snippet, не выдаётся за содержимое head_sha. Для decoration/jump сравнивается полный контекст; если точный diff не доступен, показывается историческая карточка со snippet. Полный immutable workspace snapshot не требуется согласованным источником и не добавляется.

`GateReviewInstructionBuilder` получает общую instruction и все comments конкретного gate в created_at,id order, включая comments до cycle. Формат каждого блока одинаков для всех actor: repository/path/side/range/snippet/body. Reviewer decision_comment хранится отдельно. Auto REWORK берёт initial policy, final/direct REWORK — explicit final policy; Approve сохраняет history без передачи комментариев как rework.

Альтернатива — продолжить composeReworkInstruction на клиенте — отклонена: результат зависел бы от загрузки комментариев и повторно включал бы persisted данные.

### 11. Frontend и runtime surfaces

`useGateReview`/`useGateReviewComments` отделяют persisted state от drafts; `GateReviewPanel`, comments list/modal расширяют существующий GatePanel. Чтение по gate id заменяет current_gate-only redirect для нового approval. Review polling использует существующие frontend patterns и cleanup при unmount; `409` перечитывает state и сохраняет draft, без скрытого изменения key/version.

Убрать локальные ReworkRequest/remove/edit/compose callbacks из нового approval path, сохранив необходимый human_input путь. Состояние кнопок следует server permissions. OnResolved вызывается после actual собственного финального перехода; чужое закрытие переводит выбранную страницу в read-only историю.

Обновить все open gate status lists: query/current/inbox, RunStateTx cancellation/recovery, frontend routes/list и assistant gate rows. Inbox показывает pending slot exact role или owned unfinished slot UUID. Для human_approval REQUIRE_PO_GATES_ONLY проверяет effective assignee PRODUCT_OWNER; SKIP_ALL_GATES создаёт no cycle/slots. Human_input mode semantics сохраняются. BenchDispatchJob адаптирует новый initial status без устранения его system/manual policy. RunCleanupTxService очищает dependents при purge, но workspace jobs не стирают историю.

## Risks / Trade-offs

- [Reviewer owner уволен/потерял доступ] → слот не передаётся согласно scope; после cycle возможно штатное управление run, включая cancellation. Нового административного takeover слота нет.
- [Shared gate guard не одинаково реализован H2/Postgres] → H2 tests проверяют поведение и rollback, lock/CAS семантика отдельно проверяется на deployment СУБД при релизе; одно не выдаётся за доказательство другого.
- [Finalization intent блокирует новую запись после ошибки] → сохранённый intent и recovery доступны, draft не теряется; нельзя молча разблокировать старый intent и изменить уже собранную instruction.
- [Git изменён до DB failure] → checkpoint/outcome reconciliation и fault injection; один idempotency key не является доказательством внешнего exactly-once.
- [Common cycle version даёт conflict разным ролям] → slot comments независимы, verdict conflict объясняется UI; явный повтор после refresh без изменения сохранённого решения другого slot.
- [Смена роли владельца] → exact роль нужна для claim; ownership по UUID плюс текущие access/enabled checks, snapshots не переписываются.
- [Исторический diff не восстановим по SHA для uncommitted файла] → показывать сохранённый snippet без ложной привязки к текущему коду.
- [Старые flow/run несовместимы] → coordinated rollout и явный marker, без автоматической конверсии данных.

## Migration Plan

1. До rollout владельцы вручную обновляют allowed_roles → assignee и reviewers в human_approval, валидируют и публикуют новую версию. Старые active run завершают/отменяют до включения новой runtime модели.
2. Применить additive Liquibase migration с новым доступным номером (на момент плана следующий — 103); не редактировать применённые changesets и не создавать заново assignee_role.
3. Выпустить согласованные backend/frontend artifacts. Проверить новым flow простой gate, optional review, comments reload/closed history, PO mode и операторский final override.
4. После smoke зафиксировать evidence; затем оформить обычный merge/release workflow. Создание planning artifacts не разрешает deployment, отмену живых run или внешнюю миграцию.
5. Rollback выполнять до появления новых-format run либо после их остановки с сохранением данных. Старый backend не умеет читать новые статусы; новых run не пытаться продолжить старым кодом. Additive review tables не удалять как автоматическую часть отката приложения.

## Verification Strategy

- Требования трёх specs переводятся в focused service tests, H2 persistence/concurrency tests и MockMvc API tests; гонки синхронизируются barriers/latches вместо sleep.
- Fault tests на finalize/comment/cancel/replay отдельно проверяют snapshots, receipts, один transition и recovery без нового reviewer action.
- Frontend tests проверяют exact serialization/permissions, все phases, сохранение drafts и BASE/HEAD/multirepo/history. Сохраняются существующие flow version и assistant gate E2E contracts.
- Перед PR: полный `./gradlew test`, полный `npm test`, `npm run typecheck`, `npm run build`, `git diff --check`, UI screenshots/recordings. Прогоны и неподтверждённые live/СУБД гарантии перечислять в evidence отдельно.
