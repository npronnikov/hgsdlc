/**
 * Предикат кнопки «Отладочный запуск» (переход editor → /flow-debug).
 */

export interface CanOpenDebugRunInput {
  canManageCatalog: boolean;
  debugFlowTarget: string | null | undefined;
  isCreateMode: boolean;
  startedInCreateMode: boolean;
  status: string | null | undefined;
  draftForMajor: boolean;
}

// Published-версия тоже даёт вход в отладку, если у её major есть свой драфт.
export function canOpenDebugRun({
  canManageCatalog,
  debugFlowTarget,
  isCreateMode,
  startedInCreateMode,
  status,
  draftForMajor,
}: CanOpenDebugRunInput): boolean {
  if (!canManageCatalog || !debugFlowTarget || isCreateMode || startedInCreateMode) {
    return false;
  }
  return String(status ?? '').toLowerCase() === 'draft' || draftForMajor === true;
}
