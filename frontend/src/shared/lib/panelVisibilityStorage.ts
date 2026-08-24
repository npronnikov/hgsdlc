/**
 * Хранение скрытых панелей экрана в localStorage (run-console / flow-debug / benchmark lab).
 * Храним именно скрытые ключи, а не видимые: панели, добавленные в следующих версиях,
 * по умолчанию остаются видимыми.
 */

export function readStoredVisiblePanels(storageKey: string, allPanels: readonly string[]): string[] {
  if (typeof window === 'undefined' || !window.localStorage) {
    return [...allPanels];
  }
  try {
    const hidden: unknown = JSON.parse(window.localStorage.getItem(storageKey) || '');
    if (!Array.isArray(hidden)) {
      return [...allPanels];
    }
    return allPanels.filter((key) => !hidden.includes(key));
  } catch {
    return [...allPanels];
  }
}

export function storeVisiblePanels(
  storageKey: string,
  allPanels: readonly string[],
  visiblePanels: readonly string[],
): void {
  if (typeof window === 'undefined' || !window.localStorage) {
    return;
  }
  try {
    const hidden = allPanels.filter((key) => !visiblePanels.includes(key));
    window.localStorage.setItem(storageKey, JSON.stringify(hidden));
  } catch {
    // ignore localStorage errors
  }
}
