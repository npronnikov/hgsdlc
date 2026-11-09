export interface FlowNodeSummary {
  id: string;
  title: string;
  type: string;
}

export function summarizeFlowNodes(value: unknown): FlowNodeSummary[] | null {
  if (!Array.isArray(value)) return null;
  return value.filter((node): node is Record<string, unknown> =>
    typeof node === 'object' && node !== null && typeof node.id === 'string')
    .map((node) => ({
      id: String(node.id),
      title: typeof node.title === 'string' && node.title.trim() ? node.title.trim() : String(node.id),
      type: typeof node.type === 'string' ? node.type : '',
    }));
}

export interface DraftChangeSummary {
  key: string;
  names?: string;
}

/** Backend paths are positional; compare node IDs to establish added/removed direction. */
export function summarizeDraftChanges(
  paths: string[],
  runNodes: FlowNodeSummary[] | null,
  draftNodes: FlowNodeSummary[] | null,
): DraftChangeSummary[] {
  const result: DraftChangeSummary[] = [];
  const add = (key: string, names?: string) => result.push({ key, names });
  if (runNodes && draftNodes) {
    const oldIds = new Set(runNodes.map((node) => node.id));
    const newIds = new Set(draftNodes.map((node) => node.id));
    const added = draftNodes.filter((node) => !oldIds.has(node.id));
    const removed = runNodes.filter((node) => !newIds.has(node.id));
    const names = (nodes: FlowNodeSummary[]) => nodes.map((node) => node.title).join(', ');
    const gates = added.filter((node) => node.type === 'external_gate');
    const other = added.filter((node) => node.type !== 'external_gate');
    if (gates.length) add('addedExternalGates', names(gates));
    if (other.length) add('addedNodes', names(other));
    if (removed.length) add('removedNodes', names(removed));
    const nodeOrderChanged = !added.length && !removed.length
      && runNodes.some((node, index) => node.id !== draftNodes[index]?.id);
    if (nodeOrderChanged) add('nodeOrder');
  }

  const comparablePaths = paths.filter((path) => {
    const index = /^nodes\[(\d+)\]/.exec(path);
    if (!index || !runNodes || !draftNodes) return true;
    return runNodes[Number(index[1])]?.id === draftNodes[Number(index[1])]?.id;
  });
  const fields = new Set(comparablePaths.map((path) => path.replace(/^nodes\[\d+\]\.?/, '')));
  if (fields.has('')) add('nodeSet');
  if ([...fields].some((field) => /^(id|title|type|routing_type|canonical_name|start_node_id)$/.test(field))) add('structure');
  if ([...fields].some((field) => /^on_(success|approve|rework|failure)/.test(field))) add('transitions');
  if ([...fields].some((field) => field.startsWith('produced_artifacts'))) add('artifacts');
  if ([...fields].some((field) => /^(execution_context|retry_policy|instruction|coding_agent)/.test(field))) add('execution');
  if ([...fields].some((field) => /^(description|multirepository)$/.test(field))) add('settings');
  if (!result.length && paths.length) add('other');
  return result;
}
