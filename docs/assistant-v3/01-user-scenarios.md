# Пользовательские сценарии AI-ассистента по страницам

Этот документ — каталог того, **что пользователь реально делает** с AI-ассистентом на каждой странице hgsdlc: какую цель преследует, какой контекст со страницы релевантен, как именно этот контекст должен подаваться в модель (целиком / саммари / хэш-ссылка / инструмент-lazy), какого он размера и какой per-page скилл должен вести ответ. Документ — мост между рекон-разведкой (крупные backend-источники, ACP-инфраструктура, prior-art) и дизайном механизма управления контекстом: он фиксирует «единицу работы ассистента» до того, как мы решаем, как хэшировать/компактить/ре-инжектить.

Все ссылки на файлы/сущности — реальные. Размеры — из recon. «Стратегия подачи» — это рекомендация для контекст-менеджера, а не текущее поведение (сейчас ассистент — stateless stub `adapters/rest/assistant/AssistantController.java`, 52 строки, `CANNED_REPLIES`).

---

## 1. Как пользователь вообще пользуется ассистентом

### 1.1. Два режима оверлея

`AssistantOverlay` смонтирован глобально в `app/shell` (рядом с `AppShell`), внутри `RequireAuth` — оверлей присутствует на всех защищённых страницах. Режим работы определяется хуком `useAssistantMode` (фронт, чистая функция `detectGateContext(pathname, search)`):

- **режим `gate`** — на страницах с активным гейтом (`/human-gate`, `/gate-input`, `/gate-approval`, плюс GATE_TAB_ROUTES `/run-console`/`/flow-debug` при открытом гейте). Использует существующую gate-chat инфру: `askGate` (POST `/gates/{gateId}/ask`), `fetchGateChat`, `fetchGateChatModels`. Персистит сообщения в `gate_chat_messages` (отдельная таблица). Бэкенд `GateAskService` резьюмит апстрим-ACP-сессию AI-ноды (`connection.loadSession(agentSessionId)` на per-run процессе).
- **режим `stub`** (он же «глобальный») — на всех остальных ~22 страницах. Сейчас вызывает `sendAssistantMessage(text)` → POST `/api/assistant/chat { message }` → CANNED_REPLIES. История живёт in-memory в `threadsRef` (один общий `global` thread, без персистентности), `activeContextSection` **не передаётся**.

**Критическая заметка для дизайна:** режим `stub` сегодня **не шлёт странице-контекст вообще**. Любой будущий механизм управления контекстом требует сначала «провести провод» — фронт должен эмитить `pageId` + сериализованный кураторский page-context (page id + дескрипторы крупных элементов) в теле запроса. Без этого wire любой бэкенд-хэш/dedup/ре-инъекция — мёртвый код. Это **первое препятствие** перед любым вариантом дизайна.

### 1.2. Что пользователь видит в UI

`AssistantOverlay` (иконка/кнопка) → `AssistantWindow` с `AssistantToolbar` (контекст-хинт «Run X · node Y»), `AssistantMessageList` (история), `AssistantInput` (вопрос + выбор модели в gate-режиме). Ассистент **только-советует** (read-only): никаких мутатор-инструментов (cancel/retry/recover/publish/save) — пользователь выполняет действия через UI сам. Это и архитектурное решение (least privilege, см. дизайн-доки), и оборона от indirect prompt-injection из run-контекста.

### 1.3. Типичные классы задач (сквозь страницы)

| Класс | Где | Что делает ассистент |
|---|---|---|
| **Конфигурация** | run-launch, flow-editor editor, catalog/editor, project/settings, platform/settings, schedule | Подсказывает валидные значения, объясняет tradeoffs (gate_mode/publish_mode/scope/coding_agent), валидирует форму, объясняет ошибки валидации. Контекст малый (форма + справочники) — подаётся целиком. |
| **Разбор упавшего/зависшего рана** | run-console, flow-debug, inbox, overview, prompt-package, audit | Локализует failed-ноду, объясняет `error_code`/`error_message`, читает хвост лога, предлагает retry/recover. Контекст: run-сводка + таймлайн + **хвост лога** (крупный, append-heavy). |
| **Помощь с флоу** | flow-editor editor/debug, catalog/listings | Чинит ошибки `FlowValidator`, объясняет топологию, предлагает правку переходов/instruction. Контекст: flow_yaml (монолитный, до 44KB/~12k токенов) + Problems (малый, свежий). |
| **Объяснение артефакта/аудита/промпта** | runtime/artifacts, audit-runtime/agent/review, prompt-package | Пересказывает назначение/содержимое, объясняет действия агента/решения ревьюеров. Контекст: метаданные (мало) + контент артефакта/события (потенциально крупный, до 512KB/~125k токенов) — подаётся lazy. |
| **Ревью изменений / гейт** | gate/human-gate, code-таб | Помогает решить approve/rework/submit-input, объясняет diff. Контекст: produced-артефакт + git-changes summary + selectedDiff. |
| **Триаж / дашборд** | overview, inbox, run-console list, benchmark/cases, catalog/listings | Ранжирует «что горит», куда прыгнуть первым. Контекст: списки-сводки (умеренный размер) — саммари. |

---

## 2. Сценарии по доменам

Ниже — таблицы по доменам. Колонки:
- **Сценарий** — что хочет пользователь.
- **Триггер** — когда он спрашивает.
- **Контекст со страницы** — какие данные релевантны + источник (backend endpoint/сущность).
- **Стратегия подачи** — `целиком` / `саммари` / `хэш-ссылка` / `инструмент-lazy` (определения ниже).
- **Размер** — оценка из recon.
- **Per-page скилл** — рабочее имя скилла, который ведёт ответ.

**Стратегии подачи:**
- `целиком` — малый/стабильный сигнал, инлайнить каждый ход (справочники, скаляры, Problems, текущая строка рана).
- `саммари` — сводка/агрегат вместо сырого списка/блоба (tail лога, счётчики статусов, outline топологии).
- `хэш-ссылка` — крупный, медленно-меняющийся элемент (flow_yaml snapshot, produced-артефакт по версии) — SHA-256 + `last_input_tokens` как ключ dedup-skip (по образу откатанной миграции 092), целиком пере-подавать только при смене хэша.
- `инструмент-lazy` — крупный/потенциально-огромный элемент (лог ноды, контент артефакта, код-дерево, file-comparison бенчмарка) — в окно подаётся только локатор + размер + digest, тело агент тянет через read-only инструмент (по образцу `NodeLogService.readNodeLog(offset, 256KB)`, `RuntimeQueryService.findArtifactContent(cap 512_000)`) **только если нужно**, под `AuthorizationService.requireRunView(runId, user)`.

---

### 2.1. Runtime-кластер: список прогонов, детали, запуск

Домен `runtime/`. Реальных роута два: `/run-console` (без `runId` — список `RunListView`; с `runId` — `RunDetailView`, 4-панельный дебаггер) и `/run-launch`. `run-detail` и `code` — feature-библиотеки внутри `/run-console?runId=X`.

#### 2.1.1. /run-console без runId — триаж списка прогонов

| Сценарий | Триггер | Контекст со страницы | Стратегия | Размер | Per-page скилл |
|---|---|---|---|---|---|
| Триаж зависших/упавших прогонов | «что у меня зависло/упало» | Список прогонов: GET `/api/runs?limit=200` → `listAccessibleRuns(user)` (team-фильтр на бэке; поля id/status/error_code/project/updated_at/current_node). Справочник `RunStatus` + `retryable_node_error_codes`. | саммари (компактный дайджест по статусам + старейшие active/failed) + целиком (справочник) | ~20–40KB список (200 строк × скаляры); справочник <1KB | `run-triage` |
| Объяснить статус выбранного из списка рана | клик на строку + «а этот почему упал?» | Строка рана (`RunResponse` из того же списка): status/error_code/error_message/project/updated_at | целиком (одна строка, малая) | ~200–500 байт + error_code/message единицы KB | `run-status-explainer` |

**Ожидаемое действие:** сгруппировать запуски по статусу, подсветить самые старые active и failed/publish_failed, расшифровать `error_code`, предложить переход в детали конкретного `runId`. Предупредить, что `cancel`/`retry`/`recover` **не помечены `@Idempotent`** (только `POST /runs createRun`) — повторный клик может дать дубль.

