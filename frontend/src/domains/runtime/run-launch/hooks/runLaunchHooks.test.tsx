import { ApiRequestError } from '@shared/index';
// Слитный сьют: 4 исходных файлов (рецепт merge-suites v2 + канонический мок-харнесс).

import { act, render, renderHook, screen, waitFor } from '@testing-library/react';
import { useState } from 'react';
import type { ReactNode } from 'react';
import { Form, Input, Modal, Select } from 'antd';
import type { FormInstance } from 'antd';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { MemoryRouter } from 'react-router-dom';
import {
  createRun,
  fetchFlowDetails,
  fetchFlows,
  fetchProjects,
  fetchRunLaunchParams,
  fetchRuntimeSettings,
  preflightRunModels,
} from '../api';
import { message } from '@shared/index';
import type { PublishModeOption } from '@shared/index';
import type { PipelineFlow, PipelineProject } from '@domains/project/pipeline';
import { useRunLaunchActions } from './useRunLaunchActions';
import { useRunLaunchPrefill } from './useRunLaunchPrefill';
import { useRunLaunchForm } from './useRunLaunchForm';
import type { UseRunLaunchFormResult } from './useRunLaunchForm.types';
import { useRunModelPreflight } from './useRunModelPreflight';
import { FeatureRequestComposer } from '../ui/ParamsSection';
import type { UseRunLaunchResult } from '../hooks';
import type { LaunchConfig, RunModelPreflightResponse, RunLaunchParams } from '../model';

const mocks = vi.hoisted(() => ({ navigate: vi.fn(), retry: vi.fn(), errorFrom: vi.fn() }));

vi.mock('react-router-dom', async () => {
  const actual = await vi.importActual<typeof import('react-router-dom')>('react-router-dom');
  return { ...actual, useNavigate: () => mocks.navigate };
});

// Не импортируем настоящий API внутри фабрики: runLaunchApi → pipeline →
// run-launch возвращается к этому модулю и загружает хуки до установки моков.
// Каждый тест явно задаёт ответы API, общих реальных запросов здесь нет.
vi.mock('../api', () => ({
  createRun: vi.fn(),
  preflightRunModels: vi.fn(),
  fetchRunLaunchParams: vi.fn(),
  fetchProjects: vi.fn(),
  fetchFlows: vi.fn(),
  fetchFlowDetails: vi.fn(),
  fetchRuntimeSettings: vi.fn(),
}));

vi.mock('@shared/index', async () => {
  const actual = await vi.importActual<typeof import('@shared/index')>('@shared/index');
  return {
    ...actual,
    message: {
      info: vi.fn(),
      warning: vi.fn(),
      error: vi.fn(),
      errorFrom: mocks.errorFrom,
      success: vi.fn(),
    },
    writeLastRunId: vi.fn(),
  };
});

beforeEach(() => {
  vi.resetAllMocks();
});

