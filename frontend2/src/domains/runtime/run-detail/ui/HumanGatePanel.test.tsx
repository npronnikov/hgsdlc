import {
  afterEach, beforeEach, describe, expect, it, vi,
} from 'vitest';
import { render, screen } from '@testing-library/react';
import { HumanGatePanel } from './HumanGatePanel';
import { apiRequest } from '@shared/api/request';

const authState = {
  user: { roles: ['TEAM_MEMBER'] },
  loading: false,
};

vi.mock('@shared/api/request', async () => {
  const actual = await vi.importActual<typeof import('@shared/api/request')>('@shared/api/request');
  return {
    ...actual,
    apiRequest: vi.fn(),
  };
});

vi.mock('@shared/auth/AuthContext', () => ({
  useAuth: () => authState,
}));

vi.mock('@shared/theme/ThemeContext', () => ({
  useThemeMode: () => ({ isDark: false }),
}));

vi.mock('@monaco-editor/react', () => ({
  default: () => <div data-testid="monaco-editor" />,
  DiffEditor: () => <div data-testid="monaco-diff-editor" />,
}));

vi.mock('@shared/ui/HumanFormViewer', () => ({
  default: () => <div>Human form viewer</div>,
  isHumanForm: () => null,
  validateHumanForm: () => null,
}));

function buildRunResponse({ gateKind = 'human_approval' } = {}): Record<string, unknown> {
  return {
    run_id: 'run-1',
    status: 'waiting_gate',
    current_gate: {
      gate_id: 'gate-1',
      run_id: 'run-1',
      node_execution_id: 'node-exec-1',
      node_id: 'review-change',
      gate_kind: gateKind,
      status: gateKind === 'human_input' ? 'awaiting_input' : 'awaiting_decision',
      assignee_role: 'PRODUCT_OWNER',
      resource_version: 0,
      payload: {
        user_instructions: 'Review snapshot changes.',
        human_input_artifacts: [],
      },
    },
  };
}

describe('HumanGatePanel role-aware warnings', () => {
  beforeEach(() => {
    authState.user = { roles: ['TEAM_MEMBER'] };
    vi.mocked(apiRequest).mockReset();
  });

  afterEach(() => {
    vi.clearAllMocks();
    document.body.innerHTML = '';
  });

  it('shows an inline warning instead of approval actions when the gate is assigned to product owner', async () => {
    vi.mocked(apiRequest).mockImplementation(async (path) => {
      if (path === '/runs/run-1') {
        return buildRunResponse({ gateKind: 'human_approval' });
      }
      if (path === '/gates/gate-1/changes') {
        return {
          git_changes: [],
          git_summary: { files_changed: 0, added_lines: 0, removed_lines: 0, status_label: 'Ready' },
        };
      }
      throw new Error(`Unexpected API path: ${String(path)}`);
    });

    render(<HumanGatePanel runId="run-1" gateId="gate-1" />);

    expect(await screen.findByText('This gate is waiting for Product Owner approval')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Approve' })).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Human Takeover' })).not.toBeInTheDocument();
  });

  it('shows an inline warning instead of input actions when the gate is assigned to product owner', async () => {
    vi.mocked(apiRequest).mockImplementation(async (path) => {
      if (path === '/runs/run-1') {
        return buildRunResponse({ gateKind: 'human_input' });
      }
      if (path === '/gates/gate-1/changes') {
        return {
          git_changes: [],
          git_summary: { files_changed: 0, added_lines: 0, removed_lines: 0, status_label: 'Awaiting input' },
        };
      }
      throw new Error(`Unexpected API path: ${String(path)}`);
    });

    render(<HumanGatePanel runId="run-1" gateId="gate-1" />);

    expect(await screen.findByText('This gate is waiting for Product Owner input')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Submit input' })).not.toBeInTheDocument();
  });
});
