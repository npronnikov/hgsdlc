export function shouldShowRunConsoleGate(run) {
  if (!run?.current_gate) {
    return false;
  }
  return !String(run?.flow_canonical_name || '').startsWith('benchmark:');
}
