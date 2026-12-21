/**
 * Чистые функции журнала действий: подписи типов, описания событий, пресеты
 * и сборка строки запроса. Без сети — api/ пользуется этими же функциями.
 */
import type {
  ActivityAuthMethod,
  ActivityCategoryKey,
  ActivityCategorySettings,
  ActivityEventType,
  ActivityFilters,
  ActivityPreset,
  ActivityResult,
  UserActivityEvent,
} from './types';

export const ACTIVITY_EVENT_TYPES: readonly ActivityEventType[] = [
  'LOGIN', 'LOGIN_FAILED', 'LOGOUT', 'SESSION_EXPIRED', 'ACCESS_DENIED',
  'USER_MUTATION', 'SCHEDULER_MUTATION', 'ASSISTANT_REQUEST', 'ASSISTANT_DECIDED',
  'USER_VIEW', 'SECRET_VIEW',
  'ADMIN_SETTINGS_CHANGED', 'ADMIN_ROLE_CHANGED', 'ADMIN_USER_CHANGED', 'ADMIN_AUDIT_TOGGLED',
  'EXPORT', 'JOURNAL_ACCESSED', 'JOURNAL_PURGED', 'JOURNAL_ARCHIVED', 'JOURNAL_INTEGRITY_FAILED',
  'API_KEY_USED',
  'RUN_EVENT', 'GATE_EVENT', 'AGENT_EVENT', 'PUBLICATION_EVENT', 'INTEGRATION_CALL', 'AUDIT_DELIVERY_FAILED',
  'COMPONENT_UNAVAILABLE',
];

export const ACTIVITY_CATEGORY_KEYS: readonly ActivityCategoryKey[] = [
  'auth', 'user_mutation', 'scheduler_mutation', 'assistant', 'user_view', 'secret_view', 'admin', 'export', 'api_key_used',
  'system',
];

const CATEGORY_OF_TYPE: Record<ActivityEventType, ActivityCategoryKey> = {
  LOGIN: 'auth', LOGIN_FAILED: 'auth', LOGOUT: 'auth', SESSION_EXPIRED: 'auth', ACCESS_DENIED: 'auth',
  USER_MUTATION: 'user_mutation',
  SCHEDULER_MUTATION: 'scheduler_mutation',
  ASSISTANT_REQUEST: 'assistant', ASSISTANT_DECIDED: 'assistant',
  USER_VIEW: 'user_view',
  SECRET_VIEW: 'secret_view',
  ADMIN_SETTINGS_CHANGED: 'admin', ADMIN_ROLE_CHANGED: 'admin', ADMIN_USER_CHANGED: 'admin', ADMIN_AUDIT_TOGGLED: 'admin',
  EXPORT: 'export', JOURNAL_ACCESSED: 'export', JOURNAL_PURGED: 'export', JOURNAL_ARCHIVED: 'export',
  JOURNAL_INTEGRITY_FAILED: 'export',
  API_KEY_USED: 'api_key_used',
  RUN_EVENT: 'system', GATE_EVENT: 'system', AGENT_EVENT: 'system', PUBLICATION_EVENT: 'system',
  INTEGRATION_CALL: 'system', AUDIT_DELIVERY_FAILED: 'system', COMPONENT_UNAVAILABLE: 'system',
};

/** Что видит обычный пользователь в «Моих действиях». */
export const ACTIVITY_PRESETS: readonly ActivityPreset[] = [
  'lastHour', 'failedLogins', 'adminActions', 'exports', 'scheduled',
];

export type ActivityTone = 'ok' | 'warn' | 'err' | 'info' | 'neutral';

export type ActivityLabel = (key: string, options?: Record<string, unknown>) => string;

export function activityCategoryOf(type: ActivityEventType | string): ActivityCategoryKey {
  return CATEGORY_OF_TYPE[type as ActivityEventType] ?? 'user_mutation';
}

export function activityTypeTone(type: ActivityEventType | string): ActivityTone {
  switch (type) {
    case 'LOGIN':
    case 'SCHEDULER_MUTATION':
    case 'ASSISTANT_REQUEST':
    case 'ASSISTANT_DECIDED':
    case 'EXPORT':
      return 'info';
    // работа платформы без действия человека — как запуск по расписанию
    case 'JOURNAL_ACCESSED':
    case 'JOURNAL_ARCHIVED':
    case 'RUN_EVENT':
    case 'GATE_EVENT':
    case 'AGENT_EVENT':
    case 'PUBLICATION_EVENT':
    case 'INTEGRATION_CALL':
      return 'info';
    case 'LOGIN_FAILED':
      return 'err';
    // попытка обратиться к ресурсу без прав — того же ряда, что и неудачный вход
    case 'ACCESS_DENIED':
      return 'err';
    case 'USER_MUTATION':
    case 'SECRET_VIEW':
    case 'ADMIN_SETTINGS_CHANGED':
    case 'ADMIN_ROLE_CHANGED':
    case 'ADMIN_USER_CHANGED':
    case 'ADMIN_AUDIT_TOGGLED':
      return 'warn';
    // строки журнала удалены; журнал недосчитался событий; компонент платформы не отвечал
    case 'JOURNAL_PURGED':
    case 'AUDIT_DELIVERY_FAILED':
    case 'COMPONENT_UNAVAILABLE':
      return 'warn';
    // в журнале найдена изменённая строка или разрыв цепочки
    case 'JOURNAL_INTEGRITY_FAILED':
      return 'err';
    default:
      return 'neutral';
  }
}

export function activityResultTone(result: ActivityResult | string | undefined): ActivityTone {
  if (result === 'SUCCESS') return 'ok';
  if (result === 'DENIED') return 'err';
  return 'warn';
}

/** «run_schedules.pause» → «run schedules pause», «run_schedule» → «run schedule». */
export function humanize(value: string | null | undefined): string {
  return (value ?? '').replace(/[._-]+/g, ' ').trim();
}

/** Перевод ключа; пусто, когда словаря для него нет. */
function translated(t: ActivityLabel, key: string): string {
  const text = t(key);
  return text && text !== key ? text : '';
}

function label(t: ActivityLabel, key: string, fallback: string): string {
  return translated(t, key) || fallback;
}

