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
