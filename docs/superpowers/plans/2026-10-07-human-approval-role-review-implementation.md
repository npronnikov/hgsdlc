# Human approval role review — Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Реализовать human approval с assignee-ролью, одним добровольным циклом параллельного ролевого ревью и немедленно сохраняемыми inline-комментариями.

**Architecture:** Существующие `GateDecisionService`, `GateApproveCommitService`, `RunStateTxService` и `RevisitOrchestrationService` остаются единственным путём окончательного Approve/Rework. Новые application-сервисы управляют циклом, захватом слотов и комментариями через persistence-порты; REST остаётся тонким. Frontend отображает серверные фазы и permissions, хранит локально только незавершённые формы.

**Tech Stack:** Java 21, Spring Boot, JPA, Liquibase, JUnit 5/Mockito/H2; React 18, TypeScript, Ant Design, Monaco, Vitest.

**Spec:** [Согласованный дизайн от 06.10.2026](../specs/2026-10-06-human-approval-role-review-design.html). Это точная копия `C:\Users\ivano\Downloads\2026-10-06-human-approval-role-review-design.html`.

**Основание проверки:** checkout `feature/multiapproval`, HEAD `c4522739`, 07.10.2026. План составлен по текущим исходникам; реализация и запуск функциональных тестов в рамках подготовки плана не выполнялись.

## Global Constraints

- Источник требований — HTML от 06.10.2026. `docs/plans/human-approval-plan.html` описывает предыдущую, заменённую модель и не используется для реализации этой функции.
- «Специализации не вводятся»; у командного пользователя одна роль и одна команда. `PRODUCT_OWNER` сохраняется; добавляются `DEV`, `QA`, `SA`.
- «assignee — роль, а не закреплённый человек»; отсутствие `assignee` означает `TEAM_MEMBER`. YAML принимает только пять командных ролей.
- `reviewers` необязателен; если указан — непустой массив уникальных ролей без эффективной assignee-роли. Регистр нормализуется до проверки дублей.
- «Обратной совместимости нет»: `allowed_roles` у `human_approval` отвергается даже при `null`/пустом массиве. Старые flow, gate, snapshots и локальные inline-запросы не преобразуются и не читаются через fallback.
- Не более одного review cycle на конкретный `gate_id`. Возврат по `on_rework` может создать новый gate instance; это не повторный цикл закрытого gate.
- Первый комментарий либо решение атомарно и необратимо захватывает слот. Финальный reviewer-вердикт неизменяем; освобождения, переназначения и takeover слота нет.
- Агрегация ждёт все слоты. Автозакрытие возможно только при совпадении каждого reviewer-вердикта с `initial_verdict`; иначе окончательное решение принимает assignee/operator.
- Во время `REVIEW_IN_PROGRESS` assignee/operator может комментировать, но не выполнять прямой Approve/Rework. Reviewer имеет только комментарии и Approve/Rework.
- После закрытия gate решения и комментарии доступны read-only всем пользователям с доступом к run. Комментарии неизменяемы; треды, ответы и resolve вне scope.
- Итоговую rework instruction собирает backend из общей инструкции и **всех комментариев gate**, упорядоченных по `created_at, id`, с repository/path/side/range/snippet.
- `ADMIN`/`FLOW_CONFIGURATOR` обходят только ограничение assignee-роли; reviewer-права определяются командой и принадлежностью слоту.
- Существующий `human_input` — отдельный контракт. Его `allowed_roles`, input validation и переходы не удаляются при замене human approval.
- Тесты БД используют H2 по правилам репозитория. Коммиты реализации — атомарные Conventional Commits; full backend suite обязателен перед PR.

## Review Focus

1. Одновременные QA-запросы: один владелец и один комментарий/вердикт; проигравший получает `409`, побочные записи откатываются. Проверяют задачи 5 и 7.
2. Последние reviewer-решения, повтор HTTP и сбой автозакрытия: outcome не теряется, commit/revisit/transition не запускаются второй раз. Проверяют задачи 7 и 8.
3. Пользователь сменил роль, логин, команду или стал disabled после захвата: владелец определяется стабильным user id; новая роль не отнимает слот, но текущий доступ к run и активность всё равно обязательны. Проверяют задачи 1 и 5.
4. Файл переименован, удалён, workspace очищен или run завершён: чтение сохранённых комментариев не зависит от наличия файла; diff старой версии не подменяется новым. Проверяют задачи 5 и 11.
5. Старый YAML, `null`, смешанный регистр и новый PO gate mode: ошибки явные, дубли после нормализации отклоняются, product launch не пропускает assignee `PRODUCT_OWNER`. Проверяют задачи 2 и 9.

## Проверенные точки интеграции

| Область | Текущее поведение и последствия |
| --- | --- |
| `domain/auth/{Role,TeamRole,User}.java`, `UserManagementService` | Два enum и ручное сопоставление командных ролей с effective roles. Добавления enum недостаточно: нужно обновить отображение и валидацию назначений. |
| `FlowYamlParser`, `FlowValidator`, `NodeModel`, node schema | Сначала читается JSON tree и проверяется schema, затем создаётся модель. `additionalProperties: true` сейчас позволяет игнорировать новое/старое поле; нужен явный запрет `allowed_roles` для approval и различение отсутствия поля с `null`. |
| `HumanApprovalNodeExecutor`, `RunGateOrchestrationService` | Approval создаётся с `AWAITING_DECISION`, assignee выбирается из первого `allowed_roles`; PO mode также использует `allowed_roles`. |
| `GateDecisionService` | Approve уже делает Git commit; Rework вызывает revisit; оба используют `RunWorkflowLockService`. Нельзя реализовать мульти-ревью вызовом текущего approve на каждый reviewer. |
| `GateTxService`, `RunStateTxService` | Проверки переходов жёстко требуют `AWAITING_DECISION`; замены одного enum недостаточно. |
| `RuntimeQueryService` | Собственные open-status lists; inbox дополнительно фильтрует по `assignee_role`, поэтому reviewers не увидят свои задачи без изменения запроса. |
| `RuntimeController` | После обычных Approve/Rework вызывается `dispatchProcessRunStep`; новый start-review и промежуточные решения не должны продолжать run. Gate mutation endpoints сейчас не имеют `@Idempotent`. |
| `RunWorkflowLockService`, `IdempotencyService` | Workflow lock действует внутри одной JVM. Общий idempotency helper резервирует запрос отдельно, а после ошибки удаляет запись; он сам по себе не обеспечивает атомарность reviewer-записи и replay результата. |
| `useGateRun.ts` | Берёт только `run.current_gate`, перенаправляет при его смене и скрывает diff для роли, отличной от assignee. Это мешает reviewer-экрану и истории закрытого gate. |
| `useGateBuffer.ts`, `useGateActions.ts`, `gateUtils.ts` | `ReworkRequest[]` хранится локально; `composeReworkInstruction` склеивает текст при финальном Rework. |
| `DiffViewer.tsx`, code `model/types.ts`, `GateDiffResult` | Контекст выделения не содержит сторону diff, repository alias и SHA; нужно провести эти данные через backend и адаптер до формы комментария. |
| `GitReviewService` | Changes/diff endpoints имеют собственный `enforceGateRole` по старому `allowed_roles`. Разрешения reviewer нужно провести через backend чтение кода, а не только снять frontend запрет. |
| Benchmark, cancellation, assistant gate list | Используют старые статусы и свои проверки. Они входят в регрессионный объём новой модели. |

