import { act, cleanup, fireEvent, render, screen } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { afterEach, expect, it, vi } from 'vitest';
import { apiRequest, ApiRequestError } from '@shared/api/request';
import { message } from '@shared/index';
import type { CodeChangesWorkbenchProps } from '@domains/runtime/code';
import { RunConsolePage } from './RunConsolePage';

vi.mock('@shared/api/request', async () => ({ ...await vi.importActual('@shared/api/request'), apiRequest: vi.fn() }));
vi.mock('@shared/auth/AuthContext', async () => ({
  ...await vi.importActual('@shared/auth/AuthContext'),
  useAuth: () => ({ user: { username: 'owner', roles: ['PRODUCT_OWNER'],
    permissions: { run_list: true, product_launch: true, run_console: false } } }),
}));

// Keep the real Gate form, edit buffer and submission flow without starting Monaco.
vi.mock('@domains/runtime/code', async () => ({
  ...await vi.importActual('@domains/runtime/code'),
  CodeChangesWorkbench: ({ initialBuffer, onBufferChange, editMode }: CodeChangesWorkbenchProps) =>
    <textarea aria-label="answer.txt" readOnly={editMode !== 'buffered'} value={initialBuffer?.['answer.txt'] ?? ''}
      onChange={event => onBufferChange?.({ 'answer.txt': event.target.value })} />,
}));

afterEach(() => {
  cleanup();
  vi.useRealTimers();
  vi.restoreAllMocks();
  vi.mocked(apiRequest).mockReset();
});

const tick = (ms = 10) => act(() => vi.advanceTimersByTimeAsync(ms));

it.each([
  { kind: 'human_input', status: 202 },
  { kind: 'human_input', status: 422 },
  { kind: 'ai_clarification', status: 400 },
  { kind: 'ai_clarification', status: 409 },
])('retains the PRODUCT_OWNER $kind draft after $status and a Gate version refresh', async ({ kind, status }) => {
  vi.useFakeTimers();
  vi.spyOn(message, 'errorFrom').mockImplementation(() => {});
  vi.spyOn(message, 'success').mockImplementation(() => {});
  const input = kind === 'human_input';
  const command = { gate_id: 'gate-1', command_id: '', status: 'accepted' };
  const gate = { gate_id: 'gate-1', gate_kind: kind, status: 'awaiting_input', resource_version: 1,
    can_open: true, event_payload_pending: false, assignee_role: 'PRODUCT_OWNER', node_id: 'build',
    payload: input ? { human_input_artifacts: [{ artifact_key: 'answer', path: 'answer.txt', content: 'original' }] } : {} };
  const posts: unknown[] = [];
  vi.mocked(apiRequest).mockImplementation(async (path, options) => {
    const commandId = gate.gate_id === command.gate_id && command.command_id || undefined;
    const queued = !!commandId && command.status === 'accepted';
    if (path === '/runs/run-1') return { run_id: 'run-1', status: queued ? 'queued' : 'waiting_gate', current_node_id: 'build',
      queued_reason: queued ? 'gate_input_accepted' : null, current_gate: { ...gate, latest_command_id: commandId } };
    const url = `/gates/${gate.gate_id}`;
    if (path === `/runtime${url}/permissions`) return { run_id: 'run-1', gate_id: gate.gate_id, gate_kind: kind,
      phase: gate.status, gate_version: gate.resource_version, permissions: { can_view_code: true, can_submit: !queued } };
    if (path === `${url}/commands/${commandId}`) return { ...command };
    if (path === `${url}/changes`) return { git_changes: [], git_summary: { files_changed: 0 } };
    if (path === `${url}/clarification`) return { ...gate, run_id: 'run-1', gate_version: gate.resource_version,
      can_answer: true, form: { kind: 'human-form', fields: [{ id: 'answer', type: 'text', required: true }] } };
    if (options?.method === 'POST' && path === `${url}/${input ? 'submit-input' : 'answer-clarification'}`) {
      posts.push(JSON.parse(String(options.body)));
      if (status === 202) {
        command.status = 'accepted';
        command.command_id = `input-command-${posts.length}`;
        gate.resource_version++;
        return { gate_id: gate.gate_id, run_id: 'run-1', command_id: command.command_id, resource_version: gate.resource_version,
          next_run_status: 'queued', status: gate.status, transition: 'on_submit' };
      }
      if (input) throw new ApiRequestError('Input validation failed', 'FAILED_VALIDATION', [], 422);
      if (status === 400) throw new ApiRequestError('Invalid answer', 'validation_error', [], 400);
      throw new ApiRequestError('Clarification is no longer accepting this version', 'conflict', [], 409);
    }
    return [];
  });
  render(<MemoryRouter initialEntries={['/run-console?runId=run-1']}><RunConsolePage /></MemoryRouter>);
  await tick();
  fireEvent.click(screen.getByTestId('simple-toggle-gate'));
  await tick();
  const field = () => input ? screen.getByLabelText('answer.txt') : screen.getByTestId('human-input-input-answer');
  const submit = async () => {
    if (input) {
      fireEvent.click(screen.getByRole('button', { name: 'Actions' }));
      await tick(200);
      fireEvent.click(screen.getByTestId('gate-submit-input'));
    } else {
      fireEvent.click(screen.getByTestId('ai-clarification-answer'));
    }
    await tick(200);
  };
  fireEvent.change(field(), { target: { value: 'correction to keep' } });
  await submit();
  expect(posts).toHaveLength(1);
  expect(posts[0]).toMatchObject({ expected_gate_version: 1 });
  expect(field()).toHaveValue('correction to keep');

  // The compact event carries the new version before the full response confirms access.
  const refreshGate = async () => {
    gate.event_payload_pending = true;
    await tick(5100);
    expect(screen.queryByTestId('simple-toggle-gate')).toBeNull();
    expect(field()).not.toBeVisible();
    gate.event_payload_pending = false;
    await tick(5100);
    expect(field()).toBeVisible();
    expect(field()).toHaveValue('correction to keep');
  };
  // Admission queues the Run but keeps the same Gate open until the worker validates the files.
  if (status === 202) {
    await refreshGate();
    expect(field()).toHaveAttribute('readonly');
    command.status = 'invalid';
  }
  gate.resource_version++;
  if (input) gate.status = 'failed_validation';
  await refreshGate();
  expect(field()).not.toHaveAttribute('readonly');
  expect(posts).toHaveLength(1);
  await submit();
  expect(posts[1]).toMatchObject({ expected_gate_version: status === 202 ? 3 : 2, ...(input
    ? { artifacts: [{ artifact_key: 'answer', content_base64: btoa('correction to keep') }] }
    : { answers: { answer: 'correction to keep' } }) });

  gate.can_open = false;
  await tick(5100);
  expect(screen.queryByTestId('simple-toggle-gate')).toBeNull();
  expect(screen.queryByDisplayValue('correction to keep')).toBeNull();
  gate.can_open = true;
  await tick(5100);
  fireEvent.click(screen.getByTestId('simple-toggle-gate'));
  await tick();
  expect(field()).toHaveValue('');

  fireEvent.change(field(), { target: { value: 'only for gate-1' } });
  gate.gate_id = 'gate-2';
  await tick(5100);
  expect(screen.getByTestId('simple-toggle-gate')).toHaveAttribute('aria-expanded', 'false');
  fireEvent.click(screen.getByTestId('simple-toggle-gate'));
  await tick();
  expect(field()).toHaveValue('');
});
