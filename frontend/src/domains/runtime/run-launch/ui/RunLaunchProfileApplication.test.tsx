import { RunViewContext, type RunView } from '@shared/lib/runView';
import { act, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { Form, Input } from 'antd';
import type { ReactNode } from 'react';
import { MemoryRouter } from 'react-router-dom';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { ProfileLaunch } from './RunLaunchEntry';
import { RunLaunchPage } from './RunLaunchPage';
import type { UseRunLaunchResult } from '../hooks';
import type { ProjectLaunchProfile } from '../model/launchProfileTypes';

const mocks = vi.hoisted(() => ({
  projects: vi.fn(), flows: vi.fn(), details: vi.fn(), list: vi.fn(),
  launch: vi.fn(), shortcut: vi.fn(), save: vi.fn(), listProject: vi.fn(),
  vm: null as unknown as UseRunLaunchResult,
  loadModes: vi.fn(), prefill: vi.fn(),
  modes: [
    { value: 'branch', label: 'Branch', enabled: true },
    { value: 'pr', label: 'PR', enabled: true },
    { value: 'local', label: 'Local', enabled: true },
  ],
}));

vi.mock('../api', async () => ({
  ...(await vi.importActual('../api')),
  fetchRunLaunchParams: mocks.prefill,
  fetchProjects: mocks.projects, fetchFlows: mocks.flows, fetchFlowDetails: mocks.details,
  fetchRuntimeSettings: vi.fn(async () => ({ coding_agent: 'claude' })),
}));
vi.mock('../api/launchProfilesApi', async () => ({
  ...(await vi.importActual('../api/launchProfilesApi')), fetchAccessibleLaunchProfiles: mocks.list,
  fetchProjectLaunchProfiles: mocks.listProject, saveProjectLaunchProfile: mocks.save,
}));
vi.mock('@app/shell', () => ({ HeaderActionsPortal: ({ children }: { children: ReactNode }) => <>{children}</> }));
vi.mock('@shared/api/request', async () => ({
  ...(await vi.importActual('@shared/api/request')), apiRequest: mocks.loadModes,
}));
vi.mock('../hooks/useRunModelPreflight', () => ({ useRunModelPreflight: () => ({ ready: true, data: null, retry: vi.fn() }) }));
vi.mock('../hooks/useMcpPreflight', () => ({ useMcpPreflight: () => ({
  issues: [], loading: false, error: null, ready: true,
}) }));
vi.mock('../hooks/useRunLaunchActions', () => ({ useRunLaunchActions: () => ({ launching: false, handleLaunch: mocks.launch, handleLaunchShortcut: mocks.shortcut }) }));
vi.mock('../hooks', async () => ({
  ...(await vi.importActual('../hooks')),
  useExternalGatePreflight: (projectId: string | undefined, flowCanonicalName: string | undefined) => ({
    loading: false,
    nodes: [],
    error: null,
    resolvedFor: projectId && flowCanonicalName ? `${projectId}\u0000${flowCanonicalName}` : null,
  }),
}));
vi.mock('./TaskSection', () => ({ TaskSection: () => <Form.Item name="feature_request"><Input aria-label="Task" /></Form.Item> }));
vi.mock('./ParamsSection', async () => ({ ...(await vi.importActual('./ParamsSection')), ParamsSection: () => <><Form.Item name="publish_mode"><Input /></Form.Item><Form.Item name="gate_mode"><Input /></Form.Item><Form.Item name="ai_session_mode"><Input /></Form.Item></> }));
vi.mock('./RunModelSection', () => ({ RunModelSection: () => null }));
vi.mock('./ExternalGateSection', async () => ({ ...(await vi.importActual('./ExternalGateSection')), ExternalGateSection: () => null }));
vi.mock('./ReviewSection', () => ({ ReviewSection: ({ vm }: { vm: UseRunLaunchResult }) => { mocks.vm = vm; return null; } }));

const PROJECT_A = '11111111-1111-1111-1111-111111111111';
const PROJECT_B = '22222222-2222-2222-2222-222222222222';
const flow = {
  flow_id: 'payments', canonical_name: 'payments@1.0', status: 'published', lifecycle_status: 'active',
  coding_agent: 'claude', multirepository: false,
  flow_yaml: 'id: payments\nversion: "1.0"\nstart_node_id: done\nnodes:\n  - id: done\n    type: terminal\n',
};

function profile(id: string, projectId = PROJECT_A, canonical = flow.canonical_name): ProjectLaunchProfile {
  return {
    id, name: id, project_id: projectId, project_name: projectId, flow_canonical_name: canonical,
    flow_repository_alias: 'main', publish_mode: 'pr', gate_mode: 'require_all_gates',
    external_gate_bindings: {}, flow_status: 'ok', repository_alias_status: 'ok', bindings_health: [],
    resource_version: 0, created_by: 'tester', created_at: '', updated_at: '',
    shared_with_product_owner: false, product_owner_repository_alias: null,
  };
}

function deferred<T>() {
  let resolve!: (value: T) => void;
  let reject!: (reason: unknown) => void;
  const promise = new Promise<T>((res, rej) => { resolve = res; reject = rej; });
  return { promise, resolve, reject };
}

async function mount(mode: RunView = 'classic', path = '/run-launch') {
  const page = (view: RunView) => (
    <MemoryRouter initialEntries={[path]}><RunViewContext.Provider value={view}><RunLaunchPage /></RunViewContext.Provider></MemoryRouter>
  );
  const { rerender } = render(page(mode));
  await waitFor(() => expect(mocks.vm.projects).toHaveLength(2));
  fireEvent.change(screen.getByLabelText('Task'), { target: { value: 'Keep this draft' } });
  return (view: RunView) => rerender(page(view));
}

async function choose(name: string) {
  fireEvent.mouseDown(document.querySelector('.run-launch-profile-search .ant-select-selector')!);
  fireEvent.click(await screen.findByText(name, { selector: '.run-launch-profile-search-name' }));
}

async function loadInitialFlow() {
  act(() => mocks.vm.handleFlowChange(flow.flow_id));
  await waitFor(() => expect(mocks.vm.launchConfig.flow?.canonical_name).toBe(flow.canonical_name));
  await waitFor(() => expect(mocks.vm.launchConfig.loading).toBe(false));
}

describe('launch profile application with the real form state', () => {
  beforeEach(() => {
    mocks.prefill.mockReset();
    mocks.loadModes.mockReset().mockResolvedValue({ options: mocks.modes });
    mocks.launch.mockReset();
    mocks.shortcut.mockReset();
    mocks.save.mockReset().mockResolvedValue(profile('saved'));
    mocks.listProject.mockReset().mockResolvedValue([]);
    mocks.projects.mockResolvedValue([PROJECT_A, PROJECT_B].map(id => ({
      id, name: id, status: 'active', scm_provider_id: 'provider',
      repositories: ['artifacts', 'main'].map(alias => ({ alias, repo_url: `https://example.com/${alias}.git`, default_branch: 'main' })),
    })));
    mocks.flows.mockResolvedValue([flow]);
    mocks.details.mockReset().mockResolvedValue(flow);
    mocks.list.mockReset().mockResolvedValue([profile('first'), profile('other-project', PROJECT_B), profile('missing-flow', PROJECT_B, 'removed@1.0')]);
  });

  it.each(['click', 'Cmd+Enter', 'Ctrl+Enter'])('submits the shared profile and task via %s', async shortcut => {
    const shared = { ...profile('shared'), shared_with_product_owner: true,
      product_owner_repository_alias: 'main', resource_version: 7 };
    mocks.listProject.mockResolvedValue([profile('private'), shared]);
    mocks.loadModes.mockResolvedValue({ run_id: 'started' });
    render(<MemoryRouter initialEntries={['/run-launch?projectId=' + PROJECT_A]}>
      <ProfileLaunch />
    </MemoryRouter>);
    await waitFor(() => expect(document.querySelector('.run-launch-profile-search.ant-select-disabled')).toBeNull());
    await choose('shared');
    expect(screen.queryByText('private')).toBeNull();
    expect(screen.queryByTestId('launch-parameters')).toBeNull();
    fireEvent.change(screen.getByRole('textbox'), { target: { value: 'Describe a change' } });
    const button = screen.getByTestId('launch-run');
    if (shortcut === 'click') {
      fireEvent.click(button);
    } else {
      const field = screen.getByRole('textbox');
      fireEvent.keyDown(field, { key: 'Enter' });
      expect(mocks.loadModes).not.toHaveBeenCalled();
      const keys = { key: 'Enter', metaKey: shortcut === 'Cmd+Enter', ctrlKey: shortcut === 'Ctrl+Enter' };
      fireEvent.keyDown(field, keys);
      fireEvent.keyDown(field, { ...keys, repeat: true });
    }
    await waitFor(() => expect(mocks.loadModes).toHaveBeenCalledTimes(1));
    expect(mocks.loadModes).toHaveBeenCalledWith(
      `/projects/${PROJECT_A}/launch-profiles/shared/runs`, expect.objectContaining({
        method: 'POST', headers: { 'Idempotency-Key': expect.any(String) },
        body: JSON.stringify({ feature_request: 'Describe a change', expected_resource_version: 7 }),
      }),
    );
  });

  it.each(['simple', 'classic'] as const)('leaves an inaccessible linked project unset in %s mode', async mode => {
    await mount(mode, '/run-launch?projectId=unavailable');
    expect(mocks.vm.selectedProjectId).toBeNull();
    expect(mocks.vm.form.getFieldValue('project_id')).toBeUndefined();
    expect(screen.getByText('The linked project is unavailable. Select another project.')).toBeVisible();
    expect(screen.getByTestId('launch-run')).toBeDisabled();
  });

  it.each([true, false])('keeps new files and preloads retry settings while flow details load (edited task: %s)', async edited => {
    const pending = deferred<typeof flow>();
    mocks.prefill.mockResolvedValue({
      run_id: 'previous', project_id: PROJECT_A, flow_canonical_name: flow.canonical_name,
      flow_id: flow.flow_id, feature_request: 'Original task', publish_mode: 'pr', env: { TEAM: 'core' },
      repository_aliases: ['main'], repository_branch_overrides: { main: 'develop' },
      repository_alias_mapping: { src: 'main' }, user_files: ['prior.txt'],
    });
    mocks.details.mockReturnValue(pending.promise);
    render(<MemoryRouter initialEntries={['/run-launch?retryRunId=previous']}>
      <RunViewContext.Provider value="simple"><RunLaunchPage /></RunViewContext.Provider>
    </MemoryRouter>);
    await waitFor(() => expect(mocks.vm.launchConfig.loading).toBe(true));
    if (edited) fireEvent.change(screen.getByLabelText('Task'), { target: { value: 'New task' } });
    fireEvent.change(document.querySelector('input[type=file]')!, { target: { files: [new File(['ok'], 'new.txt')] } });
    await waitFor(() => expect(mocks.vm.form.getFieldValue('user_files')).toHaveLength(1));
    await act(async () => pending.resolve(flow));
    await waitFor(() => expect(mocks.vm.form.getFieldsValue(true)).toMatchObject({
      feature_request: edited ? 'New task' : 'Original task',
      user_files: [{ name: 'new.txt' }], prev_user_files: ['prior.txt'], env: { TEAM: 'core' },
      repository_branch_overrides: { main: 'develop' }, publish_mode: 'pr',
    }));
    expect(mocks.vm.repositoryAliasMapping).toEqual({ src: 'main' });
  });

  it('ignores a delayed retry response after editing the task and choosing a different profile', async () => {
    const source = { ...flow, flow_id: 'old', canonical_name: 'old@1.0' };
    mocks.flows.mockResolvedValue([flow, source]);
    const pending = deferred<unknown>();
    mocks.prefill.mockReturnValue(pending.promise);
    await mount('classic', '/run-launch?retryRunId=previous');
    expect(mocks.prefill).toHaveBeenCalledWith('previous');
    await choose('other-project');
    await waitFor(() => expect(mocks.vm.form.getFieldValue('publish_mode')).toBe('pr'));
    await act(async () => pending.resolve({
      run_id: 'previous', project_id: PROJECT_A, flow_canonical_name: source.canonical_name,
      flow_id: source.flow_id, feature_request: 'Old draft', publish_mode: 'branch',
    }));
    expect(mocks.vm.selectedProjectId).toBe(PROJECT_B);
    expect(mocks.vm.selectedFlowId).toBe(flow.flow_id);
    expect(screen.getByLabelText('Task')).toHaveValue('Keep this draft');
    expect(document.querySelector('.run-launch-profile-search .ant-select-selection-item')).toHaveTextContent('other-project');
  });

  it('expands without a collapse button and preserves the draft across view changes', async () => {
    mocks.listProject.mockResolvedValue([profile('compact')]);
    const setMode = await mount('simple');
    await choose('compact');
    await waitFor(() => expect(mocks.vm.form.getFieldValue('publish_mode')).toBe('pr'));
    expect(screen.getByTestId('launch-parameters')).toHaveAttribute('aria-expanded', 'false');
    fireEvent.click(screen.getByTestId('launch-parameters'));
    expect(screen.queryByTestId('launch-parameters')).toBeNull();
    expect(document.getElementById('launch-settings')).toBeVisible();
    expect(screen.getByLabelText('Task')).toHaveValue('Keep this draft');
    act(() => mocks.vm.setBranchOverridesOpen(() => true));
    const input = document.querySelector('#repository_branch_overrides_main')!;
    fireEvent.change(input, { target: { value: 'release' } });
    act(() => mocks.vm.setBranchOverridesOpen(() => false));
    const full = mocks.vm.form.getFieldsValue();
    expect(full.repository_branch_overrides.main).toBe('release');
    setMode('classic');
    setMode('simple');
    expect(screen.getByTestId('launch-parameters')).toBeVisible();
    expect(mocks.vm.form.getFieldsValue()).toEqual(full);
    expect(screen.getByLabelText('Task')).toHaveValue('Keep this draft');
    expect(document.querySelector('.launch-summary')).toHaveTextContent('release');
    expect(document.querySelector('.launch-summary strong')).toBeTruthy();
    setMode('classic');
    act(() => mocks.vm.setBranchOverridesOpen(() => true));
    fireEvent.change(document.querySelector('#repository_branch_overrides_main')!, { target: { value: '' } });
    setMode('simple');
    expect(document.querySelector('.launch-summary')).toBeVisible();
    expect(document.querySelector('.launch-summary strong')).toBeNull();
    expect(document.querySelectorAll('form')).toHaveLength(1);
  });

  it('focuses an editable mapping field when the compact form requires alias mapping', async () => {
    const multi = { ...flow, multirepository: true,
      flow_yaml: 'multirepository: true\nnodes: [{id: work, execution_context: [{scope: project, path: "src:file"}, {scope: project, path: "docs:file"}]}]' };
    mocks.flows.mockResolvedValue([multi]);
    mocks.details.mockResolvedValue(multi);
    mocks.listProject.mockResolvedValue([profile('compact')]);
    const setMode = await mount('simple');
    await choose('compact');
    await waitFor(() => expect(mocks.vm.repositoryMappingState?.launchable).toBe(true));
    const alias = mocks.vm.repositoryMappingState!.effectiveMapping.src;
    expect(alias).toBeTruthy();
    act(() => mocks.vm.handleFlowAliasMappingChange(alias!, ''));
    await waitFor(() => expect(mocks.vm.repositoryMappingState?.launchable).toBe(false));
    expect(document.querySelector('.launch-summary strong')).toBeTruthy();
    fireEvent.click(document.querySelector('.launch-issue button')!);
    await waitFor(() => expect(document.querySelector('.run-launch-alias-mapping-fields input:enabled')).toHaveFocus());
    expect(screen.queryByTestId('launch-parameters')).toBeNull();
    act(() => mocks.vm.handleFlowAliasMappingChange(alias!, 'src'));
    setMode('classic');
    setMode('simple');
    expect(document.querySelector('.launch-summary')).toBeVisible();
    expect(document.querySelector('.launch-summary strong')).toBeNull();
  });

  it('waits for initial flow loading before applying and labelling the profile', async () => {
    const pending = deferred<typeof flow>();
    mocks.details.mockReturnValueOnce(pending.promise);
    await mount();
    await choose('first');
    await waitFor(() => expect(mocks.details).toHaveBeenCalled());
    expect(document.querySelector('.run-launch-profile-search .ant-select-selection-item')).toBeNull();
    await act(async () => { pending.resolve(flow); });
    await waitFor(() => expect(mocks.vm.form.getFieldValue('flow_repository_alias')).toBe('main'));
    expect(document.querySelector('.run-launch-profile-search .ant-select-selection-item')).toHaveTextContent('first');
    expect(mocks.vm.form.getFieldValue('feature_request')).toBe('Keep this draft');
  });

  it('retains the saved repository after changing project with the same flow', async () => {
    await mount();
    await loadInitialFlow();
    const pending = deferred<typeof flow>();
    mocks.details.mockReturnValueOnce(pending.promise);
    await choose('other-project');
    await waitFor(() => expect(mocks.vm.selectedProjectId).toBe(PROJECT_B));
    await act(async () => { pending.resolve(flow); });
    await waitFor(() => expect(mocks.vm.launchConfig.loading).toBe(false));
    await waitFor(() => expect(mocks.vm.form.getFieldValue('flow_repository_alias')).toBe('main'));
    expect(document.querySelector('.run-launch-profile-search .ant-select-selection-item')).toHaveTextContent('other-project');
  });

  it('keeps the previous selection and project when a flow is unavailable', async () => {
    await mount();
    await loadInitialFlow();
    await choose('first');
    await choose('missing-flow');
    expect(mocks.vm.selectedProjectId).toBe(PROJECT_A);
    expect(document.querySelector('.run-launch-profile-search .ant-select-selection-item')).toHaveTextContent('first');
    expect(mocks.vm.form.getFieldValue('feature_request')).toBe('Keep this draft');
  });

  it('does not advertise a selection when loading the target flow fails', async () => {
    const pending = deferred<typeof flow>();
    mocks.details.mockReturnValueOnce(pending.promise);
    await mount();
    await choose('first');
    await waitFor(() => expect(mocks.details).toHaveBeenCalled());
    await act(async () => { pending.reject(new Error('Flow loading failed')); });
    await waitFor(() => expect(mocks.vm.launchConfig.error).toBe(true));
    expect(document.querySelector('.run-launch-profile-search .ant-select-selection-item')).toBeNull();
    expect(mocks.vm.form.getFieldValue('feature_request')).toBe('Keep this draft');
  });

  it('ignores a previous project response after a newer profile has been applied', async () => {
    const stale = deferred<typeof flow>();
    const current = deferred<typeof flow>();
    mocks.details.mockReturnValueOnce(stale.promise).mockReturnValueOnce(current.promise);
    await mount();
    await choose('first');
    await waitFor(() => expect(mocks.details).toHaveBeenCalledTimes(1));
    await choose('other-project');
    await waitFor(() => expect(mocks.details).toHaveBeenCalledTimes(2));
    await act(async () => { current.resolve(flow); });
    await waitFor(() => expect(mocks.vm.form.getFieldValue('flow_repository_alias')).toBe('main'));
    await act(async () => { stale.resolve(flow); });
    expect(mocks.vm.launchConfig.projectId).toBe(PROJECT_B);
    expect(mocks.vm.form.getFieldValue('flow_repository_alias')).toBe('main');
    expect(document.querySelector('.run-launch-profile-search .ant-select-selection-item')).toHaveTextContent('other-project');
  });

  it.each(['classic', 'simple'] as const)('retries failed publication modes without losing the %s draft', async mode => {
    const pending = deferred<{ options: typeof mocks.modes }>();
    mocks.loadModes.mockImplementation(async (path: string) =>
      path.includes(PROJECT_A) ? pending.promise : { options: mocks.modes });
    mocks.listProject.mockResolvedValue([profile('first')]);
    await mount(mode);
    await choose('first');
    await waitFor(() => expect(mocks.vm.form.getFieldValue('publish_mode')).toBe('pr'));
    const launch = screen.getByTestId('launch-run');
    const expectBlocked = () => {
      expect(launch).toBeDisabled();
      fireEvent.keyDown(screen.getByLabelText('Task'), { key: 'Enter', ctrlKey: true });
      expect(mocks.shortcut).not.toHaveBeenCalled();
    };
    expectBlocked();
    expect(screen.getByText('Loading publication modes…')).toBeVisible();
    await act(async () => { pending.reject(new Error('offline')); });
    expectBlocked();
    expect(screen.getByText('Could not load publication modes.')).toBeVisible();
    mocks.loadModes.mockResolvedValue({ options: mocks.modes });
    fireEvent.click(screen.getByRole('button', { name: 'Retry' }));
    await waitFor(() => expect(launch).toBeEnabled());
    expect(screen.getByLabelText('Task')).toHaveValue('Keep this draft');
    expect(mocks.vm.form.getFieldValue('publish_mode')).toBe('pr');
  });

  it('blocks launch, shortcuts and saving until the profile is applied', async () => {
    const pending = deferred<typeof flow>();
    mocks.details.mockReturnValueOnce(pending.promise);
    await mount();
    await choose('first');
    await waitFor(() => expect(mocks.vm.launchConfig.loading).toBe(true));

    const launch = screen.getByRole('button', { name: /Launch$/ });
    const save = screen.getByRole('button', { name: /Save launch config/ });
    expect(mocks.vm.form.getFieldValue('publish_mode')).toBe('branch');
    expect(launch).toBeDisabled();
    expect(save).toBeDisabled();
    fireEvent.click(launch);
    fireEvent.click(save);
    fireEvent.keyDown(screen.getByLabelText('Task'), { key: 'Enter', ctrlKey: true });
    fireEvent.keyDown(screen.getByLabelText('Task'), { key: 'Enter', metaKey: true });
    expect(mocks.launch).not.toHaveBeenCalled();
    expect(mocks.shortcut).not.toHaveBeenCalled();
    expect(mocks.save).not.toHaveBeenCalled();
    expect(screen.queryByRole('dialog')).not.toBeInTheDocument();

    await act(async () => { pending.resolve(flow); });
    await waitFor(() => expect(launch).toBeEnabled());
    expect(save).toBeEnabled();
    expect(mocks.vm.form.getFieldValue('publish_mode')).toBe('pr');
    expect(mocks.vm.form.getFieldValue('flow_repository_alias')).toBe('main');
    fireEvent.click(launch);
    fireEvent.keyDown(screen.getByLabelText('Task'), { key: 'Enter', ctrlKey: true });
    expect(mocks.launch).toHaveBeenCalledTimes(1);
    expect(mocks.shortcut).toHaveBeenCalledTimes(1);
    fireEvent.click(save);
    await waitFor(() => expect(screen.getByRole('dialog')).toBeVisible());
  });

  it('keeps actions blocked when target preparation fails', async () => {
    mocks.details.mockRejectedValueOnce(new Error('Failed preparation'));
    await mount();
    await choose('first');
    await waitFor(() => expect(mocks.vm.launchConfig.error).toBe(true));
    expect(screen.getByRole('button', { name: /Launch$/ })).toBeDisabled();
    expect(screen.getByRole('button', { name: /Save launch config/ })).toBeDisabled();
    fireEvent.keyDown(screen.getByLabelText('Task'), { key: 'Enter', ctrlKey: true });
    expect(mocks.shortcut).not.toHaveBeenCalled();
    expect(mocks.save).not.toHaveBeenCalled();
  });

  it('warns before overwriting a shared profile and preserves the draft on conflict', async () => {
    mocks.listProject.mockResolvedValueOnce([{ ...profile('existing'), shared_with_product_owner: true, resource_version: 4 }]);
    mocks.save.mockRejectedValueOnce(new Error('Version conflict'));
    await mount();
    await loadInitialFlow();
    fireEvent.click(screen.getByRole('button', { name: /Save launch config/ }));
    const name = await screen.findByPlaceholderText('Configuration name');
    fireEvent.change(name, { target: { value: 'existing' } });
    fireEvent.keyDown(name, { key: 'Enter', keyCode: 13, which: 13 });
    await waitFor(() => expect(screen.getByText(/revoke product owner access/)).toBeVisible());
    expect(mocks.save).not.toHaveBeenCalled();
    fireEvent.click(screen.getByRole('button', { name: 'Update' }));
    expect(await screen.findByText('Version conflict')).toBeInTheDocument();
    const [project, payload] = mocks.save.mock.calls[0]!;
    expect(project).toBe(PROJECT_A);
    expect(payload.expected_resource_version).toBe(4);
    expect(payload).not.toHaveProperty('feature_request');
    expect(payload).not.toHaveProperty('user_files');
    expect(mocks.vm.form.getFieldValue('feature_request')).toBe('Keep this draft');
    expect(screen.getByRole('dialog')).toBeVisible();
  });

  it('blocks confirmation and Enter in an already open save dialog during preparation', async () => {
    await mount();
    await loadInitialFlow();
    fireEvent.click(screen.getByRole('button', { name: /Save launch config/ }));
    const name = await screen.findByPlaceholderText('Configuration name');
    fireEvent.change(name, { target: { value: 'No intermediate values' } });
    const pending = deferred<typeof flow>();
    mocks.details.mockReturnValueOnce(pending.promise);
    act(() => mocks.vm.handleProjectChange(PROJECT_B));
    await waitFor(() => expect(mocks.vm.launchConfig.loading).toBe(true));
    const confirm = screen.getAllByRole('button', { name: /Save launch config/ }).find(button => button.closest('[role="dialog"]'))!;
    expect(confirm).toBeDisabled();
    fireEvent.click(confirm);
    fireEvent.keyDown(name, { key: 'Enter', keyCode: 13, which: 13 });
    await act(async () => { await Promise.resolve(); });
    expect(mocks.listProject).not.toHaveBeenCalled();
    expect(mocks.save).not.toHaveBeenCalled();
    await waitFor(() => expect(screen.getByRole('dialog')).toBeVisible());
    await act(async () => { pending.resolve(flow); });
    await waitFor(() => expect(confirm).toBeEnabled());
  });

  it('stops a save awaiting current versions if the form starts preparing another context', async () => {
    const versions = deferred<ProjectLaunchProfile[]>();
    mocks.listProject.mockReturnValueOnce(versions.promise);
    await mount();
    await loadInitialFlow();
    fireEvent.click(screen.getByRole('button', { name: /Save launch config/ }));
    fireEvent.change(await screen.findByPlaceholderText('Configuration name'), { target: { value: 'No stale save' } });
    const confirm = screen.getAllByRole('button', { name: /Save launch config/ }).find(button => button.closest('[role="dialog"]'))!;
    fireEvent.click(confirm);
    await waitFor(() => expect(mocks.listProject).toHaveBeenCalledTimes(1));
    const pending = deferred<typeof flow>();
    mocks.details.mockReturnValueOnce(pending.promise);
    act(() => mocks.vm.handleProjectChange(PROJECT_B));
    await waitFor(() => expect(mocks.vm.launchConfig.loading).toBe(true));
    await act(async () => { versions.resolve([]); });
    expect(mocks.save).not.toHaveBeenCalled();
    expect(screen.getByRole('dialog')).toBeInTheDocument();
    await act(async () => { pending.resolve(flow); });
  });
});
