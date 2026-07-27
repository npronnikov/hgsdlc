/**
 * Политика показа гейта в RunConsole. Перенос из frontend/src/utils/runConsoleGatePolicy.js.
 * Чистая функция, без состояния.
 */

interface RunWithGate {
  current_gate?: unknown;
  flow_canonical_name?: string;
}

export function shouldShowRunConsoleGate(run: RunWithGate | null | undefined): boolean {
  if (!run?.current_gate) {
    return false;
  }
  return !String(run?.flow_canonical_name || '').startsWith('benchmark:');
}
