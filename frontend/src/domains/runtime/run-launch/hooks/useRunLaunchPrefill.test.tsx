/**
 * useRunLaunchPrefill — тесты машины фаз префилла из ?retryRunId=.
 * Проб-компонент рендерит хук с управляемыми из теста пропсами
 * (projects/flows/launchConfig/projectIdValue подменяются rerender'ом —
 * как асинхронная загрузка данных в useRunLaunchForm).
 *
 * Проб не рендерит Form.Item-ы, поэтому значения формы проверяются в store
 * (getFieldsValue(true)); сабмит-семантика (validateFields по зарегистрированным
 * полям) — в useRunLaunchPrefill.composed.test.tsx.
 */

import { describe, expect, it, vi, beforeEach, afterEach } from 'vitest';
import { render, waitFor } from '@testing-library/react';
import type { FormInstance } from 'antd';
import { Form } from 'antd';
import { MemoryRouter } from 'react-router-dom';
import type { PublishModeOption } from '@shared/index';
import type { PipelineFlow, PipelineProject } from '@domains/project/pipeline';
import { useRunLaunchPrefill } from './useRunLaunchPrefill';
import { fetchRunLaunchParams } from '../api';
import type { LaunchConfig, RunLaunchParams } from '../model';

vi.mock('../api', () => ({
  fetchRunLaunchParams: vi.fn(),
}));

vi.mock('@shared/index', async () => {
  const actual = await vi.importActual<typeof import('@shared/index')>('@shared/index');
  return {
    ...actual,
    message: {
      info: vi.fn(),
      warning: vi.fn(),
      error: vi.fn(),
      errorFrom: vi.fn(),
    },
  };
});

import { message } from '@shared/index';

const EMPTY_LAUNCH_CONFIG: LaunchConfig = {
  loading: false,
  flow: null,
  skills: [],
  subagents: [],
  flowSnapshot: null,
};

const PUBLISH_MODE_OPTIONS: PublishModeOption[] = [
  { value: 'branch', label: 'branch', enabled: true },
  { value: 'local', label: 'local', enabled: true },
];

function buildParams(overrides: Partial<RunLaunchParams> = {}): RunLaunchParams {
  return {
    run_id: 'run-1',
    project_id: 'project-1',
    flow_canonical_name: 'flow-1@1.0',
    flow_id: 'flow-1',
    feature_request: 'Repeat me',
    ai_session_mode: 'shared_run_session',
    publish_mode: 'local',
    gate_mode: 'require_po_gates_only',
    pr_commit_strategy: null,
    run_model: null,
    debug_mode: false,
    env: { TEAM: 'core' },
    outbound_hooks: ['hook-1'],
    repository_aliases: ['main', 'deleted-repo'],
    flow_repository_alias: 'main',
    repository_branch_overrides: { main: 'develop', 'deleted-repo': 'release/x' },
    repository_alias_mapping: null,
    ...overrides,
  };
}

interface ProbeArgs {
  projects: PipelineProject[];
  flows: PipelineFlow[];
  launchConfig: LaunchConfig;
  selectedFlowId: string | null;
  projectIdValue?: string | null;
  publishModeOptions?: PublishModeOption[];
}

interface Harness {
  form: FormInstance | null;
  handleProjectChange: ReturnType<typeof vi.fn>;
  handleFlowChange: ReturnType<typeof vi.fn>;
  handleRepositoryAliasesChange: ReturnType<typeof vi.fn>;
  setBranchOverridesOpen: ReturnType<typeof vi.fn>;
  setRepositoryAliasMapping: ReturnType<typeof vi.fn>;
}

