 Аудит промпта для кодинг-агента: нестыковки и правки

 Context

 Запрос: разобрать промпт, который HGD-runtime отдаёт кодинг-агенту, проверить
 смысловую согласованность секции [begin instruction] … [end instruction] и
 сравнить, как промпт «склеивается» в обычном прогоне и при rework.

 Промпт собирает один-единственный класс
 backend/src/main/java/ru/hgd/sdlc/runtime/application/AgentPromptBuilder.java.
 Он подставляет 8 секций в шаблон runtime/prompt-template.md, тексты секций
 лежат в runtime/prompt-texts.{en,ru}.yaml. Все три стратегии
 (Claude/Qwen/Gigacode CodingAgentStrategy) используют один и тот же сборщик —
 содержимое промпта от провайдера не зависит.

 Порядок секций в шаблоне (prompt-template.md:1-8):

 {{SYSTEM_INTRO_SECTION}}        ← статичный intro в [begin/end instruction]
 {{WORKFLOW_PROGRESS_SECTION}}   ← если есть step-summary прошлых шагов
 {{CONTEXT_SECTION}}             ← User Request (run.featureRequest)
 {{TASK_SECTION}}                ← Node Instruction либо Rework Task + (context)
 {{INPUTS_SECTION}}              ← Input files (artifact_ref)
 {{EXPECTED_OUTPUTS_SECTION}}    ← Output files / Expected files in project
 {{STRUCTURED_OUTPUT_SECTION}}   ← JSON-шаблон step-summary
 {{FOOTER_SECTION}}              ← Footer + список skills

 Различие fresh vs rework сосредоточено в одном месте —
 AgentPromptBuilder.buildTaskSection (AgentPromptBuilder.java:150-172):

 ┌─────────┬────────────────────────────┬────────────────────────────────┬───────────────────────────────────────┐
 │ Случай  │         Заголовок          │           Что после            │             Дополнительно             │
 ├─────────┼────────────────────────────┼────────────────────────────────┼───────────────────────────────────────┤
 │ Fresh   │ Node Instruction:          │ текст node.instruction         │ —                                     │
 │ run     │ (task_header)              │                                │                                       │
 ├─────────┼────────────────────────────┼────────────────────────────────┼───────────────────────────────────────┤
 │ Rework  │ Rework Task:               │ текст                          │ + блок Node Instruction (context): с  │
 │         │ (rework_task_header)       │ run.pendingReworkInstruction   │ исходной node.instruction             │
 └─────────┴────────────────────────────┴────────────────────────────────┴───────────────────────────────────────┘

 Триггер — поле RunEntity.pendingReworkInstruction (выставляется в
 GateDecisionService.java:319-327, очищается в consumePendingReworkInstruction
 после рендера промпта). Никакие другие секции промпта при rework не меняются.

 Что лежит между [begin instruction] и [end instruction]

 Только статичный system-intro (см. buildSystemIntroSection строки 115-119 и
 ключ sections.system_intro в YAML). Это термины + 7 правил выполнения.

 Главное наблюдение: в YAML-файлах прямо над ключами instruction_begin /
 instruction_end стоит комментарий
 # Delimiters wrapping user-provided instruction text. —
 но в действительности маркеры обрамляют системный intro, а пользовательский
 текст (Node Instruction, Rework Task, User Request, Workflow Progress summary) вставляется в промпт «голым», без
 границ. То есть либо комментарий
 устарел, либо промпт собран не туда, куда задумывалось.

 Найденные нестыковки

 N1. Маркеры [begin/end instruction] не там, где обещают

 YAML-комментарий говорит, что маркеры обрамляют пользовательский текст
 инструкции. По коду они обрамляют статичный system-intro. Это не баг рендеринга
 (всё стабильно), но семантика поломана:

 - Имя instruction_begin подсказывает агенту, что внутри — инструкция от
 пользователя. На деле там — системные правила платформы.
 - Реальный пользовательский текст (Node Instruction / Rework Task) вообще
 ничем не обрамлён, и агент не отличает его границ от соседних заголовков.

 N2. Конфликт между правилом 1 и правилом 5 system-intro

 EN-вариант (prompt-texts.en.yaml:18-24):
 1. Your primary task is the "Rework Task" (if present), otherwise the Node Instruction.
 …
 5. If a "Rework Task" is present: address it first, then verify the Node
    Instruction is still satisfied.

 Правило 1 говорит «primary = Rework Task ИЛИ Node Instruction» (исключающее).
 Правило 5 говорит «сделай rework И проверь, что node-instruction по-прежнему
 выполнена» (объединяющее). Агент получает противоречивый сигнал: считать
 ли Node Instruction отдельной задачей или просто «не-сломай-то-что-было».

 N3. Заголовок Node Instruction (context): усиливает конфликт

 В rework-ветке Node Instruction подаётся под заголовком (context): —
 «для контекста». При этом правило 5 требует проверить её выполнение. То есть
 заголовок понижает значимость текста, а правило поднимает её обратно. Лучше
 выбрать что-то одно.

 N4. Раздел User Request идёт после Workflow Progress

 Сейчас порядок: System-intro → Workflow Progress → User Request → Task. Но
 строки прогресса ссылаются на цели, которые объясняются только в User Request,
 поэтому естественнее сначала дать постановку задачи, потом — что уже сделано.

 N5. Пустой список skills + footer противоречат друг другу

 Footer: Use repository rules and available skills.
 Если skills нет, сразу следующая строка: Skills for this AI node: not specified. Получается «используй навыки —
 навыков нет». Минор, но звучит
 бессмысленно.

 N6. Пользовательский текст вставляется без экранирования / делимитеров

 featureRequest, node.instruction, pendingReworkInstruction, тексты
 step-summary подмешиваются в промпт «как есть». Если в инструкции встретится
 строка вида Output files: или Project Changes:, агент не отличит её от
 платформенного заголовка той же секции. Это и риск prompt-injection,
 и просто шум для парсинга агентом.

 N7. Язык вывода захардкожен в правиле 7 system-intro

 prompt-texts.en.yaml:25 требует писать тексты на английском, ru-вариант —
 на русском. Выбор делается через SettingsService.getPromptLanguage() —
 это глобальный сеттинг платформы. То есть «язык артефактов» нельзя задать
 ни на уровне flow, ни на уровне run, и он навсегда совпадает с языком
 системных текстов промпта. Не баг, но ограничение, которое хорошо бы
 осознанно решить.

 N8. Заголовок task_header: "Node Instruction:" дублирует поле без полезной информации

 В fresh-режиме агент видит только два уровня вложенности: User Request
 - Node Instruction. Но при rework те же данные пересобираются под другие
 заголовки (Rework Task, Node Instruction (context)). При желании этим
 заголовкам стоит дать единое визуальное оформление (см. фикс в N1/N6).

 N9. Малоюзабельный ru-перевод системных делимитеров

 В ru-YAML instruction_begin/end оставлены на английском
 ([begin instruction], [end instruction]), хотя весь остальной intro —
 по-русски. Это не «баг» агента (он поймёт), но выглядит как недосмотр.

 Предлагаемые правки

 Группирую по приоритету. Каждый пункт — точечная правка одних и тех же файлов:
 AgentPromptBuilder.java, prompt-texts.en.yaml, prompt-texts.ru.yaml.
 prompt-template.md менять не требуется.

 P1 — починить семантику делимитеров (закрывает N1, N6, частично N3)

 Вариант A (минимальный): переименовать ключи и текст маркера, чтобы он
 соответствовал реальности.

 # было
 instruction_begin: "[begin instruction]"
 instruction_end:   "[end instruction]"
 # стало
 system_rules_begin: "[begin system rules]"
 system_rules_end:   "[end system rules]"

 Ключи в PromptTexts и метод buildSystemIntroSection обновить.
 Эта правка убирает ложь комментария и убирает соблазн считать содержимое
 блока «инструкцией пользователя».

 Вариант B (рекомендуемый, чуть больше работы): сохранить пары [begin/end instruction], но теперь оборачивать ими
 реальный текст пользователя —
 Node Instruction, Rework Task и Node Instruction (context). А system-intro
 обернуть отдельной парой [begin system rules]/[end system rules].

 Это закрывает сразу N1 (комментарий снова правдив) и N6 (пользовательский
 текст становится явно отделим). Если ещё нужно перестраховаться от
 prompt-injection, в buildTaskSection можно дополнительно проверять, что
 пользовательский текст не содержит сами строки маркеров, и при попадании —
 эскейпить ([begin instruction] → [begininstruction]) или просто
 fail-fast валидацией.

 P2 — переписать правила 1 и 5 system-intro (закрывает N2)

 Сделать одно недвусмысленное правило вместо двух пересекающихся, например:

 EN:
 1. Treat the "Rework Task" as authoritative when present; otherwise treat the
    "Node Instruction" as authoritative. The "Node Instruction (context)" is
    provided so you do not regress the original step requirements while
    addressing the rework — do not re-execute it from scratch.

 RU аналогично. Дальше пункты 2-7 перенумеровать.

 P3 — убрать суффикс (context) или объяснить его в правиле (закрывает N3)

 Лучший вариант — вместе с P2 заменить заголовок на нейтральный:

 # en
 node_instruction_context_header: "Original Node Instruction (must remain satisfied):"
 # ru
 node_instruction_context_header: "Исходная инструкция узла (должна остаться выполненной):"

 Так заголовок и правило перестают спорить.

 P4 — поменять порядок секций: User Request раньше Workflow Progress (закрывает N4)

 Достаточно перестановки в prompt-template.md:

 {{SYSTEM_RULES_SECTION}}
 {{CONTEXT_SECTION}}
 {{WORKFLOW_PROGRESS_SECTION}}
 {{TASK_SECTION}}
 …

 Имена токенов в AgentPromptBuilder (SYSTEM_INTRO_SECTION_TOKEN и т.п.)
 синхронизировать.

 P5 — починить логику skills/footer (закрывает N5)

 В buildFooterSection (AgentPromptBuilder.java:230-243) разделить случаи:

 if (skills == null || skills.isEmpty()) {
     sb.append(texts.footerNoSkills()).append("\n");   // "Use repository rules."
 } else {
     sb.append(texts.footer()).append("\n");           // "Use repository rules and available skills."
     sb.append(texts.skillsListHeader()).append("\n");
     for (String skill : skills) sb.append("- ").append(skill).append("\n");
 }

 Добавить ключ footer_no_skills в обе YAML-локали; ключ skills_list_empty
 становится не нужен — удалить.

 P6 — ослабить связь «язык платформы = язык артефактов» (закрывает N7)

 Минимальная правка: поднять выбор языка артефактов с глобального
 SettingsService.getPromptLanguage() до уровня RunEntity/FlowModel —
 дополнительное поле outputsLanguage. AgentPromptBuilder.resolvePromptTexts()
 продолжает выбирать язык системных текстов, а правило 7 рендерит фразу
 из отдельного поля.

 Это уже за пределами «починить промпт» и больше похоже на отдельную фичу —
 включаю как опциональный пункт. Если откладываем, минимально стоит хотя бы
 вынести правило 7 в отдельный ключ YAML и пометить его TODO.

 P7 — перевести делимитеры в ru-локали (закрывает N9)

 Если оставляем вариант B из P1, то в ru-YAML использовать русские маркеры:

 system_rules_begin: "[начало системных правил]"
 system_rules_end:   "[конец системных правил]"
 instruction_begin:  "[начало инструкции]"
 instruction_end:    "[конец инструкции]"

 Файлы, которые меняем

 - backend/src/main/java/ru/hgd/sdlc/runtime/application/AgentPromptBuilder.java
   - buildSystemIntroSection (115-119)
   - buildTaskSection (150-172)
   - buildFooterSection (230-243)
   - PromptTexts record + readPromptTexts (505-525, 258-298) — поля и
 JSON-pointer'ы переименованных/новых ключей.
   - Константы токенов 28-35 (если применяем P4).
 - backend/src/main/resources/runtime/prompt-template.md — порядок секций (P4).
 - backend/src/main/resources/runtime/prompt-texts.en.yaml — переписать пункт 1
 правил, переименовать ключи маркеров (если P1-Var-B), новый ключ
 footer_no_skills, заголовок node_instruction_context_header.
 - backend/src/main/resources/runtime/prompt-texts.ru.yaml — то же.
 - (опционально, под P6) RunEntity, миграция Liquibase
 (backend/src/main/resources/db/changelog/052-run-outputs-language.sql +
 регистрация в db.changelog-master.yaml), RunStepService,
 AgentPromptBuilder — поле языка вывода.

 Существующих утилит для эскейпа маркеров в коде нет — если включаем
 fail-fast валидацию из P1-Var-B, минимальный helper кладём прямо в
 AgentPromptBuilder (новый приватный метод assertNoMarkerCollision).

 Verification

 Code-уровень:

 1. cd backend && ./gradlew test — все существующие тесты должны пройти.
 2. Найти тесты, которые сравнивают рендер промпта (grep -rn "prompt-template\|AgentPromptBuilder" backend/src/test).
 При смене порядка секций в P4 их snapshot-ы протухнут — обновить запуском
 ./gradlew test -Druntime.snapshot.update=true, диффы пересмотреть глазами.
 3. Прогнать unit-тест на buildTaskSection для трёх случаев: fresh, rework
 с instruction != null, rework без instruction. Если такого теста нет,
 добавить (минимум по 5-10 строк на каждый case в существующий test-class
 рядом с AgentPromptBuilder).

 E2E-уровень (на реальном flow):

 4. Поднять backend на H2 (./gradlew bootRun) и frontend (npm run dev).
 5. Запустить простой flow с одним AI-узлом, проверить отрисованный
 prompt.md в <workspace>/.hgsdlc/... — посмотреть глазами:
 маркеры обрамляют то, что обещают; правила 1-7 не противоречат
 друг другу; secции идут User Request → Workflow Progress → Task.
 6. Сделать rework через UI (Audit tab) — проверить, что в новом prompt.md
 появляется Rework Task: + Original Node Instruction (must remain satisfied):, а pendingReworkInstruction после
 прогона очищается
 (через H2-консоль или повторным запросом — поле в RunEntity).
 7. Прогнать flow с пустым списком skills — убедиться, что footer не
 говорит «use available skills».
╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌

 Claude has written up a plan and is ready to execute. Would you like to proceed?

 ❯ 1. Yes, auto-accept edits
   2. Yes, manually approve edits
   3. No, refine with Ultraplan on Claude Code on the web
   4. Tell Claude what to change
      shift+tab to approve with this feedback

 ctrl-g to edit in VS Code · ~/.claude/plans/lucky-jingling-cocke.md

     1. cd backend && ./gradlew test — все существующие тесты должны пройти.
     2. Найти тесты, которые сравнивают рендер промпта (grep -rn "prompt-template\|AgentPromptBuilder"
     backend/src/test). При смене порядка секций в P4 их snapshot-ы протухнут — обновить запуском
     ./gradlew test -Druntime.snapshot.update=true, диффы пересмотреть глазами.
     3. Прогнать unit-тест на buildTaskSection для трёх случаев: fresh, rework
     с instruction != null, rework без instruction. Если такого теста нет,
     добавить (минимум по 5-10 строк на каждый case в существующий test-class
     рядом с AgentPromptBuilder).

     E2E-уровень (на реальном flow):

     4. Поднять backend на H2 (./gradlew bootRun) и frontend (npm run dev).
     5. Запустить простой flow с одним AI-узлом, проверить отрисованный
     prompt.md в <workspace>/.hgsdlc/... — посмотреть глазами:
     маркеры обрамляют то, что обещают; правила 1-7 не противоречат
     друг другу; secции идут User Request → Workflow Progress → Task.
     6. Сделать rework через UI (Audit tab) — проверить, что в новом prompt.md
     появляется Rework Task: + Original Node Instruction (must remain satisfied):, а pendingReworkInstruction после
     прогона очищается
     (через H2-консоль или повторным запросом — поле в RunEntity).
     7. Прогнать flow с пустым списком skills — убедиться, что footer не
     говорит «use available skills».


