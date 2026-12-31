// Слитный сьют: 10 исходных файлов (рецепт merge-suites v2 + канонический мок-харнесс).

import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { MockInstance } from 'vitest';
import { message, apiRequest } from '@shared/index';
import { i18n } from '@shared/i18n';
import { deleteDraft, fetchFlowVersion, fetchVersions, saveFlow } from '../api';
import { validateFlowYaml, type FlowVersionApiEntry, type FlowValidationResponse } from '../api/flowApi';
import { buildEdges, runFlowGraphElkLayout, parseFlowYamlWithMeta, routeIntersectsNodes } from '../../lib';
import { hasPublishedOrganizationConflict, shouldCheckOrganizationConflictOnPublish } from '@domains/catalog/lib';
import { Modal } from 'antd';
import { act, renderHook, waitFor } from '@testing-library/react';
import { useFlowValidation } from './useFlowValidation';
import { computeGraphStructureSignature, buildFlowYamlFromGraph, useFlowYaml } from './useFlowYaml';
import type { FlowGraphNode, FlowMetadata, EdgeDirection } from '../../lib/types';
import { parse, parse as parseYaml } from 'yaml';
import { toNodeData } from '../../lib/flowSerializer';
import { emptyFlow } from '../model/flowModel';
import { useFlowCatalog } from './useFlowCatalog';
import { useFlowVersions } from './useFlowVersions';
import { useFlowPublication, type UseFlowPublicationDeps } from './useFlowPublication';
import { getAssistantProposals, resetAssistantProposals, upsertAssistantProposal, type AssistantProposal } from '@domains/assistant/model';
import { decideAssistantProposal } from '@domains/assistant';
import { useFlowEditProposal } from './useFlowEditProposal';
import { useAssistantProposalEvents } from '../../../assistant/hooks/useAssistantProposalEvents';
import { useFlowEditor } from './useFlowEditor';
import type { UseFlowEditorResult } from './useFlowEditor';
import { useFlowNodes } from './useFlowNodes';
import { memo, startTransition, Suspense, useLayoutEffect, useState, type Dispatch, type SetStateAction } from 'react';
import type { ReactNode } from 'react';
import { flushSync } from 'react-dom';
import { createRoot } from 'react-dom/client';
import { MemoryRouter } from 'react-router-dom';

// Канонический мок-харнесс flow-editor/hooks (рецепт gate): перегружаемые экспорты —
// vi.fn; файловый beforeEach делегирует реалу по умолчанию (mockReset делегирование НЕ
// восстанавливает); describe переопределяет семантику в СВОЁМ beforeEach (он позже файлового).
// '@shared/api/request' и 'react-i18next' из исходников не мокаются вовсе: транспорт идёт
// через apiRequest из '@shared/index' (см. api/flowApi.ts), i18n — настоящий (как в useFlowEditor-сьюте).


const authState = vi.hoisted(() => ({
  token: 'session-a',
  user: null as null | { username: string; roles: string[]; permissions: Record<string, boolean> },
}));
vi.mock('@shared/index', async () => {
  const actual = await vi.importActual<typeof import('@shared/index')>('@shared/index');
  return {
    ...actual,
    apiRequest: vi.fn(),
    useAuth: () => ({ user: authState.user, token: authState.token, loading: false }),
    useThemeMode: () => ({ isDark: false }),
  };
});

const navigateState = vi.hoisted(() => ({ navigate: vi.fn() }));
vi.mock('react-router-dom', async () => {
  const actual = await vi.importActual<typeof import('react-router-dom')>('react-router-dom');
  return { ...actual, useNavigate: () => navigateState.navigate };
});

// useFlowPublication зовет confirm через '@shared/rbac/PermissionModal' → antd Modal.confirm.
vi.mock('antd', async () => {
  const actual = await vi.importActual<typeof import('antd')>('antd');
  return {
    ...actual,
    Modal: { ...actual.Modal, confirm: vi.fn() },
    notification: {
      ...actual.notification,
      success: vi.fn(),
      info: vi.fn(),
      warning: vi.fn(),
      error: vi.fn(),
    },
  };
});

// '../api': useFlowVersions/useFlowPublication подменяют четыре функции напрямую (mockReset в
// своём beforeEach → bare, как в исходниках); useFlowEditor/useFlowCatalog идут в реальные
// функции → замоканный на файл apiRequest из '@shared/index'.
const apiActual = vi.hoisted(() => ({
  fetchVersions: null as null | typeof import('../api')['fetchVersions'],
  fetchFlowVersion: null as null | typeof import('../api')['fetchFlowVersion'],
  deleteDraft: null as null | typeof import('../api')['deleteDraft'],
  saveFlow: null as null | typeof import('../api')['saveFlow'],
}));
vi.mock('../api', async () => {
  const actual = await vi.importActual<typeof import('../api')>('../api');
  apiActual.fetchVersions = actual.fetchVersions;
  apiActual.fetchFlowVersion = actual.fetchFlowVersion;
  apiActual.deleteDraft = actual.deleteDraft;
  apiActual.saveFlow = actual.saveFlow;
  return {
    ...actual,
    fetchVersions: vi.fn(),
    fetchFlowVersion: vi.fn(),
    deleteDraft: vi.fn(),
    saveFlow: vi.fn(),
  };
});

// '../api/flowApi': useFlowValidation мокает validateFlowYaml напрямую; barrel '../api'
// реэкспортирует её из мокнутого модуля, поэтому фабрика обязана быть со spread.
const flowApiActual = vi.hoisted(() => ({
  validateFlowYaml: null as null | typeof import('../api/flowApi')['validateFlowYaml'],
}));
vi.mock('../api/flowApi', async () => {
  const actual = await vi.importActual<typeof import('../api/flowApi')>('../api/flowApi');
  flowApiActual.validateFlowYaml = actual.validateFlowYaml;
  return { ...actual, validateFlowYaml: vi.fn() };
});

// '../../lib': useFlowNodes подменяет runFlowGraphElkLayout, useFlowYaml.signature — buildEdges
// (трипвайр «роутинг не должен выполняться»); остальные потребители (useFlowYaml/useFlowEditor)
// получают реальные функции через spread.
const libActual = vi.hoisted(() => ({
  elk: null as null | typeof import('../../lib')['runFlowGraphElkLayout'],
  buildEdges: null as null | typeof import('../../lib')['buildEdges'],
}));
vi.mock('../../lib', async () => {
  const actual = await vi.importActual<typeof import('../../lib')>('../../lib');
  libActual.elk = actual.runFlowGraphElkLayout;
  libActual.buildEdges = actual.buildEdges;
  return { ...actual, runFlowGraphElkLayout: vi.fn(), buildEdges: vi.fn() };
});

// '@domains/catalog/lib': useFlowVersions использует РЕАЛЬНЫЕ parseMajorMinor/DEFAULT_VERSION,
// поэтому фактура не подменяется — только два предиката organization-conflict (как в исходном
// сьюте useFlowPublication).
vi.mock('@domains/catalog/lib', async () => {
  const actual = await vi.importActual<typeof import('@domains/catalog/lib')>('@domains/catalog/lib');
  return {
    ...actual,
    hasPublishedOrganizationConflict: vi.fn(),
    shouldCheckOrganizationConflictOnPublish: vi.fn(),
  };
});

// useFlowEditProposal: подменяется только decideAssistantProposal (см. исходник),
// store предложений остаётся настоящим.
vi.mock('@domains/assistant', async (importOriginal) => {
  const actual = await importOriginal<typeof import('@domains/assistant')>();
  return { ...actual, decideAssistantProposal: vi.fn(async () => null) };
});

beforeEach(() => {
  authState.token = 'session-a';
  authState.user = { username: 'editor', roles: ['ADMIN'], permissions: { catalog_edit: true } };
  navigateState.navigate.mockReset();
  vi.mocked(apiRequest).mockReset();
  vi.mocked(fetchVersions).mockImplementation((...args) => apiActual.fetchVersions!(...args));
  vi.mocked(fetchFlowVersion).mockImplementation((...args) => apiActual.fetchFlowVersion!(...args));
  vi.mocked(deleteDraft).mockImplementation((...args) => apiActual.deleteDraft!(...args));
  vi.mocked(saveFlow).mockImplementation((...args) => apiActual.saveFlow!(...args));
  vi.mocked(validateFlowYaml).mockImplementation((...args) => flowApiActual.validateFlowYaml!(...args));
  vi.mocked(runFlowGraphElkLayout).mockImplementation((...args) => libActual.elk!(...args));
  vi.mocked(buildEdges).mockImplementation((...args) => libActual.buildEdges!(...args));
  vi.mocked(hasPublishedOrganizationConflict).mockReturnValue(false);
  vi.mocked(shouldCheckOrganizationConflictOnPublish).mockReturnValue(false);
});

describe('useFlowValidation.test', () => {
const response = (role: string) => ({ valid: true, errors: [], normalized_assignments: { review: { assignee: role } } });
const deferred = () => {
  let resolve!: (value: FlowValidationResponse) => void;
  let reject!: (error: unknown) => void;
  const promise = new Promise<FlowValidationResponse>((res, rej) => { resolve = res; reject = rej; });
  return { promise, resolve, reject };
};

describe('flow validation ownership', () => {
  afterEach(() => vi.useRealTimers());
  it('does not apply normalization or old errors after draft/flow/version changes', async () => {
    vi.useFakeTimers();
    const first = deferred(); const second = deferred(); const third = deferred();
    vi.mocked(validateFlowYaml).mockReset().mockReturnValueOnce(first.promise).mockReturnValueOnce(second.promise).mockReturnValueOnce(third.promise);
    const { result, rerender } = renderHook(({ owner, version, yaml }) => useFlowValidation({ owner, version, yaml }), { initialProps: { owner: 'flow-a', version: '1', yaml: 'draft-a' } });
    rerender({ owner: 'flow-a', version: '1', yaml: 'draft-b' });
    await act(async () => { await vi.advanceTimersByTimeAsync(600); });
    await act(async () => { first.resolve({ valid: false, errors: ['stale legacy error'], normalized_assignments: {} }); });
    expect(result.current.errors).toEqual([]);
    expect(result.current.valid).toBe(false);
    rerender({ owner: 'flow-b', version: '2', yaml: 'draft-b' });
    await act(async () => { second.resolve(response('OldRole')); });
    expect(result.current.normalizedAssignments).toEqual({});
    await act(async () => { third.resolve(response('NewRole')); });
    expect(result.current.normalizedAssignments.review?.assignee).toBe('NewRole');
    expect(result.current.valid).toBe(true);
  });

  it.each(['network unavailable', 'Forbidden'])('retains the draft and exposes retry after %s', async error => {
    vi.mocked(validateFlowYaml).mockReset().mockRejectedValueOnce(new Error(error)).mockResolvedValueOnce(response('ServerRole'));
    const { result } = renderHook(() => useFlowValidation({ owner: 'flow', version: '1', yaml: 'raw draft' }));
    await waitFor(() => expect(result.current.error).toBe(error));
    expect(result.current.valid).toBe(false);
    act(() => result.current.retry());
    await waitFor(() => expect(result.current.valid).toBe(true));
    expect(validateFlowYaml).toHaveBeenLastCalledWith('raw draft');
  });

  it('invalidates a pending request when an owner is revisited', async () => {
    const old = deferred(); const middle = deferred(); const latest = deferred();
    vi.mocked(validateFlowYaml).mockReset().mockReturnValueOnce(old.promise).mockReturnValueOnce(middle.promise).mockReturnValueOnce(latest.promise);
    const { result, rerender, unmount } = renderHook(({ owner }) => useFlowValidation({ owner, version: '1', yaml: 'raw' }), { initialProps: { owner: 'a' } });
    rerender({ owner: 'b' }); rerender({ owner: 'a' });
    await act(async () => { old.resolve(response('Old')); });
    expect(result.current.valid).toBe(false);
    unmount();
    await act(async () => { latest.resolve(response('Late')); middle.reject(new Error('late')); });
  });
});
});

describe('useFlowYaml.signature.test', () => {
function node(
  id: string,
  data: FlowGraphNode['data'],
  position = { x: 0, y: 0 },
): FlowGraphNode {
  return { id, type: 'flowNode', position, data: { id, nodeKind: 'ai', ...data } };
}

// Трипвайр исходной фабрики мока '../../lib': сравнение топологии не должно запускать роутинг.
beforeEach(() => {
  vi.mocked(buildEdges).mockImplementation(() => {
    throw new Error('routing must not run while comparing YAML topology');
  });
});

describe('computeGraphStructureSignature', () => {
  it('compares topology without invoking edge routing', () => {
    const before = [
      node('A', { title: 'Before', onSuccess: 'B' }),
      node('B', { nodeKind: 'terminal' }, { x: 0, y: 164 }),
    ];
    const after = [
      node('B', { nodeKind: 'terminal', title: 'Renamed' }, { x: 900, y: 900 }),
      node('A', { title: 'After', onSuccess: 'B' }, { x: 400, y: 400 }),
    ];

    expect(computeGraphStructureSignature(after)).toBe(computeGraphStructureSignature(before));
    expect(buildEdges).not.toHaveBeenCalled();
  });

  it('changes for fixed, rework, and custom transition topology', () => {
    const base = [
      node('A', { onSuccess: 'B' }),
      node('B', { nodeKind: 'terminal' }),
    ];
    const variants = [
      [node('A', { onFailure: 'B' }), node('B', { nodeKind: 'terminal' })],
      [node('A', { onRework: { transition: 'B', maxLoopCount: null, keepChanges: null, sessionPolicy: '' } }), node('B', { nodeKind: 'terminal' })],
      [node('A', { customHandlers: [{ name: 'on_proceed', transition: 'B', maxLoopCount: null, sessionPolicy: '' }] }), node('B', { nodeKind: 'terminal' })],
    ];

    variants.forEach((variant) => {
      expect(computeGraphStructureSignature(variant)).not.toBe(computeGraphStructureSignature(base));
    });
    expect(buildEdges).not.toHaveBeenCalled();
  });
});
});

describe('useFlowYaml.roleReview.test', () => {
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

  it.each([
    ['en', 'Check the flow YAML near line 2, column 26.', 'Failed to parse nodes from YAML'],
    ['ru', 'Проверьте YAML сценария около строки 2, столбца 26.', 'Не удалось разобрать узлы из YAML'],
  ])('distinguishes YAML syntax from invalid node structure and preserves the draft in %s', async (locale, syntax, structure) => {
    const previousLanguage = i18n.language;
    await i18n.changeLanguage(locale);
    const nodes = parseFlowYamlWithMeta(yaml())!.nodes;
    const writes: unknown[] = [];
    const { result } = renderHook(() => useFlowYaml({
      rawFlowYaml: yaml(), nodes, flowMeta: meta, flowVersion: '1', graphDirection: 'TB', isCreateMode: false,
      selectedNodeId: 'review', setRawFlowYaml: value => writes.push(value), setFlowMeta: value => writes.push(value),
      setNodes: value => writes.push(value), setSelectedNodeId: value => writes.push(value),
    }));
    act(() => { expect(result.current.importFlowYaml('nodes: [', { silent: true })).toBe(false); });
    expect(writes).toEqual([]);

    const notify = vi.spyOn(message, 'error').mockImplementation(() => {});
    try {
      act(() => { expect(result.current.importFlowYaml('title: Demo\nkey: [private-token-value')).toBe(false); });
      expect(notify).toHaveBeenLastCalledWith(syntax);
      act(() => { expect(result.current.importFlowYaml('nodes: [null]')).toBe(false); });
      expect(notify).toHaveBeenLastCalledWith(structure);
      expect(writes).toEqual([]);
    } finally {
      notify.mockRestore();
      await i18n.changeLanguage(previousLanguage);
    }
  });
});
});

describe('useFlowYaml.roundtrip.test', () => {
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
  it.each(['mcp_refs', 'skill_refs', 'subagent_refs'])('omits cleared %s list items when saving from the graph', field => {
    const result = roundtrip(`nodes:
  - id: ai
    type: ai
    ${field}:
      -
      - ""
      - github
`);
    expect(reparseNode(result, 'ai')[field]).toEqual(['github']);
  });

  it.each(['mcp_refs', 'skill_refs', 'subagent_refs'])('preserves scalar %s for server validation', field => {
    const result = roundtrip(`nodes:\n  - { id: ai, type: ai, ${field}: github }\n`);
    expect(reparseNode(result, 'ai')[field]).toBe('github');
  });

  it.each([
    ['{ enabled: false }', { enabled: false }],
    ['{ enabled: true }', { enabled: true }],
    ['{ enabled: true, assignee: TEAM_MEMBER }', { enabled: true, assignee: 'TEAM_MEMBER' }],
    ['{ enabled: true, assignee: [DEV, QA] }', { enabled: true, assignee: ['DEV', 'QA'] }],
  ])('preserves clarification %s for server validation', (clarification, expected) => {
    const result = roundtrip(`nodes:\n  - { id: ai, type: ai, clarification: ${clarification} }\n`);
    expect(reparseNode(result, 'ai').clarification).toEqual(expected);
  });

  it('keeps an omitted clarification assignee after clearing an explicit role', () => {
    const parsed = parseFlowYamlWithMeta('nodes:\n  - { id: ai, type: ai, clarification: { enabled: true, assignee: TEAM_MEMBER } }\n')!;
    parsed.nodes[0]!.data.clarification = { enabled: true };
    const yaml = buildFlowYamlFromGraph(parsed.nodes, META, '1.2');
    expect(parseFlowYamlWithMeta(yaml)?.nodes[0]?.data.clarification).toEqual({ enabled: true });
    expect(yaml).not.toContain('TEAM_MEMBER');
  });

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
});

describe('useFlowCatalog.drafts.test', () => {
/**
 * Пикер ноды и черновики каталога.
 *
 * Раньше опции с status != published были disabled — автор скилла не мог обкатать его на
 * прогоне до публикации. Теперь черновик выбираем и помечен; запрос идёт с include_drafts,
 * иначе listLatest отдаёт по одному элементу на id и черновик поверх опубликованной версии
 * в список вообще не попадает.
 */
const requested: string[] = [];
let failSkills = false;
let hangSkills = false;



describe('useFlowCatalog draft handling', () => {
  beforeEach(() => {
    requested.length = 0;
    failSkills = false;
    hangSkills = false;
    // Исходный сьют мокал фабрикой '@shared/api/request'; после слияния транспорт хука идёт
    // через apiRequest из '@shared/index' — та же маршрутизация ставится на файловый мок.
    vi.mocked(apiRequest).mockImplementation(async (path: string) => {
      requested.push(path);
      if (path.startsWith('/skills')) {
        if (hangSkills) {
          return new Promise(() => {});
        }
        if (failSkills) {
          throw new Error('skills unavailable');
        }
        const skills = [
          {
            skill_id: 'my-skill', name: 'My Skill', canonical_name: 'my-skill@1.0',
            version: '1.0', status: 'published', coding_agent: 'claude', scope: 'organization',
          },
          {
            skill_id: 'my-skill', name: 'My Skill', canonical_name: 'my-skill@1.1',
            version: '1.1', status: 'draft', coding_agent: 'claude', scope: 'organization',
          },
        ];
        return path.includes('include_drafts=true') ? skills : skills.slice(0, 1);
      }
      if (path === '/settings/mcp-servers') {
        return [{
          id: 'mcp-1',
          canonical_name: 'github',
          description: 'GitHub',
          enabled: true,
          transport: 'STDIO',
        }];
      }
      return [];
    });
  });

  it.each([false, true])('uses catalog edit capability for loading and reloading drafts (%s)', async (canManageCatalog) => {
    const { result } = renderHook(() => useFlowCatalog({ codingAgent: 'claude', canManageCatalog }));

    await waitFor(() => expect(result.current.skillOptions).toHaveLength(canManageCatalog ? 2 : 1));
    const suffix = canManageCatalog ? '?include_drafts=true' : '';
    expect(requested).toContain(`/skills${suffix}`);
    expect(requested).toContain(`/subagents${suffix}`);
    expect(requested.filter((path) => path.includes('include_drafts=true'))).toHaveLength(canManageCatalog ? 2 : 0);

    requested.length = 0;
    await act(async () => { result.current.reload(); });
    expect(requested).toContain(`/skills${suffix}`);
    expect(requested).toContain(`/subagents${suffix}`);
    expect(requested.filter((path) => path.includes('include_drafts=true'))).toHaveLength(canManageCatalog ? 2 : 0);
  });

  it('refreshes catalogs when edit capability is revoked and restored', async () => {
    const { result, rerender } = renderHook(
      ({ canManageCatalog }) => useFlowCatalog({ codingAgent: 'claude', canManageCatalog }),
      { initialProps: { canManageCatalog: true } },
    );
    await waitFor(() => expect(result.current.skillOptions).toHaveLength(2));

    requested.length = 0;
    rerender({ canManageCatalog: false });
    await waitFor(() => expect(result.current.skillOptions.map((option) => option.value)).toEqual(['my-skill@1.0']));
    expect(requested).toContain('/skills');
    expect(requested).toContain('/subagents');
    expect(requested.some((path) => path.includes('include_drafts=true'))).toBe(false);

    rerender({ canManageCatalog: true });
    await waitFor(() => expect(result.current.skillOptions).toHaveLength(2));
  });

  it('offers a draft alongside the published version and never disables it', async () => {
    const { result } = renderHook(() => useFlowCatalog({ codingAgent: 'claude', canManageCatalog: true }));

    await waitFor(() => expect(result.current.skillOptions).toHaveLength(2));
    const values = result.current.skillOptions.map((option) => option.value);
    expect(values).toEqual(['my-skill@1.0', 'my-skill@1.1']);
    // Ни одна опция не заблокирована: запрет на draft-ссылку живёт на публикации флоу.
    expect(result.current.skillOptions.every((option) => !option.disabled)).toBe(true);
    // Черновик помечен, чтобы его не приняли за опубликованную версию.
    const draft = result.current.skillOptions.find((option) => option.value === 'my-skill@1.1');
    expect(String(draft?.label)).toMatch(/1\.1/);
    expect(String(draft?.label)).not.toEqual(String(result.current.skillOptions[0]?.label));
  });

  it('finishes loading the MCP catalog when an unrelated catalog request fails', async () => {
    failSkills = true;

    const { result } = renderHook(() => useFlowCatalog({ codingAgent: 'claude', canManageCatalog: true }));

    await waitFor(() => expect(result.current.mcpServersLoaded).toBe(true));
    expect(result.current.mcpServersCatalog.map((server) => server.canonical)).toEqual(['github']);
  });

  it('finishes loading the MCP catalog without waiting for an unrelated request', async () => {
    hangSkills = true;

    const { result } = renderHook(() => useFlowCatalog({ codingAgent: 'claude', canManageCatalog: true }));

    await waitFor(() => expect(result.current.mcpServersLoaded).toBe(true));
    expect(result.current.mcpServersCatalog.map((server) => server.canonical)).toEqual(['github']);
  });
});
});

