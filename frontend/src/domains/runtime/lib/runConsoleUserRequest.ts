/**
 * Превью user_request с обрезкой. Перенос из frontend/src/utils/runConsoleUserRequest.js.
 *
 * Реализован в @shared/lib/format.ts (formatRunConsoleUserRequest) — здесь тонкий
 * реэкспорт под доменным путём, чтобы страницы runtime могли брать все
 * RunConsole-утилиты из @domains/runtime/lib (R7: один источник, локальный путь).
 */

export { formatRunConsoleUserRequest } from '@shared/lib/format';
