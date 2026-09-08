import { apiRequest } from '@shared/index';
export { getProjectAutonomy as getAnalyticsAutonomy } from '../autonomy/api';
import type { AnalyticsFilters, AnalyticsMemberRuns, AnalyticsOptions, TeamAnalytics } from '../model/types';

function query(filters: AnalyticsFilters): URLSearchParams {
  const params = new URLSearchParams({ period: filters.period });
  if (filters.teamId) params.set('team_id', filters.teamId);
  if (filters.projectId) params.set('project_id', filters.projectId);
  return params;
}
export const getAnalyticsOptions = () => apiRequest<AnalyticsOptions>('/analytics/options');
export const getTeamAnalytics = (filters: AnalyticsFilters) => apiRequest<TeamAnalytics>(`/analytics/teams?${query(filters)}`);
export function getMemberRuns(filters: AnalyticsFilters, username: string) {
  const params = query(filters);
  params.set('username', username);
  return apiRequest<AnalyticsMemberRuns>(`/analytics/members/runs?${params}`);
}