describe('useFlowVersions.test', () => {
type Deferred<T> = {
  promise: Promise<T>;
  resolve: (value: T) => void;
  reject: (error: unknown) => void;
};

function deferred<T>(): Deferred<T> {
  let resolve!: (value: T) => void;
  let reject!: (error: unknown) => void;
  const promise = new Promise<T>((resolvePromise, rejectPromise) => {
    resolve = resolvePromise;
    reject = rejectPromise;
  });
  return { promise, resolve, reject };
}

// Стенд исходного testState: сеттер — локальный vi.fn, ошибка — spy на настоящий message.
const setRawFlowYaml = vi.fn();
let messageErrorFrom: MockInstance | undefined;

function useVersionsHarness(flowId = 'flow-a', overrides: Record<string, unknown> = {}) {
  return useFlowVersions({
    rememberLoadedVersion: vi.fn(),
    flowId,
    isCreateMode: flowId === 'create',
    canManageCatalog: true,
    graphDirection: 'TB',
    flowMeta: { flowId } as FlowMetadata,
    setFlowMeta: vi.fn(),
    setRawFlowYaml: setRawFlowYaml,
    setNodes: vi.fn(),
    setSelectedNodeId: vi.fn(),
    isEditing: true,
    setIsEditing: vi.fn(),
    ...overrides,
  });
}

describe('useFlowVersions request ownership', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    // Исходник мокал '../api' голой фабрикой — сбрасываем файловою делегацию к реалу.
    vi.mocked(fetchVersions).mockReset();
    vi.mocked(fetchFlowVersion).mockReset();
    messageErrorFrom = vi.spyOn(message, 'errorFrom').mockImplementation(() => {});
  });

  afterEach(() => {
    messageErrorFrom?.mockRestore();
  });

  it.each(['actor', 'session'])('rejects a pending version snapshot after %s changes and returns', async change => {
    const pending = deferred<Record<string, unknown>>();
    vi.mocked(fetchFlowVersion).mockReturnValueOnce(pending.promise);
    const initial = { editorOwner: 'actor-a:session-a:flow-a' };
    const { result, rerender } = renderHook(props => useVersionsHarness('flow-a', props), { initialProps: initial });
    let completion!: Promise<boolean>;
    act(() => { completion = result.current.handleVersionSelect('1.0', { keepEditing: true }); });
    rerender({ editorOwner: `other-${change}:flow-a` });
    rerender(initial);
    await act(async () => {
      pending.resolve({ flow_id: 'flow-a', title: 'Stale private snapshot', version: '1.0', status: 'draft', resource_version: 2, flow_yaml: 'nodes: []\n' });
      expect(await completion).toBe(false);
    });
    expect(setRawFlowYaml).not.toHaveBeenCalled();
  });

  it('lets a newer B selection win when the older A response resolves last', async () => {
    const versionA = deferred<Record<string, unknown>>();
    const versionB = deferred<Record<string, unknown>>();
    vi.mocked(fetchFlowVersion).mockReturnValueOnce(versionA.promise).mockReturnValueOnce(versionB.promise);
    const setFlowMeta = vi.fn();
    const setNodes = vi.fn();
    const setSelectedNodeId = vi.fn();
    const setIsEditing = vi.fn();
    const { result } = renderHook(() => useVersionsHarness('flow-a', {
      setFlowMeta, setNodes, setSelectedNodeId, setIsEditing,
    }));
    let completionA!: Promise<boolean>;
    let completionB!: Promise<boolean>;

    act(() => {
      completionA = result.current.handleVersionSelect('1.0');
      completionB = result.current.handleVersionSelect('2.0');
    });
    await act(async () => {
      versionB.resolve({
        flow_id: 'flow-a', version: '2.0', status: 'published', resource_version: 2,
        flow_yaml: '# B\nnodes: []\n', start_node_id: '',
      });
      await expect(completionB).resolves.toBe(true);
    });
    await act(async () => {
      versionA.resolve({
        flow_id: 'flow-a', version: '1.0', status: 'published', resource_version: 1,
        flow_yaml: 'nodes: []\n', start_node_id: '',
      });
      await expect(completionA).resolves.toBe(false);
    });

    expect(result.current.flowVersion).toBe('2.0');
    expect(setRawFlowYaml).toHaveBeenCalledTimes(1);
    expect(setRawFlowYaml).toHaveBeenCalledWith('# B\nnodes: []\n');
    expect(setFlowMeta).toHaveBeenCalledTimes(1);
    expect(setNodes).toHaveBeenCalledTimes(1);
    expect(setSelectedNodeId).toHaveBeenCalledTimes(1);
    expect(setIsEditing).toHaveBeenCalledTimes(1);
    expect(messageErrorFrom).not.toHaveBeenCalled();
  });

  it.each(['flow-b', 'create', 'unmount'])('does not apply a late YAML response after %s', async (destination) => {
    const pending = deferred<Record<string, unknown>>();
    vi.mocked(fetchFlowVersion).mockReturnValueOnce(pending.promise);
    const setFlowMeta = vi.fn();
    const setNodes = vi.fn();
    const { result, rerender, unmount } = renderHook(
      ({ flowId }) => useVersionsHarness(flowId, { setFlowMeta, setNodes }),
      { initialProps: { flowId: 'flow-a' } },
    );
    let completion!: Promise<boolean>;
    act(() => { completion = result.current.handleVersionSelect('2.0'); });
    if (destination === 'unmount') unmount();
    else rerender({ flowId: destination });
    await act(async () => {
      pending.resolve({ flow_id: 'flow-a', version: '2.0', flow_yaml: '# stale\nnodes: []\n' });
      expect(await completion).toBe(false);
    });
    expect(setRawFlowYaml).not.toHaveBeenCalled();
    expect(setFlowMeta).not.toHaveBeenCalled();
    expect(setNodes).not.toHaveBeenCalled();
    expect(messageErrorFrom).not.toHaveBeenCalled();
  });

  it.each(['network', 'parse'])('keeps the entire accepted snapshot after a %s error', async (failure) => {
    const saved = { flow_id: 'flow-a', version: '1.0', status: 'published', resource_version: 4, flow_yaml: '# saved\nnodes: []\n' };
    vi.mocked(fetchFlowVersion).mockResolvedValueOnce(saved);
    if (failure === 'network') vi.mocked(fetchFlowVersion).mockRejectedValueOnce(new Error('offline'));
    else vi.mocked(fetchFlowVersion).mockResolvedValueOnce({ ...saved, version: '2.0', flow_yaml: 'nodes: [invalid' });
    const setFlowMeta = vi.fn();
    const setNodes = vi.fn();
    const setSelectedNodeId = vi.fn();
    const setIsEditing = vi.fn();
    const { result } = renderHook(() => useVersionsHarness('flow-a', { setFlowMeta, setNodes, setSelectedNodeId, setIsEditing }));
    await act(async () => { expect(await result.current.handleVersionSelect('1.0')).toBe(true); });
    await act(async () => { expect(await result.current.handleVersionSelect('2.0')).toBe(false); });
    expect(result.current.flowVersion).toBe('1.0');
    expect(result.current.baseVersion).toBe('1.0');
    expect(result.current.resourceVersion).toBe(4);
    expect(result.current.currentStatus).toBe('published');
    expect(setRawFlowYaml).toHaveBeenCalledTimes(1);
    expect(setRawFlowYaml).toHaveBeenCalledWith(saved.flow_yaml);
    for (const setter of [setFlowMeta, setNodes, setSelectedNodeId, setIsEditing]) expect(setter).toHaveBeenCalledTimes(1);
    expect(messageErrorFrom).toHaveBeenCalledTimes(1);
  });

  it('invalidates a pending version selection and its error when the route changes', async () => {
    const versionA = deferred<Record<string, unknown>>();
    vi.mocked(fetchFlowVersion).mockReturnValue(versionA.promise);
    const setFlowMeta = vi.fn();
    const setNodes = vi.fn();
    const { result, rerender } = renderHook(
      ({ flowId }) => useVersionsHarness(flowId, { setFlowMeta, setNodes }),
      { initialProps: { flowId: 'flow-a' } },
    );
    let completion!: Promise<boolean>;
    act(() => {
      completion = result.current.handleVersionSelect('1.0');
    });
    rerender({ flowId: 'flow-b' });

    await act(async () => {
      versionA.reject(new Error('stale A failure'));
      await expect(completion).resolves.toBe(false);
    });

    expect(setFlowMeta).not.toHaveBeenCalled();
    expect(setNodes).not.toHaveBeenCalled();
    expect(messageErrorFrom).not.toHaveBeenCalled();
  });

  it('does not let an older A response overwrite newer B version options', async () => {
    const flowA = deferred<Array<Record<string, unknown>>>();
    const flowB = deferred<Array<Record<string, unknown>>>();
    vi.mocked(fetchVersions)
      .mockReturnValueOnce(flowA.promise as unknown as Promise<FlowVersionApiEntry[]>)
      .mockReturnValueOnce(flowB.promise as unknown as Promise<FlowVersionApiEntry[]>);
    const { result } = renderHook(() => useVersionsHarness());
    let completionA!: Promise<void>;
    let completionB!: Promise<void>;

    act(() => {
      completionA = result.current.loadFlowVersions('flow-a', { shouldApply: () => true });
      completionB = result.current.loadFlowVersions('flow-b', { shouldApply: () => true });
    });
    await act(async () => {
      flowB.resolve([{
        version: '2.0', status: 'draft', flow_id: 'flow-b', resource_version: 2,
      }]);
      await completionB;
    });
    await waitFor(() => expect(result.current.versionOptions).toEqual([
      expect.objectContaining({ value: '2.0', flowId: 'flow-b' }),
    ]));

    await act(async () => {
      flowA.resolve([{
        version: '1.0', status: 'draft', flow_id: 'flow-a', resource_version: 1,
      }]);
      await completionA;
    });

    expect(result.current.versionOptions).toEqual([
      expect.objectContaining({ value: '2.0', flowId: 'flow-b' }),
    ]);
  });

  it('does not surface a stale request error after a newer load owns the result', async () => {
    const flowA = deferred<Array<Record<string, unknown>>>();
    vi.mocked(fetchVersions)
      .mockReturnValueOnce(flowA.promise as unknown as Promise<FlowVersionApiEntry[]>)
      .mockResolvedValueOnce([]);
    const { result } = renderHook(() => useVersionsHarness());
    let completionA!: Promise<void>;

    act(() => {
      completionA = result.current.loadFlowVersions('flow-a', { shouldApply: () => true });
      void result.current.loadFlowVersions('flow-b', { shouldApply: () => true });
    });
    await act(async () => {
      flowA.reject(new Error('stale A failure'));
      await completionA;
    });

    expect(messageErrorFrom).not.toHaveBeenCalled();
  });

  it('invalidates a pending load when the route context changes without a replacement request', async () => {
    const flowA = deferred<Array<Record<string, unknown>>>();
    vi.mocked(fetchVersions).mockReturnValueOnce(flowA.promise as unknown as Promise<FlowVersionApiEntry[]>);
    const { result, rerender } = renderHook(
      ({ flowId }) => useVersionsHarness(flowId),
      { initialProps: { flowId: 'flow-a' } },
    );
    let completionA!: Promise<void>;
    act(() => {
      completionA = result.current.loadFlowVersions('flow-a');
    });

    rerender({ flowId: 'create' });
    await act(async () => {
      flowA.resolve([{
        version: '1.0', status: 'draft', flow_id: 'flow-a', resource_version: 1,
      }]);
      await completionA;
    });

    expect(result.current.versionOptions).toEqual([]);
    expect(messageErrorFrom).not.toHaveBeenCalled();
  });

  it('treats a fetched version as authoritative and does not retain metadata from another version', async () => {
    vi.mocked(fetchFlowVersion).mockResolvedValue({
      flow_id: 'flow-a',
      version: '2.0',
      status: 'published',
      resource_version: 2,
      title: '',
      flow_yaml: 'nodes: []\n',
      start_node_id: '',
    });
    let appliedMeta: FlowMetadata | undefined;
    const setFlowMeta = vi.fn((updater: (prev: FlowMetadata) => FlowMetadata) => {
      appliedMeta = updater({
        flowId: 'other-flow',
        title: 'Stale title',
        description: 'Stale description',
        startNodeId: 'stale-start',
        failureNodeId: 'stale-failure',
        codingAgent: 'stale-agent',
        canonicalName: 'stale@1.0',
        teamCode: 'STALE',
        platformCode: 'STALE',
        tags: ['stale'],
        flowKind: 'stale',
        riskLevel: 'stale',
        scope: 'organization',
        forkedFrom: 'stale@0.1',
        lifecycleStatus: 'deprecated',
        publicationStatus: 'published',
        failOnMissingDeclaredOutput: true,
        failOnMissingExpectedMutation: true,
        multirepository: true,
        responseSchema: '{"stale":true}',
      });
    });
    const { result } = renderHook(() => useVersionsHarness('flow-a', { setFlowMeta }));

    await act(async () => {
      await expect(result.current.handleVersionSelect('2.0')).resolves.toBe(true);
    });

    expect(appliedMeta).toMatchObject({
      flowId: 'flow-a',
      title: '',
      description: '',
      startNodeId: '',
      codingAgent: '',
      teamCode: '',
      platformCode: 'FRONT',
      tags: [],
      multirepository: false,
      responseSchema: '',
    });
  });

  it.each([
    { label: 'omitted', responseVersion: undefined, expected: '7.7' },
    { label: 'explicit null', responseVersion: null, expected: '' },
    { label: 'explicit empty', responseVersion: '', expected: '' },
  ])('uses presence semantics for $label version fields', async ({ responseVersion, expected }) => {
    const response: Record<string, unknown> = {
      flow_id: 'flow-a',
      status: 'published',
      resource_version: 2,
      flow_yaml: 'nodes: []\n',
      start_node_id: '',
    };
    if (responseVersion !== undefined) {
      response.version = responseVersion;
    }
    vi.mocked(fetchFlowVersion).mockResolvedValue(response);
    const { result } = renderHook(() => useVersionsHarness('flow-a'));
    act(() => {
      result.current.setFlowVersion('7.7');
      result.current.setBaseVersion('7.7');
    });

    await act(async () => {
      await expect(result.current.handleVersionSelect('2.0')).resolves.toBe(true);
    });

    expect(result.current.flowVersion).toBe(expected);
    expect(result.current.baseVersion).toBe(expected);
  });

  it('suppresses a pending version-selection error after unmount', async () => {
    const pending = deferred<Record<string, unknown>>();
    vi.mocked(fetchFlowVersion).mockReturnValue(pending.promise);
    const { result, unmount } = renderHook(() => useVersionsHarness('flow-a'));
    let completion!: Promise<boolean>;
    act(() => {
      completion = result.current.handleVersionSelect('1.0');
    });

    unmount();
    await act(async () => {
      pending.reject(new Error('stale version failure'));
      await expect(completion).resolves.toBe(false);
    });

    expect(messageErrorFrom).not.toHaveBeenCalled();
  });

  it('does not start version requests from stale callbacks after unmount', async () => {
    const { result, unmount } = renderHook(() => useVersionsHarness('flow-a'));
    const selectVersion = result.current.handleVersionSelect;
    const loadVersions = result.current.loadFlowVersions;
    unmount();

    await act(async () => {
      await expect(selectVersion('1.0')).resolves.toBe(false);
      await loadVersions('flow-a');
    });

    expect(vi.mocked(fetchFlowVersion)).not.toHaveBeenCalled();
    expect(vi.mocked(fetchVersions)).not.toHaveBeenCalled();
  });

  it('honors an already-false caller ownership guard before version requests start', async () => {
    const { result } = renderHook(() => useVersionsHarness('flow-a'));

    await act(async () => {
      await result.current.loadFlowVersions('flow-a', { shouldApply: () => false });
      await expect(result.current.handleVersionSelect('1.0', {
        shouldApply: () => false,
      })).resolves.toBe(false);
    });

    expect(vi.mocked(fetchVersions)).not.toHaveBeenCalled();
    expect(vi.mocked(fetchFlowVersion)).not.toHaveBeenCalled();
  });

  it('does not start requests from callbacks captured by an old route', async () => {
    const { result, rerender } = renderHook(
      ({ flowId }) => useVersionsHarness(flowId),
      { initialProps: { flowId: 'flow-a' } },
    );
    const staleSelect = result.current.handleVersionSelect;
    const staleLoad = result.current.loadFlowVersions;
    rerender({ flowId: 'flow-b' });

    await act(async () => {
      await expect(staleSelect('1.0')).resolves.toBe(false);
      await staleLoad('flow-a');
    });

    expect(vi.mocked(fetchFlowVersion)).not.toHaveBeenCalled();
    expect(vi.mocked(fetchVersions)).not.toHaveBeenCalled();
  });
});
});

