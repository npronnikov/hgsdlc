import { useState } from 'react';
import { act, renderHook } from '@testing-library/react';
import { describe, expect, it } from 'vitest';
import { parse } from 'yaml';
import { buildFlowYamlFromGraph, useFlowYaml } from '../flow-editor/hooks/useFlowYaml';
import { emptyFlow } from '../flow-editor/model/flowModel';
import { flowResponseToMetaPatch } from '../flow-editor/api/flowApi';
import { parseFlowSnapshot } from '../run-launch/hooks/runLaunchHelpers';
import { parseFlowYamlWithMeta } from './flowSerializer';
import type { FlowMetadata } from './types';

const yaml = `id: example
version: '1.1'
canonical_name: example@1.1
title: Example
start_node_id: work
failure_node_id: done
nodes:
  - id: work
    type: ai
    title: Work
    instruction: 'Read \${env.ticket_number}'
    on_success: {transition: done}
  - id: done
    type: terminal
    title: Done
`;
const declaredYaml = yaml + `env_fields:
  - key: ticket_number
    title: Номер тикета
    description: Например, PROJ-123
`;

describe('env_fields persistence', () => {
  it('preserves declarations through API load, graph save and launch preview without changing references', () => {
    const meta = flowResponseToMetaPatch({ flow_yaml: declaredYaml }, emptyFlow);
    const built = buildFlowYamlFromGraph(parseFlowYamlWithMeta(declaredYaml)!.nodes, meta, '1.1');
    expect(parse(built).env_fields).toEqual(parse(declaredYaml).env_fields);
    expect(parseFlowSnapshot(built).snapshot?.env_fields).toEqual(meta.envFields);
    expect(parse(built).nodes[0].instruction.trim()).toBe('Read ${env.ticket_number}');
    const withoutFields = flowResponseToMetaPatch({ flow_yaml: yaml }, meta);
    expect(withoutFields.envFields).toBeUndefined();
    expect(parse(buildFlowYamlFromGraph(parseFlowYamlWithMeta(yaml)!.nodes, withoutFields, '1.1')).env_fields).toBeUndefined();
  });

  it('imports and removes declarations when editing YAML in the same editor', () => {
    const { result } = renderHook(() => {
      const [nodes, setNodes] = useState(parseFlowYamlWithMeta(yaml)!.nodes);
      const [flowMeta, setFlowMeta] = useState<FlowMetadata>(emptyFlow);
      const [rawFlowYaml, setRawFlowYaml] = useState(yaml);
      const [selectedNodeId, setSelectedNodeId] = useState<string | null>(null);
      return useFlowYaml({ nodes, setNodes, flowMeta, setFlowMeta, rawFlowYaml, setRawFlowYaml,
        flowVersion: '1.1', graphDirection: 'TB', isCreateMode: false, selectedNodeId, setSelectedNodeId });
    });
    act(() => { expect(result.current.importFlowYaml(declaredYaml, { silent: true })).toBe(true); });
    expect(parse(result.current.buildFlowYaml()).env_fields).toEqual(parse(declaredYaml).env_fields);
    act(() => { expect(result.current.importFlowYaml(yaml, { silent: true })).toBe(true); });
    expect(parse(result.current.buildFlowYaml()).env_fields).toBeUndefined();
  });
});
