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
  'EXPORT', 'JOURNAL_ACCESSED', 'JOURNAL_PURGED', 'JOURNAL_ARCHIVED',
  'API_KEY_USED',
  'RUN_EVENT', 'GATE_EVENT', 'AGENT_EVENT', 'PUBLICATION_EVENT', 'INTEGRATION_CALL', 'AUDIT_DELIVERY_FAILED',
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
  API_KEY_USED: 'api_key_used',
  RUN_EVENT: 'system', GATE_EVENT: 'system', AGENT_EVENT: 'system', PUBLICATION_EVENT: 'system',
  INTEGRATION_CALL: 'system', AUDIT_DELIVERY_FAILED: 'system',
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
    // строки журнала удалены; журнал недосчитался событий
    case 'JOURNAL_PURGED':
    case 'AUDIT_DELIVERY_FAILED':
      return 'warn';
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

function label(t: ActivityLabel, key: string, fallback: string): string {
  const text = t(key);
  return text && text !== key ? text : fallback;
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
  return t('activity.action.generic', {
    entity: capitalize(entity),
    action: label(t, `activity.verb.${verb}`, humanize(verb)),
  });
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

/** Системное действие → ключ фразы. Действия вне таблицы получают общую подпись по сущности и глаголу. */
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
  'run.node_started': 'activity.action.runNodeStarted',
  'run.node_failed': 'activity.action.runNodeFailed',
  'run.node_cancelled': 'activity.action.runNodeCancelled',
  'gate.opened': 'activity.action.gateOpened',
  'agent.invocation_started': 'activity.action.agentInvocationStarted',
  'agent.invocation_finished': 'activity.action.agentInvocationFinished',
  'agent.session_selected': 'activity.action.agentSessionSelected',
  'agent.token_usage': 'activity.action.agentTokenUsage',
  'publication.started': 'activity.action.publicationStarted',
  'publication.commit_succeeded': 'activity.action.publicationCommitSucceeded',
  'publication.pr_succeeded': 'activity.action.publicationPrSucceeded',
  'publication.push_succeeded': 'activity.action.publicationPushSucceeded',
  'publication.pr_group_merged': 'activity.action.publicationPrGroupMerged',
  'publication.pr_group_rejected': 'activity.action.publicationPrGroupRejected',
  'publication.failed': 'activity.action.publicationFailed',
  'audit.delivery_lost': 'activity.action.deliveryLost',
  'audit.delivery_recovered': 'activity.action.deliveryRecovered',
  'user_activity.list': 'activity.action.journalAccessed',
  'user_activity.summary': 'activity.action.journalSummaryAccessed',
};

function systemPhrase(action: string, t: ActivityLabel): string {
  const key = SYSTEM_ACTION_KEYS[action];
  return key ? t(key) : '';
}

