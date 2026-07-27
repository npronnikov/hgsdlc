import { describe, it, expect, vi, beforeEach } from 'vitest';
import { render } from '@testing-library/react';
import type { JSX } from 'react';
import { RunCodeEditor } from './RunCodeEditor';

// RunCodeEditor делегирует верстак и источник данных в @domains/runtime/code — мокаем их,
// чтобы тестировать только логику read-only gating и default panel в самом компоненте.
let lastWorkbenchProps: {
  editMode?: string;
  defaultPanel?: string;
  showFullTree?: boolean;
} | null = null;

vi.mock('@domains/runtime/code', () => ({
  CodeChangesWorkbench: (props: Record<string, unknown>): JSX.Element => {
    lastWorkbenchProps = props as {
      editMode?: string;
      defaultPanel?: string;
      showFullTree?: boolean;
    };
    return <div data-testid="workbench-mock" />;
  },
  createRunCodeDataSource: () => ({}),
}));

describe('RunCodeEditor read-only gating + default panel', () => {
  beforeEach(() => {
    lastWorkbenchProps = null;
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
