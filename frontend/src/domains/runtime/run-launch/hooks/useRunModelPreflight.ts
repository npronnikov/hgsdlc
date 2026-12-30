import { useCallback, useEffect, useRef, useState } from 'react';
import type { FormInstance } from 'antd';
import { ApiRequestError } from '@shared/index';
import { preflightRunModels } from '../api';
import type { RunModelPreflightResponse } from '../model';

// WorkerModelCatalogStoreImpl suppresses automatic checks for 10 seconds after a failure.
const catalogRetryDelayMs = 10_000;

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
  const [data, setData] = useState<RunModelPreflightResponse | null>(null);
  const [resolvedRevision, setResolvedRevision] = useState<number | undefined>();
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState<unknown>(null);
  const [reloadKey, setReloadKey] = useState(0);
  const requestSequence = useRef(0);

  const retryCatalog = useRef(false);
  const retry = useCallback(() => {
    retryCatalog.current = error instanceof ApiRequestError && error.code === 'CODING_AGENT_MODEL_CATALOG_UNAVAILABLE';
    setReloadKey((value) => value + 1);
  }, [error]);

  useEffect(() => {
    const sequence = ++requestSequence.current;
    const abortController = new AbortController();
    if (!projectId || !flowCanonicalName) {
      setData(null);
      setResolvedRevision(undefined);
      setError(null);
      setLoading(false);
      form.setFieldValue('run_model', undefined);
      return () => abortController.abort();
    }
    setLoading(true);
    setError(null);
    const load = () => preflightRunModels(projectId, flowCanonicalName, undefined, abortController.signal, debugMode);
    const retryAfterDelay = retryCatalog.current;
    retryCatalog.current = false;
    let timer: ReturnType<typeof setTimeout>;
    void load()
      .catch((reason: unknown) => {
        if (!retryAfterDelay || abortController.signal.aborted || !(reason instanceof ApiRequestError)
          || reason.code !== 'CODING_AGENT_MODEL_CATALOG_UNAVAILABLE') throw reason;
        return new Promise<void>((resolve) => {
          timer = setTimeout(resolve, catalogRetryDelayMs);
        }).then(load);
      })
      .then((response) => {
        if (abortController.signal.aborted || sequence !== requestSequence.current) return;
        const availableIds = new Set(response.available_models.map((model) => model.model_id));
        const current = form.getFieldValue('run_model') as string | undefined;
        form.setFieldValue(
          'run_model',
          current && availableIds.has(current) ? current : response.selected_model,
        );
        setData(response);
        setResolvedRevision(flowRevision);
      })
      .catch((reason: unknown) => {
        if (abortController.signal.aborted || sequence !== requestSequence.current) return;
        setData(null);
        setResolvedRevision(undefined);
        setError(reason);
      })
      .finally(() => {
        if (!abortController.signal.aborted && sequence === requestSequence.current) setLoading(false);
      });
    return () => {
      clearTimeout(timer);
      abortController.abort();
    };
  }, [flowCanonicalName, form, projectId, reloadKey, debugMode, flowRevision]);

  return { data, loading, error, ready: Boolean(data) && !loading && !error
    && resolvedRevision === flowRevision, retry };
}
