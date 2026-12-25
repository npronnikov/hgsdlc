/**
 * Единый транспорт к бэкенду. Контракт сохранён дословно из frontend/src/api/request.js:
 *   - префикс ./api (относительный — резолвится от адреса страницы, см. API_PREFIX);
 *   - Bearer из localStorage['authToken'];
 *   - разворот конверта { status:'ok', data } → data;
 *   - 401 (кроме /auth/*) → событие UNAUTHORIZED_EVENT (подписан AuthProvider).
 *
 * OIDC-режим: 401 при живой OIDC-сессии сначала пытается обновить access_token
 * (refresh_token grant, single-flight) и повторить запрос один раз; только при
 * неудаче 401 обрабатывается как прежде (UNAUTHORIZED_EVENT). Явный Authorization
 * из options не перезаписывается Bearer-ом сессии и в refresh-retry не участвует.
 */
import { isOidcSession, tryRefreshOidcSession } from '@shared/auth/oidc';

// Префикс './api' относителен: браузер резолвит его от адреса страницы, поэтому
// один и тот же билд работает и в корне домена ('/' → /api), и под любым
// префиксом reverse-proxy ('/ui/path/' → /ui/path/api). Ассеты тоже относительны
// (vite base './', см. vite.config.ts). При HashRouter путь документа после
// загрузки не меняется, поэтому база стабильна весь сеанс. Канонический URL
// должен иметь завершающий слэш ('url.ru/ui/path/'): без него относительная база
// считается на каталог выше и запросы уйдут мимо (…/ui/api).
export const API_PREFIX = './api';
export const TOKEN_KEY = 'authToken';

export const UNAUTHORIZED_EVENT = 'auth:unauthorized';

export function notifyUnauthorized(path: string): void {
  if (typeof window === 'undefined') return;
  if (typeof path === 'string' && path.startsWith('/auth/')) return;
  localStorage.removeItem(TOKEN_KEY);
  window.dispatchEvent(new CustomEvent(UNAUTHORIZED_EVENT));
}

// Единственная копия текста 401-ошибки: на неё завязан контракт
// useAssistantProposalEvents (message.startsWith('401')). Тело ответа теперь
// непустое (конверт {status:'error'} от security-слоя), поэтому префикс
// гарантируем сами, а не полагаемся на пустое тело.
export function unauthorizedError(text: string): Error {
  const body = (text ?? '').trim();
  return new Error(body.startsWith('401') ? body : '401-Unauthorized: user is not authorized');
}

export interface ApiRequestOptions extends Omit<RequestInit, 'body'> {
  body?: BodyInit | Record<string, unknown> | null;
}

/**
 * 401 → OIDC-refresh → один retry с новым Bearer. Возвращает исходный Response,
 * если refresh неприменим (не OIDC-сессия, явный Authorization от вызывающего)
 * или не удался — тогда вызывающий обрабатывает 401 по-старому. Общий для запросов
 * и потоков (sse.ts): transport с собственным Bearer (SSE с Authorization-заголовком)
 * обязан идти через него, иначе его 401 сбрасывает уже обновлённую сессию.
 */
export async function withOidcTokenRefresh(
  response: Response,
  headers: Record<string, string>,
  explicitAuthorization: boolean,
  retry: (headers: Record<string, string>) => Promise<Response>,
): Promise<Response> {
  if (response.status !== 401 || explicitAuthorization || !isOidcSession()) return response;
  const renewed = await tryRefreshOidcSession();
  if (!renewed) return response;
  return retry({ ...headers, Authorization: `Bearer ${renewed}` });
}

/** Вытащить headers из options как Record (RequestInit.headers допускает Iterable). */
function requestHeaders(options: ApiRequestOptions): Record<string, string> {
  return (options.headers as Record<string, string>) ?? {};
}

/** Вызывающий передал собственный Authorization — токен сессии его не затирает. */
function hasExplicitAuthorization(headers: Record<string, string>): boolean {
  return typeof headers.Authorization === 'string' && headers.Authorization !== '';
}

interface ApiErrorEnvelope {
  status?: string;
  error?: {
    code?: string;
    message?: string;
    details?: { errors?: unknown } | null;
  };
}

/**
 * Ошибка конверта { status:'error', error:{...} }. message — дословно прежний
 * формат (`code: message` / `message`); errors[] — полный список ошибок валидации
 * из error.details.errors, когда бэкенд отдаёт все (например, FlowValidator).
 */
export class ApiRequestError extends Error {
  readonly code?: string;
  readonly status: number;
  readonly errors: string[];

  constructor(message: string, code: string | undefined, errors: string[], status: number) {
    super(message);
    this.name = 'ApiRequestError';
    this.code = code;
    this.errors = errors;
    this.status = status;
  }
}


