import { cleanup, render, screen } from '@testing-library/react';
import { Form } from 'antd';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { i18n } from '@shared/i18n';
import { RuntimeSettingsSection } from './RuntimeSettingsSection';

vi.mock('../hooks', () => ({ useCodingAgentModels: () => ({ modelOptions: [], modelsLoading: false }) }));
vi.mock('@shared/ui/MonacoEditor', () => ({ MonacoEditor: () => null }));
afterEach(cleanup);

describe('runtime settings scope', () => {
  it('shows the reported root and configuration rollout without live usage', async () => {
    await i18n.changeLanguage('en');
    render(<Form initialValues={{ workspace_root: '/legacy-workspace' }}><RuntimeSettingsSection
      readOnly={false}
      codingAgentValue="qwen"
      onCodingAgentChange={vi.fn()}
      workerSelection={{
        workers: [
          { worker_id: 'a', incarnation_id: 'a1', online: true, state: 'READY', workspace_root: '/worker-workspace', settings_applied_revision: 9 },
          { worker_id: 'b', incarnation_id: 'b1', online: true, state: 'READY', workspace_root: '/worker-workspace', settings_applied_revision: 8 },
        ],
        executionSettingsRevision: 9,
        workerSelectionRequired: true,
        workerDiscoveryFailed: false,
        workerDirectoryLoaded: true,
        selectedWorker: undefined,
        selectWorker: vi.fn(),
      }}
      agentSettingsDefaults=""
      monacoTheme="vs-dark"
      onLoadAgentCommandDefaults={vi.fn()}
      onLoadAgentSettingsDefaults={vi.fn()}
    /></Form>);
    const workspaceInput = screen.getByRole('textbox', { name: 'Worker workspace directory' });
    expect(workspaceInput).toHaveValue('/worker-workspace');
    expect(workspaceInput).toBeDisabled();
    expect(screen.queryByPlaceholderText('/tmp/workspace')).not.toBeInTheDocument();
    expect(screen.getByText('Limits per worker')).toBeInTheDocument();
    expect(screen.getByText('Applied by workers: 1 of 2')).toBeInTheDocument();
  });
});
