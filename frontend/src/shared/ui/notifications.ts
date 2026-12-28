import { useEffect } from 'react';
import { App as AntdApp, notification as staticNotification } from 'antd';
import { i18n } from '@shared/i18n';
import { apiErrorCode, knownErrorText, toRussianError } from '@shared/lib/errorMessages';

type NotificationInstance = ReturnType<typeof AntdApp.useApp>['notification'];

/**
 * Дословный перенос frontend/src/ui/notifications.js: единый API сообщений,
 * работающий и вне <App>, через registerNotificationApi
 * (вызывается NotificationBootstrap внутри <AntdApp>).
 *
 * Поведение 1:1 с v1:
 *   - success/error получают заголовок из DEFAULT_TITLES ('Success'/'Error');
 *   - warning рендерится как info-тост (openNotification('info', input));
 *   - formatErrorMessage нормализует whitespace и не дублирует fallback-префикс.
 */

export const NOTIFICATION_CONFIG = {
  placement: 'top' as const,
  showProgress: true,
  pauseOnHover: true,
  maxCount: 5,
};

export function configureNotifications(config = NOTIFICATION_CONFIG): void {
  staticNotification.config(config);
}

let api: NotificationInstance | null = null;

export function registerNotificationApi(instance: NotificationInstance): void {
  api = instance;
}

function ensureApi(): NotificationInstance {
  return api ?? (staticNotification as unknown as NotificationInstance);
}

const ERROR_REASON_LIMIT = 100;

const DEFAULT_TITLES: Record<string, string> = {
  success: 'common.success',
  error: 'common.error',
};

type NotificationInput = string | {
  message?: string;
  description?: string;
  content?: string;
  title?: string;
  [key: string]: unknown;
};

function normalizeReasonText(value: unknown): string {
  return String(value ?? '').replace(/\s+/g, ' ').trim();
}

function extractErrorReason(error: unknown): string {
  if (typeof error === 'string') {
    return normalizeReasonText(error);
  }
  if (error && typeof error === 'object' && 'message' in error) {
    return normalizeReasonText((error as { message?: unknown }).message);
  }
  return '';
}

function extractErrorList(error: unknown): string[] {
  if (error && typeof error === 'object' && Array.isArray((error as { errors?: unknown }).errors)) {
    const items = (error as { errors: unknown[] }).errors;
    return items
      .filter((item): item is string => typeof item === 'string' && item.trim() !== '')
      .map(normalizeReasonText);
  }
  return [];
}

const ERROR_LIST_LIMIT = 10;

// Мульти-ошибки валидации (ApiRequestError.errors) рендерятся списком: заголовок =
// fallback + счётчик, строки через '\n' (notification со style whiteSpace:pre-line).
// Каждая строка проходит toRussianError — сырые бэкендовые тексты локализуются
// единообразно для всех вызывателей errorFrom (editor/debug/publish).
function errorListDescription(fallback: string, errors: string[]): string | null {
  if (errors.length < 2) {
    return null;
  }
  const shown = errors.slice(0, ERROR_LIST_LIMIT);
  const rest = errors.length - shown.length;
  const lines = shown.map((item) => `• ${shortenReason(toRussianError(item, item))}`);
  if (rest > 0) {
    lines.push(`… +${rest}`);
  }
  return `${normalizeReasonText(fallback)} (${errors.length}):\n${lines.join('\n')}`;
}

function shortenReason(reason: string, maxLength = ERROR_REASON_LIMIT): string {
  if (!reason) {
    return '';
  }
  if (reason.length <= maxLength) {
    return reason;
  }
  return `${reason.slice(0, maxLength).trim()}...`;
}

export function formatErrorMessage(
  fallback: string,
  error: unknown,
  options: { maxReasonLength?: number } = {},
): string {
  const maxReasonLength = options.maxReasonLength ?? ERROR_REASON_LIMIT;
  const normalizedFallback = normalizeReasonText(fallback);
  // отказ с известным кодом сервера — своей фразой интерфейса, а не английским текстом сервера вперемешку с кодом
  const reason = knownErrorText(apiErrorCode(error)) || shortenReason(extractErrorReason(error), maxReasonLength);
  if (!reason) {
    return normalizedFallback;
  }
  if (!normalizedFallback) {
    return reason;
  }
  if (reason === normalizedFallback || reason.startsWith(`${normalizedFallback}:`)) {
    return reason;
  }
  return `${normalizedFallback}: ${reason}`;
}

type NotificationType = 'success' | 'info' | 'error';

function normalizeNotificationInput(
  type: NotificationType,
  input: NotificationInput,
): Record<string, unknown> {
  if (input && typeof input === 'object' && !Array.isArray(input)) {
    const {
      content,
      description,
      message: rawMessage,
      title,
      ...rest
    } = input;
    const body = description ?? content ?? rawMessage ?? title;
    const heading = DEFAULT_TITLES[type] ? i18n.t(DEFAULT_TITLES[type]) : title;

    return {
      ...rest,
      message: heading,
      description: body,
    };
  }

  return {
    message: DEFAULT_TITLES[type] ? i18n.t(DEFAULT_TITLES[type]) : undefined,
    description: input,
  };
}

function open(type: NotificationType, input: NotificationInput): void {
  // eslint-disable-next-line @typescript-eslint/no-explicit-any
  (ensureApi() as any)[type](normalizeNotificationInput(type, input));
}

export const message = {
  success: (input: NotificationInput) => open('success', input),
  // Порт из v1: warning рендерится как info-тост (там же: openNotification('info', input)).
  warning: (input: NotificationInput) => open('info', input),
  info: (input: NotificationInput) => open('info', input),
  error: (input: NotificationInput) => open('error', input),
  errorFrom: (error: unknown, fallback: string, options?: { maxReasonLength?: number }) => {
    const list = extractErrorList(error);
    const listDescription = errorListDescription(fallback, list);
    if (listDescription !== null) {
      open('error', { description: listDescription, style: { whiteSpace: 'pre-line' } });
      return;
    }
    open('error', formatErrorMessage(fallback, error, options));
  },
};

export function NotificationBootstrap(): null {
  const { notification } = AntdApp.useApp();

  useEffect(() => {
    registerNotificationApi(notification);
    return () => registerNotificationApi(null as unknown as NotificationInstance);
  }, [notification]);

  return null;
}
