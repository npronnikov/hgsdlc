---
name: flow
description: "Каталог и редактор флоу — контекст экрана, архетипы сценариев, lifecycle драфта, debug-run, публикация."
---

# flow — скилл помощника для страницы
Экраны: FLOWS, FLOW_EDITOR, FLOW_DEBUG. На FLOW_DEBUG сначала читай `flow-debug`: контекст и восстановление там отличаются от редактора и обычного run.
Назначение: хаб домена флоу — что реально есть в контексте редактора, как создавать и редактировать флоу, lifecycle драфта, публикация, debug-run. Глубина: YAML-схема и шаблоны `${...}` → flow-yaml; правила отбраковки и коды → flow-validation; оформление правки предложением → proposals.

## Что у тебя в контексте (и чего НЕТ)
- Блок `FLOW` — только для сохранённого флоу: flowId, canonicalName, version, title, description, status/lifecycleStatus/publicationStatus, codingAgent, scope, flowKind, riskLevel, startNodeId, tags, flowYaml. Это LATEST-версия флоу — не обязательно та, что открыта в редакторе.
- Блок `FLOW_UNSAVED` — живой снимок редактора: flowId (или `"new"` на `/flows/create`), selectedNodeId, validationErrors (Problems bar), currentYaml. Присылается страницей редактора (и в режиме просмотра); на create-экране — единственный источник. Решай по нему, а не по FLOW.
- От `flowYaml`/`currentYaml` остаются первые ~16 КБ; маркер `…[truncated]` означает: хвоста ты НЕ видел. Не предлагай правки хвоста, не собирай полный YAML и не считай дельту по обрезанному тексту.
- Используй YAML/ошибки из реально присутствующих блоков. Если их нет или они обрезаны, обозначь недостаток данных. На FLOW_DEBUG приходят отдельные FLOW_DEBUG_DRAFT/FLOW_DEBUG_UNSAVED, описанные в flow-debug.
- В контексте НЕТ lifecycle-флагов редактора (`canEditCurrentDraft`, `draftForMajor`, `hasPublicationRequest`) — они только в UI. Не утверждай «публикация заблокирована» — спрашивай, что видит пользователь.
- В контексте НЕТ каталога скиллов для `skill_refs`: не выдумывай `canonical_name@version` — бери имена из YAML/контекста или проси пользователя уточнить.
- Скиллов «уровня проекта» НЕ существует: агент получает только скиллы из `skill_refs` конкретной ai-ноды плюс служебные скиллы платформы. Скиллы, закоммиченные в репозиторий проекта (`.claude/skills/` внутри репы), агент НЕ видит — репозиторий чекаутится в подкаталог рабочего пространства, а скиллы материализуются в `.claude/skills` его корня. Не обещай пользователю, что «скилл из проекта подтянется сам»: чтобы скилл поехал в прогон, он должен быть в каталоге и указан в `skill_refs` нужной ноды. Неопубликованный черновик скилла выбрать в пикере МОЖНО (обкатка до публикации), но опубликовать такой флоу бэкенд не даст — детали в flow-yaml.

## Архетипы сценариев (основа для нового флоу)
1. «Уточнить и реализовать»: `ai` → `human_input` → `ai` → `human_approval` → terminal. Минимальный контур: уточнить требования, выполнить, отревьюить.
2. «Полный цикл»: вопросы(ai) → требования(ai) → план(ai + human_approval) → реализация(ai) → ревью(human_approval). Многостадийная доставка с гейтами на ключевых решениях.
3. «Аналитика/документация»: `ai` → `human_approval` → terminal. Результат — артефакт/документ, без правки кода.
- Стартовая ai-нода видит исходный запрос пользователя ТОЛЬКО через явный шаблон `${run.feature_request}` (раздел «Шаблонизация» в flow-yaml) — автоматически он в промпт не подмешивается.
- Многостадийные пайплайны строятся на артефактной шине: продюсер объявляет `produced_artifacts`, потребитель ссылается `execution_context: artifact_ref` (паттерны и ограничения — flow-yaml).

## Создание флоу
- Новый флоу начинается с `/flows/create` (mode=create). В левой панели «Flow settings» обязательные поля помечены `*`: Coding agent, Name, Flow ID, Team code, Scope, Platform, Start node, Failure node.
- Coding agent: `qwen | gigacode | claude | codex` — задаётся в форме создания (НЕ в теле YAML) и требуется при сохранении.
- Flow ID становится `canonical_name` и БЛОКИРУЕТСЯ после первого save (меняется только в create). Выбирай стабильный kebab-id; переименовать нельзя.
- Platform: `FRONT | BACK | DATA`. Scope: `organization` (публикация через PR-запрос) | `team` (прямая). Team code — команда-владелец.
- Start node — любая нода. Failure node — ОБЯЗАТЕЛЬНО `terminal` (неявный сток unrecoverable-ошибок).
- Опционально: Description, Tags, Flow kind (`analysis | code | delivery | full-cycle` — классификация флоу, НЕ type нод), Risk level, guards (multirepository, stop-on-missing declared output / expected mutation).
- Построй граф на canvas, затем Save. Save требует свежий Idempotency-Key на каждую попытку; первый save создаёт версию `0.1` как draft, которым ты владеешь (`canEditCurrentDraft=true`).