describe('useFlowPublication.test', () => {
type Deferred<T> = {
  promise: Promise<T>;
  resolve: (value: T) => void;
};

function deferred<T>(): Deferred<T> {
  let resolve!: (value: T) => void;
  const promise = new Promise<T>((resolvePromise) => {
    resolve = resolvePromise;
  });
  return { promise, resolve };
}

// Шпионы message вместо исходного testState (message настоящий — см. харнесс файла).
let messageError: MockInstance | undefined;
let messageErrorFrom: MockInstance | undefined;
let messageSuccess: MockInstance | undefined;

function buildDeps(overrides: Partial<UseFlowPublicationDeps> = {}): UseFlowPublicationDeps {
  const flowMeta = {
    flowId: 'demo-flow',
    title: 'Demo flow',
    startNodeId: 'start',
    failureNodeId: 'failure',
    codingAgent: 'codex',
    scope: 'organization',
  } as FlowMetadata;
  return {
    navigateAfterEdit: navigateState.navigate,
    onSaved: vi.fn(),
    flowId: 'demo-flow',
    isCreateMode: false,
    canManageCatalog: true,
    flowMeta,
    setFlowMeta: vi.fn(),
    flowVersion: '1.0',
    baseVersion: '1.0',
    setFlowVersion: vi.fn(),
    setBaseVersion: vi.fn(),
    resourceVersion: 3,
    setResourceVersion: vi.fn(),
    currentStatus: 'draft',
    setCurrentStatus: vi.fn(),
    buildFlowYaml: vi.fn(() => 'id: demo-flow\n'),
    setRawFlowYaml: vi.fn(),
    loadFlowVersions: vi.fn().mockResolvedValue(undefined),
    canDeleteDraft: true,
    ...overrides,
  };
}

describe('useFlowPublication save result ownership', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    // bare-семантика исходной фабрики '../api': файловою делегацию к реалу сбрасываем.
    vi.mocked(fetchVersions).mockReset().mockResolvedValue([]);
    vi.mocked(saveFlow).mockReset();
    vi.mocked(deleteDraft).mockReset();
    messageError = vi.spyOn(message, 'error').mockImplementation(() => {});
    messageErrorFrom = vi.spyOn(message, 'errorFrom').mockImplementation(() => {});
    messageSuccess = vi.spyOn(message, 'success').mockImplementation(() => {});
    vi.mocked(Modal.confirm).mockReset();
    vi.mocked(hasPublishedOrganizationConflict).mockReturnValue(false);
    vi.mocked(shouldCheckOrganizationConflictOnPublish).mockReturnValue(false);
    vi.mocked(Modal.confirm).mockImplementation(
      ((options: { onCancel?: () => void }) => {
        options.onCancel?.();
      }) as unknown as typeof Modal.confirm,
    );
  });

  it('does not start the write when ownership is lost during draft preflight', async () => {
    const preflight = deferred<Array<Record<string, unknown>>>();
    vi.mocked(fetchVersions).mockReturnValue(preflight.promise as unknown as Promise<FlowVersionApiEntry[]>);
    const deps = buildDeps({ resourceVersion: 0 });
    const { result } = renderHook(() => useFlowPublication(deps));
    let isCurrent = true;
    let completion!: Promise<boolean>;

    act(() => {
      completion = result.current.saveFlow({
        publish: false,
        shouldApplyResult: () => isCurrent,
      });
    });
    await waitFor(() => expect(vi.mocked(fetchVersions)).toHaveBeenCalledTimes(1));
    isCurrent = false;
    await act(async () => {
      preflight.resolve([]);
      await expect(completion).resolves.toBe(false);
    });

    expect(vi.mocked(saveFlow)).not.toHaveBeenCalled();
    expect(messageSuccess).not.toHaveBeenCalled();
  });

  it('does not start create-flow A after its logical id changes during preflight', async () => {
    const preflight = deferred<Array<Record<string, unknown>>>();
    vi.mocked(fetchVersions).mockReturnValue(preflight.promise as unknown as Promise<FlowVersionApiEntry[]>);
    const depsA = buildDeps({
      flowId: 'create',
      isCreateMode: true,
      flowMeta: { ...buildDeps().flowMeta, flowId: 'flow-a' },
      resourceVersion: 0,
    });
    const depsB = buildDeps({
      flowId: 'create',
      isCreateMode: true,
      flowMeta: { ...buildDeps().flowMeta, flowId: 'flow-b' },
      resourceVersion: 0,
    });
    const { result, rerender } = renderHook(
      ({ deps }) => useFlowPublication(deps),
      { initialProps: { deps: depsA } },
    );
    let completion!: Promise<boolean>;
    act(() => {
      completion = result.current.saveFlow({ publish: false });
    });
    await waitFor(() => expect(vi.mocked(fetchVersions)).toHaveBeenCalledWith('flow-a'));

    rerender({ deps: depsB });
    await act(async () => {
      preflight.resolve([]);
      await expect(completion).resolves.toBe(false);
    });

    expect(vi.mocked(saveFlow)).not.toHaveBeenCalled();
    expect(messageSuccess).not.toHaveBeenCalled();
    expect(navigateState.navigate).not.toHaveBeenCalled();
  });

  it('does not apply create-flow A response after its logical id changes to B', async () => {
    const response = deferred<Record<string, unknown>>();
    vi.mocked(saveFlow).mockReturnValue(response.promise);
    const depsA = buildDeps({
      flowId: 'create',
      isCreateMode: true,
      flowMeta: { ...buildDeps().flowMeta, flowId: 'flow-a' },
      resourceVersion: 0,
    });
    const depsB = buildDeps({
      flowId: 'create',
      isCreateMode: true,
      flowMeta: { ...buildDeps().flowMeta, flowId: 'flow-b' },
      resourceVersion: 0,
    });
    const { result, rerender } = renderHook(
      ({ deps }) => useFlowPublication(deps),
      { initialProps: { deps: depsA } },
    );
    let completion!: Promise<boolean>;
    act(() => {
      completion = result.current.saveFlow({ publish: false });
    });
    await waitFor(() => expect(vi.mocked(saveFlow)).toHaveBeenCalledWith(
      'flow-a', expect.objectContaining({ flow_id: 'flow-a' }),
    ));

    rerender({ deps: depsB });
    await act(async () => {
      response.resolve({ flow_id: 'flow-a', version: '1.0', status: 'draft', resource_version: 1 });
      await expect(completion).resolves.toBe(false);
    });

    expect(depsA.setFlowMeta).not.toHaveBeenCalled();
    expect(depsA.setFlowVersion).not.toHaveBeenCalled();
    expect(depsA.setBaseVersion).not.toHaveBeenCalled();
    expect(depsA.setCurrentStatus).not.toHaveBeenCalled();
    expect(depsA.setResourceVersion).not.toHaveBeenCalled();
    expect(depsA.setRawFlowYaml).not.toHaveBeenCalled();
    expect(messageSuccess).not.toHaveBeenCalled();
    expect(navigateState.navigate).not.toHaveBeenCalled();
  });

  it('does not open a replacement confirmation after its owner is invalidated', async () => {
    const preflight = deferred<Array<Record<string, unknown>>>();
    vi.mocked(shouldCheckOrganizationConflictOnPublish).mockReturnValue(true);
    vi.mocked(hasPublishedOrganizationConflict).mockReturnValue(true);
    vi.mocked(fetchVersions).mockReturnValue(preflight.promise as unknown as Promise<FlowVersionApiEntry[]>);
    const deps = buildDeps();
    const { result } = renderHook(() => useFlowPublication(deps));
    let isCurrent = true;
    let completion!: Promise<boolean>;

    act(() => {
      completion = result.current.saveFlow({
        publish: true,
        shouldApplyResult: () => isCurrent,
      });
    });
    await waitFor(() => expect(vi.mocked(fetchVersions)).toHaveBeenCalledTimes(1));
    isCurrent = false;
    await act(async () => {
      preflight.resolve([{ status: 'published' }]);
      await expect(completion).resolves.toBe(false);
    });

    expect(vi.mocked(Modal.confirm)).not.toHaveBeenCalled();
    expect(vi.mocked(saveFlow)).not.toHaveBeenCalled();
  });

  it('dismisses a pending replacement confirmation when ownership is lost', async () => {
    vi.mocked(shouldCheckOrganizationConflictOnPublish).mockReturnValue(true);
    vi.mocked(hasPublishedOrganizationConflict).mockReturnValue(true);
    vi.mocked(fetchVersions).mockResolvedValue([{ status: 'published' } as FlowVersionApiEntry]);
    const destroy = vi.fn();
    vi.mocked(Modal.confirm).mockReturnValue({ destroy, update: vi.fn() });
    const deps = buildDeps();
    const { result } = renderHook(() => useFlowPublication(deps));
    let isCurrent = true;
    let completion!: Promise<boolean>;

    act(() => {
      completion = result.current.saveFlow({
        publish: true,
        shouldApplyResult: () => isCurrent,
      });
    });
    await waitFor(() => expect(vi.mocked(Modal.confirm)).toHaveBeenCalledTimes(1));
    isCurrent = false;

    await waitFor(() => expect(destroy).toHaveBeenCalledTimes(1));
    await expect(completion).resolves.toBe(false);
    expect(vi.mocked(saveFlow)).not.toHaveBeenCalled();
  });

  it('does not apply a successful response after its editor context becomes stale', async () => {
    const response = deferred<{
      flow_id: string;
      version: string;
      status: string;
      resource_version: number;
    }>();
    vi.mocked(saveFlow).mockReturnValue(response.promise);
    const deps = buildDeps();
    const { result } = renderHook(() => useFlowPublication(deps));
    let isCurrent = true;
    const applyResultState = vi.fn((apply: () => void) => apply());
    let completion!: Promise<boolean>;

    act(() => {
      completion = result.current.saveFlow({
        publish: false,
        flowYamlOverride: 'id: demo-flow\ntitle: A\n',
        shouldApplyResult: () => isCurrent,
        applyResultState,
      });
    });
    await waitFor(() => expect(vi.mocked(saveFlow)).toHaveBeenCalledTimes(1));
    isCurrent = false;
    await act(async () => {
      response.resolve({
        flow_id: 'demo-flow',
        version: '1.0',
        status: 'draft',
        resource_version: 4,
      });
      await expect(completion).resolves.toBe(false);
    });

    expect(deps.setFlowMeta).not.toHaveBeenCalled();
    expect(deps.setFlowVersion).not.toHaveBeenCalled();
    expect(deps.setBaseVersion).not.toHaveBeenCalled();
    expect(deps.setResourceVersion).not.toHaveBeenCalled();
    expect(deps.setCurrentStatus).not.toHaveBeenCalled();
    expect(deps.setRawFlowYaml).not.toHaveBeenCalled();
    expect(applyResultState).not.toHaveBeenCalled();
    expect(deps.loadFlowVersions).not.toHaveBeenCalled();
    expect(messageSuccess).not.toHaveBeenCalled();
    expect(navigateState.navigate).not.toHaveBeenCalled();
  });

  it('keeps successful create-mode result application and canonical navigation', async () => {
    vi.mocked(saveFlow).mockResolvedValue({
      flow_id: 'created-flow',
      version: '0.1',
      status: 'draft',
      resource_version: 1,
    });
    const deps = buildDeps({
      flowId: 'create',
      isCreateMode: true,
      flowMeta: {
        ...buildDeps().flowMeta,
        flowId: 'created-flow',
      },
      resourceVersion: 0,
    });
    const { result } = renderHook(() => useFlowPublication(deps));

    await act(async () => {
      await expect(result.current.saveFlow({
        publish: false,
        flowYamlOverride: 'id: created-flow\n',
        shouldApplyResult: () => true,
      })).resolves.toBe(true);
    });

    expect(deps.setFlowMeta).toHaveBeenCalledTimes(1);
    expect(deps.setRawFlowYaml).toHaveBeenCalledWith('id: created-flow\n');
    expect(messageSuccess).toHaveBeenCalledTimes(1);
    expect(deps.loadFlowVersions).toHaveBeenCalledWith('created-flow', {
      shouldApply: expect.any(Function),
    });
    expect(navigateState.navigate).toHaveBeenCalledWith('/flows/created-flow', { replace: true });
  });

  it('commits concurrency state without overwriting or finalizing a newer local draft', async () => {
    vi.mocked(saveFlow).mockResolvedValue({
      flow_id: 'demo-flow',
      title: 'Saved v1',
      version: '1.1',
      status: 'draft',
      resource_version: 4,
    });
    const deps = buildDeps();
    const applyResultState = vi.fn((apply: () => void) => apply());
    const { result } = renderHook(() => useFlowPublication(deps));

    await act(async () => {
      await expect(result.current.saveFlow({
        publish: false,
        flowYamlOverride: 'id: demo-flow\ntitle: Saved v1\n',
        shouldApplyResult: () => true,
        shouldFinalizeResult: () => false,
        applyResultState,
      })).resolves.toBe(true);
    });

    expect(applyResultState).toHaveBeenCalledTimes(1);
    expect(deps.setResourceVersion).toHaveBeenCalledWith(4);
    expect(deps.setFlowVersion).toHaveBeenCalledWith('1.1');
    expect(deps.setBaseVersion).toHaveBeenCalledWith('1.1');
    expect(deps.setCurrentStatus).toHaveBeenCalledWith('draft');
    expect(deps.setRawFlowYaml).not.toHaveBeenCalled();
    expect(deps.onSaved).toHaveBeenCalledWith('id: demo-flow\ntitle: Saved v1\n',
      expect.objectContaining({ title: 'Saved v1' }), '1.1');
    expect(deps.setFlowMeta).not.toHaveBeenCalled();
    expect(messageSuccess).not.toHaveBeenCalled();
    expect(deps.loadFlowVersions).not.toHaveBeenCalled();
    expect(navigateState.navigate).not.toHaveBeenCalled();
  });

  it('does not let a stale publish completion close a dialog opened by the next route', async () => {
    const response = deferred<Record<string, unknown>>();
    vi.mocked(saveFlow).mockReturnValue(response.promise);
    const depsA = buildDeps();
    const depsB = buildDeps({
      flowId: 'flow-b',
      flowMeta: { ...buildDeps().flowMeta, flowId: 'flow-b' },
    });
    const { result, rerender } = renderHook(
      ({ deps }) => useFlowPublication(deps),
      { initialProps: { deps: depsA } },
    );
    act(() => result.current.setPublishDialogOpen(true));
    let completion!: Promise<void>;
    act(() => {
      completion = result.current.confirmPublish();
    });
    await waitFor(() => expect(vi.mocked(saveFlow)).toHaveBeenCalledTimes(1));

    rerender({ deps: depsB });
    act(() => result.current.setPublishDialogOpen(true));
    await act(async () => {
      response.resolve({
        flow_id: 'demo-flow', version: '1.1', status: 'draft', resource_version: 4,
      });
      await completion;
    });

    expect(result.current.publishDialogOpen).toBe(true);
    expect(messageSuccess).not.toHaveBeenCalled();
    expect(navigateState.navigate).not.toHaveBeenCalled();
  });

  it('does not delete or finalize a draft confirmation after its route owner changes', async () => {
    const deletion = deferred<void>();
    vi.mocked(deleteDraft).mockReturnValue(deletion.promise);
    let confirmOptions: { onOk?: () => Promise<void> } | undefined;
    vi.mocked(Modal.confirm).mockImplementation(
      ((options: { onOk?: () => Promise<void> }) => {
        confirmOptions = options;
        return { destroy: vi.fn(), update: vi.fn() };
      }) as unknown as typeof Modal.confirm,
    );
    const depsA = buildDeps();
    const depsB = buildDeps({
      flowId: 'flow-b',
      flowMeta: { ...buildDeps().flowMeta, flowId: 'flow-b' },
    });
    const { result, rerender } = renderHook(
      ({ deps }) => useFlowPublication(deps),
      { initialProps: { deps: depsA } },
    );

    act(() => {
      void result.current.deleteCurrentDraft();
    });
    expect(confirmOptions).toBeDefined();
    let completion!: Promise<void>;
    act(() => {
      completion = confirmOptions?.onOk?.() ?? Promise.resolve();
    });
    await waitFor(() => expect(vi.mocked(deleteDraft)).toHaveBeenCalledTimes(1));
    rerender({ deps: depsB });

    await act(async () => {
      deletion.resolve();
      await completion;
    });
    expect(messageSuccess).not.toHaveBeenCalled();
    expect(messageError).not.toHaveBeenCalled();
    expect(navigateState.navigate).not.toHaveBeenCalled();
  });

  it('does not start deletion when a pending confirmation belongs to an old route', async () => {
    let confirmOptions: { onOk?: () => Promise<void> } | undefined;
    vi.mocked(Modal.confirm).mockImplementation(
      ((options: { onOk?: () => Promise<void> }) => {
        confirmOptions = options;
        return { destroy: vi.fn(), update: vi.fn() };
      }) as unknown as typeof Modal.confirm,
    );
    const depsA = buildDeps();
    const depsB = buildDeps({
      flowId: 'flow-b',
      flowMeta: { ...buildDeps().flowMeta, flowId: 'flow-b' },
    });
    const { result, rerender } = renderHook(
      ({ deps }) => useFlowPublication(deps),
      { initialProps: { deps: depsA } },
    );

    act(() => {
      void result.current.deleteCurrentDraft();
    });
    rerender({ deps: depsB });
    await act(async () => {
      await confirmOptions?.onOk?.();
    });

    expect(vi.mocked(deleteDraft)).not.toHaveBeenCalled();
    expect(navigateState.navigate).not.toHaveBeenCalled();
  });

  it('invalidates a pending publish when its dialog is cancelled', async () => {
    const response = deferred<Record<string, unknown>>();
    vi.mocked(saveFlow).mockReturnValue(response.promise);
    const deps = buildDeps();
    const { result } = renderHook(() => useFlowPublication(deps));
    act(() => result.current.setPublishDialogOpen(true));
    let completion!: Promise<void>;
    act(() => {
      completion = result.current.confirmPublish();
    });
    await waitFor(() => expect(vi.mocked(saveFlow)).toHaveBeenCalledTimes(1));

    act(() => result.current.setPublishDialogOpen(false));
    await act(async () => {
      response.resolve({
        flow_id: 'demo-flow', version: '1.1', status: 'draft', resource_version: 4,
      });
      await completion;
    });

    expect(result.current.publishDialogOpen).toBe(false);
    expect(messageSuccess).not.toHaveBeenCalled();
    expect(deps.setFlowMeta).not.toHaveBeenCalled();
    expect(navigateState.navigate).not.toHaveBeenCalled();
  });

  it('closes route-owned publication and deletion dialogs on route change', async () => {
    const destroy = vi.fn();
    vi.mocked(Modal.confirm).mockReturnValue({ destroy, update: vi.fn() });
    const depsA = buildDeps();
    const depsB = buildDeps({
      flowId: 'flow-b',
      flowMeta: { ...buildDeps().flowMeta, flowId: 'flow-b' },
    });
    const { result, rerender } = renderHook(
      ({ deps }) => useFlowPublication(deps),
      { initialProps: { deps: depsA } },
    );
    act(() => {
      result.current.setPublishDialogOpen(true);
      void result.current.deleteCurrentDraft();
    });
    expect(result.current.publishDialogOpen).toBe(true);

    rerender({ deps: depsB });

    expect(result.current.publishDialogOpen).toBe(false);
    expect(destroy).toHaveBeenCalledTimes(1);
  });

  it('applies explicit empty save concurrency fields instead of reviving previous values', async () => {
    vi.mocked(saveFlow).mockResolvedValue({
      flow_id: 'demo-flow',
      version: '',
      status: '',
      resource_version: 0,
    });
    const deps = buildDeps({ flowVersion: '1.0', baseVersion: '1.0', currentStatus: 'draft', resourceVersion: 3 });
    const { result } = renderHook(() => useFlowPublication(deps));

    await act(async () => {
      await expect(result.current.saveFlow({ publish: false })).resolves.toBe(true);
    });

    expect(deps.setFlowVersion).toHaveBeenCalledWith('');
    expect(deps.setBaseVersion).toHaveBeenCalledWith('');
    expect(deps.setCurrentStatus).toHaveBeenCalledWith('');
    expect(deps.setResourceVersion).toHaveBeenCalledWith(0);
  });

  it('preserves save concurrency fields omitted by a partial response', async () => {
    vi.mocked(saveFlow).mockResolvedValue({ flow_id: 'demo-flow' });
    const deps = buildDeps({ flowVersion: '1.0', baseVersion: '1.0', currentStatus: 'draft', resourceVersion: 3 });
    const { result } = renderHook(() => useFlowPublication(deps));

    await act(async () => {
      await expect(result.current.saveFlow({ publish: false })).resolves.toBe(true);
    });

    expect(deps.setFlowVersion).toHaveBeenCalledWith('1.0');
    expect(deps.setBaseVersion).toHaveBeenCalledWith('1.0');
    expect(deps.setCurrentStatus).toHaveBeenCalledWith('draft');
    expect(deps.setResourceVersion).toHaveBeenCalledWith(3);
  });

  it('destroys an older delete confirmation before opening its replacement', async () => {
    const firstDestroy = vi.fn();
    const secondDestroy = vi.fn();
    vi.mocked(Modal.confirm)
      .mockReturnValueOnce({ destroy: firstDestroy, update: vi.fn() })
      .mockReturnValueOnce({ destroy: secondDestroy, update: vi.fn() });
    const { result } = renderHook(() => useFlowPublication(buildDeps()));

    act(() => {
      void result.current.deleteCurrentDraft();
      void result.current.deleteCurrentDraft();
    });

    expect(firstDestroy).toHaveBeenCalledTimes(1);
    expect(secondDestroy).not.toHaveBeenCalled();
  });
});

