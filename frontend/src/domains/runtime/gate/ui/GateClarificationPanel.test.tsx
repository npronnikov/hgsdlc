import { afterEach, expect, it, vi } from 'vitest';
import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { GateClarificationPanel } from './GateClarificationPanel';
import { GateClarificationHistory } from './GateClarificationHistory';
import { answerGateClarification, loadGateClarification, loadRunGates } from '../api/gateApi';
import type { GateClarification } from '../model/types';

vi.mock('@shared/auth/AuthContext', async (importOriginal) => ({
  ...await importOriginal<typeof import('@shared/auth/AuthContext')>(),
  useAuth: () => ({ user: { username: 'admin' } }),
}));
vi.mock('../api/gateApi', () => ({
  loadGateClarification: vi.fn(),
  answerGateClarification: vi.fn(),
  loadRunGates: vi.fn(),
}));

function gate(gateId: string, patches: Partial<GateClarification> = {}): GateClarification {
  return {
    gate_id: gateId, gate_kind: 'ai_clarification', gate_version: 1, run_id: 'run', status: 'awaiting_input',
    node_id: 'build', node_execution_id: 'attempt', turn_no: 1,
    form: { kind: 'human-form', title: 'Build options', fields: [{ id: 'mode', type: 'text', required: true, value: null }] },
    form_version: 1, workspace_cleared: false, continuation_queued: false, can_answer: true, ...patches,
  };
}

afterEach(() => {
  cleanup();
  vi.resetAllMocks();
});

it('submits field values only and presents the queued answer read-only', async () => {
  const original = gate('first');
  vi.mocked(loadGateClarification).mockResolvedValue(original);
  vi.mocked(answerGateClarification).mockResolvedValue({ gate_id: 'first', decision_id: 'answer', run_status: 'queued' });
  const onAnswered = vi.fn();
  const onDraftChange = vi.fn();
  render(<GateClarificationPanel runId="run" gateId="first" onAnswered={onAnswered} onDraftChange={onDraftChange} />);
  const field = await screen.findByTestId('human-input-input-mode');
  fireEvent.change(field, { target: { value: 'Fast mode' } });
  expect(onDraftChange).toHaveBeenLastCalledWith('first', 'mode — Fast mode');
  fireEvent.click(screen.getByTestId('ai-clarification-answer'));
  await waitFor(() => {
    expect(answerGateClarification).toHaveBeenCalledWith('first', {
      expected_gate_version: 1, request_id: expect.any(String), answers: { mode: 'Fast mode' },
    });
    expect(onAnswered).toHaveBeenCalledOnce();
    expect(onDraftChange).toHaveBeenLastCalledWith('first', '');
    expect(screen.queryByTestId('ai-clarification-answer')).toBeNull();
    expect(screen.getByText('Fast mode')).toBeInTheDocument();
  });
});

it('rejects a blank optional form and allows a corrected answer', async () => {
  vi.mocked(loadGateClarification).mockResolvedValue(gate('first', {
    form: {
      kind: 'human-form', title: 'Build options',
      fields: [{ id: 'mode', type: 'text', required: false, value: null }],
    },
  }));
  vi.mocked(answerGateClarification).mockResolvedValue({ gate_id: 'first', decision_id: 'answer', run_status: 'queued' });
  render(<GateClarificationPanel runId="run" gateId="first" />);
  const field = await screen.findByTestId('human-input-input-mode');
  const submit = screen.getByTestId('ai-clarification-answer');

  fireEvent.change(field, { target: { value: '\u00a0' } });
  fireEvent.click(submit);

  expect(screen.getByText('Answer at least one question.')).toBeVisible();
  expect(field).toHaveValue('\u00a0');
  expect(answerGateClarification).not.toHaveBeenCalled();

  fireEvent.change(field, { target: { value: 'Fast mode' } });
  fireEvent.click(submit);
  await waitFor(() => {
    expect(answerGateClarification).toHaveBeenCalledOnce();
    expect(answerGateClarification).toHaveBeenCalledWith('first', {
      expected_gate_version: 1, request_id: expect.any(String), answers: { mode: 'Fast mode' },
    });
  });
});

it('requires an answer to a mandatory question even if an optional field is filled', async () => {
  vi.mocked(loadGateClarification).mockResolvedValue(gate('first', {
    form: {
      kind: 'human-form', title: 'Build options',
      fields: [
        { id: 'mode', label: 'Build mode', type: 'text', required: true, value: null },
        { id: 'note', type: 'text', required: false, value: null },
      ],
    },
  }));
  vi.mocked(answerGateClarification).mockResolvedValue({ gate_id: 'first', decision_id: 'answer', run_status: 'queued' });
  render(<GateClarificationPanel runId="run" gateId="first" />);
  const mode = await screen.findByTestId('human-input-input-mode');
  const note = screen.getByTestId('human-input-input-note');
  const submit = screen.getByTestId('ai-clarification-answer');

  fireEvent.change(mode, { target: { value: '\u00a0' } });
  fireEvent.change(note, { target: { value: 'Keep the cache' } });
  fireEvent.click(submit);
  expect(screen.getByText('Required: Build mode')).toBeVisible();
  expect(answerGateClarification).not.toHaveBeenCalled();

  fireEvent.change(mode, { target: { value: 'Fast' } });
  fireEvent.click(submit);
  await waitFor(() => expect(answerGateClarification).toHaveBeenCalledWith('first', {
    expected_gate_version: 1, request_id: expect.any(String), answers: { mode: 'Fast', note: 'Keep the cache' },
  }));
});

it('discards the draft when the selected gate changes and honors server permissions', async () => {
  vi.mocked(loadGateClarification).mockImplementation(async (id) =>
    gate(id, { can_answer: id === 'first', workspace_cleared: id === 'second' }));
  const { rerender } = render(<GateClarificationPanel runId="run" gateId="first" />);
  fireEvent.change(await screen.findByTestId('human-input-input-mode'), { target: { value: 'old draft' } });
  rerender(<GateClarificationPanel runId="run" gateId="second" />);
  expect(await screen.findByText('Build options')).toBeInTheDocument();
  expect(screen.queryByTestId('human-input-input-mode')).toBeNull();
  expect(screen.queryByTestId('ai-clarification-answer')).toBeNull();
  expect(screen.queryByText('old draft')).toBeNull();
});

it('opens each stored answer for the selected execution by gate ID', async () => {
  vi.mocked(loadRunGates).mockResolvedValue([
    { gate_id: 'second', gate_kind: 'ai_clarification', node_execution_id: 'attempt', status: 'submitted' },
    { gate_id: 'first', gate_kind: 'ai_clarification', node_execution_id: 'attempt', status: 'submitted' },
    { gate_id: 'other', gate_kind: 'ai_clarification', node_execution_id: 'attempt-2', status: 'submitted' },
  ]);
  vi.mocked(loadGateClarification).mockImplementation(async (id) => gate(id, {
    status: 'submitted', can_answer: false, answered_by: 'admin',
    form: { kind: 'human-form', title: `Question from ${id}`, fields: [{ id: 'mode', value: `Answer to ${id}` }] },
  }));
  render(<GateClarificationHistory runId="run" executionId="attempt" />);
  const [second, first] = await screen.findAllByRole('tab');
  expect(screen.getAllByRole('tab')).toHaveLength(2);
  fireEvent.click(first!);
  expect(await screen.findByText('Answer to first')).toBeVisible();
  fireEvent.click(second!);
  expect(await screen.findByText('Answer to second')).toBeVisible();
  expect(vi.mocked(loadGateClarification).mock.calls.map(([id]) => id)).toEqual(['first', 'second']);
});