## Технические решения и границы предположений

1. Для новых review операций использовать отдельный `ExecutionGateReviewUseCase` с application-сервисами и REST `GateReviewController`; не увеличивать крупный `RuntimeController` новыми сущностями. Существующие approve/request-rework URLs сохраняются.
2. Для чтения истории использовать `GET /review` как авторитетный источник выбранного gate по id, включая summary gate/run; `current_gate` нужен только для определения активности. Ответ содержит gate/cycle/slot versions, initial payload, финальные решения, permissions и summary комментариев.
3. `reviewer_user_id` и авторы — UUID из штатной identity. Логин и роль сохраняются как snapshot для истории, а не используются как ключ авторизации. Не делать cascade delete пользователь → история.
4. Версии: комментарий изменяет только свой slot version; gate/cycle versions не растут от каждого комментария. Финальные reviewer-решения меняют cycle version. Два одновременных решения с одинаковой `expected_cycle_version` могут дать одному `409`; это следствие строгого контракта версии, а не запрет параллельного ревью. UI перечитывает состояние и сохраняет draft для явного повторного действия.
5. Идемпотентность новых операций — scoped durable receipt через существующий `IdempotencyRepository`, записанный **в той же DB-транзакции**, что slot/comment/cycle change. Scope содержит gate id, operation и actor id; hash включает всё исходное тело. Завершённый replay проверяется до устаревшей версии, но после аутентификации и проверки текущего доступа к run. Не менять глобальную семантику `IdempotencyService` ради этой функции.
6. Блокировки: комментарии — короткая транзакция gate/read guard → конкретный slot/CAS; финальные reviewer-решения — cycle lock → slot → completeness. Git/revisit выполняются после завершения этой транзакции, через run workflow lock и повторную проверку outcome. Никогда не ждать workflow lock, удерживая DB cycle lock. Финализация берёт workflow lock → короткую DB-проверку cycle/gate.
7. Durable intent автозакрытия: `COMPLETED_UNANIMOUS` cycle вместе с ещё открытым `REVIEW_IN_PROGRESS` gate означает незавершённое применение outcome. Обычный вызов и runtime recovery используют один guarded finalizer. Закрытый/cancelled gate больше не финализируется. Долгий Git вызов не выполняется под DB cycle lock.
8. Для автоматического исхода сохраняются два вида аудита: инициатор initial decision и SYSTEM-агрегация с ссылкой на cycle. Автоматический путь не требует, чтобы последний reviewer имел assignee-роль; он проверяет cycle outcome внутри application layer и использует общий исполнитель переходов. Не передавать `null` вместо пользователя для обхода авторизации.
9. Граница подтверждённой гарантии: существующий workflow lock — single JVM. Несколько backend instances и авария между Git и DB требуют отдельной проверки; отсутствие distributed lock нельзя выдавать за гарантию однократного Git side effect. В этой реализации сохраняется текущая single-instance граница, а повторное применение DB transition исключается версиями и состоянием.
10. Для явного отделения старых run добавить внутренний `human_approval_contract: "role_review_v1"` в launch snapshot новых запусков и approval gate payload. Отсутствие marker в старом run не означает fallback к новому контракту: новый approval executor и review operations отклоняют его с явной причиной. Это технический discriminator без миграции, а не пользовательское YAML-поле. Для human_input marker не требуется.

Есть три вопроса, для которых HTML не задаёт полный контракт. Их нужно решить перед соответствующей задачей; они не мешают подготовить остальной план:

| Вопрос | Предлагаемое решение | Когда подтвердить |
| --- | --- | --- |
| Общие права `DEV/QA/SA` вне gate | Дать текущие возможности `TEAM_MEMBER` в командной области; при gate assignment сравнивать точную роль, без добавления `TEAM_MEMBER` в effective roles. Product launch оставить PO/operator. | Перед задачей 1. |
| Takeover assignee вне review cycle | В `REVIEW_IN_PROGRESS` запретить всем; вне неё сохранить существующий assignee/operator сценарий и возвращать прежнюю фазу, если он остаётся частью продукта. | Перед изменениями takeover в задаче 4. |
| SHA для комментариев по ещё незакоммиченному diff | Передавать фактические base/head repository SHA и snapshot текста; не представлять HEAD SHA как идентификатор незакоммиченного содержимого. Для просмотра точного фрагмента использовать сохранённый snippet. Если нужен полноценный immutable diff целиком, потребуется дополнительный механизм snapshot. | Перед задачей 5. |

## Порядок реализации

Задачи 1–4 создают фундамент. Далее 5 → 6 → 7 → 8 формируют backend; 9 интегрирует его с runtime. После этого 10 → 11 завершают UI, 12 проверяет релиз. Все промежуточные изменения остаются в одной feature branch до готовности всего контракта; backend/frontend выпускаются согласованно.

### Task 1: Роли и существующий RBAC

