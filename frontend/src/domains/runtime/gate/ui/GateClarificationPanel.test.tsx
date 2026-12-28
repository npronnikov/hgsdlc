import { afterEach, expect, it, vi } from 'vitest';
import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { HumanFormViewer } from '@shared/index';
import { GateClarificationPanel } from './GateClarificationPanel';
import { GateClarificationHistory } from './GateClarificationHistory';
import { answerGateClarification, loadGateClarification, loadRunGates } from '../api/gateApi';
import type { GateClarification } from '../model/types';

let username = 'admin';
vi.mock('@shared/auth/AuthContext', async (importOriginal) => ({
  ...await importOriginal<typeof import('@shared/auth/AuthContext')>(),
  useAuth: () => ({ user: { username } }),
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

function choiceForm(type: string, value: unknown = null) {
  return {
    kind: 'human-form', title: 'Build options',
    fields: [{ id: 'mode', label: 'Build mode', type, required: true, options: ['Fast', 'Safe'], value }],
  };
}

afterEach(() => {
  cleanup();
  vi.resetAllMocks();
  username = 'admin';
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

it.each(['radio', 'select'])('submits the raw custom %s answer and displays it read-only', async (type) => {
  vi.mocked(loadGateClarification).mockResolvedValue(gate('first', { form: choiceForm(type, 'Fast') }));
  vi.mocked(answerGateClarification).mockResolvedValue({ gate_id: 'first', decision_id: 'answer', run_status: 'queued' });
  const { rerender } = render(<GateClarificationPanel runId="run" gateId="first" />);
  fireEvent.click(await screen.findByRole('button', { name: 'Your own answer' }));
  const custom = screen.getByRole('textbox', { name: 'Your own answer to Build mode' });
  expect(custom).toHaveFocus();
  if (type === 'radio') {
    expect(screen.getByRole('radio', { name: 'Fast' })).not.toBeChecked();
  } else {
    expect(screen.queryByText('Fast')).not.toBeInTheDocument();
  }
  const answer = '  Balanced mode  ';
  fireEvent.change(custom, { target: { value: answer } });
  rerender(<GateClarificationPanel runId="run" gateId="first" />);
  expect(custom).toHaveValue(answer);

  fireEvent.click(screen.getByTestId('ai-clarification-answer'));
  await waitFor(() => expect(answerGateClarification).toHaveBeenCalledWith('first', {
    expected_gate_version: 1, request_id: expect.any(String), answers: { mode: answer },
  }));
  expect(await screen.findByText('Balanced mode')).toBeVisible();
  expect(screen.queryByTestId('human-input-custom-mode')).not.toBeInTheDocument();
  expect(screen.queryByTestId('human-input-custom-value-mode')).not.toBeInTheDocument();
});

it.each(['radio', 'select'])('returns from a custom %s answer to an ordinary choice', async (type) => {
  vi.mocked(loadGateClarification).mockResolvedValue(gate('first', { form: choiceForm(type, 'Fast') }));
  vi.mocked(answerGateClarification).mockResolvedValue({ gate_id: 'first', decision_id: 'answer', run_status: 'queued' });
  render(<GateClarificationPanel runId="run" gateId="first" />);
  fireEvent.click(await screen.findByTestId('human-input-custom-mode'));
  fireEvent.change(screen.getByTestId('human-input-custom-value-mode'), { target: { value: 'Obsolete draft' } });
  fireEvent.click(screen.getByTestId('human-input-custom-cancel-mode'));
  expect(screen.queryByTestId('human-input-custom-value-mode')).not.toBeInTheDocument();
  fireEvent.click(screen.getByTestId('ai-clarification-answer'));
  expect(screen.getByText('Required: Build mode')).toBeVisible();
  expect(answerGateClarification).not.toHaveBeenCalled();

  fireEvent.click(screen.getByTestId('human-input-custom-mode'));
  const custom = screen.getByTestId('human-input-custom-value-mode');
  expect(custom).toHaveValue('');
  fireEvent.change(custom, { target: { value: 'Safe' } });
  if (type === 'radio') {
    fireEvent.click(screen.getByRole('radio', { name: 'Safe' }));
  } else {
    fireEvent.mouseDown(screen.getByRole('combobox'));
    fireEvent.click(await screen.findByTitle('Safe'));
  }
  expect(screen.queryByTestId('human-input-custom-value-mode')).not.toBeInTheDocument();
  fireEvent.click(screen.getByTestId('ai-clarification-answer'));
  await waitFor(() => expect(answerGateClarification).toHaveBeenCalledWith('first', {
    expected_gate_version: 1, request_id: expect.any(String), answers: { mode: 'Safe' },
  }));
});

it('replaces a custom checkbox value while keeping the selected options', async () => {
  vi.mocked(loadGateClarification).mockResolvedValue(gate('first', { form: choiceForm('checkbox', ['Fast']) }));
  vi.mocked(answerGateClarification).mockResolvedValue({ gate_id: 'first', decision_id: 'answer', run_status: 'queued' });
  render(<GateClarificationPanel runId="run" gateId="first" />);
  fireEvent.click(await screen.findByTestId('human-input-custom-mode'));
  const custom = screen.getByTestId('human-input-custom-value-mode');
  const fast = screen.getByRole('checkbox', { name: 'Fast' });
  const safe = screen.getByRole('checkbox', { name: 'Safe' });
  expect(fast).toBeChecked();
  fireEvent.change(custom, { target: { value: 'Safe' } });
  expect(safe).not.toBeChecked();
  fireEvent.click(safe);
  expect(safe).toBeChecked();
  fireEvent.change(custom, { target: { value: 'Slow' } });
  expect(safe).toBeChecked();
  fireEvent.change(custom, { target: { value: '  Balanced  ' } });
  fireEvent.click(screen.getByTestId('ai-clarification-answer'));
  await waitFor(() => expect(answerGateClarification).toHaveBeenCalledWith('first', {
    expected_gate_version: 1, request_id: expect.any(String), answers: { mode: ['Fast', 'Safe', '  Balanced  '] },
  }));
});

it.each(['radio', 'select', 'checkbox'])('restores a custom %s answer from the form value', async (type) => {
  const value = type === 'checkbox' ? ['Fast', 'Balanced'] : 'Balanced';
  vi.mocked(loadGateClarification).mockResolvedValue(gate('first', { form: choiceForm(type, value) }));
  vi.mocked(answerGateClarification).mockResolvedValue({ gate_id: 'first', decision_id: 'answer', run_status: 'queued' });
  render(<GateClarificationPanel runId="run" gateId="first" />);
  expect(await screen.findByTestId('human-input-custom-value-mode')).toHaveValue('Balanced');
  if (type === 'checkbox') {
    expect(screen.getByRole('checkbox', { name: 'Fast' })).toBeChecked();
  }
  fireEvent.click(screen.getByTestId('ai-clarification-answer'));
  await waitFor(() => expect(answerGateClarification).toHaveBeenCalledWith('first', {
    expected_gate_version: 1, request_id: expect.any(String), answers: { mode: value },
  }));
});

it.each([
  { checked: true, cancel: false, expected: ['Fast', 'Safe'] },
  { checked: false, cancel: false, expected: ['Fast', 'Safe'] },
  { checked: true, cancel: true, expected: ['Fast', 'Safe'] },
  { checked: false, cancel: true, expected: ['Fast'] },
])('deduplicates checkbox choice and custom text (checked=$checked, cancel=$cancel)', async ({ checked, cancel, expected }) => {
  vi.mocked(loadGateClarification).mockResolvedValue(gate('first', { form: choiceForm('checkbox', ['Fast']) }));
  vi.mocked(answerGateClarification).mockResolvedValue({ gate_id: 'first', decision_id: 'answer', run_status: 'queued' });
  render(<GateClarificationPanel runId="run" gateId="first" />);
  fireEvent.click(await screen.findByTestId('human-input-custom-mode'));
  const safe = screen.getByRole('checkbox', { name: 'Safe' });
  fireEvent.change(screen.getByTestId('human-input-custom-value-mode'), { target: { value: 'Safe' } });
  fireEvent.click(safe);
  if (!checked) fireEvent.click(safe);
  if (cancel) {
    fireEvent.click(screen.getByTestId('human-input-custom-cancel-mode'));
    expect(screen.queryByTestId('human-input-custom-value-mode')).not.toBeInTheDocument();
  }
  expect(safe).toHaveProperty('checked', checked);
  fireEvent.click(screen.getByTestId('ai-clarification-answer'));
  await waitFor(() => expect(answerGateClarification).toHaveBeenCalledWith('first', {
    expected_gate_version: 1, request_id: expect.any(String), answers: { mode: expected },
  }));
});

it.each(['radio', 'select', 'checkbox'])('rejects a whitespace-only mandatory custom %s answer', async (type) => {
  const form = choiceForm(type);
  form.fields.push({ id: 'notes', label: 'Notes', type: 'text', required: false, options: [], value: 'Keep logs' });
  vi.mocked(loadGateClarification).mockResolvedValue(gate('first', { form }));
  vi.mocked(answerGateClarification).mockResolvedValue({ gate_id: 'first', decision_id: 'answer', run_status: 'queued' });
  render(<GateClarificationPanel runId="run" gateId="first" />);
  fireEvent.click(await screen.findByTestId('human-input-custom-mode'));
  const custom = screen.getByTestId('human-input-custom-value-mode');
  const whitespace = '\u0085\u00a0\u2003';
  fireEvent.change(custom, { target: { value: whitespace } });
  fireEvent.click(screen.getByTestId('ai-clarification-answer'));
  expect(screen.getByText('Required: Build mode')).toBeVisible();
  expect(custom).toHaveValue(whitespace);
  expect(answerGateClarification).not.toHaveBeenCalled();
  fireEvent.change(custom, { target: { value: 'Balanced' } });
  fireEvent.click(screen.getByTestId('ai-clarification-answer'));
  await waitFor(() => expect(answerGateClarification).toHaveBeenCalledWith('first', {
    expected_gate_version: 1, request_id: expect.any(String),
    answers: { mode: type === 'checkbox' ? ['Balanced'] : 'Balanced', notes: 'Keep logs' },
  }));
});

it('omits blank custom input while submitting other answered questions', async () => {
  const form = {
    kind: 'human-form',
    fields: [
      { ...choiceForm('radio').fields[0]!, id: 'radio', required: false, value: 'Fast' },
      { ...choiceForm('checkbox').fields[0]!, id: 'checkbox', required: false, value: ['Fast'] },
    ],
  };
  vi.mocked(loadGateClarification).mockResolvedValue(gate('first', { form }));
  vi.mocked(answerGateClarification).mockResolvedValue({ gate_id: 'first', decision_id: 'answer', run_status: 'queued' });
  render(<GateClarificationPanel runId="run" gateId="first" />);
  fireEvent.click(await screen.findByTestId('human-input-custom-radio'));
  fireEvent.change(screen.getByTestId('human-input-custom-value-radio'), { target: { value: '\u0085' } });
  fireEvent.click(screen.getByTestId('human-input-custom-checkbox'));
  const custom = screen.getByTestId('human-input-custom-value-checkbox');
  fireEvent.change(custom, { target: { value: 'old draft' } });
  fireEvent.change(custom, { target: { value: '\u0085' } });
  fireEvent.click(screen.getByTestId('ai-clarification-answer'));
  await waitFor(() => expect(answerGateClarification).toHaveBeenCalledWith('first', {
    expected_gate_version: 1, request_id: expect.any(String), answers: { radio: null, checkbox: ['Fast'] },
  }));
});

it('blocks custom answers and ordinary choices while submitting', async () => {
  const form = {
    kind: 'human-form',
    fields: [
      { ...choiceForm('radio').fields[0]!, id: 'radio' },
      { ...choiceForm('checkbox').fields[0]!, id: 'checkbox', value: ['Fast'] },
      { ...choiceForm('select').fields[0]!, id: 'select', value: 'Fast' },
    ],
  };
  vi.mocked(loadGateClarification).mockResolvedValue(gate('first', { form }));
  vi.mocked(answerGateClarification).mockImplementation(() => new Promise(() => {}));
  render(<GateClarificationPanel runId="run" gateId="first" />);
  fireEvent.click(await screen.findByTestId('human-input-custom-radio'));
  const custom = screen.getByTestId('human-input-custom-value-radio');
  fireEvent.change(custom, { target: { value: 'Balanced' } });
  fireEvent.click(screen.getByTestId('ai-clarification-answer'));
  expect(answerGateClarification).toHaveBeenCalledOnce();
  expect(custom).toBeDisabled();
  expect(screen.getByTestId('human-input-custom-cancel-radio')).toBeDisabled();
  expect(screen.getByTestId('human-input-custom-checkbox')).toBeDisabled();
  expect(screen.getByTestId('human-input-custom-select')).toBeDisabled();
  expect(screen.getByTestId('human-input-option-radio-Fast')).toBeDisabled();
  expect(screen.getByTestId('human-input-option-checkbox-Fast')).toBeDisabled();
  expect(screen.getByRole('combobox')).toBeDisabled();
});

it('keeps ordinary human forms without custom answer controls', () => {
  const form = {
    kind: 'human-form',
    fields: [
      { ...choiceForm('radio').fields[0]!, id: 'radio', value: 'Fast' },
      { ...choiceForm('checkbox').fields[0]!, id: 'checkbox', value: ['Fast'] },
      { ...choiceForm('select').fields[0]!, id: 'select', value: 'Fast' },
    ],
  };
  const onChange = vi.fn();
  render(<HumanFormViewer formJson={form} onChange={onChange} />);
  expect(screen.queryByRole('button', { name: 'Your own answer' })).not.toBeInTheDocument();
  expect(screen.getByTestId('human-input-option-radio-Fast')).toBeChecked();
  expect(screen.getByTestId('human-input-option-checkbox-Fast')).toBeChecked();
  expect(screen.getByRole('combobox')).toBeEnabled();
  fireEvent.click(screen.getByTestId('human-input-option-radio-Safe'));
  expect(JSON.parse(onChange.mock.calls[0]![0])).toEqual({
    ...form, fields: [{ ...form.fields[0], value: 'Safe' }, ...form.fields.slice(1)],
  });
});

it('discards the draft when the selected gate changes and honors server permissions', async () => {
  vi.mocked(loadGateClarification).mockImplementation(async (id) =>
    gate(id, { form: choiceForm('radio'), can_answer: id === 'first', workspace_cleared: id === 'second' }));
  const { rerender } = render(<GateClarificationPanel runId="run" gateId="first" />);
  fireEvent.click(await screen.findByTestId('human-input-custom-mode'));
  fireEvent.change(screen.getByTestId('human-input-custom-value-mode'), { target: { value: 'old draft' } });
  rerender(<GateClarificationPanel runId="run" gateId="second" />);
  expect(await screen.findByText('Build options')).toBeInTheDocument();
  expect(screen.queryByTestId('human-input-custom-mode')).toBeNull();
  expect(screen.queryByTestId('human-input-custom-value-mode')).toBeNull();
  expect(screen.queryByRole('radio')).toBeNull();
  expect(screen.queryByTestId('ai-clarification-answer')).toBeNull();
  expect(screen.queryByText('old draft')).toBeNull();
});

it('discards the custom answer when the signed-in user changes', async () => {
  vi.mocked(loadGateClarification).mockResolvedValue(gate('first', { form: choiceForm('radio') }));
  const { rerender } = render(<GateClarificationPanel runId="run" gateId="first" />);
  fireEvent.click(await screen.findByTestId('human-input-custom-mode'));
  fireEvent.change(screen.getByTestId('human-input-custom-value-mode'), { target: { value: 'old draft' } });
  username = 'other';
  rerender(<GateClarificationPanel runId="run" gateId="first" />);
  fireEvent.click(await screen.findByTestId('human-input-custom-mode'));
  expect(screen.getByTestId('human-input-custom-value-mode')).toHaveValue('');
});

it('opens each stored answer for the selected execution by gate ID', async () => {
  vi.mocked(loadRunGates).mockResolvedValue([
    { gate_id: 'second', gate_kind: 'ai_clarification', node_execution_id: 'attempt', status: 'submitted' },
    { gate_id: 'first', gate_kind: 'ai_clarification', node_execution_id: 'attempt', status: 'submitted' },
    { gate_id: 'other', gate_kind: 'ai_clarification', node_execution_id: 'attempt-2', status: 'submitted' },
  ]);
  vi.mocked(loadGateClarification).mockImplementation(async (id) => gate(id, {
    status: 'submitted', can_answer: false, answered_by: 'admin',
    form: { ...choiceForm('radio', `Answer to ${id}`), title: `Question from ${id}` },
  }));
  render(<GateClarificationHistory runId="run" executionId="attempt" />);
  const [second, first] = await screen.findAllByRole('tab');
  expect(screen.getAllByRole('tab')).toHaveLength(2);
  fireEvent.click(first!);
  expect(await screen.findByText('Answer to first')).toBeVisible();
  expect(screen.getByText('Answered by admin')).toBeVisible();
  expect(screen.queryByTestId('human-input-custom-mode')).not.toBeInTheDocument();
  expect(screen.queryByTestId('human-input-custom-value-mode')).not.toBeInTheDocument();
  fireEvent.click(second!);
  expect(await screen.findByText('Answer to second')).toBeVisible();
  expect(vi.mocked(loadGateClarification).mock.calls.map(([id]) => id)).toEqual(['first', 'second']);
});
