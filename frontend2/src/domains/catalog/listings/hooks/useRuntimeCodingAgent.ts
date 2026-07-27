/**
 * Загрузка дефолтного coding_agent из /settings/runtime.
 * Порт дословный из useEffect в {Flows,Skills,Subagents}.jsx (loadRuntimeSettings):
 *   const data = await apiRequest('/settings/runtime');
 *   setRuntimeCodingAgent(normalizeAgent(data?.coding_agent));
 *
 * Возвращает { agent: string|null, loaded: boolean }. Сетевых ошибок не пробрасывает.
 */

import { useEffect, useState } from 'react';
import { fetchRuntimeCodingAgent } from '../api/catalogApi';
import { normalizeAgent } from '../model/listingState';

export interface UseRuntimeCodingAgentResult {
  agent: string | null;
  loaded: boolean;
}

export function useRuntimeCodingAgent(): UseRuntimeCodingAgentResult {
  const [agent, setAgent] = useState<string | null>(null);
  const [loaded, setLoaded] = useState(false);

  useEffect(() => {
    let active = true;
    const loadRuntimeSettings = async (): Promise<void> => {
      try {
        const data = await fetchRuntimeCodingAgent();
        if (!active) return;
        setAgent(normalizeAgent(data?.coding_agent));
      } catch {
        if (!active) return;
        setAgent(null);
      } finally {
        if (active) setLoaded(true);
      }
    };
    loadRuntimeSettings();
    return () => {
      active = false;
    };
  }, []);

  return { agent, loaded };
}
