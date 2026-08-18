/**
 * useRunLaunchPrefill — тесты машины фаз префилла из ?retryRunId=.
 * Проб-компонент рендерит хук с управляемыми из теста пропсами
 * (projects/flows/launchConfig подменяются rerender'ом — как асинхронная
 * загрузка данных в useRunLaunchForm).
 */

import { describe, expect, it, vi, beforeEach, afterEach } from 'vitest';
import { render, waitFor } from '@testing-library/react';
import type { FormInstance } from 'antd';
import { Form } from 'antd';
import { MemoryRouter } from 'react-router-dom';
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
    debug_mode: false,
    env: { TEAM: 'core' },
    outbound_hooks: ['hook-1', 'hook-gone'],
    repository_aliases: ['main', 'deleted-repo'],
    flow_repository_alias: 'main',
    repository_branch_overrides: { main: 'develop', 'deleted-repo': 'release/x' },
    ...overrides,
  };
}

interface ProbeArgs {
  projects: PipelineProject[];
  flows: PipelineFlow[];
  launchConfig: LaunchConfig;
  selectedFlowId: string | null;
}

interface Harness {
  form: FormInstance | null;
  handleProjectChange: ReturnType<typeof vi.fn>;
  handleFlowChange: ReturnType<typeof vi.fn>;
  handleRepositoryAliasesChange: ReturnType<typeof vi.fn>;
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
    handleProjectChange: harness.handleProjectChange,
    handleFlowChange: harness.handleFlowChange,
    handleRepositoryAliasesChange: harness.handleRepositoryAliasesChange,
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
  };
  return harness;
}

const PROJECT: PipelineProject = {
  id: 'project-1',
  name: 'Project One',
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
    vi.mocked(fetchRunLaunchParams).mockResolvedValue(buildParams());
    const harness = buildHarness();
    const args: ProbeArgs = {
      projects: [],
      flows: [],
      launchConfig: EMPTY_LAUNCH_CONFIG,
      selectedFlowId: null,
    };
    const view = renderProbe(harness, args);

    view.rerender(
      <MemoryRouter initialEntries={['/run-launch?retryRunId=run-1']}>
        <Probe
          harness={harness}
          args={{
            ...args,
            projects: [PROJECT],
            flows: buildFlows([{ flow_id: 'flow-1', canonical_name: 'flow-1@1.0' }]),
          }}
        />
      </MemoryRouter>,
    );

    await waitFor(() => expect(harness.handleProjectChange).toHaveBeenCalledWith('project-1'));
    expect(harness.handleFlowChange).toHaveBeenCalledWith('flow-1');

    view.rerender(
      <MemoryRouter initialEntries={['/run-launch?retryRunId=run-1']}>
        <Probe
          harness={harness}
          args={{
            ...args,
            projects: [PROJECT],
            flows: buildFlows([{ flow_id: 'flow-1', canonical_name: 'flow-1@1.0' }]),
            selectedFlowId: 'flow-1',
            launchConfig: { ...EMPTY_LAUNCH_CONFIG, flow: { flow_id: 'flow-1' } as LaunchConfig['flow'] },
          }}
        />
      </MemoryRouter>,
    );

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
    expect(harness.handleRepositoryAliasesChange).toHaveBeenCalledWith(['main']);
    expect(message.warning).not.toHaveBeenCalled();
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

  it('applies only request fields with a warning when the flow is not launchable', async () => {
    vi.mocked(fetchRunLaunchParams).mockResolvedValue(buildParams());
    const harness = buildHarness();
    renderProbe(harness, {
      projects: [PROJECT],
      flows: buildFlows([{ flow_id: 'other-flow', canonical_name: 'other-flow@1.0' }]),
      launchConfig: EMPTY_LAUNCH_CONFIG,
      selectedFlowId: null,
    });

    await waitFor(() => expect(message.info).toHaveBeenCalled());
    expect(harness.handleFlowChange).not.toHaveBeenCalled();
    expect(message.warning).toHaveBeenCalledWith(
      expect.stringContaining('flow-1@1.0'),
    );
    const values = harness.form?.getFieldsValue(true) as Record<string, unknown>;
    expect(values.feature_request).toBe('Repeat me');
    expect(values.env).toEqual({ TEAM: 'core' });
    expect(harness.handleRepositoryAliasesChange).not.toHaveBeenCalled();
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
});
