# Рефакторинг God-классов — индекс

Полный контекстный план: `/Users/nick/.claude/plans/context-backend-majestic-pony.md`

## Текущий статус (2026-05-15)

| Фаза | Статус | Факт |
|---|---|---|
| 2.1 RuntimeStepTxService split | ✅ | `RuntimeStepTxService` удалён, инъекций нет |
| 2.2 RunStepService slim orchestrator | ✅ (компромисс по LOC) | `RunStepService` **398 LOC**, AI/command-ветка вынесена |
| 2.3 RunLifecycleService thin orchestration | ✅ | `RunLifecycleService` **298 LOC** |
| 2.4 GateDecisionService slim | ✅ | `GateDecisionService` **260 LOC**, procedural-группы вынесены |
| 2.5 PublicationService decomposition | ✅ | `PublicationService` делегирует в `Skill/Rule/FlowPublicationStrategy` |
| 2.6 SettingsService decomposition | ✅ (компромисс по LOC) | `SettingsService` делегирует в `SystemSettingStore` + `RuntimeSettingsAssembler` |

## Текущие размеры ключевых классов

| Класс | LOC |
|---|---:|
| `RunStepService` | 398 |
| `RunLifecycleService` | 298 |
| `GateDecisionService` | 260 |
| `PublicationService` | 141 |
| `SettingsService` | 381 |

## Что сделано в фазах 2.2–2.4

1. `RunStepService` очищен до orchestration-ядра (tick-loop/retry/transition), AI и command вынесены.
2. `RunLifecycleService` утоньшён до orchestration API (`create/start/resume/cancel/retry/give-up/recover`).
3. `GateDecisionService` утоньшён до decision-layer (`submit/approve/rework`):
- policy-блок (flow parsing, role/session/checkpoint правила) вынесен в `GateDecisionPolicyService`;
- transition orchestration вынесен в `GateTransitionService`;
- input-submission orchestration вынесен в `GateSubmissionValidator`.

## Верификация

- `cd backend && ./gradlew test` — зелёный.

## Следующие фазы

1. Завершить cleanup `SettingsService` до целевого LOC (текущий компромисс: 381).
