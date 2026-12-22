/**
 * Витрина hooks-слоя домена runtime/run-detail.
 */

// RunLike/NodeExecutionLike алиасятся: эти имена уже заняты в model/types.ts
// (ослабленные типы витрины), поэтому флоу-дебаггер берёт их как Polled*.
export { useRunPolling, type UseRunPollingResult } from './useRunPolling';

export type { RunLike as PolledRunLike, NodeExecutionLike as PolledNodeExecutionLike } from '../model/types';

export { usePrStates } from './usePrStates';
export { useNodeDetail, type UseNodeDetailArgs, type UseNodeDetailResult } from './useNodeDetail';
export {
  useRunPublishActions,
  type UseRunPublishActionsArgs,
  type UseRunPublishActionsResult,
} from './useRunPublishActions';
export {
  useAuditEvents,
  type UseAuditEventsArgs,
  type UseAuditEventsResult,
} from './useAuditEvents';
export {
  useNodeExecutionLog,
  type UseNodeExecutionLogArgs,
  type UseNodeExecutionLogResult,
} from './useNodeExecutionLog';
