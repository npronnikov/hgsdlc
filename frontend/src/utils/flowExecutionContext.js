export function normalizeExecutionContextScope(scope) {
  return String(scope || '').trim().toLowerCase() === 'project' ? 'project' : 'run';
}

export function shouldShowExecutionContextSourceNode(scope) {
  const normalizedScope = normalizeExecutionContextScope(scope);
  return normalizedScope === 'run' || normalizedScope === 'project';
}

export function isExecutionContextSourceNodeRequired(scope) {
  return normalizeExecutionContextScope(scope) === 'run';
}