export function activityTypeLabel(type: ActivityEventType | string, t: ActivityLabel): string {
  return label(t, `activity.type.${type}`, humanize(type));
}

export function activityCategoryLabel(category: ActivityCategoryKey | string, t: ActivityLabel): string {
  return label(t, `activity.category.${category}`, humanize(category));
}

/** Способ входа словом: session → «Сессия», oidc → «OIDC», api_key → «API-ключ». */
export function activityAuthMethodLabel(method: ActivityAuthMethod | string | null | undefined, t: ActivityLabel): string {
  return method ? label(t, `activity.authMethod.${method}`, humanize(method)) : '';
}

export function activityResultLabel(result: ActivityResult | string | undefined, t: ActivityLabel): string {
  return result ? label(t, `activity.result.${result}`, humanize(result)) : '';
}

function detailText(details: Record<string, unknown>, key: string): string {
  const value = details[key];
  return value == null ? '' : String(value);
}

export function activityEntityLabel(entityType: string | null | undefined, t: ActivityLabel): string {
  const type = entityType ?? '';
  return type ? label(t, `activity.entity.${type}`, humanize(type)) : '';
}

function lastSegment(action: string): string {
  const parts = action.split('.');
  return parts[parts.length - 1] ?? action;
}

/** Ресурс из действия маршрута без глагола: «projects.get» → «projects»; «call» остаётся как есть. */
function resourceOf(action: string): string {
  return humanize(action.replace(/\.[a-z]+$/, '')) || humanize(action);
}

function settingsSection(action: string): string {
  // settings.runtime.update → runtime; settings.scm_providers.create → scm providers
  return humanize(action.replace(/^settings\./, '').replace(/\.(create|update|delete|post|call)$/, ''));
}

/** Разница вида {old, new} — сама details или содержимое details.changes. */
function diffOf(details: Record<string, unknown>): Record<string, unknown> {
  return details.changes !== undefined && details.changes !== null && typeof details.changes === 'object'
    ? details.changes as Record<string, unknown>
    : details;
}

function isDiff(value: unknown): boolean {
  return Boolean(value) && typeof value === 'object' && ('old' in (value as object) || 'new' in (value as object));
}

/** Значения {old, new} из details по ключу; отсутствие — пустая строка. */
function changeOf(details: Record<string, unknown>, key: string): { old: string; next: string } {
  const value = diffOf(details)[key];
  const change = value && typeof value === 'object' ? value as Record<string, unknown> : {};
  return { old: detailText(change, 'old'), next: detailText(change, 'new') };
}

/** Вид операции, когда имя действия его не выдаёт: его говорит форма details. */
function shapeFromDetails(details: Record<string, unknown>): 'created' | 'updated' | 'deleted' | null {
  if (details.deleted === true) return 'deleted';
  if (details.created !== undefined && details.created !== null) return 'created';
  return details.changes !== undefined && details.changes !== null || Object.values(diffOf(details)).some(isDiff)
    ? 'updated'
    : null;
}

/** «Включение: сервер MCP» — действие, чьё имя называет направление само (…mcp_servers.enable / .disable); иначе пусто. */
function switchPhrase(action: string, entity: string, t: ActivityLabel): string {
  const verb = lastSegment(action);
  if (verb !== 'enable' && verb !== 'disable') return '';
  return t(verb === 'enable' ? 'activity.action.enabled' : 'activity.action.disabled', { entity });
}

/** Предложение по сущности и глаголу — для действий, у которых нет своей подписи. */
function describeGeneric(event: UserActivityEvent, t: ActivityLabel): string {
  const details = event.details ?? {};
  const title = event.entity_title ?? '';
  const action = event.action ?? '';
  const entity = activityEntityLabel(event.entity_type, t);
  if (action === 'run_schedules.trigger') {
    return t('activity.action.scheduleTriggered', { flow: detailText(details, 'flow') || title });
  }
  if (action.endsWith('.create')) return t('activity.action.created', { entity });
  if (action.endsWith('.update')) return t('activity.action.updated', { entity });
  if (action.endsWith('.delete')) return t('activity.action.deleted', { entity });
  const verb = lastSegment(action);
  // включение и выключение записаны одним действием: направление говорит только разница
  if (verb === 'enabled') {
    const next = changeOf(details, 'enabled').next;
    if (next === 'true' || next === 'false') return t(next === 'true' ? 'activity.action.enabled' : 'activity.action.disabled', { entity });
  }
  // у новых строк направление названо самим действием (…mcp_servers.enable / .disable)
  const switched = switchPhrase(action, entity, t);
  if (switched) return switched;
  // доступ product owner к профилю запуска выдан или снят: глагол один только у этого маршрута
  if (action.endsWith('.product_owner_access.grant') || action.endsWith('.product_owner_access.revoke')) {
    return t(action.endsWith('.grant') ? 'activity.action.accessGranted' : 'activity.action.accessRevoked', { entity });
  }
  // имя действия не называет операцию («projects.launch_profiles») — её выдаёт форма details
  if (!translated(t, `activity.verb.${verb}`)) {
    const shape = shapeFromDetails(details);
    if (shape === 'created') return t('activity.action.created', { entity });
    if (shape === 'updated') return t('activity.action.updated', { entity });
    if (shape === 'deleted') return t('activity.action.deleted', { entity });
  }
  return t('activity.action.generic', {
    entity: capitalize(entity),
    action: label(t, `activity.verb.${verb}`, humanize(verb)),
  });
}

