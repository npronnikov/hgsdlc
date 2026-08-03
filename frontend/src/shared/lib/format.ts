/**
 * Единый источник форматирования дат/чисел/длительностей (R7).
 *
 * В v1 (`frontend/`) было 6+ копий formatDate + 4 копии ACTIVE_RUN_STATUSES — здесь все
 * варианты собраны в один модуль. Имена функций явно кодируют формат, чтобы не было
 * «какую из 5 formatDate мне нужно».
 *
 * Варианты дат:
 *   - formatDate         — locale-agnostic, DD.MM.YYYY HH:MM (без секунд). Каталог, редакторы.
 *   - formatDateTimeRu   — ru-RU short date + medium time (с секундами). RunConsole, Audit.
 *   - formatDateTimeShortRu — ru-RU short + short (без секунд). Overview.
 *   - formatDateOnly     — YYYY-MM-DD (slice). API-поле date.
 */

// ───────── Числа ─────────

/**
 * Числовой форматтер с разделителями (en-US). Перенос из NodeDetailPanel /
 * runConsoleFormat.js. Чистая функция.
 */
export function formatTokenCount(value: unknown): string {
  const numeric = Number(value);
  if (!Number.isFinite(numeric)) {
    return '—';
  }
  return new Intl.NumberFormat('en-US').format(numeric);
}

// ───────── Даты ─────────

/** Locale-agnostic, DD.MM.YYYY HH:MM (без секунд). Каталог, редакторы. */
export function formatDate(input: string | number | Date | null | undefined): string {
  if (input == null || input === '') return '—';
  const date = input instanceof Date ? input : new Date(input);
  if (Number.isNaN(date.getTime())) return '—';
  return date.toLocaleString(undefined, {
    year: 'numeric',
    month: '2-digit',
    day: '2-digit',
    hour: '2-digit',
    minute: '2-digit',
  });
}

/**
 * ru-RU short date + medium time (с секундами). Используется в RunConsole, AuditTab,
 * NodeDetailPanel. Точная копия v1 `Intl.DateTimeFormat('ru-RU', { dateStyle: 'short',
 * timeStyle: 'medium' })` — критично для parity-check (DOM-текст сравнивается с v1).
 */
export function formatDateTimeRu(input: string | number | Date | null | undefined): string {
  if (!input) return '—';
  const date = input instanceof Date ? input : new Date(input);
  if (Number.isNaN(date.getTime())) return '—';
  return new Intl.DateTimeFormat('ru-RU', {
    dateStyle: 'short',
    timeStyle: 'medium',
  }).format(date);
}

/**
 * ru-RU short date + short time (без секунд). Overview, метрики. Отличается от
 * formatDateTimeRu отсутствием секунд в time.
 */
export function formatDateTimeShortRu(input: string | number | Date | null | undefined): string {
  if (!input) return '—';
  const date = input instanceof Date ? input : new Date(input);
  if (Number.isNaN(date.getTime())) return '—';
  return new Intl.DateTimeFormat('ru-RU', {
    dateStyle: 'short',
    timeStyle: 'short',
  }).format(date);
}

/**
 * Locale-agnostic toLocaleString() (для логов/audit, где секунды не важны но нужно
 * что-то универсальное). Совпадает с v1 `run-detail/model/runDetailUtils.ts formatDateTime`.
 */
export function formatDateTimeLocale(input: unknown): string {
  if (!input) return '—';
  const timestamp = new Date(String(input)).getTime();
  if (!Number.isFinite(timestamp)) return '—';
  return new Date(timestamp).toLocaleString();
}

/**
 * YYYY-MM-DD — slice первых 10 символов ISO-строки. Совпадает с v1
 * `run-detail/model/runDetailUtils.ts formatDateOnly`.
 */
export function formatDateOnly(value: unknown): string {
  if (!value) return '—';
  return String(value).slice(0, 10);
}

// ───────── Длительности ─────────

/**
 * Длительность в формате [H:]MM:SS. Перенос из runConsoleFormat.js / NodeDetailPanel.
 */
export function formatDuration(totalSeconds: number): string {
  const safeSeconds = Math.max(0, Number.isFinite(totalSeconds) ? Math.floor(totalSeconds) : 0);
  const hours = Math.floor(safeSeconds / 3600);
  const minutes = Math.floor((safeSeconds % 3600) / 60);
  const seconds = safeSeconds % 60;
  if (hours > 0) {
    return `${hours}:${String(minutes).padStart(2, '0')}:${String(seconds).padStart(2, '0')}`;
  }
  return `${minutes}:${String(seconds).padStart(2, '0')}`;
}

// ───────── Превью текста ─────────

/**
 * Превью user_request с обрезкой. Перенос из utils/runConsoleUserRequest.js.
 */
const USER_REQUEST_PREVIEW_LIMIT = 150;

export function formatRunConsoleUserRequest(value: unknown): string {
  const normalized = String(value ?? '').trim();
  if (!normalized) {
    return 'N/A';
  }
  if (normalized.length <= USER_REQUEST_PREVIEW_LIMIT) {
    return normalized;
  }
  return `${normalized.slice(0, USER_REQUEST_PREVIEW_LIMIT)}...`;
}
