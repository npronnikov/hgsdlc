import { createContext, useContext, useLayoutEffect, useRef, useState, type Dispatch, type SetStateAction } from 'react';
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
  // Only the history portal moves when the layout changes. The composer keeps focus and its draft.
  const [sideHistory, setSideHistory] = useState<HTMLDivElement | null>(null);
  useLayoutEffect(() => {
    if (!register) return;
    const target = sideHistory ?? history.current;
    const embedded = allowed && enabled && target && dock.current
      ? { history: target, input: dock.current, feed: sideHistory ? null : feed.current } : null;
    const mount = { runId, session, allowed, gateId, embedded, onAccessDenied };
    register(mount);
    return () => register(current => current === mount ? null : current);
  }, [register, session, runId, allowed, enabled, gateId, onAccessDenied, sideHistory]);
  return { history, dock, feed, setSideHistory };
}
