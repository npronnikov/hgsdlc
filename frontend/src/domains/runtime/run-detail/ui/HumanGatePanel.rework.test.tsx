import { reviewFixture } from '../../gate/testing/reviewFixtures';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { render, screen, waitFor, fireEvent } from '@testing-library/react';
import { HumanGatePanel } from './HumanGatePanel';
import { apiRequest } from '@shared/api/request';

const authState = { user: { roles: ['TEAM_MEMBER', 'PRODUCT_OWNER'] }, loading: false };

vi.mock('@shared/api/request', async () => {
  const actual = await vi.importActual<typeof import('@shared/api/request')>('@shared/api/request');
  return { ...actual, apiRequest: vi.fn() };
});
vi.mock('@shared/auth/AuthContext', () => ({ useAuth: () => authState }));
vi.mock('@shared/theme/ThemeContext', () => ({ useThemeMode: () => ({ isDark: false }) }));
vi.mock('@monaco-editor/react', () => ({
  __esModule: true,
  default: ({ value, onChange }: { value?: string; onChange?: (v: string) => void }) => (
    <textarea data-testid="editor" value={value ?? ''}
      onChange={(e) => onChange && onChange(e.target.value)} />
  ),
  DiffEditor: () => <div data-testid="diff-editor" />,
}));
vi.mock('@shared/ui/HumanFormViewer', () => ({
  default: () => <div>Human form viewer</div>,
  isHumanForm: () => null,
  validateHumanForm: () => null,
}));

const lastRework: { value?: unknown } = {};

function mockApprovalGate(): void {
  const run = {
    run_id: 'run-1', status: 'waiting_gate', ai_session_mode: 'shared_run_session',
    current_gate: {
      gate_id: 'gate-1', run_id: 'run-1', node_id: 'review', gate_kind: 'human_approval',
      status: 'awaiting_assignee_decision', assignee_role: 'PRODUCT_OWNER', resource_version: 2,
      payload: { user_instructions: 'Review.', human_input_artifacts: [] },
    },
  };
  const changes = {
    gate_id: 'gate-1', run_id: 'run-1', gate_kind: 'human_approval', status_label: 'Ready',
    git_changes: [{ path: 'src/a.js', status: 'modified', added: 1, removed: 0, is_binary: false }],
    git_summary: { files_changed: 1, added_lines: 1, removed_lines: 0, status_label: 'Ready' },
    focus_file_path: 'src/a.js', review_base_head_sha: 'b', review_head_sha: 'h',
  };
  vi.mocked(apiRequest).mockImplementation(async (path, opts) => {
    if (path === '/runtime/gates/gate-1/review-comments') return [];
    if (path === '/runtime/gates/gate-1/review') return reviewFixture();
      if (path === '/runs/run-1') return run;
    if (path === '/gates/gate-1/changes') return changes;
    if (path.startsWith('/gates/gate-1/diff')) return { original_content: 'x', modified_content: 'y', patch: 'p' };
    if (path === '/gates/gate-1/request-rework' && opts?.method === 'POST') {
      lastRework.value = JSON.parse(opts.body as string);
      return {};
    }
    throw new Error(`Unexpected: ${String(path)}`);
  });
}

describe('HumanGatePanel — rework requests (behavior to preserve)', () => {
  beforeEach(() => {
    authState.user = { roles: ['TEAM_MEMBER', 'PRODUCT_OWNER'] };
    vi.mocked(apiRequest).mockReset();
  });
  // NB: без ручного document.body.innerHTML='' — тут открывается antd Drawer (портал в body),
  // и обнуление innerHTML гонится с собственным cleanup-эффектом портала на unmount, вызывая
  // "NotFoundError: node to be removed is not a child of this node" в jsdom. Глобальный
  // cleanup() из test-setup.js (afterEach) уже размонтирует дерево корректно.
  afterEach(() => { vi.clearAllMocks(); lastRework.value = undefined; });

  it('Rework drawer шлёт request-rework с keep_changes и instruction', async () => {
    mockApprovalGate();
    render(<HumanGatePanel runId="run-1" gateId="gate-1" />);
    await screen.findByText('src/a.js');
    fireEvent.click(screen.getByRole('button', { name: 'Actions' }));
    fireEvent.click(await screen.findByRole('menuitem', { name: /^send for rework$/i }));
    const ta = await screen.findByTestId('gate-rework-instruction');
    fireEvent.change(ta, { target: { value: 'please fix imports' } });
    fireEvent.click(screen.getByRole('button', { name: /send for rework/i }));
    await waitFor(() => expect(lastRework.value).toBeTruthy());
    const rework = lastRework.value as { instruction: string; keep_changes: boolean; review_comments_included: boolean };
    expect(rework.instruction).toBe('please fix imports');
    expect(rework.keep_changes).toBe(true);
    expect(rework.review_comments_included).toBe(true);
  });
});
