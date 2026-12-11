---
name: run
description: "Запуск рана (параметры, вложения) и жизнь на консоли: что реально приходит в page_data, полный enum статусов, первое действие и маршрутизация в 4 справочника разбора."
---

# run — хаб домена рана

Если `RUN.debugMode=true` или экран FLOW_DEBUG, сначала читай `flow-debug`: обычные Retry/Recover запрещены, а CANCELLED может допускать checkpoint-продолжение. Общие советы восстановления ниже относятся к обычным run.

Экраны: RUN_LAUNCH, RUN_CONSOLE, FLOW_DEBUG (run-цепочка контекста приходит на любом экране с runId в entity_ids — в т.ч. HUMAN_GATE и AUDIT-экраны)
Назначение: запуск рана флоу кодинг-агента, слежение за ним и первое действие по статусу. Это хаб: карта того, что реально есть в контексте, полный enum статусов и маршрутизация в справочники. Глубина: разбор статуса и симптом-карта → `run-status-triage`; каталог errorCode → `run-node-error-codes`; пайплайн публикации → `run-publish-codes`; ошибки действий 4xx и «зелёный» ран → `run-actions-and-symptoms`. Все справочники всегда на диске — читай по ключу вопроса, а не все подряд.

## Что у тебя в контексте (и чего НЕТ)

### С runId в entity_ids (RUN_CONSOLE и др.) — цепочка блоков (порядок = приоритет бюджета page_data)
- `RUN` — скаляры: id, status, currentNodeId, flowCanonicalName, projectId, featureRequest, aiSessionMode, targetBranch, workBranch, тайминги, publishMode, acpProcessStatus/Command/Pid, errorCode, errorMessage (текстовые поля ≤1000 симв., редуцированные).
- `GATE` — текущий гейт: status, gateKind, nodeId, assigneeRole, openedAt. Полей формы human_input (объявленных артефактов) НЕТ.
- `PROJECT` — id, name, status.
- `AUDIT` — ≤10 событий, отобранных failure-first из последних 50 (selection/scanned/total в блоке); payload ≤1 КБ, секреты замаскированы. (На AUDIT-экранах цепочка та же, но выборка другая: AUDIT_RUNTIME — 50 без отбора, AUDIT_AGENT — 10 только AGENT.)
- `NODE_EXECUTIONS` — ≤50 попыток (есть truncated-флаг): nodeExecutionId, currentLine, nodeId, nodeKind, attemptNo, status, тайминги, durationMs, errorCode + errorMessage/stepSummary/agentSessionId/effectiveModel (каждое ≤400 симв.). currentLine=false означает историческую попытку после отката; не выдавай её ошибку за актуальную.
- `NODE_LOG` — на FLOW_DEBUG при выборе попытки её лог (selection=selected, nodeExecutionId/attemptNo/currentLine); без выбора исторические currentLine=false исключены. Хвост лога (≤200 строк / 8 КБ, замаскирован): при отказе — последней FAILED **non-ai** ноды (command.stdout), иначе — текущей ноды любого kind (для ai это распарсенный agent.stdout — обычное состояние RUNNING-рана; и после CRASHED/FAILED без failure-перехода currentNodeId остаётся на ai-ноде). `agent.stderr` не инлайнится никогда.
- `FLOW_NODES` — структура снапшота ≤30 нод: kind, model, routingType, retryOnErrors, produced/expectedMutations/executionContext, handlers, skill/subagent/mcp refs. Instruction нод НЕТ.
- `ARTIFACTS_LIST` — ≤20 артефактов, только метаданные (path, kind, scope, sizeBytes, versionNo). Содержимого НЕТ.
- `RUN_REPOSITORIES` — ≤10: alias, targetBranch/workBranch, publishStatus/pushStatus/prStatus, publishCommitSha, prUrl, prNumber.
- `GATE_ASK` — userInstructions гейта, если заданы.
- `GATE_CHANGES` — git-дифф гейта, ТОЛЬКО на экране HUMAN_GATE.