/** Состав команды называется по сотруднику и команде: «добавлен в команду», а не «изменена роль учётной записи». */
function describeMembership(event: UserActivityEvent, t: ActivityLabel): string {
  const details = event.details ?? {};
  const login = detailText(details, 'object_login');
  const title = event.entity_title ?? '';
  if (!login) return t('activity.action.roleChanged', { name: title });
  const team = changeOf(details, 'team');
  const removed = event.action === 'teams.member_removed';
  // команда события — та, в которую сотрудник входит (или из которой его вывели); названия в details может не быть
  const before = team.old || (removed ? title : '');
  const after = team.next || (removed ? '' : title);
  const to = (name: string): string => (name ? t('activity.subject.team', { team: name }) : t('activity.subject.teamUnnamed'));
  const from = (name: string): string => (name ? t('activity.subject.teamFrom', { team: name }) : t('activity.subject.teamFromUnnamed'));
  switch (event.action) {
    case 'teams.member_added':
      return t('activity.action.memberAdded', { login, team: to(after) });
    case 'teams.member_removed':
      return t('activity.action.memberRemoved', { login, team: from(before) });
    case 'teams.member_moved':
      return t('activity.action.memberMoved', { login, from: from(before), to: to(after) });
    case 'teams.member_role_changed': {
      const role = changeOf(details, 'team_role');
      const named = after || before;
      return t('activity.action.memberRoleChanged', {
        team: named ? t('activity.subject.teamIn', { team: named }) : t('activity.subject.teamInUnnamed'),
        account: t('activity.subject.account', { login }),
        role: role.old || role.next ? t('activity.subject.roleChange', { old: role.old || '—', next: role.next || '—' }) : '',
      });
    }
    default:
      return t('activity.action.roleChanged', { name: title });
  }
}

/** Число из details, если записано числом или цифровой строкой. */
function countOf(details: Record<string, unknown>, key: string): number | undefined {
  const value = details[key];
  if (typeof value === 'number' && Number.isFinite(value)) return value;
  if (typeof value === 'string' && value.trim() !== '' && Number.isFinite(Number(value))) return Number(value);
  return undefined;
}

/** «Открыт журнал: audit · 120 записей» — объём добавляется, только если он известен. */
function withVolume(text: string, count: number | undefined, t: ActivityLabel): string {
  return count === undefined ? text : `${text} · ${t('activity.action.recordsNumber', { count })}`;
}

/** «Запуск начат: сценарий «x», узел build»: чем занято системное событие; без подлежащего — только фраза. */
function withSubject(phrase: string, parts: string[]): string {
  const subject = parts.filter(Boolean).join(', ');
  return subject ? `${phrase}: ${subject}` : phrase;
}

/** Часть подлежащего: «узел build», «ветка «feature»»; пустая, если значения в событии нет. */
function subjectPart(key: string, value: string, t: ActivityLabel): string {
  return value ? t(key, { value }) : '';
}

/** «сценарий «nightly-main»»; если названия у запуска нет — «запуск <id>». */
function runSubject(event: UserActivityEvent, t: ActivityLabel): string {
  const flow = event.entity_title ?? '';
  return flow
    ? t('activity.subject.flow', { flow })
    : subjectPart('activity.subject.run', event.entity_id ?? '', t);
}

/**
 * Системное действие → ключ фразы. Таблица покрывает всё, что мост переносит из аудита запуска;
 * действие вне её подписывается названием типа — без технического кода вперемешку с текстом.
 */
const SYSTEM_ACTION_KEYS: Readonly<Record<string, string>> = {
  'run.created': 'activity.action.runCreated',
  'run.started': 'activity.action.runStarted',
  'run.queued': 'activity.action.runQueued',
  'run.resumed': 'activity.action.runResumed',
  'run.completed': 'activity.action.runCompleted',
  'run.failed': 'activity.action.runFailed',
  'run.crashed': 'activity.action.runCrashed',
  'run.cancelled': 'activity.action.runCancelled',
  'run.stage_changed': 'activity.action.runStageChanged',
  'run.waiting_publish': 'activity.action.runWaitingPublish',
  'run.retry_requested': 'activity.action.runRetryRequested',
  'run.crash_recovery_requested': 'activity.action.runCrashRecoveryRequested',
  'run.node_started': 'activity.action.runNodeStarted',
  'run.node_succeeded': 'activity.action.runNodeSucceeded',
  'run.node_failed': 'activity.action.runNodeFailed',
  'run.node_cancelled': 'activity.action.runNodeCancelled',
  'run.node_retry_scheduled': 'activity.action.runNodeRetryScheduled',
  'run.node_retry_exhausted': 'activity.action.runNodeRetryExhausted',
  'node.validation_failed': 'activity.action.nodeValidationFailed',
  'checkpoint.creation_failed': 'activity.action.checkpointCreationFailed',
  'workspace.rollback_applied': 'activity.action.workspaceRollbackApplied',
  'failure_snapshot.push_result': 'activity.action.failureSnapshotPushResult',
  'debug.continuation_committed': 'activity.action.debugContinuationCommitted',
  'run.human_takeover_started': 'activity.action.takeoverStarted',
  'run.human_takeover_continue_requested': 'activity.action.takeoverContinueRequested',
  'run.human_takeover_completed': 'activity.action.takeoverCompleted',
  'run.human_takeover_validation_failed': 'activity.action.takeoverValidationFailed',
  'run.human_takeover_fetch_failed': 'activity.action.takeoverFetchFailed',
  'gate.opened': 'activity.action.gateOpened',
  'gate.approved': 'activity.action.gateApproved',
  'gate.rework_requested': 'activity.action.gateReworkRequested',
  'gate.input_submitted': 'activity.action.gateInputSubmitted',
  'gate.auto_skipped': 'activity.action.gateAutoSkipped',
  'gate.approve_commit_created': 'activity.action.approvalCommitCreated',
  'gate.external_opened': 'activity.action.externalGateOpened',
  'gate.external_resolved': 'activity.action.externalGateResolved',
  'gate.external_timed_out': 'activity.action.externalGateTimedOut',
  'gate.external_technical_failure': 'activity.action.externalGateFailed',
  'gate.external_delivery_unknown': 'activity.action.externalGateDeliveryUnknown',
  'agent.invocation_started': 'activity.action.agentInvocationStarted',
  'agent.invocation_finished': 'activity.action.agentInvocationFinished',
  'agent.session_selected': 'activity.action.agentSessionSelected',
  'agent.token_usage': 'activity.action.agentTokenUsage',
  'agent.token_usage_unavailable': 'activity.action.agentTokenUsageUnavailable',
  'agent.token_usage_capture_failed': 'activity.action.agentTokenUsageCaptureFailed',
  'agent.retry_continuation_requested': 'activity.action.agentRetryContinuationRequested',
  'agent.retry_continuation_succeeded': 'activity.action.agentRetryContinuationSucceeded',
  'agent.retry_continuation_failed': 'activity.action.agentRetryContinuationFailed',
  'agent.action_unmatched': 'activity.action.agentActionUnmatched',
  'agent.static_route_ignored': 'activity.action.agentStaticRouteIgnored',
  'publication.started': 'activity.action.publicationStarted',
  'publication.commit_succeeded': 'activity.action.publicationCommitSucceeded',
  'publication.pr_succeeded': 'activity.action.publicationPrSucceeded',
  'publication.push_succeeded': 'activity.action.publicationPushSucceeded',
  'publication.pr_group_merged': 'activity.action.publicationPrGroupMerged',
  'publication.pr_group_rejected': 'activity.action.publicationPrGroupRejected',
  'publication.failed': 'activity.action.publicationFailed',
  'publication.commit_skipped': 'activity.action.publicationCommitSkipped',
  'publication.awaiting_pr_merge': 'activity.action.publicationAwaitingPrMerge',
  'publication.retry_requested': 'activity.action.publicationRetryRequested',
  'publication.stale_pr_recreated': 'activity.action.publicationStalePrRecreated',
  'publication.target_sync_finished': 'activity.action.publicationTargetSyncFinished',
  'publication.target_push_finished': 'activity.action.publicationTargetPushFinished',
  'audit.delivery_lost': 'activity.action.deliveryLost',
  'audit.delivery_recovered': 'activity.action.deliveryRecovered',
  'component.unavailable': 'activity.action.componentUnavailable',
  'component.recovered': 'activity.action.componentRecovered',
  'user_activity.list': 'activity.action.journalAccessed',
  'user_activity.summary': 'activity.action.journalSummaryAccessed',
  'user_activity.integrity': 'activity.action.journalIntegrityChecked',
};

