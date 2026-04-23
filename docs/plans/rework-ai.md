Какой из вариантов реализации предпочитаешь?

  1. A: on_rework на AI-ноде (Recommended)
     Минимум нового кода. Критик — обычная AI-нода с on_rework. Переиспользует весь существующий rework-плюминг
     (pending_rework_instruction, session policy, checkpoint rollback). Новая логика только в одном месте —
     RunStepService.executeAiNode.
  2. B: новый kind ai_review
     Явный gate-подобный тип с on_approve / on_rework / max_iterations + обязательной JSON-схемой ответа. Больше кода
     (валидатор, schema, executor, UI), но семантика очевиднее и открывает путь к другим автогейтам (command_review,
     тесты-как-гейт).
  3. C: условные переходы в YAML
     Обобщённое поле transitions: [{when: JSONPath, target: ...}]. Максимальная гибкость (3+ ветки), но сильно больше
     работы и похоже на недо-DSL. Пока избыточно для writer/critic.
  4. D: router-нода после критика
     Критик — обычная AI-нода, за ней отдельная router-нода читает step-summary и маршрутизирует. Удваивает число
     узлов, всё равно требует движок условий.
  5. Type something.
───────────────────────────────────────────────────────────────────────────────────────────────────────────────────────
❯ 6. Chat about this
  7. Skip interview and plan immediately

Enter to select · Tab/Arrow keys to navigate · ctrl+g to edit in VS Code · Esc to cancel
   │ ⎿  Done
   └ AI node and gate/rework mechanics · 26 tool uses · 119.6k tokens
     ⎿  Done

⏺ Я собрал детальную картину архитектуры. Теперь напишу анализ вариантов в планфайл.

⏺ Updated plan
  ⎿  /plan to preview

⏺ Черновик вариантов в планфайле готов. Перед тем как оформлять финальный документ, хочу свериться по ключевым
  развилкам дизайна.
  ⎿  Tool use rejected

⏺ Что именно хочешь уточнить по этим трём развилкам? Могу:

  - По варианту реализации (A/B/C/D) — объяснить подробнее как конкретно писать YAML в каждом варианте, что увидит
  пользователь в UI редактора flow, или сравнить стоимость разработки.
  - По формату ответа критика — показать конкретные JSON-примеры, как runtime будет это парсить, или обсудить что проще
   писать skill-автору.
  - По лимиту итераций — обсудить кейсы когда что лучше (например что происходит если downstream — это ещё одна AI-нода
   vs человек), или как это сочетается с существующим max_failure_transitions.

  Какие вопросы / сомнения у тебя есть? Или хочешь что-то добавить к условиям задачи (например, нужна ли поддержка N
  критиков, нужно ли человеческое подтверждение перед final approve, и т.п.)?

✻ Worked for 7m 30s

❯ как бы работал 1 вариант?

