/**
 * useExternalGates — state hook для ExternalGatesSection.
 * Инкапсулирует команды, список адаптеров и CRUD/test-действия; UI — только
 * отображает и собирает формы. Сеть остаётся в hooks (05-decision §5.6).
 */

import { useCallback, useEffect, useState } from 'react';

import {
  createExternalAdapter,
  deleteExternalAdapter,
  fetchManageableTeams,
  listExternalAdapters,
  testExternalAdapterConnection,
  updateExternalAdapter,
} from '../api/externalGatesApi';
import type {
  ExternalAdapterConfig,
  ExternalAdapterCreatePayload,
  ExternalAdapterUpdatePayload,
  ManageableTeam,
  TestConnectionResult,
} from '../api/externalGatesApi';

// Типы адаптеров наружу только через hooks: UI не импортирует api даже за типами
export type {
  ExternalAdapterConfig,
  ExternalAdapterCreatePayload,
  ExternalAdapterUpdatePayload,
  ManageableTeam,
  TestConnectionResult,
} from '../api/externalGatesApi';

export interface UseExternalGatesResult {
  teams: ManageableTeam[];
  /** Команды ещё грузятся: секция держит спиннер таблицы, не мигая no-team веткой */
  teamsLoading: boolean;
  selectedTeamId: string | null;
  selectTeam: (teamId: string) => void;
  adapters: ExternalAdapterConfig[];
  loading: boolean;
  reload: () => Promise<void>;
  create: (teamId: string, payload: ExternalAdapterCreatePayload) => Promise<ExternalAdapterConfig>;
  update: (
    teamId: string,
    id: string,
    payload: ExternalAdapterUpdatePayload,
  ) => Promise<ExternalAdapterConfig>;
  remove: (teamId: string, id: string) => Promise<void>;
  testConnection: (teamId: string, id: string) => Promise<TestConnectionResult>;
}

export function useExternalGates(): UseExternalGatesResult {
  const [teams, setTeams] = useState<ManageableTeam[]>([]);
  const [teamsLoading, setTeamsLoading] = useState(true);
  const [selectedTeamId, setSelectedTeamId] = useState<string | null>(null);
  const [adapters, setAdapters] = useState<ExternalAdapterConfig[]>([]);
  const [loading, setLoading] = useState(false);

  useEffect(() => {
    let cancelled = false;
    void fetchManageableTeams()
      .then((list) => {
        if (cancelled) return;
        const safe = Array.isArray(list) ? list : [];
        const initial = safe[0]?.id ?? null;
        setTeamsLoading(false);
        // loading поднимается в том же батче, что и выбор команды: иначе один
        // рендер с teamId + loading=false мигает «нет адаптеров» до fetch-эффекта
        if (initial != null) setLoading(true);
        setTeams(safe);
        setSelectedTeamId(initial);
      })
      .catch(() => {
        if (!cancelled) {
          setTeams([]);
          setTeamsLoading(false);
        }
      });
    return () => {
      cancelled = true;
    };
  }, []);

  const reload = useCallback(async (): Promise<void> => {
    if (!selectedTeamId) {
      setAdapters([]);
      return;
    }
    setLoading(true);
    try {
      setAdapters(await listExternalAdapters(selectedTeamId));
    } catch {
      setAdapters([]);
    } finally {
      setLoading(false);
    }
  }, [selectedTeamId]);

  useEffect(() => {
    void reload();
  }, [reload]);

  // Ошибки мутаций остаёт показать вызывающему UI: у секции свой message-контекст
  const create = useCallback(
    (teamId: string, payload: ExternalAdapterCreatePayload) => createExternalAdapter(teamId, payload),
    [],
  );

  const update = useCallback(
    (teamId: string, id: string, payload: ExternalAdapterUpdatePayload) =>
      updateExternalAdapter(teamId, id, payload),
    [],
  );

  const remove = useCallback((teamId: string, id: string) => deleteExternalAdapter(teamId, id), []);

  const testConnection = useCallback(
    (teamId: string, id: string) => testExternalAdapterConnection(teamId, id),
    [],
  );

  // Тот же инвариант, что и при автоселекте: смена команды сразу поднимает
  // loading — один render со старым списком не мигает пустым состоянием
  const selectTeam = useCallback((teamId: string) => {
    setSelectedTeamId(teamId);
    setLoading(true);
  }, []);

  return {
    teams,
    teamsLoading,
    selectedTeamId,
    selectTeam,
    adapters,
    loading,
    reload,
    create,
    update,
    remove,
    testConnection,
  };
}
