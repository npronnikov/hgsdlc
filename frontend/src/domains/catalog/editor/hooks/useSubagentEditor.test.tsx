import { act, renderHook, waitFor } from '@testing-library/react';
import { beforeEach, expect, it, vi } from 'vitest';
import { apiRequest } from '@shared/index';
import { fetchRuntimeSettings } from '@shared/api/lookups';
import { loadSubagent } from '../api/subagentApi';
import { useSubagentEditor } from './useSubagentEditor';

const t = (key: string) => key;
vi.mock('@shared/hooks/useCodingAgents', () => {
  const agents = [
    { id: 'structured-agent', label: 'Structured agent', subagent_language: 'toml', subagent_file_extension: '.structured', settings_path: '', mcp_preview_supported: false },
    { id: 'markdown-agent', label: 'Markdown agent', subagent_language: 'markdown', subagent_file_extension: '.text', settings_path: '', mcp_preview_supported: false },
  ];
  return { useCodingAgents: () => ({ agents }) };
});
vi.mock('react-i18next', () => ({ useTranslation: () => ({ t }) }));
vi.mock('@shared/index', async () => ({
  ...await vi.importActual<typeof import('@shared/index')>('@shared/index'),
  apiRequest: vi.fn(),
  useAuth: () => ({ user: {} }),
  canEditCatalog: () => true,
  message: { success: vi.fn(), error: vi.fn(), errorFrom: vi.fn() },
}));
vi.mock('@shared/api/lookups', async () => ({
  ...await vi.importActual<typeof import('@shared/api/lookups')>('@shared/api/lookups'),
  fetchRuntimeSettings: vi.fn(),
}));

beforeEach(() => {
  vi.clearAllMocks();
  vi.mocked(apiRequest).mockResolvedValue([] as never);
  vi.mocked(fetchRuntimeSettings).mockResolvedValue({ coding_agent: 'structured-agent' });
});

it('uses the runtime agent and its definition format for a new subagent', async () => {
  const { result } = renderHook(() => useSubagentEditor({ isCreateRoute: true }));

  await waitFor(() => expect(result.current.codingAgent).toBe('structured-agent'));

  expect(result.current.editorLanguage).toBe('toml');
  expect(result.current.definitionContent).toBe('');
});

it('preserves an agent selected while the runtime default is loading', async () => {
  let resolveSettings!: (value: { coding_agent: string }) => void;
  vi.mocked(fetchRuntimeSettings).mockReturnValue(new Promise((resolve) => { resolveSettings = resolve; }));
  const { result } = renderHook(() => useSubagentEditor({ isCreateRoute: true }));
  act(() => result.current.setCodingAgent('markdown-agent'));

  await act(async () => { resolveSettings({ coding_agent: 'structured-agent' }); });

  expect(result.current.codingAgent).toBe('markdown-agent');
  expect(result.current.editorLanguage).toBe('markdown');
});

it('does not invent an agent when it is missing from a saved subagent', async () => {
  vi.mocked(apiRequest).mockResolvedValue({ subagent_id: 'existing' } as never);

  expect((await loadSubagent('existing')).codingAgent).toBe('');
});

it('preserves the agent of an existing subagent', async () => {
  vi.mocked(apiRequest).mockImplementation(async (path) => path === '/subagents/existing'
    ? { subagent_id: 'existing', coding_agent: 'saved-agent', definition_content: 'saved-definition' } as never
    : [] as never);
  const { result } = renderHook(() => useSubagentEditor({ subagentIdParam: 'existing', isCreateRoute: false }));

  await waitFor(() => expect(result.current.selectedSubagentId).toBe('existing'));

  expect(result.current.codingAgent).toBe('saved-agent');
  expect(result.current.definitionContent).toBe('saved-definition');
});

it('preserves the definition when switching agents and updates the editor format', async () => {
  const { result } = renderHook(() => useSubagentEditor({ isCreateRoute: true }));
  await waitFor(() => expect(result.current.codingAgent).toBe('structured-agent'));
  act(() => result.current.setDefinitionContent('developer_instructions = "backend template"'));

  act(() => result.current.setCodingAgent('markdown-agent'));

  expect(result.current.codingAgent).toBe('markdown-agent');
  expect(result.current.editorLanguage).toBe('markdown');
  expect(result.current.definitionFileExtension).toBe('.text');
  expect(result.current.definitionContent).toBe('developer_instructions = "backend template"');
  expect(vi.mocked(apiRequest).mock.calls.map(([path]) => path)).toEqual(['/subagents/tags']);
});

it('keeps an empty saved definition empty', async () => {
  vi.mocked(apiRequest).mockImplementation(async (path) => path === '/subagents/existing'
    ? { subagent_id: 'existing', coding_agent: 'structured-agent', definition_content: '' } as never
    : [] as never);
  const { result } = renderHook(() => useSubagentEditor({ subagentIdParam: 'existing', isCreateRoute: false }));

  await waitFor(() => expect(result.current.selectedSubagentId).toBe('existing'));

  expect(result.current.definitionContent).toBe('');
});