⏺ Разберу вариант A на конкретном примере.

  YAML flow

  id: writer-critic-loop-flow
  version: "1.0"
  start_node_id: ai-write-code
  rule_refs:
    - java-backend-coding-standards@1.0

  nodes:
    - id: ai-write-code
      title: Написать код фичи
      type: ai
      checkpoint_before_run: true
      execution_context:
        - type: artifact_ref
          path: user_request        # если loop — сюда прилетит rework_instruction
          scope: run
          transfer_mode: by_ref
      instruction: |
        Реализуй фичу согласно feature_request.
        Пиши код в src/main/java/...
      skill_refs:
        - tdd-java-implementation@1.0
      produced_artifacts:
        - scope: project
          path: src/main/java/**/*.java
          required: true
      on_success: ai-review-code      # после написания — на ревью
      on_failure: terminal-fail

    - id: ai-review-code
      title: Критическое ревью кода
      type: ai
      max_rework_iterations: 5         # <<< новое поле
      execution_context:
        - type: artifact_ref
          node_id: ai-write-code
          path: src/main/java/**/*.java
          scope: project
          transfer_mode: by_ref
      instruction: |
        Ты критик-ревьюер. Прочитай код, написанный writer-нодой.
        Найди проблемы. В step-summary.json укажи:
          verdict: "approve" | "rework"
          issues: [{severity: "critical"|"minor", file, line, message}]
          rework_instruction: "конкретика что исправить" (только если verdict=rework)
        Правило: критично = баг / нарушение контракта / утечка / security.
        Стиль/именование = minor.
      skill_refs:
        - code-review-critic@1.0
      on_success: terminal-done         # verdict=approve (или лимит исчерпан) → дальше
      on_failure: ai-write-code         # <<< когда лимит выбит — по on_failure назад на writer
      on_rework:
        next_node: ai-write-code        # <<< новое: допустимо для AI-ноды

    - id: terminal-done
      type: terminal
    - id: terminal-fail
      type: terminal

  Ключевой момент: критик — обычная AI-нода, просто у неё дополнительно разрешён on_rework.

  Что делает агент-критик

  Критик запускается как обычный Claude/Qwen/Gigacode (через CodingAgentStrategy). В конце работы он обязан дописать
  step-summary.json (этот файл уже существует сегодня):

  {
    "step_id": "ai-review-code",
    "attempt": 1,
    "status": "completed",
    "verdict": "rework",
    "issues": [
      {"severity": "critical", "file": "UserService.java", "line": 42,
       "message": "NPE: user.getEmail() без null-check"},
      {"severity": "minor", "file": "UserService.java",
       "message": "naming: getUsr → getUser"}
    ],
    "rework_instruction": "Добавь null-check на user перед getEmail() в UserService.java:42. Переименуй getUsr →
  getUser.",
    "actions": ["reviewed 3 files"]
  }

  Что runtime делает после критика

  Всё происходит в RunStepService.executeAiNode — одно новое место:

  AI критик отработал → step-summary.json прочитан
      ↓
  Если у ноды есть on_rework И verdict == "rework":
      loops = countByRunIdAndNodeIdAndStatus(runId, "ai-review-code", SUCCEEDED)
      если loops >= max_rework_iterations (=5):
          audit "ai_rework_loop_exhausted"
          → applyTransition(on_failure)   → ai-write-code (по твоему выбору on_failure)
                                             либо on_success → terminal-done
      иначе:
          replacePendingReworkInstruction(runId, rework_instruction)
          audit "ai_rework_requested"
          markNodeExecutionSucceeded(critic execution)
          → applyTransition(on_rework.next_node)  → ai-write-code
  Иначе:
      → applyTransition(on_success)   → terminal-done

  Что видит writer-нода на второй итерации

  Движок уже умеет это сегодня — через pending_rework_instruction + AgentPromptBuilder.taskIsRework:

  - current_node_id = ai-write-code, создаётся новый NodeExecutionEntity с attempt_no = 2, новый каталог
  .hgsdlc/nodes/ai-write-code/attempt-2/.
  - AgentPromptBuilder видит run.pending_rework_instruction != null → переключается в rework-режим:
    - Task = тот самый rework_instruction от критика: "Добавь null-check... Переименуй getUsr..."
    - Исходная instruction ноды ("Реализуй фичу...") демотируется в секцию "node_instruction_context".
    - Workflow progress секция покажет предыдущие итерации.
  - Session policy: если pending_rework_session_policy = RESUME_PREVIOUS_SESSION — writer продолжит тот же Claude
  session (помнит свой предыдущий код). Default можно взять resume.
  - Если checkpoint_before_run=true + keep_changes=false — git reset к чекпоинту до первой попытки writer (откат всех
  правок). При keep_changes=true — код остаётся, правятся поверх. Для AI-loop логичнее keep_changes=true по умолчанию.
  - Writer заканчивает → on_success → снова ai-review-code с attempt_no=2.

  Трассировка одного полного цикла

  Попытка 1:
    ai-write-code   attempt=1  → написал код       → on_success
    ai-review-code  attempt=1  → verdict=rework    → on_rework (instruction staged)

  Попытка 2:
    ai-write-code   attempt=2  → получил rework_instruction
                                → поправил код      → on_success
    ai-review-code  attempt=2  → verdict=rework    → on_rework

  Попытка 3:
    ai-write-code   attempt=3  → поправил          → on_success
    ai-review-code  attempt=3  → verdict=approve   → on_success → terminal-done

  Если же на попытке 5 критик всё ещё rework:
    ai-review-code  attempt=5, SUCCEEDED count=5, max=5
                               → on_failure → ai-write-code либо → terminal-fail
                               + audit ai_rework_loop_exhausted

  Что реально меняется в коде

  ┌──────────────────────────────┬──────────────────────────────────────────────────────────────────────────────────┐
  │             Файл             │                                    Изменение                                     │
  ├──────────────────────────────┼──────────────────────────────────────────────────────────────────────────────────┤
  │ schemas/node-ai.schema.json  │ разрешить on_rework и max_rework_iterations                                      │
  ├──────────────────────────────┼──────────────────────────────────────────────────────────────────────────────────┤
  │ FlowValidator.java           │ для AI-ноды: если есть on_rework → валидировать target + требовать on_failure    │
  │                              │ (для escape)                                                                     │
  ├──────────────────────────────┼──────────────────────────────────────────────────────────────────────────────────┤
  │ NodeModel.java               │ новое поле maxReworkIterations                                                   │
  ├──────────────────────────────┼──────────────────────────────────────────────────────────────────────────────────┤
  │ RunStepService.executeAiNode │ +20–30 строк: парсинг verdict из step-summary, проверка лимита, вызов            │
  │                              │ replacePendingReworkInstruction + applyTransition("on_rework")                   │
  ├──────────────────────────────┼──────────────────────────────────────────────────────────────────────────────────┤
  │ Новые audit events           │ ai_rework_requested, ai_rework_loop_exhausted                                    │
  └──────────────────────────────┴──────────────────────────────────────────────────────────────────────────────────┘

  Без изменений: RuntimeStepTxService, AgentPromptBuilder, NodeExecutionRouter, GateDecisionService. Миграций Liquibase
   нет.

  Что увидит пользователь во flow-редакторе (сегодня)

  У AI-критика появится третий исходящий handle (помимо on_success/on_failure) — on_rework. Ручная доработка
  FlowEditor.jsx нужна, но небольшая — хэндл on_rework уже рисуется для human_approval, нужно включить его и для AI-нод
   с max_rework_iterations.

  ---
  Что-то тут вызывает сомнения или хочешь рассмотреть ещё какой-то срез варианта A?

✻ Baked for 46s

───────────────────────────────────────────────────────────────────────────────────────────────────────────────────────
❯
───────────────────────────────────────────────────────────────────────────────────────────────────────────────────────
  ⏸ plan mode on (shift+tab to cycle)                                                           Now using extra usage
  │ Новые audit events           │ ai_rework_requested, ai_rework_loop_exhausted                                    │
  └──────────────────────────────┴──────────────────────────────────────────────────────────────────────────────────┘

  Без изменений: RuntimeStepTxService, AgentPromptBuilder, NodeExecutionRouter, GateDecisionService. Миграций Liquibase
   нет.

  Что увидит пользователь во flow-редакторе (сегодня)

  У AI-критика появится третий исходящий handle (помимо on_success/on_failure) — on_rework. Ручная доработка
  FlowEditor.jsx нужна, но небольшая — хэндл on_rework уже рисуется для human_approval, нужно включить его и для AI-нод
   с max_rework_iterations.

  ---
  Что-то тут вызывает сомнения или хочешь рассмотреть ещё какой-то срез варианта A?

✻ Baked for 46s

───────────────────────────────────────────────────────────────────────────────────────────────────────────────────────
❯
───────────────────────────────────────────────────────────────────────────────────────────────────────────────────────
  ⏸ plan mode on (shift+tab to cycle)                                                           Now using extra usage
  ├──────────────────────────────┼──────────────────────────────────────────────────────────────────────────────────┤
  │ schemas/node-ai.schema.json  │ разрешить on_rework и max_rework_iterations                                      │
  ├──────────────────────────────┼──────────────────────────────────────────────────────────────────────────────────┤
  │ FlowValidator.java           │ для AI-ноды: если есть on_rework → валидировать target + требовать on_failure    │
  │                              │ (для escape)                                                                     │
  ├──────────────────────────────┼──────────────────────────────────────────────────────────────────────────────────┤
  │ NodeModel.java               │ новое поле maxReworkIterations                                                   │
  ├──────────────────────────────┼──────────────────────────────────────────────────────────────────────────────────┤
  │ RunStepService.executeAiNode │ +20–30 строк: парсинг verdict из step-summary, проверка лимита, вызов            │
  │                              │ replacePendingReworkInstruction + applyTransition("on_rework")                   │
  ├──────────────────────────────┼──────────────────────────────────────────────────────────────────────────────────┤
  │ Новые audit events           │ ai_rework_requested, ai_rework_loop_exhausted                                    │
  └──────────────────────────────┴──────────────────────────────────────────────────────────────────────────────────┘

  Без изменений: RuntimeStepTxService, AgentPromptBuilder, NodeExecutionRouter, GateDecisionService. Миграций Liquibase
   нет.

  Что увидит пользователь во flow-редакторе (сегодня)

  У AI-критика появится третий исходящий handle (помимо on_success/on_failure) — on_rework. Ручная доработка
  FlowEditor.jsx нужна, но небольшая — хэндл on_rework уже рисуется для human_approval, нужно включить его и для AI-нод
   с max_rework_iterations.

  ---
  Что-то тут вызывает сомнения или хочешь рассмотреть ещё какой-то срез варианта A?

