import { useEffect, useMemo, useState } from 'react';
import { useLocation } from 'react-router-dom';
import { fetchCurrentGateId } from '../api';
import { derivePageContext, type DerivedPageContext } from '../model';

export type AssistantMode = 'gate' | 'stub';

export interface AssistantContext {
  mode: AssistantMode;
  gateId: string | null;
  runId: string | null;
  /** True while a gate tab's current gate is being resolved — send is unsafe. */
  resolving: boolean;
}

const GATE_ROUTES = ['/human-gate', '/gate-input', '/gate-approval'];
const GATE_TAB_ROUTES = ['/run-console', '/flow-debug'];

interface Detected {
  mode: AssistantMode;
  gateId: string | null;
  runId: string | null;
  /** gate tab route: gateId must be resolved from the backend (run.current_gate). */
  needsFetch: boolean;
}

/**
 * PURE route-based detection (no React) — unit-testable.
 * - Dedicated gate pages (/human-gate, /gate-input, /gate-approval): gateId from query.
 * - Gate tabs (/run-console, /flow-debug) with a runId: gateId resolved via backend.
 * - Everything else: stub mode.
 */
export function detectGateContext(pathname: string, search: string): Detected {
  const params = new URLSearchParams(search);
  const runId = params.get('runId');
  const queryGateId = params.get('gateId');

  if (GATE_ROUTES.includes(pathname)) {
    return { mode: queryGateId ? 'gate' : 'stub', gateId: queryGateId, runId, needsFetch: false };
  }
  if (GATE_TAB_ROUTES.includes(pathname) && runId) {
    return { mode: 'gate', gateId: null, runId, needsFetch: true };
  }
  return { mode: 'stub', gateId: null, runId: null, needsFetch: false };
}

/**
 * Resolves the assistant mode + gateId from the current route. On gate tabs it
 * fetches the run's current gate; while that is in flight the chat must disable
 * send (mode stays 'gate' with resolving=true) rather than silently routing to
 * the stub transport.
 */
export function useAssistantMode(): AssistantContext {
  const location = useLocation();
  const { mode, gateId, runId, needsFetch } = detectGateContext(location.pathname, location.search);

  const [resolvedGateId, setResolvedGateId] = useState<string | null>(null);
  const [resolving, setResolving] = useState<boolean>(needsFetch);

  useEffect(() => {
    if (!needsFetch || !runId) {
      setResolving(false);
      setResolvedGateId(null);
      return;
    }
    let active = true;
    const controller = new AbortController();
    setResolving(true);
    void fetchCurrentGateId(runId, controller.signal).then((gid) => {
      if (!active) return;
      setResolvedGateId(gid);
      setResolving(false);
    });
    return () => {
      active = false;
      controller.abort();
    };
  }, [needsFetch, runId]);

  if (mode === 'gate') {
    if (needsFetch) {
      return {
        // Stay 'gate' (with resolving=true → send disabled) until the fetch
        // finishes; only fall back to stub if it resolves to no current gate.
        mode: !resolving && !resolvedGateId ? 'stub' : 'gate',
        gateId: resolvedGateId,
        runId,
        resolving,
      };
    }
    return { mode: gateId ? 'gate' : 'stub', gateId, runId, resolving: false };
  }
  return { mode: 'stub', gateId: null, runId: null, resolving: false };
}

/**
 * Page context for the flat DTO: derives screen + route + mode + entity_ids
 * purely from the current URL. Recomputed only when pathname/search change
 * (the overlay is a sibling of AppShell, so useParams is empty — every id
 * comes from useLocation, mirroring AppShell.tsx:120-139).
 */
export function useAssistantPageContext(): DerivedPageContext {
  const location = useLocation();
  return useMemo(
    () => derivePageContext(location.pathname, location.search),
    [location.pathname, location.search],
  );
}
