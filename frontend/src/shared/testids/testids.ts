/**
 * TESTIDS — реестр data-testid, на которые опирается e2e-сюит (frontend/src/** + e2e/**).
 *
 * Канон перенесён из frontend/src/testids.ts (R9). Значения заморожены: переименование
 * сломает e2e parity-check и spec'и (3 spec-файла импортируют testids напрямую).
 * Drift-guard: testids.drift.test.tsx проверяет, что все статические значения
 * найдены в разметке и обратно.
 */

export const TESTIDS = {
  gate: {
    summaryCard: 'gate-summary-card',
    actionDrawer: 'gate-action-drawer',
    approveOpen: 'gate-approve-open', // открыть drawer approve (same visible text 'Approve' → disambiguation)
    approveReviewOpen: 'gate-approve-review-open', // вариант «Ревью» в подменю approve
    approveComment: 'gate-approve-comment', // pseudo-labeled textarea внутри drawer
    approveConfirm: 'gate-approve-confirm',
    submitInput: 'gate-submit-input',
    reworkOpen: 'gate-rework-open',
    reworkReviewOpen: 'gate-rework-review-open', // вариант «Ревью» в подменю rework
    reworkInstruction: 'gate-rework-instruction',
    reworkConfirm: 'gate-rework-confirm',
    reworkPreview: 'gate-rework-preview',
    commentBody: 'gate-comment-body',
    commentSave: 'gate-comment-save',
    commentReplyBody: 'gate-comment-reply-body',
    commentReplySend: 'gate-comment-reply-send',
    takeoverStart: 'gate-takeover-start',
    takeoverEnd: 'gate-takeover-end',
    takeoverConfirm: 'gate-takeover-confirm',
  },

  /** Schema-driven human-input form (HumanFormViewer). fieldId/optionId — backend id (slug). */
  humanInput: {
    input: (fieldId: string) => `human-input-input-${fieldId}`,
    group: (fieldId: string) => `human-input-group-${fieldId}`,
    option: (fieldId: string, optionId: string) => `human-input-option-${fieldId}-${optionId}`,
  },

  /** Каталог сабагентов (Subagents.jsx). subagentId — бизнес-slug.
   *  Значения catalog-rule-* сохранены как стабильные legacy-идентификаторы — НЕ переименовывать
   *  (prefix зашит в строке-документе конвенции; rename сломает drift-guard). */
  catalog: {
    subagentSearch: 'catalog-rule-search',
    subagentCard: (subagentId: string) => `catalog-rule-card-${subagentId}`,
    subagentStatus: (subagentId: string) => `catalog-rule-status-${subagentId}`,
  },

  /** Gates inbox (GatesInbox.jsx). row — generic-repeatable (onRow), фильтруется по run_id. */
  gatesInbox: {
    search: 'gates-inbox-search',
    row: 'gates-inbox-row',
  },

  /** Админка users/teams (Users.jsx). */
  admin: {
    newTeam: 'admin-new-team',
    newUser: 'admin-new-user',
    teamCard: 'admin-team-card', // generic-repeatable; filter по имени команды
    userRow: 'admin-user-row', // generic-repeatable (две таблицы); filter по username
    // Корни AntD Select, кормящие chooseAntSelectOption (нужен .ant-select, не combobox input):
    accountTypeSelect: 'user-account-type',
    teamRoleSelect: 'user-team-role',
    teamSelect: 'user-team',
  },

  /** Проекты (Projects.jsx). */
  project: {
    new: 'projects-new',
    card: 'project-card', // generic-repeatable; filter по имени
    team: 'project-team', // корень AntD Select для lib/antd.js
    search: 'project-search',
    teamFilter: 'project-team-filter', // корень AntD Select для lib/antd.js
    grid: 'project-grid', // data-count — длина отфильтрованного списка (в DOM только видимые карточки)
  },

  /** Страница отладки флоу (FlowDebugger*). */
  flowDebug: {
    projectSelect: 'flow-debug-project-select', // корень AntD Select для lib/antd.js
    runDraftOpen: 'flow-debug-run-draft-open',
    runDraftConfirm: 'flow-debug-run-draft-confirm',
    runDraftFeatureRequest: 'flow-debug-run-draft-feature-request',
    runDraftRepoCard: 'flow-debug-run-draft-repo-card',
    runDraftRepoSelect: 'flow-debug-run-draft-repo-select', // корень AntD Select для lib/antd.js
    runDraftMappingSummary: 'flow-debug-run-draft-mapping-summary',
    runDraftMappingError: 'flow-debug-run-draft-mapping-error',
    runDraftLaunchBlock: 'flow-debug-run-draft-launch-block',
    runsPanel: 'flow-debug-runs-panel',
    runsRow: 'flow-debug-runs-row', // generic-repeatable; filter по хвосту run_id
  },

  /** Детальный вид рана (RunDetailView.jsx) — чип статуса, вкладка Code (RunCodeEditor),
   *  центральные вкладки Graph/Code/Gate (key — 'graph' | 'code' | 'gate'). */
  run: {
    status: 'run-status',
    snapshotBranch: 'run-snapshot-branch',
    codeEditor: 'run-code-editor',
    centerTab: (key: string) => `run-center-tab-${key}`,
    panel: (side: string) => `run-panel-${side}`,
  },

  /** Артефакты run'а (Artifacts.jsx). key — artifact_key (бизнес-стабильный). */
  artifact: {
    item: (artifactKey: string) => `artifact-item-${artifactKey}`,
    empty: 'artifacts-empty',
  },

  /** AI-ассистент (Assistant* components). role — 'user' | 'assistant'. */
  assistant: {
    launcher: 'assistant-launcher', // FloatButton in AssistantOverlay (only when window closed)
    window: 'assistant-window', // outer container of AssistantWindow
    input: 'assistant-input', // Input.TextArea in AssistantInput
    send: 'assistant-send', // Send Button in AssistantInput
    close: 'assistant-close', // Close Button in AssistantWindow header
    clear: 'assistant-clear', // Clear/Delete Button in AssistantWindow header
    messages: 'assistant-messages',
    divider: 'assistant-divider',
    pageTitle: 'assistant-page-title',
    clearConfirm: 'assistant-clear-confirm',
    clearCancel: 'assistant-clear-cancel',
    context: 'assistant-context',
    contextPanel: 'assistant-context-panel',
    contextBack: 'assistant-context-back',
    contextPreview: 'assistant-context-preview',
    contextPrompt: 'assistant-context-prompt',
    contextAnswer: 'assistant-context-answer',
    contextModel: 'assistant-context-model',
    contextFiles: 'assistant-context-files',
    contextTools: 'assistant-context-tools',
    contextInputTokens: 'assistant-context-input-tokens',
    contextOutputTokens: 'assistant-context-output-tokens',
    stop: 'assistant-stop',
    bubble: (role: 'user' | 'assistant') => `assistant-bubble-${role}`, // message bubble by role
    typing: 'assistant-typing', // the typing-indicator bubble (Spin)
    modelSelect: 'assistant-model-select', // model Select (AssistantToolbar)
    empty: 'assistant-empty', // empty-state container
    newMessages: 'assistant-new-messages', // "↓ N new" jump-to-bottom badge (AssistantMessageList)
    readOnly: 'assistant-read-only', // read-only notice shown when a GATE conversation is selected
    proposalCard: (id: string) => `assistant-proposal-card-${id}`, // FEAT-1 card in the message list
    proposalAccept: (id: string) => `assistant-proposal-accept-${id}`, // Accept Button on the card
    proposalDecline: (id: string) => `assistant-proposal-decline-${id}`, // Decline Button on the card
  },

  /** Мониторинг сервера (ServerStateSection + ServerStateChart, /settings). */
  serverState: {
    chart: 'server-state-chart', // контейнер svg-графика CPU/RAM
    cpuLine: 'server-state-cpu-line', // path-сегменты линии CPU (разрыв при null-cpu = новый сегмент)
    ramLine: 'server-state-ram-line', // path-сегменты линии RAM %
    windowPrev: 'server-state-window-prev', // «‹» — окно на шаг назад
    windowNext: 'server-state-window-next', // «›» — окно на шаг вперёд (disabled на текущем)
    windowSize: 'server-state-window-size', // Segmented 60/15 мин
    cpuBadge: 'server-state-cpu-badge', // легенда CPU: имя + текущее значение
    ramBadge: 'server-state-ram-badge', // легенда RAM: имя + used/total
  },

  /** Внешние гейты проекта и панель в run detail; секция журнала действий в Settings. */
  settings: {
    externalGatesTable: 'external-gates-table', // Table адаптеров в Settings
    userActivityRow: 'settings-user-activity-row', // generic-repeatable; filter по имени типа
    userActivitySwitch: 'settings-user-activity-switch', // generic-repeatable (по строке типа)
    userActivityRetention: 'settings-user-activity-retention', // generic-repeatable (по строке типа)
  },

  /** Журнал действий пользователей (/user-activity). */
  userActivity: {
    search: 'user-activity-search',
    typeSelect: 'user-activity-type-select',
    resultSelect: 'user-activity-result-select',
    preset: (preset: string) => `user-activity-preset-${preset}`,
    presets: 'user-activity-presets', // строка быстрых фильтров внутри карточки таблицы
    table: 'user-activity-table',
    tableCard: 'user-activity-table-card', // карточка таблицы
    row: 'user-activity-row', // generic-repeatable
    eventOpen: 'user-activity-event-open', // generic-repeatable — кнопка-подпись в строке: открывает карточку, в том числе с клавиатуры
    pagination: 'user-activity-pagination', // пагинатор под таблицей: страницы и размер страницы
    exportCsv: 'user-activity-export-csv', // только при полном журнале
    resetFilters: 'user-activity-reset-filters', // текстовая кнопка в пустом состоянии
    toolbarReset: 'user-activity-toolbar-reset', // «Сбросить фильтры» в строке инструментов таблицы
    drawer: 'user-activity-drawer',
    drawerLoading: 'user-activity-drawer-loading', // карточка ещё читается с сервера: показана строка списка
    drawerMissing: 'user-activity-drawer-missing', // строки больше нет (404)
    drawerFailed: 'user-activity-drawer-failed', // карточку не удалось прочитать — с «Повторить»
    drawerRetry: 'user-activity-drawer-retry', // «Повторить» в объяснении о сбое
    userSelect: 'user-activity-user-select', // фильтр по пользователю с подсказками
    empty: 'user-activity-empty',
    alertDisabled: 'user-activity-disabled-alert',
    alertPending: 'user-activity-pending-alert', // запись отстаёт: события ждут хранилища (pending_writes > 0), потеряны им (lost_writes > 0) или не дошли до него (dropped_writes > 0), когда ничего не ждёт
    alertSummary: 'user-activity-summary-alert', // сводка не обновилась, показаны прежние значения
    alertMasked: 'user-activity-masked-alert', // журнал без контекста: читатель — не аудитор, видит только факт записи
    drawerAlertMasked: 'user-activity-drawer-masked-alert', // то же объяснение в карточке события
    viewsSwitch: 'user-activity-views-switch', // «Показывать просмотры»: включение записи просмотров
    scopeFilters: 'user-activity-scope-filters', // фильтры, заданные ссылкой (строка инструментов)
    scopeFilter: (field: string) => `user-activity-scope-${field}`, // generic-repeatable (user | entity | project)
    scopeFilterClose: (field: string) => `user-activity-scope-${field}-close`, // generic-repeatable — снять фильтр из ссылки
    history: (scope: string) => `user-activity-history-${scope}`, // generic-repeatable (entity | project) — ссылка на историю из карточки
  },
  runDetail: {
    externalGatePanel: 'external-gate-panel', // панель статуса внешнего гейта в NodeDetailPanel
    externalGateRetry: 'external-gate-retry-dispatch', // Retry после DELIVERY_UNKNOWN
  },
  runLaunch: {
    externalGateSection: 'run-launch-external-gates', // блок выбора адаптеров на Run Launch
    externalGateSelect: (nodeId: string) => `run-launch-external-gate-${nodeId}`, // Select адаптера узла
  },
} as const;

export type TestIds = typeof TESTIDS;
