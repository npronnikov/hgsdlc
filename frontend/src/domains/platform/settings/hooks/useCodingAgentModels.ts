import { useCallback, useEffect, useState } from 'react';
import { ApiRequestError } from '@shared/index';
import { getCodingAgentModels } from '../api';

export interface CodingModelOption {
  value: string;
  label: string;
}

export interface UseCodingAgentModelsResult {
  modelOptions: CodingModelOption[];
  modelsLoading: boolean;
  modelsUnavailable: boolean;
  reload: () => void;
}

type ModelQuery = Omit<UseCodingAgentModelsResult, 'reload'>;

const emptyModels: ModelQuery = {
  modelOptions: [],
  modelsLoading: false,
  modelsUnavailable: false,
};

export function useCodingAgentModels(
  codingAgent: string | null,
  configurationKey: string | null,
): UseCodingAgentModelsResult {
  const [query, setQuery] = useState<{ key: string; value: ModelQuery } | null>(null);
  const [reloadCount, setReloadCount] = useState(0);
  const reload = useCallback(() => setReloadCount((count) => count + 1), []);

  useEffect(() => {
    if (codingAgent === null || configurationKey === null) return;
    const controller = new AbortController();
    setQuery((previous) => ({
      key: configurationKey,
      value: {
        ...emptyModels,
        modelOptions: previous?.key === configurationKey ? previous.value.modelOptions : [],
        modelsLoading: true,
      },
    }));
    getCodingAgentModels(codingAgent, controller.signal)
      .then((models) => {
        if (controller.signal.aborted) return;
        setQuery({
          key: configurationKey,
          value: {
            ...emptyModels,
            modelOptions: models.filter((model) => model?.model_id)
              .map((model) => ({ value: model.model_id, label: model.name || model.model_id })),
          },
        });
      })
      .catch((error: unknown) => {
        if (controller.signal.aborted) return;
        setQuery({
          key: configurationKey,
          value: {
            ...emptyModels,
            modelsUnavailable: error instanceof ApiRequestError
              && error.code === 'CODING_AGENT_MODEL_CATALOG_UNAVAILABLE',
          },
        });
      });
    return () => controller.abort();
  }, [codingAgent, configurationKey, reloadCount]);

  if (codingAgent === null || configurationKey === null) return { ...emptyModels, reload };
  const visible = query?.key === configurationKey ? query.value : { ...emptyModels, modelsLoading: true };
  return { ...visible, reload };
}
