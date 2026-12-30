import { fireEvent, render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import {
  createScmProvider, getAgentLaunchCommand, getCodingAgentModels, getFirstRunStatus, getRuntimeSettings, getScmProviderConfigs,
  repairCatalog, saveFirstRunModel, startCodingAgentCheck, updateAgentRuntimeSettings, updateCatalogSettings,
} from '../api/settingsApi';
import { FirstRunSetupEntry } from './FirstRunSetupEntry';
import { FirstRunSetupPage } from './FirstRunSetupPage';

const session = vi.hoisted(() => ({ admin: true }));
vi.mock('@shared/index', async (importOriginal) => ({
  ...await importOriginal<typeof import('@shared/index')>(),
  useAuth: () => ({ user: { permissions: { users_manage: session.admin } } }),
}));
vi.mock('../api/settingsApi', () => ({
  createScmProvider: vi.fn(),
  getAgentLaunchCommand: vi.fn(),
  getCodingAgentModels: vi.fn(),
  getFirstRunStatus: vi.fn(),
  getRuntimeSettings: vi.fn(),
  getScmProviderConfigs: vi.fn(),
  repairCatalog: vi.fn(),
  saveFirstRunModel: vi.fn(),
  startCodingAgentCheck: vi.fn(),
  updateAgentRuntimeSettings: vi.fn(),
  updateCatalogSettings: vi.fn(),
}));

const emptyCatalog = {
  scm_configured: true, agent_configured: true, catalog_empty: true, compatible_flow: false,
};
const pendingAgent = { ...emptyCatalog, catalog_empty: false, agent_configured: false };

function renderEntry(setupPage = <div>Setup route</div>) {
  return render(
    <MemoryRouter initialEntries={['/overview']}>
      <Routes>
        <Route path="/overview" element={<FirstRunSetupEntry>Overview content</FirstRunSetupEntry>} />
        <Route path="/first-run-setup" element={setupPage} />
        <Route path="/projects" element={<div>Projects content</div>} />
      </Routes>
    </MemoryRouter>,
  );
}

function mockCatalogSetup(status = emptyCatalog) {
  vi.mocked(getFirstRunStatus).mockResolvedValue(status);
  vi.mocked(getRuntimeSettings).mockResolvedValue({
    catalog_repo_url: 'https://git.example.com/team/catalog.git',
    catalog_default_branch: 'main',
    catalog_scm_provider_id: 'scm-1',
  });
  vi.mocked(getScmProviderConfigs).mockResolvedValue([
    { id: 'scm-1', enabled: true, name: 'Git', scm_provider: 'github' },
  ]);
  vi.mocked(updateCatalogSettings).mockResolvedValue(undefined);
}

function mockImportBeforeAgentSetup() {
  vi.mocked(repairCatalog).mockImplementation(async () => {
    vi.mocked(getFirstRunStatus).mockResolvedValue(pendingAgent);
    return { status: 'completed', scanned_flows: 1 };
  });
}

async function verifyAgent(user: ReturnType<typeof userEvent.setup>, status: typeof emptyCatalog) {
  vi.mocked(updateAgentRuntimeSettings).mockResolvedValue({ coding_agent: 'qwen', agent_launch_command: 'qwen --acp' });
  vi.mocked(startCodingAgentCheck).mockResolvedValue({ check_id: 'check-1', state: 'SUCCEEDED', model_count: 1 });
  vi.mocked(getCodingAgentModels).mockResolvedValue([{ model_id: 'test-model', name: 'Test model' }]);
  vi.mocked(saveFirstRunModel).mockResolvedValue(status);
  await user.click(screen.getByRole('button', { name: 'Check agent availability' }));
  await user.click(await screen.findByRole('button', { name: 'Close' }));
  await user.click(await screen.findByRole('combobox', { name: 'Default model' }));
  await user.click(await screen.findByText('Test model'));
  await user.click(screen.getByRole('button', { name: 'Save model and continue' }));
}

describe('first run startup', () => {
  beforeEach(() => {
    session.admin = true;
    vi.resetAllMocks();
  });

  it('opens setup when only the catalog is empty', async () => {
    vi.mocked(getFirstRunStatus).mockResolvedValue(emptyCatalog);
    renderEntry();
    expect(await screen.findByText('Setup route')).toBeInTheDocument();
  });

  it('leaves overview available with any existing catalog content once SCM and Runtime are configured', async () => {
    vi.mocked(getFirstRunStatus).mockResolvedValue({
      scm_configured: true, agent_configured: true, catalog_empty: false, compatible_flow: false,
    });
    renderEntry();
    expect(await screen.findByText('Overview content')).toBeInTheDocument();
    expect(screen.queryByText('Setup route')).not.toBeInTheDocument();
  });

  it('does not request setup status for a non-admin', () => {
    session.admin = false;
    renderEntry();
    expect(screen.getByText('Overview content')).toBeInTheDocument();
    expect(getFirstRunStatus).not.toHaveBeenCalled();
  });

  it('keeps the catalog branch when going back to SCM without creating a second provider', async () => {
    const status = { ...emptyCatalog, scm_configured: false, agent_configured: false };
    const runtime = {
      coding_agent: 'qwen', agent_launch_command: 'qwen --acp',
      catalog_repo_url: 'https://git.example.com/team/catalog.git', catalog_default_branch: 'main',
      scm_providers: [{ value: 'github', label: 'GitHub', default_api_base_url: 'https://api.github.com' }],
    };
    vi.mocked(getFirstRunStatus).mockResolvedValue(status);
    vi.mocked(getRuntimeSettings).mockResolvedValue(runtime);
    vi.mocked(getScmProviderConfigs).mockResolvedValue([]);
    vi.mocked(createScmProvider).mockResolvedValue({ id: 'scm-1', enabled: true, name: 'Git', scm_provider: 'github' });
    vi.mocked(updateCatalogSettings).mockResolvedValue(undefined);
    mockImportBeforeAgentSetup();
    const user = userEvent.setup();
    renderEntry(<FirstRunSetupPage />);

    fireEvent.change(await screen.findByRole('textbox', { name: 'Title' }), { target: { value: 'Git' } });
    await user.click(screen.getByRole('button', { name: 'Save and continue' }));
    expect(await screen.findByRole('heading', { name: 'Import the catalog' })).toBeVisible();

    fireEvent.change(screen.getByRole('textbox', { name: 'Default branch' }), { target: { value: 'qwen' } });
    await user.click(screen.getByRole('button', { name: 'Back' }));
    expect(screen.getByRole('heading', { name: 'Connect Git' })).toBeVisible();
    await user.click(screen.getByRole('button', { name: 'Continue' }));
    expect(screen.getByRole('textbox', { name: 'Default branch' })).toHaveValue('qwen');
    expect(createScmProvider).toHaveBeenCalledTimes(1);

    await user.click(screen.getByRole('button', { name: 'Save and import' }));
    expect(await screen.findByText('Catalog imported')).toBeVisible();
    expect(updateCatalogSettings).toHaveBeenCalledWith(expect.objectContaining({
      catalog_default_branch: 'qwen', catalog_scm_provider_id: 'scm-1',
    }));
  });

  it('keeps the launch command when going back to the catalog without importing twice', async () => {
    mockCatalogSetup({ ...emptyCatalog, agent_configured: false });
    mockImportBeforeAgentSetup();
    const user = userEvent.setup();
    renderEntry(<FirstRunSetupPage />);

    await user.click(await screen.findByRole('button', { name: 'Save and import' }));
    expect(await screen.findByText('Catalog imported')).toBeVisible();
    await user.click(screen.getByRole('button', { name: 'Continue' }));
    expect(await screen.findByRole('heading', { name: 'Choose a coding agent' })).toBeVisible();
    fireEvent.change(screen.getByRole('textbox', { name: 'Launch command' }), { target: { value: 'custom --acp' } });
    await user.click(screen.getByRole('button', { name: 'Back' }));
    expect(screen.getByRole('heading', { name: 'Import the catalog' })).toBeVisible();
    expect(screen.getByText('Catalog imported')).toBeVisible();
    await user.click(screen.getByRole('button', { name: 'Continue' }));
    expect(screen.getByRole('textbox', { name: 'Launch command' })).toHaveValue('custom --acp');
    expect(repairCatalog).toHaveBeenCalledTimes(1);
  });

  it('switches agents and restores the default command without displaying legacy settings', async () => {
    mockCatalogSetup(pendingAgent);
    const configured = {
      coding_agent: 'gigacode', agent_launch_command: 'custom-giga --acp',
      agent_settings_json: '{"legacy":true}', agent_settings_json_enabled: true,
      agent_settings_json_template: '{"template":true}',
    };
    vi.mocked(getAgentLaunchCommand).mockResolvedValue(configured);
    const user = userEvent.setup();
    renderEntry(<FirstRunSetupPage />);

    await user.click(await screen.findByRole('combobox', { name: 'Coding agent' }));
    await user.click(await screen.findByText('GigaCode'));
    expect(await screen.findByDisplayValue('custom-giga --acp')).toBeEnabled();
    expect(getAgentLaunchCommand).toHaveBeenCalledWith('gigacode');
    await user.click(screen.getByRole('button', { name: 'Load Defaults' }));
    expect(screen.getByRole('textbox', { name: 'Launch command' })).toHaveValue('gigacode --acp');
    expect(screen.queryByText('Example agent settings')).not.toBeInTheDocument();
    expect(screen.queryByText(configured.agent_settings_json_template)).not.toBeInTheDocument();
  });

  it('checks the edited launch command and finishes setup with the selected model', async () => {
    mockCatalogSetup(pendingAgent);
    vi.mocked(getRuntimeSettings).mockResolvedValue({
      coding_agent: 'qwen', agent_launch_command: 'qwen --acp', default_coding_model: 'previous-model',
    });
    vi.mocked(updateAgentRuntimeSettings).mockResolvedValue({ coding_agent: 'qwen', agent_launch_command: 'custom --acp' });
    vi.mocked(startCodingAgentCheck).mockResolvedValue({ check_id: 'check-1', state: 'SUCCEEDED', model_count: 1 });
    vi.mocked(getCodingAgentModels).mockResolvedValue([{ model_id: 'test-model', name: 'Test model' }]);
    vi.mocked(saveFirstRunModel).mockResolvedValue({ ...pendingAgent, agent_configured: true, compatible_flow: true });
    const user = userEvent.setup();
    const { container } = renderEntry(<FirstRunSetupPage />);

    fireEvent.change(await screen.findByRole('textbox', { name: 'Launch command' }), { target: { value: 'custom --acp' } });
    await user.click(screen.getByRole('button', { name: 'Check agent availability' }));
    await user.click(await screen.findByRole('button', { name: 'Close' }));
    expect(updateAgentRuntimeSettings).toHaveBeenCalledWith({
      coding_agent: 'qwen', agent_launch_command: 'custom --acp', default_coding_model: '',
    });
    await user.click(await screen.findByRole('combobox', { name: 'Default model' }));
    await user.click(await screen.findByText('Test model'));
    await user.click(screen.getByRole('button', { name: 'Save model and continue' }));
    expect(await screen.findByRole('heading', { name: 'Setup complete' })).toHaveFocus();
    expect(container.querySelector('.ant-card')).toBeNull();
    expect(saveFirstRunModel).toHaveBeenCalledWith('check-1', 'test-model');
  });

  it('resumes at the agent and can return through an already configured catalog', async () => {
    mockCatalogSetup(pendingAgent);
    const user = userEvent.setup();
    renderEntry(<FirstRunSetupPage />);

    expect(await screen.findByRole('heading', { name: 'Choose a coding agent' })).toBeVisible();
    await user.click(screen.getByRole('button', { name: 'Back' }));
    expect(screen.getByRole('heading', { name: 'Import the catalog' })).toBeVisible();
    await user.click(screen.getByRole('button', { name: 'Continue' }));
    expect(screen.getByRole('heading', { name: 'Choose a coding agent' })).toBeVisible();
    expect(repairCatalog).not.toHaveBeenCalled();
  });

  it.each([
    { compatibleFlow: true, action: 'Go to projects', destination: 'Projects content' },
    { compatibleFlow: false, action: 'Go to home', destination: 'Overview content' },
  ])('finishes setup and follows $action', async ({ compatibleFlow, action, destination }) => {
    mockCatalogSetup();
    vi.mocked(repairCatalog).mockImplementation(async () => {
      vi.mocked(getFirstRunStatus).mockResolvedValue({
        ...emptyCatalog, catalog_empty: false, compatible_flow: compatibleFlow,
      });
      return { status: 'completed', scanned_skills: 2 };
    });
    const user = userEvent.setup();
    const { container } = renderEntry(<FirstRunSetupPage />);

    await user.click(await screen.findByRole('button', { name: 'Save and import' }));
    expect(await screen.findByText('Catalog imported')).toBeInTheDocument();
    expect(container.querySelector('.ant-alert')).toBeNull();
    expect(screen.queryByText('Continue later')).not.toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Continue' }));
    expect(screen.getByRole('heading', { name: 'Choose a coding agent' })).toBeVisible();
    await verifyAgent(user, { ...emptyCatalog, catalog_empty: false, compatible_flow: compatibleFlow });

    expect(screen.getByRole('heading', { name: 'Setup complete' })).toHaveFocus();
    expect(container.querySelector('.ant-card')).toBeNull();
    expect(screen.getByText('You can now create your first project.')).toBeInTheDocument();
    expect(screen.queryByRole('heading', { name: 'Import the catalog' })).not.toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'Go to projects' })).toHaveAttribute('href', '/projects');
    expect(screen.getByRole('link', { name: 'Go to home' })).toHaveAttribute('href', '/overview');
    await user.click(screen.getByRole('link', { name: action }));
    expect(await screen.findByText(destination)).toBeInTheDocument();
  });

  it('displays an import failure in the form and keeps the import action available', async () => {
    mockCatalogSetup();
    vi.mocked(repairCatalog).mockRejectedValue(new Error('Repository unavailable'));
    const user = userEvent.setup();
    renderEntry(<FirstRunSetupPage />);

    await user.click(await screen.findByRole('button', { name: 'Save and import' }));
    expect(await screen.findByRole('alert')).toHaveTextContent('Repository unavailable');
    expect(screen.getByRole('button', { name: 'Retry' })).toBeEnabled();
    await user.click(screen.getByRole('button', { name: 'Exit setup' }));
    expect(await screen.findByText('Overview content')).toBeVisible();
    expect(screen.queryByRole('button', { name: 'Finish setup' })).not.toBeInTheDocument();
  });

  it('keeps setup incomplete after saving a model with a skipped catalog', async () => {
    mockCatalogSetup();
    vi.mocked(repairCatalog).mockResolvedValue({ status: 'failed', message: 'Checksum mismatch' });
    const user = userEvent.setup();
    renderEntry(<FirstRunSetupPage />);

    await user.click(await screen.findByRole('button', { name: 'Save and import' }));
    await user.click(await screen.findByRole('button', { name: 'Continue without the catalog' }));
    await verifyAgent(user, emptyCatalog);
    expect(await screen.findByRole('heading', { name: 'Setup incomplete' })).toHaveFocus();
    await user.click(screen.getByRole('button', { name: 'Go to home' }));
    expect(await screen.findByText('Overview content')).toBeVisible();
  });

  it('requires explicit continuation after checksum errors and a failed agent check', async () => {
    mockCatalogSetup();
    vi.mocked(repairCatalog).mockImplementation(async () => {
      vi.mocked(getFirstRunStatus).mockResolvedValue({ ...emptyCatalog, catalog_empty: false });
      return { status: 'completed_with_errors', errors: [{ message: 'Checksum mismatch' }] };
    });
    vi.mocked(updateAgentRuntimeSettings).mockResolvedValue({ coding_agent: 'qwen', agent_launch_command: 'qwen --acp' });
    vi.mocked(getCodingAgentModels).mockResolvedValue([]);
    vi.mocked(startCodingAgentCheck).mockResolvedValue({ check_id: 'check-2', state: 'FAILED', model_count: 0 });
    const user = userEvent.setup();
    renderEntry(<FirstRunSetupPage />);

    await user.click(await screen.findByRole('button', { name: 'Save and import' }));
    expect(await screen.findByText('Checksum mismatch')).toBeVisible();
    expect(screen.queryByRole('button', { name: 'Finish setup' })).toBeNull();
    await user.click(screen.getByRole('button', { name: 'Retry' }));
    await user.click(await screen.findByRole('button', { name: 'Continue without the catalog' }));
    expect(repairCatalog).toHaveBeenCalledTimes(2);
    expect(screen.getByRole('heading', { name: 'Choose a coding agent' })).toBeVisible();
    await user.click(screen.getByRole('button', { name: 'Check agent availability' }));
    await user.click(await screen.findByRole('button', { name: 'Close' }));
    expect(screen.getByRole('button', { name: 'Retry' })).toBeEnabled();
    await user.click(screen.getByRole('button', { name: 'Continue without a verified agent' }));
    expect(await screen.findByText('Overview content')).toBeVisible();
    expect(saveFirstRunModel).not.toHaveBeenCalled();
  });
});
