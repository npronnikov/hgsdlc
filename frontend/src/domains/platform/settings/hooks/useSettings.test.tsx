import { act, render, renderHook, waitFor } from '@testing-library/react';
import type { FormInstance } from 'antd';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { ApiRequestError, apiRequest, errorTexts, message } from '@shared/index';
import type { SettingsFormValues } from '../model';
import { useSettings } from './useSettings';

const { modalStub } = vi.hoisted(() => ({
  modalStub: { warning: vi.fn(), error: vi.fn(), confirm: vi.fn(), info: vi.fn(), success: vi.fn() },
}));
vi.mock('@shared/rbac/PermissionModal', () => ({ usePermissionModal: () => modalStub }));
vi.mock('@shared/index', async () => {
  const actual = await vi.importActual<typeof import('@shared/index')>('@shared/index');
  return {
    ...actual,
    apiRequest: vi.fn(),
    fetchRuntimeSettingsLookup: vi.fn().mockResolvedValue({ catalog_verify_checksum: false }),
    message: { success: vi.fn(), error: vi.fn(), errorFrom: vi.fn() },
  };
});

describe('useSettings catalog save', () => {
  beforeEach(() => {
    vi.mocked(apiRequest).mockReset();
    vi.mocked(apiRequest).mockImplementation(async (path) => {
      if (path === '/settings/scm-providers') return [];
      if (path === '/settings/catalog') return {};
      if (path === '/runtime/acp/processes') return {};
      throw new Error(`Unexpected API path: ${path}`);
    });
  });

  it('does not add a checksum value when the current form contains only Git fields', async () => {
    const { result } = renderHook(() => useSettings(false));
    await waitFor(() => expect(result.current.loading).toBe(false));
    const form = {
      validateFields: vi.fn().mockResolvedValue({
        local_git_username: 'git-bot',
        local_git_email: 'git@example.com',
      }),
      setFieldsValue: vi.fn(),
    } as unknown as FormInstance<SettingsFormValues>;

    act(() => result.current.setFormInstance(form));
    await act(async () => result.current.handleSaveCatalog());

    const put = vi.mocked(apiRequest).mock.calls.find(([path, options]) =>
      path === '/settings/catalog' && options?.method === 'PUT');
    const body = JSON.parse(String(put?.[1]?.body)) as Record<string, unknown>;
    expect(body).not.toHaveProperty('catalog_verify_checksum');
    expect(body).toMatchObject({ local_git_username: 'git-bot', local_git_email: 'git@example.com' });
  });
});

