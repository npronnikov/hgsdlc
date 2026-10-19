/**
 * Перенос frontend/src/hooks/useFlowEditor.test.jsx.
 *
 * В v1 тест покрывал монолитный useFlowEditor (1346 строк). В v2 он разложен на 5
 * под-хуков (catalog/versions/nodes/yaml/publication) + композитор useFlowEditor,
 * владеющий корневым state. Публичный контракт `useFlowEditor()` сохранён 1:1, поэтому
 * v1-assertions работают без правок.
 *
 * Мокируется только транспорт: apiRequest в @shared/index заменяется на vi.fn,
 * остальное (@shared/auth, @shared/theme, @shared/ui/notifications) — реальные имплементации,
 * чтобы весь editor-pipeline (loadFlow → parseFlowYaml → useFlowNodes/useFlowYaml) шёл честно.
 */
import { describe, it, expect, vi, beforeEach } from 'vitest';
import { renderHook, act, waitFor } from '@testing-library/react';
import type { ReactNode } from 'react';
import { MemoryRouter } from 'react-router-dom';
import { parse as parseYaml } from 'yaml';

import { apiRequest, message } from '@shared/index';
import { emptyFlow } from '../model';
import { useFlowEditor } from './useFlowEditor';

const authState = vi.hoisted(() => ({ token: 'session-a', user: { username: 'editor', roles: ['ADMIN'], permissions: { catalog_edit: true } } }));
beforeEach(() => { authState.token = 'session-a'; authState.user = { username: 'editor', roles: ['ADMIN'], permissions: { catalog_edit: true } }; });

vi.mock('@shared/index', async () => {
  const actual = await vi.importActual<typeof import('@shared/index')>('@shared/index');
  return {
    ...actual,
    apiRequest: vi.fn(),
    useAuth: () => ({ user: authState.user, token: authState.token, loading: false }),
    useThemeMode: () => ({ isDark: false }),
  };
});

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
    await waitFor(() => expect(result.current.validationErrors).toEqual(expect.arrayContaining([
      'MCP server not found: github',
      'MCP server not found: docs',
    ])));

    const aiNode = result.current.nodes.find((node) => node.id === 'ai-1');
    expect(aiNode?.data.mcpRefs).toEqual(['github', 'docs']);
    expect(result.current.buildFlowYaml()).toContain('    mcp_refs:\n      - github\n      - docs');
  });

  it('validates a missing MCP ref after manually importing edited YAML', async () => {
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

    await waitFor(() => expect(result.current.validationErrors).toContain(
      'MCP server not found: server-that-does-not-exist',
    ));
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
    expect(result.current.validationIssues).toContainEqual({ message: 'Node review: invalid allowed_roles value=null', nodeId: 'review' });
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
    if (change === 'actor') authState.user = { ...authState.user, username: 'another-editor' };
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
