import { act, cleanup, fireEvent, render, screen, within } from '@testing-library/react';
import { Form } from 'antd';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { i18n } from '@shared/i18n';
import { ApiRequestError } from '@shared/index';
import { getCodingAgentCheck, startCodingAgentCheck } from '../api';
import { getAgentConfiguration } from '../lib';
import { RuntimeSettingsSection } from './RuntimeSettingsSection';

const { reloadModels } = vi.hoisted(() => ({ reloadModels: vi.fn() }));
vi.mock('../hooks', async () => ({
  ...await vi.importActual<typeof import('../hooks/useCodingAgentCheck')>('../hooks/useCodingAgentCheck'),
  useCodingAgentModels: () => ({ modelOptions: [], modelsLoading: false, modelsUnavailable: false, reload: reloadModels }),
}));
vi.mock('../api', () => ({
  startCodingAgentCheck: vi.fn(),
  getCodingAgentCheck: vi.fn(),
}));
vi.mock('@shared/ui/MonacoEditor', () => ({
  MonacoEditor: ({ language, value, onChange }: {
    language: string; value: string; onChange: (text: string) => void;
  }) => <textarea aria-label={language} value={value} onChange={(event) => onChange(event.target.value)} />,
}));
afterEach(() => {
  cleanup();
  vi.resetAllMocks();
  vi.useRealTimers();
});

describe('runtime settings scope', () => {
  it('shows the rollout of per-worker limits alongside the shared agent setting', async () => {
    await i18n.changeLanguage('en');
    render(<Form initialValues={{ workspace_root: '/legacy-workspace', run_events_enabled: true }}><RuntimeSettingsSection
      readOnly={false}
      saving={false}
      savedAgentConfiguration={null}
      codingAgentValue="qwen"
      onCodingAgentChange={vi.fn()}
      workerSelection={{
        workers: [
          { worker_id: 'a', incarnation_id: 'a1', online: true, state: 'READY', workspace_root: '/worker-workspace', settings_applied_revision: 9 },
          { worker_id: 'b', incarnation_id: 'b1', online: true, state: 'READY', workspace_root: '/worker-workspace', settings_applied_revision: 8 },
          { worker_id: 'c', incarnation_id: 'c1', online: false, state: 'READY', settings_applied_revision: 8 },
        ],
        executionSettingsRevision: 9,
        workerSelectionRequired: true,
        workerDiscoveryFailed: false,
        workerDirectoryLoaded: true,
        selectedWorker: undefined,
        selectWorker: vi.fn(),
      }}
      commandAgent="qwen"
      monacoTheme="vs-dark"
      onLoadAgentCommandDefaults={vi.fn()}
      onLoadAgentSettingsDefaults={vi.fn()}
    /></Form>);
    expect(screen.queryByText('Workspace directory')).not.toBeInTheDocument();
    expect(screen.getByText('All workers use the selected agent. The flow must use the same agent.')).toBeInTheDocument();
    expect(screen.getByText('Used when no model is specified for the run.')).toBeInTheDocument();
    expect(screen.getByText('Limits per worker')).toBeInTheDocument();
    expect(screen.getByText('Limits applied on 1 of 2 online workers')).toBeInTheDocument();
    const runEvents = screen.getByRole('switch', { name: 'Live run updates (SSE)' });
    expect(runEvents).toBeChecked();
    fireEvent.click(runEvents);
    expect(runEvents).not.toBeChecked();
  });
});

const savedLaunchCommand = ['qwen --acp', '# saved command'].join('\n');

function renderAgentSettings(command = savedLaunchCommand, readOnly = false) {
  render(<Form initialValues={{ coding_agent: 'qwen', agent_launch_command: command }}>
    <RuntimeSettingsSection
      readOnly={readOnly}
      saving={false}
      savedAgentConfiguration={getAgentConfiguration({ coding_agent: 'qwen', agent_launch_command: savedLaunchCommand })}
      codingAgentValue="qwen"
      onCodingAgentChange={vi.fn()}
      workerSelection={{
        workers: [],
        executionSettingsRevision: undefined,
        workerSelectionRequired: false,
        workerDiscoveryFailed: false,
        workerDirectoryLoaded: true,
        selectedWorker: undefined,
        selectWorker: vi.fn(),
      }}
      commandAgent="qwen"
      monacoTheme="vs-dark"
      onLoadAgentCommandDefaults={vi.fn()}
      onLoadAgentSettingsDefaults={vi.fn()}
    />
  </Form>);
  return screen.getByRole('button', { name: 'Check agent availability' });
}

