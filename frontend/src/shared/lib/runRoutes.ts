import { canUseRunConsole, canUseProductLaunch, type PermissionHaver } from '@shared/rbac/roleModel';
/**
 * Построители путей к рантайм-страницам. Перенесено из frontend/src/auth/roleModel.js
 * (getRunsListPath / getRunDetailPath) — это path-builders, не RBAC-функции,
 * поэтому живут в lib, а не в rbac.
 */

type Params = Record<string, string | number | null | undefined>;

export function getGateDetailPath(gate: { run_id: string; gate_id: string; gate_kind: string }): string {
  const gatePaths: Record<string, string> = {
    human_input: '/gate-input',
    human_approval: '/gate-approval',
    ai_clarification: '/gate-clarification',
  };
  return buildPath(gatePaths[gate.gate_kind] ?? '/gate-approval', {
    runId: gate.run_id,
    gateId: gate.gate_id,
    gateKind: gate.gate_kind,
  });
}

function buildPath(pathname: string, params: Params = {}): string {
  const searchParams = new URLSearchParams();
  for (const [key, value] of Object.entries(params)) {
    if (value === null || value === undefined || value === '') continue;
    searchParams.set(key, String(value));
  }
  const query = searchParams.toString();
  return query ? `${pathname}?${query}` : pathname;
}

export function getRunsListPath(params: Params = {}): string {
  return buildPath('/run-console', params);
}

/** Console capability takes priority when both run surfaces are available. */
export function getRunDetailPath(
  user: PermissionHaver,
  runId: string,
  params: Params = {},
): string {
  const path = canUseRunConsole(user) ? '/run-console'
    : canUseProductLaunch(user) ? '/product-pipeline' : '/run-console';
  return buildPath(path, { ...params, runId });
}
