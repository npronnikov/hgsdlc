export interface AnalyticsFilters { period: string; teamId?: string; projectId?: string }
export interface AnalyticsOptions {
  teams: { id: string; name: string }[];
  projects: { id: string; name: string; team_id: string }[];
}
export interface AnalyticsMetrics {
  successful: number; failed: number; cancelled: number; previous_successful: number;
  success_rate: number | null; previous_success_rate: number | null;
  median_duration_minutes: number | null; known_tokens: number | null; token_coverage: number;
  active_members: number; current_members: number;
  average_ai_execution_minutes: number | null; ai_timing_coverage: number;
  average_human_wait_minutes: number | null; human_wait_timing_coverage: number;
}
export interface AnalyticsMember { username: string; display_name: string; current_member: boolean; metrics: AnalyticsMetrics }
export interface AnalyticsTeam { id: string; name: string; metrics: AnalyticsMetrics; members: AnalyticsMember[]; automation?: AnalyticsMetrics | null }
export interface TeamAnalytics {
  period: { current_from: string; current_to: string; previous_from: string; previous_to: string };
  summary: AnalyticsMetrics;
  teams: AnalyticsTeam[];
}
export interface AnalyticsRunDetail {
  id: string; project_id: string; project_name: string; flow: string; status: string; finished_at: string;
  duration_minutes: number | null; ai_execution_minutes: number; ai_execution_complete: boolean;
  human_wait_minutes: number; human_wait_complete: boolean; known_tokens: number | null; error_code: string | null;
}
export interface AnalyticsMemberRuns { runs: AnalyticsRunDetail[] }