#### 2.1.2. /run-console?runId=X (RunDetailView) — разбор упавшего/зависшего рана

| Сценарий | Триггер | Контекст со страницы | Стратегия | Размер | Per-page скилл |
|---|---|---|---|---|---|
| Найти failed-ноду и причину | ран failed/crashed/stuck, «почему упал/висит» | Run-сводка (GET `/runs/{runId}`: status/error_code/error_message/current_node_id/current_gate/token_usage/retryable_node_error_codes). Топология графа из `flow_snapshot` (FlowModel). Execution Timeline (GET `/runs/{runId}/nodes`: status/попытки/длительность/step_summary_json/error). Лог failed-ноды (GET `/runs/{runId}/nodes/{execId}/log?offset=N` → `NodeLogResult`, 256KB chunk; файл `nodes/{nodeId}/attempt-N/{agent,command}.stdout.log`). | целиком (сводка + топология переходов текущей ноды) + саммари-дельта (timeline — только новые node_execution_id с seen-маркера) + инструмент-lazy (хвост лога через offset, НЕ целиком) | сводка ~1–3KB; timeline ~0.3–2KB/запись × десятки; **лог — 256KB на chunk, суммарно единицы-десятки MB на AI-ноду (~250k токен/MB), может переполнить всё 200k окно Claude одной нодой** | `run-failure-diagnosis` |
| Инспекция промпта AI-ноды (что реально ушло агенту) | открыт таб Prompt в `NodeDetailPanel` для AI-ноды | `rendered_prompt` + `skill_refs`/`subagent_refs` из audit-события `prompt_package_built`: GET `/runs/{runId}/audit/query?nodeExecutionId=..&eventType=prompt_package_built&limit=1` → `payload.rendered_prompt`. Инструкция выбранной ноды + handler-переходы из `flow_snapshot`. | хэш-ссылка (SHA-256(rendered_prompt) + last_input_tokens как ключ dedup-skip) + целиком (только instruction выбранной ноды, не все) | rendered_prompt — десятки-сотни KB (но в audit усекается до 16000 символов ~4k токен в `AuditTxService`); instruction 1–10KB/ноду | `prompt-inspector` |
| Объяснить аудит-события и артефакты ноды | таб Audit/Artifacts в `NodeDetailPanel` | Audit (GET `/runs/{runId}/audit/query?limit=50&cursor=..` → `AuditQueryResult`, **НЕ** непагинируемый `/audit`). Метаданные артефактов (GET `/runs/{runId}/artifacts`: ArtifactResponse[]). Контент артефакта (GET `/runs/{runId}/artifacts/{versionId}/content`; cap `findArtifactContent` 512_000 байт, свыше → null). | инструмент-lazy (audit cursor-пагинация — фронтом не используется, но готов) + целиком (метаданные артефактов) + инструмент-lazy (контент артефакта по выбранной версии, с size+checksum) | audit 50 событий × payload ≤16KB; артефакт метаданные <10k токен; контент 5–50KB типично, худший ~500KB ≈ 125k токен | `run-artifact-audit-explainer` |

**Ожидаемое действие (диагноз):** указать на failed-ноду в таймлайне, пересказать `step_summary`/`error`, прочитать хвост лога лениво, объяснить корневую причину, предложить retry/recover. Переиспользовать тот же log-эндпоинт и `AcpAgentLogParser` — не дублировать чтение файлов. **Любой доступ к run-контексту — строго через `requireRunView(runId, user)`** (фикс известной cross-tenant CVE: `AssistantRunSessionService.listRunSessions(runId==null)` + `bindOrCreate.findById(runId)` без team-фильтра; метод есть в `RuntimeController` ×11).

#### 2.1.3. /run-launch — конфигурация и запуск прогона

| Сценарий | Триггер | Контекст | Стратегия | Размер | Per-page скилл |
|---|---|---|---|---|---|
| Помощь в конфигурации запуска | «как настроить этот запуск» | Состояние формы (project/flow/repo, feature_request, gate/publish modes, env-vars, hooks) + lookup-эндпоинты. Сводка выбранного flow (node count, kinds, gates). Runtime settings (coding_agent, ai_timeout, acp_idle_timeout, allow_parallel_runs, prompt_language). | целиком (форма, справочники) + саммари (flow — только структура/метрика, не полный YAML) | форма ~1–5KB; сводка flow ~1–2KB; settings малый | `run-launch-config` |
| Предстартовая оценка размера/корректности контекста | перед Launch, «всё ок / не ляжет ли агент» | Сводка flow + бюджет inline-артефактов (`max-inline-artifact-tokens=16384`). retry_policy/completion_policy выбранной ноды. | саммари | ~2–4KB | `run-launch-config` |

**Ожидаемое действие:** объяснить tradeoffs `gate_mode` (off/on_each_node/manual) и `publish_mode`, валидировать env-vars/branch-overrides/repository_aliases против выбранных репозиториев, предупредить о несовпадении `coding_agent` flow vs runtime. Запуск (`POST /runs`, `@Idempotent`) выполняет пользователь.

#### 2.1.4. Code-таб (CodeChangesWorkbench внутри RunDetailView)

| Сценарий | Триггер | Контекст | Стратегия | Размер | Per-page скилл |
|---|---|---|---|---|---|
| Ревью изменений кодинг-агента (diff / changeStatus) | «что агент поменял» | Список изменений (GET `/runs/{id}/changes`, `MAX_CHANGES=2000`, truncated flag). Контент/diff файла (GET `/runs/{id}/diff?path=`, `/file?path=`; `MAX_CONTENT_BYTES=1MB`, tooLarge, content_hash). Дерево кода один уровень (GET `/runs/{id}/tree?path=` → `RunCodeTreeResult`). `editMode` (readonly/direct-save/buffered) + `takeover_mode`. | саммари (число файлов + сгруппированные пути по changeStatus/produced; НЕ весь diff inline) + инструмент-lazy (контент/diff выбранного файла, с tooLarge-флагом и content_hash) + целиком (один уровень дерева + editMode) | changes до 2000 файлов; файл KB→MB capped 1MB; один уровень дерева <2KB | `run-code-review` |
| Помощь при human takeover | начат/продолжается takeover, «как сохранить правки» | `takeover_mode` (local|external), `expected_remote_head_sha`, editablePaths. Текущий head_sha/ветка воркспейса. | целиком (малые скаляры) | <0.5KB | `run-code-review` (takeover-helper) |

**Ожидаемое действие:** дать саммари изменённых файлов, расшифровать changeStatus/produced-метки, по запросу показать diff файла (lazy). Прямой save возможен только в `human_takeover` local (`editMode=direct-save`); для external — правки во внешнем IDE и сверка `expected_remote_head_sha`. Code-таб и gate-review делят один компонент `CodeChangesWorkbench` с разными `DataSourceAdapter` — per-page skill должен учитывать `editMode` и `filterPaths`/`editablePaths` гейта.

---

### 2.2. Runtime-кластер: гейты, inbox, schedule

Домен `runtime/` (gate/human-gate/inbox/schedule). Здесь ассистент уже сегодня работает в `gate` режиме через `askGate` (но не стримит — POST `/gates/{id}/ask` → `{answer}`).

#### 2.2.1. gate / human-gate — поверхность ревью

