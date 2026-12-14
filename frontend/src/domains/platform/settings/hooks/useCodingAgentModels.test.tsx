import { act, renderHook, waitFor } from '@testing-library/react';
import { expect, it, vi } from 'vitest';
import { getCodingAgentModels } from '../api';
import type { CodingAgentModel } from '../model';
import { useCodingAgentModels } from './useCodingAgentModels';

vi.mock('../api', () => ({ getCodingAgentModels: vi.fn() }));

it('clears options on a configuration change and discards a late result for the same agent', async () => {
  let loadPreviousModels: (models: CodingAgentModel[]) => void = () => {};
  vi.mocked(getCodingAgentModels)
    .mockResolvedValueOnce([{ model_id: 'old-model' }])
    .mockReturnValueOnce(new Promise((resolve) => { loadPreviousModels = resolve; }))
    .mockResolvedValueOnce([{ model_id: 'new-model' }]);
  const { result, rerender } = renderHook(({ configuration }) => useCodingAgentModels('qwen', configuration), {
    initialProps: { configuration: 'old-config' },
  });
  await waitFor(() => expect(result.current.modelOptions).toEqual([{ value: 'old-model', label: 'old-model' }]));
  act(() => result.current.reload());
  rerender({ configuration: 'new-config' });
  expect(result.current.modelOptions).toEqual([]);
  await act(async () => loadPreviousModels([{ model_id: 'late-old-model' }]));

  expect(result.current.modelOptions).toEqual([{ value: 'new-model', label: 'new-model' }]);
});
