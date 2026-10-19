import { describe, it, expect, vi } from 'vitest';
import { render, screen, fireEvent } from '@testing-library/react';
import { GateActionRail } from './GateActionRail';

const base = {
  summary: { files_changed: 2, added_lines: 3, removed_lines: 1, status_label: 'Ready' },
  viewedCount: 1, totalFiles: 2,
  isGateWaitingForAnotherRole: false, isApproval: true, isInput: false, canUseRework: true,
  canApprove: true, canRework: true, canStartReview: false, actionsDisabled: false,
  onStartReviewApprove: vi.fn(), onStartReviewRework: vi.fn(),
  isTakeoverInProgress: false, canStartTakeover: true, canContinueTakeover: false,
  showPullDiff: false,
  submitting: null, loading: false,
  onPullDiff: vi.fn(), onApproveOpen: vi.fn(), onReworkOpen: vi.fn(),
  onSubmitInput: vi.fn(), onTakeoverStart: vi.fn(), onTakeoverEnd: vi.fn(),
  activeActionPanel: null, onActionPanelClose: vi.fn(),
  approveComment: '', onApproveCommentChange: vi.fn(), onApprove: vi.fn(),
  reworkComment: '', onReworkCommentChange: vi.fn(), reworkInstruction: '', onReworkInstructionChange: vi.fn(),
  reworkRequests: [], onRemoveReworkRequest: vi.fn(), canSubmitRework: false, onRequestRework: vi.fn(),
  keepChanges: true, onKeepChangesToggle: vi.fn(), reworkMode: 'keep' as const,
  reworkDiscardBlocked: false, reworkDiscardBlockedReason: '',
  showSessionPolicySelector: false, reworkSessionPolicy: 'new_session', onSessionPolicyChange: vi.fn(),
  effectiveSessionPolicy: 'resume_previous_session', isSharedRunSessionMode: true,
  getContainer: document.body as unknown as false | HTMLElement,
};

describe('GateActionRail', () => {
  it('approval rework has one editable instruction field without a second decision comment', () => {
    render(<GateActionRail {...base} activeActionPanel="rework" reworkInstruction="Fix access checks" />);
    expect(screen.getAllByRole('textbox')).toHaveLength(1);
    expect(screen.getByRole('textbox', { name: 'Additional instruction' })).toHaveValue('Fix access checks');
    expect(screen.queryByText('Comment', { exact: true })).toBeNull();
  });
  it('opens approval actions from one menu and places participants before the trigger', async () => {
    render(<GateActionRail {...base} participants={<span>QA: Pending</span>} />);
    expect(screen.queryByRole('button', { name: 'Approve' })).toBeNull();
    const people = screen.getByRole('button', { name: 'Approval participants' });
    const actions = screen.getByRole('button', { name: 'Actions' });
    expect(people.compareDocumentPosition(actions) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
    fireEvent.click(people);
    expect(await screen.findByText('QA: Pending')).toBeInTheDocument();
    fireEvent.click(actions);
    fireEvent.click(await screen.findByRole('menuitem', { name: 'Approve' }));
    expect(base.onApproveOpen).toHaveBeenCalled();
  });

  it('offers reviewer decisions through Actions without assignee permissions', async () => {
    const onReviewApproveOpen = vi.fn();
    render(<GateActionRail {...base} canApprove={false} canRework={false} canStartTakeover={false}
      isGateWaitingForAnotherRole canReviewDecide onReviewApproveOpen={onReviewApproveOpen} />);
    fireEvent.click(screen.getByRole('button', { name: 'Actions' }));
    fireEvent.click(await screen.findByRole('menuitem', { name: 'Approve' }));
    expect(onReviewApproveOpen).toHaveBeenCalledOnce();
    expect(screen.queryByRole('menuitem', { name: 'Human Takeover' })).toBeNull();
  });

  it('input-режим показывает Submit input вместо Approve', () => {
    render(<GateActionRail {...base} isApproval={false} isInput canSubmitInput canStartTakeover={false} />);
    expect(screen.getByRole('button', { name: 'Submit input' })).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Approve' })).toBeNull();
  });

  it('input actions require explicit server submit permission', () => {
    render(<GateActionRail {...base} isApproval={false} isInput canSubmitInput={false} />);
    expect(screen.queryByRole('button', { name: 'Submit input' })).toBeNull();
  });

  it('waiting-for-another-role скрывает кнопки действий', () => {
    render(<GateActionRail {...base} isGateWaitingForAnotherRole />);
    expect(screen.queryByRole('button', { name: 'Approve' })).toBeNull();
  });

  it('Browser Editor takeover скрывает Pull Diff', () => {
    render(<GateActionRail {...base} isTakeoverInProgress showPullDiff={false} />);
    expect(screen.queryByRole('button', { name: /Pull Diff/i })).not.toBeInTheDocument();
  });

  it('External IDE takeover показывает Pull Diff', () => {
    render(<GateActionRail {...base} isTakeoverInProgress showPullDiff />);
    expect(screen.getByRole('button', { name: /Pull Diff/i })).toBeInTheDocument();
  });

  it.each([
    ['End and approve', 'approve_and_continue'],
    ['End without approval', 'return_to_gate'],
  ] as const)('End Takeover: %s передаёт явный completion mode %s', async (label, completionMode) => {
    const onTakeoverEnd = vi.fn();
    render(
      <GateActionRail
        {...base}
        canStartTakeover={false}
        canContinueTakeover
        onTakeoverEnd={onTakeoverEnd}
      />,
    );

    fireEvent.click(screen.getByRole('button', { name: 'Actions' }));
    fireEvent.click(await screen.findByText('End Takeover'));
    fireEvent.click(await screen.findByText(label));

    expect(onTakeoverEnd).toHaveBeenCalledWith(completionMode);
  });

  it('approve-Drawer открыт → кнопка Approve внутри зовёт onApprove', () => {
    const onApprove = vi.fn();
    render(<GateActionRail {...base} activeActionPanel="approve" onApprove={onApprove} />);
    // в Drawer есть отдельная кнопка Approve (footer)
    const approveButtons = screen.getAllByRole('button', { name: 'Approve' });
    const footer = approveButtons[approveButtons.length - 1];
    if (footer) fireEvent.click(footer);
    expect(onApprove).toHaveBeenCalled();
  });
});
