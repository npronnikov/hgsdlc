/**
 * Контекст исполнения ноды — чистые хелперы для scope/source-node.
 * Порт 1:1 из frontend/src/utils/flowExecutionContext.js (12 строк).
 */

export function normalizeExecutionContextScope(
  scope: string | null | undefined,
): 'project' | 'run' {
  return String(scope ?? '').trim().toLowerCase() === 'project' ? 'project' : 'run';
}

export function shouldShowExecutionContextSourceNode(
  scope: string | null | undefined,
): boolean {
  const normalizedScope = normalizeExecutionContextScope(scope);
  return normalizedScope === 'run' || normalizedScope === 'project';
}

export function isExecutionContextSourceNodeRequired(
  scope: string | null | undefined,
): boolean {
  return normalizeExecutionContextScope(scope) === 'run';
}
