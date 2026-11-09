import { beforeEach, expect, it, vi } from 'vitest';
import { apiRequest } from '@shared/index';
import {
  getDebugContinuationOptions,
  getCurrentDebugContinuation,
  postDebugContinuation,
  retryDebugContinuation,
} from './flowDebugApi';

vi.mock('@shared/index', async () => {
  const actual = await vi.importActual<typeof import('@shared/index')>('@shared/index');
  return { ...actual, apiRequest: vi.fn(), idempotencyHeader: () => 'request-key' };
});

beforeEach(() => vi.clearAllMocks());

it('sends exact checkpoint and resource versions without YAML or restore policy', async () => {
  vi.mocked(apiRequest).mockResolvedValue({ operation_id: 'op-1', status: 'COMMITTED' });
  await postDebugContinuation('run-1', 'attempt-a-2', 4, 8);
  expect(apiRequest).toHaveBeenCalledWith('/runs/run-1/debug-continuations', {
    method: 'POST',
    headers: { 'Idempotency-Key': 'request-key' },
    body: {
      checkpoint_node_execution_id: 'attempt-a-2',
      expected_draft_resource_version: 4,
      expected_run_resource_version: 8,
    },
  });
});

it('addresses options by node and retry by the existing operation', async () => {
  vi.mocked(apiRequest).mockResolvedValue({});
  await getDebugContinuationOptions('run-1', 'A');
  await getCurrentDebugContinuation('run-1');
  await retryDebugContinuation('run-1', 'op-1');
  expect(vi.mocked(apiRequest).mock.calls.map(([url]) => url)).toEqual([
    '/runs/run-1/debug-continuation/options?node_id=A',
    '/runs/run-1/debug-continuations/current',
    '/runs/run-1/debug-continuations/op-1/retry',
  ]);
});
