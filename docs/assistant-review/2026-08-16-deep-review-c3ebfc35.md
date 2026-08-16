# Deep review коммита c3ebfc35 (2026-08-16)

Воркфлоу `deep-review-c3ebfc35`: 10 измерений × review → 3-линзовое adversarial-голосование (correctness/reproduction/impact) на каждую находку.
Метрики: 97 агентов, 4,855,982 токенов, 2,536 tool-вызовов, 7.5 ч. Результат восстановлен из run-файла (сессия упала на 32MB-лимите уже после завершения воркфлоу).

**Итог: 26 подтверждено (5×P1, 21×P2), 3 отклонено. P0 нет.**

| # | Sev | Измерение | Файл | Находка | Голоса |
|---|-----|-----------|------|---------|--------|
| 1 | P1 | delta-apply | `frontend/src/domains/flow-editor/editor/hooks/useFlowEditProposal.ts:90` | Откат при отклонении (Decline) в режиме создания (flowId "new") — молчаливый no-op: baseline без нод невозможно импортировать, отклонённое предложение остаётся черновиком пользователя | 3/0 |
| 2 | P1 | delta-apply | `frontend/src/domains/flow-editor/editor/hooks/useFlowEditProposal.ts:141` | Вход в режиме просмотра через startDraftFromPublished запускает неждавшуюся перезагрузку черновика, которая затирает только что импортированное превью; ожидаемый refresh в beginEditDraft инвалидирует проверку базы delta | 3/0 |
| 3 | P1 | page-context | `backend/src/main/java/ru/hgd/sdlc/application/assistant/service/RunContextFetcher.java:151` | Новый гейт свежести для всего запуска не учитывает экран: при неизменной строке run он пропускает повторную загрузку AUDIT формы экрана | 3/0 |
| 4 | P1 | proposals-pipeline | `frontend/src/domains/flow-editor/editor/hooks/useFlowEditProposal.ts:106` | Принятие (Accept) предложения из карточки чата никогда не завершает цепочку превью в редакторе: повторное применение устаревшего состояния перезаписывает черновик при повторном монтировании, а последующее отклонение (Decline) отменяет принятые изменения | 3/0 |
| 5 | P1 | security | `backend/src/main/java/ru/hgd/sdlc/adapters/rest/assistant/AssistantProposalController.java:59` | Пользовательский SSE-эндпоинт навсегда занимает воркер-поток Spring MVC async, истощая все StreamingResponseBody-эндпоинты (стримы чата) уже при ~8 открытых вкладках | 3/0 |
| 6 | P2 | acp-store | `backend/src/main/java/ru/hgd/sdlc/adapters/plugin/assistant/AssistantAcpSessionStore.java:273` | Хендшейк переиспользует 600s-таймаут хода внутри async body, поэтому легальный холодный ход превышает 660s-бюджет async-запроса и убивается посреди стрима без терминального события | 3/0 |
| 7 | P2 | acp-store | `backend/src/main/java/ru/hgd/sdlc/adapters/plugin/assistant/AssistantAcpSessionStore.java:126` | Вызов set_model в applyModel — небезграничный join на новом пути перед промптом; мост прерывания при дисконнекте клиента — no-op, потому что activeTurn ещё не установлен | 3/0 |
| 8 | P2 | acp-store | `backend/src/main/java/ru/hgd/sdlc/adapters/plugin/agent/acp/AcpJsonRpcClient.java:161` | stderr агента повышен с DEBUG до INFO построчно для каждого ACP-процесса, затапливая logs/app.log на обоих путях — и ассистента, и запуска | 3/0 |
| 9 | P2 | delta-apply | `frontend/src/domains/flow-editor/editor/hooks/useFlowEditProposal.ts:148` | На пути ошибки импорта нет гейта «предупреждение один раз (warn-once)»: тост ошибки assistantProposalApplyFailed срабатывает заново на каждой эмиссии proposals-store | 3/0 |
| 10 | P2 | delta-apply | `frontend/src/domains/assistant/model/proposalStore.ts:96` | Расхождение по endLine:0: бэкендный isValidDelta принимает его (это его собственное кодирование вставки), а фронтендный parseFlowEditDelta отклоняет — сохранённая карточка PENDING невидима для Flow Editor | 3/0 |
| 11 | P2 | i18n-ux | `frontend/src/domains/flow-editor/editor/hooks/useFlowEditProposal.ts:127` | Баннер предложения с отказанной delta остаётся открытым, утверждая, что YAML применён, а Accept навсегда недоступен | 3/0 |
| 12 | P2 | i18n-ux | `frontend/src/shared/ui/notifications.ts:91` | Новый тост со всеми ошибками валидации рендерит смешанный RU/EN список — у 51 из 92 сообщений FlowValidator нет правила toRussianError | 3/0 |
| 13 | P2 | i18n-ux | `frontend/src/shared/i18n/locales/ru.json:977` | Только два ключа во всей RU-локали используют транслит 'флоу', нарушая устоявшееся соглашение держать 'Flow' по-английски в рамках одной фичи | 3/0 |
| 14 | P2 | i18n-ux | `frontend/src/domains/flow-editor/editor/ui/NodeExecutionContext.tsx:133` | Строки directory_ref/file_ref (типы, впервые предложенные этим коммитом) переиспользуют артефакт-центричные тексты: тултип 'Artifact lookup scope' и плейсхолдер 'file name' | 3/0 |
| 15 | P2 | model-selector | `frontend/src/domains/assistant/hooks/useAssistantThreads.ts:356` | Выбор из modelPickRef потребляется, даже если ход не дошёл до агента, — молча откатывает выбор модели пользователя при повторе | 3/0 |
| 16 | P2 | model-selector | `frontend/src/domains/assistant/hooks/useAssistantThreads.ts:138` | Неудавшаяся повторная загрузка /chat/models оставляет список моделей ПРЕДЫДУЩЕГО разговора отрисованным для только что выбранного разговора | 3/0 |
| 17 | P2 | model-selector | `frontend/src/domains/assistant/ui/AssistantToolbar.tsx:58` | allowClear в режиме чата показывает 'Default model', тогда как закреплённая на разговор сессия продолжает работать на ранее выбранной модели | 3/0 |
| 18 | P2 | page-context | `backend/src/test/java/ru/hgd/sdlc/assistant/AssistantScreenSkillsDriftCanaryTest.java:169` | Drift-канарейка для ProposalKind, добавленная этим коммитом, никогда не совпадёт: парсер требует pipe-список из 2+ значений | 3/0 |
| 19 | P2 | proposals-pipeline | `frontend/src/domains/assistant/hooks/useAssistantProposalEvents.ts:34` | Решение, принятое пока SSE-сокет лежит, никогда не сверяется: PENDING-рехидратация только апсертит, поэтому решённое предложение остаётся живой карточкой/баннером, чей Accept постоянно даёт 409 | 3/0 |
| 20 | P2 | proposals-pipeline | `backend/src/main/java/ru/hgd/sdlc/application/assistant/service/AssistantProposalService.java:250` | isValidDelta принимает endLine:0 (и нецелочисленный endLine) при startLine:1, тогда как фронтендный parseFlowEditDelta их отклоняет — валидное для бэкенда предложение становится мёртвой карточкой, которая никогда не превьюируется, а её Accept — молчаливый no-op | 3/0 |
| 21 | P2 | proposals-pipeline | `backend/src/main/java/ru/hgd/sdlc/application/assistant/service/AssistantStreamHandler.java:392` | На прерванном/ошибочном ходу терминальный flush вырезает валидные блоки предложений из живого отображения, тогда как saveAgentReply(errorFlag=true) сохраняет их сырыми — скрытый во время стрима контент после перезагрузки появляется как сырой JSON ```assistant-proposal | 3/0 |
| 22 | P2 | proposals-pipeline | `frontend/src/domains/flow-editor/editor/hooks/useFlowEditProposal.ts:146` | Fire-and-forget async у эффекта применения не отменяется — отклонение (Decline) (локальный клик или SSE DECLINED), случившееся во время ожидаемого beginEditDraft, всё равно импортирует yaml предложения, оставляя отклонённый черновик без баннера и без baseline для восстановления | 3/0 |
| 23 | P2 | security | `backend/src/main/java/ru/hgd/sdlc/adapters/plugin/agent/acp/AcpJsonRpcClient.java:161` | stderr процесса агента повышен с DEBUG до INFO: несанитизированный вывод агента (команда запуска/env/пути workspace) теперь попадает в продакшен-логи | 3/0 |
| 24 | P2 | tests-quality | `frontend/src/domains/assistant/hooks/useAssistantThreads.ts:341` | Перекоммутация пагинации LC-3, потребление modelPickRef и детекция полустрима в useAssistantThreads имеют нулевое тестовое покрытие | 2/1 |
| 25 | P2 | tests-quality | `frontend/src/domains/assistant/api/assistantApi.ts:266` | У нового эндпоинта chat-models нет теста, закрепляющего его URL на обеих сторонах соединения | 3/0 |
| 26 | P2 | tests-quality | `backend/src/test/java/ru/hgd/sdlc/assistant/AssistantControllerTest.java:373` | chatSyncLiveReplyIsRedactedBeforeReturningToClient — почти тавтология: мок выполняет ровно ту санитизацию, которую тест проверяет | 3/0 |

---

## Подтверждённые находки

### 1. [P1] Откат при отклонении (Decline) в режиме создания (flowId "new") — молчаливый no-op: baseline без нод не импортируется, отклонённое предложение остаётся как черновик пользователя

**Файл:** `frontend/src/domains/flow-editor/editor/hooks/useFlowEditProposal.ts:90` · **Измерение:** delta-apply · **Голоса:** 3 confirm / 0 refute

На /flows/create useFlowEditor монтируется с isEditing=true (useFlowEditor.ts:314), поэтому применение предложения никогда не устанавливает enteredEditRef — отклонение (и DECLINED-elsewhere, строка 101) идёт по пути восстановления `if (restore != null) e.importFlowYaml(restore, { silent: true })` (строка 90), игнорируя возвращаемое значение. На дефолтном пустом экране создания baseline, снятый на строке 135, — это `buildFlowYaml()` графа без нод: заголовок, оканчивающийся голой строкой `nodes:`. useFlowYaml.importFlowYaml (useFlowYaml.ts:341-349) отклоняет любой yaml с пустым списком `nodes` (failImport, silent → без сообщения). Сценарий: пользователь на экране создания просит ассистента собрать Flow → агент присылает полное-yaml-предложение с flowId:"new", как предписывает skill (proposals.md:25,38) → превью применяется поверх пустого холста → пользователь нажимает «Отклонить (Decline)» → восстановительный импорт молча падает, редактор СОХРАНЯЕТ yaml предложения, предложение закрывается и DECLINED записывается необратимо, а подсказка баннера / обещание proposals.md:43 «Отклонить откатывает редактор к состоянию до предложения» нарушено. Юнит-тесты маскируют это, потому что fakeEditor.importFlowYaml всегда возвращает true (useFlowEditProposal.test.tsx:39-42). Та же ошибка для DECLINED-elsewhere и для любого черновика, в котором пользователь удалил все ноды.

<details><summary>Голоса верификаторов</summary>

- **ПОДТВЕРЖДЕНО**: CONFIRMED (исполняемый репро против реальных hooks). Дефект реален, достижим и целиком находится в коде, добавленном c3ebfc35 (useFlowEditProposal.ts — новый файл +199; proposals.md +45 новый; механизм отклонения/отката — из этого коммита).

Ver
- **ПОДТВЕРЖДЕНО**: CONFIRMED (P1). На /flows/create useFlowEditor монтируется с isEditing=canManageCatalog=true (useFlowEditor.ts:314), поэтому путь применения в новом hook никогда не устанавливает enteredEditRef (гард на useFlowEditProposal.ts:136 пропускается). Baseline, снятый на строке
- **ПОДТВЕРЖДЕНО**: CONFIRMED (P1). Все утверждения проверены против точного кода c3ebfc35 (рабочее дерево байт-в-байт идентично коммиту для всех четырёх задействованных файлов). Цепочка: (1) useFlowEditProposal.ts целиком новый в этом коммите, как и proposals.md и create-mode FLOW_UN

</details>

### 2. [P1] Вход в режиме просмотра через startDraftFromPublished запускает незажданную (unawaited) повторную загрузку черновика, которая затирает только что импортированное превью; ожидаемое (awaited) обновление в beginEditDraft инвалидирует проверку базовой версии (baseline) дельты

**Файл:** `frontend/src/domains/flow-editor/editor/hooks/useFlowEditProposal.ts:141` · **Измерение:** delta-apply · **Голоса:** 3 confirm / 0 refute

Когда предложение приходит, пока редактор в режиме просмотра, эффект переключает его в режим редактирования на строках 136-144 и затем импортирует `proposed` на строке 146. В ветке `currentStatus !== 'draft'` он вызывает `e.startDraftFromPublished()` БЕЗ ожидания — а startDraftFromPublished (useFlowVersions.ts:201-206) fire-and-forget вызывает `void handleVersionSelect(draftForMajor.value, { keepEditing: true })`, если существует draft следующей мажорной версии, что загружает draft и заменяет ноды. Синхронный importFlowYaml(proposed) всегда отрабатывает первым, и затем асинхронная повторная загрузка ПЕРЕЗАПИСЫВАЕТ превью содержимым сохранённого draft. Собственный UI страницы редактора скрывает кнопку start-draft, когда draftForMajor существует, именно из-за этого риска «молчаливый перезапись драфта (потеря данных)» (FlowEditorPage.tsx:448, useFlowVersions.ts:202-204), но эффект предложения обходит этот гард. Сценарий отказа: у flow есть опубликованная v1.x плюс draft v2, пользователь выбирает опубликованную версию в панели версий и просит ассистента правку → baseline дельты = опубликованный buildFlowYaml, превью применено, markApplied(p.id) выполняется → повторная загрузка draft заменяет его → баннер всё ещё показывает Accept активным → пользователь нажимает принять (Accept), ACCEPTED записывается необратимо, но в редакторе нет и следа предложенной правки. Смежная ветка `await e.beginEditDraft()` (строка 139) имеет зеркальный дефект: проверка устаревшей базы дельты выполнялась против ДО-обновлённого buildFlowYaml, затем beginEditDraft заново загружает draft, и импорт затирает то, что вернулось, обходя защиту baseLineCount. Оба пути также публикуют живое состояние FLOW_UNSAVED ассистента, пока редактор в этом транзиенте, так что последующие дельты в той же цепочке вычисляются против текста, который вот-вот будет заменён.

<details><summary>Голоса верификаторов</summary>

- **ПОДТВЕРЖДЕНО**: CONFIRMED (P1), с одной поправкой к иллюстрации находки. Дефект реален, внесён этим коммитом и детерминированно достижим.

Механизм — весь код проверен:
1. `frontend/src/domains/flow-editor/editor/hooks/useFlowEditProposal.t
- **ПОДТВЕРЖДЕНО**: CONFIRMED P1. (1) Внесено коммитом: useFlowEditProposal.ts — НОВЫЙ файл в c3ebfc35; вход эффекта в режиме просмотра (строки 136-146) целиком добавлен коммитом. (2) Механизм проверен в коде: строка 141 вызывает e.startDraftFromPublished() без await; когда d
- **ПОДТВЕРЖДЕНО**: CONFIRMED (P1). useFlowEditProposal.ts — новый файл в c3ebfc35; его эффект (строки 136-151) — добавленный коммитом код. В режиме просмотра опубликованной версии при существующем same-major draft строка 141 вызывает e.startDraftFromPublished() без await: useFlowVers

