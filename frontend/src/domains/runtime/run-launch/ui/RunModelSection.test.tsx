import { render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { Form } from 'antd';
import { describe, expect, it, vi } from 'vitest';
import { ApiRequestError } from '@shared/index';
import type { UseRunLaunchResult } from '../hooks';
import type { RunModelPreflightResponse } from '../model';
import { RunModelSection } from './RunModelSection';

function preflightData(
  overrides: Partial<RunModelPreflightResponse> = {},
): RunModelPreflightResponse {
  return {
    available_models: [{ model_id: 'model-a', name: 'Model A' }],
    selected_model: 'model-a',
    defaulted_node_ids: [],
    unavailable_model_nodes: [],
    ...overrides,
  };
}

function renderSection(
  modelPreflight: Partial<UseRunLaunchResult['modelPreflight']> = {},
): ReturnType<typeof render> {
  const vm = {
    selectedProjectId: 'project-1',
    selectedFlowCanonical: 'flow-1@1.0',
    modelPreflight: {
      data: null,
      loading: false,
      error: null,
      ready: false,
      retry: vi.fn(),
      ...modelPreflight,
    },
  } as unknown as UseRunLaunchResult;
  return render(
    <Form layout="vertical">
      <RunModelSection vm={vm} />
    </Form>,
  );
}

describe('RunModelSection', () => {
  it('renders the model field with defaulted and unavailable node notices', () => {
    renderSection({
      data: preflightData({
        defaulted_node_ids: ['draft'],
        unavailable_model_nodes: [{
          node_id: 'review',
          configured_model: 'legacy',
          effective_model: 'model-a',
        }],
      }),
      ready: true,
    });

    expect(screen.getByText('Coding agent model')).toBeInTheDocument();
    expect(screen.getByText('Used for AI nodes without a model and for configured models unavailable to this agent.')).toBeInTheDocument();
    expect(screen.queryByText('1 AI node(s) without a model will use this selection.')).not.toBeInTheDocument();
    expect(screen.getByText('1 unavailable node model(s) will be replaced after confirmation.')).toBeInTheDocument();
  });

  it('surfaces the backend error instead of a generic sentence', async () => {
    const retry = vi.fn();
    renderSection({
      error: new ApiRequestError(
        'RUN_MODEL_UNAVAILABLE: model-x is not available for this agent',
        'RUN_MODEL_UNAVAILABLE',
        [],
        409,
      ),
      retry,
    });

    expect(screen.getByText('Coding agent models are unavailable')).toBeInTheDocument();
    expect(screen.getByText('RUN_MODEL_UNAVAILABLE: model-x is not available for this agent')).toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: 'Retry' }));
    expect(retry).toHaveBeenCalledTimes(1);
  });

  it('hides the error reason when the failure carries no message', () => {
    renderSection({ error: {} });

    expect(screen.getByText('Coding agent models are unavailable')).toBeInTheDocument();
    expect(document.querySelector('.ant-alert-description')).toBeNull();
  });

  it('renders nothing before a project and flow are selected', () => {
    const vm = {
      selectedProjectId: null,
      selectedFlowCanonical: null,
      modelPreflight: { data: preflightData(), loading: false, error: null, ready: true, retry: vi.fn() },
    } as unknown as UseRunLaunchResult;
    const { container } = render(
      <Form layout="vertical">
        <RunModelSection vm={vm} />
      </Form>,
    );
    expect(container.querySelector('.run-launch-model-section')).toBeNull();
    expect(container.querySelector('.ant-alert')).toBeNull();
    expect(screen.queryByText('Coding agent model')).not.toBeInTheDocument();
  });
});