function envelopeError(payload: ApiErrorEnvelope, statusText: string, status: number): ApiRequestError {
  const code = payload?.error?.code;
  const message = payload?.error?.message || statusText;
  const rawErrors = payload?.error?.details?.errors;
  const errors = Array.isArray(rawErrors)
    ? rawErrors.filter((item): item is string => typeof item === 'string' && item.trim() !== '')
    : [];
  return new ApiRequestError(code ? `${code}: ${message}` : message, code, errors, status);
}

function toBody(body: ApiRequestOptions['body']): BodyInit | null {
  if (body == null) return null;
  if (typeof body === 'string') return body;
  return JSON.stringify(body);
}

/** Конверт ошибки из тела ответа — та же ошибка, что у apiRequest; тело не конверт — null. */
function envelopeOf(text: string, statusText: string, status: number): ApiRequestError | null {
  let payload: ApiErrorEnvelope | null = null;
  try {
    payload = JSON.parse(text) as ApiErrorEnvelope;
  } catch {
    return null;
  }
  return payload?.status === 'error' ? envelopeError(payload, statusText, status) : null;
}

/** Статус ответа на ошибке: потребители (например, экспорт бенчмарка) классифицируют по нему. */
function withStatus(err: Error, status: number): Error {
  (err as Error & { status: number }).status = status;
  return err;
}

