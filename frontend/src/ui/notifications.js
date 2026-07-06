import { useEffect } from 'react';
import { App as AntdApp, notification } from 'antd';

export const NOTIFICATION_CONFIG = {
  placement: 'top',
  showProgress: true,
  pauseOnHover: true,
  maxCount: 5,
};

const ERROR_REASON_LIMIT = 100;

let runtimeNotificationApi = null;

const DEFAULT_TITLES = {
  success: 'Success',
  error: 'Error',
};

function getNotificationApi() {
  return runtimeNotificationApi || notification;
}

function normalizeReasonText(value) {
  return String(value || '').replace(/\s+/g, ' ').trim();
}

function extractErrorReason(error) {
  if (typeof error === 'string') {
    return normalizeReasonText(error);
  }
  if (error && typeof error === 'object') {
    return normalizeReasonText(error.message);
  }
  return '';
}

function shortenReason(reason, maxLength = ERROR_REASON_LIMIT) {
  if (!reason) {
    return '';
  }
  if (reason.length <= maxLength) {
    return reason;
  }
  return `${reason.slice(0, maxLength).trim()}...`;
}

export function formatErrorMessage(fallback, error, options = {}) {
  const {
    maxReasonLength = ERROR_REASON_LIMIT,
  } = options;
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

function normalizeNotificationInput(type, input) {
  if (input && typeof input === 'object' && !Array.isArray(input)) {
    const {
      content,
      description,
      message: rawMessage,
      title,
      ...rest
    } = input;
    const body = description ?? content ?? rawMessage ?? title;
    const heading = DEFAULT_TITLES[type] ?? title;

    return {
      ...rest,
      message: heading,
      description: body,
    };
  }

  return {
    message: DEFAULT_TITLES[type],
    description: input,
  };
}

function openNotification(type, input) {
  const api = getNotificationApi();
  api[type](normalizeNotificationInput(type, input));
}

export function configureNotifications(config = NOTIFICATION_CONFIG) {
  notification.config(config);
}

export function registerNotificationApi(api) {
  runtimeNotificationApi = api;
}

export function NotificationBootstrap() {
  const { notification: api } = AntdApp.useApp();

  useEffect(() => {
    registerNotificationApi(api);
    return () => registerNotificationApi(null);
  }, [api]);

  return null;
}

export const message = {
  success: (input) => openNotification('success', input),
  warning: (input) => openNotification('info', input),
  info: (input) => openNotification('info', input),
  error: (input) => openNotification('error', input),
  errorFrom: (error, fallback, options) => openNotification('error', formatErrorMessage(fallback, error, options)),
};
