import { renderHook, waitFor } from '@testing-library/react';
import { beforeEach, expect, it, vi } from 'vitest';
import { apiRequest } from '../api/request';
import { useCodingAgents } from './useCodingAgents';

vi.mock('../api/request', () => ({ apiRequest: vi.fn() }));
vi.mock('../ui/notifications', () => ({ message: { errorFrom: vi.fn() } }));

beforeEach(() => { vi.mocked(apiRequest).mockReset(); });

it('preserves backend identifiers, labels, formats and validation rules', async () => {
  vi.mocked(apiRequest).mockResolvedValue({
    default_coding_agent: 'server-agent',
    agents: [{ id: 'server-agent', label: 'Server agent', subagent_language: 'custom-format', subagent_file_extension: '.definition' }],
    reserved_repository_aliases: ['reserved-by-server'],
  });

  const { result } = renderHook(() => useCodingAgents());
  await waitFor(() => expect(result.current.loading).toBe(false));

  expect(result.current.options).toEqual([{ value: 'server-agent', label: 'Server agent' }]);
  expect(result.current.agents[0]?.subagent_language).toBe('custom-format');
  expect(result.current.reserved_repository_aliases).toEqual(['reserved-by-server']);
});

it('leaves the catalog empty when the backend is unavailable', async () => {
  const error = new Error('unavailable');
  vi.mocked(apiRequest).mockRejectedValue(error);
  const { result } = renderHook(() => useCodingAgents());
  await waitFor(() => expect(result.current.loading).toBe(false));

  expect(result.current.options).toEqual([]);
  expect(result.current.default_coding_agent).toBe('');
  expect(result.current.error).toBe(error);
});