/** Команды рабочему узлу: действие маршрута — сама команда, подлежащее — узел из тела запроса. */
const WORKER_COMMAND_PHRASES: Readonly<Record<string, string>> = {
  'runtime.server_state.workers.drain': 'activity.action.workerDrained',
  'runtime.server_state.workers.shutdown': 'activity.action.workerShutdown',
  'runtime.server_state.workers.recovery.confirm': 'activity.action.workerRecoveryConfirmed',
};

/** Срабатывание расписания, не создавшее запуск: подпись говорит, чем оно кончилось, — иначе она спорит с чипом результата. */
const SCHEDULE_FAILURE_KEYS: Readonly<Record<string, string>> = {
  'run.launch_blocked': 'activity.action.scheduledLaunchBlocked',
  'run.launch_failed': 'activity.action.scheduledLaunchFailed',
};

/** Неизвестное действие системного типа подписывается названием типа; технический код остаётся строкой под подписью. */
function typePhrase(event: UserActivityEvent, t: ActivityLabel): string {
  return label(t, `activity.type.${event.event_type}`, humanize(event.event_type));
}

function systemPhrase(action: string, t: ActivityLabel): string {
  const key = SYSTEM_ACTION_KEYS[action];
  return key ? t(key) : '';
}

/** Чем уточняется событие запуска: узел, переход, модель, коммит, PR, ветка, этап. */
function runEventSubjects(action: string, details: Record<string, unknown>, t: ActivityLabel): string[] {
  const part = (key: string, field: string): string => subjectPart(key, detailText(details, field), t);
  switch (action) {
    case 'run.node_started':
    case 'run.node_succeeded':
    case 'run.node_failed':
    case 'run.node_cancelled':
    case 'run.node_retry_scheduled':
    case 'run.node_retry_exhausted':
    case 'node.validation_failed':
    case 'gate.auto_skipped':
    case 'agent.invocation_finished':
    case 'agent.token_usage':
    case 'agent.token_usage_unavailable':
    case 'agent.retry_continuation_requested':
    case 'agent.retry_continuation_succeeded':
    case 'agent.retry_continuation_failed':
    case 'agent.action_unmatched':
    case 'agent.static_route_ignored':
      return [part('activity.subject.node', 'node_id')];
    case 'gate.approve_commit_created':
      return [part('activity.subject.commit', 'commit_sha')];
    case 'agent.invocation_started':
      return [part('activity.subject.node', 'node_id'), part('activity.subject.model', 'node_model')];
    case 'agent.session_selected':
      return [
        part('activity.subject.node', 'node_id'),
        // модель, которая использована; если она не отличалась от запрошенной — запрошенная
        subjectPart('activity.subject.model', detailText(details, 'effective_model') || detailText(details, 'requested_model'), t),
      ];
    case 'run.stage_changed': {
      // «on approve → build»: название перехода и узел, в который он вёл
      const transition = [humanize(detailText(details, 'transition')), detailText(details, 'target_node_id')]
        .filter(Boolean).join(' → ');
      return [subjectPart('activity.subject.transition', transition, t)];
    }
    case 'publication.commit_succeeded':
      return [part('activity.subject.commit', 'publish_commit_sha')];
    case 'publication.pr_succeeded':
      return [part('activity.subject.pullRequest', 'pr_number')];
    case 'publication.push_succeeded':
      return [part('activity.subject.branch', 'work_branch')];
    case 'publication.failed':
      return [part('activity.subject.step', 'step')];
    default:
      return [];
  }
}

/** Компонент, о котором говорит событие доступности: «агент «claude-code»»; без названия — только вид. */
function componentSubject(event: UserActivityEvent, t: ActivityLabel): string {
  const details = event.details ?? {};
  const kind = detailText(details, 'component_kind') || event.entity_type || '';
  const name = event.entity_title || event.entity_id || '';
  const kindLabel = kind ? label(t, `activity.component.${kind}`, activityEntityLabel(kind, t)) : '';
  return kindLabel && name
    ? t('activity.subject.component', { kind: kindLabel, name })
    : [kindLabel, name].filter(Boolean).join(' ');
}

/** «120 секунд недоступности» и «3 неудачных вызова» — только если значение записано. */
function outageParts(details: Record<string, unknown>, t: ActivityLabel): string[] {
  const seconds = countOf(details, 'unavailable_seconds');
  const calls = countOf(details, 'failed_calls');
  return [
    seconds === undefined ? '' : t('activity.action.outageSeconds', { count: seconds }),
    calls === undefined ? '' : t('activity.action.failedCalls', { count: calls }),
  ];
}

