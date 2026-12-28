/**
 * Чистые функции журнала действий: подписи типов, описания событий, пресеты
 * и сборка строки запроса. Без сети — api/ пользуется этими же функциями.
 *
 * Какое событие какой фразой подписывается, решает словарь eventVocabulary.ts: ключ фразы фиксированного
 * действия берётся оттуда, а действия, выведенные из пути запроса, читаются шаблонами «сущность — глагол».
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
import { phraseOf } from './eventVocabulary';

export const ACTIVITY_EVENT_TYPES: readonly ActivityEventType[] = [
  'LOGIN', 'LOGIN_FAILED', 'LOGOUT', 'ACCESS_DENIED',
  'USER_MUTATION', 'ASSISTANT_REQUEST', 'ASSISTANT_DECIDED',
  'USER_VIEW',
  'ADMIN_SETTINGS_CHANGED', 'ADMIN_USER_CHANGED', 'ADMIN_AUDIT_TOGGLED',
  'EXPORT', 'JOURNAL_ACCESSED', 'JOURNAL_PURGED', 'JOURNAL_ARCHIVED',
  'API_KEY_USED', 'AUDIT_DELIVERY_FAILED',
];

export const ACTIVITY_CATEGORY_KEYS: readonly ActivityCategoryKey[] = [
  'auth', 'user_mutation', 'assistant', 'user_view', 'admin', 'export', 'api_key_used',
  'system',
];

const CATEGORY_OF_TYPE: Record<ActivityEventType, ActivityCategoryKey> = {
  LOGIN: 'auth', LOGIN_FAILED: 'auth', LOGOUT: 'auth', ACCESS_DENIED: 'auth',
  USER_MUTATION: 'user_mutation',
  ASSISTANT_REQUEST: 'assistant', ASSISTANT_DECIDED: 'assistant',
  USER_VIEW: 'user_view',
  ADMIN_SETTINGS_CHANGED: 'admin', ADMIN_USER_CHANGED: 'admin', ADMIN_AUDIT_TOGGLED: 'admin',
  EXPORT: 'export', JOURNAL_ACCESSED: 'export', JOURNAL_PURGED: 'export', JOURNAL_ARCHIVED: 'export',
  API_KEY_USED: 'api_key_used',
  AUDIT_DELIVERY_FAILED: 'system',
};

/** Что видит обычный пользователь в «Моих действиях». */
export const ACTIVITY_PRESETS: readonly ActivityPreset[] = [
  'lastHour', 'failedLogins', 'adminActions', 'exports',
];

export type ActivityTone = 'ok' | 'warn' | 'err' | 'info' | 'neutral';

export type ActivityLabel = (key: string, options?: Record<string, unknown>) => string;

export function activityCategoryOf(type: ActivityEventType | string): ActivityCategoryKey {
  return CATEGORY_OF_TYPE[type as ActivityEventType] ?? 'user_mutation';
}

