/**
 * Домен activity — журнал действий пользователей (/user-activity).
 * Структура: api/model/hooks/ui; настройки журнала — settings/{api,hooks,ui}; сеть — только в слоях api/.
 */

export { UserActivityPage } from './ui';
export {
  useUserActivity,
  type UseUserActivityResult,
} from './hooks';
export {
  exportUserActivityCsv,
  fetchUserActivitySummary,
  listUserActivity,
  type ListUserActivityOptions,
} from './api';
export { UserActivitySettingsSection } from './settings/ui';
export type {
  ActivityAuthMethod,
  ActivityCategoryKey,
  ActivityCategorySettings,
  ActivityEventType,
  ActivityFilters,
  ActivityPreset,
  ActivityResult,
  UserActivityEvent,
  ActivityPage,
  UserActivitySummary,
} from './model';
export {
  ACTIVITY_CATEGORY_KEYS,
  ACTIVITY_EVENT_TYPES,
  ACTIVITY_PAGE_SIZE,
  ACTIVITY_PAGE_SIZE_OPTIONS,
  ACTIVITY_PRESETS,
  activityAuthMethodLabel,
  activityCategoryLabel,
  activityCategoryLock,
  activityCategoryOf,
  activityEntityLabel,
  activityResultLabel,
  activityResultTone,
  activityTypeLabel,
  activityTypeTone,
  buildActivityQuery,
  describeActivityEvent,
  extractFieldChanges,
  hasActiveFilters,
  humanize,
  isTypeDisabled,
  presetFilters,
  type ActivityCategoryLock,
  type ActivityLabel,
  type ActivityTone,
  type FieldChange,
} from './model';
