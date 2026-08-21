/**
 * useCodingAgentModels — опции дропдауна «Модель по умолчанию»:
 * модели ACP-каталога текущего coding_agent, рефетч при смене агента.
 */
import { useEffect, useState } from 'react';
import { Form } from 'antd';
import { getCodingAgentModels } from '../api';

export interface CodingModelOption {
  value: string;
  label: string;
}

export interface UseCodingAgentModelsResult {
  modelOptions: CodingModelOption[];
  modelsLoading: boolean;
}

export function useCodingAgentModels(): UseCodingAgentModelsResult {
  const codingAgent = Form.useWatch('coding_agent') as string | undefined;
  const [modelOptions, setModelOptions] = useState<CodingModelOption[]>([]);
  const [modelsLoading, setModelsLoading] = useState(false);

  useEffect(() => {
    let active = true;
    const agent = String(codingAgent || '').trim();
    if (!agent) return;
    setModelsLoading(true);
    getCodingAgentModels(agent)
      .then((models) => {
        if (active) {
          setModelOptions(
            models
              .filter((model) => model?.model_id)
              .map((model) => ({ value: model.model_id, label: model.name || model.model_id })),
          );
        }
      })
      .catch(() => {
        if (active) setModelOptions([]);
      })
      .finally(() => {
        if (active) setModelsLoading(false);
      });
    return () => {
      active = false;
    };
  }, [codingAgent]);

  return { modelOptions, modelsLoading };
}