function Probe({ harness, args }: { harness: Harness; args: ProbeArgs }): null {
  const [form] = Form.useForm();
  harness.form = form;
  useRunLaunchPrefill({
    form,
    projects: args.projects,
    flows: args.flows,
    outboundHooks: [{ id: 'hook-1', name: 'Deploy', event: 'RUN_COMPLETED' }],
    launchConfig: args.launchConfig,
    selectedFlowId: args.selectedFlowId,
    projectIdValue: args.projectIdValue ?? null,
    publishModeOptions: args.publishModeOptions ?? PUBLISH_MODE_OPTIONS,
    handleProjectChange: harness.handleProjectChange,
    handleFlowChange: harness.handleFlowChange,
    handleRepositoryAliasesChange: harness.handleRepositoryAliasesChange,
    setBranchOverridesOpen: harness.setBranchOverridesOpen,
    setRepositoryAliasMapping: harness.setRepositoryAliasMapping,
  });
  return null;
}

function buildHarness(): Harness {
  const harness: Harness = {
    form: null,
    handleProjectChange: vi.fn((value: string) => {
      harness.form?.setFieldValue('project_id', value);
    }),
    handleFlowChange: vi.fn(),
    handleRepositoryAliasesChange: vi.fn(),
    setBranchOverridesOpen: vi.fn(),
    setRepositoryAliasMapping: vi.fn(),
  };
  return harness;
}

const PROJECT: PipelineProject = {
  id: 'project-1',
  name: 'Project One',
  repositories: [
    { alias: 'main', default_branch: 'main' },
    { alias: 'api', default_branch: 'main' },
  ],
} as unknown as PipelineProject;

const OTHER_PROJECT: PipelineProject = {
  id: 'project-2',
  name: 'Project Two',
  repositories: [{ alias: 'main', default_branch: 'main' }],
} as unknown as PipelineProject;

function buildFlows(flows: Array<{ flow_id: string; canonical_name: string }>): PipelineFlow[] {
  return flows as unknown as PipelineFlow[];
}

function renderProbe(
  harness: Harness,
  args: ProbeArgs,
  initialEntry = '/run-launch?retryRunId=run-1',
): ReturnType<typeof render> {
  return render(
    <MemoryRouter initialEntries={[initialEntry]}>
      <Probe harness={harness} args={args} />
    </MemoryRouter>,
  );
}

function rerenderProbe(
  view: ReturnType<typeof render>,
  harness: Harness,
  args: ProbeArgs,
  initialEntry = '/run-launch?retryRunId=run-1',
): void {
  view.rerender(
    <MemoryRouter initialEntries={[initialEntry]}>
      <Probe harness={harness} args={args} />
    </MemoryRouter>,
  );
}

