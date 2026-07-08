# Дизайн: номер задачи (task_ref) в коммите / PR / имени ветки

Дата: 2026-07-08

## Проблема

При прогоне задач шедьюлером (и в обычном RUN) в коммите публикации не пишется
номер задачи. По коммиту невозможно понять, к какой задаче он относится.

Сейчас commit-сообщение рендерится из `publish-commit-message-template.txt` с полями
`RUN_ID`, `FLOW_CANONICAL_NAME`, `WORK_BRANCH`, `TARGET_BRANCH`, `INITIAL_USER_REQUEST`.
Номер задачи (Jira-ключ, напр. `PROCREDIT-1234`) агент выбирает **динамически во время
прогона** — в системе он нигде не сохраняется (нет поля в `RunEntity`, нет упоминания
Jira в коде). Значит, чтобы попасть в коммит, ключ надо сначала извлечь из результата
работы агента.

## Ключевые решения

- **Извлечение**: агент **явно декларирует** выбранную задачу через существующий
  механизм `step_summary` (вариант A). Не полагаемся на regex-угадывание.
- **Одна задача на прогон**: агент выбирает ровно одну задачу; хранится один ключ.
- **Отображать везде**: тело коммита, PR (title + body), имя work-ветки.
- **Префикс типа задачи** (`feature`/`bugfix`/…): конфигурируется **при запуске**
  (поле `branch_prefix` на Run); шедьюлер берёт из Schedule-конфига, ручной запуск — из
  формы RUN. Применяется везде (ветка/PR/коммит).
- **Имя ветки**: локальное имя `run/<uuid>` не трогаем; при публикации пушим под
  remote-ref с ключом (`git push origin run/<uuid>:refs/heads/<effective>`).
  Идемпотентно, безопасно для retry.
- **Область**: механизм работает и для шедьюлерных, и для обычных RUN-прогонов
  (извлечение через `step_summary` одинаково для всех прогонов; публикация — общий путь).

## 1. Данные и извлечение `task_ref`

- `backend/src/main/resources/schemas/step-summary-ai.schema.json` — добавить опциональное
  строковое поле `task_ref` (НЕ в `required`; `additionalProperties` уже `true`, обратная
  совместимость сохраняется).
- `RunEntity` — новые nullable-поля:
  - `task_ref VARCHAR(64)`
  - `branch_prefix VARCHAR(64)`
- Liquibase-миграция `070-run-task-ref-and-branch-prefix.sql` (фактический максимум на
  2026-07-08 — `069`; CLAUDE.md с числом 051 устарел — сверить актуальный на момент
  реализации), зарегистрировать в `db.changelog-master.yaml`.
- Извлечение: в `AiNodeExecutionService`, рядом с `extractStepSummaryRoute`
  (`AiNodeExecutionService.java:348`) — новый `extractStepSummaryTaskRef(stepSummaryJson)`.
  Если ключ найден и `run.taskRef` ещё пуст — сохранить на Run через tx-сервис
  (**первый непустой выигрывает**, т.к. одна задача на прогон).
- Промпт `backend/src/main/resources/runtime/prompt-texts.{ru,en}.yaml` — инструкция агенту:
  если задача выбиралась (напр. из Jira), записать её ключ в `task_ref` step-summary.

## 2. Конфиг префикса (`branch_prefix`)

Поле на Run, задаётся при запуске из двух точек:

- **Шедьюлер**: `RunScheduleEntity` + `CreateRunScheduleCommand` + REST (`RunScheduleController`,
  `RunScheduleRestMapper`) + фронт (форма Schedule). `RunScheduleDispatchJob` мапит
  `schedule.branchPrefix → run.branchPrefix` при создании прогона.
- **Ручной RUN**: `CreateRunCommand` + REST + фронт (форма RUN).

Валидация значения на входе: `branch_prefix` тримится и обрезается до 64 символов (лимит колонки
`VARCHAR(64)`); пустое значение = без префикса. Недопустимые для имени ветки символы не
отклоняются на этом шаге, а САНИТИЗИРУЮТСЯ (заменяются на `-`) позже, при построении имени ветки в
`RunPublishNaming.effectiveBranchName`.

## 3. Формирование имён — единая утилита `RunPublishNaming`

