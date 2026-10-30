import { useCallback, useEffect, useRef, useState } from 'react';
import {
  createExternalAdapter,
  deleteExternalAdapter,
  getCallbackInfo,
  listExternalAdapters,
  rotateExternalAdapterToken,
  testExternalAdapterConnection,
  updateExternalAdapter,
  type AdapterPayload,
  type ExternalAdapterConfig,
} from '../api/externalGatesApi';

export function useExternalGates(projectId: string) {
  const [adapters, setAdapters] = useState<ExternalAdapterConfig[]>([]);
  const [publicBaseUrl, setPublicBaseUrl] = useState('');
  const [loading, setLoading] = useState(true);
  const generation = useRef(0);

  const reload = useCallback(async () => {
    const request = ++generation.current;
    setLoading(true);
    setAdapters([]);
    setPublicBaseUrl('');
    try {
      const [list, info] = await Promise.all([listExternalAdapters(projectId), getCallbackInfo(projectId)]);
      if (request === generation.current) {
        setAdapters(list);
        setPublicBaseUrl(info.public_base_url || '');
      }
    } finally {
      if (request === generation.current) setLoading(false);
    }
  }, [projectId]);

  useEffect(() => {
    void reload();
    return () => { generation.current += 1; };
  }, [reload]);

  return {
    adapters, publicBaseUrl, loading, reload,
    create: (payload: AdapterPayload) => createExternalAdapter(projectId, payload),
    update: (id: string, payload: Partial<AdapterPayload>) => updateExternalAdapter(projectId, id, payload),
    rotate: (id: string) => rotateExternalAdapterToken(projectId, id),
    remove: (id: string) => deleteExternalAdapter(projectId, id),
    testConnection: (id: string) => testExternalAdapterConnection(projectId, id),
  };
}
