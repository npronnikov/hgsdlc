import type { AssistantMode } from './useAssistantMode';

/** sessionStorage key prefix for per-thread draft persistence (#19). */
export const DRAFT_PREFIX = 'hg-assistant-draft:';

export const nowIso = (): string => new Date().toISOString();

export const isAbort = (e: unknown): boolean => (e as Error)?.name === 'AbortError';

// The empty panel's key is namespaced by the window's page context, so a draft
// typed on one screen never leaks into the "new chat" of another.
let chatNoneContext: string | null = null;

/** Refreshes the empty-panel namespace; AssistantWindow calls it on page change. */
export function setChatNoneContext(contextKey: string | null): void {
  chatNoneContext = contextKey;
}

// Shared key (gate:<gateId> | conversationId) for the message cache, draft store, and closure-race guard.
export function threadKey(
  mode: AssistantMode,
  gateId: string | null,
  conversationId: string | null,
): string {
  if (mode === 'gate') return gateId ? `gate:${gateId}` : 'gate:__none__';
  return conversationId ?? `chat:none@${chatNoneContext ?? 'global'}`;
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
