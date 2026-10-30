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
  const [dataProjectId, setDataProjectId] = useState(projectId);
  const generation = useRef(0);
  const currentProjectId = useRef(projectId);
  currentProjectId.current = projectId;

  const reload = useCallback(async () => {
    if (projectId !== currentProjectId.current) return;
    const request = ++generation.current;
    setDataProjectId(projectId);
    setLoading(true);
    setAdapters([]);
    setPublicBaseUrl('');
    try {
      const [list, info] = await Promise.all([listExternalAdapters(projectId), getCallbackInfo(projectId)]);
      if (request === generation.current && projectId === currentProjectId.current) {
        setAdapters(list);
        setPublicBaseUrl(info.public_base_url || '');
      }
    } finally {
      if (request === generation.current && projectId === currentProjectId.current) setLoading(false);
    }
  }, [projectId]);

  useEffect(() => {
    void reload();
    return () => { generation.current += 1; };
  }, [reload]);

  return {
    adapters: dataProjectId === projectId ? adapters : [],
    publicBaseUrl: dataProjectId === projectId ? publicBaseUrl : '',
    loading: dataProjectId === projectId ? loading : true,
    reload,
    create: (payload: AdapterPayload) => createExternalAdapter(projectId, payload),
    update: (id: string, payload: Partial<AdapterPayload>) => updateExternalAdapter(projectId, id, payload),
    rotate: (id: string) => rotateExternalAdapterToken(projectId, id),
    remove: (id: string) => deleteExternalAdapter(projectId, id),
    testConnection: (id: string) => testExternalAdapterConnection(projectId, id),
  };
}
