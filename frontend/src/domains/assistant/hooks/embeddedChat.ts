import { createContext, useContext, useLayoutEffect, useRef, type Dispatch, type SetStateAction } from 'react';
import { RunEventSessionContext } from '@shared/auth/RunEventSessionContext';

export interface Targets {
  session: string | null;
  runId: string;
  allowed: boolean;
  onAccessDenied?: () => void;
  gateId: string | null;
  embedded: { history: HTMLElement; input: HTMLElement; feed: HTMLElement | null } | null;
}

// A Run registers with the authenticated overlay that owns its conversation.
// The setter is stable, so publishing portal targets does not re-render the page.
export const ChatMountContext = createContext<Dispatch<SetStateAction<Targets | null>> | null>(null);

export function useEmbeddedChat(
  runId: string, allowed: boolean, enabled: boolean, gateId: string | null, onAccessDenied?: () => void,
) {
  const register = useContext(ChatMountContext);
  const session = useContext(RunEventSessionContext);
  const feed = useRef<HTMLDivElement>(null);
  const history = useRef<HTMLDivElement>(null);
  const dock = useRef<HTMLDivElement>(null);
  useLayoutEffect(() => {
    if (!register) return;
    const embedded = allowed && enabled && history.current && dock.current
      ? { history: history.current, input: dock.current, feed: feed.current } : null;
    const mount = { runId, session, allowed, gateId, embedded, onAccessDenied };
    register(mount);
    return () => register(current => current === mount ? null : current);
  }, [register, session, runId, allowed, enabled, gateId, onAccessDenied]);
  return { history, dock, feed };
}
