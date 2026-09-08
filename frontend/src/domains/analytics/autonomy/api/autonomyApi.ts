/**
 * autonomyApi — все apiRequest-вызовы для домена autonomy.
 * В UI/hooks — НИКАКИХ apiRequest напрямую.
 */

import { apiRequest } from '@shared/index';
import type { AutonomySnapshot } from '../model';

export function getProjectAutonomy(projectId: string, period: string): Promise<AutonomySnapshot> {
  return apiRequest(`/analytics/projects/${encodeURIComponent(projectId)}/autonomy?period=${encodeURIComponent(period)}`);
}
