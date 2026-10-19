import { describe, expect, it } from 'vitest';

import { parse } from 'yaml';

import { parseFlowYamlWithMeta } from '../../lib';
import type { FlowMetadata, FlowGraphNode } from '../../lib/types';
import { buildFlowYamlFromGraph } from './useFlowYaml';

// Roundtrip open→save: сервер-валидный сценарий со спецификацией command-ноды,
// кастомным маршрутом command, полями гейтов и on_failure не должен терять поля
// при сериализации графа (регрессия класса «редактор молча обрезает YAML»).
const KITCHEN_SINK_YAML = `
id: kitchen-sink
version: "1.2"
start_node_id: setup
failure_node_id: terminal-fail
nodes:
  - id: setup
    title: Setup
    type: command
    command_spec:
      command: ./run.sh
      args:
        - --flag
    command_engine: bash
    success_exit_codes: [0, 2]
    idempotent: false
    execution_context:
      - type: artifact_ref
        required: true
        scope: run
        path: input/data.json
        transfer_mode: by_ref
    response_schema:
      type: object
    on_success:
      transition: clarify
    on_deploy:
      transition: terminal-done
      max_loop_count: 3
      session_policy: new_session
      keep_changes: false
  - id: clarify
    title: Clarify
    type: human_input
    instruction: |
      Заполнить файл уточнений
    input_artifact: input/clarify.md
    output_artifact: out/clarified.md
    completion_policy:
      mode: any_role
    execution_context:
      - type: artifact_ref
        required: true
        scope: run
        path: input/clarify.md
        node_id: setup
        modifiable: true
    produced_artifacts:
      - scope: run
        path: out/clarified.md
        required: true
    on_submit:
      transition: review
    on_rework:
      transition: setup
    on_failure:
      transition: terminal-fail
  - id: review
    title: Review
    type: human_approval
    review_artifacts:
      - out/clarified.md
    allowed_actions:
      - approve
      - reject
    on_approve:
      transition: terminal-done
    on_rework:
      transition: clarify
  - id: terminal-done
    title: Done
    type: terminal
  - id: terminal-fail
    title: Fail
    type: terminal
`;