### Чего в контексте НЕТ (не жди, не выдумывай)
- `publishErrorStep` и run-level `publishStatus` — полей нет; шаг публикации выводи из errorCode + AUDIT `publish_failed {step}` (разбор — run-publish-codes), per-repo publishStatus/prUrl есть в RUN_REPOSITORIES.
- Живого состояния PR-группы (`merged/closed` по каждому PR) в page_data НЕТ — его отдаёт `GET /api/runs/{runId}/pr-states` (RunPrStateService, тот же SCM-порт, что у publish); в UI это вкладка «Публикация»: бейдж merged/closed в pr-кубике каждой репо-строки, поллинг только пока ран в `awaiting_merge`. `unavailable=true` в pr-states — SCM-вызов не удался (токен/провайдер/сеть), это НЕ ошибка рана.
- `queuedReason` — нет; сигнал — статус QUEUED + audit `run_queued {reason=acp_capacity}`.
- Списка ретраябельных кодов — в контексте его НЕТ (в UI есть); гейт Retry = настройка `runtime-retryable-node-error-codes` + AI-нода + checkpoint. Теги `[retry]/[flow]/[settings]/[block]` в run-node-error-codes — ориентир «чем лечить», не гарантия ретраябельности.
- Сырых файлов воркспейса (`agent.stderr`, command.*.log; для ai-нод в NODE_LOG бывает распарсенный хвост agent.stdout — см. выше), полных стектрейсов, содержимого артефактов, полей формы human_input-гейтов.
- Вложений запуска (`user_files`): ни имён, ни содержимого в page_data НЕТ. Где посмотреть: UI-вкладка Info → Attached files; агенту файлы доступны в `.hgsdlc/user_ctx/` (в промпт инлайном попадает мало — бюджет 8192 симв./16384 байт, остальное агент читает с диска сам).
- RUN_CONSOLE **без** runId — список прогонов, run-контекст пуст: «какие мои раны упали» неотвечаемо, направляй в UI-фильтры.
- RUN_LAUNCH — только `LAUNCH_COMPOSER`: проекты ≤20 + launchableFlows ≤20 (с runtimeAgent). Репозиториев проектов НЕТ — предусловие «у проекта есть репо» из контекста не проверить.

## Маршрутизация: вопрос → справочник
| Вопрос / симптом | Читать |
|---|---|
| Необычный статус, завис, queued, «что нажать» | `run-status-triage` (там же каноническая симптом-карта частых жалоб) |
| Нода/run FAILED с errorCode: «что значит код X, можно ли ретраить» | `run-node-error-codes` |
| publish_failed / WAITING_PUBLISH / awaiting_merge, шаги и коды публикации, состояние PR-группы | `run-publish-codes` |
| Действие вернуло 4xx; «зелёный» ран ведёт себя странно; takeover | `run-actions-and-symptoms` |
| Жалобы про логи/токены/отображение (пустой или дублирующийся NODE_LOG, 0 токенов, node-log 500) | `run-actions-and-symptoms` (§2.6–2.7) |

## RUN_LAUNCH
- Три входа: проект, флоу, промпт задачи. Помогайте точнее сформулировать промпт; выборы проекта/флоу сами не переформулируйте.
- Запуск жёстко блокируется любым из: нет репо у проекта, нет `canonical_name` у флоу, пустая задача. Наличие репо в контексте не видно — не утверждай «репо есть/нет», называй причину из ошибки запуска.
- Вложения к запуску (опционально): до 10 файлов, ≤5 МБ каждый и ≤10 МБ суммарно; форматы `md, txt, json, xml, xsd, yaml, yml, docx, doc, xlsx, xls`. Office-файлы агент получает не сырыми: docx/doc → markdown-экстракт, xls/xlsx → по одному csv на лист (≤100 листов на книгу), всё лежит в `.hgsdlc/user_ctx/`. Ошибки форм-валидации зеркалят серверные (400): лимиты, формат, дубликаты имён.
- При repeat-run вложения не переносятся автоматически — файлы нельзя подставить в форму за пользователя; в форме есть подсказка с прежними именами, просите приложить исходные файлы заново.
- Все параметры запуска (проект/ветки, флоу, промпт, env, publish/gate-режимы, work_branch, вложения) — редактируемые поля формы; Launch активна, только когда выбраны проект и флоу и промпт непуст. После запуска страница ведёт на `/run-console?runId=<id>`. Ограничение: при publish_mode=pr с несколькими репозиториями work_branch задать нельзя — ветка детерминирована (`run/<runId>`), это защита find-or-create PR при retry.

