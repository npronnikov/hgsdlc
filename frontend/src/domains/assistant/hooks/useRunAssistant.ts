import { createContext, useContext, useLayoutEffect, type Dispatch, type SetStateAction } from 'react';
import { RunEventSessionContext } from '@shared/auth/RunEventSessionContext';
import type { ChatChange } from '../model';

export interface RunAssistant {
  session: string | null;
  runId: string;
  allowed: boolean;
  gateId: string | null;
  selection?: ChatChange;
}

export const RunAssistantContext = createContext<Dispatch<SetStateAction<RunAssistant | null>> | null>(null);
export const ClosedGateContext = createContext<Dispatch<SetStateAction<string | null>> | null>(null);

// A Gate can close while its card and chat remain mounted, for example after another reviewer acts.
export function useClosedAssistantGate(gateId?: string | null) {
  const setClosedGate = useContext(ClosedGateContext);
  useLayoutEffect(() => {
    if (!gateId || !setClosedGate) return;
    setClosedGate(gateId);
    return () => setClosedGate(current => current === gateId ? null : current);
  }, [setClosedGate, gateId]);
}

// The page owns access checks and knows whether a mounted Gate is actually visible.
export function useRunAssistant(runId: string | null, allowed: boolean, gateId: string | null,
  selectedNodeId?: string | null, selectedNodeExecutionId?: string | null) {
  const register = useContext(RunAssistantContext);
  const session = useContext(RunEventSessionContext);
  useLayoutEffect(() => {
    if (!register || !runId) return;
    const selection = selectedNodeId ? { selectedNodeId, selectedNodeExecutionId } : undefined;
    const run = { runId, session, allowed, gateId, selection };
    register(run);
    return () => register(current => current === run ? null : current);
  }, [register, session, runId, allowed, gateId, selectedNodeId, selectedNodeExecutionId]);
}
