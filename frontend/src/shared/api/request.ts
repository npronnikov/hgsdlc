/**
 * Единый транспорт к бэкенду. Контракт сохранён дословно из frontend/src/api/request.js:
 *   - префикс ./api (относительный — резолвится от адреса страницы, см. API_PREFIX);
 *   - Bearer из localStorage['authToken'];
 *   - разворот конверта { status:'ok', data } → data;
 *   - 401 (кроме /auth/*) → событие UNAUTHORIZED_EVENT (подписан AuthProvider).
 */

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
 * Структурное нарушение из error.details.violations (контракт —
 * docs/architecture/api-errors.md). Заполняются только значимые для правила поля.
 */
export interface Violation {
  code: string;
  location?: string;
  path?: string;
  message?: string;
  params?: Record<string, unknown>;
}

interface ApiErrorEnvelope {
  status?: string;
  error?: {
    code?: string;
    message?: string;
    details?: { errors?: unknown; violations?: unknown } | null;
  };
}

function isPlainObject(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null && !Array.isArray(value);
}

function toViolation(value: unknown): Violation | null {
  if (!isPlainObject(value) || typeof value.code !== 'string' || !value.code) {
    return null;
  }
  return {
    code: value.code,
    location: typeof value.location === 'string' ? value.location : undefined,
    path: typeof value.path === 'string' ? value.path : undefined,
    message: typeof value.message === 'string' ? value.message : undefined,
    params: isPlainObject(value.params) ? (value.params as Record<string, unknown>) : undefined,
  };
}

/**
 * Ошибка конверта { status:'error', error:{...} }. message — дословно прежний
 * формат (`code: message` / `message`); errors[] — полный список ошибок валидации
 * из error.details.errors, когда бэкенд отдаёт все (например, FlowValidator).
 * violations/details — структурированные нарушения (additive-контракт); legacy
 * consumers читают только message/errors, новые — violations.
 */
export class ApiRequestError extends Error {
  readonly code?: string;
  readonly status: number;
  readonly errors: string[];
  readonly violations: Violation[];
  readonly details: Record<string, unknown> | null;

  constructor(
    message: string,
    code: string | undefined,
    errors: string[],
    status: number,
    violations: Violation[] = [],
    details: Record<string, unknown> | null = null,
  ) {
    super(message);
    this.name = 'ApiRequestError';
    this.code = code;
    this.errors = errors;
    this.status = status;
    this.violations = violations;
    this.details = details;
  }
}

function envelopeError(payload: ApiErrorEnvelope, statusText: string, status: number): ApiRequestError {
  const code = payload?.error?.code;
  const message = payload?.error?.message || statusText;
  const details = isPlainObject(payload?.error?.details) ? payload.error.details : null;
  const rawErrors = details?.errors;
  const errors = Array.isArray(rawErrors)
    ? rawErrors.filter((item): item is string => typeof item === 'string' && item.trim() !== '')
    : [];
  const violations = Array.isArray(details?.violations)
    ? details.violations.map(toViolation).filter((v): v is Violation => v !== null)
    : [];
  return new ApiRequestError(
    code ? `${code}: ${message}` : message,
    code,
    errors,
    status,
    violations,
    details,
  );
}

/** Конверт распознаём по структуре, а не по content-type: прокси иногда его «съедают». */
function parseErrorEnvelope(text: string): ApiErrorEnvelope | null {
  if (!text) return null;
  try {
    const parsed: unknown = JSON.parse(text);
    if (isPlainObject(parsed) && parsed.status === 'error') {
      return parsed as ApiErrorEnvelope;
    }
  } catch {
    // не-JSON (HTML-страница прокси, plain text) — трактуем как transport-отказ
  }
  return null;
}

/**
 * Единый декодер HTTP-отказа для JSON-, blob- и stream-транспортов: тело читается
 * ровно один раз (await response.text()), все ветки выводятся из прочитанного
 * текста — повторное response.json()/text() бросило бы «body already read». Ветки:
 *   - штатный конверт → ApiRequestError (code/status/errors/violations/details);
 *   - 401 без конверта → unauthorizedError (контракт message.startsWith('401'));
 *   - прочее (malformed JSON, HTML, plain text) → Error с legacy сообщением
 *     `text || statusText` и статусом; presentation-слой решает, что показывать.
 * Abort/network rejection сюда не доходит — fetch отклоняется до чтения тела.
 */
async function readApiError(response: Response): Promise<Error> {
  const text = await response.text();
  const payload = parseErrorEnvelope(text);
  if (payload) {
    return envelopeError(payload, response.statusText, response.status);
  }
  if (response.status === 401) {
    return unauthorizedError(text);
  }
  const error = new Error(text || response.statusText) as Error & { status?: number };
  error.status = response.status;
  return error;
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

  const response = await fetch(`${API_PREFIX}${path}`, {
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
    throw await readApiError(response);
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

  const response = await fetch(`${API_PREFIX}${path}`, {
    method: options.method,
    headers,
    signal: options.signal,
    credentials: options.credentials,
    mode: options.mode,
    cache: options.cache,
  } as RequestInit);

  if (!response.ok) {
    if (response.status === 401) notifyUnauthorized(path);
    // тот же декодер, что и у apiRequest: валидационный конверт в blob-ответе
    // приходит нормализованным ApiRequestError, а не строкой JSON. Статус
    // сохранён на ошибке: потребители (экспорт бенчмарка) классифицируют по нему.
    throw await readApiError(response);
  }

  return response.blob();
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
  const token = localStorage.getItem(TOKEN_KEY);
  const headers: Record<string, string> = {
    'Content-Type': 'application/json',
    ...extraHeaders,
  };
  if (token) headers.Authorization = `Bearer ${token}`;

  const response = await fetch(url, {
    method: 'POST',
    headers,
    body: JSON.stringify(body),
    signal,
  });

  if (!response.ok) {
    const path = url.startsWith(API_PREFIX) ? url.slice(API_PREFIX.length) : url;
    if (response.status === 401) notifyUnauthorized(path);
    // Отказ до начала стрима — тот же декодер, что и у rest-транспорта. In-band
    // ошибки самого стрима ({"type":"error"}) живут в onEvent и здесь не проходят.
    throw await readApiError(response);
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
