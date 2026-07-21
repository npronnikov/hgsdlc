/**
 * Выбор версии UI (v1 = frontend/, v2 = frontend2/).
 *
 * Простая схема для разделения трафика nginx'ом в проде:
 *   - Значение хранится в localStorage['hg-ui-version'], по умолчанию 'v1'.
 *   - Поднимается в URL как ?ver=v1|v2 (через history.replaceState при старте SPA),
 *     чтобы nginx по этому query-параметру развёл статику на два разных корня.
 *   - Прокидывается в каждый API-запрос (apiRequest) как ?ver= — бэкенд игнорирует,
 *     но это позволяет аналитике/feature-флагам знать активную версию.
 *
 * Смена версии → setUiVersionAndReload(): пишет localStorage, перезаписывает URL
 * с сохранением hash-маршрута, делает location.replace (не assign, чтобы не плодить
 * записи в history). После reload стартует уже выбранная версия.
 *
 * Контракт идентичен в обоих UI (frontend/src/uiVersion.js и
 * frontend2/src/shared/uiVersion.ts) — это намеренно, чтобы оба UI вели себя
 * одинаково и компонент-переключатель был общим.
 */

export type UiVersion = 'v1' | 'v2';

export const UI_VERSION_KEY = 'hg-ui-version';
export const UI_VERSION_QUERY = 'ver';

/** Дефолт при первом заходе (нет записи в localStorage и нет ?ver= в URL). */
export const DEFAULT_VERSION: UiVersion = 'v1';

const KNOWN: readonly UiVersion[] = ['v1', 'v2'];

function isUiVersion(value: unknown): value is UiVersion {
  return typeof value === 'string' && (KNOWN as readonly string[]).includes(value);
}

function readFromStorage(): UiVersion | null {
  if (typeof window === 'undefined') return null;
  try {
    const raw = window.localStorage.getItem(UI_VERSION_KEY);
    return isUiVersion(raw) ? raw : null;
  } catch {
    return null;
  }
}

function readFromUrl(): UiVersion | null {
  if (typeof window === 'undefined') return null;
  try {
    const params = new URLSearchParams(window.location.search);
    const raw = params.get(UI_VERSION_QUERY);
    return isUiVersion(raw) ? raw : null;
  } catch {
    return null;
  }
}

/**
 * Активная версия. Приоритет: URL ?ver= (shareable) → localStorage → DEFAULT.
 * URL важнее, чтобы пришедшая по ссылке `?ver=v2` открывала именно v2,
 * даже если в localStorage осталось v1.
 */
export function getUiVersion(): UiVersion {
  return readFromUrl() ?? readFromStorage() ?? DEFAULT_VERSION;
}

function writeToStorage(version: UiVersion): void {
  try {
    window.localStorage.setItem(UI_VERSION_KEY, version);
  } catch {
    // ignore
  }
}

/**
 * При старте SPA синхронизирует URL с localStorage:
 *   - если ?ver= отсутствует, добавляет его через history.replaceState (без reload),
 *     чтобы F5 / shareable-URL / nginx-route были консистентны.
 *   - если ?ver= есть, перезаписывает localStorage из URL (чтобы пользователь,
 *     пришедший по ссылке с другой версией, запомнил её для следующих заходов).
 * Не делает reload, не меняет hash-маршрут.
 */
export function syncUrlWithVersion(): void {
  if (typeof window === 'undefined') return;
  const version = getUiVersion();
  const urlVersion = readFromUrl();

  if (urlVersion !== version) {
    try {
      const url = new URL(window.location.href);
      url.searchParams.set(UI_VERSION_QUERY, version);
      window.history.replaceState(null, '', url.toString());
    } catch {
      // ignore
    }
  } else if (urlVersion) {
    writeToStorage(urlVersion);
  }
}

/**
 * Сменить версию и перезагрузить страницу.
 * Сохраняет hash-маршрут (#/overview и т.п.) и прочие query-параметры.
 * location.replace — чтобы не оставлять промежуточную запись в history.
 */
export function setUiVersionAndReload(version: UiVersion): void {
  if (!isUiVersion(version)) return;
  if (typeof window === 'undefined') return;
  writeToStorage(version);
  try {
    const url = new URL(window.location.href);
    url.searchParams.set(UI_VERSION_QUERY, version);
    window.location.replace(url.toString());
  } catch {
    window.location.reload();
  }
}