describe('flow server validation before save', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    vi.mocked(fetchVersions).mockReset();
    vi.mocked(saveFlow).mockReset();
    vi.mocked(shouldCheckOrganizationConflictOnPublish).mockReturnValue(false);
  });
  it.each([false, true])('prevents draft mutation and publishing after invalid validation (publish=%s)', async publish => {
    const deps = buildDeps({ validateBeforeSave: vi.fn().mockResolvedValue(false) });
    const { result } = renderHook(() => useFlowPublication(deps));
    await act(async () => { expect(await result.current.saveFlow({ publish })).toBe(false); });
    expect(deps.validateBeforeSave).toHaveBeenCalledWith('id: demo-flow\n');
    expect(vi.mocked(saveFlow)).not.toHaveBeenCalled();
    expect(deps.setRawFlowYaml).not.toHaveBeenCalled();
  });
  it('does not write after ownership changes while server validation is pending', async () => {
    const pending = deferred<boolean>();
    const deps = buildDeps({ validateBeforeSave: vi.fn().mockReturnValue(pending.promise) });
    const { result } = renderHook(() => useFlowPublication(deps));
    let owns = true;
    let completion!: Promise<boolean>;
    act(() => { completion = result.current.saveFlow({ publish: false, shouldApplyResult: () => owns }); });
    owns = false;
    await act(async () => { pending.resolve(true); expect(await completion).toBe(false); });
    expect(vi.mocked(saveFlow)).not.toHaveBeenCalled();
  });
  it.each(['permission', 'actor', 'session'])('blocks a pending validated save after %s changes, even if restored', async change => {
    const pending = deferred<boolean>();
    const initial = buildDeps({ editorOwner: 'actor-a:session-a:flow-a', validateBeforeSave: vi.fn().mockReturnValue(pending.promise) });
    const { result, rerender } = renderHook(deps => useFlowPublication(deps), { initialProps: initial });
    let completion!: Promise<boolean>;
    act(() => { completion = result.current.saveFlow({ publish: false }); });
    await waitFor(() => expect(initial.validateBeforeSave).toHaveBeenCalled());
    rerender({ ...initial, canManageCatalog: change !== 'permission', editorOwner: change === 'permission' ? initial.editorOwner : `other-${change}:flow-a` });
    rerender(initial);
    await act(async () => { pending.resolve(true); expect(await completion).toBe(false); });
    expect(vi.mocked(saveFlow)).not.toHaveBeenCalled();
    expect(initial.setRawFlowYaml).not.toHaveBeenCalled();
  });
});
  afterEach(() => {
    messageError?.mockRestore();
    messageErrorFrom?.mockRestore();
    messageSuccess?.mockRestore();
  });
});

describe('useFlowEditProposal.test', () => {
const decideSpy = vi.mocked(decideAssistantProposal);
let warnSpy: MockInstance | undefined;
let errorSpy: MockInstance | undefined;

// The editor's yaml is stateful: buildFlowYaml must reflect what importFlowYaml
// last applied, so a wrongly snapshotted baseline is observable in the restore.
function fakeEditor(flowId: string, rawFlowYaml = ''): UseFlowEditorResult {
  let yaml = 'pre-yaml';
  return {
    flowMeta: { flowId },
    canManageCatalog: true,
    isEditing: true,
    currentStatus: 'published',
    latestPublishedVersion: '1.0',
    rawFlowYaml,
    buildFlowYaml: () => yaml,
    importFlowYaml: vi.fn((value: string) => {
      yaml = value;
      return true;
    }),
    cancelEdit: vi.fn(async () => true),
    beginEditDraft: vi.fn(async () => undefined),
    startDraftFromPublished: vi.fn(),
    setIsEditing: vi.fn(),
  } as unknown as UseFlowEditorResult;
}

let seq = 0;

function proposal(flowId: string, status: AssistantProposal['status'] = 'PENDING'): AssistantProposal {
  seq += 1;
  return {
    id: `p-${flowId}-${seq}`,
    conversationId: 'conv-1',
    type: 'flow_edit',
    title: `Edit ${flowId}`,
    description: null,
    payload: { flowId, yaml: `nodes-${flowId}` },
    status,
    createdAt: `2026-08-14T10:${String(seq).padStart(2, '0')}:00Z`,
  };
}

describe('useFlowEditProposal (F13: per-open-flow selection)', () => {
  beforeEach(() => {
    resetAssistantProposals();
    decideSpy.mockClear();
    // Шпионы создаются на каждый тест (в слитом файле message.error делят несколько стендов).
    warnSpy = vi.spyOn(message, 'warning');
    errorSpy = vi.spyOn(message, 'error');
    seq = 0;
  });

  afterEach(() => {
    warnSpy?.mockRestore();
    errorSpy?.mockRestore();
  });

  it('previews the PENDING proposal of the open flow even when a newer one targets another flow', async () => {
    const a = proposal('flow-a');
    const b = proposal('flow-b');
    upsertAssistantProposal(a);
    upsertAssistantProposal(b);
    const editor = fakeEditor('flow-a');

    const { result } = renderHook(() => useFlowEditProposal(editor, 'flow-a'));

    await waitFor(() => expect(editor.importFlowYaml).toHaveBeenCalledWith('nodes-flow-a'));
    expect(editor.importFlowYaml).not.toHaveBeenCalledWith('nodes-flow-b');
    expect(result.current.open).toBe(true);
    expect(result.current.title).toBe('Edit flow-a');
  });

  it('keeps the flow-a banner when flow-b arrives and discards the draft when flow-a is declined cross-surface', async () => {
    const a = proposal('flow-a');
    upsertAssistantProposal(a);
    const editor = fakeEditor('flow-a');
    const { result } = renderHook(() => useFlowEditProposal(editor, 'flow-a'));
    await waitFor(() => expect(editor.importFlowYaml).toHaveBeenCalledWith('nodes-flow-a'));

    act(() => {
      upsertAssistantProposal(proposal('flow-b'));
    });
    expect(result.current.open).toBe(true);
    expect(result.current.title).toBe('Edit flow-a');
    expect(editor.importFlowYaml).not.toHaveBeenCalledWith('nodes-flow-b');

    act(() => {
      upsertAssistantProposal({ ...a, status: 'DECLINED' });
    });
    await waitFor(() => expect(editor.importFlowYaml).toHaveBeenCalledWith('pre-yaml', { silent: true }));
    expect(result.current.open).toBe(false);
  });

  // Regression: the tab was hidden (no stream) while the proposal was declined in
  // another tab. On return the subscription finds it gone from the PENDING list;
  // the record must take its DECLINED status — the same as if the frame had arrived —
  // so the editor reverts the preview. Dropping it left the declined edit in the editor.
  it('reverts the preview when the proposal was declined elsewhere while the tab held no stream', async () => {
    const a = proposal('flow-a');
    upsertAssistantProposal(a);
    const editor = fakeEditor('flow-a');
    vi.mocked(apiRequest).mockImplementation((async (path: string) => {
      if (path === '/assistant/proposals/pending') return [];
      if (path.startsWith('/assistant/proposals?conversationId=')) {
        return [{ id: a.id, conversation_id: a.conversationId, type: 'flow_edit', title: a.title, status: 'DECLINED', created_at: a.createdAt }];
      }
      return [];
    }) as never);
    vi.stubGlobal('fetch', vi.fn(async () => new Response(': connected\n\n', { headers: { 'content-type': 'text/event-stream' } })));
    renderHook(() => useFlowEditProposal(editor, 'flow-a'));
    await waitFor(() => expect(editor.importFlowYaml).toHaveBeenCalledWith('nodes-flow-a'));

    renderHook(() => useAssistantProposalEvents());

    await waitFor(() => expect(editor.importFlowYaml).toHaveBeenCalledWith('pre-yaml', { silent: true }));
    expect(getAssistantProposals().map((p) => p.id)).not.toContain(a.id);
  });

  it('shows no banner for a flow without proposals', () => {
    upsertAssistantProposal(proposal('flow-b'));
    const editor = fakeEditor('flow-a');

    const { result } = renderHook(() => useFlowEditProposal(editor, 'flow-a'));

    expect(result.current.open).toBe(false);
    expect(editor.importFlowYaml).not.toHaveBeenCalled();
  });

  it("create screen previews a flowId 'new' proposal (the agent has no uuid yet)", async () => {
    upsertAssistantProposal(proposal('new'));
    const editor = fakeEditor('');

    const { result } = renderHook(() => useFlowEditProposal(editor, 'create', true));

    await waitFor(() => expect(editor.importFlowYaml).toHaveBeenCalledWith('nodes-new'));
    expect(result.current.open).toBe(true);
    expect(result.current.title).toBe('Edit new');
  });

  it("create screen ignores proposals targeting other flows despite flowId 'new' absence", () => {
    upsertAssistantProposal(proposal('flow-a'));
    const editor = fakeEditor('');

    const { result } = renderHook(() => useFlowEditProposal(editor, 'create', true));

    expect(result.current.open).toBe(false);
    expect(editor.importFlowYaml).not.toHaveBeenCalled();
  });

  it('R5: keeps the user baseline when a second same-flow proposal replaces the first preview', async () => {
    upsertAssistantProposal(proposal('flow-a'));
    const editor = fakeEditor('flow-a');
    const { result } = renderHook(() => useFlowEditProposal(editor, 'flow-a'));
    await waitFor(() => expect(editor.importFlowYaml).toHaveBeenCalledWith('nodes-flow-a'));

    const second = {
      ...proposal('flow-a'),
      payload: { flowId: 'flow-a', yaml: 'nodes-flow-a-2' },
    };
    act(() => {
      upsertAssistantProposal(second);
    });
    await waitFor(() => expect(editor.importFlowYaml).toHaveBeenCalledWith('nodes-flow-a-2'));
    expect(result.current.open).toBe(true);

    act(() => {
      upsertAssistantProposal({ ...second, status: 'DECLINED' });
    });
    await waitFor(() => expect(editor.importFlowYaml).toHaveBeenCalledWith('pre-yaml', { silent: true }));
    expect(editor.importFlowYaml).not.toHaveBeenCalledWith('nodes-flow-a', { silent: true });
  });

  it('decline on the banner restores the pre-proposal baseline (one step back)', async () => {
    upsertAssistantProposal(proposal('flow-a'));
    const editor = fakeEditor('flow-a');
    const { result } = renderHook(() => useFlowEditProposal(editor, 'flow-a'));
    await waitFor(() => expect(result.current.canAccept).toBe(true));

    act(() => {
      result.current.decline();
    });

    await waitFor(() => expect(decideSpy).toHaveBeenCalledWith('p-flow-a-1', 'decline'));
    expect(editor.importFlowYaml).toHaveBeenCalledWith('pre-yaml', { silent: true });
    expect(result.current.open).toBe(false);
  });

  it('decline exits editing entirely when the preview flipped the editor into edit mode', async () => {
    upsertAssistantProposal(proposal('flow-a'));
    const editor = fakeEditor('flow-a');
    (editor as { isEditing: boolean }).isEditing = false;
    const { result } = renderHook(() => useFlowEditProposal(editor, 'flow-a'));
    await waitFor(() => expect(editor.startDraftFromPublished).toHaveBeenCalled());
    await waitFor(() => expect(result.current.canAccept).toBe(true));

    act(() => {
      result.current.decline();
    });

    await waitFor(() => expect(editor.cancelEdit).toHaveBeenCalled());
    expect(editor.importFlowYaml).not.toHaveBeenCalledWith('pre-yaml', { silent: true });
  });

  it('R6: accept is a no-op until a preview import succeeded', async () => {
    upsertAssistantProposal(proposal('flow-a'));
    const editor = fakeEditor('flow-a');
    vi.mocked(editor.importFlowYaml).mockReturnValueOnce(false);
    const { result } = renderHook(() => useFlowEditProposal(editor, 'flow-a'));

    await waitFor(() => expect(editor.importFlowYaml).toHaveBeenCalled());
    expect(result.current.open).toBe(false);
    expect(result.current.canAccept).toBe(false);
    act(() => {
      result.current.accept();
    });
    expect(decideSpy).not.toHaveBeenCalled();

    act(() => {
      upsertAssistantProposal({
        ...proposal('flow-a'),
        payload: { flowId: 'flow-a', yaml: 'nodes-flow-a-2' },
      });
    });
    await waitFor(() => expect(result.current.canAccept).toBe(true));
    act(() => {
      result.current.accept();
    });
    await waitFor(() => expect(decideSpy).toHaveBeenCalledWith('p-flow-a-2', 'accept'));
  });

  it('previews a line-delta proposal against the live draft', async () => {
    const delta = {
      ...proposal('flow-a'),
      payload: { flowId: 'flow-a', delta: { startLine: 1, endLine: 1, content: 'post-yaml', baseLineCount: 1 } },
    };
    upsertAssistantProposal(delta);
    const editor = fakeEditor('flow-a');
    const { result } = renderHook(() => useFlowEditProposal(editor, 'flow-a'));

    await waitFor(() => expect(editor.importFlowYaml).toHaveBeenCalledWith('post-yaml'));
    expect(result.current.canAccept).toBe(true);
  });

  it('refuses a stale delta (base line count mismatch) without touching the editor', async () => {
    const stale = {
      ...proposal('flow-a'),
      payload: { flowId: 'flow-a', delta: { startLine: 4, content: 'x: 1', baseLineCount: 9 } },
    };
    upsertAssistantProposal(stale);
    const editor = fakeEditor('flow-a');
    const { result } = renderHook(() => useFlowEditProposal(editor, 'flow-a'));

    await waitFor(() => expect(warnSpy).toHaveBeenCalledTimes(1));
    expect(result.current.open).toBe(false);
    expect(editor.importFlowYaml).not.toHaveBeenCalled();
    expect(editor.startDraftFromPublished).not.toHaveBeenCalled();
    expect(result.current.canAccept).toBe(false);
  });

  it('applies a delta against the canonical serialization (currentYaml) even in view mode, ignoring rawFlowYaml', async () => {
    const delta = {
      ...proposal('flow-a'),
      payload: { flowId: 'flow-a', delta: { startLine: 1, endLine: 1, content: 'edited', baseLineCount: 1 } },
    };
    upsertAssistantProposal(delta);
    const editor = fakeEditor('flow-a', 'saved-yaml\nwith\nfive\nlines\nhere');
    (editor as { isEditing: boolean }).isEditing = false;

    renderHook(() => useFlowEditProposal(editor, 'flow-a'));

    // Base is buildFlowYaml() ('pre-yaml', 1 line) — the text FLOW_UNSAVED publishes —
    // NOT the 5-line stored rawFlowYaml (which would fail the baseLineCount guard).
    await waitFor(() => expect(editor.importFlowYaml).toHaveBeenCalledWith('edited'));
  });

  it('declining a refused delta leaves the editor untouched (nothing was applied)', async () => {
    const stale = {
      ...proposal('flow-a'),
      payload: { flowId: 'flow-a', delta: { startLine: 4, content: 'x: 1', baseLineCount: 9 } },
    };
    upsertAssistantProposal(stale);
    const editor = fakeEditor('flow-a');
    (editor as { isEditing: boolean }).isEditing = false;
    const { result } = renderHook(() => useFlowEditProposal(editor, 'flow-a'));
    await waitFor(() => expect(warnSpy).toHaveBeenCalledTimes(1));
    expect(result.current.open).toBe(false);
    expect(editor.importFlowYaml).not.toHaveBeenCalled();

    act(() => {
      result.current.decline();
    });

    await waitFor(() => expect(decideSpy).toHaveBeenCalledWith('p-flow-a-1', 'decline'));
    expect(editor.importFlowYaml).not.toHaveBeenCalled();
    expect(result.current.open).toBe(false);
  });

  it('warns about a refused delta once, not on every proposals-store emission', async () => {
    const stale = {
      ...proposal('flow-a'),
      payload: { flowId: 'flow-a', delta: { startLine: 4, content: 'x: 1', baseLineCount: 9 } },
    };
    upsertAssistantProposal(stale);
    const editor = fakeEditor('flow-a');
    renderHook(() => useFlowEditProposal(editor, 'flow-a'));

    await waitFor(() => expect(warnSpy).toHaveBeenCalledTimes(1));
    act(() => {
      upsertAssistantProposal(proposal('flow-b'));
    });
    await new Promise((resolve) => setTimeout(resolve, 20));
    expect(warnSpy).toHaveBeenCalledTimes(1);
  });

  it('shows the apply-failure error once, not on every proposals-store emission', async () => {
    upsertAssistantProposal(proposal('flow-a'));
    const editor = fakeEditor('flow-a');
    editor.importFlowYaml = vi.fn(() => false);
    renderHook(() => useFlowEditProposal(editor, 'flow-a'));

    await waitFor(() => expect(errorSpy).toHaveBeenCalledTimes(1));
    act(() => {
      upsertAssistantProposal(proposal('flow-b'));
    });
    await new Promise((resolve) => setTimeout(resolve, 20));
    expect(errorSpy).toHaveBeenCalledTimes(1);
  });

  it('chat-card accept ends the chain: a follow-up proposal snapshots the accepted draft as baseline', async () => {
    const a = proposal('flow-a');
    upsertAssistantProposal(a);
    const editor = fakeEditor('flow-a');
    const { result } = renderHook(() => useFlowEditProposal(editor, 'flow-a'));
    await waitFor(() => expect(result.current.canAccept).toBe(true));

    act(() => {
      upsertAssistantProposal({ ...a, status: 'ACCEPTED' });
    });

    const b = { ...proposal('flow-a'), payload: { flowId: 'flow-a', yaml: 'nodes-flow-a-2' } };
    act(() => {
      upsertAssistantProposal(b);
    });
    await waitFor(() => expect(editor.importFlowYaml).toHaveBeenCalledWith('nodes-flow-a-2'));

    act(() => {
      upsertAssistantProposal({ ...b, status: 'DECLINED' });
    });
    await waitFor(() => expect(editor.importFlowYaml).toHaveBeenCalledWith('nodes-flow-a', { silent: true }));
    expect(editor.importFlowYaml).not.toHaveBeenCalledWith('pre-yaml', { silent: true });
  });

  it('does not import the preview when the proposal is declined cross-tab while edit-mode entry is awaited', async () => {
    let resolveEntry!: () => void;
    const entry = new Promise<void>((resolve) => { resolveEntry = resolve; });
    const a = proposal('flow-a');
    upsertAssistantProposal(a);
    const editor = fakeEditor('flow-a');
    (editor as { isEditing: boolean }).isEditing = false;
    (editor as { currentStatus: string }).currentStatus = 'draft';
    editor.beginEditDraft = vi.fn(() => entry);
    const { result } = renderHook(() => useFlowEditProposal(editor, 'flow-a'));

    await waitFor(() => expect(editor.beginEditDraft).toHaveBeenCalled());
    expect(editor.importFlowYaml).not.toHaveBeenCalled();
    act(() => {
      upsertAssistantProposal({ ...a, status: 'DECLINED' });
    });
    await act(async () => {
      resolveEntry();
    });
    expect(editor.importFlowYaml).not.toHaveBeenCalled();
    expect(result.current.open).toBe(false);
  });

  it('view-mode entry waits for the draft reload before importing the preview', async () => {
    let resolveEntry!: () => void;
    const entry = new Promise<void>((resolve) => { resolveEntry = resolve; });
    upsertAssistantProposal(proposal('flow-a'));
    const editor = fakeEditor('flow-a');
    (editor as { isEditing: boolean }).isEditing = false;
    editor.startDraftFromPublished = vi.fn(() => entry);
    renderHook(() => useFlowEditProposal(editor, 'flow-a'));

    await waitFor(() => expect(editor.startDraftFromPublished).toHaveBeenCalled());
    expect(editor.importFlowYaml).not.toHaveBeenCalled();
    await act(async () => {
      resolveEntry();
    });
    await waitFor(() => expect(editor.importFlowYaml).toHaveBeenCalledWith('nodes-flow-a'));
  });

  it("create screen decline restores the pre-proposal snapshot via a silent import", async () => {
    const p = proposal('new');
    upsertAssistantProposal(p);
    const editor = fakeEditor('');
    const { result } = renderHook(() => useFlowEditProposal(editor, 'create', true));
    await waitFor(() => expect(result.current.canAccept).toBe(true));

    act(() => {
      result.current.decline();
    });

    await waitFor(() => expect(decideSpy).toHaveBeenCalledWith(p.id, 'decline'));
    expect(editor.importFlowYaml).toHaveBeenCalledWith('pre-yaml', { silent: true });
    expect(result.current.open).toBe(false);
  });
});
});

