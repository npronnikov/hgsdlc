import { canUseRunConsole, canUseProductLaunch, type PermissionHaver } from '@shared/rbac/roleModel';
/**
 * Построители путей к рантайм-страницам. Перенесено из frontend/src/auth/roleModel.js
 * (getRunsListPath / getRunDetailPath) — это path-builders, не RBAC-функции,
 * поэтому живут в lib, а не в rbac.
 */

type Params = Record<string, string | number | null | undefined>;
type GateReturnTo = 'product-pipeline' | 'gates-inbox';

export function getGateDetailPath(gate: { run_id: string; gate_id: string; gate_kind: string }, returnTo?: GateReturnTo): string {
  const gatePaths: Record<string, string> = {
    human_input: '/gate-input',
    human_approval: '/gate-approval',
    ai_clarification: '/gate-clarification',
  };
  return buildPath(gatePaths[gate.gate_kind] ?? '/gate-approval', {
    runId: gate.run_id,
    gateId: gate.gate_id,
    gateKind: gate.gate_kind,
    returnTo,
  });
}

export function getGateReturnDestination(user: PermissionHaver, runId: string | null, returnTo: string | null) {
  if (returnTo === 'gates-inbox') {
    return { pathname: '/gates-inbox', path: '/gates-inbox' };
  }
  const pathname = returnTo === 'product-pipeline' && runId && canUseProductLaunch(user)
    ? '/product-pipeline' : canUseRunConsole(user) ? '/run-console'
      : canUseProductLaunch(user) ? '/product-pipeline' : '/gates-inbox';
  return { pathname, path: buildPath(pathname, { runId: pathname === '/gates-inbox' ? null : runId }) };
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
