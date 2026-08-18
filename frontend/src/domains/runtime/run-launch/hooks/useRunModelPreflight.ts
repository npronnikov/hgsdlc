import { useCallback, useEffect, useRef, useState } from 'react';
import type { FormInstance } from 'antd';
import { preflightRunModels } from '../api';
import type { RunModelPreflightResponse } from '../model';

export interface UseRunModelPreflightResult {
  data: RunModelPreflightResponse | null;
  loading: boolean;
  error: unknown;
  ready: boolean;
  retry: () => void;
}

export function useRunModelPreflight(args: {
  form: FormInstance;
  projectId: string | null;
  flowCanonicalName: string | null;
}): UseRunModelPreflightResult {
  const { form, projectId, flowCanonicalName } = args;
  const [data, setData] = useState<RunModelPreflightResponse | null>(null);
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState<unknown>(null);
  const [reloadKey, setReloadKey] = useState(0);
  const requestSequence = useRef(0);

  const retry = useCallback(() => setReloadKey((value) => value + 1), []);

  useEffect(() => {
    const sequence = ++requestSequence.current;
    if (!projectId || !flowCanonicalName) {
      setData(null);
      setError(null);
      setLoading(false);
      form.setFieldValue('run_model', undefined);
      return;
    }
    setLoading(true);
    setError(null);
    void preflightRunModels(projectId, flowCanonicalName)
      .then((response) => {
        if (sequence !== requestSequence.current) return;
        const availableIds = new Set(response.available_models.map((model) => model.model_id));
        const current = form.getFieldValue('run_model') as string | undefined;
        form.setFieldValue(
          'run_model',
          current && availableIds.has(current) ? current : response.selected_model,
        );
        setData(response);
      })
      .catch((reason: unknown) => {
        if (sequence !== requestSequence.current) return;
        setData(null);
        setError(reason);
      })
      .finally(() => {
        if (sequence === requestSequence.current) setLoading(false);
      });
  }, [flowCanonicalName, form, projectId, reloadKey]);

  return { data, loading, error, ready: Boolean(data) && !loading && !error, retry };
}
