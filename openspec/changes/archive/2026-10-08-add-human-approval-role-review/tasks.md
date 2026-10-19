# Tasks

Основание: [proposal](proposal.md), [design](design.md), спеки [доступа](specs/team-role-review-access/spec.md), [review lifecycle](specs/human-approval-role-review/spec.md), [комментариев](specs/gate-review-comments/spec.md) и [исходный план](../../../docs/superpowers/plans/2026-10-07-human-approval-role-review-implementation.md). Решения о правах DEV/QA/SA и takeover согласованы пользователем 07.10.2026; уточнения этого change имеют приоритет над открытыми вопросами исходного плана.

Порядок групп соответствует зависимостям реализации. Backend-пути ниже относительны `backend/src/main/java/ru/hgd/sdlc/`, frontend-пути — `frontend/src/`; названия новых классов обозначают предлагаемые файлы. Для каждого изменения сначала закрепить ожидаемое поведение подходящими тестами, затем реализовать и выполнить указанную проверку. Все флажки остаются открытыми до реализации и получения фактического evidence.

## 1. Командные роли и точный gate-доступ

- [x] 1.1 Добавить DEV/QA/SA в `domain/auth/{Role,TeamRole}.java`, сохранить PRODUCT_OWNER и одну роль/команду; обновить mapping в `User` и `UserManagementService`; проверка: `UserManagementControllerTest` покрывает create/update новых ролей и отказ некорректному сочетанию ролей.
- [x] 1.2 В `AuthorizationService` дать DEV/QA/SA общие TEAM_MEMBER-возможности внутри своей команды, сохранив запреты управления пользователями, catalog edit, benchmark и операторские ограничения; проверка: `AuthorizationServiceTest` проверяет матрицу всех пяти командных ролей, чужую команду и глобальные роли.
- [x] 1.3 Обновить `shared/auth/AuthContext.tsx`, `shared/rbac/roleModel.ts`, `app/routes.tsx` и формы `domains/project/users`, не вводя специализации; проверка: `roleModel.test.ts` и tests форм подтверждают роли, маршруты и отсутствие новых операторских прав.
- [x] 1.4 Добавить `application/execution/support/GateReviewPolicyService` с точной assignee/reviewer ролью, UUID владельца и текущим active team access; проверка: policy tests различают DEV и TEAM_MEMBER, operator assignee override, отсутствие operator reviewer override, смену login/роли, disabled и перевод владельца в другую команду.

## 2. YAML-контракт и редактор flow

- [x] 2.1 Заменить approval `allowed_roles` на scalar `assignee` и optional `reviewers` в `FlowYamlParser`, `FlowValidator`, node models и JSON schemas; проверка: `FlowYamlParserRoleReviewTest` и `FlowValidatorTest` покрывают default TEAM_MEMBER, пять ролей, нормализацию регистра, duplicates, empty list, assignee в reviewers и глобальные роли.
- [x] 2.2 Проверять присутствие старого `allowed_roles` в raw YAML до mapping, включая null/пустой массив; возвращать node/field/value ошибку без conversion/fallback; проверка: parser/schema tests отвергают все старые approval формы и сохраняют valid `human_input.allowed_roles`.
- [x] 2.3 Обновить `domains/runtime/lib/{types.ts,flowSerializer.ts}`, `flow-editor/model/flowModel.ts`, hooks и `NodeBasicFields.tsx` для scalar/list; проверка: serializer/editor tests подтверждают YAML round-trip, default и ошибки, а загрузка старого approval не удаляет поле молча.
- [x] 2.4 Обновить только актуальные approval YAML fixtures/примеры для нового контракта; проверка: targeted flow tests проходят, поиск старого поля отличает human_input и исторические материалы от поддерживаемых approval примеров.

## 3. Persistence cycles, slots и comments

