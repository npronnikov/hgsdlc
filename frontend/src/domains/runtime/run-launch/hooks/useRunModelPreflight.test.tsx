import { Form } from 'antd';
import { renderHook, waitFor } from '@testing-library/react';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { preflightRunModels } from '../api';
import { useRunModelPreflight } from './useRunModelPreflight';

vi.mock('../api', () => ({ preflightRunModels: vi.fn() }));

describe('useRunModelPreflight', () => {
  beforeEach(() => vi.mocked(preflightRunModels).mockReset());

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
});
