import { createContext, useState } from 'react';
import { useLocation, useSearchParams } from 'react-router-dom';

export type RunView = 'simple' | 'classic';
export const RunViewContext = createContext<RunView>('simple');

export function resolveRunView(view: string | null, preference: RunView): RunView {
  return view === 'classic' || view === 'simple' ? view : preference;
}

function readView(key: string): RunView {
  try {
    return resolveRunView(localStorage.getItem(key), 'simple');
  } catch {
    return 'simple';
  }
}

export function useRunViewPreference(username: string | undefined, allowClassic = true) {
  const key = `hgsdlc.run-view.${username ?? ''}`;
  const [stored, setStored] = useState(() => ({ key, mode: readView(key) }));
  if (stored.key !== key) setStored({ key, mode: readView(key) });

  const { pathname } = useLocation();
  const [params, setParams] = useSearchParams();
  const detail = pathname === '/run-console' && params.get('runId');
  const mode = !allowClassic ? 'simple' : detail ? resolveRunView(params.get('view'), stored.mode) : stored.mode;
  const toggle = () => {
    if (!allowClassic) return;
    const next = mode === 'simple' ? 'classic' : 'simple';
    setStored({ key, mode: next });
    try {
      localStorage.setItem(key, next);
    } catch {
      // The session choice remains usable with browser storage disabled.
    }
    if (detail) {
      const updated = new URLSearchParams(params);
      updated.set('view', next);
      setParams(updated);
    }
  };
  return { mode, toggle };
}