export async function apiRequest<T = unknown>(
  path: string,
  options: ApiRequestOptions = {},
): Promise<T> {
  const extraHeaders = requestHeaders(options);
  const explicitAuthorization = hasExplicitAuthorization(extraHeaders);
  const headers: Record<string, string> = {
    'Content-Type': 'application/json',
    ...extraHeaders,
  };
  const token = localStorage.getItem(TOKEN_KEY);
  if (token && !explicitAuthorization) headers.Authorization = `Bearer ${token}`;

  const url = `${API_PREFIX}${path}`;
  const send = (requestHeadersForCall: Record<string, string>): Promise<Response> => fetch(url, {
    method: options.method,
    headers: requestHeadersForCall,
    body: toBody(options.body),
    signal: options.signal,
    credentials: options.credentials,
    mode: options.mode,
    cache: options.cache,
  } as RequestInit);

  let response = await send(headers);
  options.signal?.throwIfAborted();
  response = await withOidcTokenRefresh(response, headers, explicitAuthorization, send);
  options.signal?.throwIfAborted();

  if (!response.ok) {
    if (response.status === 401) notifyUnauthorized(path);

    const contentType = response.headers.get('content-type') ?? '';
    if (contentType.includes('application/json')) {
      const payload = (await response.json()) as ApiErrorEnvelope;
      if (payload?.status === 'error') {
        throw envelopeError(payload, response.statusText, response.status);
      }
    }

    const text = await response.text();
    if (response.status === 401) throw unauthorizedError(text);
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
 * Возвращает сам Response: того, чего нет в теле, — например, числа строк выгрузки
 * и признака усечения в заголовках, — из одного Blob не узнать.
 */
export async function apiRequestBlobResponse(
  path: string,
  options: ApiRequestOptions = {},
): Promise<Response> {
  const extraHeaders = requestHeaders(options);
  const explicitAuthorization = hasExplicitAuthorization(extraHeaders);
  const headers: Record<string, string> = { ...extraHeaders };
  const token = localStorage.getItem(TOKEN_KEY);
  if (token && !explicitAuthorization) headers.Authorization = `Bearer ${token}`;

  const url = `${API_PREFIX}${path}`;
  const send = (requestHeadersForCall: Record<string, string>): Promise<Response> => fetch(url, {
    method: options.method,
    headers: requestHeadersForCall,
    signal: options.signal,
    credentials: options.credentials,
    mode: options.mode,
    cache: options.cache,
  } as RequestInit);

  let response = await send(headers);
  response = await withOidcTokenRefresh(response, headers, explicitAuthorization, send);

  if (!response.ok) {
    if (response.status === 401) notifyUnauthorized(path);
    const text = await response.text();
    // конверт ошибки разбирается как в apiRequest: вызывающий получает код и текст ошибки, а не сырой JSON
    if ((response.headers.get('content-type') ?? '').includes('application/json')) {
      const envelope = envelopeOf(text, response.statusText, response.status);
      if (envelope) throw envelope;
    }
    if (response.status === 401) throw unauthorizedError(text);
    throw withStatus(new Error(text || response.statusText), response.status);
  }

  return response;
}

export async function apiRequestBlob(
  path: string,
  options: ApiRequestOptions = {},
): Promise<Blob> {
  return (await apiRequestBlobResponse(path, options)).blob();
}

/**
 * NDJSON-streaming транспорт (сырой fetch + ReadableStream). В отличие от apiRequest,
 * стримящий эндпоинт отдаёт 'application/x-ndjson' — по одному JSON-объекту на строку,
 * с flush после каждой — и НЕ оборачивает их в конверт { status:'ok', data }. Каждая
 * распарсенная строка передаётся в onEvent. Повторяет Bearer/401-логику apiRequest;
 * отменяется через AbortSignal (переключение треда / кнопка stop).
 *
 * Ошибки, возникшие ПОСЛЕ того, как байты уже потекли, бэкенд присылает in-band
 * строкой {"type":"error",...} (servlet-level JSON-error разрушил бы стрим), поэтому
 * они проходят через onEvent, а не через throw.
 */
export interface StreamAssistantEvent {
  type: string;
  text?: string;
  stopReason?: string;
  code?: string;
  message?: string;
  /** Agent-side diagnosis (e.g. "ACP agent error -32603: Internal error"), shown under the message. */
  detail?: string;
}

export async function streamAssistantChat({
  url,
  body,
  signal,
  onEvent,
  headers: extraHeaders,
}: {
  url: string;
  body: unknown;
  signal: AbortSignal;
  onEvent: (event: StreamAssistantEvent) => void;
  /** Extra request headers (e.g. Idempotency-Key); merged over the defaults. */
  headers?: Record<string, string>;
}): Promise<boolean> {
  const explicitAuthorization = hasExplicitAuthorization(extraHeaders ?? {});
  const headers: Record<string, string> = {
    'Content-Type': 'application/json',
    ...extraHeaders,
  };
  const token = localStorage.getItem(TOKEN_KEY);
  if (token && !explicitAuthorization) headers.Authorization = `Bearer ${token}`;

  const send = (requestHeadersForCall: Record<string, string>): Promise<Response> => fetch(url, {
    method: 'POST',
    headers: requestHeadersForCall,
    body: JSON.stringify(body),
    signal,
  });

  let response = await send(headers);
  response = await withOidcTokenRefresh(response, headers, explicitAuthorization, send);

  if (!response.ok) {
    const path = url.startsWith(API_PREFIX) ? url.slice(API_PREFIX.length) : url;
    if (response.status === 401) notifyUnauthorized(path);
    const contentType = response.headers.get('content-type') ?? '';
    if (contentType.includes('application/json')) {
      const payload = (await response.json()) as ApiErrorEnvelope;
      if (payload?.status === 'error') {
        throw envelopeError(payload, response.statusText, response.status);
      }
    }
    const text = await response.text();
    if (response.status === 401) throw unauthorizedError(text);
    throw new Error(text || response.statusText);
  }

  const contentType = response.headers.get('content-type') ?? '';
  if (!contentType.includes('application/x-ndjson')) {
    throw new Error(`Unexpected stream content-type: ${contentType || 'missing'}`);
  }
  if (!response.body) {
    throw new Error('Stream response has no body');
  }

  const reader = response.body.getReader();
  const decoder = new TextDecoder();
  let buffer = '';
  // Логический конец стрима: протокол шлёт явный терминал ({done} или {error}).
  // Полагаться на закрытие транспорта НЕЛЬЗЯ — Vite-дев-прокси (и некоторые
  // prod-прокси) не форвардят завершение chunked-ответа, и fetch-reader тогда
  // никогда не получает read.done=true → Promise не резолвится, индикатор
  // загрузки зависает. Поэтому заканчиваем по терминальному событию сами.
  let finished = false;

  const handleLine = (line: string): void => {
    const trimmedLine = line.trim();
    if (!trimmedLine) return;
    let event: StreamAssistantEvent;
    try {
      event = JSON.parse(trimmedLine) as StreamAssistantEvent;
    } catch {
      // Пропускаем малформированную NDJSON-строку — строки самодостаточны.
      return;
    }
    onEvent(event);
    if (event.type === 'done' || event.type === 'error') {
      finished = true;
    }
  };

  try {
    let read = await reader.read();
    while (!read.done) {
      buffer += decoder.decode(read.value, { stream: true });
      let newlineIndex = buffer.indexOf('\n');
      while (newlineIndex !== -1) {
        handleLine(buffer.slice(0, newlineIndex));
        buffer = buffer.slice(newlineIndex + 1);
        if (finished) break;
        newlineIndex = buffer.indexOf('\n');
      }
      if (finished) break;
      read = await reader.read();
    }
    if (!finished) {
      // Транспорт закрылся без явного терминала — дочищаем хвост байтов без
      // завершающего '\n' (обрыв сети / усечённый стрим).
      buffer += decoder.decode();
      handleLine(buffer);
    }
  } finally {
    // Отпускаем reader. Если закончили по {done}/{error}, а транспорт ещё висит
    // (Vite-прокси), это разрывает fetch-стрим и даёт Promise разрешиться.
    // На уже закрытом стриме (read.done) cancel() — безусловный no-op.
    try {
      await reader.cancel();
    } catch {
      // reader уже отпущен/отменён — игнорируем.
    }
  }
  // false = транспорт закрылся (или висит) без {done}/{error} — ход оборван
  // на середине; вызывающий должен показать ошибку, а не молча зависнуть.
  return finished;
}
