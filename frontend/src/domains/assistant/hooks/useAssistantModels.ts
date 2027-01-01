import { useEffect, useRef, useState } from 'react';
import { fetchAssistantChatModels, fetchGateChatModels } from '../api';
import { readChatModels, writeChatModelOptions } from '../model/chatModelsCache';
import { prefetchChatModels } from './chatModelsPrefetch';

export function useAssistantModels(gateId: string | null, id: string | null, enabled: boolean) {
  const [model, setValue] = useState(() => readChatModels()?.currentModelId || '');
  const [modelOptions, setOptions] = useState(() => readChatModels()?.options ?? []);
  const [selectorsReady, setReady] = useState(() => !!readChatModels());
  const picked = useRef<string | null>(null);

  useEffect(() => {
    if (!enabled) return;
    const controller = new AbortController();
    const { signal } = controller;
    const load = async () => {
      if (!id && !gateId) {
        const catalog = await prefetchChatModels();
        if (catalog && !signal.aborted) {
          setOptions(catalog.options);
          setValue(picked.current ?? catalog.currentModelId);
        }
      } else {
        const data = await (gateId ? fetchGateChatModels(gateId, signal) : fetchAssistantChatModels(id!, signal));
        if (signal.aborted) return;
        if (data.available_models?.length) {
          setOptions(data.available_models);
          if (!gateId) writeChatModelOptions(data.available_models);
        }
        setValue(picked.current ?? (data.current_model_id || readChatModels()?.currentModelId || ''));
      }
    };
    void load().catch(() => {
      // The shared catalogue remains usable if the worker has no session yet.
    }).finally(() => { if (!signal.aborted) setReady(true); });
    return () => controller.abort();
  }, [enabled, gateId, id]);

  return {
    model, modelOptions, selectorsReady,
    setModel: (value: string) => { picked.current = value; setValue(value); },
    acceptModel: () => { picked.current = null; },
  };
}