describe('useRunLaunchActions.test', () => {
describe('useRunLaunchActions', () => {
  beforeEach(() => {
    vi.clearAllMocks();
  });

  it('allows only one launch while replacement confirmation is open', async () => {
    const confirmations: Array<{
      onOk?: () => void;
      onCancel?: () => void;
      okText?: ReactNode;
      cancelText?: ReactNode;
    }> = [];
    vi.spyOn(Modal, 'confirm').mockImplementation((config) => {
      confirmations.push(config);
      return { destroy: vi.fn(), update: vi.fn() } as never;
    });
    vi.mocked(createRun).mockResolvedValue({ run_id: 'run-1' });
    const catalog = { schema_version: 1, profile_key: 'v1:' + 'a'.repeat(64), catalog_revision: 3 } as const;
    const { result } = renderActions({ ...preflightWithReplacement(), catalog });

    let first!: Promise<void>;
    let second!: Promise<void>;
    act(() => {
      first = result.current.handleLaunch();
      second = result.current.handleLaunch();
    });
    await waitFor(() => expect(Modal.confirm).toHaveBeenCalled());

    expect(Modal.confirm).toHaveBeenCalledTimes(1);
    expect(confirmations[0]?.okText).toBeUndefined();
    expect(confirmations[0]?.cancelText).toBeUndefined();
    act(() => confirmations[0]?.onOk?.());
    await Promise.all([first, second]);
    expect(createRun).toHaveBeenCalledTimes(1);
    expect(vi.mocked(createRun).mock.calls[0]?.[0]).toEqual(expect.objectContaining({
      confirmedModelReplacements: preflightWithReplacement().unavailable_model_nodes,
      modelCatalogConfirmation: catalog,
    }));
  });

  it('releases the launch lock when confirmation is cancelled', async () => {
    const confirmations: Array<{ onCancel?: () => void }> = [];
    vi.spyOn(Modal, 'confirm').mockImplementation((config) => {
      confirmations.push(config);
      return { destroy: vi.fn(), update: vi.fn() } as never;
    });
    const { result } = renderActions(preflightWithReplacement());

    let first!: Promise<void>;
    act(() => {
      first = result.current.handleLaunch();
    });
    await waitFor(() => expect(confirmations).toHaveLength(1));
    act(() => confirmations[0]?.onCancel?.());
    await first;
    act(() => {
      void result.current.handleLaunch();
    });
    await waitFor(() => expect(confirmations).toHaveLength(2));
    act(() => confirmations[1]?.onCancel?.());
  });

  it('renders every model replacement as a separate modal element', async () => {
    const confirmations: Array<{ content?: ReactNode; onCancel?: () => void }> = [];
    vi.spyOn(Modal, 'confirm').mockImplementation((config) => {
      confirmations.push(config);
      return { destroy: vi.fn(), update: vi.fn() } as never;
    });
    const preflight = preflightWithReplacement();
    preflight.unavailable_model_nodes.push({
      node_id: 'review',
      configured_model: 'legacy-review',
      effective_model: 'model-a',
    });
    const { result } = renderActions(preflight);

    let launch!: Promise<void>;
    act(() => {
      launch = result.current.handleLaunch();
    });
    await waitFor(() => expect(confirmations).toHaveLength(1));
    render(<>{confirmations[0]?.content}</>);

    expect(screen.getByText('draft: legacy → model-a')).toBeInTheDocument();
    expect(screen.getByText('review: legacy-review → model-a')).toBeInTheDocument();
    act(() => confirmations[0]?.onCancel?.());
    await launch;
  });

  it('uses the currently selected run model in replacement confirmation and create payload', async () => {
    const confirmations: Array<{ content?: ReactNode; onOk?: () => void }> = [];
    vi.spyOn(Modal, 'confirm').mockImplementation((config) => {
      confirmations.push(config);
      return { destroy: vi.fn(), update: vi.fn() } as never;
    });
    vi.mocked(createRun).mockResolvedValue({ run_id: 'run-1' });
    const { result } = renderActions(preflightWithReplacement(), 'model-b');

    let launch!: Promise<void>;
    act(() => {
      launch = result.current.handleLaunch();
    });
    await waitFor(() => expect(Modal.confirm).toHaveBeenCalled());

    render(<>{confirmations[0]?.content}</>);
    expect(screen.getByText('draft: legacy → model-b')).toBeInTheDocument();
    act(() => confirmations[0]?.onOk?.());
    await launch;
    expect(vi.mocked(createRun).mock.calls[0]?.[0]).toEqual(expect.objectContaining({
      confirmedModelReplacements: [{
        node_id: 'draft',
        configured_model: 'legacy',
        effective_model: 'model-b',
      }],
    }));
  });

  it.each(['RUN_MODEL_UNAVAILABLE', 'RUN_MODEL_CONFIRMATION_STALE'])(
    'refreshes preflight after %s',
    async (code) => {
      vi.mocked(createRun).mockRejectedValue(Object.assign(new Error('catalog changed'), { code }));
      const { result } = renderActions({
        available_models: [{ model_id: 'model-a', name: 'Model A' }],
        selected_model: 'model-a',
        defaulted_node_ids: [],
        unavailable_model_nodes: [],
      });

      await act(async () => result.current.handleLaunch());

      expect(mocks.retry).toHaveBeenCalledTimes(1);
      expect(mocks.errorFrom).toHaveBeenCalled();
    },
  );

  it('blocks launch while the model preflight is not ready', async () => {
    const { result } = renderActions(
      {
        available_models: [],
        selected_model: 'model-a',
        defaulted_node_ids: [],
        unavailable_model_nodes: [],
      },
      'model-a',
      { ready: false },
    );

    await act(async () => result.current.handleLaunch());

    expect(message.error).toHaveBeenCalledWith('Wait until coding agent models are loaded');
    expect(Modal.confirm).not.toHaveBeenCalled();
    expect(createRun).not.toHaveBeenCalled();
  });

  it('retries the frozen launch and explicitly confirms a separate launch', async () => {
    const confirmations: Array<{ onOk?: () => void }> = [];
    vi.spyOn(Modal, 'confirm').mockImplementation((config) => {
      confirmations.push(config);
      return { destroy: vi.fn(), update: vi.fn() } as never;
    });
    let wireCalls = 0;
    vi.mocked(createRun).mockImplementation(async (_args, submission) => {
      if (!submission) throw new Error('Missing launch submission');
      submission.body ??= JSON.stringify(_args.values);
      if (++wireCalls <= 2) throw new TypeError('Fetch failed');
      return { run_id: 'run-new' };
    });
    const { result } = renderActions({
      available_models: [{ model_id: 'model-a', name: 'Model A' }],
      selected_model: 'model-a',
      defaulted_node_ids: [],
      unavailable_model_nodes: [],
    });

    await act(async () => result.current.handleLaunch());
    expect(result.current.retryAvailable).toBe(true);
    await act(async () => result.current.handleLaunch());
    const previous = vi.mocked(createRun).mock.calls[0]?.[1];
    expect(vi.mocked(createRun).mock.calls[1]?.[1]).toBe(previous);
    expect(confirmations).toHaveLength(0);

    let newLaunch!: Promise<void>;
    act(() => { newLaunch = result.current.handleNewLaunch(); });
    await waitFor(() => expect(confirmations).toHaveLength(1));
    expect(createRun).toHaveBeenCalledTimes(2);
    act(() => confirmations[0]?.onOk?.());
    await act(async () => newLaunch);

    expect(vi.mocked(createRun).mock.calls[2]?.[1]?.requestKey).not.toBe(previous?.requestKey);
    expect(result.current.retryAvailable).toBe(false);
  });

  it('passes user_files from validateFields through to createRun', async () => {
    vi.mocked(createRun).mockResolvedValue({ run_id: 'run-1' });
    const userFiles = [{ uid: 'u1', name: 'spec.md', size: 12 }];
    const { result } = renderActions(
      {
        available_models: [{ model_id: 'model-a', name: 'Model A' }],
        selected_model: 'model-a',
        defaulted_node_ids: [],
        unavailable_model_nodes: [],
      },
      'model-a',
      {},
      { user_files: userFiles },
    );

    await act(async () => result.current.handleLaunch());

    expect(vi.mocked(createRun).mock.calls[0]?.[0]).toEqual(expect.objectContaining({
      values: expect.objectContaining({ user_files: userFiles }),
    }));
  });

  it('blocks launch when the model preflight failed without data', async () => {
    const { result } = renderActions(null, 'model-a', { ready: false });

    await act(async () => result.current.handleLaunch());

    expect(message.error).toHaveBeenCalledWith('Wait until coding agent models are loaded');
    expect(createRun).not.toHaveBeenCalled();
  });
});

function renderActions(
  data: RunModelPreflightResponse | null,
  runModel = 'model-a',
  preflight: { ready?: boolean } = {},
  extraValues: Record<string, unknown> = {},
) {
  const form = {
    getFieldValue: (key: string) => extraValues[key],
    validateFields: vi.fn().mockResolvedValue({
      project_id: 'project-1',
      feature_request: 'Do work',
      run_model: runModel,
      ...extraValues,
    }),
  };
  return renderHook(() => useRunLaunchActions({
    form: form as never,
    launchConfig: { multirepository: false, flow: null } as never,
    projects: [],
    selectedFlowCanonical: 'flow@1.0',
    repositoryAliasMapping: {},
    setRepositoryMappingOpen: vi.fn(),
    canLaunch: true,
    modelPreflight: { data, ready: preflight.ready ?? true, retry: mocks.retry },
  }));
}

function preflightWithReplacement(): RunModelPreflightResponse {
  return {
    available_models: [{ model_id: 'model-a', name: 'Model A' }],
    selected_model: 'model-a',
    defaulted_node_ids: [],
    unavailable_model_nodes: [{
      node_id: 'draft',
      configured_model: 'legacy',
      effective_model: 'model-a',
    }],
  };
}
});

