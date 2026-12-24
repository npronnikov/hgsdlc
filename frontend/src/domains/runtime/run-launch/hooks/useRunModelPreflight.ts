import { useCallback, useEffect, useState } from 'react';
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
  debugMode?: boolean;
  flowRevision?: number;
}): UseRunModelPreflightResult {
  const { form, projectId, flowCanonicalName, debugMode = false, flowRevision } = args;
  const [result, setResult] = useState<{
    key: string;
    data: RunModelPreflightResponse | null;
    error: unknown;
  }>();
  const [reloadKey, setReloadKey] = useState(0);
  const retry = useCallback(() => setReloadKey(value => value + 1), []);
  const key = JSON.stringify([projectId, flowCanonicalName, debugMode, flowRevision, reloadKey]);

  useEffect(() => {
    setResult(undefined);
    if (!projectId || !flowCanonicalName) {
      form.setFieldValue('run_model', undefined);
      return;
    }
    const controller = new AbortController();
    void preflightRunModels(projectId, flowCanonicalName, undefined, controller.signal, debugMode)
      .then(response => {
        if (controller.signal.aborted) return;
        const availableIds = new Set(response.available_models.map((model) => model.model_id));
        const current = form.getFieldValue('run_model') as string | undefined;
        form.setFieldValue(
          'run_model',
          current && availableIds.has(current) ? current : response.selected_model,
        );
        setResult({ key, data: response, error: null });
      })
      .catch((error: unknown) => {
        if (!controller.signal.aborted) setResult({ key, data: null, error });
      });
    return () => controller.abort();
  }, [flowCanonicalName, form, projectId, key, debugMode]);

  const current = result?.key === key ? result : undefined;
  return {
    data: current?.data ?? null,
    error: current?.error ?? null,
    loading: Boolean(projectId && flowCanonicalName && !current),
    ready: Boolean(current?.data),
    retry,
  };
}
