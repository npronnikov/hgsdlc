import { act, renderHook, waitFor } from '@testing-library/react';
import { beforeEach, expect, it, vi } from 'vitest';
import { preflightMcpRefs } from '../api';
import { useMcpPreflight } from './useMcpPreflight';

vi.mock('../api', () => ({ preflightMcpRefs: vi.fn() }));

beforeEach(() => vi.mocked(preflightMcpRefs).mockReset());

it('blocks launch on missing refs and becomes ready for another project', async () => {
  vi.mocked(preflightMcpRefs)
    .mockResolvedValueOnce([{ node_id: 'ai', mcp_ref: 'demo-ticket', code: 'MCP_REF_NOT_FOUND' }])
    .mockResolvedValueOnce([]);
  const { result, rerender } = renderHook(
    ({ projectId }) => useMcpPreflight({ projectId, flowCanonicalName: 'flow@1.0' }),
    { initialProps: { projectId: 'project-a' } },
  );

  await waitFor(() => expect(result.current.issues).toHaveLength(1));
  expect(result.current.ready).toBe(false);
  rerender({ projectId: 'project-b' });
  await waitFor(() => expect(result.current.ready).toBe(true));
  expect(preflightMcpRefs).toHaveBeenCalledTimes(2);
});

it('discards a stale result after the selected project changes', async () => {
  let resolveOld!: (value: []) => void;
  vi.mocked(preflightMcpRefs)
    .mockImplementationOnce(() => new Promise((resolve) => { resolveOld = resolve; }))
    .mockResolvedValueOnce([{ node_id: 'ai', mcp_ref: 'demo-ticket', code: 'MCP_REF_DISABLED' }]);
  const { result, rerender } = renderHook(
    ({ projectId }) => useMcpPreflight({ projectId, flowCanonicalName: 'flow@1.0' }),
    { initialProps: { projectId: 'project-a' } },
  );

  rerender({ projectId: 'project-b' });
  await waitFor(() => expect(result.current.issues[0]?.code).toBe('MCP_REF_DISABLED'));
  act(() => resolveOld([]));
  expect(result.current.issues[0]?.code).toBe('MCP_REF_DISABLED');
  expect(result.current.ready).toBe(false);
});
