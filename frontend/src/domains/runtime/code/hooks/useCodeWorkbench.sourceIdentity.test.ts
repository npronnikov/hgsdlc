import { act, renderHook } from '@testing-library/react';
import { beforeEach, expect, it, vi } from 'vitest';
import { apiRequest } from '@shared/api/request';
import { createGateCodeDataSource } from '../api/gateCodeDataSource';
import { createRunCodeDataSource } from '../api/runCodeDataSource';
import { useCodeWorkbench } from './useCodeWorkbench';

vi.mock('@shared/api/request', () => ({ apiRequest: vi.fn() }));

beforeEach(() => { vi.mocked(apiRequest).mockReset(); });

it.each(['gate', 'run'] as const)('keeps the last successful %s data when its recreated adapter fails', async (kind) => {
  const createSource = (id: string) => kind === 'gate'
    ? createGateCodeDataSource(id, { artifacts: [] })
    : createRunCodeDataSource(id);
  const changes = [{ path: 'readme.md', status: 'modified' }];
  vi.mocked(apiRequest).mockResolvedValueOnce({
    changes, git_changes: changes, files_changed: 1, git_summary: { files_changed: 1 },
  });
  const { result, rerender } = renderHook(({ source }) => useCodeWorkbench({
    dataSource: source, backgroundRefreshEnabled: false,
  }), { initialProps: { source: createSource('first') } });
  await act(async () => {});
  const previous = result.current.changes;
  const summary = result.current.summary;
  expect(previous).toHaveLength(1);
  vi.mocked(apiRequest).mockRejectedValue(new Error('offline'));
  await act(async () => rerender({ source: createSource('first') }));
  expect(result.current.changes).toBe(previous);
  expect(result.current.summary).toBe(summary);
  // A genuinely different run/gate must not inherit those retained results.
  await act(async () => rerender({ source: createSource('second') }));
  expect(result.current.changes).toEqual([]);
  expect(result.current.summary.filesChanged).toBe(0);
});