**Files — Modify:**
- `backend/src/main/java/ru/hgd/sdlc/domain/auth/{Role,TeamRole,User}.java`
- `backend/src/main/java/ru/hgd/sdlc/application/auth/UserManagementService.java`
- `backend/src/main/java/ru/hgd/sdlc/application/authz/AuthorizationService.java`
- `frontend/src/shared/auth/AuthContext.tsx`, `frontend/src/shared/rbac/roleModel.ts`, `frontend/src/app/routes.tsx`
- `frontend/src/domains/project/users/{hooks/useUsersPage.ts,ui/UserFormSection.tsx,ui/UsersListSection.tsx}`
- `frontend/src/shared/i18n/locales/{ru,en}.json`

**Interfaces:** `TeamRole={PRODUCT_OWNER,TEAM_MEMBER,DEV,QA,SA}`; `User.getEffectiveRoles()` возвращает точную командную роль. `TEAM_ROLES` содержит тот же набор. Глобальные роли остаются отдельными.

- [ ] Подтвердить матрицу общих прав из таблицы вопросов и закрепить её в backend/frontend RBAC тестах.
- [ ] Добавить failing scenarios в `backend/src/test/java/ru/hgd/sdlc/auth/UserManagementControllerTest.java`, `application/authz/AuthorizationServiceTest.java`, `frontend/src/shared/rbac/roleModel.test.ts` и `frontend/src/domains/project/users/ui/UserFormSection.test.tsx`: create/update DEV/QA/SA, одна роль+команда, запрет чужой команды, сохранение PO/operator прав; DEV не становится assignee TEAM_MEMBER только из-за общих прав.
- [ ] Запустить эти тесты и убедиться, что новые роли/назначения ещё не поддержаны.
- [ ] Обновить enum, все ручные role mappings, списки/формы/фильтры/маршруты и переводы; сохранить существующий путь изменения пользователя. Проверить статусы enabled/team active.
- [ ] Повторить targeted tests: `cd backend && ./gradlew test --tests '*UserManagementControllerTest' --tests '*AuthorizationServiceTest'`; `cd frontend && npm test -- src/shared/rbac/roleModel.test.ts src/domains/project/users/ui/UserFormSection.test.tsx` — PASS.
- [ ] Commit: `feat(authz): add dev qa and sa team roles`.

### Task 2: YAML, schema и редактор flow

**Files — Modify:**
- `backend/src/main/java/ru/hgd/sdlc/application/catalog/workflow/{FlowYamlParser,FlowValidator}.java`
- `backend/src/main/java/ru/hgd/sdlc/application/catalog/workflow/result/NodeModel.java`
- `backend/src/main/resources/schemas/{flow,node-human-approval-gate}.schema.json`
- `frontend/src/domains/runtime/lib/{types.ts,flowSerializer.ts}`
- `frontend/src/domains/runtime/flow-editor/{model/flowModel.ts,hooks/useFlowYaml.ts,hooks/useFlowNodes.ts,ui/NodeBasicFields.tsx}`

**Interfaces:** `NodeModel.assignee: String`, `NodeModel.reviewers: List<String>`; `FlowNodeData.assignee?: string`, `FlowNodeData.reviewers?: string[]`. Значения валидного flow нормализованы к uppercase; effective assignee определяется отсутствием поля, а не `null`. `allowedRoles` остаётся только там, где нужен human_input.

- [ ] В `backend/src/test/java/ru/hgd/sdlc/flow/FlowValidatorTest.java` и новом `flow/FlowYamlParserRoleReviewTest.java` добавить параметры: отсутствие обоих полей; `product_owner`+`[dev,qa]`; `assignee:null`, `''`, `ADMIN`, неизвестная роль; reviewers null/[]/scalar/null-item; `[qa,QA]`; effective assignee внутри reviewers; присутствующий `allowed_roles`, включая null. Ошибка содержит node id, field и value.
- [ ] В `frontend/src/domains/runtime/lib/flowSerializer.test.ts` и новом `flow-editor/hooks/useFlowYaml.roleReview.test.ts` закрепить round-trip scalar assignee/array reviewers и отсутствие `allowed_roles` у новых approval нод; human_input сохраняет своё поле.
- [ ] Проверить RED: `cd backend && ./gradlew test --tests '*FlowValidatorTest' --tests '*FlowYamlParserRoleReviewTest'`; `cd frontend && npm test -- src/domains/runtime/lib/flowSerializer.test.ts src/domains/runtime/flow-editor/hooks/useFlowYaml.roleReview.test.ts`.
- [ ] Валидировать presence/null/type на JSON tree до model conversion; затем нормализовать роли до schema/unique проверки. Явно запретить старое поле для approval, без автоматической конверсии в assignee. Graph editor не должен молча удалять ошибочное старое поле при импорте и превращать flow в валидный fallback.
- [ ] Добавить single-role assignee select и multi-role reviewers select; исключать effective assignee из кандидатов, но сохранять серверную проверку. Сериализация двух путей YAML должна быть согласована.
- [ ] Повторить тесты до PASS; commit `feat(flow): define role review approval contract`.

### Task 3: Хранение циклов, слотов и комментариев

**Files — Create:**
- `backend/src/main/resources/db/changelog/103-gate-role-review.sql` — номер повторно сверить перед реализацией.
- `backend/src/main/java/ru/hgd/sdlc/domain/execution/{GateReviewCycleEntity,GateReviewSlotEntity,GateReviewCommentEntity,GateReviewVerdict,GateReviewCycleStatus,GateReviewSlotStatus}.java`
- `backend/src/main/java/ru/hgd/sdlc/application/execution/port/out/{GateReviewCycleRepository,GateReviewSlotRepository,GateReviewCommentRepository}.java`
- `backend/src/main/java/ru/hgd/sdlc/adapters/persistence/execution/{GateReviewCycleJpaRepository,GateReviewCycleRepositoryImpl,GateReviewSlotJpaRepository,GateReviewSlotRepositoryImpl,GateReviewCommentJpaRepository,GateReviewCommentRepositoryImpl}.java`
- `backend/src/test/java/ru/hgd/sdlc/adapters/persistence/execution/GateReviewPersistenceTest.java`

**Files — Modify:** `backend/src/main/resources/db/changelog/db.changelog-master.yaml`; `backend/src/main/java/ru/hgd/sdlc/domain/execution/GateStatus.java`.