describe('useFlowNodes.test', () => {
const flowMeta = { flowId: 'layout-test-flow', startNodeId: 'start' } as FlowMetadata;

// message.error → vi.fn на весь стенд (как в исходной фабрике мока '@shared/index').
const layoutError = vi.spyOn(message, 'error').mockImplementation(() => {});

type Deferred<T> = {
  promise: Promise<T>;
  resolve: (value: T) => void;
  reject: (reason?: unknown) => void;
};

function deferred<T>(): Deferred<T> {
  let resolve!: (value: T) => void;
  let reject!: (reason?: unknown) => void;
  const promise = new Promise<T>((resolvePromise, rejectPromise) => {
    resolve = resolvePromise;
    reject = rejectPromise;
  });
  return { promise, resolve, reject };
}

function buildNodes(direction: EdgeDirection = 'TB'): FlowGraphNode[] {
  return [
    {
      id: 'start', type: 'flowNode', position: { x: 0, y: 0 },
      data: { id: 'start', title: 'Start', nodeKind: 'ai', edgeDirection: direction, onSuccess: 'done' },
    },
    {
      id: 'done', type: 'flowNode', position: { x: 0, y: 164 },
      data: { id: 'done', title: 'Done', nodeKind: 'terminal', edgeDirection: direction, runStatus: 'running' },
    },
  ];
}

function buildMetadataRoutingNodes(): FlowGraphNode[] {
  return [
    {
      id: 'A', type: 'flowNode', position: { x: 0, y: 0 },
      data: {
        id: 'A', nodeKind: 'ai', edgeDirection: 'TB', onSuccess: 'B',
        customHandlers: [{ name: 'on_proceed', transition: 'C', maxLoopCount: null, sessionPolicy: '' }],
      },
    },
    {
      id: 'B', type: 'flowNode', position: { x: 0, y: 164 },
      data: {
        id: 'B', nodeKind: 'ai', edgeDirection: 'TB',
        customHandlers: [{ name: 'on_inline', transition: 'C', maxLoopCount: null, sessionPolicy: '' }],
        transitionMetadata: { on_inline: { layoutKind: 'secondary' } },
      },
    },
    {
      id: 'C', type: 'flowNode', position: { x: 450, y: 164 },
      data: { id: 'C', nodeKind: 'terminal', edgeDirection: 'TB' },
    },
  ];
}

function layoutResult(nodes: FlowGraphNode[], direction: EdgeDirection, offset: number) {
  return {
    nodes: nodes.map((node, index) => ({
      ...node,
      position: { x: offset + index * 450, y: offset + index * 120 },
      data: { ...node.data, edgeDirection: direction },
    })),
    edges: [],
  };
}

function layoutResultWithForwardGeometry(nodes: FlowGraphNode[], direction: EdgeDirection, offset: number) {
  return {
    ...layoutResult(nodes, direction, offset),
    edges: [{
      id: '["start","done","on_success","main",0]',
      source: 'start',
      target: 'done',
      data: {
        layoutKind: 'forward' as const,
        geometry: { points: [{ x: 170, y: 124 }, { x: 170, y: 140 }] },
      },
    }],
  };
}

function useLayoutHarness(initialReadOnly = true) {
  const [graphDirection, setGraphDirection] = useState<EdgeDirection>('TB');
  const [isReadOnly, setIsReadOnly] = useState(initialReadOnly);
  const flowNodes = useFlowNodes({
    isReadOnly,
    isCreateMode: false,
    flowMeta,
    setFlowMeta: vi.fn(),
    graphDirection,
    setGraphDirection,
  });
  return { ...flowNodes, graphDirection, setGraphDirection, isReadOnly, setIsReadOnly };
}

type LayoutHarnessResult = ReturnType<typeof useLayoutHarness>;

const ConcurrentHookHarness = memo(function ConcurrentHookHarness({
  isReadOnly,
  onCommit,
}: {
  isReadOnly: boolean;
  onCommit: (result: LayoutHarnessResult) => void;
}): JSX.Element | null {
  const flowNodes = useFlowNodes({
    isReadOnly,
    isCreateMode: false,
    flowMeta,
    setFlowMeta: vi.fn(),
    graphDirection: 'TB',
    setGraphDirection: vi.fn(),
  });
  const result = {
    ...flowNodes,
    graphDirection: 'TB' as const,
    setGraphDirection: vi.fn(),
    isReadOnly,
    setIsReadOnly: vi.fn(),
  };
  useLayoutEffect(() => onCommit(result));
  return null;
});

interface ConcurrentHookControls {
  setReadOnly?: Dispatch<SetStateAction<boolean>>;
  bump?: () => void;
}

function ConcurrentHookOwner({
  controls,
  blocker,
  onSuspend,
  onCommit,
}: {
  controls: ConcurrentHookControls;
  blocker: Promise<void>;
  onSuspend: () => void;
  onCommit: (result: LayoutHarnessResult) => void;
}): JSX.Element {
  const [isReadOnly, setReadOnly] = useState(true);
  const [revision, setRevision] = useState(0);
  useLayoutEffect(() => {
    controls.setReadOnly = setReadOnly;
    controls.bump = () => setRevision((value) => value + 1);
  }, [controls]);
  return (
    <>
      <ConcurrentHookHarness isReadOnly={isReadOnly} onCommit={onCommit} />
      <span>{revision}</span>
      {!isReadOnly ? <AbandonedHookRender blocker={blocker} onSuspend={onSuspend} /> : null}
    </>
  );
}

function AbandonedHookRender({ blocker, onSuspend }: {
  blocker: Promise<void>;
  onSuspend: () => void;
}): never {
  onSuspend();
  throw blocker;
}

async function waitWithoutAct(predicate: () => boolean): Promise<void> {
  const deadline = Date.now() + 1_000;
  while (!predicate()) {
    if (Date.now() >= deadline) throw new Error('Condition was not reached');
    await new Promise((resolve) => setTimeout(resolve, 5));
  }
}

describe('useFlowNodes ELK controller', () => {
  beforeEach(() => {
    // bare-семантика исходника (файтовое делегирование ELK не нужно этим тестам);
    // spy чистим mockClear'ом — mockReset стёр бы noop-имплементацию.
    vi.mocked(runFlowGraphElkLayout).mockReset();
    layoutError.mockClear();
  });

  it('starts layout for initial nodes and only retriggers it for structural or direction changes', async () => {
    const initial = deferred<ReturnType<typeof layoutResult>>();
    const transitionChanged = deferred<ReturnType<typeof layoutResult>>();
    const nodeChanged = deferred<ReturnType<typeof layoutResult>>();
    const renamed = deferred<ReturnType<typeof layoutResult>>();
    const directionChanged = deferred<ReturnType<typeof layoutResult>>();
    vi.mocked(runFlowGraphElkLayout)
      .mockReturnValueOnce(initial.promise)
      .mockReturnValueOnce(transitionChanged.promise)
      .mockReturnValueOnce(nodeChanged.promise)
      .mockReturnValueOnce(renamed.promise)
      .mockReturnValueOnce(directionChanged.promise);
    const { result } = renderHook(() => useLayoutHarness());

    act(() => result.current.setNodes(() => buildNodes()));
    await waitFor(() => expect(vi.mocked(runFlowGraphElkLayout)).toHaveBeenCalledTimes(1));
    expect(result.current.layoutPending).toBe(true);
    expect(result.current.hasLayoutForCurrentNodes).toBe(false);

    await act(async () => initial.resolve(layoutResult(buildNodes(), 'TB', 10)));
    await waitFor(() => expect(result.current.layoutRevision).toBe(1));

    act(() => result.current.setNodes((nodes) => nodes.map((node) => (
      node.id === 'start' ? {
        ...node,
        data: {
          ...node.data,
          title: 'Renamed',
          description: 'Description only',
          instruction: 'Instruction only',
          runStatus: 'complete',
        },
      } : node
    ))));
    act(() => result.current.setNodes((nodes) => nodes.map((node) => (
      { ...node, position: { x: node.position.x + 1, y: node.position.y + 1 } }
    ))));
    act(() => result.current.setSelectedNodeId('start'));
    expect(vi.mocked(runFlowGraphElkLayout)).toHaveBeenCalledTimes(1);

    act(() => result.current.removeConnection({ source: 'start', label: 'on_success' }));
    await waitFor(() => expect(vi.mocked(runFlowGraphElkLayout)).toHaveBeenCalledTimes(2));
    await act(async () => transitionChanged.resolve(layoutResult(result.current.nodes, 'TB', 20)));
    await waitFor(() => expect(result.current.layoutRevision).toBe(2));

    act(() => result.current.setNodes((nodes) => [...nodes, {
      id: 'added', type: 'flowNode', position: { x: 0, y: 328 },
      data: { id: 'added', title: 'Added', nodeKind: 'terminal', edgeDirection: 'TB' },
    }]));
    await waitFor(() => expect(vi.mocked(runFlowGraphElkLayout)).toHaveBeenCalledTimes(3));
    await act(async () => nodeChanged.resolve(layoutResult(result.current.nodes, 'TB', 25)));
    await waitFor(() => expect(result.current.layoutRevision).toBe(3));

    act(() => result.current.setSelectedNodeId('done'));
    act(() => result.current.renameSelectedNodeId('finished'));
    await waitFor(() => expect(vi.mocked(runFlowGraphElkLayout)).toHaveBeenCalledTimes(4));
    await act(async () => renamed.resolve(layoutResult(result.current.nodes, 'TB', 28)));
    await waitFor(() => expect(result.current.layoutRevision).toBe(4));

    act(() => result.current.setGraphDirection('LR'));
    await waitFor(() => expect(vi.mocked(runFlowGraphElkLayout)).toHaveBeenCalledTimes(5));
    await act(async () => directionChanged.resolve(layoutResult(result.current.nodes, 'LR', 30)));
    await waitFor(() => expect(result.current.nodes.every((node) => node.data.edgeDirection === 'LR')).toBe(true));
    expect(vi.mocked(runFlowGraphElkLayout).mock.calls.map(([, direction]) => direction)).toEqual(['TB', 'TB', 'TB', 'TB', 'LR']);
  });

  it('defers structural layout while editing and rebuilds it after save', async () => {
    const initial = deferred<ReturnType<typeof layoutResult>>();
    const afterSave = deferred<ReturnType<typeof layoutResult>>();
    vi.mocked(runFlowGraphElkLayout).mockReturnValueOnce(initial.promise).mockReturnValueOnce(afterSave.promise);
    const { result } = renderHook(() => useLayoutHarness());

    act(() => result.current.setNodes(() => buildNodes()));
    await act(async () => initial.resolve(layoutResult(buildNodes(), 'TB', 10)));
    await waitFor(() => expect(result.current.layoutRevision).toBe(1));
    const completedPositions = result.current.nodes.map((node) => ({ ...node.position }));

    act(() => result.current.setIsReadOnly(false));
    act(() => result.current.setNodes((nodes) => [...nodes, {
      id: 'added', type: 'flowNode', position: { x: 900, y: 700 },
      data: { id: 'added', title: 'Added', nodeKind: 'terminal', edgeDirection: 'TB' },
    }]));

    await act(async () => undefined);
    expect(vi.mocked(runFlowGraphElkLayout)).toHaveBeenCalledTimes(1);
    expect(result.current.layoutPending).toBe(false);
    expect(result.current.hasLayoutForCurrentNodes).toBe(true);
    expect(result.current.nodes.slice(0, 2).map((node) => node.position)).toEqual(completedPositions);
    expect(result.current.nodes.find((node) => node.id === 'added')?.position).toEqual({ x: 900, y: 700 });

    act(() => result.current.setIsReadOnly(true));
    await waitFor(() => expect(vi.mocked(runFlowGraphElkLayout)).toHaveBeenCalledTimes(2));
    expect(vi.mocked(runFlowGraphElkLayout).mock.calls[1]?.[0].map((node: FlowGraphNode) => node.id))
      .toEqual(['start', 'done', 'added']);
    await act(async () => afterSave.resolve(layoutResult(result.current.nodes, 'TB', 80)));
    await waitFor(() => expect(result.current.layoutRevision).toBe(2));
    expect(result.current.nodes[0]?.position).toEqual({ x: 80, y: 80 });
  });

  it('stages direction while editing and applies its layout only after save', async () => {
    const initial = deferred<ReturnType<typeof layoutResult>>();
    const directionChanged = deferred<ReturnType<typeof layoutResult>>();
    vi.mocked(runFlowGraphElkLayout).mockReturnValueOnce(initial.promise).mockReturnValueOnce(directionChanged.promise);
    const { result } = renderHook(() => useLayoutHarness());

    act(() => result.current.setNodes(() => buildNodes()));
    await act(async () => initial.resolve(layoutResult(buildNodes(), 'TB', 10)));
    await waitFor(() => expect(result.current.layoutRevision).toBe(1));
    act(() => result.current.setIsReadOnly(false));

    act(() => result.current.setGraphDirection('LR'));
    await act(async () => undefined);
    expect(vi.mocked(runFlowGraphElkLayout)).toHaveBeenCalledTimes(1);
    expect(result.current.layoutRevision).toBe(1);
    expect(result.current.nodes.map((node) => node.position)).toEqual([
      { x: 10, y: 10 },
      { x: 460, y: 130 },
    ]);

    act(() => result.current.setIsReadOnly(true));
    await waitFor(() => expect(vi.mocked(runFlowGraphElkLayout)).toHaveBeenCalledTimes(2));
    await act(async () => directionChanged.resolve(layoutResult(result.current.nodes, 'LR', 60)));
    await waitFor(() => expect(result.current.layoutRevision).toBe(2));
    expect(result.current.nodes.every((node) => node.data.edgeDirection === 'LR')).toBe(true);
  });

  it('does not apply an in-flight layout after editing starts', async () => {
    const initial = deferred<ReturnType<typeof layoutResult>>();
    vi.mocked(runFlowGraphElkLayout).mockReturnValueOnce(initial.promise);
    const { result } = renderHook(() => useLayoutHarness());

    act(() => result.current.setNodes(() => buildNodes()));
    await waitFor(() => expect(vi.mocked(runFlowGraphElkLayout)).toHaveBeenCalledTimes(1));
    act(() => result.current.setIsReadOnly(false));
    act(() => result.current.setNodes((nodes) => nodes.map((node) => ({
      ...node,
      position: { x: node.position.x + 25, y: node.position.y + 25 },
    }))));
    const editedPositions = result.current.nodes.map((node) => ({ ...node.position }));

    await act(async () => initial.resolve(layoutResult(buildNodes(), 'TB', 900)));
    expect(result.current.nodes.map((node) => node.position)).toEqual(editedPositions);
    expect(result.current.layoutRevision).toBe(0);
    expect(result.current.layoutPending).toBe(false);
  });

  it('invalidates an in-flight layout during the render that enters edit mode', async () => {
    const initial = deferred<ReturnType<typeof layoutResult>>();
    vi.mocked(runFlowGraphElkLayout).mockReturnValueOnce(initial.promise);
    const { result } = renderHook(() => useLayoutHarness());

    act(() => result.current.setNodes(() => buildNodes()));
    await waitFor(() => expect(vi.mocked(runFlowGraphElkLayout)).toHaveBeenCalledTimes(1));

    await act(async () => {
      flushSync(() => result.current.setIsReadOnly(false));
      initial.resolve(layoutResult(buildNodes(), 'TB', 900));
      await Promise.resolve();
    });

    expect(result.current.nodes.map((node) => node.position)).toEqual(
      buildNodes().map((node) => node.position),
    );
    expect(result.current.layoutRevision).toBe(0);
  });

  it('keeps a committed layout request owned when an edit render is abandoned', async () => {
    const pending = deferred<ReturnType<typeof layoutResult>>();
    const blocker = deferred<void>();
    const controls: ConcurrentHookControls = {};
    const onSuspend = vi.fn();
    vi.mocked(runFlowGraphElkLayout).mockReturnValueOnce(pending.promise);
    let committed: LayoutHarnessResult | undefined;
    const onCommit = (result: LayoutHarnessResult): void => { committed = result; };
    const container = document.createElement('div');
    document.body.append(container);
    const root = createRoot(container);
    act(() => root.render(
      <Suspense fallback={<div>loading</div>}>
        <ConcurrentHookOwner
          controls={controls}
          blocker={blocker.promise}
          onSuspend={onSuspend}
          onCommit={onCommit}
        />
      </Suspense>,
    ));
    await waitFor(() => expect(committed).toBeDefined());
    act(() => committed!.setNodes(() => buildNodes()));
    await waitFor(() => expect(vi.mocked(runFlowGraphElkLayout)).toHaveBeenCalledTimes(1));

    startTransition(() => controls.setReadOnly?.(false));
    await waitWithoutAct(() => onSuspend.mock.calls.length > 0);
    flushSync(() => controls.bump?.());
    pending.resolve(layoutResult(buildNodes(), 'TB', 75));

    await waitWithoutAct(() => committed?.layoutRevision === 1);
    expect(committed?.nodes[0]?.position).toEqual({ x: 75, y: 75 });
    blocker.resolve(undefined);
    flushSync(() => root.unmount());
  });

  it('reroutes feedback without another ELK request or moving completed nodes', async () => {
    const initial = deferred<ReturnType<typeof layoutResultWithForwardGeometry>>();
    vi.mocked(runFlowGraphElkLayout).mockReturnValueOnce(initial.promise);
    const { result } = renderHook(() => useLayoutHarness());

    act(() => result.current.setNodes(() => buildNodes()));
    await act(async () => initial.resolve(layoutResultWithForwardGeometry(buildNodes(), 'TB', 70)));
    await waitFor(() => expect(result.current.layoutRevision).toBe(1));
    const completedPositions = result.current.nodes.map((node) => ({ ...node.position }));
    const forwardPoints = result.current.edges.find((edge) => edge.data?.semantic === 'success')
      ?.data?.geometry?.points;

    act(() => result.current.setNodes((nodes) => nodes.map((node) => (
      node.id === 'done'
        ? {
          ...node,
          data: {
            ...node.data,
            onRework: { transition: 'start', maxLoopCount: 2, keepChanges: true, sessionPolicy: '' },
          },
        }
        : node
    ))));

    await waitFor(() => expect(result.current.edges.some((edge) => edge.data?.routingKind === 'feedback-local')).toBe(true));
    expect(result.current.edges.find((edge) => edge.data?.semantic === 'success')?.data?.geometry?.points)
      .toEqual(forwardPoints);
    expect(vi.mocked(runFlowGraphElkLayout)).toHaveBeenCalledTimes(1);
    expect(result.current.layoutRevision).toBe(1);
    expect(result.current.nodes.map((node) => node.position)).toEqual(completedPositions);
  });

  it('reroutes when only transition classification metadata changes without another ELK request', async () => {
    const initial = deferred<ReturnType<typeof layoutResult>>();
    vi.mocked(runFlowGraphElkLayout).mockReturnValueOnce(initial.promise);
    const { result } = renderHook(() => useLayoutHarness());
    const nodes = buildMetadataRoutingNodes();

    act(() => result.current.setNodes(() => nodes));
    await act(async () => initial.resolve(layoutResult(nodes, 'TB', 40)));
    await waitFor(() => expect(result.current.layoutRevision).toBe(1));
    const initialEdges = result.current.edges;
    expect(initialEdges.find((edge) => edge.data?.semantic === 'inline')?.data?.routingKind).toBe('lateral');

    act(() => result.current.setNodes((current) => current.map((node) => node.id === 'B'
      ? {
          ...node,
          data: {
            ...node.data,
            transitionMetadata: { on_inline: { layoutKind: 'feedback' } },
          },
        }
      : node)));

    await waitFor(() => {
      expect(result.current.edges).not.toBe(initialEdges);
      expect(result.current.edges.find((edge) => edge.data?.semantic === 'inline')?.data?.routingKind)
        .toBe('feedback-local');
    });
    expect(vi.mocked(runFlowGraphElkLayout)).toHaveBeenCalledTimes(1);
    expect(result.current.layoutRevision).toBe(1);
  });

  it('suppresses stale ELK resolutions after a newer direction request', async () => {
    const older = deferred<ReturnType<typeof layoutResult>>();
    const newer = deferred<ReturnType<typeof layoutResult>>();
    vi.mocked(runFlowGraphElkLayout).mockReturnValueOnce(older.promise).mockReturnValueOnce(newer.promise);
    const { result } = renderHook(() => useLayoutHarness());

    act(() => result.current.setNodes(() => buildNodes()));
    await waitFor(() => expect(vi.mocked(runFlowGraphElkLayout)).toHaveBeenCalledTimes(1));
    act(() => result.current.setGraphDirection('LR'));
    await waitFor(() => expect(vi.mocked(runFlowGraphElkLayout)).toHaveBeenCalledTimes(2));

    await act(async () => older.resolve(layoutResult(buildNodes(), 'TB', 900)));
    expect(result.current.nodes.map((node) => node.position)).not.toContainEqual({ x: 900, y: 900 });
    await act(async () => newer.resolve(layoutResult(buildNodes('LR'), 'LR', 40)));
    await waitFor(() => expect(result.current.nodes[0]?.position).toEqual({ x: 40, y: 40 }));
    expect(layoutError).not.toHaveBeenCalled();
  });

  it('ignores a stale ELK rejection without reporting an error or replacing the newer request state', async () => {
    const stale = deferred<ReturnType<typeof layoutResult>>();
    const current = deferred<ReturnType<typeof layoutResult>>();
    vi.mocked(runFlowGraphElkLayout).mockReturnValueOnce(stale.promise).mockReturnValueOnce(current.promise);
    const { result } = renderHook(() => useLayoutHarness());

    act(() => result.current.setNodes(() => buildNodes()));
    await waitFor(() => expect(vi.mocked(runFlowGraphElkLayout)).toHaveBeenCalledTimes(1));
    act(() => result.current.setGraphDirection('LR'));
    await waitFor(() => expect(vi.mocked(runFlowGraphElkLayout)).toHaveBeenCalledTimes(2));
    await act(async () => stale.reject(new Error('stale ELK failure')));

    expect(result.current.layoutPending).toBe(true);
    expect(result.current.hasLayoutForCurrentNodes).toBe(false);
    expect(layoutError).not.toHaveBeenCalled();
    await act(async () => current.resolve(layoutResult(buildNodes('LR'), 'LR', 40)));
    await waitFor(() => expect(result.current.layoutPending).toBe(false));
  });

  it('does not clear newer forward geometry when an older ELK request rejects late', async () => {
    const stale = deferred<ReturnType<typeof layoutResultWithForwardGeometry>>();
    const current = deferred<ReturnType<typeof layoutResultWithForwardGeometry>>();
    vi.mocked(runFlowGraphElkLayout).mockReturnValueOnce(stale.promise).mockReturnValueOnce(current.promise);
    const { result } = renderHook(() => useLayoutHarness());

    act(() => result.current.setNodes(() => buildNodes()));
    await waitFor(() => expect(vi.mocked(runFlowGraphElkLayout)).toHaveBeenCalledTimes(1));
    act(() => result.current.setGraphDirection('LR'));
    await waitFor(() => expect(vi.mocked(runFlowGraphElkLayout)).toHaveBeenCalledTimes(2));
    await act(async () => current.resolve(layoutResultWithForwardGeometry(buildNodes('LR'), 'LR', 40)));
    await waitFor(() => expect(result.current.layoutPending).toBe(false));
    const currentPoints = result.current.edges.find((edge) => edge.data?.semantic === 'success')
      ?.data?.geometry?.points;
    expect(currentPoints).toBeDefined();

    await act(async () => stale.reject(new Error('stale ELK failure')));

    expect(result.current.edges.find((edge) => edge.data?.semantic === 'success')?.data?.geometry?.points)
      .toEqual(currentPoints);
    expect(layoutError).not.toHaveBeenCalled();
  });

  it('settles a rejected request without clearing current seed positions and reports one error', async () => {
    const failed = deferred<ReturnType<typeof layoutResult>>();
    vi.mocked(runFlowGraphElkLayout).mockReturnValueOnce(failed.promise);
    const { result } = renderHook(() => useLayoutHarness());
    const seeds = buildNodes();

    act(() => result.current.setNodes(() => seeds));
    await waitFor(() => expect(result.current.layoutPending).toBe(true));
    await act(async () => failed.reject(new Error('ELK unavailable')));

    await waitFor(() => expect(result.current.layoutPending).toBe(false));
    expect(result.current.hasLayoutForCurrentNodes).toBe(true);
    expect(result.current.nodes.map((node) => node.position)).toEqual(seeds.map((node) => node.position));
    expect(layoutError).toHaveBeenCalledTimes(1);
  });

  it('retains a completed layout when a later structural ELK request fails', async () => {
    const first = deferred<ReturnType<typeof layoutResult>>();
    const laterFailure = deferred<ReturnType<typeof layoutResult>>();
    vi.mocked(runFlowGraphElkLayout).mockReturnValueOnce(first.promise).mockReturnValueOnce(laterFailure.promise);
    const { result } = renderHook(() => useLayoutHarness());

    act(() => result.current.setNodes(() => buildNodes()));
    await act(async () => first.resolve(layoutResult(buildNodes(), 'TB', 55)));
    await waitFor(() => expect(result.current.nodes[0]?.position).toEqual({ x: 55, y: 55 }));
    const completedPositions = result.current.nodes.map((node) => ({ ...node.position }));
    act(() => result.current.setGraphDirection('LR'));
    await waitFor(() => expect(vi.mocked(runFlowGraphElkLayout)).toHaveBeenCalledTimes(2));
    await act(async () => laterFailure.reject(new Error('later ELK failure')));

    await waitFor(() => expect(result.current.layoutPending).toBe(false));
    expect(result.current.nodes.map((node) => node.position)).toEqual(completedPositions);
    expect(layoutError).toHaveBeenCalledTimes(1);
  });

  it('invalidates cached forward geometry when the current ELK request fails for changed topology', async () => {
    const initial = deferred<ReturnType<typeof layoutResultWithForwardGeometry>>();
    const failed = deferred<ReturnType<typeof layoutResult>>();
    vi.mocked(runFlowGraphElkLayout).mockReturnValueOnce(initial.promise).mockReturnValueOnce(failed.promise);
    const { result } = renderHook(() => useLayoutHarness());
    const oldPoints = [{ x: 150, y: 104 }, { x: 150, y: 400 }];
    const initiallyLayouted = buildNodes().map((node) => ({
      ...node,
      position: node.id === 'start' ? { x: 0, y: 0 } : { x: 0, y: 400 },
      data: { ...node.data, edgeDirection: 'TB' as const },
    }));

    act(() => result.current.setNodes(() => buildNodes()));
    await act(async () => initial.resolve({
      nodes: initiallyLayouted,
      edges: [{
        id: '["start","done","on_success","main",0]',
        source: 'start',
        target: 'done',
        data: {
          layoutKind: 'forward' as const,
          geometry: { points: oldPoints },
        },
      }],
    }));
    await waitFor(() => {
      expect(result.current.edges.find((edge) => edge.data?.semantic === 'success')?.data?.geometry?.points)
        .toEqual(oldPoints);
    });

    act(() => result.current.setIsReadOnly(false));
    act(() => result.current.setNodes((nodes) => [...nodes, {
      id: 'blocker',
      type: 'flowNode',
      position: { x: 0, y: 160 },
      data: { id: 'blocker', title: 'Blocker', nodeKind: 'terminal', edgeDirection: 'TB' },
    }]));
    act(() => result.current.setIsReadOnly(true));
    await waitFor(() => expect(vi.mocked(runFlowGraphElkLayout)).toHaveBeenCalledTimes(2));
    await act(async () => failed.reject(new Error('current ELK failure')));

    await waitFor(() => expect(result.current.layoutPending).toBe(false));
    const rebuiltPoints = result.current.edges.find((edge) => edge.data?.semantic === 'success')
      ?.data?.geometry?.points;
    expect(routeIntersectsNodes(oldPoints, result.current.nodes, new Set(['start', 'done']))).toBe(true);
    expect(rebuiltPoints).toBeDefined();
    expect(rebuiltPoints).not.toEqual(oldPoints);
    expect(routeIntersectsNodes(
      rebuiltPoints!,
      result.current.nodes,
      new Set(['start', 'done']),
    )).toBe(false);
    expect(layoutError).toHaveBeenCalledTimes(1);
  });

  it('keeps collision resolution as a drag-only position update without another layout request', async () => {
    const pending = deferred<ReturnType<typeof layoutResult>>();
    vi.mocked(runFlowGraphElkLayout).mockReturnValueOnce(pending.promise);
    const { result } = renderHook(() => useLayoutHarness());
    const overlapping = buildNodes().map((node, index) => ({
      ...node,
      position: { x: index * 150, y: 0 },
    }));

    act(() => result.current.setNodes(() => overlapping));
    await waitFor(() => expect(vi.mocked(runFlowGraphElkLayout)).toHaveBeenCalledTimes(1));
    act(() => result.current.setIsReadOnly(false));
    act(() => result.current.onNodeDragStop());

    await waitFor(() => {
      const [first, second] = result.current.nodes;
      const horizontalGap = Math.max(
        second!.position.x - (first!.position.x + 300),
        first!.position.x - (second!.position.x + 300),
      );
      const verticalGap = Math.max(
        second!.position.y - (first!.position.y + 104),
        first!.position.y - (second!.position.y + 104),
      );
      expect(Math.max(horizontalGap, verticalGap)).toBeGreaterThanOrEqual(14.5);
    });
    expect(vi.mocked(runFlowGraphElkLayout)).toHaveBeenCalledTimes(1);
  });

  it('keeps routed edge geometry stable during drag ticks and recalculates on drag stop', async () => {
    const initial = deferred<ReturnType<typeof layoutResultWithForwardGeometry>>();
    vi.mocked(runFlowGraphElkLayout).mockReturnValueOnce(initial.promise);
    const { result } = renderHook(() => useLayoutHarness());

    act(() => result.current.setNodes(() => buildNodes()));
    await act(async () => initial.resolve(layoutResultWithForwardGeometry(buildNodes(), 'TB', 20)));
    await waitFor(() => expect(result.current.layoutRevision).toBe(1));
    act(() => result.current.setIsReadOnly(false));
    const completedEdges = result.current.edges;

    act(() => result.current.onNodesChange([{
      id: 'start',
      type: 'position',
      position: { x: 90, y: 20 },
      dragging: true,
    }]));
    expect(result.current.edges).toBe(completedEdges);

    act(() => result.current.onNodeDragStop());
    await waitFor(() => expect(result.current.edges).not.toBe(completedEdges));
    expect(result.current.edges.find((edge) => edge.id === '["start","done","on_success","main",0]')?.data?.geometry?.points[0])
      .toEqual({ x: 240, y: 124 });
    expect(vi.mocked(runFlowGraphElkLayout)).toHaveBeenCalledTimes(1);
  });
});

describe('useFlowNodes getRouteOptions', () => {
  function commandRoutingNodes(customHandlers: FlowGraphNode['data']['customHandlers']): FlowGraphNode[] {
    return [
      {
        id: 'cmd-1', type: 'flowNode', position: { x: 0, y: 0 },
        data: {
          id: 'cmd-1', nodeKind: 'command', edgeDirection: 'TB', onSuccess: 'end-1',
          customHandlers,
        },
      },
      {
        id: 'end-1', type: 'flowNode', position: { x: 0, y: 164 },
        data: { id: 'end-1', nodeKind: 'terminal', edgeDirection: 'TB' },
      },
    ];
  }

  it('offers command custom handlers alongside on_success so a removed custom edge can be reconnected', () => {
    const { result } = renderHook(() => useLayoutHarness(false));
    act(() => result.current.setNodes(() => commandRoutingNodes([
      { name: 'on_clarify', transition: 'end-1', maxLoopCount: null, sessionPolicy: '' },
      { name: 'on_submit', transition: 'end-1', maxLoopCount: null, sessionPolicy: '' },
    ])));

    const commandNode = result.current.nodes.find((node) => node.id === 'cmd-1');
    expect(result.current.getRouteOptions(commandNode)).toEqual([
      { value: 'on_success', label: 'on_success' },
      { value: 'on_clarify', label: 'on_clarify' },
    ]);
  });

  it('keeps only on_success for a command node without custom handlers', () => {
    const { result } = renderHook(() => useLayoutHarness(false));
    act(() => result.current.setNodes(() => commandRoutingNodes([])));

    const commandNode = result.current.nodes.find((node) => node.id === 'cmd-1');
    expect(result.current.getRouteOptions(commandNode)).toEqual([
      { value: 'on_success', label: 'on_success' },
    ]);
  });

  it('offers command on_rework for reconnect only when it is already wired', () => {
    const { result } = renderHook(() => useLayoutHarness(false));
    act(() => result.current.setNodes(() => commandRoutingNodes([]).map((node) => (
      node.id === 'cmd-1'
        ? {
          ...node,
          data: {
            ...node.data,
            onRework: { transition: 'end-1', maxLoopCount: 2, keepChanges: true, sessionPolicy: 'resume_previous_session' },
          },
        }
        : node
    ))));

    const commandNode = result.current.nodes.find((node) => node.id === 'cmd-1');
    expect(result.current.getRouteOptions(commandNode)).toEqual([
      { value: 'on_success', label: 'on_success' },
      { value: 'on_rework', label: 'on_rework' },
    ]);
  });

  it('offers existing custom handlers of a gate so a removed custom edge can be reconnected', () => {
    const { result } = renderHook(() => useLayoutHarness(false));
    act(() => result.current.setNodes(() => [
      {
        id: 'approval-1', type: 'flowNode', position: { x: 0, y: 0 },
        data: {
          id: 'approval-1', nodeKind: 'human_approval', edgeDirection: 'TB', onApprove: 'end-1',
          customHandlers: [{ name: 'on_clarify', transition: 'end-1', maxLoopCount: null, sessionPolicy: '' }],
        },
      },
      {
        id: 'end-1', type: 'flowNode', position: { x: 0, y: 164 },
        data: { id: 'end-1', nodeKind: 'terminal', edgeDirection: 'TB' },
      },
    ]));

    const gateNode = result.current.nodes.find((node) => node.id === 'approval-1');
    expect(result.current.getRouteOptions(gateNode)).toEqual([
      { value: 'on_approve', label: 'on_approve' },
      { value: 'on_rework', label: 'on_rework' },
      { value: 'on_clarify', label: 'on_clarify' },
    ]);
  });
});

// Регрессия: rename ноды должен переписывать node_id в execution_context /
// expected_mutations. До фикса ссылка оставалась на старый id, sync human_input
// больше не видел источник в предшественниках и молча удалял artifact_ref.
describe('renameSelectedNodeId — ссылки node_id', () => {
  it('переписывает node_id в execution_context и expected_mutations', async () => {
    const { result } = renderHook(() => useLayoutHarness(false));
    const nodes: FlowGraphNode[] = [
      {
        id: 'writer', type: 'flowNode', position: { x: 0, y: 0 },
        data: {
          id: 'writer', nodeKind: 'ai', onSuccess: 'gate',
          producedArtifacts: [{ scope: 'run', path: 'out/report.md', required: true }],
        },
      },
      {
        id: 'gate', type: 'flowNode', position: { x: 0, y: 164 },
        data: {
          id: 'gate', nodeKind: 'human_input', onSubmit: 'audit',
          executionContext: [{
            type: 'artifact_ref', required: true, scope: 'run', path: 'out/report.md',
            node_id: 'writer', modifiable: true, transfer_mode: 'by_ref',
          }],
          producedArtifacts: [{ scope: 'run', path: 'out/report.md', required: true }],
        },
      },
      {
        id: 'audit', type: 'flowNode', position: { x: 0, y: 328 },
        data: {
          id: 'audit', nodeKind: 'command', onSuccess: 'done',
          expectedMutations: [{ scope: 'project', path: 'src/**', node_id: 'writer', required: true }],
        },
      },
      {
        id: 'done', type: 'flowNode', position: { x: 0, y: 492 },
        data: { id: 'done', nodeKind: 'terminal' },
      },
    ];

    act(() => result.current.setNodes(() => nodes));
    await act(async () => { await new Promise((resolve) => setTimeout(resolve, 0)); });
    act(() => result.current.setSelectedNodeId('writer'));
    act(() => result.current.renameSelectedNodeId('writer-v2'));
    await act(async () => { await new Promise((resolve) => setTimeout(resolve, 0)); });

    const gate = result.current.nodes.find((node) => node.id === 'gate');
    const audit = result.current.nodes.find((node) => node.id === 'audit');
    const ctxEntry = (gate?.data?.executionContext ?? []).find((entry) => entry.path === 'out/report.md');

    expect(result.current.nodes.some((node) => node.id === 'writer-v2')).toBe(true);
    expect(ctxEntry?.node_id).toBe('writer-v2');
    // sync не стёр запись после rename: источник по-прежнему предшественник
    expect(ctxEntry?.modifiable).toBe(true);
    expect(audit?.data?.expectedMutations?.[0]?.node_id).toBe('writer-v2');
  });
});

// Регрессия: удаление ноды должно убирать ссылки node_id из execution_context /
// expected_mutations остальных нод — битые ссылки не ловит ни один валидатор.
describe('removeNodeById — ссылки node_id', () => {
  it('убирает execution_context/expected_mutations записи со ссылкой на удалённую ноду', async () => {
    const { result } = renderHook(() => useLayoutHarness(false));
    const nodes: FlowGraphNode[] = [
      {
        id: 'writer', type: 'flowNode', position: { x: 0, y: 0 },
        data: {
          id: 'writer', nodeKind: 'ai', onSuccess: 'gate',
          producedArtifacts: [{ scope: 'run', path: 'out/report.md', required: true }],
        },
      },
      {
        id: 'gate', type: 'flowNode', position: { x: 0, y: 164 },
        data: {
          id: 'gate', nodeKind: 'human_input', onSubmit: 'reader',
          executionContext: [{
            type: 'artifact_ref', required: true, scope: 'run', path: 'out/report.md',
            node_id: 'writer', modifiable: true, transfer_mode: 'by_ref',
          }],
          producedArtifacts: [{ scope: 'run', path: 'out/report.md', required: true }],
        },
      },
      {
        id: 'reader', type: 'flowNode', position: { x: 0, y: 328 },
        data: {
          id: 'reader', nodeKind: 'command', onSuccess: 'done',
          executionContext: [{
            type: 'artifact_ref', required: true, scope: 'run', path: 'out/report.md',
            node_id: 'writer', transfer_mode: 'by_ref',
          }],
          expectedMutations: [{ scope: 'project', path: 'src/**', node_id: 'writer', required: true }],
        },
      },
      {
        id: 'done', type: 'flowNode', position: { x: 0, y: 492 },
        data: { id: 'done', nodeKind: 'terminal' },
      },
    ];

    act(() => result.current.setNodes(() => nodes));
    await act(async () => { await new Promise((resolve) => setTimeout(resolve, 0)); });
    act(() => result.current.removeNodeById('writer'));
    await act(async () => { await new Promise((resolve) => setTimeout(resolve, 0)); });

    const gate = result.current.nodes.find((node) => node.id === 'gate');
    const reader = result.current.nodes.find((node) => node.id === 'reader');

    expect(result.current.nodes.some((node) => node.id === 'writer')).toBe(false);
    expect(gate?.data?.executionContext).toEqual([]);
    expect(reader?.data?.executionContext).toEqual([]);
    expect(reader?.data?.expectedMutations).toEqual([]);
  });
});
});

