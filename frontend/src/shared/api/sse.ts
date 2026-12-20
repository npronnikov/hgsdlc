/**
 * SSE-транспорт (сырой fetch + ReadableStream). Как и streamAssistantChat, нужен
 * потому что EventSource не умеет отправлять Authorization-заголовок — Bearer
 * кладём в fetch, а кадры `event:`/`data:` парсим сами. В отличие от NDJSON-
 * стрима терминального события нет: подписка живёт, пока сокет не закроется или
 * её не оборвут через AbortSignal; переподписка — на стороне вызывающего.
 */

import {
  API_PREFIX,
  ApiRequestError,
  TOKEN_KEY,
  notifyUnauthorized,
  unauthorizedError,
  withOidcTokenRefresh,
} from './request';

export interface SseEvent {
  /** Имя кадра (`event:`), по умолчанию 'message' (спецификация SSE). */
  event: string;
  /** Тело кадра (`data:`) без финального перевода строки. */
  data: string;
}

/**
 * Разбор одного SSE-кадра (текст между пустыми строками). Комментарии (`: ...`,
 * heartbeat) и неизвестные поля игнорируются; несколько `data:`-строк склеиваются
 * через '\n' по спецификации. Возвращает null, если в кадре нет ни одной data-строки.
 */
export type AssistantSseEvent = SseEvent;

export function parseSseFrame(frame: string): SseEvent | null {
  let eventName = 'message';
  const dataLines: string[] = [];
  for (const rawLine of frame.split('\n')) {
    const line = rawLine.endsWith('\r') ? rawLine.slice(0, -1) : rawLine;
    if (!line || line.startsWith(':')) continue;
    const colon = line.indexOf(':');
    const field = colon === -1 ? line : line.slice(0, colon);
    const value = colon === -1 ? '' : line.slice(colon + 1).replace(/^ /, '');
    if (field === 'event') {
      eventName = value;
    } else if (field === 'data') {
      dataLines.push(value);
    }
  }
  if (dataLines.length === 0) return null;
  return { event: eventName, data: dataLines.join('\n') };
}

/**
 * Открыть SSE-канал бэкенда и раздавать кадры в onEvent до закрытия сокета.
 * Резолвится при завершении стрима (обрыв/закрытие) — вызывающий решает,
 * переподписываться ли; бросается при ошибке запроса/стрима (кроме abort).
 */
export async function streamSseEvents({
  path,
  signal,
  onEvent,
  allowDisabled = false,
  onActivity,
}: {
  path: string;
  signal: AbortSignal;
  onEvent: (event: SseEvent) => void;
  allowDisabled?: boolean;
  onActivity?: () => void;
}): Promise<'closed' | 'disabled'> {
  const token = localStorage.getItem(TOKEN_KEY);
  const headers: Record<string, string> = { Accept: 'text/event-stream' };
  if (token) headers.Authorization = `Bearer ${token}`;

  const send = (requestHeaders: Record<string, string>): Promise<Response> =>
    fetch(`${API_PREFIX}${path}`, { headers: requestHeaders, signal });
  // Токен мог обновиться, пока запрос шёл (например, перечитыванием предложений
  // перед подпиской): устаревший 401 обновляет сессию, а не сбрасывает её.
  const response = await withOidcTokenRefresh(await send(headers), headers, false, send);

  if (allowDisabled && response.status === 204) return 'disabled';

  if (!response.ok) {
    if (response.status === 401) notifyUnauthorized(path);
    const text = await response.text();
    if (response.status === 401) throw unauthorizedError(text);
    throw new ApiRequestError(text || response.statusText, undefined, [], response.status);
  }

  const contentType = response.headers.get('content-type') ?? '';
  if (!contentType.includes('text/event-stream')) {
    throw new Error(`Unexpected stream content-type: ${contentType || 'missing'}`);
  }
  if (!response.body) {
    throw new Error('Stream response has no body');
  }

  const reader = response.body.getReader();
  const decoder = new TextDecoder();
  let buffer = '';
  const maxFrameChars = 4 * 1024 * 1024;

  const dispatchBuffer = (): void => {
    // Кадры разделяются пустой строкой; неполный хвост остаётся в буфере.
    let boundary = buffer.indexOf('\n\n');
    while (boundary !== -1) {
      if (boundary > maxFrameChars) throw new Error('SSE frame exceeds limit');
      const frame = parseSseFrame(buffer.slice(0, boundary));
      if (frame) onEvent(frame);
      buffer = buffer.slice(boundary + 2);
      boundary = buffer.indexOf('\n\n');
    }
    if (buffer.length > maxFrameChars) throw new Error('SSE frame exceeds limit');
  };

  try {
    let read = await reader.read();
    while (!read.done) {
      onActivity?.();
      buffer += decoder.decode(read.value, { stream: true });
      // Нормализуем CRLF-разделители кадров к \n\n до поиска границы.
      buffer = buffer.replace(/\r\n/g, '\n');
      dispatchBuffer();
      read = await reader.read();
    }
    buffer += decoder.decode();
    buffer = buffer.replace(/\r\n/g, '\n');
    dispatchBuffer();
    // An unterminated SSE frame is incomplete and is discarded on reconnect.
    return 'closed';
  } finally {
    try {
      await reader.cancel();
    } catch {
      // reader уже отпущен/отменён — игнорируем.
    }
  }
}

/** Backwards-compatible Assistant/app-log reader using the same bearer SSE transport. */
export async function streamAssistantEvents(options: {
  path: string;
  signal: AbortSignal;
  onEvent: (event: AssistantSseEvent) => void;
}): Promise<void> {
  await streamSseEvents(options);
}
