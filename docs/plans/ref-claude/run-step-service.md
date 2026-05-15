# RunStepService — Phase 2.2 статус и детальный план

Файл: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunStepService.java`  
Текущий размер: **398 LOC**  
Статус: **Phase 2.2 выполнена** (допуск по LOC принят: ~400 допустимо при чистой структуре)

## Что зафиксировано

1. `RunStepService` больше не содержит procedural AI/command реализацию.
2. AI-ветка выполняется в `AiNodeExecutionService`.
3. Command-ветка выполняется в `CommandNodeExecutionService`.
4. Gate/terminal orchestration вынесен в `RunGateOrchestrationService`.
5. В `RunStepService` остались:
- tick-loop и bounded-iterations policy;
- node failure handling + auto-retry policy;
- transition orchestration (`applyTransition`);
- run cancellation checks;
- parsing/validation flow snapshot, необходимая для transition safety.

## Фактическая декомпозиция

### Вынесено из RunStepService

- `AiNodeExecutionService`
  - template rendering
  - session selection / rework context
  - coding agent resolution
  - process execution + audit payloads
  - step-summary processing and route transition decisions

- `CommandNodeExecutionService`
  - command args resolution
  - process execution
  - declared artifacts materialization/validation hooks
  - step-summary validation and transition decisions

- `RunGateOrchestrationService`
  - `skipOrOpenGate(...)`
  - `completeTerminalNode(...)`
  - gate payload/open flow
  - terminal status derivation from audit stream

## Обновлённый DoD 2.2

- [x] Основная бизнес-ветка `ai`/`command` не находится в `RunStepService`.
- [x] `RunStepService` превращён в orchestration-first сервис.
- [x] `./gradlew test` зелёный.
- [~] LOC < 350: не выполнено, текущий результат **398 LOC** (принят по решению команды как компромисс качества/читаемости).

## Остаточный бэклог внутри 2.2 (опционально)

1. Свести `RunStepService` к ~330-360 LOC:
- вынести `parseFlowSnapshot/requireNode` в отдельный `RunFlowSnapshotResolver`.
2. Вынести `NodeFailureException` в отдельный shared класс execution-layer и убрать nested class.
3. Ужать retry-policy блок в отдельный `NodeRetryPolicyService`.

## Риски

1. Много мест завязано на `RunStepService.NodeFailureException` как на формат ошибки + audit event type.
2. Дополнительное сжатие LOC без аккуратной миграции exception contract может дать регрессию в событиях аудита.
