# BMAD v6 · Brownfield Feature Delivery

HGSDLC-flow для brownfield-реализации, тестирования и release по BMAD v6
(выбор эпиков + шаги 13–22). Предшественник:
[`bmad-brownfield-feature-planning-flow`](../bmad-brownfield-feature-planning-flow/1.0).

## Предусловия

Запусти на том же project workspace после успешного planning-flow. Обязательны:

- `_bmad-output/implementation-artifacts/sprint-status.yaml`
- `_bmad-output/planning-artifacts/epics.md`
- `_bmad-output/implementation-artifacts/brownfield-handoff.yaml` (желательно)
- `_bmad-output/planning-artifacts/architecture/architecture-*/architecture-delta.md`
  (желательно)
- `_bmad-output/test-artifacts/test-design-qa.md` (желательно)
- `_bmad-output/test-artifacts/test-design-architecture.md` (желательно)
- `_bmad-output/test-artifacts/test-design/handoff.md` (желательно — testability
  concerns для story prep)
- `_bmad-output/planning-artifacts/prds/prd-*/prd.md` (нужен correct-course)

Runtime-связи между flow нет: только общие project-scope файлы.

## Принципы

- Человек сначала выбирает эпик(и) спринта в работу (`ai-list-epics` →
  `human-select-epics`): per-story цикл и батч-интеграция работают только по
  отмеченным эпикам, остальные stories run не трогает. Эпики с незакрытыми
  зависимостями от других эпиков агент в предвыбор не ставит.
- Per-story цикл последовательный: story → ATDD → implement → code review →
  automation → trace/NFR → router. Порядок канонический для BMAD: atdd до
  dev-story, code review сразу после реализации, automate — после принятого
  ревью (расширяет guardrail-покрытие по уже проверенному коду).
- Интеграционный отчёт и гейт мержа — ОДИН на весь батч выбранных эпиков, а
  не на каждую story: `ai-route-story-cycle` решает после каждой story, есть
  ли ещё незавершённые (`on_next_story`) или все дошли минимум до review
  (`on_release` → `ai-integration-report` → `human-approve-integration` →
  `ai-mark-batch-done`). Это даёт один PR-мерж на батч вместо мержа на каждую
  story.
- `sprint-status.yaml` — SoT в run-baton (передаётся между нодами цикла по
  run-scope), а не в каноне project: канон `_bmad-output/.../sprint-status.yaml`
  синхронизируется только в `ai-mark-batch-done` (после мержа) и в конце
  `ai-retrospective`. Это защита от потери прогресса при откате checkpoint
  project-дерева в середине батча.
- ATDD — это red-фаза TDD, как в каноне bmad-testarch-atdd: помимо сценариев
  генерируются выключенные scaffold-тесты (`test.skip`) + factory/fixture
  заготовки; dev-story снимает skip и доводит их до зелёного, automate
  дополняет покрытие сверх acceptance-сценариев.
- Раскладка тестов не хардкодится: ноды берут её из `AGENTS.md` проекта
  (структура каталогов + Testing Guidelines) и существующих тестов того же
  уровня. Unit-тесты идут в unit-корень проекта, acceptance/integration/e2e
  (ATDD-скаффолды и guardrail automate) — в тестовый корень для автотестов;
  в каталоги production-кода тесты не кладутся. Если AGENTS.md/конвенция не
  задают место однозначно — ATDD выносит скаффолд inline в atdd-scenarios.md,
  а dev-нода материализует его при реализации.
- Тест-трек принадлежит TEA-нодам (`ai-prepare-atdd` — scaffolds,
  `ai-automate-tests` — расширение). `ai-implement-story` в тестах трогает
  ТОЛЬКО ATDD-скаффолды своей story (green) и новые unit-тесты для своего
  кода; рефакторить/«чинить» чужой тест-сьют ему запрещено. Падение регрессии
  из-за смены поведения — точечная правка ассерции или open question, не
  массовое редактирование тестов.
- `ai-automate-tests` — зеркальная граница: пишет ТОЛЬКО тесты и fixtures,
  production-код не трогает; вскрытый тестом баг фиксирует находкой в
  automation-summary, а не правкой кода.
