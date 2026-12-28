import { useEffect, useRef } from 'react';
import { beforeEach, expect, it, vi } from 'vitest';
import { act, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { apiRequest } from '@shared/api/request';
import { i18n } from '@shared/index';
import { GatePanel } from './GatePanel';
import { commentFixture } from '../testing/commentFixtures';

vi.mock('@shared/api/request', async () => ({ ...await vi.importActual('@shared/api/request'), apiRequest: vi.fn() }));
vi.mock('@shared/index', async () => ({ ...await vi.importActual('@shared/index'), useThemeMode: () => ({ themeMode: 'light' }), getMonacoThemeName: () => 'vs', ensureMonacoTheme: () => {} }));
const auth = vi.hoisted(() => ({ user: { id: 'actor', roles: ['ADMIN'] }, loading: false }));
vi.mock('@shared/auth/AuthContext', async () => ({ ...await vi.importActual('@shared/auth/AuthContext'), useAuth: () => auth }));
vi.mock('@shared/lib/monacoBootstrap', () => ({ ensureMonaco: () => Promise.resolve({}), isMonacoReady: () => true }));
const editorSelection = vi.hoisted(() => ({ empty: true }));
vi.mock('@monaco-editor/react', () => ({
  default: function Editor({ value, onChange, onMount }: { value?: string; onChange?: (text: string) => void; onMount: (editor: unknown) => void }) {
    const text = useRef(value);
    text.current = value;
    const mount = useRef(onMount);
    useEffect(() => { mount.current({
      getModel: () => ({ isDisposed: () => false, validateRange: (range: unknown) => range,
        getValueInRange: () => text.current?.slice(0, 3) ?? '' }),
      getSelection: () => ({ startLineNumber: 1, startColumn: 1, endLineNumber: 1, endColumn: 4, isEmpty: () => editorSelection.empty }),
      onDidBlurEditorText: () => ({ dispose() {} }),
      changeViewZones() {}, setSelection() {}, revealRangeInCenter() {}, focus() {},
    }); }, []);
    return <textarea aria-label="artifact-editor" value={value ?? ''} onChange={e => onChange?.(e.target.value)} />;
  },
  DiffEditor: () => <div />,
}));

const reportPath = '.hgsdlc/nodes/produce/attempt-1/report.md';
const notesPath = '.hgsdlc/nodes/produce/attempt-1/notes.md';
let currentGateId = 'gate-1';
let canComment = true;
let closed = false;

beforeEach(async () => {
  currentGateId = 'gate-1';
  editorSelection.empty = true;
  canComment = true;
  closed = false;
  auth.user = { id: 'actor', roles: ['ADMIN'] };
  await i18n.changeLanguage('en');
  const artifacts = [
    { artifact_key: 'report', path: 'report.md', scope: 'run', workspace_path: reportPath, content: 'server text', required: true },
    { artifact_key: 'notes', path: 'notes.md', scope: 'run', workspace_path: notesPath, content: 'server notes', required: false },
  ];
  const gate = { gate_id: 'gate-1', gate_kind: 'human_input', status: 'awaiting_input', resource_version: 3,
    assignee_role: 'PRODUCT_OWNER', payload: { rework_discard_available: true,
      human_input_artifacts: artifacts } };
  vi.mocked(apiRequest).mockReset();
  vi.mocked(apiRequest).mockImplementation(async path => {
    const gateId = path.match(/\/gates\/(gate-\d+)/)?.[1] ?? 'gate-1';
    if (path === '/runs/run-1/gates') return [{ ...gate, gate_id: 'gate-2' }];
    if (path === '/runs/run-1') return { run_id: 'run-1', status: 'waiting_gate', current_gate: { ...gate, gate_id: currentGateId } };
    if (path.endsWith('/permissions')) return { gate_id: gateId, run_id: 'run-1', gate_kind: 'human_input', phase: closed ? 'completed' : 'awaiting_input', gate_version: 3,
      permissions: { can_view_code: true, can_submit: !closed, can_rework: !closed, can_comment: canComment && !closed } };
    if (path.endsWith('/changes')) return { git_changes: [], run_scope_changes: [] };
    if (path.endsWith('/review-comments')) return [commentFixture({ gate_id: gateId, context_type: 'RUN_ARTIFACT',
      artifact_context: { workspace_path: reportPath, content_sha256: 'a'.repeat(64) },
      repository_alias: null, file_path: null, diff_side: null, base_sha: null, head_sha: null })];
    if (path.includes('/diff?')) {
      const selectedPath = new URLSearchParams(path.split('?')[1]).get('path');
      const artifact = artifacts.find(item => item.workspace_path === selectedPath)!;
      return { modified_content: artifact.content,
        artifact_context: { workspace_path: artifact.workspace_path, content_sha256: 'a'.repeat(64) } };
    }
    if (path.endsWith('/submit-input')) return {};
    throw new Error(path);
  });
});

async function editReport() {
  const editor = await screen.findByRole('textbox', { name: 'artifact-editor' });
  await waitFor(() => expect(editor).toHaveValue('server text'));
  fireEvent.change(editor, { target: { value: 'unsaved user text' } });
}

function openHistory() {
  fireEvent.click(screen.getByRole('button', { name: 'Discussion history' }));
  expect(screen.queryByRole('textbox', { name: 'artifact-editor' })).toBeNull();
}

async function openActions() {
  const actions = await screen.findByRole('button', { name: 'Actions' });
  fireEvent.click(actions);
  return actions;
}

it.each(['Back to gate', 'Discussion history', 'file link'])('restores input drafts after leaving history via %s', async navigation => {
  render(<GatePanel runId="run-1" gateId="gate-1" />);
  await editReport();
  openHistory();
  fireEvent.click(navigation === 'file link' ? screen.getByRole('link') : screen.getByRole('button', { name: navigation }));
  expect(await screen.findByRole('textbox', { name: 'artifact-editor' })).toHaveValue('unsaved user text');
});

it('submits all restored file drafts including empty content', async () => {
  render(<GatePanel runId="run-1" gateId="gate-1" />);
  await editReport();
  fireEvent.click(screen.getByTitle(notesPath));
  await waitFor(() => expect(screen.getByRole('textbox', { name: 'artifact-editor' })).toHaveValue('server notes'));
  fireEvent.change(screen.getByRole('textbox', { name: 'artifact-editor' }), { target: { value: '' } });
  openHistory();
  fireEvent.click(screen.getByRole('button', { name: 'Back to gate' }));
  await screen.findByRole('textbox', { name: 'artifact-editor' });
  await openActions();
  fireEvent.click(await screen.findByRole('menuitem', { name: 'Submit input' }));
  await waitFor(() => expect(vi.mocked(apiRequest).mock.calls.some(([path]) => path.endsWith('/submit-input'))).toBe(true));
  const submission = vi.mocked(apiRequest).mock.calls.find(([path]) => path.endsWith('/submit-input'))!;
  expect(JSON.parse(String(submission[1]?.body)).artifacts).toEqual([
    { artifact_key: 'report', path: 'report.md', scope: 'run', content_base64: btoa('unsaved user text') },
    { artifact_key: 'notes', path: 'notes.md', scope: 'run', content_base64: '' },
  ]);
});

it('reverts only the selected file through Actions after a history round trip', async () => {
  render(<GatePanel runId="run-1" gateId="gate-1" />);
  await editReport();
  fireEvent.click(screen.getByTitle(notesPath));
  await waitFor(() => expect(screen.getByRole('textbox', { name: 'artifact-editor' })).toHaveValue('server notes'));
  fireEvent.change(screen.getByRole('textbox', { name: 'artifact-editor' }), { target: { value: 'draft notes' } });
  fireEvent.click(screen.getByTitle(reportPath));
  await waitFor(() => expect(screen.getByRole('textbox', { name: 'artifact-editor' })).toHaveValue('unsaved user text'));
  openHistory();
  fireEvent.click(screen.getByRole('button', { name: 'Back to gate' }));
  await screen.findByRole('textbox', { name: 'artifact-editor' });
  expect(screen.queryByRole('button', { name: 'Revert' })).not.toBeInTheDocument();
  await openActions();
  fireEvent.click(await screen.findByRole('menuitem', { name: 'Revert file changes' }));
  openHistory();
  fireEvent.click(screen.getByRole('button', { name: 'Back to gate' }));
  expect(await screen.findByRole('textbox', { name: 'artifact-editor' })).toHaveValue('server text');
  await openActions();
  expect(await screen.findByRole('menuitem', { name: 'Revert file changes' })).toHaveAttribute('aria-disabled', 'true');
  fireEvent.click(screen.getByRole('button', { name: 'Actions' }));
  fireEvent.click(screen.getByTitle(notesPath));
  await waitFor(() => expect(screen.getByRole('textbox', { name: 'artifact-editor' })).toHaveValue('draft notes'));
});

it.each(['gate', 'actor'])('does not transfer drafts to another %s', async context => {
  const { rerender } = render(<GatePanel runId="run-1" gateId="gate-1" />);
  await editReport();
  if (context === 'actor') auth.user = { id: 'another-actor', roles: ['ADMIN'] };
  if (context === 'gate') currentGateId = 'gate-2';
  rerender(<GatePanel runId="run-1" gateId={context === 'gate' ? 'gate-2' : 'gate-1'} />);
  await waitFor(() => expect(screen.getByRole('textbox', { name: 'artifact-editor' })).toHaveValue('server text'));
});

it('offers whole-file rework with a dirty input draft when comments are unavailable', async () => {
  canComment = false;
  render(<GatePanel runId="run-1" gateId="gate-1" />);
  await editReport();
  fireEvent.contextMenu(screen.getByRole('textbox', { name: 'artifact-editor' }));
  fireEvent.click(screen.getByRole('button', { name: 'Request Rework' }));
  expect(await screen.findByRole('dialog')).toHaveTextContent('Request Rework');
});

it('replays the original input rework after reopening the gate and shows the accepted command', async () => {
  const request = vi.mocked(apiRequest).getMockImplementation()!;
  let failRequest!: (error: Error) => void;
  const response = new Promise((_, reject) => { failRequest = reject; });
  const rework = vi.fn()
    .mockReturnValueOnce(response)
    .mockResolvedValueOnce({ command_id: 'accepted-rework', resource_version: 4, next_run_status: 'queued' });
  vi.mocked(apiRequest).mockImplementation(async (path, options) => {
    if (path.endsWith('/request-rework')) return rework(options);
    if (path.endsWith('/review-comments')) return [];
    if (path.endsWith('/commands/accepted-rework')) {
      return { gate_id: 'gate-1', command_id: 'accepted-rework', status: 'accepted' };
    }
    if (closed && path.endsWith('/permissions')) {
      return { ...(await request(path, options) as object), gate_version: 8 };
    }
    return request(path, options);
  });
  const onResolved = vi.fn();
  const original = render(<GatePanel runId="run-1" gateId="gate-1" onResolved={onResolved} />);
  const actions = await openActions();
  fireEvent.click(await screen.findByRole('menuitem', { name: 'Rework' }));
  const instruction = await screen.findByTestId('gate-rework-instruction');
  const keepChanges = within(screen.getByRole('dialog')).getByRole('switch');
  fireEvent.click(keepChanges);
  expect(keepChanges).toHaveAttribute('aria-checked', 'false');
  fireEvent.change(instruction, { target: { value: 'Revise the original report' } });
  fireEvent.click(screen.getByTestId('gate-rework-confirm'));
  expect(rework).toHaveBeenCalledTimes(1);
  expect(instruction).toBeVisible();
  expect(instruction).toBeEnabled();
  expect(actions).toBeDisabled();
  await act(async () => failRequest(new TypeError('Connection lost')));
  await waitFor(() => expect(instruction).not.toBeVisible(), { timeout: 1000 });
  await openActions();
  expect(await screen.findByRole('menuitem', { name: 'Retry rework request' })).toContainElement(screen.getByTestId('gate-rework-open'));
  original.unmount();

  auth.user = { id: 'another-actor', roles: ['ADMIN'] };
  const otherActor = render(<GatePanel runId="run-1" gateId="gate-1" />);
  await openActions();
  await screen.findByRole('menuitem', { name: 'Rework' });
  expect(screen.queryByRole('menuitem', { name: 'Retry rework request' })).not.toBeInTheDocument();
  otherActor.unmount();

  auth.user = { id: 'actor', roles: ['ADMIN'] };
  closed = true;
  render(<GatePanel runId="run-1" gateId="gate-1" onResolved={onResolved} />);
  await openActions();
  fireEvent.click(await screen.findByRole('menuitem', { name: 'Retry rework request' }));

  expect(await screen.findByText('Decision accepted. Waiting to apply.')).toBeInTheDocument();
  expect(rework).toHaveBeenCalledTimes(2);
  const [originalRequest, replay] = rework.mock.calls.map(([options]) => options);
  expect(replay).toEqual(originalRequest);
  expect(replay.headers).toHaveProperty('Idempotency-Key');
  expect(JSON.parse(replay.body)).toMatchObject({
    expected_gate_version: 3,
    keep_changes: false,
    instruction: expect.stringContaining('Revise the original report'),
  });
  expect(onResolved).not.toHaveBeenCalled();
});

it('blocks repeat input and rework while the command is accepted even after reopening', async () => {
  const request = vi.mocked(apiRequest).getMockImplementation()!;
  let latest = '';
  vi.mocked(apiRequest).mockImplementation(async (path, options) => {
    if (path.endsWith('/request-rework')) return { command_id: 'accepted-rework', resource_version: 4, next_run_status: 'queued' };
    if (path.endsWith('/commands/accepted-rework')) return { gate_id: 'gate-1', command_id: 'accepted-rework', status: 'accepted' };
    if (path.endsWith('/review-comments')) return [];
    const result = await request(path, options);
    if (latest && path === '/runs/run-1') {
      const run = result as { current_gate: object };
      return { ...run, current_gate: { ...run.current_gate, latest_command_id: latest } };
    }
    return result;
  });
  const first = render(<GatePanel runId="run-1" gateId="gate-1" />);
  await openActions();
  fireEvent.click(await screen.findByRole('menuitem', { name: 'Rework' }));
  fireEvent.change(await screen.findByTestId('gate-rework-instruction'), { target: { value: 'Revise the original report' } });
  fireEvent.click(screen.getByTestId('gate-rework-confirm'));
  await screen.findByText('Decision accepted. Waiting to apply.');
  expect(screen.queryByRole('button', { name: 'Actions' })).toBeNull();
  first.unmount();
  latest = 'accepted-rework';
  render(<GatePanel runId="run-1" gateId="gate-1" compact />);
  await screen.findByText('Decision accepted. Waiting to apply.');
  expect(screen.queryByRole('button', { name: 'Actions' })).toBeNull();
  expect(vi.mocked(apiRequest).mock.calls.filter(([p]) => p.endsWith('/request-rework'))).toHaveLength(1);
});

it('shows saved Source after input closure without losing the recoverable draft', async () => {
  const { rerender } = render(<GatePanel runId="run-1" gateId="gate-1" />);
  await editReport();
  closed = true;
  rerender(<GatePanel runId="run-1" gateId="gate-1" active={false} />);
  rerender(<GatePanel runId="run-1" gateId="gate-1" active />);
  fireEvent.click(await screen.findByRole('button', { name: 'Back to gate' }));
  expect(await screen.findByRole('textbox', { name: 'artifact-editor' })).toHaveValue('server text');
  closed = false;
  rerender(<GatePanel runId="run-1" gateId="gate-1" active={false} />);
  rerender(<GatePanel runId="run-1" gateId="gate-1" active />);
  await waitFor(() => expect(screen.getByRole('textbox', { name: 'artifact-editor' })).toHaveValue('unsaved user text'));
});

it('awaits the selected Source reload before reselection and keeps the draft when that read fails', async () => {
  const request = vi.mocked(apiRequest).getMockImplementation()!;
  let failReload = false;
  let refreshedRead = false;
  let rejectRead!: (error: Error) => void;
  vi.mocked(apiRequest).mockImplementation(async (path, options) => {
    if (path.endsWith('/review-comments') && options?.method === 'POST') {
      throw Object.assign(new Error('STALE_ARTIFACT_SOURCE: changed'), { status: 409 });
    }
    if (failReload && path.includes('/diff?')) return new Promise((_, reject) => { rejectRead = reject; });
    if (refreshedRead && path.includes('/diff?')) return { modified_content: 'fresh server text',
      artifact_context: { workspace_path: reportPath, content_sha256: 'b'.repeat(64) } };
    return request(path, options);
  });
  render(<GatePanel runId="run-1" gateId="gate-1" />);
  const editor = await screen.findByRole('textbox', { name: 'artifact-editor' });
  await waitFor(() => expect(editor).toHaveValue('server text'));
  editorSelection.empty = false;
  fireEvent.contextMenu(editor);
  fireEvent.click(screen.getByRole('button', { name: 'Add review comment' }));
  fireEvent.change(await screen.findByTestId('gate-comment-body'), { target: { value: 'keep feedback' } });
  fireEvent.click(screen.getByTestId('gate-comment-save'));
  const reload = await screen.findByRole('button', { name: 'Refresh Source and reselect' });
  failReload = true;
  fireEvent.click(reload);
  await waitFor(() => expect(rejectRead).toBeTypeOf('function'));
  expect(screen.getByTestId('gate-comment-body')).toHaveValue('keep feedback');
  expect(screen.queryByText('Select current Source text to reattach your saved draft. Its body is preserved.')).not.toBeInTheDocument();
  await act(async () => rejectRead(new Error('Source read failed')));
  expect(await screen.findAllByText('Source read failed')).not.toHaveLength(0);
  expect(screen.getByTestId('gate-comment-body')).toHaveValue('keep feedback');
  expect(screen.queryByText('Select current Source text to reattach your saved draft. Its body is preserved.')).not.toBeInTheDocument();
  failReload = false;
  refreshedRead = true;
  fireEvent.click(screen.getByRole('button', { name: 'Refresh Source and reselect' }));
  expect(await screen.findByText('Select current Source text to reattach your saved draft. Its body is preserved.')).toBeInTheDocument();
  const refreshedEditor = await screen.findByRole('textbox', { name: 'artifact-editor' });
  expect(refreshedEditor).toHaveValue('fresh server text');
  fireEvent.contextMenu(refreshedEditor);
  fireEvent.click(screen.getByRole('button', { name: 'Add review comment' }));
  expect(await screen.findByTestId('gate-comment-body')).toHaveValue('keep feedback');
  expect(screen.getByRole('dialog')).toHaveTextContent('fre');
});
