# BMAD v6 · Brownfield Feature Planning

HGSDLC-flow для brownfield-планирования по BMAD v6.
После утверждения sprint plan flow завершается; реализация и тесты идут в
отдельном [`bmad-brownfield-feature-delivery-flow`](../bmad-brownfield-feature-delivery-flow/1.0).

## Принципы

- Не создавать PRD/архитектуру с нуля — только дельта поверх существующей системы.
- Перед анализом flow инициализирует Git submodules рекурсивно, если в корне
  проекта есть `.gitmodules`; проект без submodules проходит шаг без изменений.
  Ошибка инициализации (включая отсутствие доступа) оставляет предупреждение
  в логе и не останавливает flow. Анализ продолжается по доступным исходникам
  с указанием недоступных submodules как ограничения проверки.
- AS-IS проверяется по затронутому коду, контрактам, схемам и тестам. Аналитик
  сохраняет источники, assumptions и пробелы проверки в `feature-analysis.md`;
  архитектор уточняет их перед проектированием, декомпозиция использует эти данные.
  `project-context.md` — опциональный источник правил, а не замена проверки кода.
  Недоступные обязательные источники и противоречия явно выносятся на human gate.
- PRD-контракт BMAD: Update меняет выбранный существующий `prd.md` на месте.
  Документ может находиться в корне проекта или во вложенном каталоге; точный
  project-relative путь подтверждается на первом human gate. При нескольких PRD
  неоднозначность блокирует flow; candidate-копии не создаются. Все FR/NFR/Acceptance Criteria
  остаются в `prd.md`, а `.memlog.md` обязателен как журнал решений.
  `addendum.md` — только optional companion для supporting depth, а не
  альтернатива PRD. Validate пишет рядом `validation-report.md` (+ HTML), после
  чего человек принимает решение на gate; отдельная нода Finalize переводит
  утверждённый `prd.md` из `draft` в `final`.
- Architecture-контракт BMAD:
  - feature-level `architecture-delta.md` живёт в workspace
    `_bmad-output/planning-artifacts/architecture/architecture-<project>-<date>/`;
  - существующий `ARCHITECTURE-SPINE.md` используется только как read-only набор
    инвариантов; delta-нода его не создаёт и не изменяет;
  - readiness remediation через **Correct Course** может мутировать delta/spine/epics
    только по одобренному Sprint Change Proposal.
- Канонический порядок BMAD TEA: system-level test design идёт **до** декомпозиции;
  TEA handoff (`_bmad-output/test-artifacts/test-design/handoff.md`) — обязательный
  вход `create-epics-and-stories`.
- Headless-вызов skills: блок `HGSDLC headless invocation` + `HGSDLC artifact contract`.
- AI создаёт артефакты; человек утверждает ключевые решения.
- Approve утверждает текущий документ. Новые решения, меняющие требования,
  архитектуру или AC, сначала вносятся через Rework; AI получает и
  `rework_instruction`, и `comment`. Нерешённые phase-blockers не допускают
  перехода дальше; неблокирующие вопросы остаются с owner и условием возврата.
  PRD Close возвращает `on_blocked` на PRD-gate при недостающем решении или
  необоснованном waiver, сохраняя draft. Это решение AI по содержимому,
  а не серверная проверка заполнения комментария.
- Downstream-ноды используют PRD, выбранный в `ai-update-prd`, через `node_id`;
  наличие других PRD в проекте не меняет выбранный документ. Sprint planning
  получает PRD и architecture delta явно для заполнения handoff.
- Общий контекст проекта AI читает с диска: `project-context.md` при наличии,
  применимые `ARCHITECTURE-SPINE.md` — с фиксацией путей в architecture delta.
  Следующие AI-шаги читают spine по этим путям; неоднозначность выбора,
  недоступные источники и конфликты становятся blockers для human gate.
  Эти фоновые документы не дублируются в `execution_context` AI-нод;
  обязательные входы, ссылки на выбранные документы фичи и контекст human gates
  сохраняются.
- Новые stories имеют заголовок `### Story 1.1: user-login`; русское название
  находится под заголовком. Номер и slug сохраняются при rework, поэтому
  `sprint_plan.py` воспроизводит тот же ключ. Перед записью tracking выполняется
  dry-run; потерянные ключи, ошибки разбора и не-ASCII ключи требуют разрешения
  конфликта без сброса существующего прогресса.
- Git merge / PR — **только вручную** через human gates.

## Карта нод