/** Очистка журнала: причина (срок хранения, переполнение) известна — называем её. */
function journalPurgeText(details: Record<string, unknown>, t: ActivityLabel): string {
  const reason = detailText(details, 'reason');
  return reason
    ? t('activity.action.journalPurgedReason', { reason: label(t, `activity.reason.${reason}`, humanize(reason)) })
    : t('activity.action.journalPurged');
}

/** Есть ли у типа сущности своё название; тип, выведенный из пути («processe» у /acp/processes), словарём не назван. */
function hasEntityName(entityType: string | null | undefined, t: ActivityLabel): boolean {
  return Boolean(translated(t, `activity.entity.${entityType ?? ''}`));
}

/** Раздел, который открыли: перевод activity.section.<имя>, если он есть, иначе читаемый идентификатор. */
function viewSectionLabel(section: string, t: ActivityLabel): string {
  return label(t, `activity.section.${section}`, humanize(section));
}

/**
 * Просмотр — факт без содержимого: что открыли (раздел администрирования, журнал или ресурс)
 * и сколько записей увидели.
 */
function describeView(event: UserActivityEvent, t: ActivityLabel): string {
  const details = event.details ?? {};
  const kind = detailText(details, 'view_kind');
  // раздел лежит в details.section; в описании контракта поле названо view_section — читаем оба
  const section = detailText(details, 'section') || detailText(details, 'view_section');
  if (section && (kind === 'admin_section' || kind === 'log')) {
    const text = t(kind === 'log' ? 'activity.action.viewLog' : 'activity.action.viewAdminSection', { section: viewSectionLabel(section, t) });
    return withVolume(text, countOf(details, 'records_number'), t);
  }
  // тип сущности, выведенный из пути («pending» у списка предложений), ничего не называет — тогда читается ресурс маршрута
  const entity = (hasEntityName(event.entity_type, t) ? activityEntityLabel(event.entity_type, t) : '') || resourceOf(event.action ?? '');
  return entity
    ? withVolume(t('activity.action.viewResource', { entity }), countOf(details, 'records_number'), t)
    : describeGeneric(event, t);
}

/**
 * Завершение входов учётной записи администратором — не «выход выполнен» и не «сессия истекла»:
 * актёр — администратор, а подпись называет, чью учётную запись лишили входов, почему и скольких.
 * Узнаётся по действию: событие пишется типом SESSION_EXPIRED, старые строки — LOGOUT.
 */
function describeSessionsTerminated(event: UserActivityEvent, t: ActivityLabel): string {
  const details = event.details ?? {};
  const name = detailText(details, 'account') || event.entity_title || event.entity_id || '';
  const sessions = countOf(details, 'sessions_terminated');
  const phrase = sessions === undefined
    ? t('activity.action.sessionsTerminatedUnknown', { name })
    : t('activity.action.sessionsTerminated', { count: sessions, name });
  const cause = terminationCause(detailText(details, 'cause'), t);
  return cause ? `${phrase}: ${cause}` : phrase;
}

/** Причина завершения входов словом: блокировка, смена пароля, удаление учётной записи. */
function terminationCause(cause: string, t: ActivityLabel): string {
  return cause ? label(t, `activity.cause.${cause}`, humanize(cause)) : '';
}