**Interfaces:** cycle `findByGateId(UUID)`, `findByIdForUpdate(UUID)`, `save`; slot `findByCycleId(UUID)`, `claimIfPending(UUID slotId, UUID userId, String username, long expectedVersion): int`, `findByIdForUpdate(UUID)`, `save`; comment `findByGateIdOrderByCreatedAtAscIdAsc(UUID)`, `save`. Entity fields и enum значения — строго из раздела 8 HTML. `resource_version` у cycle/slot — `@Version`.

- [ ] Создать failing persistence tests: unique cycle/gate, unique role/cycle, UUID ownership, SHA/snippet сохранение, stable ordering при одинаковом created_at, невозможность double claim, version conflict.
- [ ] Добавить таблицы с FK gate/cycle, индексом `(gate_id,created_at,id)` и unique `(gate_id,author_user_id,client_request_id)` для комментария. Snapshot автора сохраняется после изменения/удаления учётной записи.
- [ ] Добавить три новые открытые GateStatus; не переписывать старые строки БД. `assignee_role` уже существует — повторно колонку не создавать.
- [ ] Реализовать repository-порты, conditional claim и cycle lock без Git/workflow логики; для удаляемых run предусмотреть FK/cascade либо порядок delete comments → slots → cycles → gates.
- [ ] Run `cd backend && ./gradlew test --tests '*GateReviewPersistenceTest' --tests '*RuntimeLifecycleMigrationTest'` — PASS на чистой и обновляемой H2 schema.
- [ ] Commit: `feat(gate): persist role review cycles slots and comments`.

### Task 4: Новые фазы и общий исполнитель окончательных решений

**Files — Modify:**
- `backend/src/main/java/ru/hgd/sdlc/adapters/plugin/executor/HumanApprovalNodeExecutor.java`
- `backend/src/main/java/ru/hgd/sdlc/application/execution/service/{RunLifecycleService,RunGateOrchestrationService,GateDecisionService,HumanTakeoverService}.java`
- `backend/src/main/java/ru/hgd/sdlc/application/execution/support/{RunLaunchSnapshot,GateDecisionPolicyService,GatePayloadBuilder,GateStepSummaryBuilder}.java`
- `backend/src/main/java/ru/hgd/sdlc/application/execution/{GateTxService,RunStateTxService}.java`
- `backend/src/main/resources/schemas/step-summary-human-approval.schema.json`

**Files — Create:** `backend/src/main/java/ru/hgd/sdlc/application/execution/support/GateReviewPolicyService.java`.

**Interfaces:** `requireAssigneeAction(GateInstanceEntity, RunEntity, User)` и `requireReviewerAction(GateInstanceEntity, RunEntity, GateReviewSlotEntity, User)` проверяют текущий доступ, фазу и actor. `GateDecisionService.applyReviewOutcome(UUID gateId, UUID cycleId): GateActionResult` — внутренний проверенный SYSTEM-путь; прямые `approveGate`/`requestRework` сохраняют существующие command types. Общие private executor helpers применяют commit/revisit одинаково для прямого и автоматического исхода.

- [ ] Failing tests в `runtime/HumanApprovalNodeExecutorTest.java`, `runtime/RuntimeGateDecisionServiceTest.java`, `application/execution/GateTxServiceApprovalTest.java`, `application/execution/support/GateDecisionPolicyServiceTest.java`: новый approval открывается в `AWAITING_ASSIGNEE_DECISION`, fallback TEAM_MEMBER, direct решение не создаёт cycle, REVIEW_IN_PROGRESS блокирует прямое решение/operator, final phase допускает окончательный Approve/Rework.
- [ ] Проверить права внутри application path, включая обращения вне REST; автоматический outcome допускается только для persisted полного единогласного cycle и текущего gate/run. Snapshot initial actor и SYSTEM event различимы в аудите.
- [ ] Заменить жёсткие approval проверки старой фазы в orchestration и transactional services. Новый human approval payload содержит нормализованные assignee/reviewers из run snapshot; runtime не перечитывает опубликованный flow. `RunLifecycleService` сохраняет новый internal contract marker в `RunLaunchSnapshot`, а opening gate переносит его в payload. Старые approval statuses/payload/launch snapshots без marker не интерпретируются как новый контракт, включая старый run, ещё не дошедший до gate. Покрыть этот случай тестом `RuntimeGateDecisionServiceTest`/executor test.
- [ ] Сохранить общий commit/revisit и preconditions current node/workspace/version; reviewer-вердикт сам по себе их не вызывает. Решение по assignee takeover из таблицы вопросов закрепить до изменения его фаз; во время REVIEW_IN_PROGRESS запретить endpoint, а не только кнопку.
- [ ] Run `cd backend && ./gradlew test --tests '*HumanApprovalNodeExecutorTest' --tests '*RuntimeGateDecisionServiceTest' --tests '*GateTxServiceApprovalTest' --tests '*GateDecisionPolicyServiceTest' --tests '*GateApproveCommitServiceTest'` — PASS, включая human_input regression.
- [ ] Commit: `refactor(gate): reuse final decisions across approval phases`.

### Task 5: Сохраняемые комментарии и серверная rework instruction

**Files — Create:**
- `backend/src/main/java/ru/hgd/sdlc/application/execution/command/CreateGateReviewCommentCommand.java`
- `backend/src/main/java/ru/hgd/sdlc/application/execution/service/GateReviewCommentService.java`
- `backend/src/main/java/ru/hgd/sdlc/application/execution/support/{GateReviewRequestReceiptService,GateReviewInstructionBuilder}.java`
- `backend/src/test/java/ru/hgd/sdlc/application/execution/service/GateReviewCommentServiceTest.java`
- `backend/src/test/java/ru/hgd/sdlc/application/execution/support/GateReviewInstructionBuilderTest.java`

**Files — Modify:** `GateDecisionService.java`, `service/GitReviewService.java`, `result/GateDiffResult.java`, `adapters/rest/runtime/{RuntimeRestMapper,RuntimeController}.java` в соответствующих существующих пакетах execution/rest.

**Interfaces:** `create(UUID gateId, CreateGateReviewCommentCommand command, User actor): GateReviewCommentEntity`; `list(UUID gateId, User actor): List<GateReviewCommentEntity>`; `build(String generalInstruction, List<GateReviewCommentEntity> comments): String`. Command содержит поля inline JSON из HTML; `reviewer_role/expected_slot_version` нужны для reviewer, не для assignee. `GateReviewRequestReceiptService.executeInTransaction(UUID gateId, String operation, UUID actorId, UUID clientRequestId, Object command, Class<T> resultType, Supplier<T> action): T` использует существующий persistence port receipt.

