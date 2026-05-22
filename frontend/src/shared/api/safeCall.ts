/**
 * Обёртки для унификации обработки ошибок на границе hook → api.
 *
 * Контракт, который повторялся в ~10 хуках/страницах вручную:
 *   try {
 *     return await apiCall();
 *   } catch (err) {
 *     if ((err as { errorFields?: unknown })?.errorFields) return; // AntD form validation
 *     message.errorFrom(err, 'Failed to X');
 *   }
 *
 * Здесь — две функции:
 *   - isFormValidationError(err) — распознаёт выброс AntD form.validateFields()
 *     (клиентская валидация уже подсвечена на полях, notification не нужен);
 *   - safeCall(fn, fallbackMessage) — выполняет fn, проглатывает form-validation
 *     ошибки, остальные показывет через message.errorFrom.
 *
 * Для вариантов с state-флагами (setLoading/setSubmitting в finally) — см. runMutation
 * (планируется в Milestone 1.5), сейчас безопасный охват только чистых try/catch.
 */

import { message } from '@shared/ui/notifications';

/** true если ошибка — это AntD form.validateFields() failure (validation errorFields).
 *  Такие ошибки НЕ нужно показывать как notification — AntD уже подсветил поля. */
export function isFormValidationError(err: unknown): boolean {
  return Boolean((err as { errorFields?: unknown })?.errorFields);
}

/** Выполнить async-операцию с обработкой ошибки по корпоративному шаблону:
 *  - AntD form validation errors (errorFields) — проглатываются молча
 *  - остальные ошибки — message.errorFrom(err, fallback)
 *  Возвращает результат или undefined при ошибке. */
export async function safeCall<T>(
  fn: () => Promise<T>,
  fallbackMessage: string,
): Promise<T | undefined> {
  try {
    return await fn();
  } catch (err) {
    if (isFormValidationError(err)) return undefined;
    message.errorFrom(err, fallbackMessage);
    return undefined;
  }
}
