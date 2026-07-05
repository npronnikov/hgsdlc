import { describe, it, expect, vi, beforeEach } from 'vitest';
import { render } from '@testing-library/react';
import RunCodeEditor from './RunCodeEditor.jsx';

let lastWorkbenchProps = null;

vi.mock('../code/CodeChangesWorkbench.jsx', () => ({
  __esModule: true,
  default: (props) => {
    lastWorkbenchProps = props;
    return <div data-testid="workbench-mock" />;
  },
}));

vi.mock('../code/runCodeDataSource.js', () => ({
  createRunCodeDataSource: () => ({}),
}));

describe('RunCodeEditor read-only gating + default panel', () => {
  beforeEach(() => {
    lastWorkbenchProps = null;
  });

  it('Code редактируем только в human_takeover, иначе read-only', () => {
    const { rerender } = render(<RunCodeEditor runId="r1" runStatus="running" />);
    expect(lastWorkbenchProps.editMode).toBe('readonly');

    rerender(<RunCodeEditor runId="r1" runStatus="human_takeover" takeoverMode="ide" />);
    expect(lastWorkbenchProps.editMode).toBe('readonly');

    rerender(<RunCodeEditor runId="r1" runStatus="human_takeover" takeoverMode="local" />);
    expect(lastWorkbenchProps.editMode).toBe('direct-save');
  });

  it('read-only также для терминальных и прочих нетейковеровских статусов', () => {
    ['completed', 'failed', 'cancelled', 'crashed', 'awaiting_gate', 'idle'].forEach((status) => {
      render(<RunCodeEditor runId="r1" runStatus={status} />);
      expect(lastWorkbenchProps.editMode).toBe('readonly');
    });
  });

  it('Code-вкладка по умолчанию показывает дерево', () => {
    render(<RunCodeEditor runId="r1" runStatus="running" />);
    expect(lastWorkbenchProps.defaultPanel).toBe('tree');
    expect(lastWorkbenchProps.showFullTree).toBe(true);
  });
});
