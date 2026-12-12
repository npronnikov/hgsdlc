import type { ClientHost } from './contract';

export const host: ClientHost = {
  fetch: (url, options) => fetch(url, options),
};

if (import.meta.env.PROD && window.isSecureContext && 'serviceWorker' in navigator) {
  // Retire only the old HG SDLC worker at the exact deployment prefix.
  const base = new URL('./', location.href);
  const legacyScript = new URL('sw.js', base).href;
  void navigator.serviceWorker.getRegistration(base.href).then(registration => {
    if (registration?.scope !== base.href) return;
    const workers = [registration.installing, registration.waiting, registration.active];
    if (workers.some(worker => worker?.scriptURL === legacyScript)
      && workers.every(worker => !worker || worker.scriptURL === legacyScript)) {
      return registration.unregister();
    }
  }).catch(() => {}); // Storage may be disabled by browser policy.
}