✻ Baked for 46s

───────────────────────────────────────────────────────────────────────────────────────────────────────────────────────
❯
───────────────────────────────────────────────────────────────────────────────────────────────────────────────────────
  ⏸ plan mode on (shift+tab to cycle)                                                           Now using extra usage
  │             Файл             │                                    Изменение                                     │
  ├──────────────────────────────┼──────────────────────────────────────────────────────────────────────────────────┤
  │ schemas/node-ai.schema.json  │ разрешить on_rework и max_rework_iterations                                      │
  ├──────────────────────────────┼──────────────────────────────────────────────────────────────────────────────────┤
  │ FlowValidator.java           │ для AI-ноды: если есть on_rework → валидировать target + требовать on_failure    │
  │                              │ (для escape)                                                                     │
  ├──────────────────────────────┼──────────────────────────────────────────────────────────────────────────────────┤
  │ NodeModel.java               │ новое поле maxReworkIterations                                                   │
  ├──────────────────────────────┼──────────────────────────────────────────────────────────────────────────────────┤
  │ RunStepService.executeAiNode │ +20–30 строк: парсинг verdict из step-summary, проверка лимита, вызов            │
  │                              │ replacePendingReworkInstruction + applyTransition("on_rework")                   │
  ├──────────────────────────────┼──────────────────────────────────────────────────────────────────────────────────┤
  │ Новые audit events           │ ai_rework_requested, ai_rework_loop_exhausted                                    │
  └──────────────────────────────┴──────────────────────────────────────────────────────────────────────────────────┘

  Без изменений: RuntimeStepTxService, AgentPromptBuilder, NodeExecutionRouter, GateDecisionService. Миграций Liquibase
   нет.

  Что увидит пользователь во flow-редакторе (сегодня)

  У AI-критика появится третий исходящий handle (помимо on_success/on_failure) — on_rework. Ручная доработка
  FlowEditor.jsx нужна, но небольшая — хэндл on_rework уже рисуется для human_approval, нужно включить его и для AI-нод
   с max_rework_iterations.

  ---
  Что-то тут вызывает сомнения или хочешь рассмотреть ещё какой-то срез варианта A?

✻ Baked for 46s

───────────────────────────────────────────────────────────────────────────────────────────────────────────────────────
❯
───────────────────────────────────────────────────────────────────────────────────────────────────────────────────────
  ⏸ plan mode on (shift+tab to cycle)                                                           Now using extra usage
  │             Файл             │                                     Изменение                                      │
  ├──────────────────────────────┼────────────────────────────────────────────────────────────────────────────────────┤
  │ schemas/node-ai.schema.json  │ разрешить on_rework и max_rework_iterations                                        │
  ├──────────────────────────────┼────────────────────────────────────────────────────────────────────────────────────┤
  │ FlowValidator.java           │ для AI-ноды: если есть on_rework → валидировать target + требовать on_failure (для │
  │                              │  escape)                                                                           │
  ├──────────────────────────────┼────────────────────────────────────────────────────────────────────────────────────┤
  │ NodeModel.java               │ новое поле maxReworkIterations                                                     │
  ├──────────────────────────────┼────────────────────────────────────────────────────────────────────────────────────┤
  │ RunStepService.executeAiNode │ +20–30 строк: парсинг verdict из step-summary, проверка лимита, вызов              │
  │                              │ replacePendingReworkInstruction + applyTransition("on_rework")                     │
  ├──────────────────────────────┼────────────────────────────────────────────────────────────────────────────────────┤
  │ Новые audit events           │ ai_rework_requested, ai_rework_loop_exhausted                                      │
  └──────────────────────────────┴────────────────────────────────────────────────────────────────────────────────────┘

  Без изменений: RuntimeStepTxService, AgentPromptBuilder, NodeExecutionRouter, GateDecisionService. Миграций Liquibase
  нет.

  Что увидит пользователь во flow-редакторе (сегодня)

  У AI-критика появится третий исходящий handle (помимо on_success/on_failure) — on_rework. Ручная доработка
  FlowEditor.jsx нужна, но небольшая — хэндл on_rework уже рисуется для human_approval, нужно включить его и для AI-нод с
   max_rework_iterations.

  ---
  Что-то тут вызывает сомнения или хочешь рассмотреть ещё какой-то срез варианта A?

✻ Baked for 46s

─────────────────────────────────────────────────────────────────────────────────────────────────────────────────────────
❯
─────────────────────────────────────────────────────────────────────────────────────────────────────────────────────────
  ⏸ plan mode on (shift+tab to cycle)                                                             Now using extra usage
  Что реально меняется в коде

  ┌──────────────────────────────┬──────────────────────────────────────────────────────────────────────────────────────────────────────────────┐
  │             Файл             │                                                  Изменение                                                   │
  ├──────────────────────────────┼──────────────────────────────────────────────────────────────────────────────────────────────────────────────┤
  │ schemas/node-ai.schema.json  │ разрешить on_rework и max_rework_iterations                                                                  │
  ├──────────────────────────────┼──────────────────────────────────────────────────────────────────────────────────────────────────────────────┤
  │ FlowValidator.java           │ для AI-ноды: если есть on_rework → валидировать target + требовать on_failure (для escape)                   │
  ├──────────────────────────────┼──────────────────────────────────────────────────────────────────────────────────────────────────────────────┤
  │ NodeModel.java               │ новое поле maxReworkIterations                                                                               │
  ├──────────────────────────────┼──────────────────────────────────────────────────────────────────────────────────────────────────────────────┤
  │ RunStepService.executeAiNode │ +20–30 строк: парсинг verdict из step-summary, проверка лимита, вызов replacePendingReworkInstruction +      │
  │                              │ applyTransition("on_rework")                                                                                 │
  ├──────────────────────────────┼──────────────────────────────────────────────────────────────────────────────────────────────────────────────┤
  │ Новые audit events           │ ai_rework_requested, ai_rework_loop_exhausted                                                                │
  └──────────────────────────────┴──────────────────────────────────────────────────────────────────────────────────────────────────────────────┘

  Без изменений: RuntimeStepTxService, AgentPromptBuilder, NodeExecutionRouter, GateDecisionService. Миграций Liquibase нет.

  Что увидит пользователь во flow-редакторе (сегодня)

  У AI-критика появится третий исходящий handle (помимо on_success/on_failure) — on_rework. Ручная доработка FlowEditor.jsx нужна, но небольшая —
  хэндл on_rework уже рисуется для human_approval, нужно включить его и для AI-нод с max_rework_iterations.

  ---
  Что-то тут вызывает сомнения или хочешь рассмотреть ещё какой-то срез варианта A?