- Зоны ревью не пересекаются (каждая нода — только свою часть, следующие
  видят отчёт предыдущей):
  - `ai-code-review` — корректность и чистота КОДА по diff;
  - `ai-trace-nfr` — ПОКРЫТИЕ (traceability AC/ATDD, test-quality) и NFR;
  - `ai-integration-report` — ИНТЕГРАЦИЯ и готовность к мержу ВСЕГО БАТЧА;
    агрегирует per-story canonical-файлы code-review/trace-nfr КАЖДОЙ story
    батча (не только последней), код и покрытие заново не проверяет.
- Human-гейтов четыре: `human-select-epics` (human_input, выбор эпиков) +
  `human-approve-story-atdd` (per-story) + `human-approve-integration`
  (per-batch) + `human-approve-release` (per-sprint). Code review и trace/NFR —
  авто-гейты; их отчёты человек видит на batch integration-гейте.
- В `_bmad-output` хранятся **только канонические BMAD/TEA-файлы**; рабочие
  копии нод (current-story.md, atdd-scenarios.md, retro-notes.md,
  release-decision.md и все отчёты) живут в run-scope и в проект не
  дублируются. Канонический набор:
  - story: `_bmad-output/implementation-artifacts/<story-key>.md` в корне
    implementation-artifacts (по этому пути их находят create-story,
    dev-story и retrospective; bookkeeping dev-story ведётся в нём);
  - ATDD: `_bmad-output/test-artifacts/atdd-checklist-<story-key>.md`;
  - automation: `_bmad-output/test-artifacts/automation-summary.md`;
  - code review: `_bmad-output/implementation-artifacts/code-review-<story-key>.md`
    (по одному на story — `ai-integration-report` собирает их все для батча);
  - trace/NFR: `_bmad-output/test-artifacts/trace-nfr-<story-key>.md`
    (аналогично, по одному на story);
  - correct-course: `_bmad-output/planning-artifacts/sprint-change-proposal.md`;
  - retro: `_bmad-output/implementation-artifacts/epic-N-retro-<date>.md`
    (по одному файлу на каждый эпик батча);
  - sprint-status: `_bmad-output/implementation-artifacts/sprint-status.yaml`
    (канон синхронизируется только в `ai-mark-batch-done` и `ai-retrospective`
    — в остальных нодах цикла живёт в run-baton).
  Динамические имена (story-key, epic-N) платформа не валидирует — они
  обязательны по инструкции ноды.
- Прогон регрессии — часть `bmad-dev-story` (шаги 7 и 9 workflow: full regression
  suite, HALT при падении). Отдельной command-ноды для тестов в flow нет: в этой
  brownfield-архитектуре (backend + frontend в разных подпапках, без корневого
  test-раннера) автоопределение раннера в корне workspace всегда давало
  `RUNNER=none` и молча пропускало прогон — раньше это создавало ложное чувство
  защиты через `on_tests_failed`, которая никогда не срабатывала.
- Critical/high находки code review возвращают на `ai-implement-story` (до 2 попыток);
  при этом ревью-нода дописывает находки в канонический story-файл
  (`Senior Developer Review (AI)` + `Review Follow-ups (AI)`) — штатный
  review-continuation механизм `bmad-dev-story`.
- По завершении story dev-агент делает **локальный** git commit в run workspace —
  так diff каждой story отделён от предыдущих (база для code review —
  `baseline_commit` из frontmatter story-файла).
- Git merge / PR / tag / push — **только вручную** через human gates.
- AI-ноды работают в headless mode; каждая ai-нода использует вендоренные
  skills через `skill_refs`:
  - story prep → `bmad-create-story`;
  - implement → `bmad-dev-story` + персона `bmad-agent-dev` (Amelia);
  - ATDD / automation / trace-NFR / integration report → `bmad-tea`
    (persona + knowledge-фрагменты; testarch-workflow-скиллы не упакованы);
  - code review → `bmad-review-adversarial-general@1.0` + `bmad-review-edge-case-hunter@1.0`
    (только `@1.0` завендорен в каталоге; ни один из скиллов не проставляет
    severity — flow-нода классифицирует находки сама по явной шкале critical/
    high/medium/low, описанной в инструкции ноды);
  - correct-course → `bmad-correct-course` (batch, propose → apply в одном прогоне);
  - router (`ai-route-story-cycle`) и release decision (`ai-release-decision`) —
    **без BMAD-скилла**: `bmad-sprint-planning` не подходит (его единственный
    workflow регенерирует `sprint-status.yaml` из epics, что прямо противоречит
    read-only задаче обеих нод), а подходящий по смыслу `bmad-sprint-status` в
    этот каталог не завендорен. Обе ноды работают по самодостаточной inline-
    инструкции;
  - retro → `bmad-agent-pm` (персона без жёсткого workflow — не конфликтует с
    ретро-задачей, тот же паттерн переиспользования, что и у `bmad-tea`).
  Inline artifact contract в инструкции ноды всегда побеждает.

