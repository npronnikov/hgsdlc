import type { FirstRunStatus } from '../api/settingsApi';

export const setupSteps = ['scm', 'catalog', 'agent'] as const;
export type SetupStep = typeof setupSteps[number];

export function completedSetupSteps(status: FirstRunStatus): Record<SetupStep, boolean> {
  return { scm: status.scm_configured, agent: status.agent_configured, catalog: !status.catalog_empty };
}

export function nextSetupStep(status: FirstRunStatus): SetupStep | undefined {
  const completed = completedSetupSteps(status);
  return setupSteps.find((step) => !completed[step]);
}
