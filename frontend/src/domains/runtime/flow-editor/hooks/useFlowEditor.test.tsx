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

import { apiRequest } from '@shared/index';
import { useFlowEditor } from './useFlowEditor';

vi.mock('@shared/index', async () => {
  const actual = await vi.importActual<typeof import('@shared/index')>('@shared/index');
  return {
    ...actual,
    apiRequest: vi.fn(),
    useAuth: () => ({ user: { roles: ['ADMIN'] }, loading: false }),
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

describe('useFlowEditor', () => {
  beforeEach(() => {
    vi.mocked(apiRequest).mockReset();
    vi.mocked(apiRequest).mockImplementation(async (path: string) => {
      if (path === '/skills') {
        return [];
      }
      if (path === '/subagents') {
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
      if (path === '/skills') {
        return [];
      }
      if (path === '/subagents') {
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
      if (path === '/skills') {
        return [];
      }
      if (path === '/subagents') {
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

    const aiNode = result.current.nodes.find((node) => node.id === 'ai-1');
    expect(aiNode?.data.mcpRefs).toEqual(['github', 'docs']);
    expect(result.current.buildFlowYaml()).toContain('    mcp_refs:\n      - github\n      - docs');
  });
  it('escapes YAML special characters so buildFlowYaml() output round-trips', async () => {
    vi.mocked(apiRequest).mockImplementation(async (path: string) => {
      if (path === '/skills' || path === '/subagents' || path === '/settings/mcp-servers') {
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
});
