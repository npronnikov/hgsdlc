/**
 * useAuditLastRunId — тонкая обёртка над lastRunStorage для audit-страниц.
 *
 * lastRunStorage — localStorage-утилита (не сеть), живёт в shared/lib/lastRunStorage.ts
 * и подключается через @shared/index. Хук переэкспортирует только нужные функции,
 * оставляя UI чистым.
 */

import { readLastRunId, writeLastRunId } from '@shared/index';

export { readLastRunId, writeLastRunId };
