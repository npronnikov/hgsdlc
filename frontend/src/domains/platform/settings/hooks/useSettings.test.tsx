import { act, renderHook, waitFor } from '@testing-library/react';
import type { FormInstance } from 'antd';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { apiRequest } from '@shared/index';
import type { SettingsFormValues } from '../model';
import { useSettings } from './useSettings';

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
