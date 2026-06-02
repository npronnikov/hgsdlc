export function resolveBenchmarkRunInstruction({ graphRuntimeRun, benchCase, instruction }) {
  const runtimeInstruction = String(graphRuntimeRun?.feature_request || '').trim();
  if (runtimeInstruction) {
    return runtimeInstruction;
  }

  const caseInstruction = String(benchCase?.instruction || '').trim();
  if (caseInstruction) {
    return caseInstruction;
  }

  const draftInstruction = String(instruction || '').trim();
  if (draftInstruction) {
    return draftInstruction;
  }

  return '—';
}
