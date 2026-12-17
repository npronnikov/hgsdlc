import { lazy, type ComponentType } from 'react';

const FORCE_REFRESH_KEY = 'hg-lazy-force-refreshed';

/** Recover once when a deployment has invalidated a previously loaded chunk URL. */
// Match React.lazy's constraint so the caller's component props are preserved.
// eslint-disable-next-line @typescript-eslint/no-explicit-any
export function lazyWithRetry<T extends ComponentType<any>>(factory: () => Promise<{ default: T }>) {
  return lazy<T>(async () => {
    const forceRefreshed = typeof window !== 'undefined'
      && window.sessionStorage.getItem(FORCE_REFRESH_KEY) === '1';
    try {
      const module = await factory();
      if (typeof window !== 'undefined') {
        window.sessionStorage.removeItem(FORCE_REFRESH_KEY);
      }
      return module;
    } catch (error) {
      if (typeof window !== 'undefined' && !forceRefreshed) {
        window.sessionStorage.setItem(FORCE_REFRESH_KEY, '1');
        window.location.reload();
        return { default: (() => null) as unknown as T };
      }
      throw error;
    }
  });
}
