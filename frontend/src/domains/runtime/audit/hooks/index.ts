/**
 * Витрина hooks audit. Машиная граница ui→api: хуки ходят в ../api, UI зовёт хуки.
 */

export {
  useRunAuditEvents,
  type UseRunAuditEventsArgs,
  type UseRunAuditEventsResult,
} from './useRunAuditEvents';

export { readLastRunId, writeLastRunId } from './useAuditLastRunId';
