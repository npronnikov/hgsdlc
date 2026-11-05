/**
 * Единый ru/en formatter диагностик API (интеграционный контракт —
 * docs/architecture/api-errors.md, раздел «Frontend integration contract»).
 *
 * Иерархия источников (без дублирования проекций):
 *   1. details.violations[] — стабильный rule code + path + params →
 *      `errors.rules.<code>` c подстановкой параметров и меткой поля;
 *   2. неизвестный code → безопасный server message (при наличии) с контекстом
 *      поля, затем legacy-переводчик, затем общая фраза;
 *   3. legacy details.errors[] / message — существующие переводы RULES
 *      (translateLegacyError); неизвестное безопасное сообщение НЕ подменяется
 *      общей фразой «Не удалось сохранить»;
 *   4. 5xx и транспортный мусор (HTML/JSON-обломки) → локализованная безопасная
 *      фраза без технического payload.
 *
 * Toast остаётся кратким; полный набор строк отсюда отдаёт сводный компонент
 * (ErrorSummary), поэтому здесь ничего не усекается.
 */

import { i18n } from '@shared/i18n';
import type { Violation } from '@shared/api/request';
import { translateLegacyError } from '@shared/lib/errorMessages';

interface ErrorTexts {
  /** Локализованные строки диагностик в порядке бэкенда; усечения нет. */
  lines: string[];
  /** Бэкенд явно сообщил об усечении списка (details.violations_truncated). */
  truncated: boolean;
}

interface ErrorLike {
  code?: string;
  status?: number;
  message?: string;
  errors?: unknown;
  violations?: unknown;
  details?: unknown;
}

function asErrorLike(error: unknown): ErrorLike | null {
  if (error instanceof Error || (error && typeof error === 'object')) {
    return error as ErrorLike;
  }
  if (typeof error === 'string' && error.trim()) {
    return { message: error };
  }
  return null;
}

