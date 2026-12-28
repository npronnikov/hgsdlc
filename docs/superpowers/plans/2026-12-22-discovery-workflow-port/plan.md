# План реализации

## Краткое резюме

Переносим Discovery Workflow 2.0 и визуальное ревью HTML из `151-discovery-workflow` в отдельную ветку от `master` за семь этапов. Основную продуктовую функциональность реализуем через существующие Git review, Gate Review и Worker API. Главный риск — упростить контур исполнения при сохранении визуальных комментариев, безопасности, обратной совместимости и сквозного процесса PO.

Требования и критерии приёмки описаны в [запросе на перенос](prompt.md).

## Архитектурные решения

- **Источник файлов** — обычный проектный checkout или штатный Run-артефакт. Существующая Git review модель фиксирует источник проектных изменений. Визуальное обсуждение привязывается к конкретному исходному HTML по пути, ревизии и SHA-256 содержимого.
- **Хранение обсуждения** — `gate_review_comments` с существующими полями источника и одним `visual_context_json`. Обычные ответы, receipts, версии обсуждения и очистка Run переиспользуются.
- **Проверка контекста** — существующий `/review-comments/context` и owner-routed `confirm-gate-context`. Worker получает источник тем же способом, который используется в gate diff/file API, и подтверждает его содержание и визуальный якорь. Control Plane использует это подтверждение в действующем контуре сохранения обсуждения.
- **Предпросмотр** — существующий `CodeChangesWorkbench` и `FilePreview` плюс изолированный HTML renderer. Загрузка ресурсов проходит через действующий адаптер источника данных. Визуальный режим доступен обычному Flow.
- **Исполнение** — `selected_message_ids`, `expected_discussion_version` и стандартный `rework_instruction`. Агент выполняет доработку проектных файлов. Штатный gate и Run публикуют результат.
- **Совместимость** — перенос начинается с `master`. Перед изменением миграций и исключением контракта 1.0 определяется фактическое состояние применённых миграций, сохранённых Run и опубликованного каталога. Требования к автоматическим точным правкам рассматриваются отдельно от визуальных комментариев.

## Шаги реализации

### Шаг 1 — Исходная база и источники переноса (low)

**Цель**

Подготовить чистый checkout актуального `master`, сохранить доступ к текущей реализации и согласовать фактическую границу переноса.

**Файлы и источники**

- `151-discovery-workflow` (на момент анализа `d4f779040`, три коммита поверх `fe85b358f`) — реализация, спеки, тесты и история приёмки 1.0.
- Рабочее дерево исходной ветки — версии каталога `2.0`, дополнительные изменения HTML Preview проектных файлов, тест `WorkspaceHtmlPreview.test.tsx`, E2E fixture `project-html-review.yaml`.
- `openspec/specs/{human-approval-role-review,gate-review-comments,team-role-review-access,run-without-remote-publication,run-retention-purge}/spec.md` — действующие контракты `master`.

**Детали реализации**

- Зафиксировать commit ID базы, состояние исходного дерева и перечень относящихся к задаче tracked/untracked файлов. Для незакоммиченных изменений сохранить доступную копию нужных файлов или точный patch в рабочей директории переноса.
- Создать новую ветку, например `codex/discovery-workflow-port`, в изолированном worktree от актуального `master`. Исходную ветку и её локальные изменения использовать для чтения.
- Прочитать исходные требования, проверить актуальность JSON-контракта комментариев и наличие действующих Flow 1.0. Зафиксировать принятые решения по историческим данным и объёму точных правок.
- Использовать существующие локальные CodeGraph-индексы согласно `AGENTS.md` для проверки путей вызова и затрагиваемых тестов. Выполнить базовые проверки проекта и зафиксировать известные падения до переноса.

**Зависит от** — нет.

**Проверка**

