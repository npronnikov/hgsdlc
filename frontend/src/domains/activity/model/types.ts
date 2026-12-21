/**
 * Wire-типы журнала действий пользователей (snake_case — как в REST бэкенда).
 */

export type ActivityEventType =
  | 'LOGIN'
  | 'LOGIN_FAILED'
  | 'LOGOUT'
  | 'SESSION_EXPIRED'
  | 'ACCESS_DENIED'
  | 'USER_MUTATION'
  | 'SCHEDULER_MUTATION'
  | 'ASSISTANT_REQUEST'
  | 'ASSISTANT_DECIDED'
  | 'USER_VIEW'
  | 'SECRET_VIEW'
  | 'ADMIN_SETTINGS_CHANGED'
  | 'ADMIN_ROLE_CHANGED'
  | 'ADMIN_USER_CHANGED'
  | 'ADMIN_AUDIT_TOGGLED'
  | 'EXPORT'
  | 'JOURNAL_ACCESSED'
  | 'JOURNAL_PURGED'
  | 'JOURNAL_ARCHIVED'
  | 'JOURNAL_INTEGRITY_FAILED'
  | 'API_KEY_USED'
  | 'RUN_EVENT'
  | 'GATE_EVENT'
  | 'AGENT_EVENT'
  | 'PUBLICATION_EVENT'
  | 'INTEGRATION_CALL'
  | 'AUDIT_DELIVERY_FAILED'
  | 'COMPONENT_UNAVAILABLE';

export type ActivityCategoryKey =
  | 'auth'
  | 'user_mutation'
  | 'scheduler_mutation'
  | 'assistant'
  | 'user_view'
  | 'secret_view'
  | 'admin'
  | 'export'
  | 'api_key_used'
  | 'system';

/** Как был аутентифицирован запрос, в рамках которого произошло событие. */
export type ActivityAuthMethod = 'session' | 'oidc' | 'api_key';

export type ActivityResult = 'SUCCESS' | 'FAILURE' | 'DENIED';

export type ActivityPreset = 'lastHour' | 'failedLogins' | 'adminActions' | 'exports' | 'scheduled';

export interface UserActivityEvent {
  seq: number;
  occurred_at: string;
  user_id: string;
  username_snapshot: string;
  event_type: ActivityEventType;
  category: ActivityCategoryKey;
  action: string;
  entity_type?: string;
  entity_id?: string;
  entity_title?: string;
  project_id?: string;
  result: ActivityResult;
  error_code?: string;
  ip?: string;
  user_agent?: string;
  http_method?: string;
  http_path?: string;
  status_code?: number;
  on_behalf_of?: string;
  is_scheduled?: boolean;
  coalesce_count?: number;
  details?: Record<string, unknown>;
  /** сессия входа, в рамках которой произошло событие; у запроса по API-ключу — идентификатор ключа, у системных событий отсутствует */
  session_id?: string;
  /** способ входа: сессия, внешний провайдер (OIDC) или API-ключ */
  auth_method?: ActivityAuthMethod;
  /** хост или под инстанса, который записал событие */
  source_node?: string;
  /** идентификатор запроса — тот же, что в заголовке X-Request-Id ответа */
  request_id?: string;
  /** полный текст ошибки после маскировки — только у неуспешного события */
  error_message?: string;
  [key: string]: unknown;
}

export interface ActivityPage {
  items: UserActivityEvent[];
  next_cursor: string | null;
  [key: string]: unknown;
}

export interface ActivityCategorySettings {
  key: ActivityCategoryKey;
  enabled?: boolean;
  retention_days: number;
  enabled_overridden?: boolean;
  /**
   * false — запись событий этого типа ещё не реализована; тип всегда выключен.
   * Сейчас захват есть у всех типов, и сервер всегда присылает true; поле терпится ради типов,
   * которые объявят раньше, чем научатся записываться.
   */
  capture_available?: boolean;
  /** обязательный тип: его нельзя выключить, а срок хранения задан конфигурацией и не меняется в интерфейсе */
  mandatory?: boolean;
  retention_overridden?: boolean;
  default_enabled?: boolean;
  default_retention_days?: number;
  [key: string]: unknown;
}

export interface UserActivitySummary {
  /**
   * false — таблица журнала не читается: счётчики сводки неизвестны (полей total_24h, failed_logins_24h,
   * scheduled_24h, disabled_categories в ответе нет, categories пуст), а счётчики писателя
   * (failed_writes, lost_writes, pending_writes) приходят из памяти узла и верны.
   */
  counts_available?: boolean;
  total_24h: number;
  failed_logins_24h: number;
  scheduled_24h: number;
  disabled_categories?: ActivityCategoryKey[];
  /** события, которые хранилище не приняло с первого раза; почти все дописываются повтором */
  failed_writes?: number;
  /** события, потерянные с момента запуска узла: повторить их некуда */
  lost_writes?: number;
  /** события, которые ждут хранилища прямо сейчас: доставка отстаёт или не идёт */
  pending_writes?: number;
  categories?: ActivityCategorySettings[];
  [key: string]: unknown;
}

export interface ActivityFilters {
  types?: ActivityEventType[];
  q?: string;
  result?: ActivityResult | null;
  from?: string;
  to?: string;
  /** пресет, из которого получены текущие фильтры (для подсветки чипа) */
  preset?: ActivityPreset;
  /** точный логин пользователя; приходит ссылкой — своего поля у него нет, поиск `q` ищет подстроку везде */
  user?: string;
  /** всё, что относится к проекту */
  project_id?: string;
  /** события, объектом которых была сущность — тип и идентификатор вместе */
  entity_type?: string;
  entity_id?: string;
  [key: string]: unknown;
}
