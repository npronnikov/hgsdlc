import { render, screen } from '@testing-library/react';
import { describe, expect, it, vi } from 'vitest';
import { RunInfoTab } from './RunInfoTab';

function renderTab(run: Record<string, unknown> | null): ReturnType<typeof render> {
  return render(
    <RunInfoTab
      run={run as never}
      isRunActive={false}
      hasUserRequest={false}
      copyFullUserRequest={vi.fn()}
      recoverRunLoading={false}
      onRecoverRun={vi.fn()}
    />,
  );
}

describe('RunInfoTab attached files', () => {
  it('shows display names for stored user files (extract suffixes unwrapped)', () => {
    renderTab({
      status: 'completed',
      user_files: [
        '.hgsdlc/user_ctx/requirements.docx.txt',
        '.hgsdlc/user_ctx/data.xlsx.csv',
        '.hgsdlc/user_ctx/spec.md',
        '.hgsdlc/user_ctx/notes.txt',
      ],
    });

    expect(screen.getByText('Attached files')).toBeInTheDocument();
    expect(screen.getByText('requirements.docx')).toBeInTheDocument();
    expect(screen.getByText('data.xlsx')).toBeInTheDocument();
    expect(screen.getByText('spec.md')).toBeInTheDocument();
    expect(screen.getByText('notes.txt')).toBeInTheDocument();
  });

  it('unwraps markdown extracts and shows per-sheet csv names as-is', () => {
    renderTab({
      status: 'completed',
      user_files: [
        '.hgsdlc/user_ctx/spec.docx.md',
        '.hgsdlc/user_ctx/notes.doc.md',
        '.hgsdlc/user_ctx/Data.data.csv',
        '.hgsdlc/user_ctx/Re_port_1.report.csv',
      ],
    });

    expect(screen.getByText('spec.docx')).toBeInTheDocument();
    expect(screen.getByText('notes.doc')).toBeInTheDocument();
    expect(screen.getByText('Data.data.csv')).toBeInTheDocument();
    expect(screen.getByText('Re_port_1.report.csv')).toBeInTheDocument();
  });

  it('hides the row when the manifest is empty', () => {
    renderTab({ status: 'completed', user_files: [] });

    expect(screen.queryByText('Attached files')).not.toBeInTheDocument();
  });

  it('hides the row when the run carries no user files', () => {
    renderTab({ status: 'completed' });

    expect(screen.queryByText('Attached files')).not.toBeInTheDocument();
  });
});