## Карта нод

| Шаг | Нода | Тип |
|---|---|---|
| 0 | `ai-list-epics` → `human-select-epics` (выбор эпиков в работу) | ai / human_input |
| 13–15 | `ai-create-story` → `ai-prepare-atdd` → `human-approve-story-atdd` | ai / ai / human_approval |
| 17 | `ai-implement-story` (регрессия прогоняется внутри `bmad-dev-story`) | ai |
| 18 | `ai-code-review` — авто-gate (rework → implement, до 60 за спринт) | ai dynamic |
| 16 | `ai-automate-tests` (после ревью — расширение покрытия) | ai |
| 19 | `ai-trace-nfr` — без гейта, отчёт идёт на роутер цикла | ai |
| router | `ai-route-story-cycle` (следующая story / correct-course / release всего батча) | ai dynamic |
| 20 | `ai-integration-report` → `human-approve-integration` (один quality-гейт на батч) | ai / human_approval |
| bookkeeping | `ai-mark-batch-done` (проставляет done, синхронизирует канон) | ai |
| escalate | `ai-correct-course` | ai dynamic |
| 21 | `ai-release-decision` → `human-approve-release` | ai / human_approval |
| 22 | `ai-retrospective` → `terminal-complete` (без гейта) | ai |
| end | `terminal-complete` / `terminal-failed` / `terminal-replanning-required` | terminal |

## Маршрутизация

```text
human-select-epics
  └─ ai-route-story-cycle          (первый вход — read-only проверка, может сразу on_release при resume)

ai-implement-story
  └─ ai-code-review (авто-gate)
       ├─ on_proceed → ai-automate-tests → ai-trace-nfr → ai-route-story-cycle
       └─ on_rework  → ai-implement-story          (max_loop_count: 60 — бюджет на весь спринт)

ai-trace-nfr
  └─ ai-route-story-cycle                          (max_loop_count: 20 — back-edge story-цикла)
       ├─ on_next_story      → ai-create-story
       ├─ on_correct_course → ai-correct-course
       ├─ on_release        → ai-integration-report → human-approve-integration
       │                                                 ├─ on_approve → ai-mark-batch-done → ai-release-decision
       │                                                 └─ on_rework  → ai-correct-course
       └─ on_abort          → terminal-failed

ai-correct-course
  ├─ on_resume_story → ai-route-story-cycle      (max_loop_count: 10)
  └─ on_new_delta    → terminal-replanning-required
                       (перезапусти bmad-brownfield-feature-planning-flow)
```

## Использование

1. Заверши planning-flow и убедись, что handoff/sprint-status на месте.
2. Импортируй delivery-flow и BMAD skills (`coding_agent: opencode`).
3. Запусти run (можно передать `feature_request` для контекста).
4. На `human-select-epics` выбери эпик(и) в работу (агент предлагает
   предвыбор с учётом зависимостей между эпиками).
5. Проходи human gates; Git-чеклисты — вручную. Мерж и релиз-гейт — один
   раз на весь батч выбранных эпиков, не на каждую story.
6. При `terminal-replanning-required` перезапусти planning-flow, затем снова delivery.

## Metadata

- **ID:** `bmad-brownfield-feature-delivery-flow`
- **Version:** `1.0`
- **Coding agent:** `opencode`
- **Risk level:** high
- **Approval status:** draft
- **Previous flow:** `bmad-brownfield-feature-planning-flow@1.0`
