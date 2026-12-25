/**
 * Wire-типы журнала действий пользователей (snake_case — как в REST бэкенда).
 */

export type ActivityEventType =
  | 'LOGIN'
  | 'LOGIN_FAILED'
  | 'LOGOUT'
  | 'ACCESS_DENIED'
  | 'USER_MUTATION'
  | 'ASSISTANT_REQUEST'
  | 'ASSISTANT_DECIDED'
  | 'USER_VIEW'
  | 'ADMIN_SETTINGS_CHANGED'
  | 'ADMIN_USER_CHANGED'
  | 'ADMIN_AUDIT_TOGGLED'
  | 'EXPORT'
  | 'JOURNAL_ACCESSED'
  | 'JOURNAL_PURGED'
  | 'JOURNAL_ARCHIVED'
  | 'API_KEY_USED'
  | 'AUDIT_DELIVERY_FAILED';

export type ActivityCategoryKey =
  | 'auth'
  | 'user_mutation'
  | 'assistant'
  | 'user_view'
  | 'admin'
  | 'export'
  | 'api_key_used'
  | 'system';

/** Как был аутентифицирован запрос, в рамках которого произошло событие. */
export type ActivityAuthMethod = 'session' | 'oidc' | 'api_key';

export type ActivityResult = 'SUCCESS' | 'FAILURE' | 'DENIED';

export type ActivityPreset = 'lastHour' | 'failedLogins' | 'adminActions' | 'exports';

/**
 * Факт записи события — ровно то, что сервер отдаёт читателю без права на контекст (страница с `masked`):
 * когда, какое событие (тип, категория, действие), с каким результатом и статусом ответа. Других полей у такой
 * строки нет — ни контекста, ни данных, ни служебных (номер строки, версия схемы, код ошибки), даже с пустым
 * значением. Тот же состав — у строки файла выгрузки такому читателю.
 */
export interface UserActivityFact {
  occurred_at: string;
  event_type: ActivityEventType;
  category: ActivityCategoryKey;
  action: string;
  result: ActivityResult;
  /** код ответа сервера; отсутствует, если событие записано вне ответа запроса */
  status_code?: number;
  [key: string]: unknown;
}

/**
 * Событие журнала целиком — то, что видит аудитор: факт записи, контекст (кто, над чем, откуда) и данные.
 * Строка без контекста несёт только поля факта: всё перечисленное ниже в ней отсутствует.
 */
export interface UserActivityEvent extends UserActivityFact {
  /** номер строки в цепочке журнала; у строки без контекста его нет */
  seq?: number;
  /** кто действовал */
  user_id?: string;
  username_snapshot?: string;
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
  details?: Record<string, unknown>;
  /** сессия входа, в рамках которой произошло событие; у запроса по API-ключу — идентификатор ключа, у системных событий отсутствует */
  session_id?: string;
  /** способ входа: сессия, внешний провайдер (OIDC) или API-ключ */
  auth_method?: ActivityAuthMethod;
  /** хост или под инстанса, который записал событие */
  source_node?: string;
  /** идентификатор запроса — тот же, что в заголовке X-Request-Id ответа */
  request_id?: string;
}

/** Субъект журнала — тот, от кого записаны события: логин (значение фильтра `user`) и имя, под которым он записан. */
export interface UserActivityActor {
  user_id: string;
  username_snapshot?: string;
}

/** Страница журнала по номеру: строки, общее число строк выборки и окно, которое выдано. */
export interface ActivityPage {
  /**
   * строки выборки: аудитору — события целиком; на странице с `masked` каждая строка — только факт записи
   * (`UserActivityFact`), остальных полей в ней нет
   */
  items: UserActivityEvent[];
  total?: number;
  page?: number;
  size?: number;
  /**
   * true — строки отданы без контекста и данных (кто, над чем, откуда, что изменилось): их видит только аудитор,
   * остальным сервер отдаёт лишь факт записи. У аудитора поля нет.
   */
  masked?: boolean;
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
   * disabled_categories в ответе нет, categories пуст), а счётчики писателя
   * (failed_writes, lost_writes, dropped_writes, pending_writes) приходят из памяти узла и верны.
   */
  counts_available?: boolean;
  total_24h: number;
  failed_logins_24h: number;
  disabled_categories?: ActivityCategoryKey[];
  /** события, которые хранилище не приняло с первого раза; почти все дописываются повтором */
  failed_writes?: number;
  /** события, потерянные с момента запуска узла: повторить их некуда */
  lost_writes?: number;
  /**
   * события, не дошедшие до очереди писателя с момента запуска узла: событие не удалось собрать.
   * В failed_writes они не входят — их не было что записывать, и повторить их тоже нельзя
   */
  dropped_writes?: number;
  /** события, которые ждут хранилища прямо сейчас: доставка отстаёт или не идёт */
  pending_writes?: number;
  categories?: ActivityCategorySettings[];
  [key: string]: unknown;
}

export interface ActivityFilters {
  types?: ActivityEventType[];
  /** свободный поиск; как и выборка по пользователю, проекту и сущности, отвечает на вопрос «кто и над чем» */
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
