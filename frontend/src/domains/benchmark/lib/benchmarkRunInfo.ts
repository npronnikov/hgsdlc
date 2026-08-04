/**
 * Резолвер инструкции Benchmark Run. Порт дословный из frontend/src/utils/benchmarkRunInfo.js.
 */

interface GraphRuntimeRunLike {
  feature_request?: string | null;
}

interface BenchCaseLike {
  instruction?: string | null;
}

export interface ResolveBenchmarkRunInstructionArgs {
  graphRuntimeRun?: GraphRuntimeRunLike | null;
  benchCase?: BenchCaseLike | null;
  instruction?: string | null;
}

export function resolveBenchmarkRunInstruction({
  graphRuntimeRun,
  benchCase,
  instruction,
}: ResolveBenchmarkRunInstructionArgs): string {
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
