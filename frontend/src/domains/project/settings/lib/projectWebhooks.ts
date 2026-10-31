export function buildHookNameRules(t: (key: string) => string) {
  return [
    { required: true, message: t('projectSettings.webhooks.hookNameRequired') },
    {
      pattern: /^[a-z][a-z_-]*[a-z]$/,
      message: t('projectSettings.webhooks.hookNamePattern'),
    },
  ];
}

export const OUTBOUND_EVENT_OPTIONS = [
  'RUN_STARTED',
  'RUN_COMPLETED',
  'RUN_FAILED',
  'RUN_CRASHED',
  'RUN_CANCELLED',
  'GATE_WAITING',
  'GATE_DECIDED',
  'WAITING_PUBLISH',
  'PUBLISH_STARTED',
  'PUBLISH_COMPLETED',
  'PUBLISH_FAILED',
  'AWAITING_MERGE',
  'EXTERNAL_GATE_WAITING',
  'EXTERNAL_GATE_RESOLVED',
] as const;

export const HTTP_METHOD_OPTIONS = ['POST', 'GET', 'PUT'] as const;
