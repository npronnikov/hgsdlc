import { describe, expect, it } from 'vitest';
import { parse } from 'yaml';
import { renderHook, act } from '@testing-library/react';
import { parseFlowYamlWithMeta, toNodeData } from '../../lib/flowSerializer';
import { emptyFlow } from '../model/flowModel';
import { buildFlowYamlFromGraph, useFlowYaml } from './useFlowYaml';

const yaml = (fields = '') => `id: flow
version: "1"
start_node_id: review
failure_node_id: done
nodes:
  - id: review
    title: Review
    type: human_approval
    execution_context: []
${fields.split('\n').filter(Boolean).map(line => `    ${line}`).join('\n')}
    on_approve: {transition: done}
    on_rework: {transition: done}
`;

const meta = { ...emptyFlow, flowId: 'flow', title: 'Flow', startNodeId: 'review', failureNodeId: 'done' };

describe('role review graph contract', () => {
  it('imports raw fields and emits scalar assignee and reviewer array', () => {
    const nodes = parseFlowYamlWithMeta(yaml('assignee: product_owner\nreviewers: [dev, qa]'))!.nodes;
    expect(nodes[0]!.data.assignee).toBe('product_owner');
    expect(nodes[0]!.data.reviewers).toEqual(['dev', 'qa']);
    nodes[0]!.data.assignee = 'SA';
    const saved = parse(buildFlowYamlFromGraph(nodes, meta, '1'));
    expect(saved.nodes[0].assignee).toBe('SA');
    expect(saved.nodes[0].reviewers).toEqual(['dev', 'qa']);
    expect(saved.nodes[0]).not.toHaveProperty('allowed_roles');
  });

  it('keeps default absent and new approval nodes free of old roles', () => {
    const nodes = parseFlowYamlWithMeta(yaml())!.nodes;
    expect(nodes[0]!.data.assignee).toBeUndefined();
    const saved = parse(buildFlowYamlFromGraph(nodes, meta, '1'));
    expect(saved.nodes[0]).not.toHaveProperty('assignee');
    expect(saved.nodes[0]).not.toHaveProperty('reviewers');
    expect(saved.nodes[0]).not.toHaveProperty('allowed_roles');
  });

  it.each(['assignee: NewServerRole', 'reviewers: [FutureReviewer]', 'allowed_roles: null', 'allowed_roles: []', 'allowed_roles: [TEAM_MEMBER]', 'allowedRoles: [TEAM_MEMBER]', 'assignee: null', 'assignee: ADMIN', 'reviewers: null', 'reviewers: []', 'reviewers: QA', 'reviewers: [qa, QA]', 'reviewers: [TEAM_MEMBER]'])('preserves raw %s for server validation', fields => {
    const nodes = parseFlowYamlWithMeta(yaml(fields))!.nodes;
    const saved = parse(buildFlowYamlFromGraph(nodes, meta, '1'));
    const raw = parse(yaml(fields)).nodes[0];
    for (const key of ['assignee', 'reviewers', 'allowed_roles', 'allowedRoles']) {
      if (Object.hasOwn(raw, key)) expect(saved.nodes[0][key]).toEqual(raw[key]);
      else expect(saved.nodes[0]).not.toHaveProperty(key);
    }
  });

  it.each([null, [], [' FutureRole ', 'futureRole'], 'invalid scalar', [123, null]])('preserves raw input assignments %j', allowedRoles => {
    const data = toNodeData({ id: 'input', type: 'human_input', allowed_roles: allowedRoles }, true);
    const saved = parse(buildFlowYamlFromGraph([{ id: 'input', position: { x: 0, y: 0 }, data }], meta, '1'));
    expect(saved.nodes[0].allowed_roles).toEqual(allowedRoles);
  });

  it('preserves input allowed roles', () => {
    const data = toNodeData({ id: 'input', title: 'Input', type: 'human_input', allowed_roles: ['PRODUCT_OWNER'] }, true);
    const saved = parse(buildFlowYamlFromGraph([{ id: 'input', position: { x: 0, y: 0 }, data }], meta, '1'));
    expect(saved.nodes[0].allowed_roles).toEqual(['PRODUCT_OWNER']);
  });

  it('preserves legacy raw roles even if null', () => {
    const saved = parse(buildFlowYamlFromGraph([{ id: 'review', position: { x: 0, y: 0 }, data: { id: 'review', nodeKind: 'human_approval', rawNode: { allowed_roles: null } } }], meta, '1'));
    expect(saved.nodes[0].allowed_roles).toBeNull();
  });

  it('malformed YAML import leaves the coherent editor snapshot intact', () => {
    const nodes = parseFlowYamlWithMeta(yaml())!.nodes;
    const writes: unknown[] = [];
    const { result } = renderHook(() => useFlowYaml({
      rawFlowYaml: yaml(), nodes, flowMeta: meta, flowVersion: '1', graphDirection: 'TB', isCreateMode: false,
      selectedNodeId: 'review', setRawFlowYaml: value => writes.push(value), setFlowMeta: value => writes.push(value),
      setNodes: value => writes.push(value), setSelectedNodeId: value => writes.push(value),
    }));
    act(() => { expect(result.current.importFlowYaml('nodes: [', { silent: true })).toBe(false); });
    expect(writes).toEqual([]);
  });
});
