/**
 * Чистые хелперы flow-debugger (без state/React): опции версий и детект draft'а.
 * Вынесены из useFlowDebugger, чтобы разрядить god-хук (05-decision §2.1/R1).
 */
export interface DraftVersion {
  version: string;
  canonical_name?: string;
  publication_status?: string;
  saved_at?: string;
  resource_version?: number;
}

export function toVersionOption(item: { version: string; status?: string; resource_version?: number }) {
  return {
    value: item.version,
    status: String(item.status || '').toLowerCase(),
    resourceVersion: item.resource_version,
  };
}

export function isDraftVersion(version: { status?: string } | null | undefined): boolean {
  return version?.status === 'DRAFT' || version?.status === 'draft';
}