- Новый worktree начинается с выбранного commit `master` и доступен для автономной разработки.
- Все необходимые файлы 2.0 доступны, исходное рабочее дерево сохранено.
- Сведения о миграции и контрактах 1.0 записаны с указанием источника. Установлена граница совместимости.

### Шаг 2 — Модель визуального комментария и схема БД (medium)

**Цель**

Добавить визуальную привязку в уже существующую модель обсуждения с сохранением старых форматов.

**Файлы**

- `backend/database-schema/src/main/resources/db/changelog/165-visual-gate-review-comments.sql` и `db.changelog-master.yaml` — использовать миграцию из исходной ветки как основу. В случае уже применённого changeset добавить следующий номер миграции.
- `backend/modules/orchestration/src/main/java/ru/hgd/sdlc/domain/execution/GateReviewCommentEntity.java` — сохранить `visualContextJson` и корректное определение `contextType`.
- В том же модуле `application/execution/command/CreateGateReviewCommentCommand.java`, `application/execution/result/VisualReviewContext.java`, `application/execution/result/GateReviewCommentResult.java` — дополнительный optional context и его типизированная серверная модель.
- `application/execution/service/GateReviewCommentResultAssembler.java` — чтение JSON и проекция с учётом старой формы.
- Тесты `backend/standalone/src/test/java/ru/hgd/sdlc/adapters/persistence/execution/GateReviewPersistenceTest.java`, `runtime/GateVisualReviewMigrationH2Test.java`, `runtime/GateVisualReviewMigrationPostgresTest.java`, `application/execution/service/GateReviewCommentResultAssemblerTest.java`, `backend/standalone/build.gradle.kts` — перенос необходимых тестов миграции и проекции.

**Детали реализации**

Выбрать минимальный JSON-контракт на основе уже существующего `VisualReviewContext`. Например, визуальный комментарий к проектному файлу сохраняет `repository_alias`, `file_path`, `diff_side`, `base_sha`, `head_sha` в общих колонках, а визуальную привязку в JSON.

```json
{
  "file_sha256": "<SHA-256 фактического HTML>",
  "element_id": "request-title",
  "point": { "x": 0.4, "y": 0.6 },
  "viewport": { "width": 1440, "height": 900 },
  "quote": "Заявки на закупку"
}
```

Для произвольного HTML элемент может идентифицироваться дополнительным ограниченным селектором, рассчитанным по проверенному содержимому. Для зарегистрированного Run-артефакта сохраняются штатные поля artifact context. Точную схему и форму API определить после проверки исторических записей ветки 1.0.

- CHECK constraint различает `GENERAL`, `CODE`, `RUN_ARTIFACT`, `VISUAL`. У `VISUAL` допустим ровно один источник (Git или Run-артефакт) и обязательный JSON. Текстовая привязка по строкам для `VISUAL` необязательна. Сохраняются существующие обязательные поля остальных контекстов.
- В сериализации добавленных optional полей сохранить старые формы команд и receipts. Проверить `receiptPayload()` и `getContextType()` для исторических данных.
- В проекции визуального контекста сохранять подтверждённые сервером значения. Клиентские поля проходят валидацию и сверку на следующем этапе.

**Зависит от** — шаг 1.

**Проверка**

- H2 и PostgreSQL выполняют миграцию на существующей схеме. Старые строки, ограничения и receipts сохраняют контракт.
- Сохраняются и читаются визуальные контексты проектных и Run-файлов. Смешанный или неполный контекст отклоняется.
- Миграция применима к чистому `master` и к согласованному сценарию перехода с 1.0.

### Шаг 3 — Подтверждение контекста, API и сохранение комментария (high)

**Цель**

Научить существующий механизм Gate Review подтверждать и принимать визуальное замечание к конкретной версии HTML-файла.

**Файлы**