- [ ] Написать failing tests: assignee комментарий в трёх открытых фазах; reviewer claim+insert в одной транзакции; чужая роль/команда/владелец `403`; закрытый slot/gate `409`; owner после смены роли действует по user id при сохранённом доступе; disabled/переведённый в другую команду пользователь не действует.
- [ ] В H2 integration добавить барьерную гонку двух QA: один comment commit, один `409`, нет orphan comment; rollback insert не оставляет slot захваченным. DEV/QA comments с собственными версиями независимы.
- [ ] Проверить path/alias принадлежность репозиторию run, BASE/HEAD, положительные координаты и непротиворечивый диапазон, непустой body. Автор/role/time берутся с сервера. Для исторического чтения не обращаться к рабочему файлу или Git. Закрепить выбранную трактовку SHA из таблицы вопросов.
- [ ] Расширить diff result/REST metadata repository alias/base_sha/head_sha, чтобы клиент отправлял контекст конкретного файла; сохранить snippet даже если полный старый diff больше недоступен.
- [ ] Receipt и comment mutation коммитить вместе; same key+same body возвращает прежний comment, same key+другое тело — `409`. Replay не захватывает слот повторно и не добавляет комментарий после финализации слота.
- [ ] Реализовать instruction builder: общая инструкция + все gate comments в `created_at,id`; каждый блок содержит repository_alias/path/diff_side/range/selected_text/body. Initial REWORK использует сохранённые keep/discard/session policy, final REWORK — новую явную команду assignee. При Approve комментарии остаются только историей; reviewer `decision_comment` сохраняется отдельно и не подменяет inline body.
- [ ] Run `cd backend && ./gradlew test --tests '*GateReviewCommentServiceTest' --tests '*GateReviewInstructionBuilderTest' --tests '*GateReviewPersistenceTest' --tests '*RuntimeGateDecisionServiceTest'` — PASS.
- [ ] Commit: `feat(gate): persist inline comments and compose rework on server`.

### Task 6: Начало единственного цикла ревью

**Files — Create:**
- `backend/src/main/java/ru/hgd/sdlc/application/execution/command/StartGateReviewCommand.java`
- `backend/src/main/java/ru/hgd/sdlc/application/execution/service/GateReviewService.java`
- `backend/src/main/java/ru/hgd/sdlc/application/execution/result/GateReviewStateResult.java`
- `backend/src/test/java/ru/hgd/sdlc/application/execution/service/GateReviewServiceTest.java`

**Interfaces:** `startReview(UUID gateId, StartGateReviewCommand command, User actor): GateReviewStateResult`. Command: `Long expectedGateVersion`, `GateReviewVerdict initialVerdict`, `String comment`, nullable `ReworkGateCommand rework`, `UUID clientRequestId`; вложенный rework DTO на REST не должен требовать дублирующей gate version, она задаётся outer command.

- [ ] Failing tests: initial APPROVE/REWORK; нет reviewers; неправильная фаза; stale version; operator override; повторный start; команда со second-cycle попыткой после возврата; смена live flow не меняет slots.
- [ ] Под gate/workflow координацией и одной DB-транзакцией сохранить cycle, snapshot initial actor/login/time/comment/rework, все PENDING slots и gate REVIEW_IN_PROGRESS. Проверить reviewers по run snapshot, а не по клиентскому списку.
- [ ] При initial REWORK до создания cycle переиспользовать validation keep/discard/session/transition. Сохранить всё необходимое для автоматического Rework; не запускать revisit и не выполнять Git mutation. Receipt создать атомарно с cycle.
- [ ] Повторный успешный запрос вернуть до version check; другой request id после старта — `409`; unique gate/cycle обеспечивает запрет второго цикла.
- [ ] Run `cd backend && ./gradlew test --tests '*GateReviewServiceTest' --tests '*GateReviewPersistenceTest'` — PASS; commit `feat(gate): start optional role review cycles`.

### Task 7: Reviewer-вердикты, агрегация и восстановление автозакрытия

**Files — Create:**
- `backend/src/main/java/ru/hgd/sdlc/application/execution/command/SubmitGateReviewDecisionCommand.java`
- `backend/src/main/java/ru/hgd/sdlc/application/execution/service/GateReviewFinalizationService.java`
- `backend/src/test/java/ru/hgd/sdlc/application/execution/service/{GateReviewAggregationTest,GateReviewConcurrencyTest,GateReviewFinalizationTest}.java`

**Files — Modify:** `application/execution/service/{GateReviewService,RuntimeCommandService}.java`, `application/execution/RuntimeRecoveryInitializer.java`, `GateReviewCycleRepository` и adapter для выборки незавершённых outcomes.

**Interfaces:** `reviewDecision(UUID gateId, SubmitGateReviewDecisionCommand command, User actor): GateReviewStateResult`; command имеет `expectedCycleVersion`, `reviewerRole`, `verdict`, `comment`, `clientRequestId`. `GateReviewFinalizationService.finalizeIfReady(UUID cycleId): GateActionResult` и `recoverPendingOutcomes(): void`; финализация вызывает внутренний `applyReviewOutcome` задачи 4.

