# GateDecisionService — Phase 2.4 статус и детальный план

Файл: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/GateDecisionService.java`  
Текущий размер: **260 LOC**  
Статус: **Phase 2.4 выполнена**

## Что сделано

1. `GateDecisionService` оставлен как decision-layer:
- `submitInput(...)`
- `approveGate(...)`
- `requestRework(...)`

2. Procedural-блоки вынесены из сервиса:
- `GateDecisionPolicyService`
  - parsing flow snapshot
  - `requireNode(...)`
  - role policy (`enforceGateRole`)
  - rework policy (`keep_changes`, `session_policy`, checkpoint/session checks)
  - command/gate-state validation methods
- `GateTransitionService`
  - transition validation + `RunStateTxService.applyTransition(...)`
- `GateSubmissionValidator`
  - human_input submission apply + artifact-level validation + artifact version recording

3. Ранее выделенные collaborators продолжают использоваться:
- `GateCheckpointRollback`
- `GateStepSummaryBuilder`

## Фактический профиль зависимостей GateDecisionService

- `ExecutionRunRepository`
- `ExecutionNodeExecutionRepository`
- `ExecutionGateInstanceRepository`
- `GateTxService`
- `NodeExecutionTxService`
- `AuditTxService`
- `IdentityPort`
- `JsonPayloads`
- `GateStepSummaryBuilder`
- `GateCheckpointRollback`
- `GateSubmissionValidator`
- `GateDecisionPolicyService`
- `GateTransitionService`

## DoD 2.4

- [x] `GateDecisionService` < 300 LOC.
- [x] Нет workspace/git write-логики внутри `GateDecisionService`.
- [x] Transition/state изменения идут через tx-сервисы.
- [x] `./gradlew test` зелёный.

## Остаточный бэклог

1. При желании унифицировать `NodeFailureException`/validation контракт между `RunStepService` и gate-веткой.
2. По мере 2.5–2.6 сохранить текущую декомпозицию как baseline для архитектурных тестов.
