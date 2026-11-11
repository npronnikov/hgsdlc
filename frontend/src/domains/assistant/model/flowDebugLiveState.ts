import type { ChatChange, DerivedPageContext } from './pageContext';

export interface FlowDebugLiveSnapshot {
  flowId: string;
  flowCanonicalName: string | null;
  runId: string | null;
  selectedNodeId: string | null;
  selectedNodeExecutionId: string | null;
  draftDirty: boolean;
  tab: string;
}

let page: FlowDebugLiveSnapshot | null = null;
let draft: { canonicalName: string; yaml: string } | null = null;

export function setFlowDebugLiveState(next: FlowDebugLiveSnapshot | null): void {
  page = next;
}

export function setFlowDebugDraftState(next: typeof draft): void {
  draft = next;
}

/** Scope both snapshots: never send another flow/run's selection during navigation. */
export function buildFlowDebugChanges(context: DerivedPageContext): ChatChange[] {
  if (!page || context.entity_ids.find((e) => e.type === 'FLOW')?.id !== page.flowId
    || (context.entity_ids.find((e) => e.type === 'RUN')?.id ?? null) !== page.runId) return [];
  const yaml = draft?.canonicalName === page.flowCanonicalName ? draft.yaml : undefined;
  return [{
    flowCanonicalName: page.flowCanonicalName,
    selectedNodeId: page.selectedNodeId,
    selectedNodeExecutionId: page.selectedNodeExecutionId,
    draftDirty: page.draftDirty,
    tab: page.tab,
    ...(yaml === undefined ? {} : {
      currentYaml: yaml.length > 16_000 ? yaml.slice(0, 16_000) + '…[truncated]' : yaml,
    }),
  }];
}
