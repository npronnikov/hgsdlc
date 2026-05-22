import { useEffect, useState } from 'react';

/** A changed filter never renders the previous scope's data while its request is in flight. */
export function useAnalyticsRequest<T>(load: (() => Promise<T>) | null) {
  const [state, setState] = useState<{ source: typeof load; data: T | null; error: string; loading: boolean }>({
    source: null, data: null, error: '', loading: false,
  });
  useEffect(() => {
    if (!load) return;
    let active = true;
    setState({ source: load, data: null, error: '', loading: true });
    load().then(
      data => { if (active) setState({ source: load, data, error: '', loading: false }); },
      error => { if (active) setState({ source: load, data: null, error: error instanceof Error ? error.message : String(error), loading: false }); },
    );
    return () => { active = false; };
  }, [load]);
  return state.source === load ? state : { data: null, error: '', loading: load !== null };
}
