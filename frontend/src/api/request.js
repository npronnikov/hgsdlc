import { UI_VERSION_QUERY, getUiVersion } from '../uiVersion.js';

const API_PREFIX = '/api';

// Имя глобального события, на которое подписывается AuthProvider, чтобы
// разлогинить пользователя при протухшем токене (M2). Исключаем сам /auth/*,
// иначе неверный логин/логаут вызывал бы ложный разлогин-цикл.
export const UNAUTHORIZED_EVENT = 'auth:unauthorized';

// Прокидывает ?ver=v1|v2 во все API-запросы (для аналитики/feature-flagов).
// Бэкенд неизвестный параметр игнорирует — безопасно.
function withVerParam(path) {
  if (typeof path !== 'string' || !path) return path;
  const version = getUiVersion();
  if (!version) return path;
  const sep = path.includes('?') ? '&' : '?';
  // Если ?ver= уже есть в query — не дублируем. Проверяем через URLSearchParams:
  // подстрока `${UI_VERSION_QUERY}=` ложно сработает на ?driver=, ?server=, ?cover=.
  const qIdx = path.indexOf('?');
  const hasVer = qIdx >= 0 && new URLSearchParams(path.slice(qIdx + 1)).has(UI_VERSION_QUERY);
  if (hasVer) return path;
  return `${path}${sep}${UI_VERSION_QUERY}=${version}`;
}

function notifyUnauthorized(path) {
  if (typeof window === 'undefined') return;
  if (typeof path === 'string' && path.startsWith('/auth/')) return;
  localStorage.removeItem('authToken');
  window.dispatchEvent(new CustomEvent(UNAUTHORIZED_EVENT));
}

export async function apiRequest(path, options = {}) {
  const token = localStorage.getItem('authToken');
  const headers = {
    'Content-Type': 'application/json',
    ...options.headers,
  };

  if (token) {
    headers.Authorization = `Bearer ${token}`;
  }

  const response = await fetch(`${API_PREFIX}${withVerParam(path)}`, {
    ...options,
    headers,
  });

  if (!response.ok) {
    if (response.status === 401) {
      notifyUnauthorized(path);
    }
    const contentType = response.headers.get('content-type') || '';
    if (contentType.includes('application/json')) {
      const payload = await response.json();
      if (payload?.status === 'error') {
        const code = payload.error?.code;
        const message = payload.error?.message || response.statusText;
        throw new Error(code ? `${code}: ${message}` : message);
      }
    }

    const message = await response.text();
    if (response.status === 401) {
      throw new Error(message || '401-Unauthorized: user is not authorized');
    }
    throw new Error(message || response.statusText);
  }

  if (response.status === 204) {
    return null;
  }

  const contentType = response.headers.get('content-type');
  if (contentType && contentType.includes('application/json')) {
    const payload = await response.json();
    if (payload?.status === 'ok' && Object.prototype.hasOwnProperty.call(payload, 'data')) {
      return payload.data;
    }
    return payload;
  }

  return response.text();
}
