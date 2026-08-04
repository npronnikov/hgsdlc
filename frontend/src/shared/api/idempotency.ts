/**
 * Единый источник заголовка идемпотентности (в frontend/ писался вручную в 9 местах
 * двумя способами — uuid v4 vs crypto). Здесь — одна реализация; запись заменит дубли.
 */

export const IDEMPOTENCY_KEY_HEADER = 'Idempotency-Key';

function uuid(): string {
  if (typeof crypto !== 'undefined' && typeof crypto.randomUUID === 'function') {
    return crypto.randomUUID();
  }
  // Fallback на случай отсутствия crypto.randomUUID.
  return 'xxxxxxxx-xxxx-4xxx-yxxx-xxxxxxxxxxxx'.replace(/[xy]/g, (c) => {
    const r = (Math.random() * 16) | 0;
    const v = c === 'x' ? r : (r & 0x3) | 0x8;
    return v.toString(16);
  });
}

export function idempotencyHeader(): string {
  return uuid();
}

/**
 * Готовый headers-объект с Idempotency-Key для POST/PATCH/PUT запросов.
 *
 * Заменяет копипасту `function idemHeaders() { return { [IDEMPOTENCY_KEY_HEADER]: idempotencyHeader() } }`,
 * которая дублировалась в 9 api-модулях, и inline-литералы `{ 'Idempotency-Key': idempotencyHeader() }`.
 */
export function withIdempotencyKey(): Record<string, string> {
  return { [IDEMPOTENCY_KEY_HEADER]: idempotencyHeader() };
}
