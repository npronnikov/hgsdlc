/**
 * Словарь событий журнала действий — ручная копия словаря backend: какие типы и имена действий (`action`)
 * журнал пишет сейчас.
 *
 * Ничего не читает из backend и автоматически не сверяется. При изменении состава событий сверить вручную:
 *   - типы — enum `UserActivityType` модуля `backend/modules/user-activity-api`;
 *   - фиксированные имена действий — фабрики `*Activity` и `AuthActivity` там же и точки захвата модуля
 *     `backend/modules/user-activity` (имена — строковые литералы у `.action(`);
 *   - имена, выводимые из пути запроса, — `UserActivityRoutes.action`, `namedAction` и `viewAction`.
 *
 * Словарь — единственный источник для `describeActivityEvent` (ключ фразы фиксированного действия) и для
 * теста покрытия в `activityModel.test.ts`: у каждого элемента должен быть перевод в обеих локалях,
 * а неизвестное действие должно уходить на запасную подпись, названную словарём.
 */
import type { ActivityEventType } from './types';

/** Фиксированное действие: его имя пишет точка захвата backend, а фраза — один ключ переводов. */
export interface FixedAction {
  readonly action: string;
  /** ключ фразы в переводах; формы множественного числа — `_one`, `_few`, `_many`, `_other` того же ключа */
  readonly key: string;
}

/**
 * Имя, выводимое из пути запроса. Перечислены не все имена — их бесконечно много, — а шаблоны, по которым
 * backend их строит; пример для каждого берётся с действующего маршрута.
 */
export interface RouteTemplate {
  /** как backend выводит имя из пути; переменные части — в угловых скобках */
  readonly pattern: string;
  /** имя, которое пишет действующий маршрут */
  readonly example: string;
  /** ключ фразы, которым читается пример */
  readonly key: string;
  /** тип сущности, который `UserActivityRoutes.entityType` выводит из того же пути */
  readonly entityType?: string;
  /** сведения, без которых пример читался бы другой фразой (например, вид просмотра) */
  readonly details?: Readonly<Record<string, unknown>>;
}

/** Чем подписывается строка с действием, которого словарь не знает. */
export type UnknownAction =
  /** вид события один: фраза та же, имя действия её не меняет */
  | { readonly kind: 'typePhrase'; readonly key: string }
  /** действие маршрута: предложение по сущности и глаголу («Расписание: пауза») */
  | { readonly kind: 'generic' }
  /** системное событие: название типа, без технического кода вперемешку с текстом */
  | { readonly kind: 'typeLabel' };

export interface EventTypeVocabulary {
  readonly type: ActivityEventType;
  /** фиксированные имена действий — их пишут точки захвата, а не путь запроса */
  readonly actions: readonly FixedAction[];
  /** имена, которые backend выводит из пути запроса; тип без них пишет только фиксированные */
  readonly routes?: readonly RouteTemplate[];
  readonly unknown: UnknownAction;
}

const TYPE_LABEL: UnknownAction = { kind: 'typeLabel' };
const GENERIC: UnknownAction = { kind: 'generic' };
const phrase = (key: string): UnknownAction => ({ kind: 'typePhrase', key });