- [ ] Failing aggregation matrix: initial APPROVE+all APPROVE; initial REWORK+all REWORK; initial APPROVE+all REWORK; initial REWORK+all APPROVE; mixed; последнее решение ещё не принято. Для каждого зафиксировать gate/cycle/slot status и число вызовов transition/revisit.
- [ ] Claim+финальный verdict выполняются одной DB-транзакцией. Под cycle lock прочитать актуальные slots, проверить expected version, записать финальное решение и durable receipt, затем агрегировать; не завершать cycle на первом несовпадении, пока остальные slots открыты.
- [ ] При расхождении atomically поставить gate AWAITING_FINAL_ASSIGNEE_DECISION и cycle RETURNED_TO_ASSIGNEE; closed_at gate остаётся null. Повторный start-review и reviewer mutation больше недоступны.
- [ ] При совпадении сохранить durable COMPLETED_UNANIMOUS outcome и завершить reviewer transaction; затем guarded finalizer под workflow lock переиспользует финальный Approve/Rework. Run dispatch происходит только после сохранённого реального перехода.
- [ ] Добавить recovery незавершённых единогласных outcomes в штатный startup/runtime recovery path. Ошибка после сохранения последнего verdict оставляет воспроизводимый outcome; повтор не требует нового reviewer-решения. Receipt хранит результат самого решения, состояние gate клиент обновляет GET-запросом.
- [ ] Concurrency tests с независимыми транзакциями и CountDownLatch, без sleep: два QA на PENDING slot; comment vs decision; два последних reviewer verdicts; same key duplicates; stale cycle version; verdict vs cancel/cleanup. Проверить rollback loser и один DB transition. Два concurrent verdicts с одинаковой cycle version: `409` допускается; после refresh/retry завершаются оба слота.
- [ ] Finalization fault tests: ошибка до Git; ошибка после Git до DB commit; restart после durable outcome; repeated finalize закрытого/cancelled gate. Проверить существующее поведение commit retry и явно записать фактическую границу гарантий Git side effects, не обещать exactly-once через один HTTP idempotency key.
- [ ] Run `cd backend && ./gradlew test --tests '*GateReviewAggregationTest' --tests '*GateReviewConcurrencyTest' --tests '*GateReviewFinalizationTest' --tests '*GateApproveCommitServiceGitIntegrationTest'` — PASS.
- [ ] Commit: `feat(gate): aggregate reviewer verdicts and finalize once`.

### Task 8: REST, DTO, permissions и повтор запросов

**Files — Create:**
- `backend/src/main/java/ru/hgd/sdlc/application/execution/port/in/ExecutionGateReviewUseCase.java`
- `backend/src/main/java/ru/hgd/sdlc/application/execution/service/GateReviewQueryService.java`
- `backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/{GateReviewController,GateReviewRestMapper}.java`
- `backend/src/test/java/ru/hgd/sdlc/runtime/GateReviewControllerTest.java`

**Files — Modify:** `adapters/rest/runtime/RuntimeController.java` — idempotency прямых approve/request-rework; `GateDecisionService`/command use-case path — durable result/replay после финального перехода.

**Interfaces:** use-case методы `getReview(UUID,User): GateReviewStateResult`, `startReview`, `reviewDecision`, `createComment`, `listComments` с command/result типов предыдущих задач. REST URL и snake_case поля из раздела 9 HTML. `getReview` содержит `gate`, run id, `phase`, `initial_verdict`, `initial_decision_payload`, `cycle`, `slots`, `final_decision`, `permissions`, `comment_summary`.

- [ ] Failing MockMvc tests на все пять новых endpoints и два существующих final endpoints; exact snake_case, nullable assignee comment context, body validations, `400/403/404/409`, read закрытого gate/run, запрет cross-team, server-derived actor.
- [ ] Permissions — результат тех же policy predicates, что используются mutations: `can_approve`, `can_rework`, `can_start_review`, `can_comment`, `can_review_decide`; вернуть роль/slot/version для reviewer. Не выводить reviewer eligibility только из `assignee_role`.
- [ ] Новые команды используют UUID `client_request_id` из HTML; если frontend также отправляет `Idempotency-Key`, это тот же UUID, несовпадение — `400`. Прямые Approve/Rework сохраняют существующие тела и используют `Idempotency-Key` для replay. Для финального перехода receipt/result привязать к тому же транзакционному outcome; один общий REST aspect после выполнения Git недостаточен.
- [ ] Повтор успешного запроса с прежней version возвращает сохранённый результат; другой payload с тем же key — `409`; in-progress повтор — `409` с возможностью retry. Replay проверяет доступ до выдачи истории чужому пользователю.
- [ ] Start-review/comments/промежуточные решения не dispatch run. Review-decision dispatch делает только finalization path после реального перехода; direct/final assignee URLs продолжают штатный dispatch.
- [ ] Run `cd backend && ./gradlew test --tests '*GateReviewControllerTest' --tests '*RuntimeControllerTest' --tests '*RuntimeApiContractTest' --tests '*IdempotencyServiceConcurrencyTest'` — PASS.
- [ ] Commit: `feat(api): expose gate review state decisions and comments`.

### Task 9: Inbox, gate modes и runtime-интеграция

**Files — Modify:**
- `backend/src/main/java/ru/hgd/sdlc/application/execution/service/{RuntimeQueryService,RunGateOrchestrationService,GitReviewService,GateAskService}.java`
- `backend/src/main/java/ru/hgd/sdlc/application/execution/{RunStateTxService,RuntimeRecoveryInitializer}.java`
- `backend/src/main/java/ru/hgd/sdlc/application/benchmark/suite/BenchDispatchJob.java`
- `frontend/src/domains/assistant/hooks/useRunGateRows.ts`, `frontend/src/shared/lib/runRoutes.ts`
- `frontend/src/domains/runtime/{inbox/hooks/useGatesInbox.ts,inbox/ui/GatesInboxPage.tsx,run-console/ui/RunListView.tsx}`
- Persistence run purge/cleanup implementation по текущему command path; `application/execution/support/CreateRunValidator.java` для проверок новых ролей.

**Interfaces:** набор открытых approval фаз одинаков в query, cancel/recovery, inbox, frontend. Review inbox учитывает свободный slot нужной роли и незавершённый slot, принадлежащий user id. Closed gate не входит в inbox, но GET history доступен.

