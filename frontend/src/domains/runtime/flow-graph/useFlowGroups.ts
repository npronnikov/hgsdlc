import { useCallback, useEffect, useMemo, useState } from 'react';
import type { NodeChange } from 'reactflow';
import { layoutFlowGroupBlocks } from '../lib/flowElkLayout';
import { placeFlowGroupMembers, projectFlowGroups, readFlowGroups, routeFlowGroupProjection } from '../lib/flowGroups';
import type { EdgeDirection, FlowGraphEdge, FlowGraphNode } from '../lib/types';

export function useFlowGroupExpansion(identity: string) {
  const [state, setState] = useState({ identity, expanded: new Set<string>() });
  useEffect(() => {
    setState((previous) => previous.identity === identity ? previous : { identity, expanded: new Set<string>() });
  }, [identity]);
  const expanded = useMemo(() => state.identity === identity ? state.expanded : new Set<string>(), [state, identity]);
  const toggle = useCallback((id: string) => setState((previous) => {
    const next = new Set(previous.identity === identity ? previous.expanded : []);
    if (next.has(id)) next.delete(id); else next.add(id);
    return { identity, expanded: next };
  }), [identity]);
  const expand = useCallback((id: string | undefined) => {
    if (!id) return;
    setState((previous) => previous.identity === identity && previous.expanded.has(id) ? previous : {
      identity, expanded: new Set([...(previous.identity === identity ? previous.expanded : []), id]),
    });
  }, [identity]);
  return { expanded, toggle, expand };
}

export function useGroupedFlowGraph({ nodes, edges, groups: rawGroups, expanded, toggle, direction, execution }: {
  nodes: FlowGraphNode[];
  edges: FlowGraphEdge[];
  groups: unknown;
  expanded: ReadonlySet<string>;
  toggle: (id: string) => void;
  direction: EdgeDirection;
  execution?: { nodeId: string; status: string };
}) {
  const groups = readFlowGroups(rawGroups);
  const hasGroups = groups.some((group) => nodes.some((node) => node.data.groupId === group.id));
  // Exclude polling, selection, callbacks and status from layout dependencies.
  const signature = JSON.stringify(hasGroups ? {
    groups, expanded: [...expanded].sort(), direction,
    nodes: nodes.map((node) => [node.id, node.data.groupId, node.position, node.width, node.height, node.data.isStart, node.data.isTerminal]),
    edges: edges.map((edge) => [edge.id, edge.source, edge.target, edge.label, edge.sourceHandle, edge.targetHandle, edge.data?.isBackward]),
  } : null);
  const projection = useMemo(() => hasGroups ? projectFlowGroups(nodes, edges, groups, expanded, direction) : null,
    // eslint-disable-next-line react-hooks/exhaustive-deps
    [signature]);
  const [layout, setLayout] = useState<{ signature: string; nodes: FlowGraphNode[] }>();
  useEffect(() => {
    if (!projection) return;
    let cancelled = false;
    void layoutFlowGroupBlocks(projection.blocks, projection.blockEdges, direction)
      .then((blocks) => {
        if (!cancelled) setLayout({ signature, nodes: placeFlowGroupMembers(projection, blocks) });
      })
      .catch((error: unknown) => {
        if (!cancelled) {
          console.error('Failed to arrange workflow groups', error);
          setLayout({ signature, nodes: placeFlowGroupMembers(projection) });
        }
      });
    return () => { cancelled = true; };
  }, [projection, signature, direction]);
  const routed = useMemo(() => {
    if (!projection) return null;
    const placed = layout?.signature === signature ? layout.nodes : placeFlowGroupMembers(projection);
    return routeFlowGroupProjection(projection, placed);
  }, [projection, layout, signature]);
  const originals = new Map(nodes.map((node) => [node.id, node]));
  const activeGroup = execution && originals.get(execution.nodeId)?.data.groupId;
  const displayed = projection && routed ? routed.nodes.map((node) => {
    const group = node.data.groupView;
    if (group) return {
      ...node,
      data: {
        ...node.data,
        runStatus: group.id === activeGroup ? execution?.status : undefined,
        validationErrorCount: (projection.members.get(node.id) ?? []).reduce((sum, member) => sum + Number(originals.get(member.id)?.data.validationErrorCount ?? 0), 0),
        groupView: { ...group, onToggle: () => toggle(group.id) },
      },
    };
    const original = originals.get(node.id)!;
    return { ...original, position: node.position, data: { ...original.data, handleRouteTypes: node.data.handleRouteTypes, suppressRunPulse: !!original.data.groupId } };
  }) : nodes;
  const originalEdges = new Map(edges.map((edge) => [edge.id, edge]));
  const displayEdges = routed ? routed.edges.map((edge) => {
    const original = originalEdges.get(edge.id);
    return original ? { ...original, ...edge, className: original.className, data: { ...original.data, ...edge.data } } : edge;
  }) : edges;
  return {
    nodes: displayed, edges: displayEdges,
    pending: !!projection && layout?.signature !== signature,
    revision: projection ? `${signature}:${layout?.signature === signature}` : '',
    visibleId: (nodeId: string) => projection?.visibleIds.get(nodeId) ?? nodeId,
    /** Translate dragging back to canonical coordinates; discard view-only events. */
    toCanonicalChanges: (changes: NodeChange[]): NodeChange[] => !projection ? changes : changes.flatMap((change) => {
      if (!('id' in change) || !originals.has(change.id)) return [];
      if (change.type !== 'position' || !change.position) return [change];
      const original = originals.get(change.id)!;
      const visible = displayed.find((node) => node.id === change.id);
      return [{ ...change, position: {
        x: change.position.x - (visible?.position.x ?? original.position.x) + original.position.x,
        y: change.position.y - (visible?.position.y ?? original.position.y) + original.position.y,
      }, positionAbsolute: undefined }];
    }),
  };
}