</details>

### 3. [P1] Новый гейт свежести всего запуска не учитывает экран: пропускает зависащую от экрана повторную загрузку AUDIT, когда строка запуска не изменилась

**Файл:** `backend/src/main/java/ru/hgd/sdlc/application/assistant/service/RunContextFetcher.java:151` · **Измерение:** page-context · **Голоса:** 3 confirm / 0 refute

Гейт, добавленный этим коммитом, хэширует только runFreshnessToken(run) = status|currentNodeId|finishedAt|acpProcessStatus|resourceVersion (RunContextFetcher.java:151) и возвращается на строке 190 до загрузок AUDIT/NODE_EXECUTIONS/NODE_LOG/FLOW_NODES/ARTIFACTS/GATE_ASK — но цепочка загрузок зависит от экрана (строки 197-206: AUDIT_RUNTIME загружает 50 неотфильтрованных событий, AUDIT_AGENT фильтрует actorType=AGENT, экраны запуска эмитуют failure-first выборку 10-из-50 с полями selection/scanned), а состояние дедупликации живёт на тёплой ACP-сессии разговора, сохраняющейся между экранами. Конкретный отказ: один чат-разговор, ход 1 на /run-console?runId=R, где R в terminal/paused (токен стабилен), эмитует AUDIT-блок из 10 событий failure-first и вызывает dedup.recordRun; пользователь затем открывает /audit-runtime?runId=R (тот же разговор, ход 2) и просит аудит-трейл. shouldSkipRun(hash) всё ещё true — запас устаревания составляет 130000 токенов × 3 символа ≈ 390k символов вновь записанных тел блоков (SystemSettingStore DEFAULT_ASSISTANT_STALENESS_MARGIN_TOKENS, AssistantLimits.from), т.е. ~9 полностью свежих ходов по 48KB, недостижимо в follow-up — поэтому 50-событийный блок AUDIT_RUNTIME никогда не загружается и не эмитуется, и модель отвечает по 10-событийному failure-first блоку хода 1, искажая аудит-трейл (то же для AGENT-фильтрованного вида /audit-agent). Вторичное проявление той же первопричины: пока нода выполняется, строка запуска заморожена между переходами, но хвост NODE_LOG и строки аудита продолжают расти, поэтому повторные вопросы на RUN_CONSOLE получают лог первого хода. Направление исправления: включить экран (и дёшево — свежесть node-execution/log) в хэш RUN_FETCH либо держать зависящие от экрана загрузки вне skip.

<details><summary>Голоса верификаторов</summary>