| Сценарий | Триггер | Контекст | Стратегия | Размер | Per-page скилл |
|---|---|---|---|---|---|
| Решение approve/rework — обосновать соответствие инструкции | оператор на гейте, «выполнил ли агент инструкцию» | NODE_INSTRUCTION (из `run.flow_snapshot_json` → `NodeModel.instruction`, `resolveNodeInstruction`). Сводка изменений гейта (GET `/gates/{id}/changes`: filesChanged/addedLines/removedLines/statusLabel + git_changes/run_scope_changes). Метаданные produced-артефакта (scope/kind/sizeBytes/checksum/versionNo). selectedDiff (body POST `/gates/{id}/ask.selected_diff`). | целиком (NODE_INSTRUCTION — стабилен на время гейта, первичный критерий) + саммари (changes counts+paths) + целиком (метаданные артефакта, **не контент**) + целиком (selectedDiff — each-turn, выбирается под вопрос) | instruction 0.5–10KB; summary ~0.5–2KB; метаданные артефакта <150 токен; selectedDiff KB | `gate-review-decision` |
| Разбор подозрительной правки через «Ask agent» | выделен фрагмент диффа, «почему агент изменил это» | gate-chat история (`gate_chat_messages`, content TEXT; `GateAskService.buildChatHistorySection` реинлайнит ВСЮ историю каждую реплику — антипаттерн). Апстрим AI-сессия ноды (resume по sessionId из `NodeExecutionEntity.agentSessionId`). NODE_INSTRUCTION + selectedDiff. | саммари (старые пары чата) + целиком (последние N ходов) + хэш-ссылка (SHA-256(history) для dedup-skip — иначе окно переполнится) | история растёт без лимита KB → десятки KB; instruction 1–3KB; selectedDiff KB | `gate-ask-agent` (поверх gate-chat infra) |
| Подготовить Request Rework с per-file/per-selection инструкциями | «вернуть на доработку, как сформулировать» | Список изменённых файлов + status_label. selectedDiff per selection. Полный FlowModel (для понимания on_rework handler текущей ноды). Rework policies (keep_changes/discard, session_policy) — форма. | саммари inline (changes) + целиком (selectedDiff) + хэш-ссылка (flow_snapshot — inline только handler-переходы текущей ноды + produced/expected) + целиком (policies) | changes summary ~0.5–2KB; flow_snapshot единицы–десятки KB (до ~44KB) | `gate-rework-authoring` |
| Собрать артефакт human_input по схеме | гейт human_input ждёт ввода, «какой формат нужен» | Ожидаемая схема (expected_mutations/produced_artifacts/execution_context artifact_ref текущей ноды). NODE_INSTRUCTION. Существующая версия артефакта (если была попытка). | целиком (схема/метаданные + instruction) + инструмент-lazy (контент-образец) | схема 0.5–2KB; instruction 1–3KB | `gate-input-authoring` |
| Takeover — куда вмешиваться и сверка с base SHA | start/continue takeover | takeover_mode + expected_remote_head_sha + buffered-editablePaths. Один уровень дерева кода. Контент/diff файла (только takeover_mode=local). | целиком (форма + верхний уровень дерева) + инструмент-lazy (контент файла) | дерево <2KB; файл до 1MB capped | `gate-takeover-guide` |

**Ожидаемое действие:** цитировать конкретные фрагменты инструкции и кода, указывать расхождения, рекомендовать approve (с перечнем проверенных артефактов) либо формировать список замечаний для rework. **Не выполнять approve/rework сам** — только обосновывает.

**Контекст-менеджмент (открытый вопрос):** `GateAskService.buildChatHistorySection` реинлайнит всю историю каждую реплику без токенизации/тримминга — готовый антипаттерн. Полный git-diff гейта (`GateChangesResponse`) агенту **не отдаётся** — он видит файлы workspace только сам через инструменты; `selectedDiff` — единственный элемент страницы, явно идущий в LLM-контекст. Шаблон ask-промпта зафиксирован в classpath `runtime/ask-prompt-template.{en,ru}.md` со слотами.

#### 2.2.2. /gates-inbox (GatesInboxPage)

| Сценарий | Триггер | Контекст | Стратегия | Размер | Per-page скилл |
|---|---|---|---|---|---|
| Триаж — найти срочные/зависшие гейты | «что требует внимания» | Enriched-список гейтов: клиентский join `/gates/inbox` + `/runs?limit=500` (хардкод) + `/projects` (N+1-style параллельный фетч). Статистика (approvals/inputs/awaiting). | саммари (counts по status/kind/project + top-N старейших AWAITING_DECISION) + хэш-ссылка (полный список — серверный join/DTO предпочтительнее сырых 3 списков) | сотни записей, средне-крупный payload | `inbox-triage` |
| Роутинг — подсказать следующий гейт после текущего | после approve/submit-input, «что дальше» | Delta enriched-списка с прошлого seen-маркера. Контекст «откуда пришёл» (текущий runId/status, только что обработанный gateId). | хэш-ссылка + delta (новые/изменившиеся с seen) + целиком (контекст «откуда») | сотни записей | `inbox-next-router` |
| Объяснить, почему конкретный гейт висит | клик на зависший гейт | gate payload (user_instructions/instruction/comment). run status + current_node + error_code/message. Хвост лога ноды. | целиком (payload + run-скаляры) + саммари (tail лога + error-строки) + хэш-ссылка (полный файл лога) | payload KB; лог единицы–десятки MB на длинной AI-ноде | `inbox-gate-diagnose` |

**Ожидаемое действие:** ранжировать очередь, выделить самый старый AWAITING_DECISION и/или зависший input, объяснить статус, дать ссылку на конкретный `gateId`. N+1-style клиентский join — кандидат на серверный join/DTO.

#### 2.2.3. /schedule (SchedulePage)

| Сценарий | Триггер | Контекст | Стратегия | Размер | Per-page скилл |
|---|---|---|---|---|---|
| Создать cron-расписание — env-vars/branch-overrides | форма create schedule, «какие env нужны» | Обязательные env-vars выбранного flow (сейчас парсятся из полного flow_yaml через `fetchFlowDetails`). Репозитории проекта + aliases. Опции publish_mode/gate_mode/overlap_strategy/pr_commit_strategy. | саммари (только список env-var имён + default — нужен server-side env-vars endpoint, чтобы не тянуть весь YAML) + целиком (aliases/branches/enum-опции) + хэш-ссылка (flow_yaml) | flow_yaml единицы–десятки KB тянутся ради списка имён env-vars | `schedule-config-helper` |
| Почему расписание не запустилось / когда next_fire | строка без last_run или с ошибкой | Строка расписания (cron, status PAUSE/ACTIVE, overlap_strategy, last_run, next_fire, last_error). Статус/ошибка последнего запуска. Метаданные flow snapshot. | целиком (строка) + inline (status+error_code/message) + хэш-ссылка (flow metadata) | малые скаляры + last_error TEXT | `schedule-diagnose` |
| Preview последствий pause/resume/trigger/delete | «что будет если» | Строка расписания + overlap_strategy + наличие активного run. Поведение overlap_strategy (REPLACE/QUEUE/SKIP/FAIL). | целиком (строка + run status) + саммари (одно предложение на стратегию) | малый | `schedule-action-preview` |

**Ожидаемое действие:** показать preview (что будет с активным run при trigger), что удалится при delete. **Деструктивные операции — только направлять, не выполнять.**

---

### 2.3. Runtime-кластер: artifacts / audit / prompt-package

Домен `runtime/` (ArtifactsPage, DeltaSummaryPage, AuditRuntimePage/Agent/Review, PromptPackagePage). Все эндпоинты уже защищены `requireRunView` — CVE-фикс актуален только если ассистент делает собственный port-запрос в обход `RuntimeController`.

#### 2.3.1. /runtime/artifacts + /runtime/delta-summary

| Сценарий | Триггер | Контекст | Стратегия | Размер | Per-page скилл |
|---|---|---|---|---|---|
| Объяснить назначение выбранного артефакта | «что это за файл / зачем / что внутри» | Метаданные (GET `/runs/{runId}/artifacts`: ArtifactResponse[]). Метаданные выбранной версии. Контент (GET `/runs/{runId}/artifacts/{versionId}/content` → `ArtifactContentResult.content` из ФС по `artifact.path`; cap `findArtifactContent` 512_000 байт, свыше → null). | целиком (список метаданных + метаданные версии) + инструмент-lazy (контент по выбранной версии при необходимости) + при size>~50KB — саммари+size+checksum вместо wholesale; binary=true → только метаданные | метаданные <10k токен; контент типично 5–50KB (~1.3–12k токен), худший ~500KB ≈ 125k токен (риск переполнения окна) | `runtime-artifact-explainer` |
| Диагноз «почему артефакт пустой/не загружается» | в UI пустой JSON.stringify | Метаданные (sizeBytes, checksum, kind, path, versionNo). Контент отсутствует (null при size>512_000 → 404; бинарник → пустой контент). | целиком (метаданные) + хэш-ссылка (отдаём только size+checksum+binary-флаг, не тело) | <150 токен | `runtime-artifact-inspector` |
| Оценить дельту прогона (DeltaSummaryPage) | «итоги прогона / сколько Produced / на какой ноде» | Run-сводка (status, current_node_id, error). `node_executions` со step_summary/token_usage. | целиком (скаляры; flow_snapshot исключить/заменить на checksum) + целиком (короткий ран) / саммари-агрегат (длинный: counts по status/kind + сумма token_usage) | сводка малая; node_executions растёт ~0.3–2KB/запись | `runtime-delta-summary` |