const META: FlowMetadata = {
  flowId: 'kitchen-sink',
  title: 'Kitchen Sink',
  description: 'roundtrip',
  startNodeId: 'setup',
  failureNodeId: 'terminal-fail',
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

function roundtrip(yamlString: string): { nodes: FlowGraphNode[]; built: string; reparsed: Record<string, unknown> } {
  const parsed = parseFlowYamlWithMeta(yamlString, 'TB');
  expect(parsed).not.toBeNull();
  const built = buildFlowYamlFromGraph(parsed!.nodes, META, '1.2');
  const reparsed = parse(built) as Record<string, unknown>;
  return { nodes: parsed!.nodes, built, reparsed };
}

function reparseNode(result: { reparsed: Record<string, unknown> }, id: string): Record<string, unknown> {
  const nodes = (result.reparsed as { nodes?: Array<Record<string, unknown>> }).nodes ?? [];
  return nodes.find((node) => node.id === id) ?? {};
}

describe('buildFlowYamlFromGraph — roundtrip без потерь', () => {
  it('сохраняет спецификацию и кастомный маршрут command-ноды', () => {
    const result = roundtrip(KITCHEN_SINK_YAML);
    const setup = reparseNode(result, 'setup');

    expect(setup.command_spec).toEqual({ command: './run.sh', args: ['--flag'] });
    expect(setup.command_engine).toBe('bash');
    expect(setup.success_exit_codes).toEqual([0, 2]);
    expect(setup.idempotent).toBe(false);
    expect(setup.execution_context).toEqual([
      { type: 'artifact_ref', required: true, scope: 'run', path: 'input/data.json', transfer_mode: 'by_ref' },
    ]);
    expect(setup.response_schema).toEqual({ type: 'object' });
    expect(setup.on_deploy).toEqual({
      transition: 'terminal-done',
      max_loop_count: 3,
      session_policy: 'new_session',
      keep_changes: false,
    });
    expect(setup.on_success).toEqual({ transition: 'clarify' });
  });

  it('сохраняет поля гейтов и on_failure', () => {
    const result = roundtrip(KITCHEN_SINK_YAML);
    const clarify = reparseNode(result, 'clarify');
    const review = reparseNode(result, 'review');

    expect(clarify.input_artifact).toBe('input/clarify.md');
    expect(clarify.output_artifact).toBe('out/clarified.md');
    expect(clarify.completion_policy).toEqual({ mode: 'any_role' });
    expect(clarify.on_failure).toEqual({ transition: 'terminal-fail' });
    expect(clarify.execution_context).toEqual([
      {
        type: 'artifact_ref',
        required: true,
        scope: 'run',
        path: 'input/clarify.md',
        node_id: 'setup',
        modifiable: true,
        transfer_mode: 'by_ref',
      },
    ]);
    expect(review.review_artifacts).toEqual(['out/clarified.md']);
    expect(review.allowed_actions).toEqual(['approve', 'reject']);
  });

  it('правки графа не затирают passthrough-поля', () => {
    const parsed = parseFlowYamlWithMeta(KITCHEN_SINK_YAML, 'TB')!;
    const edited = parsed.nodes.map((node) => {
      if (node.id !== 'setup') return node;
      return {
        ...node,
        data: { ...node.data, title: 'Setup v2', instruction: 'Новая инструкция\n' },
      };
    });
    const built = buildFlowYamlFromGraph(edited, META, '1.2');
    const setup = (parse(built) as { nodes: Array<Record<string, unknown>> }).nodes
      .find((node) => node.id === 'setup') ?? {};

    expect(setup.title).toBe('Setup v2');
    expect(setup.instruction).toBe('Новая инструкция\n');
    expect(setup.command_spec).toEqual({ command: './run.sh', args: ['--flag'] });
    expect((setup.on_deploy as { transition?: string } | undefined)?.transition).toBe('terminal-done');
  });

  it('нода, созданная в редакторе, не получает passthrough-мусор', () => {
    const nodes: FlowGraphNode[] = [
      {
        id: 'fresh',
        type: 'flowNode',
        position: { x: 0, y: 0 },
        data: {
          id: 'fresh',
          title: 'Fresh',
          nodeKind: 'command',
          onSuccess: 'end',
          executionContext: [],
          producedArtifacts: [],
          expectedMutations: [],
        },
      },
      {
        id: 'end',
        type: 'flowNode',
        position: { x: 0, y: 164 },
        data: { id: 'end', nodeKind: 'terminal' },
      },
    ];
    const built = buildFlowYamlFromGraph(nodes, META, '0.1');
    const fresh = (parse(built) as { nodes: Array<Record<string, unknown>> }).nodes
      .find((node) => node.id === 'fresh') ?? {};

    expect(Object.keys(fresh).sort()).toEqual([
      'execution_context', 'expected_mutations', 'id', 'on_success',
      'produced_artifacts', 'title', 'type',
    ].sort());
  });

  it('кастомные хендлеры ai-dynamic по-прежнему эмитятся (контроль)', () => {
    const result = roundtrip(KITCHEN_SINK_YAML);
    const dynamic = parseFlowYamlWithMeta(`
id: dyn
version: "1.0"
start_node_id: router
nodes:
  - id: router
    type: ai
    routing_type: dynamic
    on_success:
      transition: end
    on_bad_spec:
      transition: end
      max_loop_count: 5
  - id: end
    type: terminal
`, 'TB')!;
    const built = buildFlowYamlFromGraph(dynamic.nodes, { ...META, flowId: 'dyn', startNodeId: 'router' }, '1.0');
    const router = (parse(built) as { nodes: Array<Record<string, unknown>> }).nodes
      .find((node) => node.id === 'router') ?? {};
    expect(router.on_bad_spec).toEqual({ transition: 'end', max_loop_count: 5 });
    expect(result.built).toContain('command_spec');
  });

  it('YAML-1.1-булевы строки уходят заквоченными (yes/no/on/off не станут true/false)', () => {
    const parsed = parseFlowYamlWithMeta(`
id: boolish
version: "1.0"
start_node_id: setup
nodes:
  - id: setup
    type: command
    command_spec:
      args:
        - --mode
        - 'on'
      env:
        VERBOSE: 'yes'
        QUIET: 'No'
    on_success:
      transition: end
  - id: end
    type: terminal
`, 'TB')!;
    const built = buildFlowYamlFromGraph(parsed.nodes, { ...META, flowId: 'boolish', startNodeId: 'setup' }, '1.0');
    const setup = (parse(built) as { nodes: Array<Record<string, unknown>> }).nodes
      .find((node) => node.id === 'setup') ?? {};
    const spec = setup.command_spec as { args?: unknown[]; env?: Record<string, unknown> };
    // Серверный SnakeYAML (YAML 1.1) прочитал бы незаквоченные on/yes/No как boolean
    expect(spec.args).toEqual(['--mode', 'on']);
    expect(spec.env).toEqual({ VERBOSE: 'yes', QUIET: 'No' });
    expect(built).toContain(`- "on"`);
    expect(built).toContain(`VERBOSE: "yes"`);
  });

  it('retry_policy command-ноды проходит passthrough (а ai эмитится как раньше)', () => {
    const result = roundtrip(KITCHEN_SINK_YAML + `
  - id: retried
    title: Retried
    type: command
    retry_policy:
      on_errors:
        - transient
      attempts: 3
    on_success:
      transition: terminal-done
`);
    const retried = reparseNode(result, 'retried');
    expect(retried.retry_policy).toEqual({ on_errors: ['transient'], attempts: 3 });
  });

  it('on_success гейта не теряется при roundtrip', () => {
    const result = roundtrip(KITCHEN_SINK_YAML + `
  - id: gate-extra
    title: Gate Extra
    type: human_approval
    on_success:
      transition: terminal-done
    on_approve:
      transition: terminal-done
    on_rework:
      transition: clarify
`);
    const gateExtra = reparseNode(result, 'gate-extra');
    expect((gateExtra.on_success as { transition?: string })?.transition).toBe('terminal-done');
  });

  it('дубликаты имён кастомных хендлеров не дают повторных ключей в YAML', () => {
    const parsed = parseFlowYamlWithMeta(`
id: dupes
version: "1.0"
start_node_id: setup
nodes:
  - id: setup
    type: command
    on_success:
      transition: end
    on_clarify:
      transition: end
  - id: end
    type: terminal
`, 'TB')!;
    // UI позволяет (до валидатора) получить два хендлера с одним именем
    const withDupes = parsed.nodes.map((node) => {
      if (node.id !== 'setup') return node;
      const handler = node.data.customHandlers?.[0];
      return {
        ...node,
        data: { ...node.data, customHandlers: handler ? [handler, { ...handler }] : [] },
      };
    });
    const built = buildFlowYamlFromGraph(withDupes, { ...META, flowId: 'dupes', startNodeId: 'setup' }, '1.0');
    // re-импорт собственного драфта не должен падать на duplicate keys
    expect(() => parse(built)).not.toThrow();
    expect(built.match(/on_clarify:/g)?.length).toBe(1);
  });
});

describe('supported node representations roundtrip', () => {
  it.each([
    'type: gate\n    gate_kind: human_approval',
    'type: " GATE "\n    gate_kind: human_approval',
    'type: human_approval\n    node_kind: " HUMAN-APPROVAL "',
    'type: human_approval\n    node_kind: "Human Approval"',
    'type: gate\n    node_kind: " "\n    gate_kind: human_approval',
  ])('preserves approval scalar/list and handlers for %s', representation => {
    const source = KITCHEN_SINK_YAML.replace('type: human_approval', `${representation}\n    assignee: product_owner\n    reviewers: [dev, qa]`);
    const result = roundtrip(source);
    const review = reparseNode(result, 'review');
    expect(review.type).toBe('human_approval');
    expect(review.assignee).toBe('product_owner');
    expect(review.reviewers).toEqual(['dev', 'qa']);
    expect(review.on_approve).toEqual({ transition: 'terminal-done' });
    expect(review.on_rework).toEqual({ transition: 'clarify' });
    expect(review).not.toHaveProperty('allowed_roles');
  });

  it('preserves human input roles and handlers through gate_kind alias', () => {
    const source = KITCHEN_SINK_YAML.replace('type: human_input', 'type: gate\n    gate_kind: human_input\n    allowed_roles: [PRODUCT_OWNER]');
    const result = roundtrip(source);
    const input = reparseNode(result, 'clarify');
    expect(input.type).toBe('human_input');
    expect(input.allowed_roles).toEqual(['PRODUCT_OWNER']);
    expect(input.on_submit).toEqual({ transition: 'review' });
    expect(input.on_rework).toEqual({ transition: 'setup' });
  });
});
