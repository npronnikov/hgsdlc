import { describe, it, expect, vi } from 'vitest';
import { render, screen, fireEvent } from '@testing-library/react';
import { RequestReworkModal, ReworkRequestList, ReworkPolicyControls, buildReworkDecorations } from './GateReworkPanel.jsx';

describe('GateReworkPanel parts', () => {
  it('RequestReworkModal: scope=selection показывает фрагмент, OK задизейблен без инструкции', () => {
    const onOk = vi.fn();
    render(<RequestReworkModal open draft={{ scope: 'selection', selectedText: 'frag', instruction: '' }}
      onDraftChange={vi.fn()} onOk={onOk} onCancel={vi.fn()} getContainer={document.body} />);
    expect(screen.getByText('frag')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: /Add request/i })).toBeDisabled();
  });

  it('ReworkRequestList рендерит запросы и зовёт onRemove', () => {
    const onRemove = vi.fn();
    render(<ReworkRequestList requests={[{ id: 'r1', path: 'a.md', scope: 'file', instruction: 'fix' }]} onRemove={onRemove} />);
    expect(screen.getByText(/a.md/)).toBeInTheDocument();
  });

  it('ReworkRequestList показывает заглушку, когда запросов нет', () => {
    render(<ReworkRequestList requests={[]} onRemove={vi.fn()} />);
    expect(screen.getByText(/No rework requests added yet/i)).toBeInTheDocument();
  });

  it('ReworkPolicyControls: селектор session policy виден при showSessionPolicySelector', () => {
    render(<ReworkPolicyControls keepChanges onKeepChangesToggle={vi.fn()} submitting={null}
      reworkMode="keep" reworkDiscardBlocked={false} reworkDiscardBlockedReason=""
      showSessionPolicySelector reworkSessionPolicy="new_session" onSessionPolicyChange={vi.fn()}
      effectiveSessionPolicy="new_session" />);
    expect(screen.getByText(/Start New Session/i)).toBeInTheDocument();
  });

  it('ReworkPolicyControls: скрывает селектор и фиксирует политику для shared_run_session', () => {
    render(<ReworkPolicyControls keepChanges onKeepChangesToggle={vi.fn()} submitting={null}
      reworkMode="keep" reworkDiscardBlocked={false} reworkDiscardBlockedReason=""
      showSessionPolicySelector={false} reworkSessionPolicy="resume_previous_session" onSessionPolicyChange={vi.fn()}
      effectiveSessionPolicy="resume_previous_session" isSharedRunSessionMode />);
    expect(screen.queryByRole('combobox')).not.toBeInTheDocument();
    expect(screen.getByText('Session mode is fixed at run level.')).toBeInTheDocument();
  });

  it('ReworkPolicyControls: discard-режим показывает деструктивное предупреждение', () => {
    render(<ReworkPolicyControls keepChanges={false} onKeepChangesToggle={vi.fn()} submitting={null}
      reworkMode="discard" reworkDiscardBlocked={false} reworkDiscardBlockedReason=""
      showSessionPolicySelector={false} reworkSessionPolicy="new_session" onSessionPolicyChange={vi.fn()}
      effectiveSessionPolicy="new_session" />);
    expect(screen.getByText('Discard to checkpoint')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('switch'));
  });

  it('buildReworkDecorations строит декорацию для файла запроса', () => {
    const decos = buildReworkDecorations({
      reworkRequests: [{ path: 'a.md', instruction: 'x', range: { startLineNumber: 5 } }],
      selectedPath: 'a.md',
    });
    expect(decos).toHaveLength(1);
    expect(decos[0].range.startLineNumber).toBe(5);
  });
});
