/**
 * Чтение/запись выбранного вида панели изменённых файлов («дерево» / «список»).
 * Паттерн — infoPanelHeight.ts: window-guard, try/catch, валидация значения;
 * при ошибке или отсутствии сохранённого выбора — дефолт 'list' (обратная
 * совместимость с прежним поведением «плоский список»).
 *
 * Ключ общеприложенческий (не на конкретный run): вид — свойство предпочтения UI.
 */

export type ChangedFilesView = 'list' | 'tree';

export const CHANGED_FILES_VIEW_STORAGE_KEY = 'code.changedFilesView';

const DEFAULT_CHANGED_FILES_VIEW: ChangedFilesView = 'list';

export function readChangedFilesView(): ChangedFilesView {
  if (typeof window === 'undefined' || !window.localStorage) {
    return DEFAULT_CHANGED_FILES_VIEW;
  }
  try {
    const raw = window.localStorage.getItem(CHANGED_FILES_VIEW_STORAGE_KEY);
    return raw === 'tree' || raw === 'list' ? raw : DEFAULT_CHANGED_FILES_VIEW;
  } catch {
    return DEFAULT_CHANGED_FILES_VIEW;
  }
}

export function storeChangedFilesView(view: ChangedFilesView): void {
  if (typeof window === 'undefined' || !window.localStorage) {
    return;
  }
  if (view !== 'list' && view !== 'tree') {
    return;
  }
  try {
    window.localStorage.setItem(CHANGED_FILES_VIEW_STORAGE_KEY, view);
  } catch {
    // ignore localStorage errors
  }
}