/** Порядок типов — как в enum backend. */
export const EVENT_VOCABULARY: readonly EventTypeVocabulary[] = [
  {
    type: 'LOGIN',
    // вход по паролю и вход по токену внешнего провайдера
    actions: [{ action: 'auth.login', key: 'activity.action.login' }],
    unknown: phrase('activity.action.login'),
  },
  {
    type: 'LOGIN_FAILED',
    // отклонённый вход (пароль, токен провайдера); отклонённый токен сессии — тоже неудачная попытка войти
    actions: [
      { action: 'auth.login', key: 'activity.action.loginFailed' },
      { action: 'auth.session.rejected', key: 'activity.action.sessionRejected' },
    ],
    unknown: phrase('activity.action.loginFailed'),
  },
  {
    type: 'LOGOUT',
    actions: [{ action: 'auth.logout', key: 'activity.action.logout' }],
    unknown: phrase('activity.action.logout'),
  },
  {
    type: 'ACCESS_DENIED',
    // отказ на любом маршруте, чтение включительно; вид отказа (роль, чужой объект, запрос без входа) — код в details
    actions: [],
    routes: [
      // маршрут неизвестен: запрос отброшен экраном security-цепочки или ушёл без входа
      { pattern: 'http.<метод запроса>', example: 'http.get', key: 'activity.action.accessDeniedRequest' },
      // отказ на известном маршруте — сущность названа путём
      { pattern: '<действие маршрута>', example: 'projects.get', key: 'activity.action.accessDeniedEntity', entityType: 'project' },
    ],
    unknown: phrase('activity.action.accessDeniedRequest'),
  },
  {
    type: 'USER_MUTATION',
    // запрос изменения через API: имя действия выводится из пути, направление операции — из тела запроса
    actions: [],
    routes: [
      { pattern: '<ресурс>.create', example: 'projects.create', key: 'activity.action.created', entityType: 'project' },
      { pattern: '<ресурс>.update', example: 'projects.update', key: 'activity.action.updated', entityType: 'project' },
      { pattern: '<ресурс>.delete', example: 'projects.delete', key: 'activity.action.deleted', entityType: 'project' },
      // операция названа последним сегментом пути — глагол метода в имя не входит
      { pattern: '<ресурс>.<операция>', example: 'run_schedules.pause', key: 'activity.action.generic', entityType: 'run_schedule' },
      { pattern: 'run_schedules.trigger', example: 'run_schedules.trigger', key: 'activity.action.scheduleTriggered', entityType: 'run_schedule' },
      // создание и изменение профиля запуска: направление называет тело запроса
      { pattern: 'projects.<id>.launch_profiles.create | .update', example: 'projects.launch_profiles.update', key: 'activity.action.updated', entityType: 'launch_profile' },
      { pattern: 'projects.<id>.mcp_servers.create', example: 'projects.mcp_servers.create', key: 'activity.action.created', entityType: 'mcp_server' },
      // включение и отключение сервера MCP: направление называет тело запроса; без него (тело не прочитано) имя остаётся …enabled
      { pattern: '<…>.mcp_servers.enable | .disable', example: 'projects.mcp_servers.disable', key: 'activity.action.disabled', entityType: 'mcp_server' },
      // доступ product owner к профилю запуска: выдачу и снятие называет тело запроса
      { pattern: '<…>.product_owner_access.grant | .revoke', example: 'projects.launch_profiles.product_owner_access.grant', key: 'activity.action.accessGranted', entityType: 'launch_profile' },
      { pattern: 'projects.<id>.publication_templates.create | .update | .delete | .reset', example: 'projects.publication_templates.reset', key: 'activity.action.generic', entityType: 'project' },
      // внешний API: префикс и версия external/v1 в имя не входят
      { pattern: 'runs.launch.create', example: 'runs.launch.create', key: 'activity.action.created', entityType: 'run' },
    ],
    unknown: GENERIC,
  },
  {
    type: 'ASSISTANT_REQUEST',
    actions: [{ action: 'assistant.request', key: 'activity.action.assistantRequest' }],
    unknown: phrase('activity.action.assistantRequest'),
  },
  {
    type: 'ASSISTANT_DECIDED',
    // решение (accept, decline) называет тело запроса: принято — assistantAccepted, иначе assistantDeclined
    actions: [{ action: 'assistant.proposal.decided', key: 'activity.action.assistantAccepted' }],
    unknown: phrase('activity.action.assistantAccepted'),
  },
  {
    type: 'USER_VIEW',
    // чтение через API по явному правилу: содержимое запуска и гейта, переписка, записи каталога; списки журнал не пишет
    actions: [],
    routes: [
      { pattern: '<ресурс>.get', example: 'projects.get', key: 'activity.action.viewResource', entityType: 'project' },
      // последний буквальный сегмент стоит после переменной пути — глагол метода в имя не входит
      { pattern: '<ресурс>.<раздел>', example: 'runs.audit', key: 'activity.action.viewLog', details: { view_kind: 'log', section: 'audit' } },
      // чтение через POST — без глагола изменения
      { pattern: '<ресурс>.<проверка | предпросмотр>', example: 'flows.validate', key: 'activity.action.viewResource' },
    ],
    unknown: phrase('activity.action.viewResource'),
  },
  {
    type: 'ADMIN_SETTINGS_CHANGED',
    // команда рабочему узлу — действие администратора, объект — узел из тела запроса
    actions: [
      { action: 'runtime.server_state.workers.drain', key: 'activity.action.workerDrained' },
      { action: 'runtime.server_state.workers.shutdown', key: 'activity.action.workerShutdown' },
      { action: 'runtime.server_state.workers.recovery.confirm', key: 'activity.action.workerRecoveryConfirmed' },
    ],
    routes: [
      // маршрут /api/settings/…: раздел настроек или названная в пути сущность
      { pattern: 'settings.<раздел>.create | .update | .delete', example: 'settings.scm_providers.create', key: 'activity.action.settingsChanged', entityType: 'scm_provider' },
      // операции с API-ключами: создание и удаление ключа — тоже маршрут настроек
      { pattern: 'settings.api_keys.create | .delete', example: 'settings.api_keys.create', key: 'activity.action.settingsChanged', entityType: 'api_key' },
      // сервер MCP включён или выключен из общих настроек: направление названо самим действием
      { pattern: 'settings.<…>.mcp_servers.enable | .disable', example: 'settings.mcp_servers.enable', key: 'activity.action.enabled', entityType: 'mcp_server' },
      // определение команды меняет администратор — как её состав и роли; имя — как у всякого действия маршрута
      { pattern: 'admin.teams.create | .update', example: 'admin.teams.create', key: 'activity.action.created', entityType: 'team' },
    ],
    unknown: GENERIC,
  },
  {
    type: 'ADMIN_USER_CHANGED',
    // изменение учётных записей: успех и неудачу запроса пишет перехватчик именем маршрута
    actions: [],
    routes: [
      { pattern: 'admin.users.<create | .update | .delete | .password>', example: 'admin.users.create', key: 'activity.action.created', entityType: 'user' },
    ],
    unknown: GENERIC,
  },
  {
    type: 'ADMIN_AUDIT_TOGGLED',
    // переключатели журнала: изменение и отклонённая попытка; действующая политика — событием при старте экземпляра
    actions: [
      { action: 'audit.category.updated', key: 'activity.action.auditToggled' },
      { action: 'audit.category.rejected', key: 'activity.action.auditRejected' },
      { action: 'audit.policy.applied', key: 'activity.action.auditPolicyApplied' },
    ],
    unknown: phrase('activity.action.auditToggled'),
  },
  {
    type: 'EXPORT',
    actions: [{ action: 'user_activity.export.csv', key: 'activity.action.export' }],
    unknown: phrase('activity.action.export'),
  },
  {
    type: 'JOURNAL_ACCESSED',
    actions: [
      { action: 'user_activity.list', key: 'activity.action.journalAccessed' },
      { action: 'user_activity.summary', key: 'activity.action.journalSummaryAccessed' },
    ],
    unknown: TYPE_LABEL,
  },
  {
    type: 'JOURNAL_PURGED',
    actions: [{ action: 'journal.purged', key: 'activity.action.journalPurged' }],
    unknown: phrase('activity.action.journalPurged'),
  },
  {
    type: 'JOURNAL_ARCHIVED',
    actions: [{ action: 'journal.archived', key: 'activity.action.journalArchived' }],
    unknown: phrase('activity.action.journalArchived'),
  },
  {
    type: 'API_KEY_USED',
    actions: [
      { action: 'api_key.authenticated', key: 'activity.action.apiKeyUsed' },
      { action: 'api_key.authentication_failed', key: 'activity.action.apiKeyAuthenticationFailed' },
    ],
    unknown: phrase('activity.action.apiKeyUsed'),
  },
  {
    type: 'AUDIT_DELIVERY_FAILED',
    // итог сбоя доставки: потеря событий и восстановление записи
    actions: [
      { action: 'audit.delivery_lost', key: 'activity.action.deliveryLost' },
      { action: 'audit.delivery_recovered', key: 'activity.action.deliveryRecovered' },
    ],
    unknown: TYPE_LABEL,
  },
];

const BY_TYPE: ReadonlyMap<string, EventTypeVocabulary> = new Map(EVENT_VOCABULARY.map((item) => [item.type, item]));

/**
 * Ключ фразы события: у фиксированного действия — его ключ; у типа с одной фразой на любое действие — эта фраза.
 * Пусто, когда действие выведено из маршрута или словарю неизвестно: такие строки подписывают шаблоны.
 */
export function phraseOf(type: string, action: string): string {
  const vocabulary = BY_TYPE.get(type);
  if (!vocabulary) return '';
  return vocabulary.actions.find((item) => item.action === action)?.key
    ?? (vocabulary.unknown.kind === 'typePhrase' ? vocabulary.unknown.key : '');
}
