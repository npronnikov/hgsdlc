import { useCallback } from 'react';
import { getAnalyticsOptions, getTeamAnalytics, getMemberRuns, getAnalyticsAutonomy } from '../api/analyticsApi';
import type { AnalyticsFilters } from '../model/types';
import { useAnalyticsRequest } from './useAnalyticsRequest';

export function useAnalyticsOptions(refresh: number) {
  const load = useCallback(() => { void refresh; return getAnalyticsOptions(); }, [refresh]);
  return useAnalyticsRequest(load);
}

export function useTeamAnalytics({ period, teamId, projectId }: AnalyticsFilters, enabled: boolean, refresh: number) {
  const load = useCallback(() => { void refresh; return getTeamAnalytics({ period, teamId, projectId }); }, [period, teamId, projectId, refresh]);
  return useAnalyticsRequest(enabled ? load : null);
}

export function useMemberRuns({ period, teamId, projectId }: AnalyticsFilters, username: string) {
  const load = useCallback(() => getMemberRuns({ period, teamId, projectId }, username), [period, teamId, projectId, username]);
  return useAnalyticsRequest(load);
}

export function useAnalyticsAutonomy(projectId: string | undefined, period: string) {
  const load = useCallback(() => getAnalyticsAutonomy(projectId!, period), [projectId, period]);
  return useAnalyticsRequest(projectId ? load : null);
}