- [ ] Failing tests в `runtime/RuntimeControllerTest.java`, `runtime/RuntimeRegressionFlowTest.java`, `benchmark/dispatch/{BenchDispatchJobTest,BenchDispatchRuntimeIntegrationTest}.java`: reviewer видит gate своей команды; чужой QA после claim не получает action item; owner со сменившейся ролью видит свой слот; cancel закрывает все новые open phases; cleanup не уничтожает comments; purge явно удаляет дочерние записи без FK errors.
- [ ] Для human_approval `require_po_gates_only` проверяет effective assignee `PRODUCT_OWNER`; наличие PO только в reviewers не превращает DEV gate в PO gate. `skip_all_gates` проходит `on_approve` без cycle/slot; human_input продолжает собственную старую gate-mode логику.
- [ ] Обновить открытые статусы, current gate и summary; не делать generic delete истории при закрытии/cancel. Для direct gate history не требовать active workspace. Запрет записи/финализации после cancel сохраняется.
- [ ] В `GitReviewService.collectGateChanges`/`buildGateDiff` разделить view и mutation permissions: для нового approval доступ к чтению следует праву просмотра run, reviewer eligibility не проверяется через старый `allowed_roles`. Human_input проверяется собственным контрактом. Добавить backend-тест, что QA с доступом к run получает diff PO gate и пользователь другой команды его не получает.
- [ ] Проверить API code/file mutations и assistant write path: reviewer не получает возможности редактировать код/takeover через прямой HTTP. Новые open statuses не должны случайно включить agent editing в review phase. Не менять ассистентский чат в систему тредов комментариев.
- [ ] Benchmark auto mode по-прежнему может завершить простой gate без ревью штатным system actor; manual benchmark поддерживает новые фазы и policy. Scheduled run не требует персонального назначения assignee.
- [ ] Run `cd backend && ./gradlew test --tests '*RuntimeRegressionFlowTest' --tests '*RuntimeControllerTest' --tests '*BenchDispatchJobTest' --tests '*BenchDispatchRuntimeIntegrationTest' --tests '*GateAskServiceTest'`; `cd frontend && npm test -- src/domains/assistant/hooks/useRunGateRows.test.ts src/domains/runtime/run-console/ui/RunListView.test.tsx` — PASS.
- [ ] Commit: `feat(runtime): integrate role review into inbox and gate modes`.

### Task 10: Frontend-фазы, reviewer actions и история gate

**Files — Create:**
- `frontend/src/domains/runtime/gate/model/reviewTypes.ts`
- `frontend/src/domains/runtime/gate/hooks/useGateReview.ts`
- `frontend/src/domains/runtime/gate/ui/GateReviewPanel.tsx`
- `frontend/src/domains/runtime/gate/api/gateReviewApi.test.ts`
- `frontend/src/domains/runtime/gate/hooks/useGateReview.test.tsx`
- `frontend/src/domains/runtime/gate/ui/GateReviewPanel.test.tsx`

**Files — Modify:** `frontend/src/domains/runtime/gate/{api/gateApi.ts,model/types.ts,hooks/useGate.ts,hooks/useGateRun.ts,hooks/useGateActions.ts,ui/GatePanel.tsx,ui/GateActionRail.tsx}`; `frontend/src/domains/runtime/human-gate/ui/HumanGatePage.tsx`; gate translations RU/EN.

**Interfaces:** API helpers `loadGateReview`, `startGateReview`, `submitGateReviewDecision`; `useGateReview` возвращает persisted state, permissions и refresh. Client draft отделён от server state. `GateReviewPanel` отображает initial verdict, роли/владельцев/версии/statuses и матрицу результатов.

- [ ] Failing API serialization tests: exact DTO, initial REWORK policy одной командой, стабильный request UUID при transport retry, versions. Component tests: reviewers отсутствуют → только прямые действия; reviewers есть → две start-review кнопки в соответствующих панелях; нет отдельного «Начать ревью»/claim/takeover/переназначения.
- [ ] Перевести human approval загрузку на выбранный `gate_id`, не только current gate. Reviewer может читать diff; closed/non-current gate остаётся доступным read-only. `onResolved` вызывается после фактического собственного финального перехода, не при создании cycle или отдельном reviewer решении.
- [ ] В review phase показывать initial verdict/параметры, slot cards и только собственные доступные reviewer-действия; assignee комментирует и наблюдает. В финальной фазе — только окончательные Approve/Rework, без повторного start-review. После закрытия показать весь audit/result.
- [ ] Периодически обновлять review state, используя существующую polling-конвенцию проекта; при `409` перечитать gate/slots/comments, сохранить набранный draft и показать понятную причину. Не молча пересылать решение с новой version и не считать start-review разрешением продолжить run.
- [ ] Run `cd frontend && npm test -- src/domains/runtime/gate/api/gateReviewApi.test.ts src/domains/runtime/gate/hooks/useGateReview.test.tsx src/domains/runtime/gate/ui/GateReviewPanel.test.tsx src/domains/runtime/run-detail/ui/HumanGatePanel.actions.test.tsx` — PASS; commit `feat(ui): show role review phases and decisions`.

### Task 11: Inline UI с серверным хранением и контекстом diff

**Files — Create:**
- `frontend/src/domains/runtime/gate/hooks/useGateReviewComments.ts`
- `frontend/src/domains/runtime/gate/ui/{GateReviewComments,GateReviewCommentModal}.tsx`
- `frontend/src/domains/runtime/gate/hooks/useGateReviewComments.test.tsx`
- `frontend/src/domains/runtime/gate/ui/GateReviewComments.test.tsx`

**Files — Modify:**
- `frontend/src/domains/runtime/gate/{api/gateApi.ts,hooks/useGateBuffer.ts,hooks/useGateActions.ts,model/types.ts,model/gateUtils.ts,ui/GateReworkPanel.tsx,ui/GatePanel.tsx,ui/GateActionRail.tsx}`
- `frontend/src/domains/runtime/code/{model/types.ts,api/gateCodeDataSource.ts,ui/DiffViewer.tsx,ui/CodeChangesWorkbench.tsx}`
- Соответствующие существующие tests и RU/EN translations.

**Interfaces:** `loadGateReviewComments(gateId): Promise<GateReviewComment[]>`, `createGateReviewComment(gateId,command,requestId)`; новый comment selection context содержит `repositoryAlias`, `filePath`, `diffSide: 'BASE'|'HEAD'`, `baseSha`, `headSha`, `range`, `selectedText`. Серверный объект содержит id/author/time; mark decorations фильтруются по repository/path/side/version.