/** Одно предложение о том, что произошло: им заполняется колонка «Действие». */
export function describeActivityEvent(event: UserActivityEvent, t: ActivityLabel): string {
  const details = event.details ?? {};
  const title = event.entity_title ?? '';
  const action = event.action ?? '';
  if (action === 'auth.session.terminated') return describeSessionsTerminated(event, t);
  switch (event.event_type) {
    case 'LOGIN':
      return t('activity.action.login');
    case 'LOGIN_FAILED':
      return t('activity.action.loginFailed', { username: detailText(details, 'attempted_username') || event.user_id });
    case 'LOGOUT':
      return t('activity.action.logout');
    case 'SESSION_EXPIRED':
      return t('activity.action.sessionExpired');
    case 'SCHEDULER_MUTATION': {
      const failure = SCHEDULE_FAILURE_KEYS[action];
      return t(failure ?? 'activity.action.scheduledLaunch', { flow: detailText(details, 'flow') || title });
    }
    case 'SECRET_VIEW':
      if (action === 'api_key.created') return t('activity.action.apiKeyCreated', { name: title });
      if (action === 'api_key.create_failed') return t('activity.action.apiKeyCreateFailed', { name: title });
      if (action.endsWith('.rotated')) return t('activity.action.callbackTokenRotated', { name: title });
      if (action.endsWith('.reissued')) return t('activity.action.callbackTokenReissued', { name: title });
      return t('activity.action.callbackTokenCreated', { name: title });
    case 'ADMIN_SETTINGS_CHANGED': {
      if (WORKER_COMMAND_PHRASES[action]) {
        return withSubject(t(WORKER_COMMAND_PHRASES[action]),
          [subjectPart('activity.subject.worker', event.entity_title || event.entity_id || '', t)]);
      }
      // сервер MCP включён или выключен из общих настроек: направление названо самим действием
      const switched = switchPhrase(action, activityEntityLabel(event.entity_type, t), t);
      return switched || t('activity.action.settingsChanged', { section: settingsSection(action) });
    }
    case 'ADMIN_ROLE_CHANGED':
      return describeMembership(event, t);
    case 'ADMIN_USER_CHANGED':
      if (action === 'admin.user.blocked') return t('activity.action.userBlocked', { name: title });
      if (action === 'admin.user.unblocked') return t('activity.action.userUnblocked', { name: title });
      // учётную запись создал провайдер входа при первом входе — её не создавал администратор
      if (action === 'admin.user.jit_created') return t('activity.action.userJitCreated', { name: title });
      if (action.endsWith('.created')) return t('activity.action.userCreated', { name: title });
      if (action.endsWith('.password_changed')) return t('activity.action.userPasswordChanged', { name: title });
      if (action.endsWith('.deleted')) return t('activity.action.userDeleted', { name: title });
      return t('activity.action.userUpdated', { name: title });
    case 'ADMIN_AUDIT_TOGGLED': {
      const category = activityCategoryLabel(detailText(details, 'category'), t);
      // попытка, которую сервер отверг (например, выключить обязательный тип), — отдельная подпись
      if (action === 'audit.category.rejected') return t('activity.action.auditRejected', { category });
      return t('activity.action.auditToggled', { category });
    }
    case 'EXPORT':
      return t('activity.action.export', { count: Number(details.rows ?? 0) });
    case 'API_KEY_USED':
      return t('activity.action.apiKeyUsed', { name: title });
    case 'ASSISTANT_REQUEST':
      return t('activity.action.assistantRequest');
    case 'ASSISTANT_DECIDED':
      return details.decision === 'accepted'
        ? t('activity.action.assistantAccepted')
        : t('activity.action.assistantDeclined');
    // отказ в доступе: тип события виден и в подписи, а не только в колонке «Тип»
    case 'ACCESS_DENIED': {
      // маршрут неизвестен (отказ до подбора обработчика) — ресурс называет сам запрос: метод и адрес
      const routeMethod = /^http\.([a-z]+)$/.exec(action)?.[1];
      const method = (event.http_method || routeMethod || '').toUpperCase();
      const path = event.http_path ?? '';
      const request = method
        ? collapseSpaces(t('activity.action.accessDeniedRequest', { method, path }))
        : '';
      if (hasEntityName(event.entity_type, t)) {
        const entity = activityEntityLabel(event.entity_type, t);
        return title
          ? t('activity.action.accessDeniedEntity', { entity, name: title })
          : t('activity.action.accessDenied', { target: entity });
      }
      // тип сущности неизвестен или выведен из пути («processe») — называется запрос, иначе ресурс маршрута без глагола
      return request || t('activity.action.accessDenied', { target: resourceOf(action) });
    }
    case 'USER_VIEW':
      return describeView(event, t);
    // события запуска, гейта, агента и публикации относятся к одному запуску — он и есть подлежащее
    case 'RUN_EVENT':
    case 'GATE_EVENT':
    case 'AGENT_EVENT':
    case 'PUBLICATION_EVENT': {
      const phrase = systemPhrase(action, t) || typePhrase(event, t);
      return phrase
        ? withSubject(phrase, [runSubject(event, t), ...runEventSubjects(action, details, t)])
        : describeGeneric(event, t);
    }
    case 'INTEGRATION_CALL': {
      // integration.<system>: система — динамический суффикс (webhook, external_gate, scm), он остаётся в подписи
      const system = action.startsWith('integration.') ? action.slice('integration.'.length) : '';
      const kind = system ? label(t, `activity.system.${system}`, humanize(system)) : '';
      const name = title || detailText(details, 'destination_system');
      const target = kind && name
        ? t('activity.subject.integration', { system: kind, name })
        : [kind, name].filter(Boolean).join(' ');
      return withSubject(t('activity.action.integrationCall'), [target]);
    }
    // доступ к журналу, его очистка и архивация; очистка и архивация подписываются типом — действия могут уточняться
    case 'JOURNAL_ACCESSED':
      return withVolume(systemPhrase(action, t) || typePhrase(event, t), countOf(details, 'records_number'), t);
    case 'JOURNAL_PURGED':
    case 'JOURNAL_ARCHIVED': {
      const text = event.event_type === 'JOURNAL_PURGED' ? journalPurgeText(details, t) : t('activity.action.journalArchived');
      return withVolume(text, countOf(details, 'rows'), t);
    }
    case 'AUDIT_DELIVERY_FAILED':
      return systemPhrase(action, t) || typePhrase(event, t);

    // компонент платформы перестал отвечать и снова заработал: подлежащее — сам компонент
    case 'COMPONENT_UNAVAILABLE': {
      const phrase = systemPhrase(action, t);
      if (!phrase) return describeGeneric(event, t);
      const subject = componentSubject(event, t);
      return withSubject(phrase, action === 'component.recovered'
        ? [subject, ...outageParts(details, t)]
        : [subject]);
    }
    // проверка целостности нашла нарушение: сколько строк не сходится с цепочкой
    case 'JOURNAL_INTEGRITY_FAILED': {
      const problems = countOf(details, 'problems');
      return problems === undefined
        ? t('activity.action.journalIntegrityFailed')
        : t('activity.action.journalIntegrityFailedProblems', { problems });
    }
    default:
      return describeGeneric(event, t);
  }
}

/** Запись событий этого типа ещё не реализована: включить нельзя, событий не будет. */
export function isTypeUnavailable(
  type: ActivityEventType | string,
  categories: ActivityCategorySettings[] | undefined,
): boolean {
  const category = categories?.find((item) => item.key === activityCategoryOf(type));
  return category?.capture_available === false;
}

/** Что в типе журнала нельзя изменить в интерфейсе. */
export interface ActivityCategoryLock {
  /** переключатель включения заблокирован */
  enabled: boolean;
  /** срок хранения заблокирован */
  retention: boolean;
}

/**
 * Обязательный тип нельзя выключить, поэтому его включённый переключатель заблокирован;
 * выключенный обязательный тип ещё можно включить — сервер отвергает только выключение.
 * Срок обязательного типа задан конфигурацией и в интерфейсе не меняется.
 */
export function activityCategoryLock(item: ActivityCategorySettings | undefined): ActivityCategoryLock {
  const pending = item?.capture_available === false;
  const mandatory = item?.mandatory === true;
  return {
    enabled: pending || (mandatory && Boolean(item?.enabled)),
    retention: pending || mandatory,
  };
}

/** Идентификатор в строке таблицы: первые восемь знаков длинного, целиком — короткого. */
export function shortId(value: string | undefined): string {
  return value && value.length > 12 ? `${value.slice(0, 8)}…` : value ?? '';
}

/** Лишние пробелы — прочь: параметр подписи мог оказаться пустым. */
function collapseSpaces(text: string): string {
  return text.replace(/\s{2,}/g, ' ').trim();
}