- [x] 3.1 Добавить следующую свободную Liquibase migration, начиная с проверки номера 103, и подключить master: `gate_review_cycles`, `gate_review_slots`, `gate_review_comments`, FK, unique gate/cycle, unique cycle/role, unique comment request и stable-order index; проверка: `GateReviewPersistenceTest` и `RuntimeLifecycleMigrationTest` проходят на чистой и обновляемой H2 schema, существующая `assignee_role` не создаётся повторно.
- [x] 3.2 Создать entities/enums в `domain/execution`, версии cycle/slot через `@Version`, UUID ownership и immutable author/context snapshots; проверка: persistence tests читают все поля после reload, включая SHA/snippet и историю после изменения/удаления пользователя.
- [x] 3.3 Добавить application persistence ports и JPA adapters для cycles/slots/comments, conditional slot claim, gate/cycle guards и чтение comments по `created_at,id`; проверка: H2 tests подтверждают rollback, version conflict, stable ordering и unique constraints.
- [x] 3.4 Добавить новые approval phases в `GateStatus`, сохранив human_input состояния, и определить delete order comments → slots → cycles → gates для purge; проверка: lifecycle migration/purge tests не оставляют orphan records и не удаляют историю при workspace cleanup.

## 4. Окончательные решения и assignee takeover

- [x] 4.1 В `RunLaunchSnapshot`/launch path сохранить marker `human_approval_contract: role_review_v1`, а `HumanApprovalNodeExecutor` открывать новую initial phase по snapshot assignee/reviewers; проверка: executor tests покрывают default, live flow republish и отказ старому snapshot без marker, включая run, ещё не достигший gate.
- [x] 4.2 Обновить approval phase predicates в `GateTxService`, `RunStateTxService`, orchestration, payload/step-summary builders и schema; проверка: `GateTxServiceApprovalTest`, `HumanApprovalNodeExecutorTest` и `RuntimeGateDecisionServiceTest` подтверждают новые фазы и human_input regression.
- [x] 4.3 Выделить в `GateDecisionService` общий executor прямого и проверенного `applyReviewOutcome(gateId,cycleId)` без обхода policy через null actor; сохранить commit/revisit и audit SYSTEM вместе с initial actor; проверка: decision/policy/approve-commit tests подтверждают current node/workspace/version preconditions, отсутствие cycle у direct решения и запрет direct решения в review.
- [x] 4.4 В `HumanTakeoverService` и `RunStateTxService` разрешить прежний assignee/operator takeover только из initial/final phase; сохранить `takeover.origin_approval_phase`, восстановить её при return и сохранить историю при completion with approval; проверка: `RunStateTxServiceTakeoverCompletionTest` и service tests покрывают обе origin phases, запрет во время review и невозможность второго cycle после final return.

## 5. Немедленные комментарии и server-side instruction

- [x] 5.1 Добавить `CreateGateReviewCommentCommand` и `GateReviewCommentService`: assignee comments в трёх открытых фазах, reviewer claim+insert в одной транзакции по slot version; проверка: `GateReviewCommentServiceTest` покрывает первый/следующий комментарий, foreign owner/role/team, final slot/gate и rollback insert без оставшегося claim.
- [x] 5.2 Валидировать repository alias, repo-relative path, BASE/HEAD, реальные base/head SHA, range, snippet и body, заполнять author/time на сервере; проверка: comment tests отвергают неверный контекст и сохраняют historical snippet независимо от существования файла/workspace.
- [x] 5.3 Провести repository/side/SHA metadata через `GateDiffResult`, `GitReviewService` и REST mapper; проверка: diff/API tests различают одинаковые paths в двух repositories и обе стороны diff, а uncommitted snippet сохраняется без обещания восстановить его из HEAD SHA.
- [x] 5.4 Добавить `GateReviewRequestReceiptService` поверх существующего idempotency persistence port с mutation+receipt в одной транзакции и обработкой unique-conflict вне rollback-only transaction; проверка: same key/body replay возвращает исходный comment до stale-version проверки, changed body даёт 409, lost response и final slot не создают duplicate, текущий доступ проверяется и при replay.
- [x] 5.5 Добавить `GateReviewInstructionBuilder`: general instruction плюс все comments gate в `created_at,id` с repository/path/side/range/snippet/body; использовать его в общем Rework executor; проверка: builder/decision tests включают pre-cycle comments, различают initial сохранённые и final явные keep/discard/session policies, не подмешивают reviewer `decision_comment` и не применяют comments при Approve.