✻ Baked for 46s

───────────────────────────────────────────────────────────────────────────────────────────────────────────────────────────────────────────────────
❯
───────────────────────────────────────────────────────────────────────────────────────────────────────────────────────────────────────────────────
  ⏸ plan mode on (shift+tab to cycle)                                                                                       Now using extra usage
  Что реально меняется в коде

  ┌──────────────────────────────┬────────────────────────────────────────────────────────────────────────────────────────────────────────────────────┐
  │             Файл             │                                                     Изменение                                                      │
  ├──────────────────────────────┼────────────────────────────────────────────────────────────────────────────────────────────────────────────────────┤
  │ schemas/node-ai.schema.json  │ разрешить on_rework и max_rework_iterations                                                                        │
  ├──────────────────────────────┼────────────────────────────────────────────────────────────────────────────────────────────────────────────────────┤
  │ FlowValidator.java           │ для AI-ноды: если есть on_rework → валидировать target + требовать on_failure (для escape)                         │
  ├──────────────────────────────┼────────────────────────────────────────────────────────────────────────────────────────────────────────────────────┤
  │ NodeModel.java               │ новое поле maxReworkIterations                                                                                     │
  ├──────────────────────────────┼────────────────────────────────────────────────────────────────────────────────────────────────────────────────────┤
  │ RunStepService.executeAiNode │ +20–30 строк: парсинг verdict из step-summary, проверка лимита, вызов replacePendingReworkInstruction +            │
  │                              │ applyTransition("on_rework")                                                                                       │
  ├──────────────────────────────┼────────────────────────────────────────────────────────────────────────────────────────────────────────────────────┤
  │ Новые audit events           │ ai_rework_requested, ai_rework_loop_exhausted                                                                      │
  └──────────────────────────────┴────────────────────────────────────────────────────────────────────────────────────────────────────────────────────┘

  Без изменений: RuntimeStepTxService, AgentPromptBuilder, NodeExecutionRouter, GateDecisionService. Миграций Liquibase нет.

  Что увидит пользователь во flow-редакторе (сегодня)

  У AI-критика появится третий исходящий handle (помимо on_success/on_failure) — on_rework. Ручная доработка FlowEditor.jsx нужна, но небольшая — хэндл
  on_rework уже рисуется для human_approval, нужно включить его и для AI-нод с max_rework_iterations.

  ---
  Что-то тут вызывает сомнения или хочешь рассмотреть ещё какой-то срез варианта A?

✻ Baked for 46s

