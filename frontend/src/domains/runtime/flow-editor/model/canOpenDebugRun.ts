/**
 * Предикат кнопки «Отладочный запуск» (переход editor → /flow-debug).
 */

export interface CanOpenDebugRunInput {
  canManageCatalog: boolean;
  debugFlowTarget: string | null | undefined;
  isCreateMode: boolean;
  startedInCreateMode: boolean;
  status: string | null | undefined;
}

// Отладка доступна только для выбранного черновика.
export function canOpenDebugRun({
  canManageCatalog,
  debugFlowTarget,
  isCreateMode,
  startedInCreateMode,
  status,
}: CanOpenDebugRunInput): boolean {
  if (!canManageCatalog || !debugFlowTarget || isCreateMode || startedInCreateMode) {
    return false;
  }
  return String(status ?? '').toLowerCase() === 'draft';
}
