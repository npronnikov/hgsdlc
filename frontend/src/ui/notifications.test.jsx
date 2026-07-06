import { beforeEach, describe, expect, it, vi } from 'vitest';

const notificationSpies = vi.hoisted(() => ({
  staticInfo: vi.fn(),
  staticError: vi.fn(),
  staticConfig: vi.fn(),
}));

vi.mock('antd', () => ({
  notification: {
    info: notificationSpies.staticInfo,
    error: notificationSpies.staticError,
    config: notificationSpies.staticConfig,
  },
}));

import {
  configureNotifications,
  message,
  registerNotificationApi,
} from './notifications.js';

describe('notifications adapter', () => {
  beforeEach(() => {
    notificationSpies.staticInfo.mockReset();
    notificationSpies.staticError.mockReset();
    notificationSpies.staticConfig.mockReset();
    registerNotificationApi(null);
  });

  it('routes success, warning, and info notifications through info variant', () => {
    message.success('Saved');
    message.warning({ content: 'Heads up', duration: 7, key: 'warn-1' });
    message.info('Details');

    expect(notificationSpies.staticInfo).toHaveBeenNthCalledWith(1, {
      description: 'Saved',
    });
    expect(notificationSpies.staticInfo).toHaveBeenNthCalledWith(2, {
      description: 'Heads up',
      duration: 7,
      key: 'warn-1',
    });
    expect(notificationSpies.staticInfo).toHaveBeenNthCalledWith(3, {
      description: 'Details',
    });
  });

  it('routes error notifications through error variant', () => {
    message.error({ content: 'Failed to save', duration: 9, key: 'err-1' });

    expect(notificationSpies.staticError).toHaveBeenCalledWith({
      description: 'Failed to save',
      duration: 9,
      key: 'err-1',
    });
  });

  it('registers global config and prefers the runtime api after bootstrap', () => {
    const runtimeInfo = vi.fn();
    const runtimeError = vi.fn();

    configureNotifications({
      placement: 'top',
      showProgress: true,
      pauseOnHover: true,
      maxCount: 5,
    });
    registerNotificationApi({
      info: runtimeInfo,
      error: runtimeError,
    });

    expect(notificationSpies.staticConfig).toHaveBeenCalledWith({
      placement: 'top',
      showProgress: true,
      pauseOnHover: true,
      maxCount: 5,
    });

    message.success({ content: 'Configured', key: 'ok-1' });
    message.error('Broken');

    expect(runtimeInfo).toHaveBeenCalledWith({
      description: 'Configured',
      key: 'ok-1',
    });
    expect(runtimeError).toHaveBeenCalledWith({
      description: 'Broken',
    });
    expect(notificationSpies.staticInfo).not.toHaveBeenCalled();
    expect(notificationSpies.staticError).not.toHaveBeenCalled();
  });
});