/** Чем уточняется событие запуска: узел, переход, модель, коммит, PR, ветка, этап. */
function runEventSubjects(action: string, details: Record<string, unknown>, t: ActivityLabel): string[] {
  const part = (key: string, field: string): string => subjectPart(key, detailText(details, field), t);
  switch (action) {
    case 'run.node_started':
    case 'run.node_failed':
    case 'run.node_cancelled':
    case 'agent.invocation_finished':
    case 'agent.token_usage':
      return [part('activity.subject.node', 'node_id')];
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

/** Очистка журнала: причина (срок хранения, переполнение) известна — называем её. */
function journalPurgeText(details: Record<string, unknown>, t: ActivityLabel): string {
  const reason = detailText(details, 'reason');
  return reason
    ? t('activity.action.journalPurgedReason', { reason: label(t, `activity.reason.${reason}`, humanize(reason)) })
    : t('activity.action.journalPurged');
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
  const entity = activityEntityLabel(event.entity_type, t) || resourceOf(event.action ?? '');
  return entity
    ? withVolume(t('activity.action.viewResource', { entity }), countOf(details, 'records_number'), t)
    : describeGeneric(event, t);
}

/** Одно предложение о том, что произошло: им заполняется колонка «Действие». */
export function describeActivityEvent(event: UserActivityEvent, t: ActivityLabel): string {
  const details = event.details ?? {};
  const title = event.entity_title ?? '';
  const action = event.action ?? '';
  switch (event.event_type) {
    case 'LOGIN':
      return t('activity.action.login');
    case 'LOGIN_FAILED':
      return t('activity.action.loginFailed', { username: detailText(details, 'attempted_username') || event.user_id });
    case 'LOGOUT':
      return t('activity.action.logout');
    case 'SESSION_EXPIRED':
      return t('activity.action.sessionExpired');
    case 'SCHEDULER_MUTATION':
      return t('activity.action.scheduledLaunch', { flow: detailText(details, 'flow') || title });
    case 'SECRET_VIEW':
      if (action === 'api_key.created') return t('activity.action.apiKeyCreated', { name: title });
      if (action === 'api_key.create_failed') return t('activity.action.apiKeyCreateFailed', { name: title });
      if (action.endsWith('.rotated')) return t('activity.action.callbackTokenRotated', { name: title });
      if (action.endsWith('.reissued')) return t('activity.action.callbackTokenReissued', { name: title });
      return t('activity.action.callbackTokenCreated', { name: title });
    case 'ADMIN_SETTINGS_CHANGED':
      return t('activity.action.settingsChanged', { section: settingsSection(action) });
    case 'ADMIN_ROLE_CHANGED':
      return t('activity.action.roleChanged', { name: title });
    case 'ADMIN_USER_CHANGED':
      if (action === 'admin.user.blocked') return t('activity.action.userBlocked', { name: title });
      if (action === 'admin.user.unblocked') return t('activity.action.userUnblocked', { name: title });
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
      // маршрут неизвестен (отказ до подбора обработчика) — остаётся только метод запроса
      const request = /^http\.([a-z]+)$/.exec(action);
      if (request?.[1]) {
        return t('activity.action.accessDeniedRequest', { method: (event.http_method || request[1]).toUpperCase() });
      }
      return t('activity.action.accessDenied', {
        target: activityEntityLabel(event.entity_type, t) || resourceOf(action),
      });
    }
    case 'USER_VIEW':
      return describeView(event, t);
    // события запуска, гейта, агента и публикации относятся к одному запуску — он и есть подлежащее
    case 'RUN_EVENT':
    case 'GATE_EVENT':
    case 'AGENT_EVENT':
    case 'PUBLICATION_EVENT': {
      const phrase = systemPhrase(action, t);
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
    case 'JOURNAL_ACCESSED': {
      const phrase = systemPhrase(action, t);
      return phrase ? withVolume(phrase, countOf(details, 'records_number'), t) : describeGeneric(event, t);
    }
    case 'JOURNAL_PURGED':
    case 'JOURNAL_ARCHIVED': {
      const text = event.event_type === 'JOURNAL_PURGED' ? journalPurgeText(details, t) : t('activity.action.journalArchived');
      return withVolume(text, countOf(details, 'rows'), t);
    }
    case 'AUDIT_DELIVERY_FAILED': {
      const phrase = systemPhrase(action, t);
      return phrase || describeGeneric(event, t);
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
 * выбранный день был виден целиком. Сервер сравнивает границы включительно.
 */
export function dayRangeFilters(from: Date | null, to: Date | null): Pick<ActivityFilters, 'from' | 'to'> {
  const boundary = (day: Date, hours: number): string => {
    const date = new Date(day.getFullYear(), day.getMonth(), day.getDate(), hours, hours ? 59 : 0, hours ? 59 : 0, hours ? 999 : 0);
    return date.toISOString();
  };
  return {
    from: from ? boundary(from, 0) : undefined,
    to: to ? boundary(to, 23) : undefined,
  };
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

export function hasActiveFilters(filters: ActivityFilters): boolean {
  return Boolean(filters.q || (filters.types?.length ?? 0) > 0 || filters.result || filters.from || filters.to);
}

export function buildActivityQuery(filters: ActivityFilters, cursor: string | null = null, limit?: number): URLSearchParams {
  const params = new URLSearchParams();
  if (filters.types?.length) params.set('types', filters.types.join(','));
  if (filters.q?.trim()) params.set('q', filters.q.trim());
  if (filters.result) params.set('result', filters.result);
  if (filters.from) params.set('from', filters.from);
  if (filters.to) params.set('to', filters.to);
  if (cursor) params.set('cursor', cursor);
  if (limit) params.set('limit', String(limit));
  return params;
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