it('applies JSON without a switch and requires saving changes before the agent check', async () => {
  await i18n.changeLanguage('en');
  const check = renderAgentSettings();
  const editor = screen.getByRole('textbox', { name: 'json' });
  expect(check).toBeEnabled();
  fireEvent.change(editor, { target: { value: '{"ui":{"hideTips":false}}' } });
  expect(check).toBeDisabled();
  fireEvent.change(editor, { target: { value: '  ' } });
  expect(check).toBeEnabled();
  expect(screen.queryByText('Enable settings.json initialization')).not.toBeInTheDocument();
});

it.each([
  { command: 'qwen --acp --draft', readOnly: false },
  { command: savedLaunchCommand, readOnly: true },
])('disables the check for an unsaved command or read-only settings ($command, readOnly $readOnly)', async ({
  command, readOnly,
}) => {
  await i18n.changeLanguage('en');
  expect(renderAgentSettings(command, readOnly)).toBeDisabled();
});

it('shows queue, progress, and success in a closable dialog and reloads the model list', async () => {
  await i18n.changeLanguage('en');
  vi.useFakeTimers();
  vi.mocked(startCodingAgentCheck).mockResolvedValue({ check_id: 'check-1', state: 'QUEUED', model_count: 0 });
  vi.mocked(getCodingAgentCheck)
    .mockResolvedValueOnce({ check_id: 'check-1', state: 'RUNNING', worker_id: 'worker-a', model_count: 0 })
    .mockResolvedValueOnce({ check_id: 'check-1', state: 'SUCCEEDED', worker_id: 'worker-a', model_count: 3 });
  const checkButton = renderAgentSettings();

  await act(async () => fireEvent.click(checkButton));
  const dialog = screen.getByRole('dialog', { name: 'Agent availability check' });
  expect(within(dialog).getByRole('status')).toHaveTextContent('Agent check queued');
  expect(within(dialog).getByTestId('coding-agent-check-command').textContent).toBe(savedLaunchCommand);

  fireEvent.click(within(dialog).getByRole('button', { name: 'Close' }));
  expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
  fireEvent.click(checkButton);
  expect(startCodingAgentCheck).toHaveBeenCalledOnce();

  await act(async () => vi.advanceTimersByTimeAsync(1000));
  expect(within(dialog).getByRole('status')).toHaveTextContent('Running the command and checking agent availability');
  expect(within(dialog).getByRole('status')).toHaveTextContent('worker-a');

  await act(async () => vi.advanceTimersByTimeAsync(1000));
  expect(within(dialog).getByRole('status')).toHaveTextContent('Agent started successfully. Found 3 models.');
  expect(reloadModels).toHaveBeenCalledOnce();

  fireEvent.click(within(dialog).getByRole('button', { name: 'Close' }));
  expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
  expect(screen.queryByRole('status')).not.toBeInTheDocument();
});

it('shows the returned failure and lets the user close the dialog and check again', async () => {
  await i18n.changeLanguage('en');
  vi.mocked(startCodingAgentCheck)
    .mockResolvedValueOnce({ check_id: 'check-1', state: 'FAILED', worker_id: 'worker-b', error_code: 'ACP_START_FAILED', model_count: 0 })
    .mockRejectedValueOnce(new ApiRequestError('Catalog unavailable', 'run_model_catalog_unavailable', [], 503));
  const checkButton = renderAgentSettings();

  fireEvent.click(checkButton);
  const failure = await screen.findByText('Could not start the agent command.');
  const dialog = screen.getByRole('dialog', { name: 'Agent availability check' });
  expect(dialog).toContainElement(failure);
  expect(dialog).toHaveTextContent('worker-b');
  expect(reloadModels).not.toHaveBeenCalled();

  fireEvent.click(within(dialog).getByRole('button', { name: 'Close' }));
  fireEvent.click(checkButton);
  const requestError = await screen.findByText('Catalog unavailable');
  expect(screen.getByRole('dialog', { name: 'Agent availability check' })).toContainElement(requestError);
});
