import { describe, it, expect, vi, beforeEach } from 'vitest';
import { renderHook, act, waitFor } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { parse as parseYaml } from 'yaml';
import { apiRequest } from '../api/request.js';
import { useFlowEditor } from './useFlowEditor.js';

vi.mock('../api/request.js', () => ({ apiRequest: vi.fn() }));
vi.mock('../auth/AuthContext.jsx', () => ({
  useAuth: () => ({ user: { roles: ['ADMIN'] } }),
}));
vi.mock('../theme/ThemeContext.jsx', () => ({
  useThemeMode: () => ({ isDark: false }),
}));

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

function wrapper({ children }) {
  return <MemoryRouter>{children}</MemoryRouter>;
}

async function flush() {
  await act(async () => {
    await Promise.resolve();
    await Promise.resolve();
  });
}

describe('useFlowEditor', () => {
  beforeEach(() => {
    apiRequest.mockReset();
    apiRequest.mockImplementation(async (path) => {
      if (path === '/skills') {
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
    expect(result.current.versionOptions).toEqual([
      expect.objectContaining({ value: '1.0', status: 'published' }),
    ]);
  });

  it('discards an unsaved new draft by reloading the latest published version', async () => {
    apiRequest.mockReset();
    apiRequest.mockImplementation(async (path) => {
      if (path === '/skills' || path === '/subagents') {
        return [];
      }
      if (path === '/flows/my-flow' || path === '/flows/my-flow/versions/1.0') {
        return {
          flow_id: 'my-flow',
          title: 'Published Flow',
          description: 'Published description',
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
      if (path === '/flows/my-flow/versions/1.1') {
        throw new Error('Flow version not found: my-flow@1.1');
      }
      throw new Error(`Unexpected API path: ${path}`);
    });

    const { result } = renderHook(
      () => useFlowEditor({ flowId: 'my-flow', isCreateMode: false }),
      { wrapper },
    );

    await flush();
    await waitFor(() => expect(result.current.latestPublishedVersion).toBe('1.0'));

    await act(async () => {
      await result.current.startDraftFromPublished();
    });
    expect(result.current.flowVersion).toBe('1.1');

    await act(async () => {
      await result.current.cancelEdit();
    });

    expect(apiRequest).toHaveBeenCalledWith('/flows/my-flow/versions/1.0');
    expect(apiRequest).not.toHaveBeenCalledWith('/flows/my-flow/versions/1.1');
    expect(result.current.flowVersion).toBe('1.0');
    expect(result.current.currentStatus).toBe('published');
    expect(result.current.isEditing).toBe(false);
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

  it('round-trips ai node mcp refs into generated YAML', async () => {
    const { result } = renderHook(
      () => useFlowEditor({ flowId: 'my-flow', isCreateMode: false }),
      { wrapper },
    );

    await flush();
    await waitFor(() => expect(result.current.nodes.length).toBe(2));

    act(() => {
      const applied = result.current.importFlowYaml(FLOW_YAML.replace(
        '    execution_context: []',
        '    execution_context: []\n    mcp_refs:\n      - github\n      - docs',
      ), { silent: true });
      expect(applied).toBe(true);
    });

    const aiNode = result.current.nodes.find((node) => node.id === 'ai-1');
    expect(aiNode.data.mcpRefs).toEqual(['github', 'docs']);
    expect(result.current.buildFlowYaml()).toContain('    mcp_refs:\n      - github\n      - docs');
  });

  it('applies text-only YAML edits without relayout when preservePositionsIfStructureUnchanged is set', async () => {
    const { result } = renderHook(
      () => useFlowEditor({ flowId: 'my-flow', isCreateMode: false }),
      { wrapper },
    );

    await flush();
    await waitFor(() => expect(result.current.nodes.length).toBe(2));

    const originalPosition = result.current.nodes.find((node) => node.id === 'ai-1').position;
    const textOnlyYaml = FLOW_YAML.replace('First node', 'First node (renamed)');

    act(() => {
      const applied = result.current.importFlowYaml(textOnlyYaml, {
        silent: true,
        preservePositionsIfStructureUnchanged: true,
      });
      expect(applied).toBe(true);
    });

    const updatedNode = result.current.nodes.find((node) => node.id === 'ai-1');
    expect(updatedNode.data.title).toBe('First node (renamed)');
    expect(updatedNode.position).toEqual(originalPosition);
  });

  it('relays out the graph when preservePositionsIfStructureUnchanged is set but the structure changed', async () => {
    const { result } = renderHook(
      () => useFlowEditor({ flowId: 'my-flow', isCreateMode: false }),
      { wrapper },
    );

    await flush();
    await waitFor(() => expect(result.current.nodes.length).toBe(2));

    const structuralYaml = FLOW_YAML
      .replace(
        '    on_success:\n      transition: end-1\n',
        '    on_success:\n      transition: ai-2\n',
      )
      .replace(
        '  - id: end-1',
        [
          '  - id: ai-2',
          '    title: Second node',
          '    type: ai',
          '    execution_context: []',
          '    produced_artifacts: []',
          '    expected_mutations: []',
          '    on_success:',
          '      transition: end-1',
          '  - id: end-1',
        ].join('\n'),
      );

    act(() => {
      const applied = result.current.importFlowYaml(structuralYaml, {
        silent: true,
        preservePositionsIfStructureUnchanged: true,
      });
      expect(applied).toBe(true);
    });

    expect(result.current.nodes.map((node) => node.id)).toEqual(['ai-1', 'ai-2', 'end-1']);
  });

  it('reloads the saved draft when cancelling editing', async () => {
    apiRequest.mockReset();
    apiRequest.mockImplementation(async (path) => {
      if (path === '/skills' || path === '/subagents') {
        return [];
      }
      if (path === '/flows/my-flow') {
        return {
          flow_id: 'my-flow',
          title: 'Saved Draft',
          description: 'Saved draft description',
          status: 'draft',
          version: '1.1',
          resource_version: 9,
          start_node_id: 'ai-1',
          failure_node_id: 'end-1',
          coding_agent: 'qwen',
          canonical_name: 'my-flow@1.1',
          team_code: 'TEAM',
          platform_code: 'FRONT',
          tags: [],
          flow_kind: '',
          risk_level: '',
          scope: 'organization',
          forked_from: 'my-flow@1.0',
          lifecycle_status: 'active',
          publication_status: 'draft',
          flow_yaml: FLOW_YAML.replace('version: "1.0"', 'version: "1.1"'),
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
          {
            flow_id: 'my-flow',
            version: '1.1',
            status: 'draft',
            scope: 'organization',
            resource_version: 9,
          },
        ];
      }
      if (path === '/flows/my-flow/versions/1.1') {
        return {
          flow_id: 'my-flow',
          title: 'Saved Draft',
          description: 'Saved draft description',
          status: 'draft',
          version: '1.1',
          resource_version: 9,
          start_node_id: 'ai-1',
          failure_node_id: 'end-1',
          coding_agent: 'qwen',
          canonical_name: 'my-flow@1.1',
          team_code: 'TEAM',
          platform_code: 'FRONT',
          tags: [],
          flow_kind: '',
          risk_level: '',
          scope: 'organization',
          forked_from: 'my-flow@1.0',
          lifecycle_status: 'active',
          publication_status: 'draft',
          flow_yaml: FLOW_YAML.replace('version: "1.0"', 'version: "1.1"'),
        };
      }
      throw new Error(`Unexpected API path: ${path}`);
    });

    const { result } = renderHook(
      () => useFlowEditor({ flowId: 'my-flow', isCreateMode: false }),
      { wrapper },
    );

    await flush();
    await waitFor(() => expect(result.current.flowVersion).toBe('1.1'));

    act(() => {
      result.current.updateFlowMeta({ title: 'Unsaved title' });
    });
    expect(result.current.flowMeta.title).toBe('Unsaved title');

    await act(async () => {
      await result.current.cancelEdit();
    });

    expect(apiRequest).toHaveBeenCalledWith('/flows/my-flow/versions/1.1');
    expect(result.current.flowMeta.title).toBe('Saved Draft');
    expect(result.current.isEditing).toBe(false);
  });

  it('opens an existing draft instead of editing from a published version state', async () => {
    apiRequest.mockReset();
    apiRequest.mockImplementation(async (path) => {
      if (path === '/skills' || path === '/subagents') {
        return [];
      }
      if (path === '/flows/my-flow') {
        return {
          flow_id: 'my-flow',
          title: 'Published Flow',
          description: 'Published description',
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
          scope: 'team',
          forked_from: '',
          lifecycle_status: 'active',
          publication_status: 'published',
          flow_yaml: FLOW_YAML,
        };
      }
      if (path === '/flows/my-flow/versions') {
        return [
          {
            flow_id: 'my-flow',
            version: '1.1',
            status: 'draft',
            publication_status: 'draft',
            scope: 'organization',
            resource_version: 9,
          },
          {
            flow_id: 'my-flow',
            version: '1.0',
            status: 'published',
            publication_status: 'published',
            scope: 'team',
            resource_version: 7,
          },
        ];
      }
      if (path === '/flows/my-flow/versions/1.1') {
        return {
          flow_id: 'my-flow',
          title: 'Existing Draft',
          description: 'Existing draft description',
          status: 'draft',
          version: '1.1',
          resource_version: 9,
          start_node_id: 'ai-1',
          failure_node_id: 'end-1',
          coding_agent: 'qwen',
          canonical_name: 'my-flow@1.1',
          team_code: 'TEAM',
          platform_code: 'FRONT',
          tags: [],
          flow_kind: '',
          risk_level: '',
          scope: 'organization',
          forked_from: 'my-flow@1.0',
          lifecycle_status: 'active',
          publication_status: 'draft',
          flow_yaml: FLOW_YAML.replace('version: "1.0"', 'version: "1.1"'),
        };
      }
      throw new Error(`Unexpected API path: ${path}`);
    });

    const { result } = renderHook(
      () => useFlowEditor({ flowId: 'my-flow', isCreateMode: false }),
      { wrapper },
    );

    await flush();
    await waitFor(() => expect(result.current.flowMeta.publicationStatus).toBe('published'));
    await waitFor(() => expect(result.current.draftForMajor?.value).toBe('1.1'));

    await act(async () => {
      await result.current.startDraftFromPublished();
    });

    expect(apiRequest).toHaveBeenCalledWith('/flows/my-flow/versions/1.1');
    expect(result.current.flowVersion).toBe('1.1');
    expect(result.current.flowMeta.title).toBe('Existing Draft');
    expect(result.current.flowMeta.publicationStatus).toBe('draft');
    expect(result.current.canEditCurrentDraft).toBe(true);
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
    apiRequest.mockReset();
    apiRequest.mockImplementation(async (path) => {
      if (path === '/skills') {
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
    expect(aiNode.data.onSuccess).toBe('ai-1');
    expect(aiNode.data.onSuccessMaxLoopCount).toBe(5);

    const outputYaml = result.current.buildFlowYaml();
    const outputNode = outputYaml
      .split('\n  - id: ')
      .find((chunk) => chunk.startsWith('ai-1'));
    expect(outputNode).toContain('on_success:');
    expect(outputNode).toContain('max_loop_count: 5');

    const reparsed = parseYaml(`nodes:\n  - id: ${outputNode}`);
    const reparsedNode = reparsed.nodes.find((node) => node.id === 'ai-1');
    expect(reparsedNode.on_success.max_loop_count).toBe(5);
  });
});
