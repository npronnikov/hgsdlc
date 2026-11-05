import { useEffect } from 'react';
import { App as AntdApp, notification as staticNotification } from 'antd';
import { i18n } from '@shared/i18n';
import { errorTexts } from '@shared/lib/errorText';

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

const ERROR_LIST_LIMIT = 10;

// Мульти-ошибки валидации рендерятся списком: заголовок = fallback + счётчик,
// строки через '\n' (notification со style whiteSpace:pre-line). Локализация
// строк делает единый formatter (errorTexts): violations по rule/path/params,
// legacy-строки — существующими переводами; сырые безопасные тексты сохраняются.
// Toast остаётся кратким (срез + «… +N»): полный набор доступен в ErrorSummary.
function errorListDescription(fallback: string, lines: string[], truncated: boolean): string | null {
  const all = truncated ? [...lines, i18n.t('errors.truncatedNote')] : lines;
  if (all.length < 2) {
    return null;
  }
  const shown = all.slice(0, ERROR_LIST_LIMIT);
  const rest = all.length - shown.length;
  const items = shown.map((line) => `• ${shortenReason(line)}`);
  if (rest > 0) {
    items.push(`… +${rest}`);
  }
  return `${normalizeReasonText(fallback)} (${all.length}):\n${items.join('\n')}`;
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
  const reason = shortenReason(extractErrorReason(error), maxReasonLength);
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
    const { lines, truncated } = errorTexts(error);
    const listDescription = errorListDescription(fallback, lines, truncated);
    if (listDescription !== null) {
      open('error', { description: listDescription, style: { whiteSpace: 'pre-line' } });
      return;
    }
    if (lines.length === 1) {
      // одна локализованная диагностика: тот же fallback-контракт, что и у reason
      open('error', formatErrorMessage(fallback, { message: lines[0] }, options));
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