- `backend/modules/orchestration/execution/src/main/java/ru/hgd/sdlc/application/execution/service/LocalGateReviewCommentContext.java` — добавить ограниченную проверку визуального якоря для существующих Git и Run-источников.
- `backend/modules/orchestration/src/main/java/ru/hgd/sdlc/application/execution/support/GateReviewCommentContextSnapshot.java` — расширить binding и подтверждение optional визуальным контекстом.
- В том же модуле `application/execution/service/GateReviewCommentService.java` — сохранить `VISUAL`, использовать существующие права и receipts. При необходимости адаптировать интерфейс `application/execution/port/out/GateReviewCommentContext.java`.
- `backend/control-plane/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/{GateReviewController,GateReviewRestMapper}.java` — optional `visual_context` в действующих REST-командах и ответах.
- `backend/worker/src/main/java/ru/hgd/sdlc/adapters/internal/worker/WorkerGateContextController.java` и `backend/control-plane/src/main/java/ru/hgd/sdlc/adapters/internal/worker/WorkerHttpClient.java` — проверить прохождение контекста по существующему owner-routing.
- `backend/modules/orchestration/src/main/java/ru/hgd/sdlc/application/execution/GateTxService.java` — использовать существующую фиксацию контекста под блокировкой гейта. Точечно расширить защиту от устаревшего подтверждения, если это потребуется при смене байтов.
- Тесты `GateReviewCommentServiceTest`, `GateReviewControllerTest`, `WorkerOwnerReadRoutingTest`, `WorkerGateContextControllerTest`, `GateReviewConcurrencyTest` — расширить проверками визуального контекста.

**Детали реализации**

- Расширить существующий `/review-comments/context` для visual selection. `LocalGateReviewCommentContext` уже получает Git diff через `GitReviewService.buildGateDiff`, сравнивает alias, path и base/head SHA, использует `RunArtifactSourceReader` для Run-контекста. Применить тот же контур к визуальному якорю.
- Вычислить SHA-256 из фактического содержимого источника, включая незакоммиченные изменения. Проверить размер и возможность чтения файла, корректность HTML, уникальность `data-design-id` или согласованного селектора, координаты `[0, 1]`, допустимые размеры viewport и подтверждённую цитату. Для разбора HTML можно перенести узкую часть JSoup-логики `DesignReviewMarkup` из исходной ветки.
- Связать подтверждение с Gate, Run, пользователем, источником, SHA-256 и якорем. Сохранение проверяет состояние гейта, права и соответствие подтверждения. Учесть окно между Worker confirmation и созданием комментария, в том числе запись изменённых байтов и потерю владения workspace.
- Обычные комментарии проходят прежний путь. Визуальные замечания используют текущий `client_request_id`, тот же механизм идемпотентности и тот же список обсуждений. Успешный replay возвращает ранее созданную запись при изменившихся данных. Новый запрос с устаревшим контекстом получает конфликт.
- Использовать существующий `OperationGateway` и принятый порядок блокировок. Если нужен дополнительный preflight для визуального контекста, перенести только требуемое изменение из `OwnedGateAdmission.acceptDiscussionMessage`.

**Зависит от** — шаг 2.

**Проверка**

- Создание и чтение визуального комментария к проектному HTML и Run-артефакту, ответ и повторная отправка с тем же receipt.
- Отказы для чужого репозитория/Run/гейта, изменённого HTML, несовпадающей версии, отсутствующего/неоднозначного элемента, некорректной точки, нарушения прав, закрытого гейта и неверного Worker.
- Тест существующего API на старых payload и receipts. Проверить маршрутизацию в standalone и split runtime.

### Шаг 4 — Rework и жизненный цикл обсуждений (medium)

**Цель**

Включить визуальные замечания в штатную обработку выбранных сообщений и сохранить историческую привязку.

**Файлы**