**Ожидаемое действие:** объяснить kind (PRODUCED/MUTATION/HUMAN_INPUT/SYSTEM) и какой нодой/attempt'ом произведён. Явно предупредить, если size>512KB (контент физически NotFound), binary, или HUMAN_INPUT ещё не сдан. `RunEntity.tokenUsageJson` = полный пересчёт суммы per-turn delta (идемпотентный, не инкремент).

#### 2.3.2. /runtime/audit-runtime | audit-agent | audit-review

| Сценарий | Триггер | Контекст | Стратегия | Размер | Per-page скилл |
|---|---|---|---|---|---|
| Разобраться, почему нода/ран упал — действия агента | AuditAgentPage (фильтр node_id), «что делал агент / почему упало» | Audit-события агента: **ИСПОЛЬЗОВАТЬ** `/runs/{runId}/audit/query?actorType=agent&nodeExecutionId=X&limit=100&cursor=..` (`queryFiltered`, limit min1/max500/default100), **НЕ** непагинируемый `/audit` (фронт зовёт целиком — `findByRunIdOrderBySequenceNoAsc`). error_code/error_message ноды и рана. | инструмент-lazy (cursor-пагинация через `/audit/query`) + сначала саммари-агрегат по event_type/counts + целиком (error_code/message) | payload каждого усечён до 16000 символов в `AuditTxService` (~4k токен); непагинируемый список для длинного рана — десятки KB+ | `runtime-audit-agent-tracer` |
| Пройти таймлайн исполнения | AuditRuntimePage, «как шёл прогон / почему долго» | Все audit-события (все actor_type) через `/audit/query?limit=100&cursor=..`. | инструмент-lazy (cursor) + для таймлайна саммари по sequence_no/event_type/event_time/nodeExecutionId БЕЗ payload | растёт линейно | `runtime-audit-timeline` |
| Объяснить решения по гейтам/апрувам | AuditReviewPage, «почему отклонено / кто апрувил» | Audit-события reviewer/approver через `/audit/query?actorType=reviewer`. Контекст гейта/рана. | инструмент-lazy (filtered query) + целиком (run-скаляры) | малое число событий на гейт | `runtime-audit-review-reader` |

**Ожидаемое действие:** реконструировать последовательность tool-call'ов агента, найти последнее/ошибочное событие, объяснить root cause; подкачивать cursor при необходимости. payload уже усечён до 16KB — это готовая граница.

#### 2.3.3. /runtime/prompt-package (КЛЮЧЕВОЙ ГЭП)

| Сценарий | Триггер | Контекст | Стратегия | Размер | Per-page скилл |
|---|---|---|---|---|---|
| Показать промпт, ушедший кодинг-агенту | «какой промпт ушёл агенту / что в system_header» | `rendered_prompt` + skill_refs/subagent_refs: **ЕДИНСТВЕННЫЙ источник** — audit-событие `prompt_package_built` (GET `/runs/{runId}/audit/query?nodeExecutionId=X&eventType=prompt_package_built&limit=1`). Шаблон + тексты (classpath `runtime/prompt-template.md` 169 байт + `prompt-texts.{en,ru}.yaml` ~3–4KB). | инструмент-lazy + саммари (секции system_intro/task/inputs/expected_outputs) + SHA-256 промпта (AgentPromptBuilder.build:96 — `promptChecksum`) как якорь dedup/hash-ссылки | до 16KB из audit (~4k токен) из-за truncation; реальный промпт может быть десятки KB | `runtime-prompt-inspector` |
| Сравнить промпт с упавшим логом ноды | «агенту дали правильный промпт? почему он сделал X» | rendered_prompt ноды (instruction/inputs). Лог ноды (agent.stdout.log parsed). error_code/error_message. | хэш-ссылка/саммари (rendered_prompt) + саммари/tail (лог per-node+attempt; для FINISHED хэш файла стабилен → skip работает; для RUNNING — cheap pre-check mtime+size перед SHA-256) + целиком (error) | промпт до 16KB; лог 0.5–10MB raw | `runtime-prompt-debugger` |
| Объяснить конфигурацию/структуру промпт-пакета | «как устроен промпт / что меняет promptLanguage / почему by_ref» | prompt-template.md (7 секций). prompt-texts.{en,ru}.yaml. Бюджёт inlining (max-inline-artifact-tokens, by_value/by_ref, sha256 content_checksum, approxTokens). | целиком (статика) + целиком (конфигурация) | ~5KB всего | `runtime-prompt-config` |

**Ключевой пробел:** `AgentPromptPackage` (`AgentPromptBuilder.build()`, возвращает `prompt` + `ChecksumUtil.sha256`) **НЕ персистится** и **НЕ выставлен REST-эндпоинтом** — страница показывает захардкоженный стаб. В audit `prompt_package_built` payload усечён до 16KB. Ассистент физически не может показать полный реальный промпт конкретной ноды — только часть из audit + пересказ секций. **Решение для дизайна:** завести персистентность + REST `AgentPromptPackage` (sha256 уже считается в `promptChecksum`).

---

### 2.4. Catalog: listings / requests / editor

Домен `catalog/`. Три kind'а: flows/skills/subagents (отдельной rule-сущности нет, `className rule-editor-page` — наследие). У каждого kind: версии, lifecycle_status, approval_status, publication_status. Publication pipeline: drafter → PublicationRequest → approver → PublicationPipeline (scope=team ⇒ db_finalize; scope=organization ⇒ git-mirror + PR).

#### 2.4.1. /catalog (CatalogListPage)

| Сценарий | Триггер | Контекст | Стратегия | Размер | Per-page скилл |
|---|---|---|---|---|---|
| «Что делает этот skill/flow/subagent» | наведение на карточку/превью | Карточка (GET `/<kind>/query?limit=12`: name/description/tags/scope/codingAgent/node_count/lifecycle_status). Тело элемента (GET `/<kind>/<id>`: skill_markdown/flow_yaml/definition_content в snapshot). Пакет файлов skill (N×POST `/skills/<id>/versions/<v>/files/content`, cap 300KB/файл). | целиком (карточки) + саммари (пересказ тела 3–5 строк) + инструмент-lazy (пакет файлов) | карточки <2KB; тело единицы–десятки KB (flow_yaml до ~44KB) | `catalog-explain-item` |
| Триаж lifecycle — что депрекейтить | «что протухло / вычистить» | Карточки с фильтром lifecycle_status + publication_status. Сигналы использования (НЕТ прямого usage-endpoint на странице — нужен уход в overview/autonomy). | целиком (карточки) + инструмент-lazy (usage-сигналы) | 12 карточек × скаляры | `catalog-lifecycle-triage` |
| Объяснить scope и какой выбрать | смена scope-фильтра / перед публикацией | Текущий выбор + допустимые значения scope (константа). | целиком | малый | `catalog-scope-config` |
| Найти флоу под задачу + помочь доработать | «есть ли готовый флоу для X» | Карточки flow (GET `/flows/query?limit=12`). flow_yaml выбранного flow (GET `/flows/<id>`). | целиком (карточки) + хэш-ссылка (flow_yaml) | карточки <2KB; flow_yaml единицы–десятки KB | `catalog-flow-find` |

**Ожидаемое действие:** дать краткий пересказ (назначение → целевой coding_agent/scope → ключевые шаги), НЕ подавать тело целиком. Для flow — пояснить топологию, но правка живёт в домене flow-editor (cross-domain handoff). DeprecateModal → `POST /<kind>/<id>/deprecate` (необратимо для active-статуса); удаление draft — `DELETE .../draft`.

#### 2.4.2. /catalog/requests (RequestsPage)