- **ПОДТВЕРЖДЕНО**: CONFIRMED реален, внесён c3ebfc35 и достижим. (1) Новый гейт свежести всего запуска не учитывает экран: RunContextFetcher.java:151 хэширует только runId + runFreshnessToken(run) = status|currentNodeId|finishedAt|acpProcessStatus|resourceVersion (lin
- **ПОДТВЕРЖДЕНО**: CONFIRMED. Гейт свежести RUN_FETCH, добавленный в c3ebfc35, не учитывает экран, тогда как охраняемая им цепочка загрузок зависит от экрана. Проверено в коде: RunContextFetcher.java:151-152 хэширует только runFreshnessToken(run)=status|currentNodeId|finishedAt|acpProcess
- **ПОДТВЕРЖДЕНО**: CONFIRMED как реальный, внесён c3ebfc35 и достижим. (1) Гейт свежести всего запуска нов в этом коммите (RunContextFetcher.java:147-152 вычисляет runFetchHash = blockHash("RUN_FETCH", runId, status|currentNodeId|finishedAt|acpProcessStatus|re

</details>

### 4. [P1] Принятие предложения из карточки в чате никогда не завершает цепочку превью в редакторе: устаревший повторный apply затирает черновик при ремонте, а позже отклонение (Decline) отменяет принятые изменения

**Файл:** `frontend/src/domains/flow-editor/editor/hooks/useFlowEditProposal.ts:106` · **Измерение:** proposals-pipeline · **Голоса:** 3 confirm / 0 refute

Только принятие из баннера (accept(), строки 157-176) сбрасывает цепочку (markApplied(null), preProposalYamlRef=null, enteredEditRef=false, dismissAssistantProposal). Принятие из чат-карточки (useConversationProposals.decide в AssistantWindow — оверлей плавает над страницей flow editor, так что это самый естественный путь) просто переключает запись в ACCEPTED; эффект затем попадает в `if (appliedIdRef.current === p.id) return;` и не потребляет запись и не сбрасывает ref'ы. Два конкретных отказа: (1) Уйти с flow editor и вернуться — при ремонте appliedIdRef равен null, всё ещё хранимая ACCEPTED-запись проходит полный путь применения: редактор молча переключается в режим редактирования, и importFlowYaml(proposed) затирает только что загруженный черновик старым yaml предложения, без баннера (открытие требует PENDING) и без возможности отклонить; только затем запись закрывается (строка 153). (2) При всё ещё открытом редакторе: последующее предложение P2 по тому же flow применяется (baseline не переснимается, так как appliedIdRef не null — корректно по R5, только пока цепочка не решена), и отклонение P2 попадает в ветку enteredEditRef=true кода discardPreview -> e.cancelEdit(), который откатывает редактор к СОХРАНЁННОЙ версии, молча отбрасывая принятый P1-черновик. Принятие из баннера прямо документирует 'цепочка заканчивается здесь: последующее предложение по тому же flow снимает принятое состояние как baseline' — путь чат-карточки нарушает этот контракт.

<details><summary>Голоса верификаторов</summary>

- **ПОДТВЕРЖДЕНО**: CONFIRMED P1, внесён этим коммитом (весь frontend/src/domains/flow-editor/editor/hooks/useFlowEditProposal.ts нов в c3ebfc35). Проверено: (a) proposalStore.ts — разделяемое состояние модуля, используемое обеими поверхностями; карточка Accept чат-окна (Assi
- **ПОДТВЕРЖДЕНО**: CONFIRMED P1, внесён этим коммитом (useFlowEditProposal.ts +199, useConversationProposals.ts +78, proposalStore.ts +167 — все новые файлы). Конкретный репро проверен в коде: (1) Предложение P1 приходит при открытом flow editor (AssistantOverlay fl
- **ПОДТВЕРЖДЕНО**: CONFIRMED (не опровергнуто). Все задействованные файлы новы в c3ebfc35. Механика проверена в коде: (a) чат-карточка (ProposalCard в AssistantMessageList через useConversationProposals.decide, AssistantWindow.tsx:139-143) принимает PENDING-предложение через upser

</details>

### 5. [P1] Per-user SSE-эндпоинт навсегда занимает async-поток Spring MVC, истощая все StreamingResponseBody-эндпоинты (стримы чата) при ~8 одновременных вкладках

**Файл:** `backend/src/main/java/ru/hgd/sdlc/adapters/rest/assistant/AssistantProposalController.java:59` · **Измерение:** security · **Голоса:** 3 confirm / 0 refute

Новый GET /api/assistant/events возвращает StreamingResponseBody с лямбдой `while (true) { frames.poll(10s) ... }` (строки 59-68) — он никогда не возвращается, пока сокет жив, а 10-секундный heartbeat держит сокет живым неограниченно. Тела StreamingResponseBody выполняются на async task executor'е Spring MVC. В этом приложении НЕТ кастомной конфигурации async-экзекутора (нигде в backend/src/main/java нет configureAsyncSupport/TaskExecutor-бинов), поэтому на Spring Boot 3.3.0 (build.gradle: `org.springframework.boot` 3.3.0 → Framework 6.1, который подключает автоконфигурированный `applicationTaskExecutor` — ThreadPoolTaskExecutor core 8, неограниченная очередь — как MVC async default) каждый подключённый клиент постоянно занимает один из 8 рабочих потоков. Фронтенд монтирует useAssistantProposalEvents один раз в AssistantOverlay (frontend/src/app/routes.tsx:111), т.е. КАЖДАЯ аутентифицированная открытая вкладка держит одно такое соединение всё своё время жизни. Сценарий отказа: 8 пользователей (или 8 открытых вкладок) залогинены → все 8 async-воркеров заблокированы в frames.poll() → каждый другой запрос StreamingResponseBody — ходы чата ассистента POST /api/assistant/conversations/{id}/chat/stream (AssistantController.chatStream), стрим gate-агента RuntimeController.askGateStream:360 и 9-я SSE-подписка — сидит в неограниченной очереди экзекутора с нулём записанных байт, пока spring.mvc.async.request-timeout (660000, установленный этим же коммитом) не убьёт его ~11 минут спустя. Стриминг чата ассистента становится недоступен по всей платформе при нормальной командной нагрузке; ёмкость освобождается только когда вкладка закрывается/уходит (запись heartbeat падает в течение 10с).

<details><summary>Голоса верификаторов</summary>

- **ПОДТВЕРЖДЕНО**: CONFIRMED, не опровергнуто. Каждый элемент проверен против точных версий, на которых работает это приложение (Spring Boot 3.3.0 / spring-webmvc 6.1.8, проверено по байткоду/исходникам из локального Gradle-кэша):

1. Бесконечный SSE-цикл, внесённый этим коммитом: /Users/mac/proje
- **ПОДТВЕРЖДЕНО**: CONFIRMED P1. (1) Дефектный код внесён этим коммитом: AssistantProposalController.java нов в c3ebfc35; GET /api/assistant/events (строки 56-72) возвращает StreamingResponseBody с лямбдой `while (true) { frames.poll(10s); writeCom
- **ПОДТВЕРЖДЕНО**: CONFIRMED (P1), эмпирически воспроизведено против артефакта самого коммита. (1) Внесено коммитом: AssistantProposalController (новый файл, строки 50-75) возвращает StreamingResponseBody с лямбдой `while(true){ frames.poll(10_000ms); ... }` с a

</details>

### 6. [P2] Хендшейк переиспользует таймаут хода 600s внутри асинхронного тела, поэтому легальный холодный ход превышает бюджет асинхронного запроса 660s и убивается посреди стрима без терминального события

**Файл:** `backend/src/main/java/ru/hgd/sdlc/adapters/plugin/assistant/AssistantAcpSessionStore.java:273` · **Измерение:** acp-store · **Голоса:** 3 confirm / 0 refute

createSession устанавливает `Duration handshakeTimeout = limits().turnTimeout()` (по умолчанию 600s — этот коммит поднял значение с 180s в SystemSettingStore.java:24) и использует его и для initialize(), и для newSession(). В стрим-пути этот спавн выполняется ВНУТРИ тела StreamingResponseBody (AssistantController resolveWarmth на строке 244 находится внутри лямбды), поэтому заданный в application.yml:13 spring.mvc.async.request-timeout=660000ms должен покрывать хендшейк + загрузку контекста + промпт. Инвариант, заявленный в комментарии yml ('must stay above the assistant turn timeout'), закладывает бюджет только на промпт; этот же коммит добавил вторые полные turnTimeout времени спавна. Сценарий сбоя: самый первый спавн claude (`npx -y @agentclientprotocol/claude-agent-acp`, холодная загрузка — ровно тот случай, который предвидит комментарий в createSession) занимает ~3 мин на хендшейк, затем тяжёлая генерация контекста страницы идёт к бюджету 600s на промпт — в момент t=660s срабатывает асинхронный таймаут Spring посреди NDJSON, стрим в браузере закрывается без события done/error (нарушая собственный инвариант контроллера 'exactly one terminal' в AssistantController.java:261-263), а путь обработки ошибки записи heartbeat прерывает ход и сохраняет ответ с ошибкой, хотя сконфигурированный таймаут хода позволил бы промпт до t=780s.

<details><summary>Голоса верификаторов</summary>

- **ПОДТВЕРЖДЕНО**: CONFIRMED. All three interacting pieces are hunks c3ebfc35 added: (1) AssistantAcpSessionStore.java:273-275 sets handshakeTimeout = limits().turnTimeout() for both initialize() and newSession() (pre-commit: unbounded — git show c3ebfc35^ shows bare i
- **ПОДТВЕРЖДЕНО**: CONFIRMED (P2). Verified end-to-end from real sources: (1) AssistantAcpSessionStore.createSession (this commit's hunk) blocks on initialize/newSession with `Duration handshakeTimeout = limits().turnTimeout()` — turnTimeout default raised 180s→600s by
- **ПОДТВЕРЖДЕНО**: CONFIRMED (not refuted). All load-bearing claims verified in code and container source. (1) AssistantAcpSessionStore.java:273-275, added by c3ebfc35, uses limits().turnTimeout() (=600s, raised from 180s in this same commit at SystemSettingStore.java:

</details>

### 7. [P2] Вызов set_model в applyModel — неограниченный join на новом пути перед промптом; мост прерывания при дисконнекте клиента — no-op, потому что activeTurn ещё не установлен

**Файл:** `backend/src/main/java/ru/hgd/sdlc/adapters/plugin/assistant/AssistantAcpSessionStore.java:126` · **Измерение:** acp-store · **Голоса:** 3 confirm / 0 refute

Все остальные вызовы ACP ассистента, добавленные/усиленные в этом коммите, ограничены (initialize/newSession получают handshakeTimeout, prompt получает turnTimeout через orTimeout), но applyModel вызывает AcpClientSideConnection.setModel, чей `await(client.call(...))` не имеет таймаута. Если агент получает session/set_model и никогда не отвечает (жив, но молчит — тот же класс сбоя, ради которого в коммит и добавляли таймаут хендшейка), ход блокируется ДО того, как prompt() установит свой TurnScope, поэтому AcpClientSideConnection.abortActiveTurn (строка 138: `if (activeTurn.get() == null) return;`) — no-op: мост отмены heartbeat (AssistantStreamHandler.java:194-196) срабатывает раз за разом и никогда не разблокирует join. Сценарий сбоя: пользователь выбирает модель, агент зависает на set_model → пользователь видит бесконечный стрим из одних ping; ничто не восстанавливает ход, пока процесс не умрёт или idle-чистильщик не выселит сессию в момент lastUsed+600s (hasActiveTurn()==false, значит она подходит) и не убьёт процесс; HTTP-сторона тем временем отрезается на асинхронном таймауте 660s без in-band ошибки. Ограниченный по времени set_model (и пропуск по таймауту) ограничил бы проблему одним ходом вместо зависания воркера на ~10 минут.

<details><summary>Голоса верификаторов</summary>

- **ПОДТВЕРЖДЕНО**: CONFIRMED (not refuted). Every load-bearing claim verified in code. (1) Unbounded call: AssistantAcpSessionStore.applyModel — added by c3ebfc35 and invoked at askStreaming line 78 — calls AcpClientSideConnection.setModel (SessionStore line 126); setM
- **ПОДТВЕРЖДЕНО**: CONFIRMED. (1) Introduced by this commit: `applyModel(s, model)` before prompt() (AssistantAcpSessionStore.java:78) and the applyModel method (lines 116-131) are + lines of c3ebfc35; before the commit the assistant path went straight to prompt(), whi
- **ПОДТВЕРЖДЕНО**: CONFIRMED (P2 stands). Every element of the failure chain is verified in code added by c3ebfc35.

Verified chain: (1) Frontend per-conversation model pick reaches the backend per turn — useAssistantThreads.ts line 329 `buildChatContext(..., model || 

</details>

### 8. [P2] stderr агента повышен с DEBUG до INFO построчно для каждого ACP-процесса, затапливая logs/app.log на путях и ассистента, и запусков

**Файл:** `backend/src/main/java/ru/hgd/sdlc/adapters/plugin/agent/acp/AcpJsonRpcClient.java:161` · **Измерение:** acp-store · **Голоса:** 3 confirm / 0 refute

drainStderr заменил `log.debug` на `log.info` для каждой строки stderr каждого процесса ACP-агента. Этот клиент общий: стор ассистента спавнит агентов на каждый разговор, а AcpRuntimeAdapter спавнит кодинг-агентов пути запусков/гейтов (claude/qwen/gigacode/codex/opencode) для каждого запуска. Корневой логгер — INFO (в application.yml нет переопределения root), так что всё это попадает в logs/app.log: первичная загрузка `npx -y` печатает предупреждения/прогресс npm в stderr, а BufferedReader.readLine() также считает одиночный \r терминатором строки, поэтому любой вывод со спиннером превращается в одну INFO-строку на кадр. Сценарий сбоя: длинный запуск кодинг-агента с болтливым stderr превращает 10-мегабайтный ротируемый app.log в сплошные кадры `[acp stderr]`, заглушая INFO-события assistant_session_spawned / turn-metric, на которые этот же коммит опирается в эксплуатации, и перемалывая ротацию логов. Предыдущий уровень DEBUG был осознанным выбором; если повышение мотивировано диагностикой спавна, его стоило ограничить (например, только до завершения хендшейка), а не делать безусловным на всё время жизни процесса.

<details><summary>Голоса верификаторов</summary>

- **ПОДТВЕРЖДЕНО**: CONFIRMED (not refuted). Every load-bearing claim verified in code.

1) Introduced by this commit: `git show c3ebfc35 -- backend/.../acp/AcpJsonRpcClient.java` contains exactly one hunk — `log.debug("[acp stderr] {}", line)` → `log.info("[acp stderr]
- **ПОДТВЕРЖДЕНО**: Confirmed. Commit c3ebfc35 changed AcpJsonRpcClient.drainStderr (line 161) from log.debug to log.info for every stderr line, and the change is real and unfixed at HEAD. The client is shared: the run path (AcpRuntimeAdapter -> AcpProcessManager.spawn 
- **ПОДТВЕРЖДЕНО**: CONFIRMED, not refuted. (1) Introduced by this commit: git show c3ebfc35 has the single hunk at AcpJsonRpcClient.java:161 changing log.debug→log.info in drainStderr; git log -S confirms d8400f26 added the line as DEBUG and c3ebfc35 is the only level 

</details>

### 9. [P2] На пути неудачного импорта нет предупреждения один раз (warn-once): тост ошибки assistantProposalApplyFailed срабатывает заново на каждую эмиссию proposals-store

**Файл:** `frontend/src/domains/flow-editor/editor/hooks/useFlowEditProposal.ts:148` · **Измерение:** delta-apply · **Голоса:** 3 confirm / 0 refute

Путь отказа для устаревших (stale) дельт с плохим диапазоном ограничен гейтом refusedIdRef (строки 119-124), поэтому предупреждение срабатывает один раз на предложение, но у пути неудачного importFlowYaml (строки 146-150) такого гейта нет — `message.error(t('flowEditor.assistantProposalApplyFailed'))` выполняется при каждом исполнении асинхронного тела. Эффект перезапускается на каждой эмиссии proposals-store, потому что `record` (useMemo над снапшотом useSyncExternalStore) создаёт свежий объект при каждой публикации, а appliedIdRef остаётся null после неудачного импорта (early-return на строке 106 не применяется). Эмиссии стора частые: fetchPendingProposals переупсерчивает каждое PENDING-предложение при каждом (пере)подключении SSE (useAssistantProposalEvents.ts:34-36, цикл переподключения каждые 5s пока соединения нет — upsertAssistantProposal публикует безусловно, proposalStore.ts:137-145), и каждое новое предложение в любом разговоре тоже публикуется. Сценарий сбоя: агент выдаёт дельту, чей результат ломает отступы YAML (например, content заменяет строку block-scalar неверным отступом) → applyFlowDelta завершается успешно, parseFlowYamlWithMeta/importFlowYaml падает → пользователь получает повторяющиеся тосты «Не удалось применить предложение ассистента», пока вручную не отклонит застрявшее PENDING-предложение.

<details><summary>Голоса верификаторов</summary>

- **ПОДТВЕРЖДЕНО**: CONFIRMED (not refuted). useFlowEditProposal.ts is a new file in c3ebfc35, so the defect is introduced by this commit. Verified chain: (1) on importFlowYaml failure (lines 146-150) neither markApplied(p.id) (line 151) nor refusedIdRef is set, so the 
- **ПОДТВЕРЖДЕНО**: CONFIRMED (P2). The defect is real, introduced by c3ebfc35, and reachable. (1) Introduced: useFlowEditProposal.ts is a new file in the commit; the ungated `message.error(t('flowEditor.assistantProposalApplyFailed'))` at lines 146-150 is commit-added,
- **ПОДТВЕРЖДЕНО**: CONFIRMED (P2). The import-failure path in useFlowEditProposal.ts:146-150 (new file in c3ebfc35, unchanged in working tree) fires message.error('flowEditor.assistantProposalApplyFailed') unguarded on every effect run: markApplied (line 151) is skippe

</details>

### 10. [P2] Расхождение по endLine:0: бэкендовый isValidDelta принимает его (это его собственная кодировка вставки), фронтендовый parseFlowEditDelta отклоняет — сохранённая PENDING-карточка невидима для Flow Editor

**Файл:** `frontend/src/domains/assistant/model/proposalStore.ts:96` · **Измерение:** delta-apply · **Голоса:** 3 confirm / 0 refute

Бэкенд кодирует чистую вставку как `endLine = startLine - 1` и явно терпит явный 0, когда startLine равен 1: isValidDelta (AssistantProposalService.java:246-251) вычисляет `end >= startLine - 1` → `0 >= 0` → VALID, поэтому блок `{"startLine":1,"endLine":0,"content":"...","baseLineCount":n}` сохраняется как PENDING-предложение. Фронтендовый парсер `d.endLine == null ? undefined : positiveInt(d.endLine)` (строка 96), где positiveInt требует `>= 1` (строки 103-106), возвращает null для 0, что обнуляет ВСЮ дельту → flowEditPayloadOf → null → мемо record в useFlowEditProposal пропускает предложение: ни баннера, ни превью, ни возможности отклонения. Сценарий сбоя: агент, которому proposals.md:32 велит ОПУСКАТЬ endLine для вставки, вместо этого выдаёт явный `"endLine":0` (типичное отклонение LLM, которое бэкенд сознательно терпит — null терпится ровно по этой причине, см. комментарий на строке 94) → чат-карточка рендерится, и принять (Accept) записывает необратимый ACCEPTED, хотя нигде не применено ни одной правки и не показано никакого предупреждения. Дельта также молча теряется для фолбэка на весь yaml, поскольку payload.yaml отсутствует. Однострочный фикс: трактовать `endLine === 0` при startLine===1 как null/undefined (или выровнять бэкенд, чтобы он отклонял 0, как отклоняет другие некорректные значения).

<details><summary>Голоса верификаторов</summary>

- **ПОДТВЕРЖДЕНО**: CONFIRMED (P2). Both validators are new in c3ebfc35 and diverge at the startLine=1/endLine=0 corner. Backend AssistantProposalService.isValidDelta (lines 246-251): positiveIntOrZero maps explicit 0 to 0, and `end >= startLine - 1` accepts 0>=0 — the 
- **ПОДТВЕРЖДЕНО**: CONFIRMED, not refuted. (1) Backend accepts the input: AssistantProposalService.isValidDelta (added in c3ebfc35, line 251) computes `end >= startLine - 1`; with startLine=1, endLine=0 → `positiveIntOrZero(0)`=0 → `0 >= 0` → VALID (verified by simulat
- **ПОДТВЕРЖДЕНО**: CONFIRMED (P2). The defect is real, entirely introduced by commit c3ebfc35 (all five implicated files are 100% new in it: AssistantProposalService.java +259, proposalStore.ts +167, useFlowEditProposal.ts +199, applyFlowDelta.ts +33, proposals.md +45)

</details>

### 11. [P2] Баннер предложения с отклонённой дельтой остаётся открытым, утверждая, что YAML применён, а кнопка принять (Accept) навсегда отключена

**Файл:** `frontend/src/domains/flow-editor/editor/hooks/useFlowEditProposal.ts:127` · **Измерение:** i18n-ux · **Голоса:** 3 confirm / 0 refute

При отказе из-за устаревшей (stale) базы или плохого диапазона хук возвращается на строке 127, ничего не применяя и не закрывая запись, поэтому `open` (строка 192) остаётся true для всё ещё PENDING-предложения, а `canAccept` (строка 195, appliedId никогда не установлен) остаётся false навсегда. Баннер в FlowEditorPage.tsx (строка 391) затем показывает flowEditor.assistantProposalHint: RU «Предложенный YAML применён как несохранённый черновик — ничего не сохранится, пока вы не нажмёте «Сохранить»» — ложное утверждение, так как ничего применено не было. Сценарий: пользователь продолжает править YAML, пока агент составляет дельту по строкам (агент вычислил baseLineCount из отправленного ранее FLOW_UNSAVED.currentYaml) → applyFlowDelta возвращает stale-base → единственный кратковременный предупреждающий тост (стандарт antd ~4.5s, предупреждение один раз (warn-once) через refusedIdRef, больше не повторяется) срабатывает; после этого единственный видимый UI — баннер, утверждающий, что черновик применён, плюс мёртвая кнопка Accept, и единственный выход для пользователя — отклонить (Decline). Текст баннера и текст предупреждающего тоста прямо противоречат друг другу.

<details><summary>Голоса верификаторов</summary>

- **ПОДТВЕРЖДЕНО**: CONFIRMED (P2, introduced by c3ebfc35, reachable). All elements verified in code added by this commit: (1) useFlowEditProposal.ts (new file) lines 116-128 — on stale-base/bad-range the hook warns once and returns without markApplied and without dismi
- **ПОДТВЕРЖДЕНО**: CONFIRMED real, introduced by c3ebfc35, and reachable. (1) Introduction: frontend/src/domains/flow-editor/editor/hooks/useFlowEditProposal.ts is a new file in the commit; the banner block in frontend/src/domains/flow-editor/editor/ui/FlowEditorPage.t
- **ПОДТВЕРЖДЕНО**: Confirmed. All load-bearing claims verified in code added by c3ebfc35. (1) useFlowEditProposal.ts (new file in this commit) lines 116-128: on stale-base/bad-range the effect warns once and returns; dismissAssistantProposal is only called when status=

</details>

### 12. [P2] Новый тост со всеми ошибками валидации рендерит смешанный RU/EN список — у 51 из 92 сообщений FlowValidator нет правила в toRussianError

**Файл:** `frontend/src/shared/ui/notifications.ts:91` · **Измерение:** i18n-ux · **Голоса:** 3 confirm / 0 refute

Этот коммит локализует каждый элемент errorListDescription через toRussianError(item, item), но я прогнал все шаблоны сообщений из FlowValidator.java по regex-правилам RULES в src/shared/lib/errorMessages.ts: у 51/92 нет правила, и они проваливаются в fallback с сырым английским текстом — например 'failure_node_id is required' / 'failure_node_id does not exist: …' (правила нет вообще; оно есть только для варианта из FlowService 'failure_node_id is required in flow_yaml'), голое 'start_node_id is required' (правило требует суффикса ' in flow_yaml'), 'Terminal node cannot have transitions: …', 'AI node requires routing_type: …', все сообщения human_input про execution_context/scope/transfer. Сценарий: RU-интерфейс, сохранение черновика с ошибками валидатора ['Node id is required', 'failure_node_id is required'] → тост рендерит 'Не удалось сохранить Flow (2):\n• Требуется id ноды\n• failure_node_id is required' — наполовину английский список внутри в остальном русского интерфейса, впервые порождаемый рендерингом множественных ошибок (до этого коммита показывалась только первая ошибка).

<details><summary>Голоса верификаторов</summary>

- **ПОДТВЕРЖДЕНО**: CONFIRMED (P2). The defect is real, introduced by commit c3ebfc35, and reachable. Mechanism: notifications.ts:91 (new hunk) maps each validation error via toRussianError(item, item); toRussianError returns the fallback — the raw English item — when n
- **ПОДТВЕРЖДЕНО**: CONFIRMED as real, reachable, and introduced by commit c3ebfc35. (1) New code: notifications.ts:85-95 (errorListDescription) renders each item as `• ${shortenReason(toRussianError(item, item))}` — exactly line 91 as cited; reachable via the commit's 
- **ПОДТВЕРЖДЕНО**: CONFIRMED (with one correction to the reviewer's lead example). The defect is real, introduced by this commit, and reachable.

Verified chain (all read in repo):
1. Commit adds the entire multi-error path: FlowService.java:268-271 now throws Validati

</details>

### 13. [P2] Только два ключа во всей RU-локали используют транслитерацию «флоу», нарушая устоявшееся соглашение оставлять «Flow» по-английски в пределах одной фичи

**Файл:** `frontend/src/shared/i18n/locales/ru.json:977` · **Измерение:** i18n-ux · **Голоса:** 3 confirm / 0 refute

assistantProposalDeltaStale ('…текст флоу изменился…') и assistantProposalDeltaBadRange ('…вне диапазона флоу') — единственные вхождения «флоу» в ru.json (больше нигде нет); локаль оставляет 'Flow' непереведённым в 87 местах, включая ключи, которые этот же коммит поставил для той же фичи: assistant.proposalTypeFlowEdit = 'Изменение Flow', flowEditor.toastFailedSaveFlow = 'Не удалось сохранить Flow', и assistantProposalHint без «флоу». Сценарий: RU-пользователь видит карточку предложения с бейджем 'Изменение Flow', правит YAML и получает тост с отказом 'Дельта предложения не применена: текст флоу изменился…' — две разные русификации одного и того же продуктового существительного в одном взаимодействии, что противоречит дважды закреплённому правилу перевода RU в проекте (Flow остаётся по-английски, включая составные термины).

<details><summary>Голоса верификаторов</summary>

- **ПОДТВЕРЖДЕНО**: CONFIRMED, not refuted. (1) Real: 'флоу' appears in exactly two user-facing strings — ru.json:977 assistantProposalDeltaStale ("…текст флоу изменился…") and :978 assistantProposalDeltaBadRange ("…вне диапазона флоу"); grep over all of frontend/src fi
- **ПОДТВЕРЖДЕНО**: Confirmed. The commit's ru.json diff adds assistantProposalDeltaStale ("…текст флоу изменился…") and assistantProposalDeltaBadRange ("…вне диапазона флоу") at ru.json:977-978 — the only two transliterated 'флоу' strings in any user-facing locale/code
- **ПОДТВЕРЖДЕНО**: Confirmed on all three axes. (1) Real: 'флоу' appears exactly twice in frontend/src/shared/i18n/locales/ru.json (lines 977-978, assistantProposalDeltaStale / assistantProposalDeltaBadRange) and nowhere else, while the locale keeps Latin 'Flow' untran

</details>

### 14. [P2] Строки directory_ref/file_ref (типы, впервые предложенные этим коммитом) переиспользуют артефакт-центричные тексты: тултип 'Artifact lookup scope' и плейсхолдер 'file name'

**Файл:** `frontend/src/domains/flow-editor/editor/ui/NodeExecutionContext.tsx:133` · **Измерение:** i18n-ux · **Голоса:** 3 confirm / 0 refute

Этот коммит снял гейт со строки полей для всех типов и добавил directory_ref/file_ref в EXECUTION_CONTEXT_TYPES (flowValidator.ts), но Select области по-прежнему использует title=t('flowEditor.tipArtifactScope') ('Artifact lookup scope: run or project.' / 'Область поиска артефакта: run или project.') для всех типов (строка 133), а Input пути по-прежнему использует placeholder=t('flowEditor.phFileName') ('file name' / 'имя файла') для всех типов (строка 182). Сценарий: пользователь выбирает ноду ai, добавляет запись execution_context (по умолчанию artifact_ref), переключает Select типа на новую опцию «Директория» → поле пути подсказывает 'имя файла' там, где это путь к директории, а справочный текст поля области говорит про поиск артефактов — фактически неверные тексты для впервые доступных типов ссылок на директорию/файл, при этом специфичные для directory/file ключи добавлены не были.

<details><summary>Голоса верификаторов</summary>

- **ПОДТВЕРЖДЕНО**: CONFIRMED. Both halves of the defect are introduced by commit c3ebfc35: (1) the flowValidator.ts hunk adds directory_ref/file_ref to EXECUTION_CONTEXT_TYPES (pre-commit it held only artifact_ref), and (2) the NodeExecutionContext.tsx hunk un-gates th
- **ПОДТВЕРЖДЕНО**: Confirmed. (1) Code matches the claim: NodeExecutionContext.tsx line 133 renders title=t('flowEditor.tipArtifactScope') ('Artifact lookup scope: run or project.'/'Область поиска артефакта: run или project.') on the scope Select and line 182 renders p
- **ПОДТВЕРЖДЕНО**: CONFIRMED (P2, i18n-ux). The defect is real, introduced by c3ebfc35, and reachable. (1) Commit hunks: NodeExecutionContext.tsx diff removes the `entry.type === 'artifact_ref' &&` gate around `context-row-fields`, so the scope Select (`title={t('flowE

</details>

### 15. [P2] Выбор из modelPickRef расходуется, даже если ход не дошёл до агента, молча откатывая выбор модели пользователем при повторе

**Файл:** `frontend/src/domains/assistant/hooks/useAssistantThreads.ts:356` · **Измерение:** model-selector · **Голоса:** 3 confirm / 0 refute

Блок finally в send() безусловно делает modelPickRef.current.delete(k) («ход потребил выбор модели»), но finally также выполняется на всех путях отказа, где ни хода, ни set_model не произошло: fetch отклоняется до достижения бэкенда (обрыв сети, 502 от прокси), не-2xx ответ бросает исключение, или стрим выдаёт in-band ошибку до askStreaming (например ACP_ASSISTANT_BUSY, validation_error). Сценарий: пользователь выбирает qwen-plus (modelPickRef[k]='qwen-plus', селектор показывает это), нажимает отправку, запрос временно падает → появляется баннер ошибки, isTyping становится false → эффект моделей делает повторную загрузку, и setModelState(modelPickRef.get(k) || data.current_model_id || '') (строка 135) теперь проваливается в СТАРУЮ модель сессии, потому что выбор был удалён. Пользователь повторяет, и ход молча выполняется на старой модели, а интерфейс (теперь согласованно показывающий старую модель) не даёт никакого намёка, что выбор был сброшен. Нужно потреблять выбор только после того, как запрос реально дошёл до агента (например, удалять его на первом событии стрима / при finished=true, а не в finally), либо сохранять его на путях с ошибками.

<details><summary>Голоса верификаторов</summary>

- **ПОДТВЕРЖДЕНО**: CONFIRMED (real, introduced by c3ebfc35, reachable). All the code involved is new in this commit (modelPickRef, the models effect, the finally-delete in send()).

Trace verified in /Users/mac/projects/hgsdlc/frontend/src/domains/assistant/hooks/useAs
- **ПОДТВЕРЖДЕНО**: CONFIRMED (not refuted). The defect is real, introduced by c3ebfc35, and reachable. (1) Introduced: the whole modelPickRef mechanism and the send() finally's unconditional `modelPickRef.current.delete(k)` (frontend/src/domains/assistant/hooks/useAssi
- **ПОДТВЕРЖДЕНО**: CONFIRMED (P2 stands). All code involved is new in c3ebfc35 (verified in the diff hunks): modelPickRef, the models effect, and the unconditional `finally { modelPickRef.current.delete(k) }` at useAssistantThreads.ts:356. The delete runs on every fail

</details>

### 16. [P2] Неудавшаяся повторная загрузка /chat/models оставляет отображённым список моделей ПРЕДЫДУЩЕГО разговора для только что выбранного разговора

**Файл:** `frontend/src/domains/assistant/hooks/useAssistantThreads.ts:138` · **Измерение:** model-selector · **Голоса:** 3 confirm / 0 refute

Эффект моделей сбрасывает modelOptions только в ветке раннего выхода (строки 118-123, mode!=='chat' или нет активного разговора). При переключении разговора C1→C2 эффект перезаписывает состояние модели, но не трогает modelOptions, пока fetch для C2 не завершится; .catch этого fetch (строки 138-141) ставит modelsReady(true), но никогда не очищает modelOptions. Сценарий: пользователь находится в C1, чья сессия сообщила [qwen-max, qwen-plus]; переключается на C2; fetchAssistantChatModels(C2) временно падает (сбой сети, 5xx или 409, когда C2 — разговор вида GATE — такие появляются в списке разговоров ассистента). Селектор становится АКТИВНЫМ, показывая опции C1 для C2. Если пользователь выберет одну из них, а сессия C2 её не знает, applyModel молча пропускает её (unknown-not-reported), и ход выполняется на текущей модели C2; отображение самоисправляется только при следующей успешной повторной загрузке. Нужно сбрасывать setModelOptions([]) вместе с setModelsReady(false) на входе (или в catch).

<details><summary>Голоса верификаторов</summary>

- **ПОДТВЕРЖДЕНО**: CONFIRMED (not refuted). The whole models effect in frontend/src/domains/assistant/hooks/useAssistantThreads.ts is new in c3ebfc35 (all-plus hunk; working tree identical to the commit). On a chat-mode conversation switch C1→C2 the effect's main path 
- **ПОДТВЕРЖДЕНО**: CONFIRMED (P2). The models effect at frontend/src/domains/assistant/hooks/useAssistantThreads.ts:117-146 is entirely new in c3ebfc35. setModelOptions is only called in the early-return branch (line 119, mode!=='chat'/no conversation) and on fetch suc
- **ПОДТВЕРЖДЕНО**: CONFIRMED. The models effect in frontend/src/domains/assistant/hooks/useAssistantThreads.ts (lines 117-146) is wholly new in c3ebfc35. On a conversation switch C1→C2 the switch path (lines 124-128) resets only model state and modelsReady=false; setMo

</details>

### 17. [P2] allowClear в режиме чата показывает 'Default model', тогда как липкая пер-разговорная сессия продолжает работать на ранее выбранной модели

**Файл:** `frontend/src/domains/assistant/ui/AssistantToolbar.tsx:58` · **Измерение:** model-selector · **Голоса:** 3 confirm / 0 refute

Select модели в режиме чата (впервые подключённый этим коммитом) сохраняет allowClear; очистка вызывает setModel(''), что просто удаляет неотправленный выбор (useAssistantThreads.ts:108-116), поэтому buildChatContext опускает model, а applyModel(null) пропускается — но в отличие от stateless-модели на запрос, сессия ассистента ACP липкая на уровне разговора, и session/set_model уже была применена. Сценарий: пользователь выбирает qwen-max, отправляет (сессия переведена на qwen-max, currentModelId='qwen-max'); очищает селектор (плейсхолдер показывает 'Модель по умолчанию'/'Default model'), отправляет снова → ход всё ещё выполняется на qwen-max, хотя интерфейс утверждает дефолт; повторная загрузка после хода затем возвращает отображение обратно на qwen-max. RPC для сброса (unset) в ACP нет, так что аффорданс очистки в режиме чата заведомо неверен: либо убрать allowClear в режиме чата (isGate=false), либо отображать очищенное значение как повторную отправку дефолтного id модели сессии, заданного при спавне.

<details><summary>Голоса верификаторов</summary>

- **ПОДТВЕРЖДЕНО**: CONFIRMED. The full chain checks out at c3ebfc35: (1) frontend/src/domains/assistant/ui/AssistantToolbar.tsx:58 — `allowClear` on the model Select, which this commit made live in chat mode (options were `[]` pre-commit; facade useAssistantChat now ro
- **ПОДТВЕРЖДЕНО**: CONFIRMED (severity arguably P3 by impact, but the defect is real, introduced by c3ebfc35, and reachable). Chain verified in code: (1) AssistantToolbar.tsx:58 keeps allowClear on the model Select, and this commit made it live in chat mode — pre-commi
- **ПОДТВЕРЖДЕНО**: CONFIRMED (P2). The defect is real, introduced by c3ebfc35, and reachable. Chain verified in code: (1) Chat-mode model selection is entirely new in this commit — parent had options={isGate ? ... : []} (chat mode: empty, nothing clearable) and zero mo

</details>

### 18. [P2] Добавленный в этом коммите pin drift-канарейки для ProposalKind никогда не совпадёт: парсер требует список из 2+ значений через пайп

**Файл:** `backend/src/test/java/ru/hgd/sdlc/assistant/AssistantScreenSkillsDriftCanaryTest.java:169` · **Измерение:** page-context · **Голоса:** 3 confirm / 0 refute

Этот коммит одновременно добавил "ProposalKind" в TRACKED (AssistantScreenSkillsDriftCanaryTest.java:78) и authored-пин полного enum в backend/src/main/resources/assistant/skills/proposals.md:23 («полный enum `ProposalKind = flow_edit`; других видов нет»). Но паттерн inlineEq канарейки (строки 167-169) требует хотя бы один сегмент с пайпом — `([A-Za-z0-9_]+(?:\s*\|\s*[A-Za-z0-9_]+)+)` — а anchorOnly (строки 172-173) требует закрывающего бэктика сразу после имени enum, поэтому форма с единственным значением `ProposalKind = flow_edit` не подходит ни под один паттерн (проверено прогоном точных regex против этой строки: оба не дают совпадения; под inlineEq подходит только форма с двумя значениями `flow_edit|skill_edit`). Пин, следовательно, инертен: когда позже добавят вторую константу ProposalKind (например, skill_edit), proposals.md продолжит утверждать, что полный enum — только flow_edit, а канарейка останется зелёной — ровно тот тихий дрейф skill↔Java-enum, для перехвата которого эта канарейка и создавалась, и собственный javadoc-контракт теста говорит, что авторизация маркера «полный enum» включает защиту. Self-check детектора проверяет только многозначный GateStatus и потому не может поймать этот пробел. Фикс: принимать одноэлементный inline-список (сделать группу с пайпом `*` вместо `+`, сохранив однозначность anchorOnly) или переписать пин в proposals.md в форме, которую распознаёт парсер, и добавить одноэлементный синтетический кейс в тест self-check.

<details><summary>Голоса верификаторов</summary>

- **ПОДТВЕРЖДЕНО**: CONFIRMED (not refuted). Commit c3ebfc35 simultaneously added "ProposalKind" to TRACKED (AssistantScreenSkillsDriftCanaryTest.java:77) and authored the full-enum pin in new file proposals.md:23 «(полный enum `ProposalKind = flow_edit`); других видов 
- **ПОДТВЕРЖДЕНО**: CONFIRMED. Reproduced by running the exact regexes from AssistantScreenSkillsDriftCanaryTest.extractPinnedLists (lines 167-175) as real Java against the real skill files. (1) Introduced by c3ebfc35: the commit both adds "ProposalKind" to TRACKED (hun
- **ПОДТВЕРЖДЕНО**: CONFIRMED (P2). (1) Introduced by this commit: hunk @@ -73,7 +72,9 adds "ProposalKind" to TRACKED in AssistantScreenSkillsDriftCanaryTest, and proposals.md is a new file in this commit whose line 23 pins «полный enum `ProposalKind = flow_edit`; други

</details>

### 19. [P2] Решение, принятое пока SSE-сокет отключён, никогда не сверяется: реHydrate PENDING только upsert-ит, поэтому решённое предложение остаётся живой карточкой/баннером, чей Accept (принять) постоянно даёт 409

**Файл:** `frontend/src/domains/assistant/hooks/useAssistantProposalEvents.ts:34` · **Измерение:** proposals-pipeline · **Голоса:** 3 confirm / 0 refute

У шины нет replay (комментарий на строках 32-33 признаёт, что кадр, опубликованный в отключённом состоянии, 'is gone for good'), и обработчик реконнекта компенсирует это вызовом fetchPendingProposals — но тот только upsert-ит строки в статусе PENDING (proposalStore.upsertAssistantProposal, без удаления записей, отсутствующих в ответе, а markAssistantProposalDecided выполняется только при полученном кадре). Сценарий: две вкладки (или вкладка + flow editor). Стрим SSE вкладки A рвётся (цикл реконнекта существует именно потому, что такие сокеты routinely рвутся); вкладка B отклоняет (Decline) предложение в этот промежуток; вкладка A реконнектится, реhydrat-ит — отклонённая строка просто отсутствует в списке PENDING, поэтому стор вкладки A навсегда хранит статус PENDING. Чат-карточка и баннер во flow editor остаются открытыми; клик по Accept (принять) возвращает 409 (уже решено), что всплывает лишь как generic-тост 'decide failed', и карточка/баннер остаётся зависшей (Decline (отклонить) тоже даёт 409, хотя локально он хотя бы скрывает запись). Единственный случайный путь исправления — переключение тредов в окне чата (fetchProposals возвращает все статусы по conversation), чего вкладка, где открыт только flow editor, никогда не делает.

<details><summary>Голоса верификаторов</summary>

- **ПОДТВЕРЖДЕНО**: CONFIRMED, not refuted. The defect is real, reachable, and introduced by c3ebfc35. (1) Reconnect rehydrate in useAssistantProposalEvents.ts:34-36 (new file) is upsert-only — fetchPendingProposals(...).then(items => items.forEach(upsertAssistantPropos
- **ПОДТВЕРЖДЕНО**: CONFIRMED, not refuted. All cited code is new in c3ebfc35 (useAssistantProposalEvents.ts, proposalStore.ts, useConversationProposals.ts, useFlowEditProposal.ts, AssistantEventBus/Controller/ProposalService — new files; working tree identical to commi
- **ПОДТВЕРЖДЕНО**: CONFIRMED P2. The entire proposal SSE pipeline is new in c3ebfc35 (none of the involved files exist in parent a97fb7fd). Verified chain: (1) AssistantEventBus.publish (AssistantEventBus.java:35-50) fans out only to live per-user subscribers with no r

</details>

### 20. [P2] isValidDelta принимает endLine:0 (и нецелый endLine) при startLine:1, тогда как фронтендный parseFlowEditDelta их отвергает — валидное на бэкенде предложение становится мёртвой карточкой без превью, чей Accept — тихий no-op

**Файл:** `backend/src/main/java/ru/hgd/sdlc/application/assistant/service/AssistantProposalService.java:250` · **Измерение:** proposals-pipeline · **Голоса:** 3 confirm / 0 refute

positiveIntOrZero (строка 254) отображает 0 и нецелые JSON-числа в 0; при startLine=1 проверки `end >= startLine - 1` (0 >= 0) и `end <= baseLineCount` (0 <= N) проходят, поэтому блок `{"delta":{"startLine":1,"endLine":0,...}}` (или endLine:1.0) персистится как PENDING и вырезается из ответа. parseFlowEditDelta референсного клиента (frontend/src/domains/assistant/model/proposalStore.ts:96,103-106) требует, чтобы endLine был целым >= 1, поэтому flowEditPayloadOf возвращает null: memo record в useFlowEditProposal пропускает предложение — ни превью черновика, ни баннера, ни предупреждения об устаревшей базе (baseline) — при этом чат-карточка всё равно рендерится. Клик по Accept (принять) записывает ACCEPTED, и ничего нигде не применяется (payload предложения больше недоступен: решённые предложения исчезают из обоих списковых путей). Два валидатора задумывались как один контракт ('дельта, которая не может быть применена, должна читаться как malformed, а не как мёртвая PENDING-карточка', строки 231-232) — этот класс входных данных проскакивает через гейт бэкенда и умирает на клиенте.

<details><summary>Голоса верификаторов</summary>

- **ПОДТВЕРЖДЕНО**: CONFIRMED, not refuted. Both validators were added by c3ebfc35 and they disagree on endLine:0 / fractional endLine with startLine:1. (1) Backend AssistantProposalService.isValidDelta (new file): positiveIntOrZero (lines 254-255) maps IntNode(0) and a
- **ПОДТВЕРЖДЕНО**: CONFIRMED. (1) Real: AssistantProposalService.isValidDelta (new file in c3ebfc35) accepts delta {startLine:1, endLine:0} — positiveIntOrZero (line 254) coerces 0 to 0, then `end >= startLine-1` (0>=0), `end <= baseLineCount` (0<=N) and `startLine <= 
- **ПОДТВЕРЖДЕНО**: CONFIRMED. (1) Introduced by this commit: AssistantProposalService.java and proposalStore.ts are both new files in c3ebfc35 — both validators are this commit's code. (2) Divergence verified: positiveIntOrZero (AssistantProposalService.java:254-255) m

</details>

### 21. [P2] На прерванном/ошибочном ходе терминальный flush вырезает валидные блоки предложений из живого отображения, тогда как saveAgentReply(errorFlag=true) персистит их сырыми — контент, скрытый во время стрима, после перезагрузки возвращается как сырой ```assistant-proposal JSON

**Файл:** `backend/src/main/java/ru/hgd/sdlc/application/assistant/service/AssistantStreamHandler.java:392` · **Измерение:** proposals-pipeline · **Голоса:** 3 confirm / 0 refute

Комментарий flushHoldback утверждает 'Same order as the persist path (redact → strip) so the flushed text matches the stored row', и на пути успеха это выполняется (saveAgentReply вырезает через extractAndCreate). На catch-пути — нет: emitHeldTailQuiet (строка 408) всё равно прогоняет stripValidBlocks по удержанному хвосту, поэтому полностью полученный валидный блок предложения подавляется в том, что видит клиент — но persistOnce вызывает chatService.saveAgentReply(..., errorFlag=true), а AssistantChatService.saveAgentReply на строке 268 пропускает extractAndCreate для ходов с errorFlag, сохраняя сырой fenced-блок инлайн рядом с INTERRUPTED_NOTE/заметкой об ошибке. Сценарий: агент эмитит полный assistant-proposal блок, затем последующая запись чанка падает (дисконнект клиента) или ход ACP завершается ошибкой — пользователь, смотрящий стрим, никогда не видит блок, и карточка не создаётся; после перезагрузки страницы история сообщений показывает сырой ```assistant-proposal JSON fence. Отображаемый текст и сохранённая строка расходятся ровно там, где комментарий обещает совпадение; надо либо делать extract на неошибочных частичных данных, либо не вырезать на ошибочном пути.

<details><summary>Голоса верификаторов</summary>

- **ПОДТВЕРЖДЕНО**: CONFIRMED (P2). Both sides of the divergence are new in c3ebfc35. (a) Persist: AssistantChatService.saveAgentReply line 268 `if (!errorFlag)` (guard added by this commit) skips stripAndCreateProposals, so an errorFlag=true row stores the raw ```assis
- **ПОДТВЕРЖДЕНО**: CONFIRMED (with one sub-scenario correction). The divergence is real, introduced by c3ebfc35, and reachable.

Code chain, all read in the repo:
1. During streaming, proposalGate (AssistantStreamHandler.java:437-443, added by this commit) holds everyt
- **ПОДТВЕРЖДЕНО**: CONFIRMED (P2), with one scenario caveat. On a non-client-gone turn error the displayed stream and the persisted row diverge exactly where the new comment at AssistantStreamHandler.java:391 promises they match. Chain, all added by c3ebfc35: (1) propo

</details>

### 22. [P2] Fire-and-forget async эффекта apply не отменяется — Decline (локальный клик или SSE DECLINED), случившийся во время await beginEditDraft, всё равно импортирует yaml предложения после, оставляя отклонённый черновик без баннера и без baseline для восстановления

**Файл:** `frontend/src/domains/flow-editor/editor/hooks/useFlowEditProposal.ts:146` · **Измерение:** proposals-pipeline · **Голоса:** 3 confirm / 0 refute

Тело эффекта (строки 107-154) ожидает e.beginEditDraft() и затем безусловно переходит к `editorRef.current.importFlowYaml(proposed)` и markApplied(p.id), без отмены при изменении record посреди полёта. Два достижимых интерлива: (a) пользователь кликает Decline (отклонить) на баннере (кнопка не задизейблена, в отличие от Accept) пока beginEditDraft in flight — decline() выполняет discardPreview (enteredEditRef уже true, выставлен на строке 137 до await, поэтому он cancelEdits и зануляет preProposalYamlRef) и скрывает record; ожидающий async затем возобновляется и импортирует yaml предложения поверх откаченного редактора, оставляя черновик с предложением, которое пользователь явно отклонил, без баннера (record скрыт) и без baseline для восстановления. (b) То же окно против межвкладочного решения: кадр PROPOSAL_DECIDED переводит record в DECLINED, эффект перезапускается и заходит в ветку DECLINED — appliedIdRef ещё не выставлен, поэтому discardPreview пропускается и выполняется только dismiss — после чего in-flight async всё равно применяет yaml. Охраняйте async (abort-флаг, сбрасываемый на каждый record, или проверка recordRef/appliedIdRef после каждого await перед импортом).

<details><summary>Голоса верификаторов</summary>

- **ПОДТВЕРЖДЕНО**: CONFIRMED (introduced by this commit — useFlowEditProposal.ts is a new file in c3ebfc35; not among the 7 previously fixed delta findings). The apply effect's async IIFE (useFlowEditProposal.ts:107-154) awaits e.beginEditDraft() and then unconditional
- **ПОДТВЕРЖДЕНО**: CONFIRMED. useFlowEditProposal.ts is entirely new in c3ebfc35, and its apply effect (lines 107-154) is a fire-and-forget async with no cancellation: the effect has no cleanup, and after `await e.beginEditDraft()` (line 139) it unconditionally runs `e
- **ПОДТВЕРЖДЕНО**: CONFIRMED, not refuted. (1) Introduced by this commit: useFlowEditProposal.ts is entirely new in c3ebfc35 (+199 lines, no prior history). (2) Real async window: line 139 `await e.beginEditDraft()` → useFlowVersions.ts:229 `await handleVersionSelect` 

</details>

### 23. [P2] stderr процесса агента поднят с DEBUG до INFO: несанитизированный вывод агента (команда запуска/env/пути workspace) теперь персистится в продакшен-логах

**Файл:** `backend/src/main/java/ru/hgd/sdlc/adapters/plugin/agent/acp/AcpJsonRpcClient.java:161` · **Измерение:** security · **Голоса:** 3 confirm / 0 refute

Этот коммит заменил stderr-насос ACP с `log.debug("[acp stderr] {}", line)` на `log.info(...)` (AcpJsonRpcClient.java:161), без какой-либо санитизации строки. Каждый агент (claude/qwen/gigacode, запускаемый через `bash -lc <command>` в per-session temp workspace, AssistantAcpSessionStore.createSession строки 261-269) пишет в stderr содержимое, которое может включать: резолвнутую командную строку запуска (в настройках оператора могут быть креды в `getRuntimeAgentLaunchCommand`), crash stack traces, эхом выводящие значения окружения (путь env-rollback при spawn намеренно наследует полное окружение), CLI-баннеры с именами моделей/URL и пути workspace. До этого коммита эти строки были невидимы на дефолтном уровне логирования; теперь они пишутся в logs/app.log (application.yml logging.file.name) на INFO при каждом ходе/ране ассистента. Это противоречит собственному hardening-замыслу коммита: каждый другой тронутый им канал вывода агента (персистимые сообщения, NODE_LOG, page_data fences, SSE proposal events) прогоняется через SecretRedactor. Сценарий отказа: пользователь выполняет ход, CLI агента падает и печатает свой вызов/env (например, `...CLAUDE_API_KEY=...: command failed`) в stderr → секрет несанитизированным попадает в персистентный info-лог, читаемый любым, у кого есть доступ к логам. Достижимо: stderr-reader работает всё время жизни каждого запущенного процесса агента.

<details><summary>Голоса верификаторов</summary>

- **ПОДТВЕРЖДЕНО**: Confirmed. The commit's only change to backend/src/main/java/ru/hgd/sdlc/adapters/plugin/agent/acp/AcpJsonRpcClient.java is the hunk raising drainStderr() from log.debug to log.info (line 161), logging each raw stderr line with no SecretRedactor. The
- **ПОДТВЕРЖДЕНО**: CONFIRMED. (1) Introduced by this commit: git show c3ebfc35 -- AcpJsonRpcClient.java has exactly one hunk — `log.debug("[acp stderr] {}", line)` → `log.info(...)` at line 161, with the raw line passed unredacted (no SecretRedactor usage in the file).
- **ПОДТВЕРЖДЕНО**: CONFIRMED. (1) Introduced by this commit: the only hunk c3ebfc35 makes to AcpJsonRpcClient.java is `log.debug("[acp stderr] {}", line)` → `log.info(...)` (current line 161); the line is logged raw from process.getErrorStream() with no redaction. (2) 

</details>

### 24. [P2] Перепайпинг пагинации LC-3, потребление modelPickRef и детекция полу-стрима в useAssistantThreads имеют нулевое тестовое покрытие

**Файл:** `frontend/src/domains/assistant/hooks/useAssistantThreads.ts:341` · **Измерение:** tests-quality · **Голоса:** 2 confirm / 1 refute

Коммит перепаял семантику send()/loadMoreMessages(): backward-курсор сообщений теперь выживает send (messageCursorsRef.set(k,null) и setHasMoreMessages(false) убраны из finally-блока), modelPickRef.current.delete(k) потребляет выбор модели per-conversation в finally (строка 356, контракт 'self-heal'), и новая ветка `if (!controller.signal.aborted && !finished)` (строка 341) показывает streamFailed и убирает пустой placeholder. Единственные добавленные смежные тесты — на извлеченный чистый хелпер prependOlderMessages (messages.test.ts); ни один тестовый файл в репо не ссылается на useAssistantThreads (проверено grep). Конкретные регрессии, при которых все 626 vitest-тестов остаются зелёными: (a) merge/revert, возвращающий старый сброс курсора в finally у send, скрывает кнопку 'Load more' и делает старую историю недоступной для загрузки после каждого отправленного сообщения (loadMoreMessages на строке 515 ранний return при !hasMoreMessages) до перевыбора conversation; (b) удаление/перемещение delete у modelPickRef заставляет эффект на строке 130 применить устаревший выбор при следующем переключении conversation, отправляя неправильную модель для следующего хода.

<details><summary>Голоса верификаторов</summary>

- **ОПРОВЕРГНУТО**: The finding's factual basis is accurate (verified: commit c3ebfc35 did rewire send()'s finally — removed messageCursorsRef.set(k,null)/setHasMoreMessages(false), added modelPickRef.current.delete(k) at useAssistantThreads.ts:356 — added the half-stre
- **ПОДТВЕРЖДЕНО**: CONFIRMED (refuted=false). All factual claims verified against commit c3ebfc35 hunks and current code: (1) send() finally dropped messageCursorsRef.set(k,null) + setHasMoreMessages(false) and added modelPickRef.current.delete(k) (useAssistantThreads.
- **ПОДТВЕРЖДЕНО**: CONFIRMED (tests-quality gap, introduced by c3ebfc35). Verified against the commit hunks and current code: (1) send()'s finally block in frontend/src/domains/assistant/hooks/useAssistantThreads.ts was rewired by this commit — messageCursorsRef.set(k,

</details>

### 25. [P2] У нового эндпоинта chat-models нет теста, фиксирующего его URL ни на одной из сторон соединения

**Файл:** `frontend/src/domains/assistant/api/assistantApi.ts:266` · **Измерение:** tests-quality · **Голоса:** 3 confirm / 0 refute

Новый GET /api/assistant/conversations/{id}/chat/models проверяется только в AssistantControllerTest через прямой вызов controller.chatModels(...) (в обход маршрутизации Spring MVC), а путь, собираемый во frontend в fetchAssistantChatModels (assistantApi.ts, строка 266), не упоминается ни в одном тесте (grep по backend/src/test и frontend/src находит URL только в продакшн-коде). Все остальные ассистентские эндпоинты, добавленные в этом коммите, получили покрытие через MockMvc (AssistantProposalControllerTest ходит по /api/assistant/proposals/* через MockMvc), а chat/models — нет. Сценарий отказа: опечатка в маршруте в @GetMapping в AssistantController.java строка 191 или расхождение пути в assistantApi.ts уходит в продакшн при полностью зелёном бэкенд-наборе и 626 зелёных frontend-тестах; в продакшне fetch получает 404, catch в useAssistantThreads.ts строка 135 выставляет modelsReady(true) с пустым списком, и селектор моделей чата навсегда показывает подсказку «нет моделей» — вся фича селектора мертва без единого красного теста.

<details><summary>Голоса верификаторов</summary>

- **ПОДТВЕРЖДЕНО**: CONFIRMED. (1) Coverage gap is real: repo-wide grep for the assistant chat/models URL finds it only in production code (AssistantController.java:191 @GetMapping("/conversations/{id}/chat/models") under @RequestMapping("/api/assistant"); assistantApi.
- **ПОДТВЕРЖДЕНО**: CONFIRMED (P2, test-coverage gap on code added by c3ebfc35). Every factual claim verified: (1) Backend — the new GET /api/assistant/conversations/{id}/chat/models (@GetMapping at AssistantController.java:191) is exercised only by AssistantControllerT
- **ПОДТВЕРЖДЕНО**: Confirmed. The chat-models endpoint added by c3ebfc35 has no test pinning its URL on either side. Backend: @GetMapping("/conversations/{id}/chat/models") (AssistantController.java:191, new in this commit) is exercised only by AssistantControllerTest:

</details>

### 26. [P2] chatSyncLiveReplyIsRedactedBeforeReturningToClient — почти тавтология: мок выполняет то самое редактирование, которое тест проверяет

**Файл:** `backend/src/test/java/ru/hgd/sdlc/assistant/AssistantControllerTest.java:373` · **Измерение:** tests-quality · **Голоса:** 3 confirm / 0 refute

Тест заглушает `when(chatService.saveAgentReply(any(), anyString(), any())).thenAnswer(inv -> SecretRedactor.redact(inv.getArgument(1)))` и затем проверяет, что response.reply() содержит [REDACTED:auth_header] — то есть проверяет вывод собственного стаба, а не поведение контроллера или сервиса. Его javadoc утверждает, что он фиксирует «SEC-3 + F12 на синхронном фолбэке: живой ответ — РОВНО сохранённый текст — редактированный и очищенный», но продакшн-регрессия, из-за которой реальный saveAgentReply перестаёт делать redaction (или перестаёт вырезать блоки предложения — мок делает redaction, но ничего не вырезает, так что F12 здесь вообще не задействован), оставляет тест зелёным; поймать её смог бы только AssistantChatServiceTest.saveAgentReplyRedactsSecretsBeforeSave. Единственное свойство, которое он действительно фиксирует — что контроллер возвращает результат saveAgentReply, а не сырой ответ адаптера — уже зафиксировано побайтово соседним chatSyncLiveReplyReturnsPersistedTextAsDisplayed (строка 385). Итоговый эффект: вводящий в заблуждение зелёный маркер на сценарии с security-маркировкой, без какой-либо дополнительной регрессионной защиты.

<details><summary>Голоса верификаторов</summary>

- **ПОДТВЕРЖДЕНО**: CONFIRMED (P2, tests-quality). The test chatSyncLiveReplyIsRedactedBeforeReturningToClient (AssistantControllerTest.java:368-381, added wholesale by commit c3ebfc35) stubs the exact overload the controller calls — chatService.saveAgentReply(id, reply
- **ПОДТВЕРЖДЕНО**: CONFIRMED (P2, tests-quality). Verified against c3ebfc35 and current tree: (1) Introduced-by-commit — the whole test `chatSyncLiveReplyIsRedactedBeforeReturningToClient` (AssistantControllerTest.java:361-381) plus its sibling are a purely added hunk
- **ПОДТВЕРЖДЕНО**: CONFIRMED (P2, tests-quality). The test at backend/src/test/java/ru/hgd/sdlc/assistant/AssistantControllerTest.java:368-381 (added in commit c3ebfc35, hunk @@ -343,11 +358,90 @@) stubs the mocked chatService.saveAgentReply with `thenAnswer(inv -> Sec

</details>

## Отклонённые находки (refuted большинством голосов)

- [P1] (model-selector) applyModel blocks forever on an unbounded, uncancellable session/set_model — wedges the turn thread and permanently holds the per-user turn permit — `backend/src/main/java/ru/hgd/sdlc/adapters/plugin/assistant/AssistantAcpSessionStore.java`
- [P2] (architecture) Dead public-barrel export: parseSseFrame re-exported from @shared/index with zero consumers — `frontend/src/shared/index.ts`
- [P2] (tests-quality) parseFlowEditDelta (the wire parser for the new delta proposal variant) is never exercised by any test — `frontend/src/domains/assistant/model/proposalStore.ts`