describe('useRunModelPreflight.test', () => {
describe('useRunModelPreflight', () => {
  beforeEach(() => vi.mocked(preflightRunModels).mockReset());

  it('retries once after the catalog cooldown when an immediate retry still fails', async () => {
    const unavailable = new ApiRequestError('Unavailable', 'CODING_AGENT_MODEL_CATALOG_UNAVAILABLE', [], 503);
    vi.mocked(preflightRunModels).mockRejectedValueOnce(unavailable).mockRejectedValueOnce(unavailable)
      .mockResolvedValueOnce({
        available_models: [{ model_id: 'model-a', name: 'Model A' }],
        selected_model: 'model-a', defaulted_node_ids: [], unavailable_model_nodes: [],
      });
    const { result } = renderHook(() => {
      const [form] = Form.useForm();
      return useRunModelPreflight({ form, projectId: 'project-1', flowCanonicalName: 'flow@1.0' });
    });
    await waitFor(() => expect(result.current.error).toBe(unavailable));
    vi.useFakeTimers();
    try {
      await act(async () => { result.current.retry(); });
      expect(result.current.loading).toBe(true);
      expect(preflightRunModels).toHaveBeenCalledTimes(2);
      await act(async () => { await vi.advanceTimersByTimeAsync(10_000); });
      expect(result.current.ready).toBe(true);
      expect(preflightRunModels).toHaveBeenCalledTimes(3);
    } finally {
      vi.useRealTimers();
    }
  });

  it('uses the first model returned by the coding agent by default', async () => {
    vi.mocked(preflightRunModels).mockResolvedValue({
      available_models: [
        { model_id: 'model-a', name: 'Model A' },
        { model_id: 'model-b', name: 'Model B' },
      ],
      selected_model: 'model-a',
      defaulted_node_ids: ['draft'],
      unavailable_model_nodes: [],
    });

    const { result } = renderHook(() => {
      const [form] = Form.useForm();
      return {
        form,
        preflight: useRunModelPreflight({
          form,
          projectId: 'project-1',
          flowCanonicalName: 'flow@1.0',
        }),
      };
    });

    await waitFor(() => expect(result.current.preflight.ready).toBe(true));
    expect(result.current.form.getFieldValue('run_model')).toBe('model-a');
  });

  it('aborts the previous preflight when the selected flow changes', async () => {
    const signals: AbortSignal[] = [];
    vi.mocked(preflightRunModels).mockImplementation((_projectId, flowCanonicalName, _selectedModel, signal) => {
      signals.push(signal);
      if (flowCanonicalName === 'flow-a@1.0') {
        return new Promise(() => undefined);
      }
      return Promise.resolve({
        available_models: [{ model_id: 'model-b', name: 'Model B' }],
        selected_model: 'model-b',
        defaulted_node_ids: [],
        unavailable_model_nodes: [],
      });
    });

    const { result, rerender } = renderHook(
      ({ flowCanonicalName }) => {
        const [form] = Form.useForm();
        return {
          preflight: useRunModelPreflight({
            form,
            projectId: 'project-1',
            flowCanonicalName,
          }),
        };
      },
      { initialProps: { flowCanonicalName: 'flow-a@1.0' } },
    );
    await waitFor(() => expect(preflightRunModels).toHaveBeenCalledTimes(1));

    rerender({ flowCanonicalName: 'flow-b@1.0' });

    await waitFor(() => expect(result.current.preflight.ready).toBe(true));
    expect(signals).toHaveLength(2);
    expect(signals[0]!.aborted).toBe(true);
    expect(signals[1]!.aborted).toBe(false);
  });
});
});