/** Первая буква — заглавная: название сущности стоит в начале предложения («Расписание: …»). */
function capitalize(text: string): string {
  return text && /^[a-zа-яё]/i.test(text) ? text.charAt(0).toUpperCase() + text.slice(1) : text;
}

export function presetFilters(preset: ActivityPreset, now: Date = new Date()): ActivityFilters {
  switch (preset) {
    case 'lastHour':
      return { from: new Date(now.getTime() - 60 * 60 * 1000).toISOString(), preset };
    case 'failedLogins':
      return { types: ['LOGIN_FAILED'], preset };
    case 'adminActions':
      return { types: ['ADMIN_SETTINGS_CHANGED', 'ADMIN_ROLE_CHANGED', 'ADMIN_USER_CHANGED', 'ADMIN_AUDIT_TOGGLED'], preset };
    case 'exports':
      return { types: ['EXPORT'], preset };
    case 'scheduled':
      return { types: ['SCHEDULER_MUTATION'], preset };
  }
}

/**
 * Границы периода, выбранного по дням: начало первых суток и конец последних, чтобы
 * выбранный день был виден целиком. Сутки — календарные в UTC: колонка времени показывает UTC,
 * и «13 декабря» в фильтре значит те же строки, что датированы 13.12 в таблице.
 * Сервер сравнивает границы включительно, а время событий хранит до микросекунды: поэтому
 * верхняя граница — последний микросекунд суток (…23:59:59.999999), а не последняя миллисекунда,
 * и события 23:59:59.999456 остаются в своём дне.
 */
export function dayRangeFilters(from: Date | null, to: Date | null): Pick<ActivityFilters, 'from' | 'to'> {
  const boundary = (day: Date, hours: number): string => {
    const minute = hours ? 59 : 0;
    const second = hours ? 59 : 0;
    const date = new Date(Date.UTC(day.getFullYear(), day.getMonth(), day.getDate(), hours, minute, second, hours ? 999 : 0));
    // Date знает время до миллисекунды — три знака микросекунд конца суток дописываются строкой
    return hours ? `${date.toISOString().slice(0, -1)}999Z` : date.toISOString();
  };
  return {
    from: from ? boundary(from, 0) : undefined,
    to: to ? boundary(to, 23) : undefined,
  };
}

/**
 * Дата границы периода по календарю UTC как «локальная» дата: её показывает выбор периода,
 * поэтому выбранное в нём число всегда совпадает с датой в колонке времени.
 */
export function utcCalendarDate(iso: string): Date {
  const date = new Date(iso);
  return new Date(date.getUTCFullYear(), date.getUTCMonth(), date.getUTCDate());
}

/**
 * Время события журнала — UTC с секундами и отметкой пояса, в каком поясе ни был бы браузер:
 * журнал читают из разных поясов и сверяют с хранилищем и выгрузкой, где время тоже в UTC.
 */
export function formatActivityTime(input: string | number | Date | null | undefined): string {
  if (input == null || input === '') return '—';
  const date = input instanceof Date ? input : new Date(input);
  if (Number.isNaN(date.getTime())) return '—';
  const pad = (part: number): string => String(part).padStart(2, '0');
  return `${pad(date.getUTCDate())}.${pad(date.getUTCMonth() + 1)}.${date.getUTCFullYear()} `
    + `${pad(date.getUTCHours())}:${pad(date.getUTCMinutes())}:${pad(date.getUTCSeconds())} UTC`;
}

export function isTypeDisabled(type: ActivityEventType | string, disabled: readonly string[] | undefined): boolean {
  return Boolean(disabled?.includes(activityCategoryOf(type)));
}

export interface FieldChange {
  field: string;
  old?: string | null;
  next?: string | null;
  /** секретное поле: видно, что изменилось, но не значение */
  concealed?: boolean;
}

function text(value: unknown): string | null {
  return value === null || value === undefined ? null : String(value);
}

/**
 * Собирает old → new из details: либо details.changes (роли, переключатели журнала),
 * либо сам details, где каждое поле — {old,new} (настройки платформы).
 */
export function extractFieldChanges(details: Record<string, unknown> | undefined): FieldChange[] {
  if (!details) return [];
  const source = details.changes !== undefined && details.changes !== null && typeof details.changes === 'object'
    ? details.changes as Record<string, unknown>
    : details;
  const changes: FieldChange[] = [];
  for (const [field, raw] of Object.entries(source)) {
    if (!raw || typeof raw !== 'object') continue;
    const value = raw as Record<string, unknown>;
    if ('old' in value || 'new' in value) {
      changes.push({ field, old: text(value.old), next: text(value.new) });
    } else if (value.changed === true) {
      changes.push({ field, concealed: true });
    }
  }
  return changes;
}

/** Строка карточки с названием: чем событие объясняет себя, чего не показывает разница полей. */
export interface ActivityNote {
  /** имя строки — ключ элемента карточки */
  key: 'blockReason' | 'cancelComment' | 'cause' | 'terminated';
  /** ключ перевода названия строки */
  label: string;
  /** текст строки; у счётчика — число */
  value: string;
  /** ключ details, который строка показывает: из сырого контекста карточки он уходит */
  detail: string;
}

/**
 * Что событие говорит о себе строками: причина блокировки, комментарий отмены запуска, причина и число
 * принудительно прерванных входов. Значения уже прошли маскировку на сервере.
 */
export function activityNotes(event: UserActivityEvent | null | undefined, t: ActivityLabel): ActivityNote[] {
  if (!event) return [];
  const details = event.details ?? {};
  const action = event.action ?? '';
  const notes: ActivityNote[] = [];
  // причина блокировки — запись журнала: у учётной записи для неё нет места
  if (action === 'admin.user.blocked' && detailText(details, 'reason')) {
    notes.push({ key: 'blockReason', label: 'activity.dBlockReason', value: detailText(details, 'reason'), detail: 'reason' });
  }
  if (action === 'run.cancelled' && detailText(details, 'comment')) {
    notes.push({ key: 'cancelComment', label: 'activity.dCancelComment', value: detailText(details, 'comment'), detail: 'comment' });
  }
  const cause = action === 'auth.session.terminated' ? terminationCause(detailText(details, 'cause'), t) : '';
  if (cause) {
    notes.push({ key: 'cause', label: 'activity.dReason', value: cause, detail: 'cause' });
  }
  // сколько входов прервала операция над учётной записью: блокировка, смена пароля — и само завершение входов
  if (event.event_type === 'ADMIN_USER_CHANGED' || action === 'auth.session.terminated') {
    const terminated = countOf(details, 'sessions_terminated');
    if (terminated !== undefined) {
      notes.push({ key: 'terminated', label: 'activity.dTerminated', value: String(terminated), detail: 'sessions_terminated' });
    }
  }
  return notes;
}