/** HTML/JSON-обломки показывать нельзя — только безопасную фразу. */
export function isSafeDisplayText(text: string): boolean {
  const trimmed = text.trim();
  if (!trimmed) return false;
  if (/^<(!doctype|html|[a-z][a-z0-9]*[\s/>])/i.test(trimmed)) return false;
  if (/^[{[]/.test(trimmed)) return false;
  // стек/SQL-фрагменты и «class names» — не пользовательский текст
  if (/^\s*at\s+\S+\(/m.test(trimmed)) return false;
  if (/[\u0000-\u0008\u000B\u000C\u000E-\u001F]/.test(trimmed)) return false;
  return true;
}

function unescapePointerSegment(segment: string): string {
  return segment.replace(/~1/g, '/').replace(/~0/g, '~');
}

function humanizeSegment(segment: string): string {
  return segment.replace(/_/g, ' ').replace(/\s+/g, ' ').trim();
}

/**
 * Метка поля из JSON Pointer (`/repositories/1/repo_url` →
 * «Репозитории › строка 2 › URL репозитория»). Числовой сегмент — строка
 * списка (1-based). Неизвестный сегмент — человекочитаимое имя из snake_case.
 */
export function fieldLabel(path?: string, location?: string): string {
  const parts: string[] = [];
  const segments = (path ?? '')
    .split('/')
    .slice(1)
    .map(unescapePointerSegment)
    .filter((segment) => segment !== '');
  for (const segment of segments) {
    if (/^\d+$/.test(segment)) {
      parts.push(i18n.t('errors.rowNumber', { number: Number(segment) + 1 }));
    } else {
      const key = `errors.fields.${segment}`;
      parts.push(i18n.exists(key) ? i18n.t(key) : humanizeSegment(segment));
    }
  }
  const field = parts.join(' › ');
  const locationKey = location ? `errors.locations.${location}` : '';
  const locationLabel = locationKey && i18n.exists(locationKey) ? i18n.t(locationKey) : '';
  if (locationLabel && field) {
    return `${locationLabel} ${field}`;
  }
  return field || locationLabel;
}

function joinField(field: string, text: string): string {
  // схлопываем пробелы: отсутствующие params (например, unit) интерполируются в ''
  const body = text.replace(/\s+/g, ' ').trim();
  if (!field) {
    return body;
  }
  return body ? `${field}: ${body}` : field;
}

function interpolateParams(v: Violation): Record<string, string> {
  const out: Record<string, string> = {};
  for (const [key, value] of Object.entries(v.params ?? {})) {
    if (key === 'unit' && typeof value === 'string') {
      // единицы — плюрализованные ключи errors.units.<unit>_{one,few,many,other};
      // форма выбирается по числу лимита (max/min), как в русском «1 символ / 5 символов»
      const count = Number(v.params?.max ?? v.params?.min ?? 1);
      out.unit = i18n.t(`errors.units.${value}`, {
        count: Number.isFinite(count) ? count : 1,
        defaultValue: value,
      });
    } else if (Array.isArray(value)) {
      out[key] = value.map(String).join(', ');
    } else if (value != null) {
      out[key] = String(value);
    }
  }
  return out;
}

/** Одна диагностика нарушения: rule code → перевод; fallback — server message. */
export function formatViolation(v: Violation): string {
  const field = fieldLabel(v.path, v.location);
  const ruleKey = `errors.rules.${v.code}`;
  if (i18n.exists(ruleKey)) {
    return joinField(field, i18n.t(ruleKey, interpolateParams(v)));
  }
  // Неизвестный новый code: безопасный server message с контекстом поля.
  const safeMessage = (v.message ?? '').trim();
  if (safeMessage && isSafeDisplayText(safeMessage)) {
    return joinField(field, translateLegacyError(safeMessage) ?? safeMessage);
  }
  return joinField(field, i18n.t('errors.unknownRule'));
}

function legacyLine(text: string): string {
  const translated = translateLegacyError(text);
  if (translated) {
    return translated;
  }
  // Неизвестное безопасное сообщение остаётся пользователю (не прячется за fallback).
  return isSafeDisplayText(text) ? text : i18n.t('errors.transportFallback');
}

/** Публичный вход для legacy-строк вне errorTexts (панели read-only валидации). */
export function formatLegacyErrorText(text: string): string {
  return legacyLine(text);
}

function stripCodePrefix(message: string, code?: string): string {
  if (code && message.startsWith(`${code}: `)) {
    return message.slice(code.length + 2);
  }
  return message;
}

/**
 * Единая точка чтения диагностик из ошибки транспорта (ApiRequestError или
 * что угодно). Пустые lines = «нет структурированных данных», вызывающий
 * подставляет свой fallback.
 */
export function errorTexts(error: unknown): ErrorTexts {
  const like = asErrorLike(error);
  if (!like) {
    return { lines: [], truncated: false };
  }
  const status = typeof like.status === 'number' ? like.status : undefined;
  const details = (typeof like.details === 'object' && like.details !== null && !Array.isArray(like.details)
    ? like.details
    : null) as Record<string, unknown> | null;
  const truncated = details?.violations_truncated === true;

  // Непредвиденный 5xx — безопасная локализованная фраза без payload.
  if (status !== undefined && status >= 500) {
    return { lines: [i18n.t('errors.serverError')], truncated: false };
  }

  const violations = Array.isArray(like.violations)
    ? (like.violations as Violation[]).filter((v) => v && typeof v.code === 'string')
    : [];
  if (violations.length > 0) {
    return { lines: violations.map(formatViolation), truncated };
  }

  const errors = Array.isArray(like.errors)
    ? (like.errors as unknown[]).filter((item): item is string => typeof item === 'string' && item.trim() !== '')
    : [];
  if (errors.length > 0) {
    return { lines: errors.map(legacyLine), truncated };
  }

  const message = (like.message ?? '').trim();
  if (message) {
    return { lines: [legacyLine(stripCodePrefix(message, like.code))], truncated };
  }
  return { lines: [], truncated };
}