describe('useRunLaunchPrefill.test', () => {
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
    expect(values.outbound_hooks).toBeUndefined();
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

  it('ignores legacy hook selections without warning on retry', async () => {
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
    expect(message.warning).not.toHaveBeenCalled();
    const values = harness.form?.getFieldsValue(true) as Record<string, unknown>;
    expect(values.outbound_hooks).toBeUndefined();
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
});

describe('useRunLaunchPrefill.composed.test', () => {
/**
 * useRunLaunchPrefill.composed — регрессионный тест порядка эффектов:
 * НАСТОЯЩИЙ useRunLaunchForm (сбрасывающие эффекты + префилл последним хуком)
 * + зарегистрированные Form.Item-ы. Проверяет сабмит-семантику:
 * validateFields() возвращает repository_aliases подмножеством исходника
 * и branch-оверрайды (панель открыта префиллом), значения не затёрты сбросами.
 */

const PROJECT: PipelineProject = {
  id: 'project-1',
  name: 'Project One',
  status: 'active',
  scm_provider_id: 'provider-1',
  repositories: [
    { alias: 'main', repo_url: 'git://example/main', default_branch: 'main' },
    { alias: 'api', repo_url: 'git://example/api', default_branch: 'main' },
  ],
};

const FLOW: PipelineFlow = {
  flow_id: 'flow-1',
  canonical_name: 'flow-1@1.0',
  status: 'published',
  lifecycle_status: 'active',
};

const FLOW_DETAILS: PipelineFlow = {
  flow_id: 'flow-1',
  canonical_name: 'flow-1@1.0',
  multirepository: false,
  flow_yaml: 'start_node_id: n1\nmultirepository: false\nnodes:\n  - id: n1\n    kind: ai\n',
};

const LAUNCH_PARAMS: RunLaunchParams = {
  run_id: 'run-1',
  project_id: 'project-1',
  flow_canonical_name: 'flow-1@1.0',
  flow_id: 'flow-1',
  feature_request: 'Repeat me',
  ai_session_mode: 'shared_run_session',
  publish_mode: 'branch',
  gate_mode: 'require_all_gates',
  run_model: null,
  debug_mode: false,
  env: { TEAM: 'core' },
  outbound_hooks: ['hook-1'],
  repository_aliases: ['main'],
  flow_repository_alias: 'main',
  repository_branch_overrides: { main: 'develop' },
  repository_alias_mapping: null,
  user_files: ['.hgsdlc/user_ctx/notes.txt'],
};

interface VmHolder {
  current: UseRunLaunchFormResult | null;
}

function ComposedProbe({ holder }: { holder: VmHolder }): JSX.Element {
  const [selectedProjectId, setSelectedProjectId] = useState<string | null>(null);
  const [selectedFlowId, setSelectedFlowId] = useState<string | null>(null);
  const [, setSelectedFlowCanonical] = useState<string | null>(null);
  const vm = useRunLaunchForm({
    selectedProjectId,
    setSelectedProjectId,
    selectedFlowId,
    setSelectedFlowId,
    setSelectedFlowCanonical,
  });
  holder.current = vm;
  return (
    <Form form={vm.form} layout="vertical">
      {/* композер задачи (feature_request/user_files/prev_user_files) переехал
          в TaskSection; для префилл-проб достаточно его одного */}
      <FeatureRequestComposer vm={vm as unknown as UseRunLaunchResult} />
      <Form.Item name="repository_aliases">
        <Select mode="multiple" options={vm.selectedProjectRepositoryOptions} />
      </Form.Item>
      <Form.Item name="flow_repository_alias" hidden>
        <Input />
      </Form.Item>
      {vm.branchOverridesOpen && (
        <Form.Item name={['repository_branch_overrides', 'main']}>
          <Input />
        </Form.Item>
      )}
    </Form>
  );
}

describe('useRunLaunchPrefill composed with useRunLaunchForm', () => {
  beforeEach(() => {
    vi.mocked(fetchProjects).mockResolvedValue([PROJECT]);
    vi.mocked(fetchFlows).mockResolvedValue([FLOW]);
    vi.mocked(fetchFlowDetails).mockResolvedValue(FLOW_DETAILS);
    vi.mocked(fetchRuntimeSettings).mockResolvedValue(null);
    vi.mocked(fetchRunLaunchParams).mockResolvedValue(LAUNCH_PARAMS);
    // usePublishModes ходит напрямую через apiRequest → GET /settings/publish-modes
    vi.stubGlobal(
      'fetch',
      vi.fn(async () =>
        new Response(
          JSON.stringify({
            status: 'ok',
            data: {
              options: [
                { code: 'branch', label: 'branch', enabled: true },
                { code: 'direct_push', label: 'direct_push', enabled: true },
              ],
            },
          }),
          { status: 200, headers: { 'content-type': 'application/json' } },
        ),
      ),
    );
    vi.mocked(message.info).mockClear();
    vi.mocked(message.warning).mockClear();
  });

  afterEach(() => {
    vi.unstubAllGlobals();
    vi.clearAllMocks();
  });

  it.each([
    { path: '/run-launch', aliases: ['main', 'api'] },
    { path: '/run-launch?retryRunId=run-1', aliases: ['main'] },
  ])('initializes repository fields at $path without a circular reference warning', async ({ path, aliases }) => {
    const consoleError = vi.spyOn(console, 'error');
    try {
      const holder: VmHolder = { current: null };
      render(
        <MemoryRouter initialEntries={[path]}>
          <ComposedProbe holder={holder} />
        </MemoryRouter>,
      );

      await waitFor(() => expect(holder.current?.selectedRepositoryAliasesValue).toEqual(aliases));
      expect(holder.current?.form.getFieldValue('flow_repository_alias')).toBe('main');
      expect(consoleError).not.toHaveBeenCalledWith('Warning: Warning: There may be circular references');
    } finally {
      consoleError.mockRestore();
    }
  });

  it.each([
    ['env_fields: [{key: TEAM, title: Team}]\n', ['TEAM']],
    ['', ['TEAM']],
  ])('keeps flow inputs with and without display metadata: %s', async (declarations, expected) => {
    vi.mocked(fetchFlowDetails).mockResolvedValue({ ...FLOW_DETAILS,
      flow_yaml: declarations + 'nodes: [{id: n1, type: ai, instruction: "Use env.TEAM"}]' });
    const holder: VmHolder = { current: null };
    render(<MemoryRouter initialEntries={['/run-launch?retryRunId=run-1']}>
      <ComposedProbe holder={holder} />
    </MemoryRouter>);
    await waitFor(() => expect(message.info).toHaveBeenCalled());
    expect(holder.current?.requiredEnvVars).toEqual(expected);
  });

  it('prefill survives form resets and reaches validateFields', async () => {
    const holder: VmHolder = { current: null };
    render(
      <MemoryRouter initialEntries={['/run-launch?retryRunId=run-1']}>
        <ComposedProbe holder={holder} />
      </MemoryRouter>,
    );

    await waitFor(() => expect(message.info).toHaveBeenCalled());
    await waitFor(() => expect(holder.current?.branchOverridesOpen).toBe(true));

    const values = await holder.current!.form.validateFields();
    expect(values.repository_aliases).toEqual(['main']);
    expect(values.repository_branch_overrides).toEqual({ main: 'develop' });
    expect(values.flow_repository_alias).toBe('main');
    expect(values.feature_request).toBe('Repeat me');
    expect(holder.current!.form.getFieldValue('env')).toEqual({ TEAM: 'core' });
    expect(holder.current!.launchConfig.flow?.flow_id).toBe('flow-1');
    expect(message.warning).not.toHaveBeenCalled();
  });

  it('prefills prev_user_files as a hint and keeps the upload empty', async () => {
    const holder: VmHolder = { current: null };
    render(
      <MemoryRouter initialEntries={['/run-launch?retryRunId=run-1']}>
        <ComposedProbe holder={holder} />
      </MemoryRouter>,
    );

    await waitFor(() => expect(message.info).toHaveBeenCalled());
    expect(await screen.findByText(
      'Attached in the source run: notes.txt — re-attach the source files to include them in the new run',
    )).toBeInTheDocument();

    const values = await holder.current!.form.validateFields();
    expect(values.prev_user_files).toEqual(['.hgsdlc/user_ctx/notes.txt']);
    expect(values.user_files).toBeUndefined();
  });
});
});
