import { act, renderHook, waitFor } from '@testing-library/react';
import type { FormInstance } from 'antd';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { apiRequest, ApiRequestError, fetchRuntimeSettingsLookup, message } from '@shared/index';
import { i18n } from '@shared/i18n/index';
import type { SettingsFormValues } from '../model';
import { useSettings } from './useSettings';

vi.mock('@shared/index', async () => {
  const actual = await vi.importActual<typeof import('@shared/index')>('@shared/index');
  return {
    ...actual,
    apiRequest: vi.fn(),
    fetchProjectsLookup: vi.fn().mockResolvedValue([]),
    fetchRuntimeSettingsLookup: vi.fn().mockResolvedValue({ catalog_verify_checksum: false }),
    message: { success: vi.fn(), error: vi.fn(), errorFrom: vi.fn() },
  };
});

const legacySettings = {
  agent_settings_json: '{"legacy":true}',
  agent_settings_json_enabled: true,
  agent_settings_json_template: '{"template":true}',
};

describe('useSettings', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    vi.mocked(apiRequest).mockReset();
    vi.mocked(apiRequest).mockImplementation(async (path) => {
      if (path === '/settings/scm-providers') return [];
      if (path === '/settings/catalog') return {};
      if (path === '/runtime/acp/processes') return {};
      throw new Error(`Unexpected API path: ${path}`);
    });
  });

  afterEach(async () => {
    await i18n.changeLanguage('en');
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

  it('loads the saved model and restores only the launch command when switching agents and loading defaults', async () => {
    const saved = { coding_agent: 'qwen', agent_launch_command: 'custom --acp', default_coding_model: 'test-model' };
    vi.mocked(fetchRuntimeSettingsLookup).mockResolvedValueOnce({ ...saved, ...legacySettings });
    const { result } = renderHook(() => useSettings(false));
    await waitFor(() => expect(result.current.loading).toBe(false));
    expect(result.current.initialValues).toMatchObject(saved);
    for (const field of Object.keys(legacySettings)) {
      expect.soft(result.current.initialValues).not.toHaveProperty(field);
    }

    const setFieldValue = vi.fn();
    const form = { setFieldValue, setFieldsValue: vi.fn() } as unknown as FormInstance<SettingsFormValues>;
    vi.mocked(apiRequest).mockResolvedValueOnce({
      coding_agent: 'gigacode', agent_launch_command: 'custom-giga --acp', ...legacySettings,
    });
    act(() => {
      result.current.setFormInstance(form);
      result.current.handleCodingAgentChange('gigacode');
    });
    await waitFor(() => expect(result.current.commandAgent).toBe('gigacode'));
    expect(apiRequest).toHaveBeenCalledWith('/settings/runtime/agent-command?coding_agent=gigacode');
    act(() => result.current.loadAgentCommandDefaults());
    expect(setFieldValue.mock.calls).toEqual([
      ['agent_launch_command', 'custom-giga --acp'],
      ['agent_launch_command', 'gigacode --acp'],
    ]);
  });

  it('saves the command and default model without legacy agent settings', async () => {
    const { result } = renderHook(() => useSettings(false));
    await waitFor(() => expect(result.current.loading).toBe(false));
    const saved = { coding_agent: 'qwen', agent_launch_command: 'qwen --acp', default_coding_model: 'new-model' };
    const form = {
      validateFields: vi.fn().mockResolvedValue({ ...saved, ...legacySettings }),
      setFieldsValue: vi.fn(),
    } as unknown as FormInstance<SettingsFormValues>;
    vi.mocked(apiRequest).mockResolvedValueOnce(saved);
    act(() => result.current.setFormInstance(form));
    await act(async () => result.current.handleSaveRuntime());

    const put = vi.mocked(apiRequest).mock.calls.find(([path, options]) =>
      path === '/settings/runtime' && options?.method === 'PUT');
    const body = JSON.parse(String(put?.[1]?.body)) as Record<string, unknown>;
    expect(body).toMatchObject(saved);
    for (const field of Object.keys(legacySettings)) {
      expect(body).not.toHaveProperty(field);
    }
  });

  it('updates the catalog key only when the server saves a different agent configuration', async () => {
    const { result } = renderHook(() => useSettings(false));
    await waitFor(() => expect(result.current.loading).toBe(false));
    const initialKey = result.current.savedAgentConfiguration?.key;
    const validateFields = vi.fn().mockResolvedValue({
      coding_agent: 'qwen', agent_launch_command: 'qwen --acp', default_coding_model: 'new-model',
    });
    const form = { validateFields, setFieldsValue: vi.fn() } as unknown as FormInstance<SettingsFormValues>;
    vi.mocked(apiRequest).mockResolvedValueOnce({
      coding_agent: 'qwen', agent_launch_command: 'qwen --acp', default_coding_model: 'new-model',
    });

    act(() => result.current.setFormInstance(form));
    await act(async () => result.current.handleSaveRuntime());
    expect(result.current.savedAgentConfiguration?.key).toBe(initialKey);

    validateFields.mockResolvedValue({ coding_agent: 'qwen', agent_launch_command: 'qwen --acp --draft' });
    vi.mocked(apiRequest).mockResolvedValueOnce({
      coding_agent: 'qwen', agent_launch_command: 'qwen --acp --confirmed',
    });
    await act(async () => result.current.handleSaveRuntime());
    expect(result.current.savedAgentConfiguration?.key).toContain('qwen --acp --confirmed');
  });

  it.each([
    ['catalog', 'en', 'Merge or close open catalog PRs and wait for their statuses to update.'],
    ['catalog', 'ru', 'Завершите или закройте открытые PR каталога и дождитесь обновления их статусов.'],
    ['update provider', 'en', 'Merge or close open catalog PRs and wait for their statuses to update.'],
    ['delete provider', 'en', 'Merge or close open catalog PRs and wait for their statuses to update.'],
  ])('shows the catalog PR conflict when trying to save %s in %s', async (action, locale, expected) => {
    await i18n.changeLanguage(locale);
    const conflict = new ApiRequestError('catalog_pr_pending: server message', 'catalog_pr_pending', [], 409);
    vi.mocked(apiRequest).mockImplementation(async (path, options) => {
      if (options?.method) throw conflict;
      if (path === '/settings/scm-providers') return [];
      throw new Error(`Unexpected API path: ${path}`);
    });
    const { result } = renderHook(() => useSettings(false));
    await waitFor(() => expect(result.current.loading).toBe(false));
    const form = {
      getFieldValue: vi.fn().mockReturnValue('catalog-provider'),
      setFieldsValue: vi.fn(),
      validateFields: vi.fn().mockResolvedValue({ catalog_default_branch: 'release' }),
    } as unknown as FormInstance<SettingsFormValues>;
    const provider = { id: 'catalog-provider', name: 'Catalog', scm_provider: 'github' };
    act(() => result.current.setFormInstance(form));

    if (action === 'catalog') {
      await act(async () => result.current.handleSaveCatalog());
    } else if (action === 'update provider') {
      act(() => result.current.openProviderModal(provider));
      await act(async () => result.current.submitProvider({
        ...provider, api_base_url: 'https://new.example', username: '', api_token: '',
      }));
      expect(result.current.providerModalOpen).toBe(true);
    } else {
      await act(async () => result.current.openDeleteProviderModal(provider));
      await act(async () => result.current.confirmDeleteProvider());
      expect(result.current.deleteProviderTarget).toEqual(provider);
    }

    expect(message.error).toHaveBeenCalledWith(expected);
    expect(message.errorFrom).not.toHaveBeenCalled();
  });
});
