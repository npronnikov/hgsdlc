/**
 * Фикстуры обратной связи создания/редактирования проекта (readable-validation-errors 9.2):
 * введённые значения сохранены, сводка и поля локализованы, nested repository path разобран.
 */

import { act, renderHook, waitFor } from '@testing-library/react';
import { beforeEach, describe, expect, it, vi } from 'vitest';

import { apiRequest, ApiRequestError } from '@shared/index';
import { errorTexts } from '@shared/lib/errorText';
import { useProjects } from './useProjects';

const auth = vi.hoisted(() => ({ user: { username: 'admin', roles: ['admin'], permissions: {} } }));
vi.mock('@shared/index', async () => ({
  ...await vi.importActual<typeof import('@shared/index')>('@shared/index'),
  apiRequest: vi.fn(), useAuth: () => auth,
}));

beforeEach(() => {
  auth.user = { username: 'admin', roles: ['admin'], permissions: {} };
  vi.mocked(apiRequest).mockReset();
  vi.mocked(apiRequest).mockImplementation(async (path) => {
    if (String(path).startsWith('/projects')) {
      return [];
    }
    return [];
  });
});

function nestedRepoError(): ApiRequestError {
  return new ApiRequestError('validation_error: Check the submitted values', 'validation_error', [], 400, [
    { code: 'invalid_format', location: 'body', path: '/repositories/1/repo_url', message: 'x' },
    { code: 'max_length', location: 'body', path: '/name', params: { max: 100, unit: 'characters' } },
  ]);
}

describe('useProjects save feedback (9.2)', () => {
  it('keeps the modal open with localized summary and field map after a rejected create', async () => {
    const { result } = renderHook(() => useProjects());
    await waitFor(() => expect(result.current.loading).toBe(false));
    act(() => { result.current.openCreate(); });

    vi.mocked(apiRequest).mockRejectedValueOnce(nestedRepoError());
    await act(async () => {
      await result.current.submit({
        name: 'very long name',
        description: 'd',
        team_id: undefined,
        scm_provider_id: 'scm-1',
        repositories: [
          { alias: 'main', repo_url: 'https://git.example.com/a.git', default_branch: 'main' },
          { alias: 'extra', repo_url: 'not-a-url', default_branch: 'main' },
        ],
      } as never);
    });

    // отказ: модалка остаётся открытой, введённые значения доступны для правки
    expect(result.current.isModalOpen).toBe(true);
    expect(result.current.saveFeedback.hasErrors).toBe(true);
    expect(errorTexts(result.current.saveFeedback.summaryError).lines).toEqual([
      'Repositories › row 2 › Repository URL: has an invalid format',
      'Name: maximum 100 characters',
    ]);
    expect(result.current.saveFeedback.fieldErrors).toEqual({
      repositories: ['Repositories › row 2 › Repository URL: has an invalid format'],
      name: ['Name: maximum 100 characters'],
    });
  });

  it('closing the modal forgets the previous diagnostics', async () => {
    const { result } = renderHook(() => useProjects());
    await waitFor(() => expect(result.current.loading).toBe(false));
    act(() => { result.current.openCreate(); });
    vi.mocked(apiRequest).mockRejectedValueOnce(nestedRepoError());
    await act(async () => {
      await result.current.submit({
        name: 'n', description: 'd', scm_provider_id: 'scm-1',
        repositories: [{ alias: 'main', repo_url: 'https://git.example.com/a.git', default_branch: 'main' }],
      } as never);
    });
    expect(result.current.saveFeedback.hasErrors).toBe(true);

    act(() => { result.current.closeModal(); });

    expect(result.current.saveFeedback.hasErrors).toBe(false);
  });

  it('does not attach a previous modal submission failure after reopening', async () => {
    const { result } = renderHook(() => useProjects());
    await waitFor(() => expect(result.current.loading).toBe(false));
    act(() => result.current.openCreate());
    let rejectSave!: (error: unknown) => void;
    vi.mocked(apiRequest).mockImplementationOnce(() => new Promise((_resolve, reject) => { rejectSave = reject; }));
    let pending!: Promise<void>;
    act(() => {
      pending = result.current.submit({ name: 'old', repositories: [] } as never);
    });
    await waitFor(() => expect(rejectSave).toBeTypeOf('function'));
    act(() => { result.current.closeModal(); result.current.openCreate(); });
    await act(async () => { rejectSave(nestedRepoError()); await pending; });
    expect(result.current.isModalOpen).toBe(true);
    expect(result.current.saveFeedback.summaryError).toBeNull();
  });
});
