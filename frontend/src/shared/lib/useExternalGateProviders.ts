import { useEffect, useState } from 'react';
import { apiRequest } from '@shared/api/request';

export interface ExternalGateProviderOption {
  type: string;
  display_name: string;
  poll_interval_seconds: number;
}

export function useExternalGateProviders(enabled = true): {
  providers: ExternalGateProviderOption[];
  loading: boolean;
  error: Error | null;
} {
  const [providers, setProviders] = useState<ExternalGateProviderOption[]>([]);
  const [loading, setLoading] = useState(enabled);
  const [error, setError] = useState<Error | null>(null);

  useEffect(() => {
    if (!enabled) return;
    let active = true;
    setLoading(true);
    setError(null);
    apiRequest<ExternalGateProviderOption[]>('/external-gates/providers')
      .then(result => {
        if (active) setProviders(result);
      })
      .catch(cause => {
        if (active) {
          setProviders([]);
          setError(cause instanceof Error ? cause : new Error(String(cause)));
        }
      })
      .finally(() => { if (active) setLoading(false); });
    return () => { active = false; };
  }, [enabled]);

  return { providers, loading, error };
}
