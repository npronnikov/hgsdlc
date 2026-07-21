/**
 * Schedule-flows helpers — фильтрация списка flow'ов по runtime coding agent.
 * Порт дословный из frontend/src/utils/scheduleFlows.js.
 */

import type { PipelineFlow } from './pipelineApi';

export function normalizeCodingAgent(value: unknown): string | null {
  if (value == null) return null;
  const normalized = String(value).trim().toLowerCase().replace(/_/g, '-');
  return normalized || null;
}

export function filterScheduleFlowsByRuntimeAgent(
  flows: PipelineFlow[],
  runtimeCodingAgent: string | null,
): PipelineFlow[] {
  const normalizedRuntimeAgent = normalizeCodingAgent(runtimeCodingAgent);
  return (Array.isArray(flows) ? flows : []).filter((flow) => {
    if (flow?.status !== 'published') {
      return false;
    }
    if (flow?.lifecycle_status && flow.lifecycle_status !== 'active') {
      return false;
    }
    if (!normalizedRuntimeAgent) {
      return true;
    }
    return normalizeCodingAgent(flow?.coding_agent) === normalizedRuntimeAgent;
  });
}
