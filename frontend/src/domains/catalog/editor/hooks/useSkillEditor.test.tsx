import { act, renderHook, waitFor } from '@testing-library/react';
import { Modal } from 'antd';
import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import { apiRequest } from '@shared/index';
import { useSkillEditor } from './useSkillEditor';

const t = (key: string) => key;
vi.mock('react-i18next', () => ({ useTranslation: () => ({ t }) }));
vi.mock('@shared/index', async () => ({
  ...await vi.importActual<typeof import('@shared/index')>('@shared/index'),
  apiRequest: vi.fn(),
  useAuth: () => ({ user: {} }),
  canEditCatalog: () => true,
  message: { success: vi.fn(), error: vi.fn(), errorFrom: vi.fn() },
}));

beforeEach(() => {
  vi.clearAllMocks();
  vi.mocked(apiRequest).mockImplementation(async (path) => path.startsWith('/skill-templates/')
    ? { template: '# Built-in template', frontmatterSummary: ['name'] } as never
    : [] as never);
  vi.spyOn(Modal, 'confirm').mockReturnValue({ destroy: vi.fn(), update: vi.fn() });
});
afterEach(() => vi.restoreAllMocks());

it('keeps a new SKILL.md empty when selecting its agent without requesting a template', async () => {
  const { result } = renderHook(() => useSkillEditor({ isCreateRoute: true }));

  await act(async () => result.current.setCodingAgent('first-agent'));

  expect(result.current.codingAgent).toBe('first-agent');
  expect(result.current.packageFiles).toEqual([{ path: 'SKILL.md', textContent: '', isExecutable: false }]);
  expect(result.current.editorValue).toBe('');
  expect(vi.mocked(apiRequest).mock.calls.map(([path]) => path)).toEqual(['/skills/tags']);
});

it('switches agents while preserving user files and without a replacement confirmation', async () => {
  const { result } = renderHook(() => useSkillEditor({ isCreateRoute: true }));
  await act(async () => result.current.setCodingAgent('first-agent'));
  act(() => result.current.setEditorValue('# User instructions'));
  act(() => result.current.confirmCreateFile('references/notes.md'));
  act(() => result.current.setEditorValue('User notes'));
  const files = result.current.packageFiles;

  await act(async () => result.current.setCodingAgent('second-agent'));

  expect(result.current.codingAgent).toBe('second-agent');
  expect(result.current.packageFiles).toEqual(files);
  expect(result.current.selectedFilePath).toBe('references/notes.md');
  expect(result.current.editorValue).toBe('User notes');
  expect(Modal.confirm).not.toHaveBeenCalled();
  expect(vi.mocked(apiRequest).mock.calls.map(([path]) => path)).toEqual(['/skills/tags']);
});

it('opens existing skill content without requesting an agent template', async () => {
  vi.mocked(apiRequest).mockImplementation(async (path) => {
    if (path === '/skills/existing') return {
      skill_id: 'existing', version: '1.0', coding_agent: 'saved-agent', skill_markdown: '# Saved instructions',
    } as never;
    if (path.startsWith('/skill-templates/')) return { template: '# Built-in template' } as never;
    return [] as never;
  });
  const { result } = renderHook(() => useSkillEditor({ skillIdParam: 'existing', isCreateRoute: false }));

  await waitFor(() => expect(result.current.editorValue).toBe('# Saved instructions'));

  expect(result.current.codingAgent).toBe('saved-agent');
  expect(vi.mocked(apiRequest).mock.calls.map(([path]) => path)).not.toContain('/skill-templates/saved-agent');
});