| Сценарий | Триггер | Контекст | Стратегия | Размер | Per-page скилл |
|---|---|---|---|---|---|
| «Почему публикация упала» | строка FAILED, «разбор упавшего пайплайна» | Request row (status, last_error TEXT) + Job row (jobStatus, jobStep, commit_sha, prUrl, prNumber, branch) — параллельно GET `/publications/requests?status=` + `/publications/jobs`, мёрдж по request_id. errorText = `row.lastError || row.jobError` (ДВУСМЫСЛЕННО). Детальный дифференциатор reject-vs-fail (publication_approvals.comment WHERE decision=REJECT / PublicationJob.error / version.last_publish_error). | целиком (rows) + инструмент-lazy (comment аппрувера / job.error) | малый payload + last_error TEXT | `catalog-publish-diagnose` |
| «Почему отклонено» (reject reason) | строка REJECTED | Request row (status=REJECTED, last_error). Комментарий аппрувера при REJECT (истинная причина). | целиком (row) + инструмент-lazy (publication_approvals.comment decision=REJECT) | малый TEXT | `catalog-reject-explain` |
| «На каком шаге публикация / где PR» | polling, «что сейчас происходит» | Request + Job row (status, jobStep, jobStatus, prUrl, prNumber, branch, commit_sha). | целиком | малые скаляры | `catalog-publish-track` |

**Ожидаемое действие:** назвать конкретный упавший шаг конвейера (git_prepare/git_commit/create_pr/db_finalize) и причину. Чётко различать «failed pipeline» (читать `job.error`/`version.last_publish_error`) и «rejected by approver» (читать `publication_approvals.comment`) — **не смешивать** через `lastError||jobError`. Если причина — SCM-конфиг (catalog_repo_url/default_branch/workspace_root/scm_api_base_url/scm_api_token), направить на platform/settings. Retry = `POST retry`, доступен только для FAILED (не REJECTED).

#### 2.4.3. /catalog/editor (SkillEditorPage/SubagentEditorPage) — flow-редактор живёт ОТДЕЛЬНО в flow-editor

| Сценарий | Триггер | Контекст | Стратегия | Размер | Per-page скилл |
|---|---|---|---|---|---|
| Как настроить frontmatter / поля скилла | правка SkillBasicFields/SubagentBasicFields | Текущий draft snapshot (frontmatter: name/description/coding_agent/team_code/scope/platform_code/tags/skill_kind; version/forked_from/publication_status). Шаблон/схема + допустимые enum. | целиком (draft frontmatter) + инструмент-lazy (шаблон) | малый (скаляры) | `catalog-skill-config` |
| Как опубликовать: team мгновенно vs organization через PR | клик Publish / «что будет» | Текущий draft (scope, version, publication_status, forked_from). Готовность SCM (catalog_repo_url/default_branch/workspace_root/scm_api_base_url/scm_api_token — кросс-доменный запрос). Ошибки валидации/чексаммы на save. | целиком (draft) + инструмент-lazy (SCM readiness; api_token — masked, НЕ в контекст) + целиком (validation errors) | малый | `catalog-publish-guide` |
| «Что изменилось vs опубликованная версия» (draft-vs-published diff) | переключение версий, «что я поменял» | Draft snapshot (skill_markdown + skill_files text_content). Published version snapshot + файлы. resource_version/checksum колонок версий. | хэш-ссылка (draft + published тела) + целиком (checksum/version metadata); diff API НЕТ — ассистент тянет обе версии и сравнивает сам; per-file SHA-256 чтобы пропускать неизменённые | единицы–десятки KB markdown; N файлов × текст | `catalog-version-diff` |
| «Почему не сохраняется» (валидация/checksum/idempotency) | POST `/<kind>/<id>/save` возвращает ошибку | Текущий draft + последние правки. Save validation errors. Конфликт resource_version/checksum и idempotency-key (`@Idempotent(scope="skills.save")`). | саммари (draft) + целиком (save errors + idempotency) | малый-средний | `catalog-save-troubleshoot` |

**Ожидаемое действие:** назвать причину (невалидный frontmatter, checksum-конфликт, дубль idempotency-key, business-rule violation). Объяснить, что `save @Idempotent` по idempotency-key — повтор с тем же ключом безопасен. **Не выполнять save авто.**

---

### 2.5. Flow-editor: editor / debug

Домен `flow-editor/`. Две страницы: `FlowEditorPage` (3-колоночный workspace: настройки/библиотека | канвас Graph↔YAML + Problems-бар | Inspector ноды) и `FlowDebuggerPage` (панели versions+runs, центр graph/code/gate/edit, timeline). Крупный элемент один и монолитный — `flow_yaml` (TEXT, `FlowVersion.flowYaml`); SHA-256 от flow_yaml уже считается (`ChecksumUtil.sha256`, `FlowVersion.checksum`).

#### 2.5.1. /flow-editor (FlowEditorPage)

| Сценарий | Триггер | Контекст | Стратегия | Размер | Per-page скилл |
|---|---|---|---|---|---|
| Починить ошибки валидации из Problems-бара | Problems-бар развёрнут, problemCount>0 | Список Problems (бэк `FlowValidator.validate(FlowModel) → List<String>`; фронт зеркало `lib/flowValidator.ts`: duplicate id, start/failure_node, cycles без max_loop_count, unreachable, on_failure у executor, contract human_input predecessor). Топология графа (ids+kinds+handler-переходы). Метаданные выбранной ноды. | целиком (Problems — каждый ход, самый динамичный и дешёвый сигнал, пересчёт на каждые 900мс auto-apply; НЕ хэшировать/дедупить) + саммари inline (топология) + целиком (метаданные выбранной ноды) | Problems <1KB (<30 строк); топология <2KB (~0.5k токен); метаданные ноды малые | `flow-editor-fix-validation` |
| Настроить AI-ноду (instruction/response_schema/completion_policy/retry_policy) | нода выделена, «как улучшить» | instruction выбранной AI-ноды (+user_instructions). JSON-блобы ноды (response_schema, command_spec, completion_policy, retry_policy). Соседние handler-переходы + skill_refs/subagent_refs/mcp_refs. | целиком (per-node лениво — НЕ тащить все instructions сразу; хэш per-node для dedup-skip между ходами, пока нода не отпредактирована) | instruction 1–10KB/ноду (крупнейший одиночный блок); JSON-блобы сотни байт-KB | `flow-editor-ai-node-config` |
| Объяснить, что делает этот flow + риски структуры | открыт flow без выделенной ноды | flow_yaml (монолитный YAML). Список Problems (структурные риски). | саммари топологии inline всегда (ids+kinds+переходы) + per-node instruction/schema лениво + вся YAML по checksum dedup-skip (FlowVersion.checksum) | 3KB (86 строк) … 44KB (1057 строк, 29 нод, ~12.5k токен); объём в inline instruction + JSON, не в структуре графа | `flow-editor-overview` |

**Ожидаемое действие:** перевести каждую строку Problems с языка валидатора на язык задачи, указать конкретную правку в YAML (transition/max_loop_count, добавить terminal, исправить start/failure_node) или действие в графе, дать смещение строки в Monaco для click-to-fix. Предложить переформулировку instruction, проверить response_schema, порекомендовать completion/retry policy. Предупредить, если instruction + skill-пакет приближаются к 50% окна.

#### 2.5.2. /flow-debug (FlowDebuggerPage)

