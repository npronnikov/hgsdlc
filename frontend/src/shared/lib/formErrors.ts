/**
 * AntD-адаптер серверных диагностик в поля формы (контракт —
 * docs/architecture/api-errors.md, «Frontend integration contract»).
 *
 * Правила:
 *   - в поля попадают только body-violations с path, у которого есть
 *     отрендеренное поле (form.getFieldInstance); текст — из единого
 *     форматтера (rule/path/params);
 *   - неизвестный path, query/header-нарушения и legacy-строки остаются в
 *     исходной ошибке для сводки ErrorSummary;
 *   - очистка снимает ТОЛЬКО ошибки, назначенные этим адаптером (свои), и
 *     только по указанным путям — пользовательское исправление поля не
 *     затирает чужую диагностику. Актуальность ответа проверяет вызывающий код.
 */

import type { FormInstance } from 'antd';
import type { NamePath } from 'antd/es/form/interface';

import { errorTexts, formatViolation } from '@shared/lib/errorText';
import type { Violation } from '@shared/api/request';

export type NameSegments = Array<string | number>;

/** JSON Pointer (`/repositories/1/repo_url`) → AntD NamePath-сегменты. */
export function pointerToSegments(path?: string): NameSegments | null {
  if (!path) {
    return null;
  }
  const segments = path
    .split('/')
    .slice(1)
    .map((segment) => segment.replace(/~1/g, '/').replace(/~0/g, '~'));
  if (segments.length === 0 || segments.some((segment) => segment === '')) {
    return null;
  }
  return segments.map((segment) => (/^\d+$/.test(segment) ? Number(segment) : segment));
}

function samePath(a: NameSegments, b: readonly (string | number)[]): boolean {
  return a.length === b.length && a.every((segment, i) => String(segment) === String(b[i]));
}

function isPrefixOf(prefix: NameSegments, path: NameSegments): boolean {
  return (
    prefix.length <= path.length &&
    prefix.every((segment, i) => String(segment) === String(path[i]))
  );
}

interface AppliedFieldError {
  path: NameSegments;
  texts: string[];
}

interface FieldFeedback {
  /** Назначить ошибки доступным полям; исходная ошибка остаётся для сводки. */
  apply(error: unknown): void;
  /**
   * Снять свои ошибки с полей path (или с его подобластей — при удалении/
   * перестановке строк списка). Пользовательские rules не затрагиваются:
   * сбрасываются только те пути, что назначал apply.
   */
  clear(path: NamePath): void;
  clearAll(): void;
}

export function createFieldFeedback(form: FormInstance): FieldFeedback {
  let applied: AppliedFieldError[] = [];

  const writeErrors = (entries: Array<{ path: NameSegments; texts: string[] }>): void => {
    if (entries.length === 0) {
      return;
    }
    form.setFields(
      entries.map((entry) => ({ name: entry.path as NamePath, errors: entry.texts })),
    );
  };

  return {
    apply(error: unknown): void {
      const byPath: AppliedFieldError[] = [];

      const like = error as { violations?: unknown; status?: number } | null;
      const violations = Array.isArray(like?.violations) ? (error as { violations: Violation[] }).violations : [];
      const texts = errorTexts(error);

      if (violations.length > 0) {
        violations.forEach((violation, index) => {
          const segments = violation.location === 'body' ? pointerToSegments(violation.path) : null;
          const text = texts.lines[index] ?? formatViolation(violation);
          if (segments && form.getFieldInstance(segments as NamePath)) {
            const existing = byPath.find((entry) => samePath(entry.path, segments));
            if (existing) {
              existing.texts.push(text);
            } else {
              byPath.push({ path: segments, texts: [text] });
            }
          }
        });
      }

      // прежние серверные ошибки уходят: показываем актуальный набор
      this.clearAll();
      writeErrors(byPath);
      applied = byPath;
    },

    clear(path: NamePath): void {
      const target = (Array.isArray(path) ? path : [path]) as NameSegments;
      const stale = applied.filter((entry) => isPrefixOf(target, entry.path));
      if (stale.length === 0) {
        return;
      }
      writeErrors(stale.map((entry) => ({ path: entry.path, texts: [] })));
      applied = applied.filter((entry) => !stale.includes(entry));
    },

    clearAll(): void {
      if (applied.length > 0) {
        writeErrors(applied.map((entry) => ({ path: entry.path, texts: [] })));
        applied = [];
      }
    },
  };
}

/**
 * Карта «верхнеуровневое поле → тексты» для форм на controlled-инпутах
 * (редакторы каталога не используют AntD Form). Ключ — первый сегмент path
 * (`/repositories/1/repo_url` → 'repositories'); diagnostics без path и
 * non-body-нарушения в карту не попадают — они остаются в сводке.
 */
export function fieldErrorMap(error: unknown): Record<string, string[]> {
  const like = error as { violations?: unknown } | null;
  const violations = Array.isArray(like?.violations) ? (error as { violations: Violation[] }).violations : [];
  if (violations.length === 0) {
    return {};
  }
  const lines = errorTexts(error).lines;
  const map: Record<string, string[]> = {};
  violations.forEach((violation, index) => {
    if (violation.location !== 'body') {
      return;
    }
    const segments = pointerToSegments(violation.path);
    if (!segments || segments.length === 0 || typeof segments[0] !== 'string') {
      return;
    }
    const key = segments[0];
    const text = lines[index] ?? formatViolation(violation);
    (map[key] ??= []).push(text);
  });
  return map;
}