// Фикстуры readable-validation-errors 9.4: персистентная обратная связь
// сохранения настроек (structured + legacy), очистка после успеха.
describe('useSettings save feedback', () => {
  beforeEach(() => {
    vi.mocked(apiRequest).mockReset();
    vi.mocked(apiRequest).mockImplementation(async (path, options) => {
      if (path === '/settings/scm-providers') return [];
      if (path === '/runtime/acp/processes') return {};
      if (path === '/settings/catalog' && options?.method === 'PUT') {
        throw new ApiRequestError(
          'validation_error: Check the submitted values',
          'validation_error',
          [],
          400,
          [
            { code: 'invalid_format', location: 'body', path: '/catalog_repo_url', message: 'bad' },
            { code: 'invalid_value', location: 'body', path: '/catalog_default_branch', message: 'bad' },
          ],
        );
      }
      if (path === '/settings/catalog') return {};
      throw new Error(`Unexpected API path: ${path}`);
    });
  });

  function mockForm() {
    const setFields = vi.fn();
    const form = {
      validateFields: vi.fn().mockResolvedValue({
        catalog_repo_url: 'git@bad url',
        catalog_default_branch: '-x',
      }),
      setFieldsValue: vi.fn(),
      setFieldValue: vi.fn(),
      getFieldValue: vi.fn(),
      setFields,
      getFieldInstance: vi.fn().mockReturnValue({},
      ),
    } as unknown as FormInstance<SettingsFormValues>;
    return { form, setFields };
  }

  it('records structured violations and marks form fields', async () => {
    const { result } = renderHook(() => useSettings(false));
    await waitFor(() => expect(result.current.loading).toBe(false));
    const { form, setFields } = mockForm();
    act(() => result.current.setFormInstance(form));

    await act(async () => {
      await result.current.handleSaveCatalog();
    });

    expect(result.current.saveFeedback.summaryError).toBeTruthy();
    expect(result.current.saveFeedback.fieldErrors).toHaveProperty('catalog_repo_url');
    expect(result.current.saveFeedback.fieldErrors).toHaveProperty('catalog_default_branch');
    expect(setFields).toHaveBeenCalled();
  });

  it('records an unknown legacy message verbatim', async () => {
    vi.mocked(apiRequest).mockImplementation(async (path, options) => {
      if (path === '/settings/scm-providers') return [];
      if (path === '/runtime/acp/processes') return {};
      if (path === '/settings/catalog' && options?.method === 'PUT') {
        throw new ApiRequestError('bad_request: Catalog repository is not reachable', 'bad_request', [
          'Catalog repository is not reachable',
        ], 400);
      }
      return {};
    });
    const { result } = renderHook(() => useSettings(false));
    await waitFor(() => expect(result.current.loading).toBe(false));
    const { form } = mockForm();
    act(() => result.current.setFormInstance(form));

    await act(async () => {
      await result.current.handleSaveCatalog();
    });

    const lines = errorTexts(result.current.saveFeedback.summaryError).lines;
    expect(lines).toContain('Catalog repository is not reachable');
  });

  it('clears feedback after a successful save', async () => {
    const { result } = renderHook(() => useSettings(false));
    await waitFor(() => expect(result.current.loading).toBe(false));
    const { form } = mockForm();
    act(() => result.current.setFormInstance(form));

    await act(async () => {
      await result.current.handleSaveCatalog();
    });
    expect(result.current.saveFeedback.hasErrors).toBe(true);

    vi.mocked(apiRequest).mockImplementation(async (path, options) => {
      if (path === '/settings/catalog' && options?.method === 'PUT') return {};
      if (path === '/settings/scm-providers') return [];
      if (path === '/runtime/acp/processes') return {};
      return {};
    });
    await act(async () => {
      await result.current.handleSaveCatalog();
    });
    expect(result.current.saveFeedback.hasErrors).toBe(false);
    expect(result.current.saveFeedback.summaryError).toBeNull();
  });
});

// Фикстуры readable-validation-errors 11.2 (O02): полный раскрываемый отчёт
// repair — все возвращённые ошибки доступны, partial ≠ полный success.
describe('useSettings repair report', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    vi.mocked(apiRequest).mockReset();
    vi.mocked(apiRequest).mockImplementation(async (path) => {
      if (path === '/settings/scm-providers') return [];
      if (path === '/runtime/acp/processes') return {};
      if (path === '/settings/catalog') return {};
      if (path === '/settings/catalog/repair') {
        return {
          status: 'completed_with_errors',
          mode: 'pull_remote',
          inserted: 1,
          updated: 0,
          skipped: 0,
          errors: Array.from({ length: 25 }, (_unused, i) => ({
            path: `skills/x${i}/1.0/metadata.yaml`,
            code: 'max_length',
            message: 'maximum 4096 characters',
          })),
        };
      }
      throw new Error(`Unexpected API path: ${path}`);
    });
  });

  it('renders every returned error (no 20-item cap) and warns instead of success', async () => {
    const { result } = renderHook(() => useSettings(false));
    await waitFor(() => expect(result.current.loading).toBe(false));

    await act(async () => {
      await result.current.runRepair('pull_remote');
    });

    expect(message.success).not.toHaveBeenCalled();
    expect(modalStub.warning).toHaveBeenCalledTimes(1);
    const content = (modalStub.warning.mock.calls[0] as unknown as [{ content: React.ReactElement }])[0].content;
    const { container } = render(content);
    expect(container.textContent).toContain('skills/x0/1.0/metadata.yaml');
    expect(container.textContent).toContain('skills/x24/1.0/metadata.yaml');
    expect(container.textContent).toContain('[max_length]');
  });
});