- `backend/modules/orchestration/src/main/java/ru/hgd/sdlc/application/execution/support/GateReviewInstructionBuilder.java` — формат VISUAL для проектного файла и Run-артефакта.
- В том же модуле `application/execution/service/GateReworkInstructionService.java`, `application/execution/support/GateReviewDiscussionSnapshot.java` и `GateDecisionPolicyService.java` — проверить выбор, заморозку, версии обсуждения и существующее правило Rework Keep для замечаний к файлам.
- `backend/standalone/src/test/java/ru/hgd/sdlc/application/execution/support/GateReviewInstructionBuilderTest.java`, `application/execution/service/{GateReworkInstructionServiceTest,GateReviewFinalizationTest}.java`, `adapters/rest/runtime/ReworkCommentInclusionContractTest.java` — покрыть выбранные визуальные корни и ответы в разных фазах ревью.
- Существующие тесты Run retention/purge — добавить проверку удаления `VISUAL` через уже существующее удаление `gate_review_comments`.

**Детали реализации**

- Формировать `rework_instruction` из выбранных сообщений существующим `GateReviewInstructionBuilder`. Добавить к контексту файл, ревизию/контрольную сумму, якорь, цитату и точку. Авторство и независимый контекст предыдущих решений остаются в стандартном формате.
- Перенести проверки выбора визуального корня или отдельного ответа, сохраняя исходную привязку ветки обсуждения. Стандартная проверка `expected_discussion_version` и заморозка выбранных сообщений применяются к `VISUAL`.
- Обычная семантика target node, Keep, Reset и Retry определяется текущим контрактом `master`. Затрагивать core lifecycle следует только при конкретном подтверждённом дефекте. В базовом объёме агент получает инструкцию и дорабатывает файлы штатной попытки.
- Существующие Gate commands, Git-фиксация, takeover и системные решения остаются единым контуром для всех типов комментариев. Обсуждение предыдущего гейта сохраняется независимо от следующей попытки.

**Зависит от** — шаг 3.

**Проверка**

- В Rework присутствуют только выбранные сообщения и их необходимый контекст. Неотмеченные замечания отсутствуют.
- Direct Rework, review-cycle unanimous и final assignee decision используют согласованный snapshot обсуждения. Retry принятой команды сохраняет идемпотентность.
- После новой попытки прежний Gate и его визуальные комментарии читаются. Полный purge удаляет их штатно.

### Шаг 5 — HTML Preview и комментарии во frontend (high)

**Цель**

Перенести защищённый HTML-просмотрщик и интегрировать визуальные комментарии с общим существующим workbench.

**Файлы**

- `frontend/src/domains/runtime/code/ui/{CodeChangesWorkbench,FileEditorPane,FilePreview}.tsx` — подключить HTML как тип preview к текущему адаптеру данных.
- Доноры `frontend/src/domains/runtime/code/model/{designReviewMarkup,designReviewBridge,designReview}.ts` и `ui/DesignReviewWorkbench.tsx`, включая локальные изменения режима repository workspace. Выделить обязательные parts renderer, resource loading, navigation, viewport и anchors.
- `frontend/src/domains/runtime/code/model/types.ts` — проверить `DataSourceAdapter.loadFile`, `loadRaw`, `loadDiff`, `CodeRevisionMetadata` и форму контекста визуального выбора.
- `frontend/src/domains/runtime/gate/{api/gateApi.ts,model/commentTypes.ts,model/reworkComments.ts,hooks/useGateReviewComments.ts,hooks/useGateReview.ts,ui/GatePanel.tsx}` и существующие компоненты обсуждений — подключить `VISUAL` к общим selection, draft, submit, reply, retry, focus и Rework.
- `frontend/src/domains/project/pipeline/{api/pipelineApi.ts,hooks/useProductPipelineDerived.ts,ui/RunStage.tsx}`, `frontend/src/domains/runtime/{human-gate/ui/HumanGatePage.tsx,inbox/ui/GatesInboxPage.tsx}`, `frontend/src/shared/lib/runRoutes.ts`, `frontend/src/app/shell/AppShell.tsx` — перенести доступ к общему Human Approval и разрешённые маршруты возврата. Использовать обычный Human Approval и Git changes для 2.0.
- `frontend/package.json`, `package-lock.json`, `frontend/src/shared/i18n/locales/{ru,en}.json`, существующие стили — перенести только используемые зависимости и строки.

