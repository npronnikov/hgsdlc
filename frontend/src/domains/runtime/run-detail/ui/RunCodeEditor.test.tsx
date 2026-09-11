import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { act, render, screen } from '@testing-library/react';
import type { JSX } from 'react';
import { RunCodeEditor } from './RunCodeEditor';

// RunCodeEditor делегирует верстак и источник данных в @domains/runtime/code — мокаем их,
// чтобы тестировать локальную логику polling, read-only gating и default panel.
let lastWorkbenchProps: {
  editMode?: string;
  defaultPanel?: string;
  showFullTree?: boolean;
  refreshKey?: number;
} | null = null;

vi.mock('@domains/runtime/code', () => ({
  CodeChangesWorkbench: (props: Record<string, unknown>): JSX.Element => {
    lastWorkbenchProps = props as {
      editMode?: string;
      defaultPanel?: string;
      showFullTree?: boolean;
      refreshKey?: number;
    };
    return <div data-testid="workbench-mock">{String(props.refreshKey)}</div>;
  },
  createRunCodeDataSource: () => ({}),
}));

describe('RunCodeEditor read-only gating + default panel', () => {
  beforeEach(() => {
    vi.useFakeTimers();
    lastWorkbenchProps = null;
  });

  afterEach(() => {
    vi.clearAllTimers();
    vi.useRealTimers();
  });

  it('обновляет workbench ровно раз в 10 секунд во время running', () => {
    render(<RunCodeEditor runId="r1" runStatus="running" />);

    expect(screen.getByTestId('workbench-mock')).toHaveTextContent('0');
    act(() => {
      vi.advanceTimersByTime(9_999);
    });
    expect(screen.getByTestId('workbench-mock')).toHaveTextContent('0');

    act(() => {
      vi.advanceTimersByTime(1);
    });
    expect(screen.getByTestId('workbench-mock')).toHaveTextContent('1');

    act(() => {
      vi.advanceTimersByTime(10_000);
    });
    expect(screen.getByTestId('workbench-mock')).toHaveTextContent('2');
  });

  it.each([
    ['human_takeover', 'human_takeover'],
    ['waiting_gate', 'waiting_gate'],
    ['terminal', 'completed'],
    ['missing', undefined],
  ])('не обновляет workbench для статуса %s', (_label, runStatus) => {
    render(<RunCodeEditor runId="r1" runStatus={runStatus} />);

    act(() => {
      vi.advanceTimersByTime(20_000);
    });

    expect(screen.getByTestId('workbench-mock')).toHaveTextContent('0');
  });

  it('останавливает polling при выходе из running', () => {
    const { rerender } = render(<RunCodeEditor runId="r1" runStatus="running" />);
    act(() => {
      vi.advanceTimersByTime(10_000);
    });
    const refreshKeyBeforePause = lastWorkbenchProps?.refreshKey;

    rerender(<RunCodeEditor runId="r1" runStatus="waiting_gate" />);
    act(() => {
      vi.advanceTimersByTime(20_000);
    });

    expect(lastWorkbenchProps?.refreshKey).toBe(refreshKeyBeforePause);
  });

  it('Code редактируем только в human_takeover, иначе read-only', () => {
    const { rerender } = render(<RunCodeEditor runId="r1" runStatus="running" />);
    expect(lastWorkbenchProps?.editMode).toBe('readonly');

    rerender(<RunCodeEditor runId="r1" runStatus="human_takeover" takeoverMode="ide" />);
    expect(lastWorkbenchProps?.editMode).toBe('readonly');

    rerender(<RunCodeEditor runId="r1" runStatus="human_takeover" takeoverMode="local" />);
    expect(lastWorkbenchProps?.editMode).toBe('direct-save');
  });

  it('read-only также для терминальных и прочих нетейковеровских статусов', () => {
    ['completed', 'failed', 'cancelled', 'crashed', 'awaiting_gate', 'idle'].forEach((status) => {
      render(<RunCodeEditor runId="r1" runStatus={status} />);
      expect(lastWorkbenchProps?.editMode).toBe('readonly');
    });
  });

  it('Code-вкладка по умолчанию показывает дерево', () => {
    render(<RunCodeEditor runId="r1" runStatus="running" />);
    expect(lastWorkbenchProps?.defaultPanel).toBe('tree');
    expect(lastWorkbenchProps?.showFullTree).toBe(true);
  });
});