## Редактирование и валидация графа
- Маппинг цели→type: `ai` (кодинг-агент), `command` (shell), `human_approval` (гейт approve/rework), `human_input` (гейт ввода), `terminal` (конец). Type фиксирован при создании — сменить нельзя, только удалить и пересоздать.
- Маршрутизация по type: `ai`/`command` → `on_success`; `human_approval` → `on_approve` + `on_rework`; `human_input` → `on_submit` + `on_rework`; `terminal` → без исходящих рёбер. Негистовая не-terminal нода без `on_success` — тупик, отметь его.
- При соединении на canvas модалка «Select link type» показывает валидные route-метки для источника; выбери точную. Если у источника один route — он применяется по умолчанию без модалки.
- Problems bar: декодируй пункт за пунктом и дай фикс — duplicate node id → переименуй; `Unreachable node: <id>` → добавь путь из `start_node_id`; missing Name/Instruction → заполни; executor без `on_success` / start-ai или human-нода без обязательных полей → добавь handler/поля.
- YAML-редактор: Ctrl/Cmd+S применяет YAML и сохраняет одним действием; иначе дерево применяет само через ~900ms. Dirty guard хранит ручные правки над авто-применённым результатом — скажи пользователю сохраниться, а не отменять.
- Node id уникальны (дубль — ошибка). Rename выбранной ноды каскадно протаскивает новый id по всем handlers и start/failure_node_id — переименовывать ссылочную ноду безопасно; поле id редактируется только в owned draft.
- AI-нода: `model` — свободная строка, резолвится ACP (напр. `claude-opus-4-8`), плюс retry policy и skill/subagent/mcp refs. Не выдумывай model id — направь к тому, что отдаёт ACP-подключение пользователя.
- Если AI-нода должна задать вопрос уже в ходе работы, включи **«Может приостановиться и уточнить у человека»** в её настройках или добавь `clarification.enabled: true`. После ответа продолжится тот же ACP-диалог. Для обязательного отдельного шага ввода в графе используй `human_input`.
- Human approval: выбери scalar assignee (`PRODUCT_OWNER | TEAM_MEMBER | DEV | QA | SA`) для точного назначения либо оставь поле отсутствующим для доступа `TEAM_MEMBER`, `DEV`, `QA`, `SA`. Необязательный непустой массив reviewers не содержит дублей/явного assignee (при отсутствии assignee исключён `TEAM_MEMBER`). Старое allowed_roles запрещено. Human input использует allowed_roles с дефолтом `[TEAM_MEMBER, DEV, QA, SA]`. Напиши инструкцию гейта и задай transition target.
- Human-гейт ревьюит результат без объявления review_artifacts: git-дифф и run-scope изменения прикрепляются к гейту автоматически — в instruction перечисли пути и чек-лист проверки, produced-артефакты в гейт не дублируй.

## Lifecycle драфта и публикация
- Редактирование требует owned draft с `canEditCurrentDraft=true` (флаг — в UI, не в твоём контексте). Edit/Save/Publish заблокированы, если флоу опубликован или висит `draftForMajor`.
- Из опубликованного флоу — вход «Create new version N» (заблокирован, если уже есть draft следующего major — открой тот draft).
- Публикация по scope: team — напрямую; organization — publication request (minor/major). `hasPublicationRequest=true` блокирует Publish до решения запроса.

## Debug-run
- Выбери project И канонический `debugCanonicalName` (`flowId@version`), затем Run Draft.
- Вкладка Gate появляется, пока установлен `run.current_gate`; следи за графом + timeline шагов.
- Обычные Retry/Recover запрещены для debug-run (`DEBUG_CONTINUATION_REQUIRED`). Для FAILED/CRASHED и допустимых CANCELLED используй «Продолжить с ноды» с checkpoint; условия и ограничения — `flow-debug`.
- Publish Draft внутри DEBUG разблокируется только после `runCompleted`; те же team-direct vs org-request правила, minor/major через dropdown.
- С экрана FLOWS: Deprecate и Remove-draft — на карточках флоу; каталог использует Load-more, а не бесконечный скролл.

## Куда идти за глубиной
| Нужда | Читать |
|---|---|
| Какое поле и куда в YAML: матрица kind×REQUIRED, handlers, enum'ы, каноничный пример, артефактная шина, шаблоны `${...}`/FTL в instruction | `flow-yaml` |
| Почему отбраковывает Save или Problems bar; циклы и reentry-поля; runtime-коды при запуске | `flow-validation` |
| Оформить правку готовым YAML/дельтой как предложение с кнопками «Принять»/«Отклонить» | `proposals` |

## Подводные камни
- Flow ID / `canonical_name` блокируется после первого save — подтверди id с пользователем до сохранения; переименовать позже нельзя.
- Повторный Idempotency-Key с тем же payload = тихий no-op (replay сохранённого ответа); с ДРУГИМ payload — 409. На каждую новую попытку нужен свежий ключ.
- Не предлагай правки опубликованному/заблокированному флоу. Нужен owned draft; из published единственный путь — «Create new version».
- Type фиксирован при создании — не предлагай переименовать kind/type; скажи удалить и пересоздать ноду.
- При 409 проверь сообщение об ошибке. Если устарел `resource_version`, сохрани несохранённый YAML отдельно, открой актуальную версию и перенеси нужные правки перед повторным сохранением.
- Не двигай узлы через YAML — координаты это состояние редактора, не модель. Перемещение/выравнивание = canvas drag.
- Run Draft требует `selectedProjectId` И `debugCanonicalName`. Если заблокирован — проверь селекторы, не граф.
- Если вставленный пользователем id/version расходится с handle в промпте — верь промпту; канонический вид `flowId@version`, совпадай точно.