export function activityTypeTone(type: ActivityEventType | string): ActivityTone {
  switch (type) {
    case 'LOGIN':
    case 'ASSISTANT_REQUEST':
    case 'ASSISTANT_DECIDED':
    case 'EXPORT':
      return 'info';
    // работа платформы без действия человека
    case 'JOURNAL_ACCESSED':
    case 'JOURNAL_ARCHIVED':
      return 'info';
    case 'LOGIN_FAILED':
      return 'err';
    // попытка обратиться к ресурсу без прав — того же ряда, что и неудачный вход
    case 'ACCESS_DENIED':
      return 'err';
    case 'USER_MUTATION':
    case 'ADMIN_SETTINGS_CHANGED':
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

/** Неизвестное действие системного типа подписывается названием типа; технический код остаётся строкой под подписью. */
function typePhrase(event: UserActivityEvent, t: ActivityLabel): string {
  return label(t, `activity.type.${event.event_type}`, humanize(event.event_type));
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
 * Просмотр — факт без содержимого: что открыли (журнал, файл, переписку или ресурс)
 * и сколько записей увидели. Списки и разделы администрирования журнал не пишет.
 */
function describeView(event: UserActivityEvent, t: ActivityLabel): string {
  const details = event.details ?? {};
  const kind = detailText(details, 'view_kind');
  // раздел лежит в details.section; в описании контракта поле названо view_section — читаем оба
  const section = detailText(details, 'section') || detailText(details, 'view_section');
  if (section && kind === 'log') {
    const text = t('activity.action.viewLog', { section: viewSectionLabel(section, t) });
    return withVolume(text, countOf(details, 'records_number'), t);
  }
  // тип сущности, выведенный из пути («pending» у списка предложений), ничего не называет — тогда читается ресурс маршрута
  const entity = (hasEntityName(event.entity_type, t) ? activityEntityLabel(event.entity_type, t) : '') || resourceOf(event.action ?? '');
  return entity
    ? withVolume(t('activity.action.viewResource', { entity }), countOf(details, 'records_number'), t)
    : describeGeneric(event, t);
}

/** Маршрут настроек платформы: действие его запроса начинается с имени раздела настроек. */
const SETTINGS_PREFIX = 'settings.';

/**
 * Одно предложение о том, что произошло: им заполняется колонка «Действие».
 *
 * В предложение подставляются только имена — название или логин из сущности события, число из сведений, —
 * и только через параметры перевода. Журнал не хранит свободный текст: коды сведений читаются словами
 * словаря либо остаются контекстом карточки.
 */
export function describeActivityEvent(event: UserActivityEvent, t: ActivityLabel): string {
  const details = event.details ?? {};
  const title = event.entity_title ?? '';
  const action = event.action ?? '';
  // ключ фразы из словаря: у фиксированного действия и у типа с одной фразой; пусто — действие маршрута либо неизвестное
  const key = phraseOf(event.event_type, action);
  switch (event.event_type) {
    case 'LOGIN':
    case 'LOGOUT':
    case 'ASSISTANT_REQUEST':
      return t(key);
    case 'LOGIN_FAILED':
      return t(key, { username: detailText(details, 'attempted_username') || event.user_id });
    case 'API_KEY_USED':
      // имя ключа есть не у всякого отказа (неизвестный или неверно оформленный ключ) — фраза отказа и без него полная
      return t(key, { name: title });
    case 'EXPORT':
      return t(key, { count: Number(details.rows ?? 0) });
    case 'ASSISTANT_DECIDED':
      return t(details.decision === 'accepted' ? key : 'activity.action.assistantDeclined');
    case 'ADMIN_SETTINGS_CHANGED': {
      // команда рабочему узлу: подлежащее — узел из тела запроса
      if (key) {
        return withSubject(t(key), [subjectPart('activity.subject.worker', title || event.entity_id || '', t)]);
      }
      // запись маршрута настроек: раздел настроек либо названная в пути сущность; прочее (определение команды) — действие маршрута
      if (!action.startsWith(SETTINGS_PREFIX)) return describeGeneric(event, t);
      // сервер MCP включён или выключен из общих настроек: направление названо самим действием
      const switched = switchPhrase(action, activityEntityLabel(event.entity_type, t), t);
      return switched || t('activity.action.settingsChanged', { section: settingsSection(action) });
    }
    case 'ADMIN_USER_CHANGED':
      // запрос к учётным записям (успех и неудача) пишет перехватчик именем маршрута — оно читается как всякое действие маршрута
      return key ? t(key, { name: title }) : describeGeneric(event, t);
    case 'ADMIN_AUDIT_TOGGLED':
      return t(key, { category: activityCategoryLabel(detailText(details, 'category'), t) });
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
    // доступ к журналу: известное действие — своя фраза, иначе название типа
    case 'JOURNAL_ACCESSED':
      return withVolume(key ? t(key) : typePhrase(event, t), countOf(details, 'records_number'), t);
    case 'JOURNAL_PURGED':
    case 'JOURNAL_ARCHIVED': {
      // очистка и архивация подписываются типом — действия могут уточняться
      const text = event.event_type === 'JOURNAL_PURGED' ? journalPurgeText(details, t) : t(key);
      return withVolume(text, countOf(details, 'rows'), t);
    }
    case 'AUDIT_DELIVERY_FAILED':
      return key ? t(key) : typePhrase(event, t);
    default:
      return describeGeneric(event, t);
  }
}

/**
 * Подпись события — колонка «Действие» и заголовок карточки. Строке без контекста (её видит не аудитор)
 * подходит только название типа: во фразе о событии остались бы пустые имена. Технический код действия
 * остаётся под подписью и в том, и в другом виде.
 */
export function activityEventCaption(event: UserActivityEvent, masked: boolean, t: ActivityLabel): string {
  return masked ? activityTypeLabel(event.event_type, t) : describeActivityEvent(event, t);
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
      return { types: ['ADMIN_SETTINGS_CHANGED', 'ADMIN_USER_CHANGED', 'ADMIN_AUDIT_TOGGLED'], preset };
    case 'exports':
      return { types: ['EXPORT'], preset };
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
  key: 'terminated';
  /** ключ перевода названия строки */
  label: string;
  /** текст строки; у счётчика — число */
  value: string;
  /** ключ details, который строка показывает: из сырого контекста карточки он уходит */
  detail: string;
}

/**
 * Что событие говорит о себе строкой: число принудительно прерванных входов.
 * Значения уже прошли маскировку на сервере.
 */
export function activityNotes(event: UserActivityEvent | null | undefined, _t: ActivityLabel): ActivityNote[] {
  if (!event) return [];
  const details = event.details ?? {};
  const notes: ActivityNote[] = [];
  // сколько входов прервала операция над учётной записью: блокировка, смена пароля
  if (event.event_type === 'ADMIN_USER_CHANGED') {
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

/**
 * Фильтры контекста: поиск и выборка по пользователю, проекту и сущности отвечают на вопрос «кто и над чем».
 * Тому, кто видит только факт записи (не аудитор), сервер отвечает на них 403 — поэтому они приходят
 * только ссылкой или от руки и снимаются до запроса. Типы, результат, период и пресет говорят о самом
 * событии и остаются.
 */
const CONTEXT_FILTER_KEYS = ['q', 'user', 'project_id', 'entity_type', 'entity_id'] as const;

/** Та же выборка без фильтров контекста: для читателя, которому сервер отдаёт только факт записи событий. */
export function withoutContextFilters(filters: ActivityFilters): ActivityFilters {
  const fact: ActivityFilters = { ...filters };
  for (const key of CONTEXT_FILTER_KEYS) delete fact[key];
  return fact;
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

/** Строк на странице журнала по умолчанию и варианты, которые предлагает пагинатор, — как в списке запусков. */
export const ACTIVITY_PAGE_SIZE = 50;
export const ACTIVITY_PAGE_SIZE_OPTIONS = [10, 20, 50, 100];

/**
 * Параметры запроса страницы журнала: фильтры выборки и постраничное листание — номер страницы
 * с нуля и размер (`page`, `size`), как в списке запусков. Номер передаётся всегда, и для первой
 * страницы: только по нему сервер отвечает общим числом строк выборки (`total`), без него он
 * листает прежним способом, по курсору. Размер по умолчанию в запрос не пишется.
 */
export function buildActivityQuery(
  filters: ActivityFilters,
  page: number | null = null,
  size: number = ACTIVITY_PAGE_SIZE,
): URLSearchParams {
  const params = filterParams(filters);
  if (page !== null) params.set('page', String(page));
  if (size !== ACTIVITY_PAGE_SIZE) params.set('size', String(size));
  return params;
}

/** Первая страница выборки; в адрес не пишется. */
export const FIRST_PAGE = 1;

/** Адрес страницы с фильтрами выборки и номером страницы; пустые фильтры и первая страница оставляют адрес чистым. */
export function buildActivitySearch(filters: ActivityFilters, page: number = FIRST_PAGE): URLSearchParams {
  const params = filterParams(filters);
  if (filters.preset) params.set('preset', filters.preset);
  if (page > FIRST_PAGE) params.set('page', String(page));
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

/** Номер страницы из адреса, начиная с единицы; ноль, дробь и текст — первая страница. */
export function activityPageFromSearch(params: URLSearchParams): number {
  const raw = (params.get('page') ?? '').trim();
  const page = Number(raw);
  return /^\d+$/.test(raw) && page >= FIRST_PAGE ? page : FIRST_PAGE;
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