9 нестыковок найдено, 7 правок применено:

  N1/P1 (Вариант B) — Маркеры переправлены туда, куда они и должны были указывать:
  - [begin system rules] / [end system rules] теперь обрамляют статичные системные правила
  - [begin instruction] / [end instruction] теперь обрамляют реальный пользовательский текст (Node Instruction, Rework
  Task, Original Node Instruction)

  N2/P2 — Правила 1 и 5 объединены в одно непротиворечивое правило 1; убрано противоречие «primary = одно из двух» vs
  «сделай оба»

  N3/P3 — Заголовок Node Instruction (context): → Original Node Instruction (must remain satisfied): / Исходная
  инструкция узла (должна остаться выполненной): — теперь заголовок и правило говорят одно и то же

  N4/P4 — Порядок секций в шаблоне: User Request теперь идёт перед Workflow Progress, а не после

  N5/P5 — Footer разделён на два варианта: с навыками (Use repository rules and available skills.) и без (Use
  repository rules.) — ключ skills_list_empty удалён

  N7 — Термин «Original Node Instruction» добавлен в словарь терминов в system_intro (EN и RU)

  N9/P7 — Делимитеры в ru-локали переведены: [начало системных правил] / [конец системных правил] / [начало инструкции]
   / [конец инструкции]