## Гейты на консоли рана
- Гейт рендерится в панели: `human_input` — форма ввода, `human_approval` — апрув или доработка.
- Действовать по гейту может только `assignee_role` гейта или платформенный оператор; остальные видят «Waiting for <role>» — скажите им, что действовать тут нельзя, и не предлагайте кнопки, которых у них нет.

## RUN_CONSOLE
- Без runId — список прогонов (поиск, фильтры по проекту/статусу); детальный вид открывается по клику.
- Панели детального вида: Run (статус, проект/флоу, ветка, тайминги, промпт задачи, token usage), Graph, Timeline, Info (в т.ч. Attached files — отображаемые имена вложений), Публикация (publish-пайплайн и PR-группа по репо-строкам: live-бейджи merged/closed, пока ран в `awaiting_merge`), при выборе ноды — её лог и панель гейта. Artifacts — по нодам.
- Триаж: Timeline + AUDIT-блок → проблемная нода → её errorCode/NODE_LOG. Если сигналов мало — в UI вкладка Audit даёт фильтры (нода/тип/актор) и подгрузку старых событий; направляй туда, а не проси пересылать тексты.

## Статусы рана и восстановление
- Статусы рана в точности (полный enum `RunStatus`):
  `created | running | queued | waiting_gate | human_takeover | waiting_publish | publish_failed | awaiting_merge | waiting_external_gate | stopping | crashed | completed | failed | cancelled`.
  Не выдумывайте другие. Статусов «paused» нет; `queued`, `cancelled`, `waiting_publish`, `human_takeover`, `awaiting_merge` — реальны (разбор каждого — в `run-status-triage`). Активные (доступен Stop): `created`…`publish_failed`, `awaiting_merge`; терминальные: `crashed|completed|failed|cancelled`. Раны publishMode=PR после открытия всех PR переходят в `awaiting_merge` (publish SUCCEEDED, audit `publish_awaiting_pr_merge`) и ждут ручного мёрджа в SCM-хосте; когда все PR группы смёрджены — серверный шедулер сам переводит ран в `completed` (audit `publish_pr_group_merged`) (разбор — в `run-publish-codes`).
- `awaiting_merge` — активное ожидание мёрджа, не recovery-путь: ран блокирует параллельные запуски по flow и оверлап расписаний, поллинг рана во фронте продолжается, рестарт backend его не трогает (не входит в restart recovery — publish уже SUCCEEDED). Мёрдж выполняют люди в SCM-хосте; шедулер RunPrStateService опрашивает PR каждые ~30с (свойство `runtime.pr-state-poll-interval-ms`). PR, закрытый без мёрджа, ран НЕ финализирует — ран ждёт решения человека (виден live-статус closed, доступен Cancel); при новом publish-проходе такой PR пересоздаётся, а не переиспользуется (audit `publish_stale_pr_recreated`).
- Три пути восстановления не путайте: `failed` (нода упала) → повторить ноду; `crashed` (процесс умер) → восстановить ран; `publish_failed` → Retry publish (карта шаг→код→фикс — run-publish-codes). Прежде чем советовать, уточните, какой путь нужен пользователю.
- Retry ноды доступен не при любом `failed`: нужен ретраябельный errorCode + AI-нода + checkpoint (гарды 409/400 — run-actions-and-symptoms).

## Подводные камни
- Справочники разбора всегда на диске у любой сессии (не «грузятся только в консоли рана») — выбирай по ключу вопроса из таблицы выше и не выдумывай содержимое непрочитанных.
- Отмена применяется по мере возможности: застрявший процесс может не остановиться немедленно — посоветуйте перепроверить статус, а не обещайте мгновенное завершение.
- Секреты из payload аудита вырезаются до попадания в твой контекст (payload ≤1 КБ), в UI пейлоады видны целиком; логи нод ограничены — ссылайтесь на вкладки Audit/Node log, не просите вставлять текст целиком.
- Живой прогресс-стейдж «Running step X of Y» — это экран PRODUCT_PIPELINE, см. скилл `product-pipeline`.
