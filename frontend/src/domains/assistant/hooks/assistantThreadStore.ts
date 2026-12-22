import type { AssistantMode } from './useAssistantMode';

/** sessionStorage key prefix for per-thread draft persistence (#19). */
export const DRAFT_PREFIX = 'hg-assistant-draft:';

export const nowIso = (): string => new Date().toISOString();

export const isAbort = (e: unknown): boolean => (e as Error)?.name === 'AbortError';

export function accessDenied(error: unknown): boolean {
  const status = (error as { status?: number } | null)?.status;
  return status === 401 || status === 403 || status === 404 || status === 410;
}

// Shared key (gate:<gateId> | conversationId) for the message cache, draft store, and closure-race guard.
export function threadKey(
  mode: AssistantMode,
  gateId: string | null,
  conversationId: string | null,
  context: string | null = null,
): string {
  if (mode === 'gate') return gateId ? `gate:${gateId}` : 'gate:__none__';
  return conversationId ?? `chat:none@${context ?? 'global'}`;
}

export function readDraft(key: string): string | null {
  try {
    return sessionStorage.getItem(DRAFT_PREFIX + key);
  } catch {
    return null;
  }
}

export function writeDraft(key: string, value: string): void {
  try {
    sessionStorage.setItem(DRAFT_PREFIX + key, value);
  } catch {
    // quota exceeded / private mode — in-memory map still holds the draft.
  }
}

export function removeDraft(key: string): void {
  try {
    sessionStorage.removeItem(DRAFT_PREFIX + key);
  } catch {
    // ignore
  }
}
