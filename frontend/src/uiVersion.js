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

export const UI_VERSION_KEY = 'hg-ui-version';
export const UI_VERSION_QUERY = 'ver';

/** Дефолт при первом заходе (нет записи в localStorage и нет ?ver= в URL). */
export const DEFAULT_VERSION = 'v1';

const KNOWN = ['v1', 'v2'];

function isKnown(value) {
  return typeof value === 'string' && KNOWN.includes(value);
}

function readFromStorage() {
  if (typeof window === 'undefined') return null;
  try {
    const raw = window.localStorage.getItem(UI_VERSION_KEY);
    return isKnown(raw) ? raw : null;
  } catch {
    // приватный режим / отключённый localStorage
    return null;
  }
}

function readFromUrl() {
  if (typeof window === 'undefined') return null;
  try {
    const params = new URLSearchParams(window.location.search);
    const raw = params.get(UI_VERSION_QUERY);
    return isKnown(raw) ? raw : null;
  } catch {
    return null;
  }
}

/**
 * Активная версия. Приоритет: URL ?ver= (shareable) → localStorage → DEFAULT.
 * URL важнее, чтобы пришедшая по ссылке `?ver=v2` открывала именно v2,
 * даже если в localStorage осталось v1.
 */
export function getUiVersion() {
  return readFromUrl() ?? readFromStorage() ?? DEFAULT_VERSION;
}

function writeToStorage(version) {
  try {
    window.localStorage.setItem(UI_VERSION_KEY, version);
  } catch {
    // ignore — приватный режим, переключатель всё равно сделает reload по URL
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
export function syncUrlWithVersion() {
  if (typeof window === 'undefined') return;
  const version = getUiVersion();
  const urlVersion = readFromUrl();

  if (urlVersion !== version) {
    // В URL не было ?ver= или он был некорректен — поднимаем актуальный.
    try {
      const url = new URL(window.location.href);
      url.searchParams.set(UI_VERSION_QUERY, version);
      window.history.replaceState(null, '', url.toString());
    } catch {
      // ignore — fallback на текущий URL без ?ver=, nginx вернёт дефолт
    }
  } else if (urlVersion) {
    // URL и localStorage совпали — ничего не делаем, но убедимся что localStorage
    // записан (на случай если в URL версия появилась раньше localStorage).
    writeToStorage(urlVersion);
  }
}

/**
 * Сменить версию и перезагрузить страницу.
 * Сохраняет hash-маршрут (#/overview и т.п.) и прочие query-параметры.
 * location.replace — чтобы не оставлять промежуточную запись в history.
 */
export function setUiVersionAndReload(version) {
  if (!isKnown(version)) return;
  if (typeof window === 'undefined') return;
  writeToStorage(version);
  try {
    const url = new URL(window.location.href);
    url.searchParams.set(UI_VERSION_QUERY, version);
    window.location.replace(url.toString());
  } catch {
    // fallback — reload по текущему URL, ?ver= поднимется при следующем старте
    window.location.reload();
  }
}