## 6. Начало единственного review cycle

- [x] 6.1 Добавить `StartGateReviewCommand`, review result types и `GateReviewService.startReview`; сохранять initial actor/verdict/comment/rework policies и PENDING slots из launch snapshot вместе с gate phase и receipt; проверка: `GateReviewServiceTest` покрывает APPROVE/REWORK, operator override, отсутствие reviewers и неизменность slots при republish.
- [x] 6.2 Переиспользовать validation initial Rework до записи cycle без Git/revisit/dispatch; проверка: start tests показывают rollback всего start при invalid policies, wrong phase/version и отсутствие внешнего исполнения при успешном start.
- [x] 6.3 Запретить второй cycle на gate через phase policy и unique constraint, вернуть исходный successful response при replay; проверка: concurrent start/retry tests дают один cycle со всеми slots, другой request после start/final return получает 409, изменённое тело того же key получает 409.

## 7. Reviewer verdicts, агрегация и устойчивое применение outcome

- [x] 7.1 Добавить reviewer-decision command и atomic owner claim/verdict через `GateReviewService`; reviewer REWORK не принимает assignee rework policies; проверка: `GateReviewServiceTest` подтверждает первый verdict без comment, UUID ownership, immutable verdict, окончательно закрытый slot и отсутствие release/reassign endpoints.
- [x] 7.2 Реализовать aggregation после каждого verdict: ждать все slots, сравнить каждый с initial verdict, atomically сохранить COMPLETED_UNANIMOUS либо RETURNED_TO_ASSIGNEE/final gate phase; проверка: `GateReviewAggregationTest` покрывает оба initial verdict, все совпадающие, все противоположные, mixed и раннее несогласие без преждевременного возврата.
- [x] 7.3 Закрепить порядок DB guards gate → cycle → slot и отдельные versions; сериализовать verdict aggregation, сохранять независимость role comments; проверка: barrier-based `GateReviewConcurrencyTest` покрывает двух QA за один slot, comments DEV/QA, два последних verdict с одной cycle version и отсутствие orphan writes/deadlock; проигравший получает 409.
- [x] 7.4 Добавить `GateReviewFinalizationService`: под workflow lock и exclusive gate guard резервировать durable intent/pending receipt с actor, outcome, policies, frozen instruction и included comment ids, затем вызвать общий executor; проверка: `GateReviewFinalizationTest` подтверждает internal gate version, запрет новых mutations при intent, deterministic auto key и одно применение transition.
- [x] 7.5 Закрепить границу comments/finalization: accepted comment до reservation включён, после reservation новый comment получает 409, replay принятого comment доступен; проверка: две barrier races comment-first и finalization-first подтверждают включение каждого успешного save в Rework и отсутствие незамеченных comments.
- [x] 7.6 Связать завершение receipt с финальной transition transaction, в том числе через `RevisitOrchestrationService` → `RunStateTxService.commitGateReworkTransition`; проверка: fault injection после reservation, Git/revisit и вокруг DB commit не создаёт второй audit/transition, pending intent не стирается при исправимой ошибке.
- [x] 7.7 Включить recovery persisted unanimous cycle и pending direct/final intents в `RuntimeRecoveryInitializer` и существующий recovery path; согласовать cancel с тем же workflow lock/DB guard; проверка: finalization/runtime tests восстанавливают результат без новых reviewer votes, не применяют closed/cancelled gate, проверяют cancel race и reconciliation существующего commit/checkpoint после сбоя; отдельно записать предел single-JVM/Git+DB атомарности.