Детерминированно от (`branchPrefix`, `taskRef`, `shortRunId`) — имена стабильны при retry.

**Имя ветки (effective push name):**

| Условие | Результат |
|---------|-----------|
| есть `taskRef` | `{prefix}/{taskRef}-{shortRunId}` — напр. `feature/PROCREDIT-1234-f29dd0a8` |
| префикс без ключа | `{prefix}/{shortRunId}` |
| ничего | `run/{uuid}` (текущее поведение) |

- Санитизация под git-ref (запрещённые символы → заменяются/удаляются).
- `shortRunId` — короткий префикс UUID (для уникальности при коллизии ключей между прогонами).

**Коммит (тело):** дополнительная строка `Task: {prefix}/{taskRef}` — рендерится **только**
если ключ есть; при отсутствии строка опускается (пустая строка не остаётся).

**PR:**
- title: `{prefix}/{taskRef}: Runtime run {id}: {flow}` (без ключа — как сейчас:
  `Runtime run {id}: {flow}`);
- ключ также в теле PR.

## 4. Проброс в публикацию (`RunPublishService`)

- Новые токены `{{TASK_REF}}` и `{{TASK_PREFIX}}` в
  `publish-commit-message-template.txt` и `publish-pr-body-template.md`.
- Рендерер (`renderTemplate`) умеет опускать пустую `Task:`-строку, когда `task_ref` пуст.
- Push work-ветки (`RunPublishService.java:179`) и PR-создание (`RunPublishService.java:367`)
  используют effective push name из `RunPublishNaming`.
  Локальное имя ветки (`run/<uuid>`) не меняется:
  `git push origin run/<uuid>:refs/heads/<effective>`.

## 5. Крайние случаи

- **Нет `task_ref`** (агент не выбрал задачу / ручной прогон без задачи) → текущее
  поведение; `Task:`-строка и ключ в PR/ветке опускаются.
- **Идемпотентность retry**: effective-имя детерминировано от сохранённых полей Run →
  повторный push идёт в тот же ref, конфликтов нет.
- **Известное ограничение**: если work-ветку уже пушнули под `run/<uuid>` через
  human-takeover (`HumanTakeoverService.java:107`), при публикации появится второй remote-ref
  с ключом (старый `run/<uuid>` останется). Для автономных шедьюлерных прогонов не
  воспроизводится (takeover требует человека). Фиксируем как осознанное ограничение;
  при необходимости — отдельная доработка (удаление старого ref).

## 6. Тестирование

- **Unit `RunPublishNaming`**: все ветвления имени ветки + санитизация недопустимых символов.
- **Извлечение `task_ref`** из step_summary: поле есть / отсутствует / пустое; правило
  «первый непустой выигрывает» при нескольких AI-нодах.
- **Рендер шаблонов** коммита и PR: с ключом и без (проверка, что пустая `Task:`-строка
  не попадает в сообщение).
- **Интеграция schedule→run**: проброс `branch_prefix` из Schedule в Run при диспетчеризации.
- Существующие regression/snapshot-тесты публикации не должны ломаться при пустом `task_ref`.

## Затрагиваемые файлы (ориентир)

- `backend/.../resources/schemas/step-summary-ai.schema.json`
- `backend/.../domain/execution/RunEntity.java`
- `backend/.../domain/execution/RunScheduleEntity.java`
- `backend/.../resources/db/changelog/070-run-task-ref-and-branch-prefix.sql` + `db.changelog-master.yaml`
- `backend/.../application/execution/service/AiNodeExecutionService.java`
- `backend/.../application/execution/service/NodeExecutionSupportService.java` / `StepSummaryService`
- `backend/.../application/execution/command/CreateRunCommand.java`
- `backend/.../application/execution/command/CreateRunScheduleCommand.java`
- `backend/.../application/execution/service/RunScheduleDispatchJob.java`
- `backend/.../application/execution/service/RunPublishService.java` (+ новый `RunPublishNaming`)
- `backend/.../resources/runtime/publish-commit-message-template.txt`
- `backend/.../resources/runtime/publish-pr-body-template.md`
- `backend/.../resources/runtime/prompt-texts.ru.yaml` / `.en.yaml`
- REST: `RunScheduleController`, `RunScheduleRestMapper`, run-контроллер
- Frontend: формы Schedule и RUN (поле branch_prefix)
