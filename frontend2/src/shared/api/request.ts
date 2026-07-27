/**
 * Единый транспорт к бэкенду. Контракт сохранён дословно из frontend/src/api/request.js:
 *   - префикс /api;
 *   - Bearer из localStorage['authToken'];
 *   - разворот конверта { status:'ok', data } → data;
 *   - 401 (кроме /auth/*) → событие UNAUTHORIZED_EVENT (подписан AuthProvider).
 */

import { UI_VERSION_QUERY, getUiVersion } from '../uiVersion';

const API_PREFIX = '/api';
const TOKEN_KEY = 'authToken';

export const UNAUTHORIZED_EVENT = 'auth:unauthorized';

// Прокидывает ?ver=v1|v2 во все API-запросы (для аналитики/feature-flagов).
// Бэкенд неизвестный параметр игнорирует — безопасно.
function withVerParam(path: string): string {
  if (!path) return path;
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

function notifyUnauthorized(path: string): void {
  if (typeof window === 'undefined') return;
  if (typeof path === 'string' && path.startsWith('/auth/')) return;
  localStorage.removeItem(TOKEN_KEY);
  window.dispatchEvent(new CustomEvent(UNAUTHORIZED_EVENT));
}

export interface ApiRequestOptions extends Omit<RequestInit, 'body'> {
  body?: BodyInit | Record<string, unknown> | null;
}

function toBody(body: ApiRequestOptions['body']): BodyInit | null {
  if (body == null) return null;
  if (typeof body === 'string') return body;
  return JSON.stringify(body);
}

export async function apiRequest<T = unknown>(
  path: string,
  options: ApiRequestOptions = {},
): Promise<T> {
  const token = localStorage.getItem(TOKEN_KEY);
  const headers: Record<string, string> = {
    'Content-Type': 'application/json',
    ...((options.headers as Record<string, string>) ?? {}),
  };

  if (token) headers.Authorization = `Bearer ${token}`;

  const response = await fetch(`${API_PREFIX}${withVerParam(path)}`, {
    method: options.method,
    headers,
    body: toBody(options.body),
    signal: options.signal,
    credentials: options.credentials,
    mode: options.mode,
    cache: options.cache,
  } as RequestInit);

  if (!response.ok) {
    if (response.status === 401) notifyUnauthorized(path);

    const contentType = response.headers.get('content-type') ?? '';
    if (contentType.includes('application/json')) {
      const payload = (await response.json()) as {
        status?: string;
        error?: { code?: string; message?: string };
      };
      if (payload?.status === 'error') {
        const code = payload.error?.code;
        const message = payload.error?.message || response.statusText;
        throw new Error(code ? `${code}: ${message}` : message);
      }
    }

    const text = await response.text();
    if (response.status === 401) {
      throw new Error(text || '401-Unauthorized: user is not authorized');
    }
    throw new Error(text || response.statusText);
  }

  if (response.status === 204) return null as T;

  const contentType = response.headers.get('content-type');
  if (contentType && contentType.includes('application/json')) {
    const payload = (await response.json()) as { status?: string; data?: unknown };
    if (payload?.status === 'ok' && Object.prototype.hasOwnProperty.call(payload, 'data')) {
      return payload.data as T;
    }
    return payload as T;
  }

  return (await response.text()) as unknown as T;
}

/**
 * Blob-ответ с теми же гарантиями, что у apiRequest: Bearer из localStorage,
 * /api-префикс, 401 (кроме /auth/*) → UNAUTHORIZED_EVENT. Фикс двух auth-bypass
 * багов v1 (runCodeDataSource/gateCodeDataSource звали сырой fetch без 401-logout).
 */
export async function apiRequestBlob(
  path: string,
  options: ApiRequestOptions = {},
): Promise<Blob> {
  const token = localStorage.getItem(TOKEN_KEY);
  const headers: Record<string, string> = { ...((options.headers as Record<string, string>) ?? {}) };
  if (token) headers.Authorization = `Bearer ${token}`;

  const response = await fetch(`${API_PREFIX}${withVerParam(path)}`, {
    method: options.method,
    headers,
    signal: options.signal,
    credentials: options.credentials,
    mode: options.mode,
    cache: options.cache,
  } as RequestInit);

  if (!response.ok) {
    if (response.status === 401) notifyUnauthorized(path);
    const text = await response.text();
    if (response.status === 401) {
      throw new Error(text || '401-Unauthorized: user is not authorized');
    }
    throw new Error(text || response.statusText);
  }

  return response.blob();
}