## 8. REST API, versions и history

- [x] 8.1 Добавить `ExecutionGateReviewUseCase`, `GateReviewController`, mapper и `GateReviewQueryService` для GET review, POST start-review/review-decision и GET/POST review-comments; проверка: `GateReviewControllerTest`/`RuntimeApiContractTest` подтверждают snake_case DTO, phase/versions/slots/initial/final state, permissions и comment summary.
- [x] 8.2 Закрепить 400/403/404/409, UUID `client_request_id` и соответствие optional `Idempotency-Key`; сохранить direct approve/request-rework bodies и их receipt header; проверка: MockMVC tests проверяют malformed body/role, cross-team policy, чужого owner, stale versions, mismatched key, replay исходного response и отсутствие implicit retry.
- [x] 8.3 Применить одинаковые policy predicates к server permissions и mutations, разрешить read selected closed/non-current gate всем run viewers без workspace, разрешить reviewer diff view при запрете code/assistant mutations; проверка: query/controller/authz tests проверяют QA на PO gate, исторические reads и отсутствие прав write/takeover от права просмотра.
- [x] 8.4 Dispatch продолжение run только после actual final transition; start/comment/промежуточный verdict возвращают review state без dispatch; проверка: controller/orchestration tests считают вызовы dispatch, commit и revisit для direct, unanimous и disagreement paths.

## 9. Runtime inbox, launch modes, benchmark и cleanup

- [x] 9.1 Обновить backend открытые gate predicates и role-aware inbox: initial/final assignee tasks, review candidates по exact reviewer role и owned slot по UUID; проверка: runtime query tests показывают QA task в своей команде, owner после смены роли и отсутствие задач чужой команды/занятого slot.
- [x] 9.2 Сохранить PO launch semantics по effective assignee, skip_all без cycle, scheduled launch без назначения конкретного пользователя и существующую benchmark policy; проверка: `RuntimeRegressionFlowTest`, `BenchDispatchJobTest`, `BenchDispatchRuntimeIntegrationTest` и `BenchGatePolicyServiceTest` охватывают все новые approval phases.
- [x] 9.3 Обновить `domains/runtime/inbox`, `run-console/ui/RunListView.tsx`, `shared/lib/runRoutes.ts`, `domains/assistant/hooks/useRunGateRows.ts` и runtime status consumers; проверка: frontend inbox/routes/status tests отображают initial/review/final gate и сохраняют human_input поведение.
- [x] 9.4 Применить child-delete order в `RunCleanupTxService`, отделить `RunWorkspaceCleanupService` от истории; проверка: lifecycle integration tests читают comments/cycle после workspace cleanup и удаляют все связанные записи при purge без FK failure.

## 10. Frontend состояния и решения review

- [x] 10.1 Добавить gate `model/reviewTypes.ts`, API methods, `useGateReview` и `GateReviewPanel`; провести gate/cycle/slot versions и stable request UUID; проверка: `gateReviewApi.test.ts` и `useGateReview.test.tsx` подтверждают DTO, transport replay, polling и explicit refresh при 409 без автоматической пересылки verdict.
- [x] 10.2 В `GatePanel`, action rail и Rework panel сохранить direct Approve/Rework, добавить optional start-review с initial APPROVE/REWORK только при configured reviewers и server permission; проверка: `HumanGatePanel.actions.test.tsx` и `GateReviewPanel.test.tsx` показывают соответствующие кнопки без отдельного claim и без второго start после return.
- [x] 10.3 Отобразить initial verdict/policies, role slot cards и доступные reviewer comment/Approve/Rework, assignee observation, окончательные assignee действия и read-only closed history; проверка: panel tests различают всех actors/phases и скрывают takeover во время review, сохраняя его в initial/final фазах.
- [x] 10.4 Загружать по выбранному gate_id, сохранять набранные drafts при refresh/conflict, вызывать `onResolved` только после собственного actual final transition; проверка: hooks/panel tests покрывают non-current/closed gate, start без redirect, remote finalization и 409 с сохранённым draft.
- [x] 10.5 Обновить RU/EN localization review phases, slot status, errors и controls; проверка: component tests не показывают raw translation keys и frontend typecheck проходит.

