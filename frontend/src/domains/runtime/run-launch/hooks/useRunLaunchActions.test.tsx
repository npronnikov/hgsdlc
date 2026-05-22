import { act, render, renderHook, screen, waitFor } from '@testing-library/react';
import type { ReactNode } from 'react';
import { Modal } from 'antd';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { createRun } from '../api';
import type { RunModelPreflightResponse } from '../model';
import { useRunLaunchActions } from './useRunLaunchActions';

const mocks = vi.hoisted(() => ({
  navigate: vi.fn(),
  retry: vi.fn(),
  errorFrom: vi.fn(),
}));

vi.mock('react-router-dom', () => ({ useNavigate: () => mocks.navigate }));
vi.mock('../api', () => ({ createRun: vi.fn() }));
vi.mock('@shared/index', () => ({
  message: {
    error: vi.fn(),
    errorFrom: mocks.errorFrom,
    success: vi.fn(),
  },
  isFormValidationError: () => false,
  writeLastRunId: vi.fn(),
}));

import { message } from '@shared/index';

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
    const { result } = renderActions(preflightWithReplacement());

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
    expect(createRun).toHaveBeenCalledWith(expect.objectContaining({
      confirmedModelReplacements: preflightWithReplacement().unavailable_model_nodes,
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
    expect(createRun).toHaveBeenCalledWith(expect.objectContaining({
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

    expect(createRun).toHaveBeenCalledWith(expect.objectContaining({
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
