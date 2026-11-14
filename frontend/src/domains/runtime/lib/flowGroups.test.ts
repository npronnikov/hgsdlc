import { describe, expect, it } from 'vitest';
import { parse } from 'yaml';
import { readFileSync } from 'node:fs';
import { currentGroupExecution, placeFlowGroupMembers, projectFlowGroups } from './flowGroups';
import type { FlowGraphEdge, FlowGraphNode } from './types';
import { buildFlowYamlFromGraph } from '../flow-editor/hooks/useFlowYaml';
import { parseFlowYamlWithMeta } from './flowSerializer';
import { emptyFlow } from '../flow-editor/model/flowModel';
import { flowResponseToMetaPatch } from '../flow-editor/api/flowApi';
import { parseFlowSnapshot } from '../run-launch/hooks/runLaunchHelpers';

const groups = [{ id: 'plan', title: 'Plan' }, { id: 'build', title: 'Build' }];
const nodes: FlowGraphNode[] = ['a', 'b', 'c', 'd', 'outside'].map((id, index) => ({
  id, type: 'flowNode', position: { x: index * 440, y: 0 }, width: 300, height: 104,
  data: { groupId: index < 2 ? 'plan' : index < 4 ? 'build' : undefined, isStart: id === 'a', isTerminal: id === 'd' },
}));
const edge = (source: string, target: string, label: string): FlowGraphEdge => ({ id: `${source}:${target}:${label}`, source, target, label });
const edges = [edge('a', 'b', 'on_success'), edge('b', 'c', 'on_success'), edge('a', 'd', 'on_success'),
  edge('c', 'a', 'on_rework'), edge('d', 'b', 'on_rework'), edge('d', 'a', 'on_failure'), edge('c', 'd', 'on_approve')];

describe('workflow group projection', () => {
  it.each(['LR', 'TB'] as const)('collapses exact handlers separately without mutating canonical graph (%s)', (direction) => {
    const before = JSON.stringify({ nodes, edges });
    const graph = projectFlowGroups(nodes, edges, groups, new Set(), direction);
    expect(graph.blocks).toHaveLength(3);
    expect(graph.edges.map((item) => item.data?.label)).toEqual(['on_success ×2', 'on_rework ×2', 'on_failure ×1']);
    expect(graph.edges.every((item) => item.deletable === false && item.focusable === false)).toBe(true);
    expect(graph.edges[0]?.data?.existingConnectionTooltip).toBe('b → c: on_success\na → d: on_success');
    expect(graph.blocks.find((node) => node.data.groupView?.id === 'plan')?.data.isStart).toBe(true);
    expect(graph.blocks.find((node) => node.data.groupView?.id === 'build')?.data.isTerminal).toBe(true);
    expect(JSON.stringify({ nodes, edges })).toBe(before);
  });

  it('restores individual endpoints and internal transitions as either side expands', () => {
    const one = projectFlowGroups(nodes, edges, groups, new Set(['plan']), 'LR');
    expect(one.edges.find((item) => item.id === edges[0]!.id)?.source).toBe('a');
    expect(one.edges.filter((item) => item.label === 'on_rework')).toHaveLength(2);
    expect(one.visibleIds.get('c')).toBe(one.visibleIds.get('d'));
    const both = projectFlowGroups(nodes, edges, groups, new Set(['plan', 'build']), 'LR');
    expect(both.edges.map((item) => item.id)).toEqual(edges.map((item) => item.id));
    expect(placeFlowGroupMembers(both).filter((node) => !node.data.groupView).map((node) => node.id)).toEqual(nodes.map((node) => node.id));
    expect(both.edges.every((item) => !item.data?.aggregated)).toBe(true);
  });

  it('ignores empty groups and avoids synthetic ID collisions', () => {
    const withCollision = [...nodes, { ...nodes[0]!, id: '__flow_group__plan', data: {} }];
    const graph = projectFlowGroups(withCollision, edges, [...groups, { id: 'empty', title: 'Empty' }], new Set(), 'TB');
    expect(new Set(graph.blocks.map((node) => node.id)).size).toBe(graph.blocks.length);
    expect(graph.blocks.some((node) => node.data.groupView?.id === 'empty')).toBe(false);
  });
});

describe('group execution marker', () => {
  const executions = [
    { node_id: 'a', started_at: '2026-01-01T00:00:00Z', status: 'succeeded' },
    { node_id: 'b', started_at: '2026-01-01T00:00:01Z', status: 'running' },
  ];
  it('uses the current execution and hides successfully completed or publication states', () => {
    expect(currentGroupExecution(executions, 'b', 'running')).toEqual({ nodeId: 'b', status: 'running' });
    expect(currentGroupExecution(executions, 'a', 'running')).toBeUndefined();
    for (const status of ['completed', 'waiting_publish', 'publish_failed', 'awaiting_merge']) {
      expect(currentGroupExecution(executions, 'b', status)).toBeUndefined();
    }
  });
  it.each(['waiting_gate', 'waiting_external_gate', 'failed', 'crashed', 'cancelled'])('displays %s at the relevant original node', (status) => {
    const history = [...executions, { node_id: 'b', started_at: '2026-01-01T00:00:02Z', status },
      { node_id: 'd', started_at: '2026-01-01T00:00:03Z', status: 'succeeded' }];
    const terminal = ['failed', 'crashed', 'cancelled'].includes(status);
    expect(currentGroupExecution(history, terminal ? 'd' : 'b', status)).toEqual({ nodeId: 'b', status });
  });
  it('keeps cancellation without an execution but does not mark completed publishing nodes', () => {
    expect(currentGroupExecution([], 'b', 'cancelled')).toEqual({ nodeId: 'b', status: 'cancelled' });
    expect(currentGroupExecution(executions, 'a', 'cancelled')).toBeUndefined();
    expect(currentGroupExecution([], 'done', 'cancelled', new Set(['done']))).toBeUndefined();
  });
});

describe('group persistence', () => {
  const yaml = readFileSync('../docs/aidlc/flows/openspec-full-cycle/1.1/FLOW.yaml', 'utf8');
  it('preserves two groups through API load, graph save and launch preview', () => {
    const parsed = parseFlowYamlWithMeta(yaml)!;
    const meta = flowResponseToMetaPatch({ flow_yaml: yaml, flow_id: 'openspec-full-cycle' }, emptyFlow);
    const emitted = parse(buildFlowYamlFromGraph(parsed.nodes, meta, '1.1'));
    expect(emitted.groups).toEqual(parse(yaml).groups);
    expect(emitted.nodes.map((node: { group_id: string }) => node.group_id)).toEqual(parse(yaml).nodes.map((node: { group_id: string }) => node.group_id));
    expect(parseFlowSnapshot(yaml).snapshot?.groups).toEqual(emitted.groups);
    expect(emitted.nodes.every((node: { id: string }) => !node.id.startsWith('__flow_group'))).toBe(true);
  });
  it('removes assignments even when rawNode still contains them and omits absent groups', () => {
    const parsed = parseFlowYamlWithMeta(yaml)!;
    const emitted = parse(buildFlowYamlFromGraph(parsed.nodes.map((node) => ({ ...node, data: { ...node.data, groupId: undefined } })), emptyFlow, '1.1'));
    expect(emitted.groups).toBeUndefined();
    expect(emitted.nodes.every((node: object) => !('group_id' in node))).toBe(true);
    expect(flowResponseToMetaPatch({ flow_yaml: 'nodes: []' }, { ...emptyFlow, groups }).groups).toBeUndefined();
  });
});