export function hasActiveFilters(filters: ActivityFilters): boolean {
  return Boolean(filters.q || (filters.types?.length ?? 0) > 0 || filters.result || filters.from || filters.to
    || filters.user || filters.project_id || filters.entity_type || filters.entity_id);
}

const RESULTS: readonly string[] = ['SUCCESS', 'FAILURE', 'DENIED'];

/** Параметры запроса и адреса страницы из фильтров — одни и те же: адрес выборки читается как запрос. */
function filterParams(filters: ActivityFilters): URLSearchParams {
  const effective = effectiveFilters(filters);
  const params = new URLSearchParams();
  if (effective.types?.length) params.set('types', effective.types.join(','));
  if (effective.q?.trim()) params.set('q', effective.q.trim());
  if (effective.result) params.set('result', effective.result);
  if (effective.from) params.set('from', effective.from);
  if (effective.to) params.set('to', effective.to);
  if (filters.user) params.set('user', filters.user);
  if (filters.project_id) params.set('project_id', filters.project_id);
  if (filters.entity_type) params.set('entity_type', filters.entity_type);
  if (filters.entity_id) params.set('entity_id', filters.entity_id);
  return params;
}

/**
 * Действующие фильтры выборки: чего в них не задано явно, берётся у быстрого фильтра. Так ссылка
 * с одним `preset=` («неудачные входы») отбирает так же, как его кнопка, а адрес остаётся коротким;
 * период «за последний час» отсчитывается от текущего времени при каждом запросе.
 */
export function effectiveFilters(filters: ActivityFilters, now: Date = new Date()): ActivityFilters {
  if (!filters.preset) return filters;
  const own = presetFilters(filters.preset, now);
  return {
    ...filters,
    types: filters.types?.length ? filters.types : own.types,
    from: filters.from ?? own.from,
  };
}

export function buildActivityQuery(filters: ActivityFilters, cursor: string | null = null, limit?: number): URLSearchParams {
  const params = filterParams(filters);
  if (cursor) params.set('cursor', cursor);
  if (limit) params.set('limit', String(limit));
  return params;
}

/** Столько страниц выборки адрес может требовать развернуть: 10 000 строк — предел выгрузки журнала. */
export const MAX_OPEN_PAGES = 200;

/** Одна страница выборки, если адрес не говорит другого. */
export const FIRST_PAGE = 1;

/** Адрес страницы с фильтрами выборки и числом открытых страниц; пустые фильтры оставляют адрес чистым. */
export function buildActivitySearch(filters: ActivityFilters, pages: number = FIRST_PAGE): URLSearchParams {
  const params = filterParams(filters);
  if (filters.preset) params.set('preset', filters.preset);
  if (pages > FIRST_PAGE) params.set('pages', String(pages));
  return params;
}

/**
 * Фильтры из адреса страницы. Неизвестные значения отбрасываются: сервер ответил бы на них 400,
 * а ссылка должна открываться. Порядок ключей — как в buildActivitySearch: фильтры сравниваются как строки.
 */
export function parseActivitySearch(params: URLSearchParams): ActivityFilters {
  const filters: ActivityFilters = {};
  const value = (key: string): string => (params.get(key) ?? '').trim();
  const types = [...new Set(value('types').split(','))]
    .filter((type): type is ActivityEventType => (ACTIVITY_EVENT_TYPES as readonly string[]).includes(type));
  if (types.length) filters.types = types;
  if (value('q')) filters.q = value('q');
  if (RESULTS.includes(value('result'))) filters.result = value('result') as ActivityResult;
  // Instant.parse сервера принимает только UTC («…Z»)
  for (const bound of ['from', 'to'] as const) {
    const boundValue = value(bound);
    if (/^\d{4}-\d{2}-\d{2}T.*(?:Z|\+00:00)$/.test(boundValue) && Number.isFinite(Date.parse(boundValue))) {
      filters[bound] = boundValue;
    }
  }
  if ((ACTIVITY_PRESETS as readonly string[]).includes(value('preset'))) filters.preset = value('preset') as ActivityPreset;
  for (const key of ['user', 'project_id', 'entity_type', 'entity_id'] as const) {
    if (value(key)) filters[key] = value(key);
  }
  return filters;
}

/** Число открытых страниц из адреса: целое от единицы до MAX_OPEN_PAGES, иначе одна страница. */
export function activityPagesFromSearch(params: URLSearchParams): number {
  const raw = (params.get('pages') ?? '').trim();
  const pages = Number(raw);
  return /^\d+$/.test(raw) && pages > FIRST_PAGE ? Math.min(pages, MAX_OPEN_PAGES) : FIRST_PAGE;
}

/** Даёт ли адрес те же фильтры: фильтры хранятся в канонической форме, поэтому достаточно строки. */
export function sameActivityFilters(left: ActivityFilters, right: ActivityFilters): boolean {
  return JSON.stringify(left) === JSON.stringify(right);
}

/** Адрес выборки журнала — для ссылок «история сущности» и «история проекта» в карточке события. */
export function activityHistoryPath(filters: ActivityFilters): string {
  const query = buildActivitySearch(filters).toString();
  return `/user-activity${query ? `?${query}` : ''}`;
}

/** Страница «Показать ещё»: строки дедуплицируются по seq, новые не уступают старым. */
export function mergeActivityEvents(
  existing: UserActivityEvent[],
  incoming: UserActivityEvent[],
  append: boolean,
): UserActivityEvent[] {
  if (!append) return incoming;
  const seen = new Set(existing.map((event) => event.seq));
  return [...existing, ...incoming.filter((event) => !seen.has(event.seq))];
}