## 11. Inline UI и устойчивый контекст diff

- [x] 11.1 Добавить `useGateReviewComments`, `GateReviewComments` и `GateReviewCommentModal`, читать persisted list и сохранять comment сразу с ожиданием server id; проверка: hooks/component tests подтверждают reload, first-comment claim, no duplicates при replay, draft при save failure и read-only final slot/gate.
- [x] 11.2 В `domains/runtime/code/{model/types.ts,api/gateCodeDataSource.ts,ui/DiffViewer.tsx,ui/CodeChangesWorkbench.tsx}` передавать repository/path/side/SHA/range/snippet от правильного Monaco model; проверка: diff/data-source tests покрывают BASE и HEAD, два repositories с одинаковым path и разные snippets.
- [x] 11.3 Фиксировать selection context при открытии modal, не заменять его сменившимся selected file; decoration/jump разрешать только при совпадении полного контекста; проверка: comment UI tests покрывают переключение файла при вводе, rename/delete/revision change и исторический snippet после workspace cleanup.
- [x] 11.4 Удалить локальные `ReworkRequest[]`, edit/remove callbacks и client `composeReworkInstruction` из нового approval path, отправлять general instruction отдельно от comments; сохранить нужный human_input path; проверка: `HumanGatePanel.rework.test.tsx` и shared component tests подтверждают однократную server сборку и human_input regression.

## 12. Приёмка, документация и rollout

- [x] 12.1 Добавить `GateRoleReviewRuntimeIntegrationTest` для manual/scheduled, direct решений, обоих review starts, unanimous/mixed, final Rework с policies/comments, нового gate на on_rework, history и cancel/cleanup/purge; проверка: targeted integration suite проходит и сопоставлен всем строкам раздела 13 исходного HTML и сценариям трёх delta specs.
- [x] 12.2 Обновить `docs/agent/create-flow-instruction.md`, RU/EN product gate-processing/run-launch docs и актуальные YAML примеры; regenerated `docs/index.html` получать штатным генератором; проверка: документация объясняет точные роли/права, takeover phases, server comments и breaking contract без старой модели специализаций.
- [x] 12.3 Подготовить rollout/rollback runbook: ручное обновление flow, завершение/отмена старых run владельцами, additive migration, согласованные backend/frontend, smoke и ограничения rollback; проверка: runbook соответствует design и не предполагает automated conversion/удаление истории, выполнение live операций оформляется отдельно.
- [x] 12.4 Запустить `cd backend && ./gradlew test`, `cd frontend && npm test`, `cd frontend && npm run typecheck`, `cd frontend && npm run build` и `git diff --check`; проверка: сохранить итоговые результаты и устранить относящиеся к change failures, не объявляя непроверенные live SCM/Postgres/browser сценарии пройденными.
- [x] 12.5 Сохранить UI screenshots/recording initial/review/final/closed и проигравшего QA, concurrency/recovery evidence и фактические ограничения в validation report; проверка: evidence связывает каждый acceptance scenario с тестом/наблюдением, PR содержит проблему, изменения и реальные проверки.
- [x] 12.6 Сверить реализованное поведение с proposal/design/specs/tasks и выполнить `openspec validate add-human-approval-role-review --strict --no-interactive`; проверка: validation успешна, checklist отмечен только по факту, application/spec расхождения устранены перед последующим sync/archive по отдельному запросу.