**Детали реализации**

- В preview выбирать источник из текущего workbench. Проверить `loadRaw` в gate adapter, учесть его опциональность, при необходимости подключить существующий Run raw endpoint с контекстными правами. Для ссылок и ресурсов разрешать нормализованные пути только в текущем одобренном источнике и репозитории. Обеспечить обработку локальных ресурсов вне списка изменённых файлов, когда они доступны через штатную политику чтения.
- Перенести непрозрачный sandbox, CSP, очистку markup и CSS, ограничения рекурсивных импортов, размера и количества ресурсов, проверку сообщений iframe. Загрузка и навигация инициируются host, а сообщения из чужого iframe игнорируются. При смене файла или Run отменять устаревшую загрузку, освобождать blob URL и исключать повторное использование прежних данных.
- При клике в Comment получить якорь, точку в координатах элемента, viewport и контекст исходного файла. Передавать это в существующий draft `useGateReviewComments` и обычную форму сохранения. Вычислять/передавать контрольную сумму именно исходного HTML, а сервер подтверждает её на Step 3.
- Переиспользовать список обсуждений и ответы. При выборе визуального замечания открыть правильный файл, восстановить viewport и подсветить точку при подтверждённой версии. Недоступный контекст отображается как исторический.
- Открывать полноэкранное согласование из Product Pipeline также для обычных Markdown/HTML проектных изменений. Доступ определяется штатными permissions. Сохранять Source/Diff, формы, существующие draft/replay и поведения обычных гейтов.

**Зависит от** — шаги 3–4. Базовый HTML renderer можно начать независимо после шага 1.

**Проверка**

- Перенести и адаптировать `designReviewMarkup.test.ts`, `WorkspaceHtmlPreview.test.tsx`, подходящие сценарии из `DesignReviewIntegration.test.tsx`, тесты iframe и обсуждений. Удалить из перенесённых тестов предпосылки, относящиеся исключительно к архитектуре 1.0, после сохранения их полезных сценариев.
- Расширить `RunStage.drafts.test.tsx`, `useProductPipelineDerived.permissions.test.tsx`, `runRoutes.test.ts`, `gatePanels.test.tsx` и `useGateReviewComments.staleSource.test.ts` проверками проектного HTML, прав, точек, смены файла, перезагрузки и конфликтов.
- Выполнить `npm test`, `npm run typecheck`, `npm run lint` из `frontend/`. Проверить паритет ru/en и существующий workbench.

### Шаг 6 — Каталог 2.0 и документация (medium)

**Цель**

Перенести упрощённые поставляемые сценарии Discovery, опирающиеся на обычные проектные изменения и Human Approval.

**Файлы**

- `docs/aidlc/flows/{product-design,product-design-pilot,project-design-system}/2.0/` — перенести из рабочего дерева исходной ветки.
- `docs/aidlc/skills/{design-system-authoring,html-product-prototype,product-design-handoff,product-requirements,project-design-context,visual-design-review}/2.0/` и `docs/aidlc/subagents/{design-system-reviewer,product-spec-reviewer}/2.0/` — перенести актуальные версии и все используемые metadata/reference/license-файлы. Проверить остальные зависимости по YAML.
- `backend/standalone/src/test/java/ru/hgd/sdlc/catalog/DesignCatalogPublicationTest.java` — адаптировать тест каталога к 2.0 и реально поставляемым версиям.
- `README.md`, `docs/user-guide/tutorials/product-design-review.md`, `docs/user-guide/flow-authoring/artifacts.md` и другие относящиеся к возможности документы — согласовать с итоговой реализацией.
- `openspec/specs/` — обновить применимые контракты Human Approval, gate-review-comments и role-review access. Остальные capabilities изменять согласно фактическому воздействию патча.