| Фаза | Нода | Тип |
|---|---|---|
| Workspace bootstrap | `command-init-git-submodules` | command |
| Feature analysis | `ai-analyze-feature` → `human-confirm-feature-analysis` | ai / human_input |
| PRD update | `ai-update-prd` → `ai-validate-prd` | ai |
| PRD validation | `ai-validate-prd` → `human-approve-prd-draft` | ai / human_approval |
| PRD finalize | `human-approve-prd-draft` → `ai-finalize-prd` | human_approval / ai |
| Architecture delta | `ai-architecture-delta` → `human-approve-architecture-delta` | ai / human_approval |
| Test design | `ai-test-design` → `human-approve-test-design` | ai / human_approval |
| Epics | `ai-decompose-epics` → `human-approve-epics` | ai / human_approval |
| Readiness | `ai-gate-check` → `human-approve-readiness` | ai / human_approval |
| Correct Course | Rework → `ai-gate-check` → `ai-prepare-correct-course` → `ai-generate-change-proposal` → `human-approve-change-proposal` → `ai-apply-change-proposal` → повторный `ai-gate-check` | ai / human_approval |
| Sprint planning | `ai-sprint-planning` → `human-approve-sprint-plan` | ai / human_approval |
| end | `terminal-complete` (единый sink, включая failure) | terminal |

### Correct Course

Rework возвращает в уже выполненную `ai-gate-check`: runtime требует предыдущую
попытку целевой ноды. После обновления отчётов её динамический `on_correct_course`
впервые входит в ветку корректировки. Apply записывает `readiness_rework_attempt`
в step-summary, поэтому после применения пакет возвращается на human gate;
старое решение Rework не запускает новую корректировку автоматически.

При Rework readiness (включая замечания к PASS/CONCERNS) flow фиксирует режим batch:
агент переносит verdict и оба поля замечаний человека в decision seed и готовит
`sprint-change-proposal.md`, человек утверждает, агент применяет правки
(включая architecture/epics при необходимости) и снова запускает IR.

Proposal включает зависимые правки в test-design, TEA handoff и epics.
Apply повторно проверяет затронутые документы их BMAD-скиллами. Для изменённого
PRD обновляются оба validation report и memlog; Close возвращает `status: final`
только при отсутствии phase-blockers, critical findings и broken dimensions,
на основании одобренного proposal. Иначе PRD остаётся draft.
Результаты проверок и неприменённые пункты попадают в apply-summary и повторный
readiness. Незакрытые блокеры, устаревшие зависимые документы или draft PRD после
Correct Course дают FAIL и требуют следующего proposal.

Skill: [`bmad-correct-course@1.0`](../../skills/bmad-correct-course/1.0).

## Handoff → delivery

После `human-approve-sprint-plan` вручную запусти
`bmad-brownfield-feature-delivery-flow` на том же project workspace.

Обязательные project-артефакты:

- `_bmad-output/implementation-artifacts/sprint-status.yaml`
- `_bmad-output/implementation-artifacts/brownfield-handoff.yaml` — манифест с
  точными путями PRD, architecture-delta, epics, test-design и sprint-status;
  YAML-комментарии сохраняют verdict readiness и обоснование принятых рисков
- `_bmad-output/planning-artifacts/epics.md`
- `_bmad-output/planning-artifacts/architecture/architecture-*/architecture-delta.md`
- `_bmad-output/test-artifacts/test-design-qa.md`
- `_bmad-output/test-artifacts/test-design-architecture.md`

Runtime-связи между flow нет: только общие project-scope файлы.

## Ключевые артефакты

**Run scope:** `feature-analysis.md`,
`readiness-report.md`,
`correct-course-decision.md`, `sprint-change-proposal.md`,
`correct-course-apply-summary.md`

**Project scope:** PRD workspace, architecture-delta, `ARCHITECTURE-SPINE.md`
(при spine promotion и Correct Course apply), system-level test-design + TEA handoff, `epics.md`,
`sprint-status.yaml`, `brownfield-handoff.yaml`,
архивы `_bmad-output/planning-artifacts/readiness/run-<run-id>/…` и
`_bmad-output/planning-artifacts/change-proposals/run-<run-id>/…`.

## Использование

1. Импортируй flow и BMAD skills из `docs/aidlc/skills/bmad-*`
   (включая `bmad-correct-course`).
2. Запусти run с `feature_request` = описание фичи / ticket id.
3. Проходи human gates; выполняй Git-чеклисты вручную до Approve.
4. При FAIL readiness пройди Correct Course (proposal → apply) и
   повторный gate-check.
5. После успеха запусти delivery-flow на том же репозитории.

## Metadata

- **ID:** `bmad-brownfield-feature-planning-flow`
- **Version:** `1.0`
- **Coding agent:** `opencode`
- **Risk level:** high
- **Approval status:** draft
- **Next flow:** `bmad-brownfield-feature-delivery-flow@1.0`
