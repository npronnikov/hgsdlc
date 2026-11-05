/**
 * Фикстуры персистентной обратной связи редакторов каталога (readable-validation-errors 9.1):
 * черновик цел, причины локализованы по полям, stale-ответ не портит текущий draft.
 */

import { act, renderHook, waitFor } from '@testing-library/react';
import { beforeEach, describe, expect, it, vi } from 'vitest';

import { apiRequest, ApiRequestError } from '@shared/index';
import { errorTexts } from '@shared/lib/errorText';
import { useSkillEditor } from './useSkillEditor';

const auth = vi.hoisted(() => ({ user: { username: 'editor', roles: [], permissions: { catalog_edit: true } } }));
vi.mock('@shared/index', async () => ({
  ...await vi.importActual<typeof import('@shared/index')>('@shared/index'),
  apiRequest: vi.fn(), useAuth: () => auth,
}));


function skillSnapshot(overrides: Record<string, unknown> = {}) {
  return {
    skill_id: 'demo',
    name: 'Demo',
    description: 'kept description',
    version: '1.0',
    status: 'draft',
    publication_status: '',
    coding_agent: 'qwen',
    platform_code: 'BACK',
    skill_kind: 'code',
    skill_markdown: 'skill draft body',
    scope: 'team',
    team_code: 'team-a',
    resource_version: 1,
    ...overrides,
  };
}

function saveValidationError(): ApiRequestError {
  return new ApiRequestError('validation_error: Check the submitted values', 'validation_error', [], 400, [
    { code: 'max_length', location: 'body', path: '/description', message: 'x', params: { max: 1024, unit: 'characters' } },
    { code: 'required', location: 'body', path: '/name', message: 'y' },
    { code: 'duplicate', location: 'body', path: '/files', message: 'z' },
  ]);
}

beforeEach(() => {
  auth.user = { username: 'editor', roles: [], permissions: { catalog_edit: true } };
  vi.mocked(apiRequest).mockReset();
  vi.mocked(apiRequest).mockImplementation(async (path, options) => {
    if (String(path).endsWith('/files')) {
      return [{ path: 'SKILL.md' }];
    }
    if (String(path).endsWith('/files/content')) {
      return { text_content: 'skill draft body' };
    }
    if (options?.method === 'POST') {
      return {};
    }
    if (path === '/skills/demo') {
      return skillSnapshot();
    }
    return [];
  });
});