**Детали реализации**

- Проверить Flow YAML штатным parser/validator, FreeMarker и versioned dependencies Qwen. Проверить metadata и контрольные суммы всех изменённых файлов.
- Product Design формирует PRD и макеты в проекте, стабильно находит директорию фичи при Rework и переиспользует согласованный PRD. Project Design System формирует/обновляет систему в проекте. Обычные `on_approve` и publication mode управляют дальнейшим выполнением.
- В старом каталоге 1.0 есть дублирование скрипта `docs/aidlc/tools/publish-design-bundle.js` внутри Flow. Подготовить поставку 2.0 без этого специального этапа. Судьбу исходных версий определить по результату проверки совместимости на шаге 1.
- Уточнить в документации режимы публикации, автоматического согласования, local, исторических комментариев и обычного Rework. Внести фактические изменения в OpenSpec и провести валидацию.

**Зависит от** — шаги 4–5. Проверку каталога можно начать ранее.

**Проверка**

- Все поставляемые Flow проходят существующий валидатор и проверку разрешения зависимостей. Обе продуктовые роли используют штатные Launch Profiles.
- Каталожные тесты, `openspec validate --specs` и валидация change (если используется) успешны.
- Проверить учебный сценарий, ссылки и соответствие руководства реализованному поведению.

### Шаг 7 — Сквозная проверка и контроль итогового diff (high)

**Цель**

Доказать работоспособность целевого процесса и обоснованность каждого оставшегося изменения в новой ветке.

**Файлы**

- `testing/e2e/fixtures/flows/project-html-review.yaml` — перенести fixture из рабочего дерева и расширить визуальными комментариями.
- `testing/e2e/tests/gate-design-review.spec.ts` — выделить сценарии project HTML preview, visual anchors, comments, permissions, history, Rework и security. В исходной ветке этот файл включает также пакетный контракт 1.0, который нужно учитывать согласно границе совместимости.
- `testing/e2e/tests/product-design-catalog.spec.ts` и при необходимости `backend/standalone/src/e2e/java/ru/hgd/sdlc/adapters/plugin/agent/acp/ProductDesignStubFixture.java` — адаптировать реальные сквозные сценарии каталога к 2.0.
- `docs/superpowers/plans/2026-12-22-discovery-workflow-port/execution-journal.md` — результаты выполненных этапов, решения, доказательства тестов, оставшиеся ограничения.

**Детали реализации**

- Запустить изолированный E2E по `AGENTS.md` через `testing/e2e/scripts/run-local.sh`. Начать с нового focused test, затем проверить штатные Human Input, role review, Rework, takeover, Run-артефакты и полный E2E.
- Выполнить сквозные сценарии PO для обоих Flow, в том числе markdown approval, HTML approval, сохранение точки, ответ, выбор нескольких комментариев, Rework, новое согласование и Git-публикация. Проверить local mode и auto-skip со штатным системным авторством.
- Проверить в отдельном PostgreSQL owner-routing сценарии прохождение visual context через Control Plane и назначенный Worker. Проверить состояние после задержки ответа, переподключения и восстановления обсуждения.
- Прогнать детерминированные каталогные сценарии. Провести ограниченный Qwen pilot при наличии согласованного тестового проекта и настроек провайдера. Зафиксировать отдельно фактическую полноту AI-результата и качество генерируемого HTML.
- Просмотреть `git diff --stat master...HEAD`, `git diff --name-status master...HEAD` и изменения публичных контрактов. Каждое затронутое production-компонентом поведение должно следовать из R1–R6 или подтверждённой совместимости. Выделить самостоятельные исправления в соответствующие изменения.

**Зависит от** — шаги 1–6.

**Проверка**