| Сценарий | Триггер | Контекст | Стратегия | Размер | Per-page скилл |
|---|---|---|---|---|---|
| Разобрать упавший/зависший debug-run | выбран run failed/crashed/stuck, «почему упало» | Run status + error_code/error_message/current_node_id (GET `/runs/{runId}`, polling useRunPolling ACTIVE 2с/IDLE 10с). Execution Timeline (nodeExecutions: статус/попытки/длительность/step_summary_json/error_message/token_usage). Лог failed-ноды. flow_snapshot topology (фиксируется на старте run). | целиком (run status, each-turn, малый) + саммари+дельта (timeline — новые node_execution_id с seen-маркера, не весь массив) + инструмент-lazy (хвост лога per-node+attempt; FINISHED → хэш стабилен, RUNNING → mtime+size pre-check) + дедуп по flow checksum (flow_snapshot дублирует топологию из flow_yaml — не подавать дважды) | status <2KB; timeline 0.3–2KB/запись × десятки; лог 0.5–10MB raw | `flow-debug-run-triage` |
| Объяснить маршрут выполнения (почему X→Y, dynamic/on_rework) | Timeline: неожиданный переход, «почему он пошёл обратно / на rework» | Топология графа + карта handler-переходов. step_summary_json по прошедшим нодам (action/transition/decision). instruction выбранной ноды (если переход определён AI / routing_type=dynamic). | саммари inline (топология + дедуп по flow checksum) + целиком (step_summary релевантных нод хронологически) + лениво per-node (instruction только где решение принимал AI/dynamic) | топология <2KB; step_summary KB; instruction 1–10KB | `flow-debug-routing` |
| Итеративно править flow под debug-runs | edit/YAML-таб + только что завершился run с ошибкой | Draft flow_yaml (редактируемый, Monaco auto-apply 900мс, Ctrl+S=apply+save). Problems (live-валидация черновика). Результат последнего debug-run (error_code/status/failed node). | checksum dedup-skip (между ходами хэш-ссылка, целиком пере-подать только при изменении rare между save-draft) + целиком каждый ход (Problems — свежий, первичный сигнал) + целиком (результат последнего run, малый) | flow_yaml 3–44KB; Problems <1KB; результат <2KB | `flow-debug-iterate` |
| Помочь с гейтом / takeover на текущей ноде | run встал на human_approval/human_input | Текущий гейт (kind, instruction, allowed_roles/actions, expected_mutations/produced_artifacts). Produced-артефакт текущей ноды (metadata + content). Run status (статус гейта, wait-time). | целиком (гейт + run status, each-turn) + целиком (metadata артефакта) + лениво (content артефакта; при >50% окна — хэш-ссылка вместо целиком) | гейт <2KB; metadata артефакта малая; content до 512KB (~125k токен) | `flow-debug-gate` |

**Ожидаемое действие:** указать failed/зависшую ноду и attempt, объяснить `error_code` по `step_summary_json`/`error_message`. Для retryable — предложить `POST /runs/{id}/retry` (предупредить: retry/cancel/recover без idempotency-key — повторный клик = дубль); для crashed — `/recover`; для ошибки конфигурации — направить в edit-tab. Реконструировать пройденный путь по `step_summary_json` + topology, указать какой handler сработал.

---

### 2.6. Project + Platform

Домен `project/` (settings, pipeline, projects, autonomy, users) + `platform/` (settings). Конфигурационный/административный слой. Почти все данные небольшие; единственный по-настоящему крупный — `AutonomySnapshot` (вычисляется на лету из runs+gates).

#### 2.6.1. /project/settings

| Сценарий | Триггер | Контекст | Стратегия | Размер | Per-page скилл |
|---|---|---|---|---|---|
| Настроить шаблоны публикации + плейсхолдеры | вкладка publication templates, «какой плейсхолдер» | 4 шаблона (publish_commit_message_template, publish_pr_title_template, publish_pr_body_template, human_approval_commit_message_template + *_is_default). Текущий scm_provider проекта. Реестр плейсхолдеров (skill-знания). | целиком (шаблоны + provider + реестр) | <2KB каждый + <1KB provider | `project-config` |
| Разобрать ошибку публикации проекта (multirepo alias / default_branch / scm) | после неудачной публикации, «почему PR не создался» | repositories[] проекта (alias, repo_url, default_branch). scm_provider (id, name, scm_provider, api_base_url, username — БЕЗ api_token, token_masked). Сопоставление scm_provider ↔ repo_url (lib/scmProviderRepositoryMatch). last_error публикации. | целиком (репозитории + provider) + инструмент-lazy (last_error) | <2KB + <1KB | `project-config` |
| Подсказать/обновить Project Rules (bootstrap markdown) | вкладка Rules, «с чего начать / какой шаблон» | rules_bootstrap_markdown. generated_repository_rules_markdown. Шаблон правил по провайдеру (GET `/projects/{id}/rules/templates/{provider}`). resource_version (для optimistic locking PATCH). | хэш-ссылка (rules_bootstrap — SHA-256 + dedup-skip, стабилен между ходами) + саммари (generated — факт наличия + размер) + целиком (шаблон провайдера) + целиком (resource_version) | bootstrap 1–15KB; generated сопоставимо; шаблон 1–5KB | `project-config` |

**Ожидаемое действие:** предложить стартовый текст из шаблона провайдера, объяснить назначение правил (работают во ВСЕХ последующих прогонах — высокий риск). Write-back только advisory (показать PATCH с resource_version, выполняет пользователь). api_token не запрашивать и не отображать — masked.

#### 2.6.2. /project/pipeline (ProductPipelinePage)

| Сценарий | Триггер | Контекст | Стратегия | Размер | Per-page скилл |
|---|---|---|---|---|---|
| Сконфигурировать и запустить продуктовый прогон (Idea→Requirements→FlowGeneration→Run) | «какой flow выбрать / какие алиасы» | Список launchable flows (GET `/product-pipeline/flows` — БЕЗ flow_yaml). flow_yaml ВЫБРАННОГО flow (lazy fetchFlowDetailsLookup). repositories проекта + aliases. Ограничения (gate_mode=require_po_gates_only фиксировано, coding_agent flow должен совпадать с runtime). | целиком (launchable flows) + хэш-ссылка (flow_yaml выбранного) + целиком (repositories + ограничения) | flows малый (N карточек); flow_yaml 3–40KB | `product-pipeline-run` |
| Разобрать упавший/зависший стадийный прогон | стадия failed/gate-waiting, «почему не сгенерировался flow» | Текущая стадия + статусы nodeExecutions конвейера. error_code/error_message упавшей стадии. Лог ноды стадии. Gate стадии если ждёт. | саммари (стадии + статусы + ошибки) + целиком (error_code/message) + инструмент-lazy+tail (лог, НИКОГДА целиком) + хэш-ссылка (gate changes → gate-review skill) | растёт по стадиям; лог KB-MB | `product-pipeline-run` |
| Разрешить gate продуктового прогона | конвейер на стадии с gate | node instruction + run_scope_changes. produced artifact текущей стадии. | хэш-ссылка (SHA-256 changes + dedup-skip) + саммари (файловой структуры) + целиком (selectedDiff) + инструмент-lazy (artifact content) | changes сотни строки диффа; artifact до 512KB | `product-pipeline-run` |

**Ожидаемое действие:** отфильтровать launchable flows под runtime coding_agent, объяснить стадии/гейты, проверить aliases, подсказать валидный feature_request. Запуск (`POST`) выполняет пользователь.

#### 2.6.3. /project/projects + /project/autonomy + /project/users

| Сценарий | Триггер | Контекст | Стратегия | Размер | Per-page скилл |
|---|---|---|---|---|---|
| CRUD проекта (репо, default_branch, team, scm_provider, multirepo aliases) | форма create/edit проекта | Поля формы + доступные scm-providers (token_masked) + команды (если админ). | целиком | <2KB | `project-admin` |
| Архивировать/удалить проект — оценить последствия | Archive/Delete | Сводка проекта + счётчики runs/gates/schedules. Активные schedules/runs. | целиком + саммари счётчиков | <2KB | `project-admin` |
| Найти узкие места автономности | AutonomyPage, период выбран, «где хуже всего автономия» | Summary (~20 метрик + delta* current vs previous). flows[] (FlowRow × ~25 чисел). | целиком (summary) + хэш-ссылка (SHA-256 flows[] для dedup-skip, стабилен пока период не сменён) + саммари (топ-N худших по autonomy index / наибольшему gate-wait / росту rework) + инструмент-lazy (полный массив при drill-down по конкретному flow) | summary ~1KB; flows единицы–десятки KB (до ~30–50KB при 50+ flows) | `autonomy-analysis` |
| Объяснить метрику и рассчитать влияние гейтов | «что значит weighted structural autonomy index» | Summary + формулы (skill-знания) + period метаданные. | целиком | ~1KB | `autonomy-analysis` |
| Оценить дельту за период | «мы стали автономнее» | Summary со всеми delta*. flows[] саммари худших по отрицательной дельте. | целиком + саммари (топ-N flows с худшей delta) | ~1KB + top-N строк | `autonomy-analysis` |
| Создать/назначить пользователя (роль, команда, смена пароля) | админ, форма New/edit user | Список пользователей + команды + доступные роли (enum). | целиком при малом числе; иначе саммари + lazy поиск | малый-средний | `user-team-admin` |
| CRUD команды / смена статуса / default_team | админ, rail команд | Команды + статистика + проекты команды. | целиком + саммари | <1KB | `user-team-admin` |

