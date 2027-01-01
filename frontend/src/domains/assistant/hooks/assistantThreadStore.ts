/** sessionStorage key prefix for per-thread draft persistence (#19). */
export const DRAFT_PREFIX = 'hg-assistant-draft:';

export const isAbort = (e: unknown): boolean => (e as Error)?.name === 'AbortError';

export function draftKey(owner: string, contextKey: string, id: string | null) {
  return JSON.stringify([owner, contextKey, id]);
}

export function forgetUserDrafts(owner: string) {
  const prefix = DRAFT_PREFIX + JSON.stringify([owner]).slice(0, -1) + ',';
  try {
    for (const key of Object.keys(sessionStorage)) {
      if (key.startsWith(prefix)) sessionStorage.removeItem(key);
    }
  } catch { /* Storage can be disabled. */ }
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
    // quota exceeded / private mode — the mounted composer still holds the draft.
  }
}

export function removeDraft(key: string): void {
  try {
    sessionStorage.removeItem(DRAFT_PREFIX + key);
  } catch {
    // ignore
  }
}