─────────────────────────────────────────────────────────────────────────────────────────────────────────────────────────────────────────────────────────
❯
─────────────────────────────────────────────────────────────────────────────────────────────────────────────────────────────────────────────────────────
  ⏸ plan mode on (shift+tab to cycle)                                                                                             Now using extra usage
  Что реально меняется в коде

  ┌──────────────────────────────┬─────────────────────────────────────────────────────────────────────────────────────────────────────────────────────┐
  │             Файл             │                                                      Изменение                                                      │
  ├──────────────────────────────┼─────────────────────────────────────────────────────────────────────────────────────────────────────────────────────┤
  │ schemas/node-ai.schema.json  │ разрешить on_rework и max_rework_iterations                                                                         │
  ├──────────────────────────────┼─────────────────────────────────────────────────────────────────────────────────────────────────────────────────────┤
  │ FlowValidator.java           │ для AI-ноды: если есть on_rework → валидировать target + требовать on_failure (для escape)                          │
  ├──────────────────────────────┼─────────────────────────────────────────────────────────────────────────────────────────────────────────────────────┤
  │ NodeModel.java               │ новое поле maxReworkIterations                                                                                      │
  ├──────────────────────────────┼─────────────────────────────────────────────────────────────────────────────────────────────────────────────────────┤
  │ RunStepService.executeAiNode │ +20–30 строк: парсинг verdict из step-summary, проверка лимита, вызов replacePendingReworkInstruction +             │
  │                              │ applyTransition("on_rework")                                                                                        │
  ├──────────────────────────────┼─────────────────────────────────────────────────────────────────────────────────────────────────────────────────────┤
  │ Новые audit events           │ ai_rework_requested, ai_rework_loop_exhausted                                                                       │
  └──────────────────────────────┴─────────────────────────────────────────────────────────────────────────────────────────────────────────────────────┘

  Без изменений: RuntimeStepTxService, AgentPromptBuilder, NodeExecutionRouter, GateDecisionService. Миграций Liquibase нет.

  Что увидит пользователь во flow-редакторе (сегодня)

  У AI-критика появится третий исходящий handle (помимо on_success/on_failure) — on_rework. Ручная доработка FlowEditor.jsx нужна, но небольшая — хэндл
  on_rework уже рисуется для human_approval, нужно включить его и для AI-нод с max_rework_iterations.

  ---
  Что-то тут вызывает сомнения или хочешь рассмотреть ещё какой-то срез варианта A?

  Вариант B — отдельный kind ai_review — это явный gate-подобный тип ноды, параллельный human_approval, но с AI в роли ревьюера.

  YAML flow на варианте B

  id: writer-critic-loop-flow
  version: "1.0"
  start_node_id: ai-write-code

  nodes:
    - id: ai-write-code
      type: ai
      checkpoint_before_run: true
      instruction: |
        Реализуй фичу согласно feature_request.
      on_success: ai-review-code
      on_failure: terminal-fail

    - id: ai-review-code
      type: ai_review                    # <<< новый kind
      coding_agent: claude               # какой агент делает ревью
      max_iterations: 5                  # встроенная семантика лимита
      instruction: |
        Ты критик. Прочитай код и вынеси вердикт.
      skill_refs:
        - code-review-critic@1.0
      response_schema:                    # <<< обязательная JSON-схема
        type: object
        required: [verdict, issues]
        properties:
          verdict: {enum: [approve, rework]}
          issues:
            type: array
            items:
              type: object
              required: [severity, message]
              properties:
                severity: {enum: [critical, major, minor, info]}
                file:     {type: string}
                line:     {type: integer}
                message:  {type: string}
                suggestion: {type: string}
          rework_instruction: {type: string}
          overall_score: {type: number, minimum: 0, maximum: 10}
      review_rules:                       # <<< декларативные правила
        - name: "Критичное = rework"
          when: "issues[?severity == 'critical'] | length > 0"
          verdict: rework
        - name: "Низкий score = rework"
          when: "overall_score < 6"
          verdict: rework
      on_approve: terminal-done           # <<< семантика gate, а не executor
      on_rework:
        next_node: ai-write-code
        keep_changes: true
        session_policy: resume_previous
      on_exhausted: human-escalation      # <<< отдельный переход при лимите
      on_failure: terminal-fail           # парсинг JSON провалился

  Ключевое отличие от варианта A: это gate, не executor. Семантика явная — approve/rework/exhausted, а не success/failure с магическим ветвлением внутри.

  Что появляется в коде

  ┌────────────────────────────────────┬───────────────────────────────────────────────────────────────────────────────────────────────────────────────┐
  │                Слой                │                                                  Что нового                                                   │
  ├────────────────────────────────────┼───────────────────────────────────────────────────────────────────────────────────────────────────────────────┤
  │ FlowValidator.ALLOWED_KINDS        │ + "ai_review"                                                                                                 │
  ├────────────────────────────────────┼───────────────────────────────────────────────────────────────────────────────────────────────────────────────┤
  │ schemas/node-ai-review.schema.json │ новая JSON-схема типа, обязательные response_schema, on_approve, on_rework                                    │
  ├────────────────────────────────────┼───────────────────────────────────────────────────────────────────────────────────────────────────────────────┤
  │ FlowValidator.validateAiReview     │ проверка response_schema как валидной JSON-schema, проверка review_rules выражений                            │
  ├────────────────────────────────────┼───────────────────────────────────────────────────────────────────────────────────────────────────────────────┤
  │ NodeModel                          │ расширение: reviewRules, onExhausted, onApprove (уже есть у human_approval, переиспользуем)                   │
  ├────────────────────────────────────┼───────────────────────────────────────────────────────────────────────────────────────────────────────────────┤
  │ AiReviewNodeExecutor               │ новый NodeExecutor (регистрация в NodeExecutionRouter)                                                        │
  ├────────────────────────────────────┼───────────────────────────────────────────────────────────────────────────────────────────────────────────────┤
  │ RunStepService.executeAiReviewNode │ новый метод рядом с executeAiNode, с доп. логикой                                                             │
  ├────────────────────────────────────┼───────────────────────────────────────────────────────────────────────────────────────────────────────────────┤
  │ ReviewRuleEvaluator                │ новый сервис — вычисляет review_rules поверх ответа критика (JMESPath/JSONPath)                               │
  ├────────────────────────────────────┼───────────────────────────────────────────────────────────────────────────────────────────────────────────────┤
  │ AgentOutputValidator               │ новый — валидирует ответ критика по response_schema (используем существующий SchemaValidator из               │
  │                                    │ flow/application)                                                                                             │
  ├────────────────────────────────────┼───────────────────────────────────────────────────────────────────────────────────────────────────────────────┤
  │ GateInstanceEntity                 │ ревью-гейты можно писать в ту же таблицу с gate_kind = AI_REVIEW (опционально)                                │
  ├────────────────────────────────────┼───────────────────────────────────────────────────────────────────────────────────────────────────────────────┤
  │ audit_events                       │ ai_review_started, ai_review_completed, ai_review_verdict, ai_review_loop_exhausted                           │
  ├────────────────────────────────────┼───────────────────────────────────────────────────────────────────────────────────────────────────────────────┤
  │ Frontend                           │ отдельный компонент ноды в FlowEditor, отдельный UI в run-view (история ревью)                                │
  ├────────────────────────────────────┼───────────────────────────────────────────────────────────────────────────────────────────────────────────────┤
  │ Liquibase                          │ миграция если решим писать review-гейты в gate_instances или отдельную таблицу review_verdicts                │
  └────────────────────────────────────┴───────────────────────────────────────────────────────────────────────────────────────────────────────────────┘

  Объём — ~2–3× вариант A, но всё уложено в отдельную коробку и не трогает executeAiNode.

  Что даёт такая структура

  1. Явная семантика в UI и наблюдаемости

  В run-view (страница запуска) для ai_review можно показать отдельный таб:
  - История итераций: verdict, время, кто агент, количество critical/minor issues.
  - Для каждой попытки writer-а — какой review verdict к ней привязан.
  - Diff между тем, что критиковали на итерации N и что исправили на N+1.
  - Кнопка "принудительно approve" — человек override-ит AI-критика (reviewer-of-reviewer паттерн).

  В варианте A эта информация размазана по audit_events и step_summary_json. В варианте B — first-class данные.

  2. Декларативные правила вердикта (review_rules)

  Критик может честно сказать "нашёл такие-то issues", а вердикт вычисляется runtime-ом по правилам из YAML:

  review_rules:
    - when: "issues[?severity == 'critical'] | length > 0"
      verdict: rework
    - when: "issues[?severity == 'major'] | length >= 3"
      verdict: rework
    - when: "overall_score < 7 && iteration < 3"
      verdict: rework
    - when: "iteration >= 3"
      verdict: approve   # soft-approve на 3-й итерации если нет critical

  Это очень ценно:
  - Разные команды задают разную "строгость" без переписывания skill.
  - Можно менять порог не трогая промпт критика.
  - Критик возвращает "сырой" анализ, политика — в flow.
  - Ломающееся правило "criticальное = rework" становится аудитоспособным.

  В варианте A это размазано между prompt-ом критика и кодом runtime-а.

  3. Обязательный response_schema → валидация ответа критика

  Если критик вернул мусор — runtime сразу падает по on_failure с понятной ошибкой, не путает pipeline. Сейчас NodeModel.responseSchema объявлен, но не
  читается нигде — вариант B даст первый реальный consumer.

  4. Открытая дверь для других автогейтов

  Как только есть ai_review, тот же паттерн напрашивается для:

  - command_review — gate, который запускает команду (./gradlew test, линтер, security-scanner) и по exit-коду + структурированному stdout принимает
  решение: approve / rework / escape. Автоматические тесты как гейт качества.
  - metric_gate — проверяет метрики (coverage ≥ 80%, duplication ≤ 5%, benchmark p95 ≤ baseline+10%) через SonarQube/custom. Если упало — rework.
  - consensus_review — несколько AI-критиков (3 разных модели / разных промпта), verdict = большинство. Хорошо для важных решений где одной модели не
  доверяешь.
  - external_review — внешний сервис (GitHub Copilot review, Qodo, etc.) через HTTP.

  Все эти гейты делят общий код: GateInstanceEntity, GateDecisionService, UI панели. Вариант A заставит копировать ветвление в каждом executor-е.

  5. Симметрия с human_approval → человеко-AI гибрид

  Легко сделать флоу "AI ревьюит, если approve — идём дальше, если rework — прежде чем отдать writer-у, человек смотрит замечания":

  - id: ai-review-code
    type: ai_review
    on_approve: terminal-done
    on_rework:
      next_node: human-check-rework    # AI предлагает rework, человек фильтрует
    on_exhausted: human-escalation

  - id: human-check-rework
    type: human_approval
    instruction: |
      AI-критик нашёл проблемы. Проверь, действительно ли это критично.
      Если согласен — approve для возврата к writer-у.
      Если AI придирается — rework для перехода к terminal.
    on_approve: ai-write-code
    on_rework: terminal-done

  В варианте A этот гибрид тоже возможен, но через цепочку из 2-3 обычных AI-нод с хрупкой логикой.

  6. Policy-as-code для compliance

  Команды, работающие с compliance / security, могут требовать: "для flow категории X обязательно наличие ai_review с правилом security-scan-clean". Это
  проверяется статическим анализом flow YAML, а не вычитывается из prompt-ов нод. Вариант A не даёт такого хука — обычная AI-нода и AI-нода-критик
  синтаксически неотличимы.

  7. Benchmarking и A/B критиков

  В проекте уже есть benchmark/ для A/B сравнения запусков агента. На варианте B естественно сравнивать: "какой критик точнее ловит critical issues —
  Claude-Sonnet-4.6 или GPT-5?" Потому что ai_review даёт фиксированную точку сравнения с metadata (verdict, issues count, false positive rate). Вариант A
   — критик есть ещё один AI-node, бенчмаркать сложнее.

  8. Возможность прогрессивной строгости

  YAML может задать правила, зависящие от номера итерации:

  review_rules:
    - when: "iteration == 1"
      min_severity_for_rework: critical
    - when: "iteration >= 3"
      min_severity_for_rework: critical_only_blocking

  Первая итерация — строже, к концу — мягче. В варианте A надо это вшивать в prompt или код.

  Где B заметно дороже A

  - Frontend редактор flow: новый тип узла в палитре, новая панель свойств (response_schema editor, review_rules editor — сам по себе непростой UX).
  - Frontend run-view: новый tab / drawer для AI-review-гейтов (похожий на тот, что есть для human-approval).
  - Документация: новая секция "AI Review Gates", примеры, best practices для skill-авторов критиков.
  - Тесты: executor, validator, ReviewRuleEvaluator, интеграция с flow-регрессионными снапшотами.
  - Миграция: если хотим писать в gate_instances — Liquibase changeset на gate_kind = 'AI_REVIEW' + поля payload.

  Мой суммарный взгляд

  - Вариант A — ответ на сегодняшнюю задачу. Минимум кода, быстро. Риск: через полгода появится запрос "добавь командный гейт / групповой вердикт / UI
  истории ревью" — и всё равно придётся прийти к варианту B, но уже на legacy-фундаменте.
  - Вариант B — ответ на класс задач "автогейты". Стоит дороже, но если writer/critic — это первый юзкейс, а не последний, B окупается на втором-третьем
  автогейте.

  Вопрос, который стоит задать себе: будут ли в течение года другие автоматические гейты (команды-тесты-линтеры, метрики, консенсус моделей)? Если да — B.
   Если writer/critic изолированный случай — A.

   Вариант D — критик остаётся обычной AI-нодой, а решение о маршрутизации выносится в отдельный узел-router, который читает вывод критика и выбирает
  ветку.

  YAML flow на варианте D

  id: writer-critic-loop-flow
  version: "1.0"
  start_node_id: ai-write-code

  nodes:
    - id: ai-write-code
      type: ai
      checkpoint_before_run: true
      instruction: "Реализуй фичу..."
      on_success: ai-review-code
      on_failure: terminal-fail

    - id: ai-review-code
      type: ai                              # обычная AI-нода, ничего нового
      instruction: |
        Прочитай код. В produced-артефакт review.json запиши:
          {verdict, issues[], rework_instruction}
      produced_artifacts:
        - scope: run
          path: review.json
          required: true
      on_success: route-review              # всегда на router
      on_failure: terminal-fail

    - id: route-review
      type: router                          # <<< новый kind
      execution_context:
        - type: artifact_ref
          node_id: ai-review-code
          path: review.json
          scope: run
          transfer_mode: by_value           # читаем содержимое
      routes:                               # <<< основное новое поле
        - name: approve
          when: "$.verdict == 'approve'"
          target: terminal-done
        - name: exhausted
          when: "iteration('ai-write-code') >= 5"
          target: human-escalation
        - name: rework
          when: "$.verdict == 'rework'"
          target: ai-write-code
          rework_instruction: "$.rework_instruction"   # что передать writer-у
          session_policy: resume_previous
      default_route:
        target: terminal-fail               # если ни одно условие не сработало
        reason: "router_no_match"

    - id: terminal-done
      type: terminal
    - id: human-escalation
      type: human_approval
      instruction: "AI-критик не сошёлся за 5 итераций. Посмотри сам."
      on_approve: terminal-done
      on_rework:
        next_node: ai-write-code
    - id: terminal-fail
      type: terminal

  Идея: критик только анализирует (одна ответственность), router только маршрутизирует (другая ответственность). Промпт критика не загрязняется правилами
  типа "если нашёл critical — пиши verdict=rework".

  Как это работает в runtime

  Router — это не AI-нода, не гейт, а чистый вычислительный узел. Новый RouterNodeExecutor:

  1. Читает файл из execution_context (review.json — by_value → контент в памяти)
  2. Парсит JSON
  3. Для каждого route в порядке объявления:
       вычисляет when-выражение (JMESPath или mini-DSL) против:
         - содержимого review.json ($.x.y)
         - контекста run: iteration(nodeId), attempt_of(nodeId), elapsed_seconds
       первое совпадение выигрывает
  4. Если сработал route с rework_instruction:
       replacePendingReworkInstruction(runId, evaluated_instruction)
       stagePendingReworkSessionPolicy(runId, route.session_policy)
  5. applyTransition(route.target, "route:" + route.name)
  6. Если ничего не сработало → default_route или падение

  Никаких side-effects, кроме возможной установки pending_rework_instruction. Нет вызова агента, нет git-операций, нет новых артефактов.

  Ключевое: router детерминированный — одинаковый review.json даёт одинаковую маршрутизацию. Его можно тестировать без запуска Claude.

  Что появляется в коде

  ┌─────────────────────────────────┬──────────────────────────────────────────────────────────────────────────────────────────────────────────────────┐
  │              Слой               │                                                    Что нового                                                    │
  ├─────────────────────────────────┼──────────────────────────────────────────────────────────────────────────────────────────────────────────────────┤
  │ FlowValidator.ALLOWED_KINDS     │ + "router"                                                                                                       │
  ├─────────────────────────────────┼──────────────────────────────────────────────────────────────────────────────────────────────────────────────────┤
  │ schemas/node-router.schema.json │ новая схема: обязательно routes[], опционально default_route, execution_context как у обычных узлов              │
  ├─────────────────────────────────┼──────────────────────────────────────────────────────────────────────────────────────────────────────────────────┤
  │ NodeModel                       │ routes: List<Route>, defaultRoute: Route                                                                         │
  ├─────────────────────────────────┼──────────────────────────────────────────────────────────────────────────────────────────────────────────────────┤
  │ RouterNodeExecutor              │ новый executor                                                                                                   │
  ├─────────────────────────────────┼──────────────────────────────────────────────────────────────────────────────────────────────────────────────────┤
  │ RouteExpressionEvaluator        │ парсер и интерпретатор выражений when:                                                                           │
  ├─────────────────────────────────┼──────────────────────────────────────────────────────────────────────────────────────────────────────────────────┤
  │ FlowValidator.validateRouter    │ проверка что все target существуют, что есть либо exhaustive routes либо default_route, что when-выражения       │
  │                                 │ парсятся                                                                                                         │
  ├─────────────────────────────────┼──────────────────────────────────────────────────────────────────────────────────────────────────────────────────┤
  │ audit_events                    │ router_evaluated, router_matched, router_no_match                                                                │
  ├─────────────────────────────────┼──────────────────────────────────────────────────────────────────────────────────────────────────────────────────┤
  │ Документация/тесты              │ RouteExpressionEvaluatorTest (много unit-тестов)                                                                 │
  └─────────────────────────────────┴──────────────────────────────────────────────────────────────────────────────────────────────────────────────────┘

  Не меняется: executeAiNode, AgentPromptBuilder, вся rework-машинерия, GateDecisionService. Миграций нет.

  Плюсы варианта D

  1. Разделение ответственностей

  Критик отвечает на вопрос "что плохо в коде?". Router отвечает на вопрос "что с этим делать?". Два разных skill, два разных пром-инженерных подхода.
  Критика легко заменить (взять другую модель, другой промпт) не трогая маршрутизацию.

  2. Детерминизм и тестируемость

  Router — это unit-тестируемая функция (review.json, run-state) → transition. Можно собрать корпус примеров review.json и прогонять регрессию
  маршрутизации без Claude. В вариантах A/B ветвление зашито в промпт критика, и если критик начал отдавать verdict=approve при critical issues — ты это
  поймаешь только в интеграционном тесте.

  3. Legibility для ревьюера flow

  Посмотрев на router-ноду, инженер видит всю политику маршрутизации в YAML:
  - "если approve — в terminal"
  - "если 5 итераций исчерпаны — человеку"
  - "иначе — обратно к writer-у"

  В варианте A эта политика размазана между max_rework_iterations, prompt-ом критика и skрытой логикой в executeAiNode. В варианте B — в review_rules
  внутри ноды критика, но смешано с её инструкцией.

  4. Переиспользуемость router-а за пределами AI-review

  Router — это generic примитив. Те же узлы могут маршрутизировать:
  - Вывод command-ноды (тесты упали/прошли/сколько failures).
  - Вывод human_input (формой собрали решение: revert / fix / accept).
  - Вычисленные метрики (coverage, benchmark diff).
  - Комбинации — routes могут читать из нескольких execution_context артефактов одновременно.

  Вариант B покрывает только AI-автогейты; вариант D — любую автоматическую маршрутизацию.

  5. Лёгкость экспериментов

  Можно поменять политику не трогая ни skills, ни Java-код: отредактировал YAML, сохранил, запустил новый run. Это хорошо ложится на flow-as-code
  идеологию проекта.

  Минусы варианта D

  1. Flow становится многословным

  На каждый цикл writer/critic появляется три узла вместо двух: writer → critic → router → writer. Для простых флоу это визуальный шум.

  Смягчение: можно ввести синтаксический сахар в редакторе — "добавить critic+router парой", показывать их как одну составную ноду в UI.

  2. Два артефакта на цикл вместо одного

  review.json пишется критиком и читается router-ом. В варианте A тот же JSON живёт в step_summary_json и никуда не путешествует. В варианте D это явный
  артефакт с путём.

  Смягчение: путь стандартизирован (review.json в run-scope). Это даже плюс для наблюдаемости — видно что критик нашёл.

  3. Нужен expression engine

  JMESPath / JSONPath / mini-DSL для when: — это новая инфраструктура:
  - Зависимость (com.github.wnameless:json-path или io.burt:jmespath-java).
  - Обучение пользователей синтаксису.
  - Обработка ошибок: что если выражение не скомпилировалось, null-safety, типы.
  - Security: выражение читает контент артефакта, не должно давать read-файлов-за-пределами-sandbox или DoS-паттерны.

  В варианте B expression engine тоже нужен (для review_rules), но там он опциональный — можно в v1 обойтись без правил, полагаясь на verdict от критика.
  В варианте D без expression engine router бесполезен.

  Смягчение: начать с очень ограниченного DSL — только поддержка $.field op literal и iteration(nodeId) op number. Расширять по запросу.

  4. Нет first-class "review" сущности

  Если хочется UI-панели "история ревью с diff-ом и issues" — в варианте B она строится из ai_review-гейтов, в варианте D придётся собирать из пары
  артефактов (review.json) и audit-событий router-а. Чуть больше клея.

  5. Router — generic, это и сила и слабость

  Generic-инструменты могут быть использованы плохо. Ничто не мешает написать router с 15 правилами и нечитаемыми JMESPath-выражениями. В B структура
  review_rules внутри ai_review хотя бы подсказывает что это про ревью.

  Смягчение: валидатор ограничивает кол-во правил (например, ≤ 8), требует name у каждого правила, логирует router_evaluated с именем сработавшего.

  Какие будущие возможности открывает D

  1. Test-as-gate

  - id: run-tests
    type: command
    command_spec: {run: "./gradlew test --info"}
    on_success: route-tests
    on_failure: route-tests               # router разберёт сам

  - id: route-tests
    type: router
    execution_context:
      - type: artifact_ref
        node_id: run-tests
        path: build/reports/junit-summary.json
    routes:
      - when: "$.failed == 0"
        target: terminal-done
      - when: "$.failed > 0 && iteration('ai-write-code') < 3"
        target: ai-write-code
        rework_instruction: "$.failing_tests | join(', ')"
      - when: "$.failed > 0"
        target: human-escalation

  Самовосстанавливающийся TDD-loop. Вариант A этого не даёт — там ветвление живёт только в AI-ноде.

  2. Metric gates

  Router читает benchmark-результаты, SonarQube-отчёт, coverage.json:
  routes:
    - when: "$.coverage < 0.80"
      target: ai-add-tests
    - when: "$.p95_latency_ms > baseline.p95 * 1.1"
      target: ai-optimize-perf
    - target: terminal-done

  3. Multi-branch flows

  Не только циклы: router может ветвить по типу задачи.

  - id: classify-request
    type: ai
    instruction: "Определи тип задачи: bug | feature | refactor"
    produced_artifacts: [{path: classification.json, ...}]
    on_success: route-by-kind

  - id: route-by-kind
    type: router
    routes:
      - when: "$.kind == 'bug'"
        target: bug-fix-flow
      - when: "$.kind == 'feature'"
        target: feature-flow
      - when: "$.kind == 'refactor'"
        target: refactor-flow

  Это фактически превращает flow из линейного pipeline в полноценный граф с data-driven выбором пути.

  4. Consensus routing

  Три критика пишут свои review.json. Aggregator-команда собирает consensus.json. Router ветвит по консенсусу:
  routes:
    - when: "$.reworkVotes >= 2"
      target: ai-write-code
    - target: terminal-done

  5. Policy layer отдельно от логики

  Compliance-команда редактирует только router-ы ("любой flow категории X должен иметь security-router после ai-write-code"), не трогая skills и AI-ноды.
  Меньше конфликтов между командами.

  6. Замена max_failure_transitions на router

  Сейчас max_failure_transitions — магическое поле на ноде с жёсткой семантикой (после N фейлов run падает). С router-ом этого поля можно было бы не
  иметь:

  - id: flaky-command
    type: command
    on_success: ...
    on_failure: route-failure

  - id: route-failure
    type: router
    routes:
      - when: "iteration('flaky-command') < 3"
        target: flaky-command
      - target: terminal-fail

  Старый механизм остаётся для совместимости, новые flow пишут через router.

  7. Event-sourced replay

  Router детерминированный → аудит-лог router_matched позволяет в теории «реплеить» решения маршрутизации без повторного запуска критика. Хорошо для
  пост-мортемов и дебага long-running flows.

  Сравнение с вариантами A и B

  ┌───────────────────────────┬────────────────────────────┬──────────────────────────┬────────────────────────────────┐
  │         Критерий          │     A: on_rework на AI     │    B: ai_review kind     │           D: router            │
  ├───────────────────────────┼────────────────────────────┼──────────────────────────┼────────────────────────────────┤
  │ Решает writer/critic loop │ ✅                         │ ✅                       │ ✅                             │
  ├───────────────────────────┼────────────────────────────┼──────────────────────────┼────────────────────────────────┤
  │ Объём изменений           │ XS                         │ M                        │ S–M                            │
  ├───────────────────────────┼────────────────────────────┼──────────────────────────┼────────────────────────────────┤
  │ Переиспользование         │ низкое                     │ среднее (автогейты)      │ высокое (любая маршрутизация)  │
  ├───────────────────────────┼────────────────────────────┼──────────────────────────┼────────────────────────────────┤
  │ Детерминизм политики      │ низкий (в промпте)         │ высокий (правила)        │ высокий (router явный)         │
  ├───────────────────────────┼────────────────────────────┼──────────────────────────┼────────────────────────────────┤
  │ Выразительность           │ низкая                     │ средняя                  │ высокая                        │
  ├───────────────────────────┼────────────────────────────┼──────────────────────────┼────────────────────────────────┤
  │ Многословность YAML       │ самая низкая               │ средняя                  │ высокая                        │
  ├───────────────────────────┼────────────────────────────┼──────────────────────────┼────────────────────────────────┤
  │ Нужен expression engine   │ нет                        │ для review_rules (опц.)  │ да (обязательно)               │
  ├───────────────────────────┼────────────────────────────┼──────────────────────────┼────────────────────────────────┤
  │ Frontend-работа           │ минимум                    │ много                    │ средне (новый тип, но простой) │
  ├───────────────────────────┼────────────────────────────┼──────────────────────────┼────────────────────────────────┤
  │ "Синергия" с существующим │ очень высокая (rework 1:1) │ высокая (gate симметрия) │ средняя (новый примитив)       │
  └───────────────────────────┴────────────────────────────┴──────────────────────────┴────────────────────────────────┘

  Мой взгляд на D

  Вариант D — самое generic решение. Он перестаёт быть "про AI-critic" и становится "про data-driven переходы в flow". Это мощно, но концептуальный шаг в
  сторону от текущей простой модели "нода → ноде по фиксированной стрелке".

  Стратегический вопрос: хочется ли, чтобы flow стал полноценным DAG-ом с data-driven ветвлением (роутеры, condition-ы), или он должен остаться простым
  state-машинным конвейером, где ветвление — это частные случаи (approve/rework, success/failure)?

  - Если хочется — D открывает путь, критик/writer просто первый пример.
  - Если не уверены — A (быстро решить сейчас), позже при необходимости ввести router отдельным проектом.
  - Если уверены что автогейты — важная категория, но general routing пока не нужен — B.

  D имеет смысл, когда есть минимум два разнотипных use case data-driven маршрутизации (AI-review + test-as-gate, или AI-review + multi-branch
  classification). Только ради writer/critic он избыточен.