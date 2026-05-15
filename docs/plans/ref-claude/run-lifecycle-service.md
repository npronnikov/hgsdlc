# RunLifecycleService — Phase 2.3 статус и детальный план

Файл: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunLifecycleService.java`  
Текущий размер: **298 LOC**  
Статус: **Phase 2.3 выполнена**

## Что сделано

1. Lifecycle API оставлен тонким:
- `createRun`
- `startRun`
- `resumeRun`
- `cancelRun`
- `retryRun`
- `giveUpRun`
- `recoverActiveRuns`

2. Все state mutations идут через tx services (`RunStateTxService`, `NodeExecutionTxService` в retry path).

3. Procedural блок `giveUp` по разбору flow snapshot вынесен в отдельный collaborator:
- `GiveUpTransitionResolver`

4. Workspace preparation остается делегированной:
- `RunWorkspaceBootstrap`
- `WorkBranchService` (внутри bootstrap-пайплайна)

## Фактические зависимости orchestrator-слоя

- `ExecutionRunRepository`
- `ExecutionNodeExecutionRepository`
- `RunStateTxService`
- `RunStepService`
- `RunPublishService`
- `CreateRunValidator`
- `RunWorkspaceBootstrap`
- `GiveUpTransitionResolver`
- `FlowYamlParser`
- `SettingsService`
- `CatalogContentResolver`
- `ClockPort`
- `IdentityPort`

## DoD 2.3

- [x] `RunLifecycleService` < 300 LOC.
- [x] Нет прямых state-мутаций мимо tx-сервисов.
- [x] `./gradlew test` зелёный.

## Остаточный бэклог (минимальный)

1. Вынести `retryRun` ветвление по error-code в `RunRetryPolicyService`, если понадобится дальнейшее упрощение.
2. Добавить отдельные unit-тесты на `GiveUpTransitionResolver` (happy-path + invalid transition path).
