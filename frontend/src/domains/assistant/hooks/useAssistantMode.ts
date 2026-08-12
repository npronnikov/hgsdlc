import { useEffect, useMemo, useState } from 'react';
import { useLocation } from 'react-router-dom';
import { fetchCurrentGateId } from '../api';
import { derivePageContext, type DerivedPageContext } from '../model';

export type AssistantMode = 'gate' | 'chat';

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

// PURE route detection: gate pages read gateId from query; gate tabs resolve it via backend; else chat.
export function detectGateContext(pathname: string, search: string): Detected {
  const params = new URLSearchParams(search);
  const runId = params.get('runId');
  const queryGateId = params.get('gateId');

  if (GATE_ROUTES.includes(pathname)) {
    return { mode: queryGateId ? 'gate' : 'chat', gateId: queryGateId, runId, needsFetch: false };
  }
  if (GATE_TAB_ROUTES.includes(pathname) && runId) {
    return { mode: 'gate', gateId: null, runId, needsFetch: true };
  }
  return { mode: 'chat', gateId: null, runId: null, needsFetch: false };
}

// On gate tabs, fetches the run's current gate; stays 'gate' + resolving=true (send disabled) until resolved.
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
        // finishes; only fall back to chat if it resolves to no current gate.
        mode: !resolving && !resolvedGateId ? 'chat' : 'gate',
        gateId: resolvedGateId,
        runId,
        resolving,
      };
    }
    return { mode: gateId ? 'gate' : 'chat', gateId, runId, resolving: false };
  }
  return { mode: 'chat', gateId: null, runId: null, resolving: false };
}

// Derives page context from the URL (overlay is a sibling of AppShell, so useParams is empty).
export function useAssistantPageContext(): DerivedPageContext {
  const location = useLocation();
  return useMemo(
    () => derivePageContext(location.pathname, location.search),
    [location.pathname, location.search],
  );
}
