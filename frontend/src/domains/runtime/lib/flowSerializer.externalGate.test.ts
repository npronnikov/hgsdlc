import { describe, expect, it } from 'vitest';

import { parse } from 'yaml';

import { buildFlowYamlFromGraph } from '../flow-editor/hooks/useFlowYaml';
import { parseFlowYamlWithMeta, toNodeData } from './flowSerializer';
import type { FlowMetadata } from './types';

/**
 * Раундтрип external_gate-узла: adapter-блок парсится в data.adapterType,
 * on_timeout попадает в customHandlers (резервированные имена его не
 * проглатывают), rework-поля читаются полностью.
 */
describe('flowSerializer external_gate node', () => {
  const rawNode = {
    id: 'N2NGate',
    title: 'Gate',
    type: 'external_gate',
    adapter: { type: 'jenkins' },
    on_success: { transition: 'deploy' },
    on_rework: {
      transition: 'coding-agent',
      max_loop_count: 3,
      keep_changes: true,
      session_policy: 'resume_previous_session',
    },
    on_timeout: { transition: 'failed-terminal' },
  };

  it('parses adapter type, three handlers and rework fields', () => {
    const data = toNodeData(rawNode as never, false);
    expect(data.adapterType).toBe('jenkins');
    expect(data.onSuccess).toBe('deploy');
    expect(data.onRework).toEqual({
      transition: 'coding-agent',
      maxLoopCount: 3,
      keepChanges: true,
      sessionPolicy: 'resume_previous_session',
    });
    const timeout = (data.customHandlers ?? []).find((handler) => handler.name === 'on_timeout');
    expect(timeout).toBeDefined();
    expect(timeout?.transition).toBe('failed-terminal');
  });

  it('treats missing adapter as empty type (validator reports it)', () => {
    const data = toNodeData({ ...rawNode, adapter: undefined } as never, false);
    expect(data.adapterType).toBe('');
  });
});

describe('external_gate roundtrip через buildFlowYamlFromGraph', () => {
  const GATE_FLOW_YAML = `
id: gate-flow
version: "1.0"
start_node_id: coding-agent
failure_node_id: failed
nodes:
  - id: coding-agent
    type: ai
    instruction: |
      Сделать работу
  - id: ci-gate
    title: CI gate
    type: external_gate
    adapter:
      type: jenkins
    on_success:
      transition: deployed
    on_timeout:
      transition: failed
    on_rework:
      transition: coding-agent
      max_loop_count: 2
      keep_changes: true
      session_policy: resume_previous_session
  - id: deployed
    type: terminal
  - id: failed
    type: terminal
`;

  const META: FlowMetadata = {
    flowId: 'gate-flow',
    title: 'Gate Flow',
    description: 'roundtrip',
    startNodeId: 'coding-agent',
    failureNodeId: 'failed',
    codingAgent: '',
    teamCode: '',
    platformCode: '',
    tags: [],
    flowKind: '',
    riskLevel: '',
    scope: '',
    forkedFrom: '',
    lifecycleStatus: '',
    publicationStatus: '',
    failOnMissingDeclaredOutput: false,
    failOnMissingExpectedMutation: false,
    multirepository: false,
    responseSchema: '',
  };

  it('adapter эмитится ровно один раз (без дубля ключа из rawNode-passthrough)', () => {
    const parsed = parseFlowYamlWithMeta(GATE_FLOW_YAML, 'TB');
    expect(parsed).not.toBeNull();
    const built = buildFlowYamlFromGraph(parsed!.nodes, META, '1.0');

    // Дубль ключа adapter (эмиттер + passthrough) ронял бы оба парсера
    expect(() => parse(built)).not.toThrow();
    const reparsed = parse(built) as { nodes: Array<Record<string, unknown>> };
    expect(built.match(/^\s+adapter:/gm)?.length).toBe(1);
    const gate = reparsed.nodes.find((node) => node.id === 'ci-gate') ?? {};
    expect(gate.adapter).toEqual({ type: 'jenkins' });
  });
});
