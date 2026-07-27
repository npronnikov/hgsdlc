/**
 * Чистые хелперы flow-debugger (без state/React): опции версий, детект draft'а,
 * retryable error-codes. Вынесены из useFlowDebugger, чтобы разрядить god-хук
 * (05-decision §2.1/R1).
 *
 * Замечание: в debug/lib/flowDebuggerFormat.ts есть отдельные копии isDraftVersion и
 * RETRYABLE_NODE_ERROR_CODES (для UI) — сознательный дубль UI-слоя, не канон.
 */
export interface DraftVersion {
  version: string;
  canonical_name?: string;
  publication_status?: string;
}

export function toVersionOption(item: { version: string; status?: string; resource_version?: number }) {
  return {
    value: item.version,
    status: String(item.status || '').toLowerCase(),
    resourceVersion: item.resource_version,
  };
}

export function isDraftVersion(version: { status?: string } | undefined): boolean {
  return version?.status === 'DRAFT' || version?.status === 'draft';
}

export const RETRYABLE_NODE_ERROR_CODES = [
  'NODE_VALIDATION_FAILED',
  'AGENT_EXECUTION_FAILED',
  'AGENT_SESSION_RESUME_FAILED',
  'ACP_REQUEST_FAILED',
  'NODE_SUMMARY_VALIDATION_FAILED',
  'MAX_LOOP_COUNT_EXCEEDED',
  'COMMAND_EXECUTION_FAILED',
];
