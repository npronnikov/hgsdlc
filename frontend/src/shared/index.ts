/**
 * Витрина shared-ядра. Реэкспортирует только то, что уже экспортируют готовые файлы;
 * никаких новых сущностей здесь не появляется. Внешние домены подключают shared
 * исключительно через этот барабан.
 */

export {
  type Role,
  type AuthUser,
  AuthProvider,
  useAuth,
} from '@shared/auth/AuthContext';

export { type MaybeUser, type PermissionHaver, hasPermission,
  canManageCatalog, canViewPublicationQueue, canEditSettings, canManageUsers, canUseProductLaunch, canUseRunList, canUseRunConsole, canUseBenchmark, canCreateProject, canEditProjectSettings, canEditCatalog, canViewCatalog, canEditMcpSettings, canAssignProjectTeam, canViewCrossTeam, canDebugFlow,
  canViewUserActivity,
  isAdmin, isAuditor, landingPath
} from '@shared/rbac/roleModel';
export type { RoleCatalog, RoleDescriptor, PermissionKey } from '@shared/auth/types';

export {
  RequireAuth,
  RequirePermission,
  RequireRunLaunch,
  RequireRunConsole,
  RequireRunList,
  RequireBenchmark,
  LandingRedirect,
} from '@shared/rbac/guards';

export {
  type ThemeMode,
  ThemeModeProvider,
  useThemeMode,
} from '@shared/theme/ThemeContext';

export { buildAntdTheme } from '@shared/theme/tokens';
export { useExternalGateProviders, type ExternalGateProviderOption } from '@shared/lib/useExternalGateProviders';

export {
  NOTIFICATION_CONFIG,
  configureNotifications,
  registerNotificationApi,
  formatErrorMessage,
  message,
  NotificationBootstrap,
} from '@shared/ui/notifications';

export { StatusTag, formatStatusLabel, type StatusTagProps } from '@shared/ui/StatusTag';

export { MarkdownPreview, type MarkdownPreviewProps } from '@shared/ui/MarkdownPreview';
export { MarkdownTable } from '@shared/ui/MarkdownTable';
export { MonacoEditor, MonacoDiffEditor } from '@shared/ui/MonacoEditor';

export {
  type AppLocale,
  SUPPORTED_LOCALES,
  DEFAULT_LOCALE,
  LOCALE_STORAGE_KEY,
  ANTD_LOCALE_MAP,
  resolveInitialLocale,
  setLocale,
  getCurrentLocale,
  initI18n,
} from '@shared/i18n/index';
export { i18n } from '@shared/i18n/index';
export { LanguageSwitcher } from '@shared/i18n/LanguageSwitcher';

export { MermaidBlock, type MermaidBlockProps } from '@shared/ui/MermaidBlock';

export {
  HumanFormViewer,
  isHumanForm,
  validateHumanForm,
  type HumanFormViewerProps,
} from '@shared/ui/HumanFormViewer';

export {
  API_PREFIX,
  TOKEN_KEY,
  UNAUTHORIZED_EVENT,
  notifyUnauthorized,
  unauthorizedError,
  ApiRequestError,
  type ApiRequestOptions,
  apiRequest,
  apiRequestBlob,
  apiRequestBlobResponse,
  type StreamAssistantEvent,
  streamAssistantChat,
} from '@shared/api/request';

export {
  type AssistantSseEvent,
  parseSseFrame,
  streamAssistantEvents,
} from '@shared/api/sse';

export {
  idempotencyHeader,
  IDEMPOTENCY_KEY_HEADER,
  withIdempotencyKey,
} from '@shared/api/idempotency';

export {
  safeCall,
  isFormValidationError,
} from '@shared/api/safeCall';

export {
  type ProjectLookup,
  type FlowLookup,
  type RuntimeSettingsLookup,
  fetchProjects as fetchProjectsLookup,
  fetchFlows as fetchFlowsLookup,
  fetchFlowDetails as fetchFlowDetailsLookup,
  fetchRuntimeSettings as fetchRuntimeSettingsLookup,
} from '@shared/api/lookups';

export {
  formatDate,
  formatTokenCount,
  formatDuration,
  formatRunConsoleUserRequest,
} from '@shared/lib/format';

export { type PollingOptions, useRunPolling } from '@shared/lib/useRunPolling';
export { type RunSectionRefreshOptions, type RunSectionRefreshReason, useRunSectionRefresh } from '@shared/lib/useRunSectionRefresh';
export { type MonacoLogFollowingOptions, useMonacoLogFollowing } from '@shared/lib/useMonacoLogFollowing';
export { useFullscreen } from '@shared/lib/useFullscreen';
export {
  usePublishModes,
  usePublishModesQuery,
  toPublishModeSelectOptions,
  getFirstEnabledPublishMode,
  type PublishModeOption,
  type PublishModeSelectOption,
} from '@shared/lib/usePublishModes';
export { useRunHooksPolling } from '@shared/lib/useRunHooksPolling';
export { detectLanguage, type DetectedLanguage } from '@shared/lib/detectLanguage';
export { markJustLoggedIn, consumeJustLoggedIn } from '@shared/lib/loginTransition';
export { getRunsListPath, getRunDetailPath } from '@shared/lib/runRoutes';
export {
  ACTIVE_RUN_STATUSES,
  ACTIVE_NODE_EXEC_STATUSES,
  isRunActive,
  type ActiveRunStatus,
} from '@shared/lib/ACTIVE_RUN_STATUSES';
export { normalizeCodingAgent } from '@shared/lib/normalizeCodingAgent';
export { readStoredVisiblePanels, storeVisiblePanels } from '@shared/lib/panelVisibilityStorage';
export {
  LAST_RUN_ID_STORAGE_KEY,
  readLastRunId,
  writeLastRunId,
} from '@shared/lib/lastRunStorage';
export {
  configureMonacoThemes,
  getMonacoThemeName,
  HG_MONACO_LIGHT,
  HG_MONACO_DARK,
} from '@shared/lib/monacoTheme';
export { apiErrorCode, knownErrorText, serverErrorDetail, toRussianError } from '@shared/lib/errorMessages';
export { ensureCryptoRandomUUID } from '@shared/lib/ensureCryptoRandomUUID';

export { TESTIDS, type TestIds } from '@shared/testids';

export { usePageNavigation, followMenuLinkOnEnter } from '@shared/lib/pageNavigation';
export { RouterButton, type RouterButtonProps } from '@shared/ui/RouterButton';
