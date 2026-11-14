const nonRecoverableStartErrors = new Set([
  'RUN_START_REJECTED', 'RUN_WORKSPACE_UNUSABLE', 'RUN_START_INTERRUPTED',
]);

export function hasRunStartFailure(run: { error_code?: string | null } | null | undefined): boolean {
  return nonRecoverableStartErrors.has(run?.error_code || '');
}