describe('useSkillEditor save feedback (9.1)', () => {
  it('keeps YAML/files/draft and exposes localized field diagnostics after a rejected save', async () => {
    const { result } = renderHook(() => useSkillEditor({ skillIdParam: 'demo', isCreateRoute: false }));
    await waitFor(() => expect(result.current.description).toBe('kept description'));

    vi.mocked(apiRequest).mockRejectedValueOnce(saveValidationError());
    await act(async () => {
      await expect(result.current.save({ publish: false })).resolves.toBe(false);
    });

    // черновик цел: поля, YAML и файлы не тронуты провалившейся попыткой
    expect(result.current.description).toBe('kept description');
    expect(result.current.editorValue).toBe('skill draft body');
    expect(result.current.packageFiles.map((file) => file.path)).toContain('SKILL.md');

    expect(result.current.saveFeedback.hasErrors).toBe(true);
    expect(errorTexts(result.current.saveFeedback.summaryError).lines).toEqual([
      'Description: maximum 1024 characters',
      'Name: is required',
      'Files: already exists',
    ]);
    expect(result.current.saveFeedback.fieldErrors).toEqual({
      description: ['Description: maximum 1024 characters'],
      name: ['Name: is required'],
      files: ['Files: already exists'],
    });
  });

  it('editing description clears only the description diagnostics', async () => {
    const { result } = renderHook(() => useSkillEditor({ skillIdParam: 'demo', isCreateRoute: false }));
    await waitFor(() => expect(result.current.description).toBe('kept description'));
    vi.mocked(apiRequest).mockRejectedValueOnce(saveValidationError());
    await act(async () => { await result.current.save({ publish: false }); });

    act(() => { result.current.setDescription('fixed description'); });

    expect(result.current.description).toBe('fixed description');
    expect(result.current.saveFeedback.fieldErrors).toEqual({
      name: ['Name: is required'],
      files: ['Files: already exists'],
    });
    expect(errorTexts(result.current.saveFeedback.summaryError).lines).toEqual([
      'Name: is required',
      'Files: already exists',
    ]);
  });

  it('ignores a late rejection of an older save attempt', async () => {
    const { result } = renderHook(() => useSkillEditor({ skillIdParam: 'demo', isCreateRoute: false }));
    await waitFor(() => expect(result.current.description).toBe('kept description'));

    let rejectFirst!: (error: unknown) => void;
    const first = new Promise((_resolve, reject) => { rejectFirst = reject; });
    const savePosts = () => vi.mocked(apiRequest).mock.calls.filter(
      (call) => String(call[0]).endsWith('/save'),
    );
    vi.mocked(apiRequest).mockImplementation(async (path) => {
      if (String(path).endsWith('/files')) {
        return [{ path: 'SKILL.md' }];
      }
      if (String(path).endsWith('/files/content')) {
        return { text_content: 'skill draft body' };
      }
      if (String(path).endsWith('/save')) {
        return first;
      }
      return path === '/skills/demo' ? skillSnapshot() : [];
    });
    let firstSave!: Promise<boolean>;
    act(() => { firstSave = result.current.save({ publish: false }); });
    await waitFor(() => expect(savePosts()).toHaveLength(1));

    // вторая попытка (успешная) делает первую поздней
    vi.mocked(apiRequest).mockImplementation(async (path) => {
      if (String(path).endsWith('/files')) {
        return [{ path: 'SKILL.md' }];
      }
      if (String(path).endsWith('/files/content')) {
        return { text_content: 'second draft' };
      }
      if (String(path).endsWith('/save')) {
        return skillSnapshot({ description: 'second draft' });
      }
      return path === '/skills/demo' ? skillSnapshot({ description: 'second draft' }) : [];
    });
    await act(async () => { await result.current.save({ publish: false }); });
    await act(async () => {
      rejectFirst(saveValidationError());
      await expect(firstSave).resolves.toBe(false);
    });

    expect(result.current.saveFeedback.hasErrors).toBe(false);
    expect(result.current.description).toBe('second draft');
  });

  it.each(['edit', 'actor switch', 'resource switch'] as const)('ignores a pending save failure after %s', async (action) => {
    const { result, rerender } = renderHook(
      ({ id }) => useSkillEditor({ skillIdParam: id, isCreateRoute: false }),
      { initialProps: { id: 'demo' } },
    );
    await waitFor(() => expect(result.current.description).toBe('kept description'));
    let rejectSave!: (error: unknown) => void;
    vi.mocked(apiRequest).mockImplementation(async (path) => {
      if (String(path).endsWith('/save')) return new Promise((_resolve, reject) => { rejectSave = reject; });
      if (path === '/skills/other') return skillSnapshot({ skill_id: 'other', description: 'other draft' });
      if (String(path).endsWith('/files')) return [{ path: 'SKILL.md' }];
      if (String(path).endsWith('/files/content')) return { text_content: 'skill draft body' };
      return [];
    });
    let pending!: Promise<boolean>;
    act(() => { pending = result.current.save({ publish: false }); });
    await waitFor(() => expect(rejectSave).toBeTypeOf('function'));

    if (action === 'edit') act(() => result.current.setDescription('corrected while saving'));
    else if (action === 'actor switch') {
      auth.user = { ...auth.user, username: 'another-editor' };
      rerender({ id: 'demo' });
    }
    else {
      rerender({ id: 'other' });
      await waitFor(() => expect(result.current.description).toBe('other draft'));
    }
    await act(async () => {
      rejectSave(saveValidationError());
      expect(await pending).toBe(false);
    });
    expect(result.current.saveFeedback.hasErrors).toBe(false);
    expect(result.current.description).toBe(action === 'edit' ? 'corrected while saving'
      : action === 'actor switch' ? 'kept description' : 'other draft');
  });
});
