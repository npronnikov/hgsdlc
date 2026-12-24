import { createContext, useContext, useLayoutEffect, type Dispatch, type SetStateAction } from 'react';
import { RunEventSessionContext } from '@shared/auth/RunEventSessionContext';

export interface RunAssistant {
  session: string | null;
  runId: string;
  allowed: boolean;
  gateId: string | null;
  onAccessDenied?: () => void;
  fullscreen: boolean;
}

export const RunAssistantContext = createContext<Dispatch<SetStateAction<RunAssistant | null>> | null>(null);

// Both console views share the same authorised Run and its live Gate.
export function useRunAssistant(
  runId: string, allowed: boolean, gateId: string | null, onAccessDenied?: () => void, fullscreen = false,
) {
  const register = useContext(RunAssistantContext);
  const session = useContext(RunEventSessionContext);
  useLayoutEffect(() => {
    if (!register) return;
    const run = { runId, session, allowed, gateId, onAccessDenied, fullscreen };
    register(run);
    return () => register(current => current === run ? null : current);
  }, [register, session, runId, allowed, gateId, onAccessDenied, fullscreen]);
}