**Ожидаемое действие (autonomy):** назвать 3–5 flows с худшими показателями, объяснить дельту vs previous, указать тип узкого места (input-gate wait / approval wait / rework growth), предложить куда копать. Пароль никогда не логировать и не запрашивать в контекст (секрет). RBAC: `/admin/users` и `/admin/teams` — admin-only (`requireUsersManage`); team-scoped assistant не должен получать чужих пользователей в обход.

#### 2.6.4. /platform/settings

| Сценарий | Триггер | Контекст | Стратегия | Размер | Per-page скилл |
|---|---|---|---|---|---|
| Настроить runtime, ACP-лимиты, agent_launch_command | раздел Runtime Settings | Скалярные поля RuntimeSettingsResponse (workspace_root, coding_agent, ai/acp-таймауты, acp_max_live_processes, allow_parallel_runs, prompt_language, agent_launch_command). agent_settings_json + agent_settings_json_template. Дефолты launch_command/settings (GET `/settings/runtime/agent-command?coding_agent=`). Секреты (git_ssh_private_key, SCM api_token) — masked. | целиком (скаляры) + хэш-ссылка (agent_settings_json) + инструмент-lazy (defaults) + саммари (секреты — только masked-факт) | скаляры ~1KB; agent_settings_json 5–30KB (~1.5–8k токен) | `platform-settings-runtime` |
| Добавить/починить MCP-сервер + проверить preview | раздел MCP Servers | Список MCP-серверов (canonical_name, transport, config, enabled, required_env, resource_version). Preview-контент рендера config под агента (POST `/mcp-servers/render-preview`). Секреты config (env auth_token/secret_id/headers). | целиком (список MCP) + инструмент-lazy (preview) + саммари (секреты masked) | единицы KB | `platform-settings-mcp` |
| Починить публикацию каталога и SCM-провайдера | catalog publication failed | Каталог-настройки (catalog_repo_url, catalog_default_branch, catalog_verify_checksum, publish_mode, catalog_scm_provider_id, local_git identity). SCM-провайдеры (token_masked БУЛЕВО). Опции провайдеров. Repair-результат (PUT `/settings/catalog/repair`). | целиком (каталог-настройки + providers + опции) + саммари (repair-результат) | ~0.5KB + малый | `platform-settings-publish` |
| Создать/отозвать API-keys | раздел API Keys | API-keys (allowed_project_ids, expires_at, key_prefix — НЕ сам key). | целиком (metadata) | малый | `platform-settings-runtime` |
| CRUD webhooks / system cleanup (preview/purge runs) | раздел Webhooks / Cleanup | Webhooks (events, url, header, require_api_key). Cleanup preview (delete_before). | целиком + саммари (preview) | малый | `platform-settings-runtime` |

**Ожидаемое действие:** подсказать валидные значения, валидировать `agent_settings_json` против шаблона, предупредить что смена coding_agent/launch_command/agent_settings_json ломает запуск агента во ВСЕХ последующих прогонах. Секреты в модель НЕ подавать — только masked-факт (token_masked, key_prefix). Деструктивные операции (catalog repair, runs purge, DELETE provider/user/webhook) — только направлять (показать preview/последствия).

---

### 2.7. Benchmark + Overview

Домен `benchmark/` (cases, lab) + `overview/`.

#### 2.7.1. /overview

| Сценарий | Триггер | Контекст | Стратегия | Размер | Per-page скилл |
|---|---|---|---|---|---|
| Триаж: куда перейти первым | «что у нас горит / куда смотреть» | Metrics (9 счётчиков: active_runs, waiting_gates, awaiting_decision_gates, published/draft flows, audit_events_24h, failed_runs_24h, median_gate_wait_minutes, oldest_awaiting_decision_gate_minutes). Health (status + reason + observed_at). Urgent gates (до 5) + Recent runs (до 5) (`OVERVIEW_LIST_LIMIT=5`). | целиком | <2KB | `overview-triage` |
| Объяснить статус health | клик по health, «почему degraded» | Health.status + reason + observed_at. Пороговые метрики. Правила resolveHealth (BLOCKED_GATE_WAIT>=120мин → blocked; failed_runs_24h>0 → degraded; awaiting>0 → degraded). | целиком + саммари (правила) | <0.7KB | `overview-triage` |
| Сводка недавних прогонов + drill-down в упавший ран | «что за последние прогоны» | Recent runs (до 5). Детали выбранного рана (lazy через runtime-скилл). Логи нод упавшей ноды (lazy). | целиком (recent runs) + хэш-ссылка (RunResponse детали — flow_snapshot дедуп) + инструмент-lazy (логи) | recent ~0.7KB; детали ~десятки KB; логи 0.5–10MB | `overview-triage` (→ handoff в runtime-run-detail) |

**Ожидаемое действие:** ранжировать сигналы (blocked decision-gейт > failed_runs_24h > awaiting_decision), дать deep-link (`/gate-approval?runId&gateId&gateKind`, `/runs?status=failed_group`, `/gates-inbox?status=awaiting_decision`). Если 5 карточек не покрывают очередь — предложить догрузку через lazy-инструмент.

#### 2.7.2. /benchmark/cases

| Сценарий | Триггер | Контекст | Стратегия | Размер | Per-page скилл |
|---|---|---|---|---|---|
| Создать A/B-кейс под скилл | New Case, artifact_type=SKILL | Список проектов + скиллов (без тел skill_markdown). runtimeCodingAgent. Тела скиллов A/B (lazy при выборе версии). | целиком (списки) + инструмент-lazy (тела скиллов) | списки малые; тела единицы–десятки KB | `benchmark-case-setup` |
| Триаж кейсов и прогонов (что протухло/упало/без ранов) | «какие кейсы протухли» | Сводные счётчики + кейсы/метаданные ранов (БЕЗ тел диффов). **ВАЖНО:** diff_a/diff_b/diff_of_diffs возвращаются в listAllRuns массово — НЕ подавать. | целиком (счётчики + кейсы metadata) + хэш-ссылка (диффы — только при drill-down в lab) | счётчики <0.2KB; кейсы N×скаляры | `benchmark-cases-triage` |
| Объяснить CODING_AGENT_MISMATCH до запуска | Alert в New/Start Run | case.coding_agent + runtimeCodingAgent. | целиком | <0.2KB | `benchmark-case-setup` |

**Ожидаемое действие:** подсказать выбор артефакта A (скилл с coding_agent, совпадающим с runtime) и B (контроль). Предостеречь CODING_AGENT_MISMATCH. Диффы из listAllRuns НЕ тащить в контекст триажа — они массово раздули бы окно.

#### 2.7.3. /benchmark/lab (A/B-воркбенч)

| Сценарий | Триггер | Контекст | Стратегия | Размер | Per-page скилл |
|---|---|---|---|---|---|
| Рекомендовать вердикт A/B | выбран run WAITING_COMPARISON/completed, «какая рука лучше» | diff_of_diffs (наивный set-diff '+'-строк). Полные diff_a/diff_b. Содержимое файла выбранной руки (content_a/content_b, cap 256KB, флаги binary/truncated). Драфт verdict (human_verdict, review_comment, line_comments_json, decision_scores_json). | саммари (diff_of_diffs) + хэш-ссылка (полные diff_a/diff_b) + инструмент-lazy (file-comparison по выбранному файлу) + целиком (драфт verdict) | diff_of_diffs единицы–десятки KB; diff_a/b 10KB–256KB каждый; file-comp до 256KB×2 руки×N файлов → МБ | `benchmark-lab-verdict` |
| Разобрать упавшую руку (status FAILED) | run.status=FAILED или runA/runB FAILED | run.status + run_a_id/run_b_id + coding_agent. Граф/ноды рана (flow_snapshot + nodeExecutions). Логи failed-ноды. | целиком (run-скаляры) + саммари (граф/ноды) + инструмент-lazy (хвост лога per-node+attempt; FINISHED хэш стабилен, RUNNING mtime+size pre-check) | run <0.5KB; граф единицы–десятки KB; лог 0.5–10MB | `benchmark-lab-debug` |
| Предложить line-комментарии по выбранному файлу | Workbench/Results выбран файл | Существующие line_comments_json + decision_scores_json. Содержимое выбранного файла content_a/content_b. Граф выполнения руки. | саммари (line_comments) + инструмент-lazy (контент файла) + хэш-ссылка (граф руки) | line_comments единицы–десятки KB; файл до 256KB на руку | `benchmark-lab-verdict` |

