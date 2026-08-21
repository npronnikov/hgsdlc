import { act, render } from '@testing-library/react';
import { beforeEach, describe, expect, it, vi } from 'vitest';

vi.mock('../api', async (importOriginal) => ({
  ...(await importOriginal<typeof import('../api')>()),
  fetchRunGates: vi.fn(),
}));

import { fetchRunGates } from '../api';
import { useRunGateRows } from './useRunGateRows';
import type { UseRunGateRows } from './useRunGateRows';
import { notifyGateAskSettled } from './useGateChat';

interface HarnessProps {
  enabled: boolean;
  runId: string | null;
  currentGateId: string | null;
  benchmarkRun: boolean;
}

// Прокидывает пропсы в хук и позволяет менять их поверх рендера.
function renderRows(initial: HarnessProps): {
  current: HarnessProps;
  out: UseRunGateRows;
  rerender: () => void;
} {
  const current: HarnessProps = { ...initial };
  const out = {} as UseRunGateRows;
  function Harness(props: HarnessProps): null {
    Object.assign(current, props);
    const rows = useRunGateRows(props);
    Object.assign(out, rows);
    return null;
  }
  const { rerender } = render(
    <Harness {...initial} />,
  );
  return {
    current,
    out,
    rerender: () => rerender(<Harness {...(current as HarnessProps)} />),
  };
}

function setProps(h: { current: HarnessProps; rerender: () => void }, patch: Partial<HarnessProps>): void {
  act(() => {
    Object.assign(h.current, patch);
    h.rerender();
  });
}

const gateRow = (gateId: string, over: Record<string, unknown> = {}) => ({
  gate_id: gateId,
  node_id: `node-${gateId}`,
  gate_kind: 'human_approval',
  status: 'awaiting_decision',
  chat_conversation_id: null,
  chat_title: null,
  ...over,
});

beforeEach(() => {
  vi.clearAllMocks();
  vi.mocked(fetchRunGates).mockResolvedValue([]);
});

describe('useRunGateRows auto-select state machine', () => {
  it('follows the live gate row and auto-returns to chats when it closes', async () => {
    const h = renderRows({ enabled: true, runId: 'r-1', currentGateId: null, benchmarkRun: false });
    expect(h.out.selectedGateId).toBeNull();

    setProps(h, { currentGateId: 'g-live' });
    expect(h.out.selectedGateId).toBe('g-live');

    setProps(h, { currentGateId: null });
    expect(h.out.selectedGateId).toBeNull();
  });

  it('keeps a manually picked row when a different gate closes', async () => {
    const h = renderRows({ enabled: true, runId: 'r-1', currentGateId: 'g-live', benchmarkRun: false });
    await act(async () => {
      h.out.selectGate('g-closed');
    });
    setProps(h, { currentGateId: null });
    expect(h.out.selectedGateId).toBe('g-closed');
  });

  it('benchmark runs never auto-select the gate row (and undo a premature follow)', async () => {
    const h = renderRows({ enabled: true, runId: 'r-1', currentGateId: null, benchmarkRun: true });
    setProps(h, { currentGateId: 'g-live' });
    expect(h.out.selectedGateId).toBeNull();

    // Флаг пришёл позже авто-выбора — выбор откатывается, ручная другая строка жива.
    const late = renderRows({ enabled: true, runId: 'r-1', currentGateId: 'g-live', benchmarkRun: false });
    expect(late.out.selectedGateId).toBe('g-live');
    setProps(late, { benchmarkRun: true });
    expect(late.out.selectedGateId).toBeNull();
  });

  it('switching the run resets the selection until the new run resolves its gate', async () => {
    const h = renderRows({ enabled: true, runId: 'r-1', currentGateId: 'g-1', benchmarkRun: false });
    expect(h.out.selectedGateId).toBe('g-1');
    setProps(h, { runId: 'r-2', currentGateId: null });
    expect(h.out.selectedGateId).toBeNull();
    setProps(h, { currentGateId: 'g-2' });
    expect(h.out.selectedGateId).toBe('g-2');
  });

  it('fetches rows per run and refetches when the live gate changes', async () => {
    vi.mocked(fetchRunGates).mockResolvedValue([gateRow('g-live', { node_id: 'review-change' })]);
    const h = renderRows({ enabled: true, runId: 'r-1', currentGateId: null, benchmarkRun: false });
    await act(async () => {});
    expect(fetchRunGates).toHaveBeenCalledTimes(1);
    setProps(h, { currentGateId: 'g-live' });
    await act(async () => {});
    expect(fetchRunGates).toHaveBeenCalledTimes(2);
    expect(h.out.rows.map((r) => r.gateId)).toEqual(['g-live']);
    expect(h.out.rows[0]?.label).toBe('review-change');
  });

  it('disabled (non-run page) keeps selection empty', async () => {
    const h = renderRows({ enabled: false, runId: null, currentGateId: null, benchmarkRun: false });
    await act(async () => {});
    expect(fetchRunGates).not.toHaveBeenCalled();
    expect(h.out.selectedGateId).toBeNull();
    expect(h.out.rows).toEqual([]);
  });

  it('a failed list refetch keeps the previous rows instead of wiping them', async () => {
    vi.mocked(fetchRunGates).mockResolvedValueOnce([gateRow('g-live', { chat_conversation_id: 'c-1' })]);
    const h = renderRows({ enabled: true, runId: 'r-1', currentGateId: null, benchmarkRun: false });
    await act(async () => {});
    expect(h.out.rows.map((r) => r.gateId)).toEqual(['g-live']);

    vi.mocked(fetchRunGates).mockRejectedValueOnce(new Error('500'));
    setProps(h, { currentGateId: 'g-live' });
    await act(async () => {});
    expect(fetchRunGates).toHaveBeenCalledTimes(2);
    expect(h.out.rows.map((r) => r.gateId)).toEqual(['g-live']);
  });

  it('refetches the rows after a gate ask settles (turn creates the GATE conversation)', async () => {
    vi.mocked(fetchRunGates).mockResolvedValue([gateRow('g-live', { chat_conversation_id: null })]);
    const h = renderRows({ enabled: true, runId: 'r-1', currentGateId: 'g-live', benchmarkRun: false });
    await act(async () => {});
    expect(fetchRunGates).toHaveBeenCalledTimes(1);

    vi.mocked(fetchRunGates).mockResolvedValue([
      gateRow('g-live', { chat_conversation_id: 'c-1', chat_title: 'Review changes.' }),
    ]);
    act(() => {
      notifyGateAskSettled();
    });
    await act(async () => {});
    expect(fetchRunGates).toHaveBeenCalledTimes(2);
    expect(h.out.rows[0]).toMatchObject({ label: 'Review changes.', conversationId: 'c-1' });
  });
});
