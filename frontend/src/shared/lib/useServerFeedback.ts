/**
 * useServerFeedback — общий хук персистентной обратной связи мутации для форм
 * на controlled-инпутах (редакторы каталога, админ-формы без AntD Form).
 *
 * Объединяет токен последней попытки, summary-ошибку
 * (ErrorSummary) и карту ошибок по полям (fieldErrorMap). Формы на AntD Form
 * вместо fieldErrorMap используют createFieldFeedback/form.setFields.
 *
 * Жизненный цикл:
 *   const fb = useServerFeedback();
 *   const token = fb.begin();
 *   try { await save(); if (fb.isCurrent(token)) fb.clear(); }
 *   catch (e) { fb.fail(token, e); }        // отказ предыдущей попытки игнорируется
 *   onChange={(v) => { fb.onFieldEdit('description'); setDescription(v); }}
 *   <ErrorSummary error={fb.summaryError} fallback="..." />
 */

import { useCallback, useEffect, useMemo, useRef, useState } from 'react';

import type { Violation } from '@shared/api/request';
import { errorTexts } from '@shared/lib/errorText';
import { fieldErrorMap, pointerToSegments, type NameSegments } from '@shared/lib/formErrors';

type FieldName = string | number | Array<string | number>;

function toSegments(name: FieldName): NameSegments {
  return Array.isArray(name) ? name : [name];
}

function joinSegments(segments: NameSegments): string {
  return segments.map((segment) => String(segment)).join('.');
}

function isUnder(path: string, prefix: string): boolean {
  return path === prefix || path.startsWith(`${prefix}.`);
}

export interface ServerFeedback {
  /** Начать мутацию; отказ предыдущей попытки больше не применяется. */
  begin(): number;
  /** Ответ всё ещё принадлежит текущей попытке и неизменённому черновику. */
  isCurrent(token: number): boolean;
  /** Запомнить отказ, только если это последняя попытка. */
  fail(token: number, error: unknown): void;
  /** Синхронно установить уже актуальную ошибку; async-операции используют begin/fail. */
  record(error: unknown): void;
  /** Успех/закрытие: забыть все диагностики. */
  clear(): void;
  /**
   * Пользователь правит поле: снимает только stale-диагностики этого поля
   * (чужие остаются). Актуальность ресурса проверяет вызывающий редактор.
   */
  onFieldEdit(name: FieldName): void;
  /** Есть ли видимые диагностики (для условного рендера сводки). */
  hasErrors: boolean;
  /** Ошибка для ErrorSummary (с снятыми полями). */
  summaryError: unknown;
  /** Тексты по верхнеуровневым полям controlled-формы. */
  fieldErrors: Record<string, string[]>;
}

export function useServerFeedback(): ServerFeedback {
  const attemptRef = useRef(0);
  const [error, setError] = useState<unknown>(null);
  const [dismissed, setDismissed] = useState<string[]>([]);

  const begin = useCallback((): number => ++attemptRef.current, []);
  const isCurrent = useCallback((token: number): boolean => token === attemptRef.current, []);

  useEffect(() => () => { ++attemptRef.current; }, []);

  const fail = useCallback((token: number, err: unknown): void => {
    if (token !== attemptRef.current) {
      return;
    }
    setError(err);
    setDismissed([]);
  }, []);

  const record = useCallback((err: unknown): void => {
    ++attemptRef.current;
    setError(err);
    setDismissed([]);
  }, []);

  const clear = useCallback((): void => {
    ++attemptRef.current;
    setError(null);
    setDismissed([]);
  }, []);

  const onFieldEdit = useCallback((name: FieldName): void => {
    // Pending-ответ относится к прежней revision; уже показанные ошибки
    // остальных полей остаются до их исправления или следующего ответа.
    ++attemptRef.current;
    const prefix = joinSegments(toSegments(name));
    setDismissed((prev) => (prev.includes(prefix) ? prev : [...prev, prefix]));
  }, []);

  const summaryError = useMemo<unknown>(() => {
    if (!error) {
      return null;
    }
    const like = error as {
      violations?: unknown;
      errors?: unknown;
      code?: string;
      status?: number;
      details?: unknown;
      message?: string;
    };
    const violations = Array.isArray(like?.violations) ? (like.violations as Violation[]) : null;
    if (!violations || dismissed.length === 0) {
      return error;
    }
    const kept = violations.filter((violation) => {
      const segments = violation.location === 'body' ? pointerToSegments(violation.path) : null;
      if (!segments) {
        return true;
      }
      const path = joinSegments(segments);
      return !dismissed.some((prefix) => isUnder(path, prefix));
    });
    if (kept.length === violations.length) {
      return error;
    }
    // Backend дублирует violations в errors[]. Убираем только соответствующие
    // снятым violations строки (с учётом повторов), сохраняя независимые legacy errors.
    const removedMessages = new Map<string, number>();
    for (const violation of violations) {
      if (!kept.includes(violation) && violation.message) {
        removedMessages.set(violation.message, (removedMessages.get(violation.message) ?? 0) + 1);
      }
    }
    const originalLegacyErrors = Array.isArray(like.errors) ? like.errors : [];
    const legacyErrors = originalLegacyErrors.filter((item, index) => {
      // Некоторые legacy validators сохраняют старую формулировку message,
      // отличную от violation.message. Их проекция 1:1 остаётся позиционной.
      if (originalLegacyErrors.length === violations.length) {
        return kept.includes(violations[index]!);
      }
      const count = typeof item === 'string' ? removedMessages.get(item) ?? 0 : 0;
      if (count === 0) return true;
      removedMessages.set(item, count - 1);
      return false;
    });
    if (kept.length === 0 && legacyErrors.length === 0) {
      return null;
    }
    return { ...like, message: like.message, violations: kept, errors: legacyErrors };
  }, [error, dismissed]);

  const fieldErrors = useMemo(() => fieldErrorMap(summaryError), [summaryError]);
  const hasErrors = useMemo(() => errorTexts(summaryError).lines.length > 0, [summaryError]);

  return { begin, isCurrent, fail, record, clear, onFieldEdit, hasErrors, summaryError, fieldErrors };
}
