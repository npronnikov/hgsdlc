import { useEffect } from 'react';
import { App as AntdApp, notification } from 'antd';

export const NOTIFICATION_CONFIG = {
  placement: 'top',
  showProgress: true,
  pauseOnHover: true,
  maxCount: 5,
};

let runtimeNotificationApi = null;

function getNotificationApi() {
  return runtimeNotificationApi || notification;
}

function normalizeNotificationInput(input) {
  if (input && typeof input === 'object' && !Array.isArray(input)) {
    const {
      content,
      description,
      message: deprecatedMessage,
      title,
      ...rest
    } = input;

    return {
      ...rest,
      description: description ?? content ?? deprecatedMessage ?? title,
    };
  }

  return {
    description: input,
  };
}

function openNotification(type, input) {
  const api = getNotificationApi();
  api[type](normalizeNotificationInput(input));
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
  success: (input) => openNotification('info', input),
  warning: (input) => openNotification('info', input),
  info: (input) => openNotification('info', input),
  error: (input) => openNotification('error', input),
};