- Backend из `backend/` — `./gradlew test`, `./gradlew :standalone:postgresMigrationTest`, проверка архитектуры и графа модулей. Использовать Java 21 и требуемые локальные настройки согласно `AGENTS.md`.
- Frontend из `frontend/` — `npm test`, `npm run typecheck`, `npm run lint`, `npm run build`.
- E2E — `npm run typecheck` из `testing/e2e/`, затем `testing/e2e/scripts/run-local.sh` из корня проекта.
- `git diff --check`, валидация OpenSpec, итоговое сравнение веток. Первичные падения и исправления фиксируются в журнале, focused rerun сохраняет контекст предыдущего прогона.

## Риски и способы их снижения

| Риск | Вероятность | Воздействие | Способ снижения |
| --- | --- | --- | --- |
| Визуальный комментарий ссылается на прежнее содержимое с тем же Git HEAD | high | high | Проверить SHA-256 фактического HTML и соответствие подтверждения при сохранении, показывать исторический контекст |
| Неполное или неверное подтверждение Worker | medium | high | Использовать штатный owner-routing, контекстные права и проверки владельца, Gate/Run/actor binding |
| HTML Preview раскрывает ресурсы вне репозитория или запускает сторонний код | medium | high | Сохранить изоляцию, CSP, безопасные пути, авторизованные file/raw endpoints и E2E с вредоносной разметкой |
| CHECK и receipt перестают принимать исторические данные | medium | high | Проверить статус 165, совместимые миграции, старую форму сериализации, legacy regression |
| Workflow 2.0 теряет доступ к согласованию из Product Pipeline | medium | high | Проверить Git HTML/Markdown без `design_review_bundle`, доступ и возврат PO |
| Действующий Flow 1.0 зависит от удаляемого контракта | medium | high | Инвентаризировать действующие версии и данные, сохранить требуемый переходный контракт или выполнить согласованный переход |
| Агент теряет директорию фичи при Rework | medium | medium | Проверить `feature_directory`, FreeMarker и fallback поиска, сквозной E2E с повторной попыткой |
| Изменение preview вызывает регрессию обычных форм и Source/Diff | medium | high | Оставить существующий workbench, проверить смешанные деревья, Human Input и другие типы файлов |

## Критические точки

- Шаг 1 — определить фактическую совместимость с опубликованными версиями 1.0 и применёнными изменениями БД. Точная механика правок текста/CSS составляет отдельное решение о продуктовых требованиях.
- Шаг 3 — доказать подлинность визуального контекста на назначенном Worker и корректность конкурентных сохранений, включая устаревший источник без смены Git HEAD.
- Шаг 5 — подтвердить защиту preview и возможность открыть обычный Human Approval с проектными файлами из Product Pipeline.
- Шаг 7 — проверить полный цикл реального использования 2.0 и регрессии остальной платформы.

## Итоговые критерии готовности

- [x] Ветка основана на актуальном `master`, исходная ветка и рабочее дерево сохранены.
- [x] Каталог Workflow 2.0 и зависимости валидны, PRD и макеты создаются в проектном checkout и проходят обычное согласование.
- [x] HTML Preview работает в обычном Human Approval, включая проектные файлы, локальные ресурсы, viewport, Source/Diff и навигацию.
- [x] Визуальные точки, комментарии, ответы, история, идемпотентность, owner-routing и право доступа работают, в том числе после перезагрузки.
- [x] Один `visual_context_json` используется в существующей модели обсуждений. Проверены старые данные и миграции H2/PostgreSQL.
- [x] Rework выбранных замечаний формирует штатный `rework_instruction`, последующая попытка и публикация сохраняют текущую семантику Run.
- [x] Проверено поведение обычных Flow, Human Input, role review, Source/Diff, Retry, Recovery и purge.
- [x] Backend, frontend, PostgreSQL, architecture, OpenSpec и изолированные браузерные проверки выполнены. Результаты и исключения документированы.
- [x] Итоговый diff относительно `master` проверен по требованиям R1–R6. Изменения, необходимые для совместимости с 1.0, обоснованы отдельно.
