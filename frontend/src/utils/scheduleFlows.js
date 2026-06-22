export function normalizeCodingAgent(value) {
  if (value == null) return null;
  const normalized = String(value).trim().toLowerCase().replace(/_/g, '-');
  return normalized || null;
}

export function filterScheduleFlowsByRuntimeAgent(flows, runtimeCodingAgent) {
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