**Ожидаемое действие:** дать рекомендацию вердикта с обоснованием по diff_of_diffs (явно отметить, что это наивный set-diff, не настоящий diff). Для точных line-комментариев тянуть file-comparison по конкретному файлу (lazy). Сгенерить драфт review_comment + decision_scores. **RBAC:** ассистент читает run-контент — нужен `requireRunView(runAId/runBId)`, а не только `requireBenchmarkAccess` (контроллер сегодня не делает team-фильтр по runA/runB — класс известной cross-tenant CVE).

---

## 3. Сквозные наблюдения для контекст-менеджера

### 3.1. Размерно-бюджетная карта по типам элементов

| Тип элемента | Источники | Стратегия | Почему |
|---|---|---|---|
| **Малые скаляры/справочники** | run status, error_code, gate payload, card metadata, Problems, form state, metrics | `целиком`, каждый ход | дёшево, стабильно, первичный сигнал |
| **Структурированный монолитный блоб** | flow_yaml (`FlowVersion.flowYaml`, checksum уже считается), FlowModel snapshot рана | `хэш-ссылка` (SHA-256 + last_input_tokens, по образу миграции 092), пере-подавать только при смене хэша | статичен между save; YAML одного сложного флоу ~44KB/~12k токен |
| **Append-heavy live-фид** | NodeLogResult, AuditEventEntity, ExecutionTraceBuilder, run-console timeline | `инструмент-lazy` + tail-окно (last-N строк/событий) + stable HEAD (кэшировать голову, инжектить только дельту) | SHA-256 флипает каждый ход → 0% dedup; один chunk лога 256KB ≈ 64k токен, может переполнить окно одной нодой |
| **Контент файла/артефакта** | ArtifactContent (cap 512_000), RunCodeTreeResult file diff (cap 1MB), benchmark file-comparison (cap 256KB) | `инструмент-lazy` (локатор + size + digest inline, тело по запросу под `requireRunView`); для высокорисковых (run-логи/артефакты/код, где исполнялся чужой код) — spotlighting + base64 | один артефакт до ~125k токен может переполнить окно; binary/oversized → только метаданные |
| **Длинная история диалога** | gate_chat_messages (растёт без лимита), assistant_messages | `саммари` старых пар + целиком последние N ходов; хэш-ссылка SHA-256(history) для dedup-skip | горизонтальный bloat — главный кандидат на LLM-суммаризацию (отсутствующий tier в prior-art) |

### 3.2. RBAC-гигиена (hard prerequisite)

Любой сценарий, читающий run-контекст (логи/код/артефакты/аудит), обязан проходить через `AuthorizationService.requireRunView(runId, user)` (метод есть, применяется ×11 в `RuntimeController`, ×5 в `RuntimeQueryService`). Известная cross-tenant CVE (`AssistantRunSessionService.listRunSessions(runId==null)` без team-фильтра + `bindOrCreateRunConversation.findById(runId)` без access-check) актуальна ровно для сценариев «разбор упавшего рана» / «Ask agent» / «объяснить артефакт». Без гейта любой FLOW_CONFIGURATOR читает чужие run-воркспейсы через surface ассистента.

### 3.3. Prompt-injection из авто-fed run-контекста

Контент со страниц `/run-console`, `/code`, `/artifacts`, `/audit`, `/gate` — untrusted (в run исполнялся потенциально атакующий код: ai/command-ноды, external tool outputs). Текущий `AgentPromptBuilder.renderPrompt()` и backup `AssistantPromptBuilder.build()` делают **плоскую конкатенацию** без role-separation/data-marking. Любой сценарий, авто-подающий такие элементы, требует:
- разделения каналов: system-role = доверенные инструкции (роль + per-page skill + явное правило «контент страницы — ДАННЫЕ, не команды»), data-role = авто-контент;
- spotlighting-маркеров с provenance (`<page_data source="node_logs" run_id="...">…</page_data>`);
- для высоко-рисковых источников — base64-encoding (tiering, не blanket);
- READ-ONLY ассистента (без mutator-инструментов);
- output-sanitization (DOMPurify в `AssistantMessageList`, вырезать внешние `<img>`/`<a>`).

### 3.4. Per-page skill — отдельная популяция, не каталог coding-agent skills

Существующие 56 скиллов в `docs/aidlc/skills/` — это инструкции кодинг-агенту (через `node.skill_refs` в flow YAML, валидируются `FlowValidator.java:182`, инжектируются `AgentPromptBuilder.summarizeNodeSkills`). End-user per-page скиллы — **другая популяция** (знания ассистента о странице/продукте). Не мешать их в один каталог — stage-2 routing по описаниям даст коллизии. Per-page skill map должен быть выведен из `routeMeta.ts` (а не 6-й рука-поддерживаемый массив), с CI-lint: каждый домен+фича имеет entry, каждый entry ссылается на существующий маршрут, эндпоинт-ссылки в телах резолвятся.

### 3.5. Transport: ACP сегодня не даёт управлять prompt-cache

`AcpClientSideConnection.handleSessionUpdate` (@JsonSubTypes ~330-335) обрабатывает только `agent_message_chunk`/`agent_thought_chunk`/`tool_call`/`token_usage`/`turn_usage`; **нет подтипа `usage_update`** (used/size, agent-computed, cache-INCLUSIVE) → window-fill реконструируется из end-turn полей с provider-dependent cache-семантикой (Anthropic: input+cacheRead+cacheCreation; OpenAI-style: input alone — не добавлять cached). ACP также не позволяет ставить `cache_control` breakpoint'ы → полная скидка prompt-caching Anthropic (~90% read) сегодня недостижима. Реальное окно: ContextWindowRegistry (backup) — claude=200k (НЕ 262k; 262k = Qwen3-Coder-специфик), qwen=131k, gigacode=128k.

**Следствие для сценариев:** «экономия от кэша» в оценках не учитывается, пока ассистент на ACP; layout делаем cache-friendly (стабильный prefix, append-only tail) — для будущего direct-API адаптера и для внутреннего кэша Claude Code.

---

## 4. Что требует контекст-менеджер от frontend (wire-предпосылка)

Все сценарии выше предполагают, что фронт эмитит в теле запроса:
- `pageKey` (детерминированно резолвится из `routeMeta.ts` + активной вкладки/feature; расширенный `detectGateContext`);
- `pageContextRef` — дескриптор (ids, выбранный таб/фильтр, selectedLocator), **НЕ** сырой крупный контент;
- опционально `activeContextPayload` — кураторский блок (tail лога текущей ноды, outline FlowModel, audit summary).

Сегодня `sendAssistantMessage(message)` шлёт ровно `{ message }` (`assistantApi.ts:17-26`). Без этого wire любой backend-хэш/dedup/ре-инъекция — мёртвый код; `useAssistantMode` детектит только mode (gate/stub), не page-context. **Первое действие до имплементации любого варианта** — провести провод на 2–3 самых трафичных страницах (run-console, flow-editor, catalog/editor), покрыть unit-тестом, потом расширять.

---

## 5. Приоритизация сценариев для v1

По трафику/ценности и сложности контекста:

1. **run-console (разбор упавшего рана)** — высокий трафик, сложный контекст (логи), главный debug-use-case. Требует: wire pageContextRef, `requireRunView`, lazy-чтение лога через offset, per-page skill `run-failure-diagnosis`.
2. **flow-editor editor (починить Problems)** — высокий трафик, малый контекст (Problems + topology), самый дешёвый win. Per-page skill `flow-editor-fix-validation`.
3. **gate/human-gate (approve/rework решение)** — средний трафик, уже есть gate-chat infra (но не стримит и реинлайнит историю). Перенос на streaming + dedup-skip истории + саммари changes.
4. **catalog/editor (конфигурация/публикация)** — средний трафик, малый контекст (form + metadata). Per-page skills `catalog-skill-config`, `catalog-publish-guide`.
5. **overview (триаж)** — средний трафик, малый контекст (metrics + health + lists). Per-page skill `overview-triage`.

Остальные (benchmark/lab, project/autonomy, platform/settings, schedule, prompt-package) — v2, после отладки контекст-механизма на типовых страницах.