describe('useRunLaunchPrefill', () => {
  beforeEach(() => {
    vi.mocked(fetchRunLaunchParams).mockReset();
    vi.mocked(message.info).mockClear();
    vi.mocked(message.warning).mockClear();
  });

  afterEach(() => {
    vi.clearAllMocks();
    document.body.innerHTML = '';
  });

  it('applies stored launch params after project, flow and launch config settle', async () => {
    vi.mocked(fetchRunLaunchParams).mockResolvedValue(
      buildParams({ repository_alias_mapping: { 'flow-alias': 'main' } }),
    );
    const harness = buildHarness();
    const args: ProbeArgs = {
      projects: [],
      flows: [],
      launchConfig: EMPTY_LAUNCH_CONFIG,
      selectedFlowId: null,
    };
    const view = renderProbe(harness, args);

    rerenderProbe(view, harness, {
      ...args,
      projects: [PROJECT],
      flows: buildFlows([{ flow_id: 'flow-1', canonical_name: 'flow-1@1.0' }]),
    });

    await waitFor(() => expect(harness.handleProjectChange).toHaveBeenCalledWith('project-1'));
    expect(harness.handleFlowChange).toHaveBeenCalledWith('flow-1');

    rerenderProbe(view, harness, {
      ...args,
      projects: [PROJECT],
      flows: buildFlows([{ flow_id: 'flow-1', canonical_name: 'flow-1@1.0' }]),
      selectedFlowId: 'flow-1',
      launchConfig: {
        ...EMPTY_LAUNCH_CONFIG,
        multirepository: false,
        flow: { flow_id: 'flow-1' } as LaunchConfig['flow'],
      },
    });

    await waitFor(() => expect(message.info).toHaveBeenCalled());
    const values = harness.form?.getFieldsValue(true) as Record<string, unknown>;
    expect(values.feature_request).toBe('Repeat me');
    expect(values.ai_session_mode).toBe('shared_run_session');
    expect(values.publish_mode).toBe('local');
    expect(values.gate_mode).toBe('require_po_gates_only');
    expect(values.env).toEqual({ TEAM: 'core' });
    expect(values.outbound_hooks).toEqual(['hook-1']);
    expect(values.flow_repository_alias).toBe('main');
    expect(values.repository_branch_overrides).toEqual({ main: 'develop' });
    expect(values.repository_aliases).toEqual(['main']);
    expect(harness.handleRepositoryAliasesChange).toHaveBeenCalledWith(['main']);
    expect(harness.setRepositoryAliasMapping).toHaveBeenCalledWith({ 'flow-alias': 'main' });
    expect(harness.setBranchOverridesOpen).toHaveBeenCalledTimes(1);
    const openPanel = harness.setBranchOverridesOpen.mock.calls[0]?.[0] as (
      value: boolean,
    ) => boolean;
    expect(openPanel).toBeInstanceOf(Function);
    expect(openPanel(false)).toBe(true);
    expect(message.warning).not.toHaveBeenCalled();
  });

  it('applies the model explicitly chosen in the source run', async () => {
    vi.mocked(fetchRunLaunchParams).mockResolvedValue(buildParams({ run_model: 'model-b' }));
    const harness = buildHarness();
    renderProbe(harness, {
      projects: [PROJECT],
      flows: buildFlows([{ flow_id: 'flow-1', canonical_name: 'flow-1@1.0' }]),
      launchConfig: {
        ...EMPTY_LAUNCH_CONFIG,
        flow: { flow_id: 'flow-1' } as LaunchConfig['flow'],
      },
      selectedFlowId: 'flow-1',
    });

    await waitFor(() => expect(message.info).toHaveBeenCalled());
    const values = harness.form?.getFieldsValue(true) as Record<string, unknown>;
    expect(values.run_model).toBe('model-b');
  });

  it('leaves run_model to the preflight default when the source run has no chosen model', async () => {
    vi.mocked(fetchRunLaunchParams).mockResolvedValue(buildParams({ run_model: null }));
    const harness = buildHarness();
    renderProbe(harness, {
      projects: [PROJECT],
      flows: buildFlows([{ flow_id: 'flow-1', canonical_name: 'flow-1@1.0' }]),
      launchConfig: {
        ...EMPTY_LAUNCH_CONFIG,
        flow: { flow_id: 'flow-1' } as LaunchConfig['flow'],
      },
      selectedFlowId: 'flow-1',
    });

    await waitFor(() => expect(message.info).toHaveBeenCalled());
    const values = harness.form?.getFieldsValue(true) as Record<string, unknown>;
    expect(values.run_model).toBeUndefined();
  });

  it('falls back to flow_id match when the pinned canonical version is unavailable', async () => {
    vi.mocked(fetchRunLaunchParams).mockResolvedValue(buildParams());
    const harness = buildHarness();
    renderProbe(harness, {
      projects: [PROJECT],
      flows: buildFlows([{ flow_id: 'flow-1', canonical_name: 'flow-1@2.0' }]),
      launchConfig: EMPTY_LAUNCH_CONFIG,
      selectedFlowId: null,
    });

    await waitFor(() => expect(harness.handleFlowChange).toHaveBeenCalledWith('flow-1'));
  });

  it('waits for the project switch before applying request fields when the flow is not launchable', async () => {
    vi.mocked(fetchRunLaunchParams).mockResolvedValue(buildParams());
    const harness = buildHarness();
    const args: ProbeArgs = {
      projects: [PROJECT],
      flows: buildFlows([{ flow_id: 'other-flow', canonical_name: 'other-flow@1.0' }]),
      launchConfig: EMPTY_LAUNCH_CONFIG,
      selectedFlowId: null,
      projectIdValue: null,
    };
    const view = renderProbe(harness, args);

    await waitFor(() =>
      expect(message.warning).toHaveBeenCalledWith(expect.stringContaining('flow-1@1.0')),
    );
    expect(harness.handleFlowChange).not.toHaveBeenCalled();
    expect(message.info).not.toHaveBeenCalled();

    rerenderProbe(view, harness, { ...args, projectIdValue: 'project-1' });

    await waitFor(() => expect(message.info).toHaveBeenCalled());
    const values = harness.form?.getFieldsValue(true) as Record<string, unknown>;
    expect(values.feature_request).toBe('Repeat me');
    expect(values.env).toEqual({ TEAM: 'core' });
    expect(harness.handleRepositoryAliasesChange).not.toHaveBeenCalled();
    expect(harness.setBranchOverridesOpen).not.toHaveBeenCalled();
  });

  it('does nothing without retryRunId in the url', async () => {
    const harness = buildHarness();
    renderProbe(
      harness,
      { projects: [PROJECT], flows: [], launchConfig: EMPTY_LAUNCH_CONFIG, selectedFlowId: null },
      '/run-launch',
    );

    await waitFor(() => expect(harness.form).not.toBeNull());
    expect(fetchRunLaunchParams).not.toHaveBeenCalled();
    expect(harness.handleProjectChange).not.toHaveBeenCalled();
  });

  it('silently drops the prefill when the user switches flow before the config settles', async () => {
    vi.mocked(fetchRunLaunchParams).mockResolvedValue(buildParams());
    const harness = buildHarness();
    const args: ProbeArgs = {
      projects: [PROJECT],
      flows: buildFlows([
        { flow_id: 'flow-1', canonical_name: 'flow-1@1.0' },
        { flow_id: 'other-flow', canonical_name: 'other-flow@1.0' },
      ]),
      launchConfig: EMPTY_LAUNCH_CONFIG,
      selectedFlowId: null,
    };
    const view = renderProbe(harness, args);

    await waitFor(() => expect(harness.handleFlowChange).toHaveBeenCalledWith('flow-1'));

    rerenderProbe(view, harness, { ...args, selectedFlowId: 'other-flow' });

    await waitFor(() => expect(harness.setBranchOverridesOpen).not.toHaveBeenCalled());
    rerenderProbe(view, harness, {
      ...args,
      selectedFlowId: 'other-flow',
      launchConfig: {
        ...EMPTY_LAUNCH_CONFIG,
        flow: { flow_id: 'other-flow' } as LaunchConfig['flow'],
      },
    });

    await waitFor(() =>
      expect(message.info).not.toHaveBeenCalled(),
    );
    const values = harness.form?.getFieldsValue(true) as Record<string, unknown>;
    expect(values.feature_request).toBeUndefined();
    expect(harness.handleRepositoryAliasesChange).not.toHaveBeenCalled();
  });

  it('applies request fields when the flow config fails to load', async () => {
    vi.mocked(fetchRunLaunchParams).mockResolvedValue(buildParams());
    const harness = buildHarness();
    const args: ProbeArgs = {
      projects: [PROJECT],
      flows: buildFlows([{ flow_id: 'flow-1', canonical_name: 'flow-1@1.0' }]),
      launchConfig: EMPTY_LAUNCH_CONFIG,
      selectedFlowId: null,
    };
    const view = renderProbe(harness, args);

    await waitFor(() => expect(harness.handleFlowChange).toHaveBeenCalledWith('flow-1'));

    rerenderProbe(view, harness, {
      ...args,
      selectedFlowId: 'flow-1',
      launchConfig: { ...EMPTY_LAUNCH_CONFIG, error: true },
    });

    await waitFor(() => expect(message.info).toHaveBeenCalled());
    const values = harness.form?.getFieldsValue(true) as Record<string, unknown>;
    expect(values.feature_request).toBe('Repeat me');
    expect(values.env).toEqual({ TEAM: 'core' });
    expect(values.repository_branch_overrides).toBeUndefined();
    expect(harness.handleRepositoryAliasesChange).not.toHaveBeenCalled();
    expect(message.warning).not.toHaveBeenCalled();
  });

  it('applies only request fields without selecting the flow when the source project is unavailable', async () => {
    vi.mocked(fetchRunLaunchParams).mockResolvedValue(buildParams());
    const harness = buildHarness();
    renderProbe(harness, {
      projects: [OTHER_PROJECT],
      flows: buildFlows([{ flow_id: 'flow-1', canonical_name: 'flow-1@1.0' }]),
      launchConfig: EMPTY_LAUNCH_CONFIG,
      selectedFlowId: null,
    });

    await waitFor(() => expect(message.info).toHaveBeenCalled());
    expect(message.warning).toHaveBeenCalledWith(expect.stringContaining('project'));
    expect(harness.handleProjectChange).not.toHaveBeenCalled();
    expect(harness.handleFlowChange).not.toHaveBeenCalled();
    const values = harness.form?.getFieldsValue(true) as Record<string, unknown>;
    expect(values.feature_request).toBe('Repeat me');
    expect(values.env).toEqual({ TEAM: 'core' });
    expect(harness.handleRepositoryAliasesChange).not.toHaveBeenCalled();
  });

  it('warns when the prefilled publish mode is unavailable', async () => {
    vi.mocked(fetchRunLaunchParams).mockResolvedValue(buildParams());
    const harness = buildHarness();
    const args: ProbeArgs = {
      projects: [PROJECT],
      flows: buildFlows([{ flow_id: 'flow-1', canonical_name: 'flow-1@1.0' }]),
      launchConfig: {
        ...EMPTY_LAUNCH_CONFIG,
        flow: { flow_id: 'flow-1' } as LaunchConfig['flow'],
      },
      selectedFlowId: 'flow-1',
      publishModeOptions: [
        { value: 'branch', label: 'branch', enabled: true },
        { value: 'direct_push', label: 'direct_push', enabled: true },
      ],
    };
    renderProbe(harness, args);

    await waitFor(() => expect(message.info).toHaveBeenCalled());
    expect(message.warning).toHaveBeenCalledWith(
      'Publish mode local from the source run is unavailable — the default mode is kept',
    );
  });

  it('warns when saved outbound hooks are unavailable', async () => {
    vi.mocked(fetchRunLaunchParams).mockResolvedValue(
      buildParams({ outbound_hooks: ['hook-1', 'hook-gone'] }),
    );
    const harness = buildHarness();
    renderProbe(harness, {
      projects: [PROJECT],
      flows: buildFlows([{ flow_id: 'flow-1', canonical_name: 'flow-1@1.0' }]),
      launchConfig: {
        ...EMPTY_LAUNCH_CONFIG,
        flow: { flow_id: 'flow-1' } as LaunchConfig['flow'],
      },
      selectedFlowId: 'flow-1',
    });

    await waitFor(() => expect(message.info).toHaveBeenCalled());
    expect(message.warning).toHaveBeenCalledWith(
      'Some outbound hooks from the source run are unavailable and were not carried over',
    );
    const values = harness.form?.getFieldsValue(true) as Record<string, unknown>;
    expect(values.outbound_hooks).toEqual(['hook-1']);
  });

  it('warns when the flow repository alias is unresolved for a multi-repo selection', async () => {
    vi.mocked(fetchRunLaunchParams).mockResolvedValue(
      buildParams({
        repository_aliases: ['main', 'api'],
        flow_repository_alias: null,
      }),
    );
    const harness = buildHarness();
    renderProbe(harness, {
      projects: [PROJECT],
      flows: buildFlows([{ flow_id: 'flow-1', canonical_name: 'flow-1@1.0' }]),
      launchConfig: {
        ...EMPTY_LAUNCH_CONFIG,
        multirepository: false,
        flow: { flow_id: 'flow-1' } as LaunchConfig['flow'],
      },
      selectedFlowId: 'flow-1',
    });

    await waitFor(() => expect(message.info).toHaveBeenCalled());
    expect(message.warning).toHaveBeenCalledWith(
      "Could not resolve the source run's Flow repository — please verify the selection manually",
    );
  });
});