- [ ] Failing tests: сохранение первого reviewer comment занимает slot; reload показывает прежние comments без дублей; server reject не выглядит как успешное сохранение; same request replay не дублирует список; после decision/closed gate добавление недоступно. Исторический snippet виден при удалённом файле/очищенном workspace.
- [ ] Поддержать выбор BASE и HEAD редакторов Monaco: определить источник event, брать selection/model с нужной стороны; провести metadata от конкретного repository diff через workbench до формы. Тестировать одинаковый file_path в двух репозиториях и разное содержимое двух сторон.
- [ ] Сохранять comment сразу по Submit, дождаться server id и refresh slot state. Draft не удалять при network error/409; поля selection/path/SHA фиксируются при открытии формы и не заменяются текущим выбранным файлом при отправке.
- [ ] Удалить `ReworkRequest[]`, remove/edit callbacks и `composeReworkInstruction` из нового approval path. Общую rework instruction отправлять отдельно от persisted comments; backend объединяет их один раз. Сохранить необходимый human_input путь, если те же компоненты используются там; это не compatibility старого approval.
- [ ] Комментарии выводить в стабильном серверном порядке; jump/декорации только при совпадении контекста, иначе показывать исторический фрагмент без ложной привязки к новой строке. При run completion не требовать loadGateChanges для чтения comments.
- [ ] Run `cd frontend && npm test -- src/domains/runtime/gate/hooks/useGateReviewComments.test.tsx src/domains/runtime/gate/ui/GateReviewComments.test.tsx src/domains/runtime/code/ui/DiffViewer.test.tsx src/domains/runtime/code/api/gateCodeDataSource.test.ts src/domains/runtime/run-detail/ui/HumanGatePanel.rework.test.tsx` — PASS; commit `feat(ui): save inline review comments immediately`.

### Task 12: Полная регрессия, документация и релиз

**Files — Create:** `backend/src/test/java/ru/hgd/sdlc/runtime/GateRoleReviewRuntimeIntegrationTest.java`; `docs/superpowers/plans/2026-10-07-human-approval-role-review-validation.md` с фактическим validation evidence по завершении реализации.

**Files — Modify:** существующие backend/frontend approval fixtures, `docs/agent/create-flow-instruction.md`, `docs/product/product-{ru,en}/capabilities/human-gates/gate-processing.md`, `docs/product/product-{ru,en}/capabilities/execution/run-launch.md`; актуальные публичные YAML-примеры human approval. Generated `docs/index.html` обновить штатным генератором документации, не ручной заменой HTML.

**Interfaces:** законченный новый контракт без чтения старого payload; release runbook описывает ручное обновление/публикацию flow и завершение/отмену старых активных run до rollout.

- [ ] Покрыть полный сценарий runtime: manual/scheduled gate; простой direct Approve/Rework; оба start-review; mixed/единогласный outcome; итоговый Rework с комментариями и keep/discard/session policy; новая итерация flow создаёт новый gate, история предыдущего сохраняется; cancel/cleanup/purge.
- [ ] Сопоставить все строки раздела 13 HTML с конкретными тестами задач 1–11. Добавить отсутствующие checks; старые YAML fixtures обновить вручную, не ослаблять валидатор ради тестов. Проверить request replay, finalization fault cases и закрытый read-only экран.
- [ ] Запустить `cd backend && ./gradlew test` — весь JUnit/architecture suite PASS; `cd frontend && npm test` — весь Vitest suite PASS; `cd frontend && npm run typecheck`; `cd frontend && npm run build`; `git diff --check` — без ошибок. Новые провалы исследовать, не списывать на изменение статусов.
- [ ] Снять UI evidence для initial/review/final/closed экранов и проигравшего QA; приложить screenshots/recording к PR. Если E2E окружение недоступно, явно отделить unit/integration evidence от непроверенного browser/runtime сценария.
- [ ] Обновить user docs и agent YAML guidance. Поиск `allowed_roles` проверить именно для human_approval; human_input и исторические migration файлы не переписывать. Отдельно обозначить предыдущий HTML дизайн как заменённый новым документом при обновлении документации.
- [ ] Подготовить release порядок: владельцы публикуют новый flow → старые активные run завершены/отменены → Liquibase additive migration → согласованное backend/frontend обновление → smoke нового flow. Это инструкция для релиза, а не разрешение отменять run или менять внешнюю БД в рамках разработки.
- [ ] Commit: `test(gate): verify role review lifecycle and document rollout`.

## Матрица приёмки

| Требование HTML | Задачи | Ключевое доказательство |
| --- | --- | --- |
| Новые роли, одна роль/команда, PRODUCT_OWNER сохраняется | 1 | Admin create/update, backend/frontend RBAC |
| assignee/reviewers, fallback TEAM_MEMBER, old field rejected | 2, 4 | Raw YAML/schema/semantic validation, round-trip |
| Direct решение даже при настроенных reviewers | 4, 8, 10 | Нет cycle, ровно один штатный transition |
| Один snapshot cycle и один slot на роль | 3, 6 | Unique constraints и snapshot tests |
| Claim первым комментарием/решением, чужой actor запрещён | 5, 7 | Транзакционные гонки и policy tests |
| Роли ревьюят независимо, решения immutable | 5, 7, 10 | Slot versions и verdict conflict tests |
| Все вердикты сравниваются с initial verdict | 7 | Полная aggregation matrix, ожидание всех slots |
| Только финальное решение при расхождении | 4, 6–8, 10 | Second cycle rejected, direct final transition |
| Комментарии доступны после reload/закрытия run | 5, 8, 10, 11 | GET history и persisted UI tests |
| Исторический контекст файла не теряется | 5, 11 | Multi-repo/BASE/HEAD/rename/delete/SHA/snippet tests |
| Серверная rework instruction | 5, 7, 11 | Stable ordering, все комментарии gate, без client duplication |
| Operator override только assignee | 1, 4–8 | Operators не захватывают reviewer slot |
| Идемпотентность и один применённый переход | 5–8 | Durable receipt, concurrency/recovery tests |
| Runtime inbox/modes/benchmark/cancel | 9, 12 | Полная runtime regression |
| Нет compatibility old YAML/run/inline requests | 2, 4, 12 | Explicit rejection, отсутствие conversion/fallback |

## Готовность к исполнению

План и исходный дизайн сохранены; application code и OpenSpec artifacts этим документом не изменены. До кода нужно зафиксировать три решения из таблицы вопросов. Если работа оформляется через OpenSpec, сначала создать согласованные proposal/design/specs/tasks по **этому** источнику и затем применять их; старую концепцию специализаций не переносить.

Для исполнения выбирать один из двух workflow навыка writing-plans: `superpowers:executing-plans` для последовательной работы либо `superpowers:subagent-driven-development` для отдельно проверяемых задач. Здесь предпочтительна последовательная реализация: задачи 4–9 разделяют state machine, транзакции и finalization interfaces; независимая проверка наиболее полезна после завершения backend и перед релизом.
