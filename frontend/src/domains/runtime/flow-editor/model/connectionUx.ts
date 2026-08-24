import type { FlowNodeData, SelectOption } from '../../lib';

export function getRouteTarget(data: FlowNodeData, routeKey: string): string | null {
  if (routeKey === 'on_success') return data.onSuccess || null;
  if (routeKey === 'on_failure') return data.onFailure || null;
  if (routeKey === 'on_submit') return data.onSubmit || null;
  if (routeKey === 'on_approve') return data.onApprove || null;
  if (routeKey === 'on_rework') return data.onRework?.transition || null;
  return data.customHandlers?.find((handler) => handler.name === routeKey)?.transition || null;
}

export function getExistingRouteKeys(
  data: FlowNodeData,
  routeOptions: SelectOption[],
  targetId: string,
): string[] {
  return routeOptions
    .map((option) => option.value)
    .filter((routeKey) => getRouteTarget(data, routeKey) === targetId);
}
