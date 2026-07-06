import { beforeEach, describe, expect, it, vi } from 'vitest';

const notificationSpies = vi.hoisted(() => ({
  staticSuccess: vi.fn(),
  staticInfo: vi.fn(),
  staticError: vi.fn(),
  staticConfig: vi.fn(),
}));

vi.mock('antd', () => ({
  notification: {
    success: notificationSpies.staticSuccess,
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
    notificationSpies.staticSuccess.mockReset();
    notificationSpies.staticInfo.mockReset();
    notificationSpies.staticError.mockReset();
    notificationSpies.staticConfig.mockReset();
    registerNotificationApi(null);
  });

  it('routes success notifications through success variant with fixed title', () => {
    message.success('Saved');

    expect(notificationSpies.staticSuccess).toHaveBeenCalledWith({
      message: 'Success',
      description: 'Saved',
    });
  });

  it('routes warning and info notifications through info variant', () => {
    message.warning({ content: 'Heads up', duration: 7, key: 'warn-1' });
    message.info('Details');

    expect(notificationSpies.staticInfo).toHaveBeenNthCalledWith(1, {
      description: 'Heads up',
      duration: 7,
      key: 'warn-1',
    });
    expect(notificationSpies.staticInfo).toHaveBeenNthCalledWith(2, {
      description: 'Details',
    });
  });

  it('routes error notifications through error variant', () => {
    message.error({ content: 'Failed to save', duration: 9, key: 'err-1' });

    expect(notificationSpies.staticError).toHaveBeenCalledWith({
      message: 'Error',
      description: 'Failed to save',
      duration: 9,
      key: 'err-1',
    });
  });

  it('formats error notifications with a short english reason', () => {
    message.errorFrom(
      { message: '  Version conflict detected while saving the latest draft revision  ' },
      'Failed to save draft',
    );

    expect(notificationSpies.staticError).toHaveBeenCalledWith({
      message: 'Error',
      description: 'Failed to save draft: Version conflict detected while saving the latest draft revision',
    });
  });

  it('truncates long reasons and falls back cleanly when no reason exists', () => {
    message.errorFrom(
      {
        message: 'A'.repeat(140),
      },
      'Failed to start run',
    );
    message.errorFrom({}, 'Failed to load gate');

    expect(notificationSpies.staticError).toHaveBeenNthCalledWith(1, {
      message: 'Error',
      description: `${'Failed to start run: '}${'A'.repeat(100)}...`,
    });
    expect(notificationSpies.staticError).toHaveBeenNthCalledWith(2, {
      message: 'Error',
      description: 'Failed to load gate',
    });
  });

  it('registers global config and prefers the runtime api after bootstrap', () => {
    const runtimeSuccess = vi.fn();
    const runtimeInfo = vi.fn();
    const runtimeError = vi.fn();

    configureNotifications({
      placement: 'top',
      showProgress: true,
      pauseOnHover: true,
      maxCount: 5,
    });
    registerNotificationApi({
      success: runtimeSuccess,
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

    expect(runtimeSuccess).toHaveBeenCalledWith({
      message: 'Success',
      description: 'Configured',
      key: 'ok-1',
    });
    expect(runtimeError).toHaveBeenCalledWith({
      message: 'Error',
      description: 'Broken',
    });
    expect(notificationSpies.staticSuccess).not.toHaveBeenCalled();
    expect(notificationSpies.staticInfo).not.toHaveBeenCalled();
    expect(notificationSpies.staticError).not.toHaveBeenCalled();
  });
});