describe('useFlowEditor.test', () => {
beforeEach(() => { authState.token = 'session-a'; authState.user = { username: 'editor', roles: ['ADMIN'], permissions: { catalog_edit: true } }; });



const FLOW_YAML = `
id: my-flow
version: "1.0"
canonical_name: my-flow@1.0
title: My Flow
description: Demo flow
start_node_id: ai-1
failure_node_id: end-1
nodes:
  - id: ai-1
    title: First node
    type: ai
    execution_context: []
    produced_artifacts: []
    expected_mutations: []
    on_success:
      transition: end-1
  - id: end-1
    title: End
    type: terminal
    produced_artifacts: []
    expected_mutations: []
`;

const ESCAPING_FLOW_YAML = `
id: escaping-flow
version: "1.0"
canonical_name: escaping-flow@1.0
title: "Завершено без импорта (см. run.status: COMPLETED/FAILED)"
description: Demo flow
start_node_id: ai-1
failure_node_id: end-1
nodes:
  - id: ai-1
    title: "Шаг: подготовка"
    type: ai
    execution_context: []
    skill_refs:
      - "*glob-skill"
      - "null"
    produced_artifacts:
      -
        path: "**/test-cases/*/test-cases.md"
        required: true
    expected_mutations: []
    on_success:
      transition: end-1
  - id: end-1
    title: End
    type: terminal
    produced_artifacts: []
    expected_mutations: []
`;

function wrapper({ children }: { children: ReactNode }): ReactNode {
  return <MemoryRouter>{children}</MemoryRouter>;
}

async function flush(): Promise<void> {
  await act(async () => {
    await Promise.resolve();
    await Promise.resolve();
  });
}

type Deferred<T> = {
  promise: Promise<T>;
  resolve: (value: T) => void;
  reject: (error: unknown) => void;
};

function deferred<T>(): Deferred<T> {
  let resolve!: (value: T) => void;
  let reject!: (error: unknown) => void;
  const promise = new Promise<T>((resolvePromise, rejectPromise) => {
    resolve = resolvePromise;
    reject = rejectPromise;
  });
  return { promise, resolve, reject };
}

describe('useFlowEditor', () => {
  beforeEach(() => {
    vi.mocked(apiRequest).mockReset();
    vi.mocked(apiRequest).mockImplementation(async (path: string) => {
      if (path === '/flows/validate') return { valid: true, errors: [], normalized_assignments: {} };
      if (path.startsWith('/skills')) {
        return [];
      }
      if (path.startsWith('/subagents')) {
        return [];
      }
      if (path === '/settings/mcp-servers') {
        return [];
      }
      if (path === '/flows/my-flow') {
        return {
          flow_id: 'my-flow',
          title: 'My Flow',
          description: 'Demo flow',
          status: 'published',
          version: '1.0',
          resource_version: 7,
          start_node_id: 'ai-1',
          failure_node_id: 'end-1',
          coding_agent: 'qwen',
          canonical_name: 'my-flow@1.0',
          team_code: 'TEAM',
          platform_code: 'FRONT',
          tags: [],
          flow_kind: '',
          risk_level: '',
          scope: 'organization',
          forked_from: '',
          lifecycle_status: 'active',
          publication_status: 'published',
          multirepository: true,
          flow_yaml: FLOW_YAML,
        };
      }
      if (path === '/flows/my-flow/versions') {
        return [
          {
            flow_id: 'my-flow',
            version: '1.0',
            status: 'published',
            scope: 'organization',
            resource_version: 7,
          },
        ];
      }
      throw new Error(`Unexpected API path: ${path}`);
    });
  });

  it('tracks changes to graph, catalog settings and unapplied YAML against the saved flow', async () => {
    const { result } = renderHook(() => useFlowEditor({ flowId: 'my-flow', isCreateMode: false }), { wrapper });
    await waitFor(() => expect(result.current.flowMeta.flowId).toBe('my-flow'));
    act(() => result.current.setIsEditing(true));
    expect(result.current.hasUnsavedChanges()).toBe(false);

    const savedTeam = result.current.flowMeta.teamCode;
    act(() => result.current.updateFlowMeta({ teamCode: 'another-team' }));
    expect(result.current.hasUnsavedChanges()).toBe(true);
    act(() => result.current.updateFlowMeta({ teamCode: savedTeam }));
    expect(result.current.hasUnsavedChanges()).toBe(false);

    expect(result.current.hasUnsavedChanges('nodes: [')).toBe(true);
    expect(result.current.hasUnsavedChanges('')).toBe(true);
    expect(result.current.hasUnsavedChanges(result.current.buildFlowYaml())).toBe(false);
    act(() => result.current.addNode('terminal'));
    expect(result.current.hasUnsavedChanges()).toBe(true);
  });

  it('clears the leave guard when an unfinished handler is removed', async () => {
    const { result } = renderHook(() => useFlowEditor({ flowId: 'my-flow', isCreateMode: false }), { wrapper });
    await waitFor(() => expect(result.current.selectedNode?.id).toBe('ai-1'));
    act(() => result.current.setIsEditing(true));
    const handlers = result.current.selectedNode!.data.customHandlers ?? [];
    const yaml = result.current.buildFlowYaml();

    act(() => result.current.updateSelectedNode({ customHandlers: [
      ...handlers, { name: 'on_retry_later', transition: '', maxLoopCount: null, sessionPolicy: '' },
    ] }));
    expect(result.current.buildFlowYaml()).toBe(yaml);
    expect(result.current.hasUnsavedChanges()).toBe(true);

    act(() => result.current.updateSelectedNode({ customHandlers: handlers }));
    expect(result.current.hasUnsavedChanges()).toBe(false);
  });

  it('waits for an existing flow before showing validation issues or validating its YAML', async () => {
    const pendingFlow = deferred<Record<string, unknown>>();
    vi.mocked(apiRequest).mockImplementation(async (path: string) => {
      if (path === '/flows/validate') return { valid: true, errors: [], normalized_assignments: {} };
      if (path === '/flows/my-flow') return pendingFlow.promise;
      if (path === '/flows/my-flow/versions') return [];
      if (path.startsWith('/skills') || path.startsWith('/subagents') || path === '/settings/mcp-servers') return [];
      throw new Error(`Unexpected API path: ${path}`);
    });
    const { result } = renderHook(() => useFlowEditor({ flowId: 'my-flow', isCreateMode: false }), { wrapper });

    expect(result.current.validationErrors).toEqual([]);
    expect(result.current.validationLoading).toBe(false);
    expect(vi.mocked(apiRequest).mock.calls.some(([path]) => path === '/flows/validate')).toBe(false);

    await act(async () => {
      pendingFlow.resolve({
        flow_id: 'my-flow', title: 'My Flow', version: '1.0', status: 'published',
        resource_version: 7, start_node_id: 'ai-1', failure_node_id: 'end-1',
        flow_yaml: FLOW_YAML,
      });
      await pendingFlow.promise;
    });

    await waitFor(() => expect(result.current.validationErrors).toContain('Start AI node requires instruction: ai-1'));
    expect(vi.mocked(apiRequest).mock.calls.some(([path]) => path === '/flows/validate')).toBe(true);
  });

  it('does not reuse validation readiness when returning to a previously loaded route', async () => {
    const secondA = deferred<Record<string, unknown>>();
    let aLoads = 0;
    vi.mocked(apiRequest).mockImplementation(async (path: string) => {
      if (path === '/flows/validate') return { valid: true, errors: [], normalized_assignments: {} };
      if (path === '/flows/flow-a') {
        aLoads += 1;
        return aLoads === 1
          ? { flow_id: 'flow-a', version: '1.0', status: 'published', start_node_id: 'ai-1', failure_node_id: 'end-1', flow_yaml: FLOW_YAML }
          : secondA.promise;
      }
      if (path === '/flows/flow-b') return deferred<Record<string, unknown>>().promise;
      if (path.endsWith('/versions') || path.startsWith('/skills') || path.startsWith('/subagents') || path === '/settings/mcp-servers') return [];
      throw new Error(`Unexpected API path: ${path}`);
    });
    const { result, rerender } = renderHook(
      ({ flowId }) => useFlowEditor({ flowId, isCreateMode: false }),
      { wrapper, initialProps: { flowId: 'flow-a' } },
    );
    await waitFor(() => expect(result.current.flowMeta.flowId).toBe('flow-a'));
    expect(result.current.validationErrors).toContain('Start AI node requires instruction: ai-1');

    rerender({ flowId: 'flow-b' });
    expect(result.current.validationErrors).toEqual([]);
    rerender({ flowId: 'flow-a' });
    expect(result.current.validationErrors).toEqual([]);
    expect(aLoads).toBe(2);
  });

  it.each([true, false])('switches the complete saved snapshot A → B → A (changed topology: %s)', async (changedTopology) => {
    const yamlA = '# original A comment\n' + FLOW_YAML;
    const endB = changedTopology ? 'end-2' : 'end-1';
    const yamlB = '# original B comment\n' + FLOW_YAML
      .replaceAll('1.0', '2.0').replaceAll('end-1', endB)
      .replace('My Flow', 'Flow B').replace('First node', 'Changed node');
    const response = (version: string) => ({
      flow_id: 'my-flow', version, canonical_name: `my-flow@${version}`,
      title: version === '1.0' ? 'My Flow' : 'Flow B',
      status: 'published', resource_version: version === '1.0' ? 7 : 8,
      start_node_id: 'ai-1', failure_node_id: version === '1.0' ? 'end-1' : endB,
      flow_yaml: version === '1.0' ? yamlA : yamlB,
    });
    vi.mocked(apiRequest).mockImplementation(async (path: string) => {
      if (path === '/flows/validate') return { valid: true, errors: [], normalized_assignments: {} };
      if (path === '/flows/my-flow') return response('1.0');
      if (path === '/flows/my-flow/versions') return [response('1.0'), response('2.0')];
      if (path.startsWith('/flows/my-flow/versions/')) return response(path.split('/').at(-1)!);
      return [];
    });
    const { result } = renderHook(() => useFlowEditor({ flowId: 'my-flow', isCreateMode: false }), { wrapper });
    await waitFor(() => expect(result.current.versionOptions).toHaveLength(2));
    expect(result.current.rawFlowYaml).toBe(yamlA);

    for (const version of ['2.0', '1.0']) {
      await act(async () => {
        expect(await result.current.handleVersionSelect(version)).toBe(true);
      });
      const endId = version === '1.0' ? 'end-1' : endB;
      await waitFor(() => expect(result.current.layoutPending).toBe(false));
      expect(result.current.flowVersion).toBe(version);
      expect(result.current.baseVersion).toBe(version);
      expect(result.current.flowMeta).toMatchObject({
        title: response(version).title, canonicalName: `my-flow@${version}`, failureNodeId: endId,
      });
      expect(result.current.resourceVersion).toBe(response(version).resource_version);
      expect(result.current.nodes.map((node) => node.id)).toEqual(['ai-1', endId]);
      expect(result.current.selectedNode?.data.title).toBe(version === '1.0' ? 'First node' : 'Changed node');
      expect(result.current.edges).toEqual(expect.arrayContaining([
        expect.objectContaining({ source: 'ai-1', target: endId }),
      ]));
      expect(result.current.rawFlowYaml).toBe(response(version).flow_yaml);
    }
  });

  it('restores saved YAML when cancelling edits and reloading an existing draft', async () => {
    const savedYaml = '# saved draft\n' + FLOW_YAML;
    const response = {
      flow_id: 'my-flow', version: '1.0', status: 'draft', resource_version: 7,
      flow_yaml: savedYaml, title: 'My Flow', start_node_id: 'ai-1',
    };
    vi.mocked(apiRequest).mockImplementation(async (path: string) => {
      if (path === '/flows/validate') return { valid: true, errors: [], normalized_assignments: {} };
      if (path === '/flows/my-flow/versions') return [response];
      if (path.startsWith('/flows/my-flow')) return response;
      return [];
    });
    const { result } = renderHook(() => useFlowEditor({ flowId: 'my-flow', isCreateMode: false }), { wrapper });
    await waitFor(() => expect(result.current.versionOptions).toHaveLength(1));
    await act(async () => { await result.current.beginEditDraft(); });
    expect(result.current.isEditing).toBe(true);
    act(() => {
      expect(result.current.importFlowYaml(FLOW_YAML.replace('First node', 'Unsaved node'), { silent: true })).toBe(true);
    });
    expect(result.current.rawFlowYaml).not.toBe(savedYaml);
    await act(async () => { expect(await result.current.cancelEdit()).toBe(true); });
    expect(result.current.isEditing).toBe(false);
    expect(result.current.rawFlowYaml).toBe(savedYaml);
    expect(result.current.selectedNode?.data.title).toBe('First node');

    act(() => { result.current.importFlowYaml(FLOW_YAML, { silent: true }); });
    await act(async () => { await result.current.beginEditDraft(); });
    expect(result.current.isEditing).toBe(true);
    expect(result.current.rawFlowYaml).toBe(savedYaml);
  });

  it('exposes node-linked validation issues alongside the text-only error list', async () => {
    const { result } = renderHook(
      () => useFlowEditor({ flowId: 'my-flow', isCreateMode: false }),
      { wrapper },
    );

    await waitFor(() => expect(result.current.flowMeta.flowId).toBe('my-flow'));

    expect(result.current.validationIssues).toContainEqual({
      message: 'Start AI node requires instruction: ai-1',
      nodeId: 'ai-1',
    });
    expect(result.current.validationErrors).toContain('Start AI node requires instruction: ai-1');
  });

  it('clears selected node when creating a new draft from the current published flow', async () => {
    const { result } = renderHook(
      () => useFlowEditor({ flowId: 'my-flow', isCreateMode: false }),
      { wrapper },
    );

    await flush();
    await waitFor(() => expect(result.current.latestPublishedVersion).toBe('1.0'));
    expect(result.current.selectedNodeId).toBe('ai-1');

    act(() => {
      result.current.startDraftFromPublished();
    });

    expect(result.current.selectedNodeId).toBe(null);
    expect(result.current.currentStatus).toBe('draft');
    expect(result.current.isEditing).toBe(true);
    expect(result.current.flowMeta.forkedFrom).toBe('my-flow@1.0');
  });

  it('round-trips the multirepository flow flag into generated YAML', async () => {
    const { result } = renderHook(
      () => useFlowEditor({ flowId: 'my-flow', isCreateMode: false }),
      { wrapper },
    );

    await flush();
    await waitFor(() => expect(result.current.flowMeta.multirepository).toBe(true));

    const outputYaml = result.current.buildFlowYaml();
    expect(outputYaml).toContain('multirepository: true');
  });

  it.each([
    { label: 'omitted', includeVersion: false, version: undefined, expected: '0.1' },
    { label: 'explicit null', includeVersion: true, version: null, expected: '' },
    { label: 'explicit empty', includeVersion: true, version: '', expected: '' },
  ])('uses presence semantics for $label version on a full load', async ({ includeVersion, version, expected }) => {
    vi.mocked(apiRequest).mockImplementation(async (path: string) => {
      if (path === '/flows/validate') return { valid: true, errors: [], normalized_assignments: {} };
      if (path.startsWith('/skills') || path.startsWith('/subagents') || path === '/settings/mcp-servers') return [];
      if (path === '/flows/version-presence/versions') return [];
      if (path === '/flows/version-presence') {
        const response: Record<string, unknown> = {
          flow_id: 'version-presence',
          title: 'Version presence',
          status: 'published',
          resource_version: 1,
          start_node_id: 'ai-1',
          failure_node_id: 'end-1',
          coding_agent: 'qwen',
          flow_yaml: FLOW_YAML,
        };
        if (includeVersion) response.version = version;
        return response;
      }
      throw new Error(`Unexpected API path: ${path}`);
    });
    const { result } = renderHook(
      () => useFlowEditor({ flowId: 'version-presence', isCreateMode: false }),
      { wrapper },
    );

    await waitFor(() => expect(result.current.flowMeta.flowId).toBe('version-presence'));

    expect(result.current.flowVersion).toBe(expected);
    expect(result.current.baseVersion).toBe(expected);
  });

  it('silently re-imports the empty-canvas snapshot (proposal baseline restore), manual import still validates', async () => {
    const { result } = renderHook(
      () => useFlowEditor({ flowId: 'my-flow', isCreateMode: false }),
      { wrapper },
    );

    await flush();
    await waitFor(() => expect(result.current.latestPublishedVersion).toBe('1.0'));
    act(() => {
      result.current.setNodes(() => []);
    });

    const snapshot = result.current.buildFlowYaml();
    expect(result.current.importFlowYaml(snapshot, { silent: true })).toBe(true);
    expect(result.current.nodes).toEqual([]);
    expect(result.current.importFlowYaml(snapshot)).toBe(false);
  });

  it('preserves max_loop_count on a cyclic on_success transition across editor round-trip', async () => {
    const CYCLIC_FLOW_YAML = `
id: cyclic-flow
version: "1.0"
canonical_name: cyclic-flow@1.0
title: Cyclic Flow
description: Demo cyclic flow
start_node_id: ai-1
failure_node_id: end-1
nodes:
  - id: ai-1
    title: First node
    type: ai
    execution_context: []
    produced_artifacts: []
    expected_mutations: []
    routing_type: static
    on_success:
      transition: ai-1
      max_loop_count: 5
  - id: end-1
    title: End
    type: terminal
    produced_artifacts: []
    expected_mutations: []
`;
    vi.mocked(apiRequest).mockReset();
    vi.mocked(apiRequest).mockImplementation(async (path: string) => {
      if (path === '/flows/validate') return { valid: true, errors: [], normalized_assignments: {} };
      if (path.startsWith('/skills')) {
        return [];
      }
      if (path.startsWith('/subagents')) {
        return [];
      }
      if (path === '/settings/mcp-servers') {
        return [];
      }
      if (path === '/flows/cyclic-flow') {
        return {
          flow_id: 'cyclic-flow',
          title: 'Cyclic Flow',
          description: 'Demo cyclic flow',
          status: 'published',
          version: '1.0',
          resource_version: 1,
          start_node_id: 'ai-1',
          failure_node_id: 'end-1',
          coding_agent: 'qwen',
          canonical_name: 'cyclic-flow@1.0',
          team_code: 'TEAM',
          platform_code: 'FRONT',
          tags: [],
          flow_kind: '',
          risk_level: '',
          scope: 'organization',
          forked_from: '',
          lifecycle_status: 'active',
          publication_status: 'published',
          flow_yaml: CYCLIC_FLOW_YAML,
        };
      }
      if (path === '/flows/cyclic-flow/versions') {
        return [
          {
            flow_id: 'cyclic-flow',
            version: '1.0',
            status: 'published',
            scope: 'organization',
            resource_version: 1,
          },
        ];
      }
      throw new Error(`Unexpected API path: ${path}`);
    });

    const { result } = renderHook(
      () => useFlowEditor({ flowId: 'cyclic-flow', isCreateMode: false }),
      { wrapper },
    );

    await flush();
    await waitFor(() => expect(result.current.latestPublishedVersion).toBe('1.0'));

    const aiNode = result.current.nodes.find((node) => node.id === 'ai-1');
    expect(aiNode).toBeDefined();
    expect(aiNode?.data.onSuccess).toBe('ai-1');
    expect(aiNode?.data.onSuccessMaxLoopCount).toBe(5);

    const outputYaml = result.current.buildFlowYaml();
    const outputNode = outputYaml
      .split('\n  - id: ')
      .find((chunk) => chunk.startsWith('ai-1'));
    expect(outputNode).toBeDefined();
    expect(outputNode).toContain('on_success:');
    expect(outputNode).toContain('max_loop_count: 5');

    const reparsed = parseYaml(`nodes:\n  - id: ${outputNode}`);
    const reparsedNode = reparsed.nodes.find((node: { id: string }) => node.id === 'ai-1');
    expect(reparsedNode.on_success.max_loop_count).toBe(5);
  });

  it('preserves AI node mcp_refs across editor round-trip', async () => {
    const MCP_FLOW_YAML = `
id: mcp-flow
version: "1.0"
canonical_name: mcp-flow@1.0
title: MCP Flow
description: Demo MCP flow
start_node_id: ai-1
failure_node_id: end-1
nodes:
  - id: ai-1
    title: First node
    type: ai
    execution_context: []
    mcp_refs:
      - github
      - docs
    produced_artifacts: []
    expected_mutations: []
    on_success:
      transition: end-1
  - id: end-1
    title: End
    type: terminal
    produced_artifacts: []
    expected_mutations: []
`;
    vi.mocked(apiRequest).mockReset();
    vi.mocked(apiRequest).mockImplementation(async (path: string) => {
      if (path === '/flows/validate') return { valid: true, errors: [], normalized_assignments: {} };
      if (path.startsWith('/skills')) {
        return [];
      }
      if (path.startsWith('/subagents')) {
        return [];
      }
      if (path === '/settings/mcp-servers') {
        return [];
      }
      if (path === '/flows/mcp-flow') {
        return {
          flow_id: 'mcp-flow',
          title: 'MCP Flow',
          description: 'Demo MCP flow',
          status: 'published',
          version: '1.0',
          resource_version: 1,
          start_node_id: 'ai-1',
          failure_node_id: 'end-1',
          coding_agent: 'qwen',
          canonical_name: 'mcp-flow@1.0',
          team_code: 'TEAM',
          platform_code: 'FRONT',
          tags: [],
          flow_kind: '',
          risk_level: '',
          scope: 'organization',
          forked_from: '',
          lifecycle_status: 'active',
          publication_status: 'published',
          flow_yaml: MCP_FLOW_YAML,
        };
      }
      if (path === '/flows/mcp-flow/versions') {
        return [
          {
            flow_id: 'mcp-flow',
            version: '1.0',
            status: 'published',
            scope: 'organization',
            resource_version: 1,
          },
        ];
      }
      throw new Error(`Unexpected API path: ${path}`);
    });

    const { result } = renderHook(
      () => useFlowEditor({ flowId: 'mcp-flow', isCreateMode: false }),
      { wrapper },
    );

    await flush();
    await waitFor(() => expect(result.current.latestPublishedVersion).toBe('1.0'));
    await waitFor(() => expect(result.current.validationErrors).not.toContain('MCP server not found: github'));
    expect(result.current.validationErrors).not.toContain('MCP server not found: docs');

    const aiNode = result.current.nodes.find((node) => node.id === 'ai-1');
    expect(aiNode?.data.mcpRefs).toEqual(['github', 'docs']);
    expect(result.current.buildFlowYaml()).toContain('    mcp_refs:\n      - github\n      - docs');
  });

  it('keeps a project MCP ref after manually importing edited YAML', async () => {
    const { result } = renderHook(
      () => useFlowEditor({ flowId: 'my-flow', isCreateMode: false }),
      { wrapper },
    );

    await flush();
    await waitFor(() => expect(result.current.latestPublishedVersion).toBe('1.0'));

    const editedYaml = FLOW_YAML.replace(
      '    execution_context: []',
      '    execution_context: []\n    mcp_refs:\n      - server-that-does-not-exist',
    );
    act(() => {
      expect(result.current.importFlowYaml(editedYaml, { silent: true })).toBe(true);
    });

    await waitFor(() => expect(result.current.nodes.some((node) => node.data.mcpRefs?.includes('server-that-does-not-exist'))).toBe(true));
    expect(result.current.validationErrors).not.toContain('MCP server not found: server-that-does-not-exist');
  });

  it('escapes YAML special characters so buildFlowYaml() output round-trips', async () => {
    vi.mocked(apiRequest).mockImplementation(async (path: string) => {
      if (path === '/flows/validate') return { valid: true, errors: [], normalized_assignments: {} };
      if (path.startsWith('/skills') || path.startsWith('/subagents') || path === '/settings/mcp-servers') {
        return [];
      }
      if (path === '/flows/escaping-flow') {
        return {
          flow_id: 'escaping-flow',
          title: 'Завершено без импорта (см. run.status: COMPLETED/FAILED)',
          description: 'Demo flow',
          status: 'published',
          version: '1.0',
          resource_version: 1,
          start_node_id: 'ai-1',
          failure_node_id: 'end-1',
          coding_agent: 'qwen',
          canonical_name: 'escaping-flow@1.0',
          team_code: 'TEAM',
          platform_code: 'FRONT',
          tags: [],
          flow_kind: '',
          risk_level: '',
          scope: 'organization',
          forked_from: '',
          lifecycle_status: 'active',
          publication_status: 'published',
          flow_yaml: ESCAPING_FLOW_YAML,
        };
      }
      if (path === '/flows/escaping-flow/versions') {
        return [
          {
            flow_id: 'escaping-flow',
            version: '1.0',
            status: 'published',
            scope: 'organization',
            resource_version: 1,
          },
        ];
      }
      throw new Error(`Unexpected API path: ${path}`);
    });

    const { result } = renderHook(
      () => useFlowEditor({ flowId: 'escaping-flow', isCreateMode: false }),
      { wrapper },
    );

    await flush();
    await waitFor(() => expect(result.current.latestPublishedVersion).toBe('1.0'));

    // Пересобранный YAML обязан оставаться валидным (это тот же путь, что использует Publish).
    const rebuilt = result.current.buildFlowYaml();
    const reparsed = parseYaml(rebuilt) as {
      title: string;
      nodes: Array<{
        id: string;
        title: string;
        skill_refs?: string[];
        produced_artifacts?: Array<{ path: string }>;
      }>;
    };

    expect(reparsed.title).toBe('Завершено без импорта (см. run.status: COMPLETED/FAILED)');
    const aiNode = reparsed.nodes.find((node) => node.id === 'ai-1');
    expect(aiNode?.title).toBe('Шаг: подготовка');
    expect(aiNode?.produced_artifacts?.[0]?.path).toBe('**/test-cases/*/test-cases.md');
    // "null" должен остаться строкой, а не превратиться в null при повторном парсинге.
    expect(aiNode?.skill_refs).toEqual(['*glob-skill', 'null']);

    // Пересборка идемпотентна.
    expect(result.current.buildFlowYaml()).toBe(rebuilt);
  });

  it('lets route B own editor state when the older route A load resolves last', async () => {
    const flowA = deferred<Record<string, unknown>>();
    const flowB = deferred<Record<string, unknown>>();
    vi.mocked(apiRequest).mockImplementation(async (path: string) => {
      if (path === '/flows/validate') return { valid: true, errors: [], normalized_assignments: {} };
      if (path.startsWith('/skills') || path.startsWith('/subagents') || path === '/settings/mcp-servers') return [];
      if (path.endsWith('/versions')) return [];
      if (path === '/flows/flow-a') return flowA.promise;
      if (path === '/flows/flow-b') return flowB.promise;
      throw new Error(`Unexpected API path: ${path}`);
    });
    const { result, rerender } = renderHook(
      ({ flowId }) => useFlowEditor({ flowId, isCreateMode: false }),
      { wrapper, initialProps: { flowId: 'flow-a' } },
    );

    rerender({ flowId: 'flow-b' });
    expect(result.current.flowMeta.flowId).not.toBe('flow-a');
    await act(async () => {
      flowB.resolve({
        flow_id: 'flow-b', title: 'Flow B', version: '2.0', status: 'published',
        resource_version: 2, flow_yaml: 'nodes: []\n', start_node_id: '',
      });
      await flowB.promise;
    });
    await waitFor(() => expect(result.current.flowMeta.flowId).toBe('flow-b'));

    await act(async () => {
      flowA.resolve({
        flow_id: 'flow-a', title: 'Flow A', version: '1.0', status: 'published',
        resource_version: 1, flow_yaml: 'nodes: []\n', start_node_id: '',
      });
      await flowA.promise;
    });

    expect(result.current.flowMeta.flowId).toBe('flow-b');
    expect(result.current.flowMeta.title).toBe('Flow B');
    expect(result.current.flowVersion).toBe('2.0');
  });

  it('does not apply a route load after switching into create mode', async () => {
    const flowA = deferred<Record<string, unknown>>();
    vi.mocked(apiRequest).mockImplementation(async (path: string) => {
      if (path === '/flows/validate') return { valid: true, errors: [], normalized_assignments: {} };
      if (path.startsWith('/skills') || path.startsWith('/subagents') || path === '/settings/mcp-servers') return [];
      if (path.endsWith('/versions')) return [];
      if (path === '/flows/flow-a') return flowA.promise;
      throw new Error(`Unexpected API path: ${path}`);
    });
    const { result, rerender } = renderHook(
      ({ flowId, create }) => useFlowEditor({ flowId, isCreateMode: create }),
      { wrapper, initialProps: { flowId: 'flow-a', create: false } },
    );

    rerender({ flowId: 'create', create: true });
    await act(async () => {
      flowA.resolve({
        flow_id: 'flow-a', title: 'Stale A', version: '1.0', status: 'published',
        resource_version: 1, flow_yaml: 'nodes: []\n', start_node_id: '',
      });
      await flowA.promise;
    });

    expect(result.current.flowMeta).toEqual(emptyFlow);
    expect(result.current.flowVersion).toBe('0.1');
    expect(result.current.currentStatus).toBe('draft');
  });

  it('lets the latest same-route reload win', async () => {
    const initial = deferred<Record<string, unknown>>();
    const older = deferred<Record<string, unknown>>();
    const newer = deferred<Record<string, unknown>>();
    const loads = [initial, older, newer];
    let loadIndex = 0;
    vi.mocked(apiRequest).mockImplementation(async (path: string) => {
      if (path === '/flows/validate') return { valid: true, errors: [], normalized_assignments: {} };
      if (path.startsWith('/skills') || path.startsWith('/subagents') || path === '/settings/mcp-servers') return [];
      if (path.endsWith('/versions')) return [];
      if (path === '/flows/flow-a') return loads[loadIndex++]?.promise;
      throw new Error(`Unexpected API path: ${path}`);
    });
    const { result } = renderHook(
      () => useFlowEditor({ flowId: 'flow-a', isCreateMode: false }),
      { wrapper },
    );
    await waitFor(() => expect(loadIndex).toBe(1));
    let olderCompletion!: Promise<boolean>;
    let newerCompletion!: Promise<boolean>;
    act(() => {
      olderCompletion = result.current.cancelEdit();
      newerCompletion = result.current.cancelEdit();
    });

    await act(async () => {
      newer.resolve({
        flow_id: 'flow-a', title: 'Newest', version: '3.0', status: 'published',
        resource_version: 3, flow_yaml: 'nodes: []\n', start_node_id: '',
      });
      await expect(newerCompletion).resolves.toBe(true);
    });
    await act(async () => {
      older.resolve({
        flow_id: 'flow-a', title: 'Older', version: '2.0', status: 'published',
        resource_version: 2, flow_yaml: 'nodes: []\n', start_node_id: '',
      });
      await expect(olderCompletion).resolves.toBe(false);
      initial.resolve({
        flow_id: 'flow-a', title: 'Initial', version: '1.0', status: 'published',
        resource_version: 1, flow_yaml: 'nodes: []\n', start_node_id: '',
      });
      await initial.promise;
    });

    expect(result.current.flowMeta.title).toBe('Newest');
    expect(result.current.flowVersion).toBe('3.0');
  });

  it('suppresses a load error after unmount', async () => {
    const pending = deferred<Record<string, unknown>>();
    const errorSpy = vi.spyOn(message, 'errorFrom');
    vi.mocked(apiRequest).mockImplementation(async (path: string) => {
      if (path === '/flows/validate') return { valid: true, errors: [], normalized_assignments: {} };
      if (path.startsWith('/skills') || path.startsWith('/subagents') || path === '/settings/mcp-servers') return [];
      if (path.endsWith('/versions')) return [];
      if (path === '/flows/flow-a') return pending.promise;
      throw new Error(`Unexpected API path: ${path}`);
    });
    const { unmount } = renderHook(
      () => useFlowEditor({ flowId: 'flow-a', isCreateMode: false }),
      { wrapper },
    );
    await waitFor(() => expect(apiRequest).toHaveBeenCalledWith('/flows/flow-a'));

    unmount();
    await act(async () => {
      pending.reject(new Error('stale load failure'));
      await expect(pending.promise).rejects.toThrow('stale load failure');
    });

    expect(errorSpy).not.toHaveBeenCalled();
    errorSpy.mockRestore();
  });
});

describe('server validation in the editor lifecycle', () => {
  const raw = `id: test-flow\ntitle: Test\nstart_node_id: review\nfailure_node_id: done\nnodes:\n  - id: review\n    type: human_approval\n    title: Review\n    assignee: FutureRole\n    allowed_roles: null\n    on_approve: {transition: done}\n    on_rework: {transition: done}\n  - id: done\n    type: terminal\n    title: Done`;
  const approved = { valid: true, errors: [], normalized_assignments: { review: { assignee: 'ServerRole' } } };
  beforeEach(() => {
    vi.mocked(apiRequest).mockReset().mockImplementation(async path => path === '/flows/validate' ? approved : []);
  });
  it('validates raw imports, shows node/field errors and does not discard legacy YAML', async () => {
    vi.mocked(apiRequest).mockImplementation(async (path, opts) => {
      if (path !== '/flows/validate') return [];
      const yaml = JSON.parse(String(opts?.body)).flow_yaml as string;
      return yaml.includes('allowed_roles') ? { valid: false, errors: ['Node review: invalid allowed_roles value=null'], normalized_assignments: {} } : approved;
    });
    const { result } = renderHook(() => useFlowEditor({ flowId: undefined, isCreateMode: true }), { wrapper });
    act(() => { expect(result.current.importFlowYaml(raw, { silent: true })).toBe(true); });
    await waitFor(() => expect(result.current.validationErrors).toContain('Node review: invalid allowed_roles value=null'));
    expect(result.current.validationIssues).toContainEqual({
      message: 'Node review: invalid allowed_roles value=null', nodeId: 'review', fromServer: true,
    });
    expect(result.current.rawFlowYaml).toBe(raw);
    expect(parseYaml(result.current.buildFlowYaml()).nodes[0].allowed_roles).toBeNull();
  });
  it('imports camel-case legacy approval roles intact and presents the backend rejection', async () => {
    const legacy = raw.replace('allowed_roles: null', 'allowedRoles: [TEAM_MEMBER]');
    vi.mocked(apiRequest).mockImplementation(async (path, opts) => {
      if (path !== '/flows/validate') return [];
      const submitted = JSON.parse(String(opts?.body)).flow_yaml as string;
      return submitted.includes('allowedRoles:')
        ? { valid: false, errors: ['Node review: human_approval allowedRoles is unsupported'], normalized_assignments: {} }
        : approved;
    });
    const { result } = renderHook(() => useFlowEditor({ flowId: undefined, isCreateMode: true }), { wrapper });
    act(() => { expect(result.current.importFlowYaml(legacy, { silent: true })).toBe(true); });
    await waitFor(() => expect(result.current.validationErrors).toContain('Node review: human_approval allowedRoles is unsupported'));
    expect(result.current.rawFlowYaml).toBe(legacy);
    expect(parseYaml(result.current.buildFlowYaml()).nodes[0].allowedRoles).toEqual(['TEAM_MEMBER']);
  });
  it('validates graph edits and raw YAML revisions without applying stale normalization', async () => {
    const pending = deferred<typeof approved>();
    vi.mocked(apiRequest).mockImplementation(async (path, opts) => {
      if (path !== '/flows/validate') return [];
      return JSON.parse(String(opts?.body)).flow_yaml.includes('FutureRole') ? pending.promise : approved;
    });
    const { result } = renderHook(() => useFlowEditor({ flowId: undefined, isCreateMode: true }), { wrapper });
    act(() => { result.current.importFlowYaml(raw, { silent: true }); });
    await flush();
    act(() => { result.current.setValidationDraft('nodes: ['); });
    await waitFor(() => expect(vi.mocked(apiRequest).mock.calls.some(([path, opts]) => path === '/flows/validate' && JSON.parse(String(opts?.body)).flow_yaml === 'nodes: [')).toBe(true));
    await act(async () => { pending.resolve({ ...approved, normalized_assignments: { review: { assignee: 'StaleRole' } } }); });
    expect(result.current.normalizedAssignments.review?.assignee).toBe('ServerRole');
    act(() => { result.current.setNodes(nodes => nodes.map(node => node.id === 'review' ? { ...node, data: { ...node.data, assignee: 'EditedRole' } } : node)); });
    await waitFor(() => expect(vi.mocked(apiRequest).mock.calls.some(([path, opts]) => path === '/flows/validate' && JSON.parse(String(opts?.body)).flow_yaml.includes('EditedRole'))).toBe(true));
    expect(parseYaml(result.current.buildFlowYaml()).nodes[0].assignee).toBe('EditedRole');
  });
  it('retains raw drafts on forbidden validation and retries explicitly', async () => {
    let fail = true;
    vi.mocked(apiRequest).mockImplementation(async path => {
      if (path !== '/flows/validate') return [];
      if (fail) throw new Error('Forbidden');
      return approved;
    });
    const { result } = renderHook(() => useFlowEditor({ flowId: undefined, isCreateMode: true }), { wrapper });
    act(() => { result.current.importFlowYaml(raw, { silent: true }); });
    await waitFor(() => expect(result.current.validationError).toBe('Forbidden'));
    expect(result.current.rawFlowYaml).toBe(raw);
    expect(result.current.normalizedAssignments).toEqual({});
    fail = false;
    act(() => result.current.retryValidation());
    await waitFor(() => expect(result.current.validationError).toBeNull());
    expect(result.current.normalizedAssignments.review?.assignee).toBe('ServerRole');
    expect(result.current.rawFlowYaml).toBe(raw);
  });
});

describe('catalog editor capability authority', () => {
  it.each([
    { role: 'DEV', allowed: false },
    { role: 'ADMIN', allowed: false },
    { role: 'NewServerRole', allowed: true },
  ])('requests catalog drafts only with edit capability ($role: $allowed)', async ({ role, allowed }) => {
    authState.user = { username: 'viewer', roles: [role], permissions: { catalog_edit: allowed } };
    vi.mocked(apiRequest).mockReset().mockImplementation(async path => path === '/flows/validate'
      ? { valid: true, errors: [], normalized_assignments: {} } : []);

    renderHook(() => useFlowEditor({ flowId: undefined, isCreateMode: true }), { wrapper });
    await flush();

    const suffix = allowed ? '?include_drafts=true' : '';
    expect(apiRequest).toHaveBeenCalledWith(`/skills${suffix}`);
    expect(apiRequest).toHaveBeenCalledWith(`/subagents${suffix}`);
    if (!allowed) {
      expect(apiRequest).not.toHaveBeenCalledWith('/skills?include_drafts=true');
      expect(apiRequest).not.toHaveBeenCalledWith('/subagents?include_drafts=true');
    }
  });

  it.each([true, false])('retains metadata, nodes and raw YAML when capability is revoked and restored (create: %s)', async (create) => {
    vi.mocked(apiRequest).mockReset().mockImplementation(async path => {
      if (path === '/flows/validate') return { valid: true, errors: [], normalized_assignments: {} };
      if (path === '/flows/my-flow') return { flow_id: 'my-flow', title: 'Saved flow', version: '1.0', status: 'draft', resource_version: 7, flow_yaml: FLOW_YAML };
      return [];
    });
    const { result, rerender } = renderHook(() => useFlowEditor({ flowId: create ? undefined : 'my-flow', isCreateMode: create }), { wrapper });
    if (!create) await waitFor(() => expect(result.current.flowMeta.flowId).toBe('my-flow'));
    act(() => {
      result.current.setIsEditing(true);
      result.current.importFlowYaml(FLOW_YAML, { silent: true });
      result.current.updateFlowMeta({ title: 'Unsaved title' });
      result.current.setNodes(nodes => nodes.map(node => ({ ...node, data: { ...node.data, title: 'Unsaved node' } })));
      result.current.setValidationDraft('nodes: [');
    });
    const nodes = result.current.nodes;
    authState.user = { username: 'editor', roles: ['ADMIN'], permissions: { catalog_edit: false } };
    rerender();
    expect(result.current.isReadOnly).toBe(true);
    expect(result.current.flowMeta.title).toBe('Unsaved title');
    expect(result.current.nodes).toEqual(nodes);
    expect(result.current.rawFlowYaml).toBe(FLOW_YAML);
    await act(async () => { expect(await result.current.saveFlow({ publish: false })).toBe(false); });
    authState.user = { username: 'editor', roles: ['ADMIN'], permissions: { catalog_edit: true } };
    rerender();
    expect(result.current.isReadOnly).toBe(false);
    expect(result.current.flowMeta.title).toBe('Unsaved title');
    expect(result.current.nodes).toEqual(nodes);
    expect(result.current.rawFlowYaml).toBe(FLOW_YAML);
  });

  it.each(['actor', 'session'])('does not carry create drafts into a different %s', async change => {
    vi.mocked(apiRequest).mockReset().mockImplementation(async path => path === '/flows/validate' ? { valid: true, errors: [], normalized_assignments: {} } : []);
    const { result, rerender } = renderHook(() => useFlowEditor({ flowId: undefined, isCreateMode: true }), { wrapper });
    act(() => { result.current.importFlowYaml(FLOW_YAML, { silent: true }); });
    if (change === 'actor') authState.user = { ...authState.user!, username: 'another-editor' };
    else authState.token = 'session-b';
    rerender();
    expect(result.current.flowMeta).toEqual(emptyFlow);
    expect(result.current.nodes).toEqual([]);
    expect(result.current.rawFlowYaml).toBe('');
    await flush();
  });

  it.each([{ role: 'ADMIN', allowed: false }, { role: 'NewServerRole', allowed: true }])('uses server capability with contradictory role $role', async ({ role, allowed }) => {
    authState.user = { username: 'editor', roles: [role], permissions: { catalog_edit: allowed } };
    vi.mocked(apiRequest).mockReset().mockImplementation(async path => path === '/flows/validate' ? { valid: true, errors: [], normalized_assignments: {} } : []);
    const { result } = renderHook(() => useFlowEditor({ flowId: undefined, isCreateMode: true }), { wrapper });
    act(() => result.current.setIsEditing(true));
    expect(result.current.canManageCatalog).toBe(allowed);
    expect(result.current.isReadOnly).toBe(!allowed);
    await flush();
  });
});
});
