import { act, renderHook, waitFor } from '@testing-library/react';
import type { FormInstance } from 'antd';
import { beforeEach, expect, it, vi } from 'vitest';
import { apiRequest, fetchRuntimeSettingsLookup, message } from '@shared/index';
import type { SettingsFormValues } from '../model';
import { useSettings } from './useSettings';

vi.mock('react-i18next', () => ({ useTranslation: () => ({ t: (key: string) => key }) }));
vi.mock('@shared/index', async () => ({
  ...await vi.importActual<typeof import('@shared/index')>('@shared/index'),
  apiRequest: vi.fn(),
  fetchRuntimeSettingsLookup: vi.fn(),
  message: { success: vi.fn(), errorFrom: vi.fn() },
}));

const request = vi.mocked(apiRequest);

beforeEach(() => {
  vi.clearAllMocks();
  vi.mocked(fetchRuntimeSettingsLookup).mockResolvedValue({
    coding_agent: 'qwen', agent_launch_command: 'saved-qwen --acp',
  });
  request.mockImplementation(async (path) => {
    if (path === '/settings/runtime/agent-command?coding_agent=qwen') return {
      coding_agent: 'qwen',
      agent_launch_command: 'saved-qwen --acp',
      default_agent_launch_command: 'configured-qwen --acp',
    } as never;
    return [] as never;
  });
});

it('loads the configured command from the backend when resetting defaults', async () => {
  const form = { setFieldValue: vi.fn(), setFieldsValue: vi.fn() };
  const { result } = renderHook(() => useSettings(false));
  await waitFor(() => expect(result.current.loading).toBe(false));
  act(() => result.current.setFormInstance(form as unknown as FormInstance<SettingsFormValues>));

  await act(async () => { await result.current.loadAgentCommandDefaults(); });

  expect(form.setFieldValue).toHaveBeenCalledWith('agent_launch_command', 'configured-qwen --acp');
});

it('keeps the current command and shows an error when loading defaults fails', async () => {
  const form = { setFieldValue: vi.fn(), setFieldsValue: vi.fn() };
  const { result } = renderHook(() => useSettings(false));
  await waitFor(() => expect(result.current.loading).toBe(false));
  act(() => result.current.setFormInstance(form as unknown as FormInstance<SettingsFormValues>));
  request.mockRejectedValueOnce(new Error('unavailable'));

  await act(async () => { await result.current.loadAgentCommandDefaults(); });

  expect(form.setFieldValue).not.toHaveBeenCalled();
  expect(message.errorFrom).toHaveBeenCalled();
});

it('leaves the agent empty until runtime settings are loaded', () => {
  vi.mocked(fetchRuntimeSettingsLookup).mockReturnValue(new Promise(() => {}));

  const { result } = renderHook(() => useSettings(false));

  expect(result.current.codingAgentValue).toBe('');
  expect(result.current.agentSettingsDefaults).toBe('');
});

it('uses the runtime agent returned by the backend', async () => {
  vi.mocked(fetchRuntimeSettingsLookup).mockResolvedValue({ coding_agent: 'codex', agent_settings_json_template: 'codex-template' });
  const { result } = renderHook(() => useSettings(false));

  await waitFor(() => expect(result.current.loading).toBe(false));

  expect(result.current.codingAgentValue).toBe('codex');
  expect(result.current.initialValues?.coding_agent).toBe('codex');
  expect(result.current.agentSettingsDefaults).toBe('codex-template');
});

it('leaves the agent empty if runtime settings cannot be loaded', async () => {
  vi.mocked(fetchRuntimeSettingsLookup).mockRejectedValue(new Error('unavailable'));
  const { result } = renderHook(() => useSettings(false));

  await waitFor(() => expect(result.current.loading).toBe(false));

  expect(result.current.codingAgentValue).toBe('');
  expect(result.current.initialValues?.coding_agent).toBe('');
  expect(result.current.agentSettingsDefaults).toBe('');
});
