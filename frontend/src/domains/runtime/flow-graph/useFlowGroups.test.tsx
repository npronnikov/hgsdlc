import { act, renderHook, waitFor } from '@testing-library/react';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import type { FlowGraphNode } from '../lib/types';
import { useFlowGroupExpansion, useGroupedFlowGraph } from './useFlowGroups';
import { layoutFlowGroupBlocks } from '../lib/flowElkLayout';

vi.mock('../lib/flowElkLayout', () => ({ layoutFlowGroupBlocks: vi.fn() }));
const seed: FlowGraphNode[] = [{ id: 'a', position: { x: 12, y: 14 }, data: { groupId: 'g' } }];
const groups = [{ id: 'g', title: 'Group' }];
const toggle = vi.fn();
beforeEach(() => { vi.mocked(layoutFlowGroupBlocks).mockReset().mockImplementation(async (nodes) => nodes); });

describe('group view state', () => {
  it('preserves expansion for the same run and resets it for another run', () => {
    const { result, rerender } = renderHook(({ identity }) => useFlowGroupExpansion(identity), { initialProps: { identity: 'one' } });
    act(() => result.current.toggle('g'));
    rerender({ identity: 'one' });
    expect(result.current.expanded.has('g')).toBe(true);
    rerender({ identity: 'two' });
    expect(result.current.expanded.size).toBe(0);
    rerender({ identity: 'one' });
    expect(result.current.expanded.size).toBe(0);
  });
  it('does not relayout on status polling and moves pulse to the group', async () => {
    const { result, rerender } = renderHook(({ status }) => useGroupedFlowGraph({
      nodes: seed.map((node) => ({ ...node, data: { ...node.data, runStatus: status } })), edges: [], groups,
      expanded: new Set(['g']), toggle, direction: 'LR', execution: { nodeId: 'a', status },
    }), { initialProps: { status: 'running' } });
    await waitFor(() => expect(result.current.pending).toBe(false));
    rerender({ status: 'waiting_gate' });
    expect(layoutFlowGroupBlocks).toHaveBeenCalledTimes(1);
    expect(result.current.nodes.find((node) => node.type === 'flowGroup')?.data.runStatus).toBe('waiting_gate');
    expect(result.current.nodes.find((node) => node.id === 'a')?.data.suppressRunPulse).toBe(true);
  });
  it('discards stale async layouts and never passes group events to canonical state', async () => {
    const resolves: Array<(nodes: FlowGraphNode[]) => void> = [];
    vi.mocked(layoutFlowGroupBlocks).mockImplementation(() => new Promise((resolve) => resolves.push(resolve)));
    const { result, rerender } = renderHook(({ expanded }) => useGroupedFlowGraph({
      nodes: seed, edges: [], groups, expanded: new Set(expanded), toggle, direction: 'TB',
    }), { initialProps: { expanded: [] as string[] } });
    const collapsed = result.current.nodes;
    rerender({ expanded: ['g'] });
    await act(async () => resolves[0]?.(collapsed));
    expect(result.current.pending).toBe(true);
    const expanded = result.current.nodes.filter((node) => node.type === 'flowGroup');
    await act(async () => resolves[1]?.(expanded));
    expect(result.current.pending).toBe(false);
    expect(result.current.nodes.some((node) => node.id === 'a')).toBe(true);
    expect(result.current.toCanonicalChanges([{ id: collapsed[0]!.id, type: 'remove' }])).toEqual([]);
    const node = result.current.nodes.find((item) => item.id === 'a')!;
    expect(result.current.toCanonicalChanges([{ type: 'position', id: 'a', position: { x: node.position.x + 8, y: node.position.y + 9 } }])[0])
      .toMatchObject({ id: 'a', position: { x: 20, y: 23 } });
    expect(seed[0]?.position).toEqual({ x: 12, y: 14 });
  });
});
