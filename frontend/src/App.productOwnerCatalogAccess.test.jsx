import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { render, screen, waitFor } from '@testing-library/react';
import { Outlet } from 'react-router-dom';
import App from './App.jsx';

const authState = {
  user: { roles: ['PRODUCT_OWNER'] },
  loading: false,
};

vi.mock('./auth/AuthContext.jsx', () => ({
  AuthProvider: ({ children }) => children,
  useAuth: () => authState,
}));

vi.mock('./components/AppShell.jsx', () => ({
  default: () => <Outlet />,
}));

vi.mock('./components/ErrorBoundary.jsx', () => ({
  default: ({ children }) => children,
}));

vi.mock('./pages/Login.jsx', () => ({
  default: () => <div>Login page</div>,
}));

vi.mock('./pages/Overview.jsx', () => ({
  default: () => <div>Overview page</div>,
}));

vi.mock('./pages/RuleEditor.jsx', () => ({
  default: () => <div>Rule detail page</div>,
}));

vi.mock('./pages/ProjectRules.jsx', () => ({
  default: () => <div>Project rules page</div>,
}));

vi.mock('./pages/SkillEditor.jsx', () => ({
  default: () => <div>Skill detail page</div>,
}));

vi.mock('./pages/FlowEditor.jsx', () => ({
  default: () => <div>Flow detail page</div>,
}));

vi.mock('./pages/Projects.jsx', () => ({ default: () => <div>Projects page</div> }));
vi.mock('./pages/Flows.jsx', () => ({ default: () => <div>Flows page</div> }));
vi.mock('./pages/Rules.jsx', () => ({ default: () => <div>Rules page</div> }));
vi.mock('./pages/Skills.jsx', () => ({ default: () => <div>Skills page</div> }));
vi.mock('./pages/Requests.jsx', () => ({ default: () => <div>Requests page</div> }));
vi.mock('./pages/RunLaunch.jsx', () => ({ default: () => <div>Run launch page</div> }));
vi.mock('./pages/RunConsole.jsx', () => ({ default: () => <div>Run console page</div> }));
vi.mock('./pages/GatesInbox.jsx', () => ({ default: () => <div>Gates inbox page</div> }));
vi.mock('./pages/HumanGate.jsx', () => ({ default: () => <div>Human gate page</div> }));
vi.mock('./pages/Settings.jsx', () => ({ default: () => <div>Settings page</div> }));
vi.mock('./pages/AuditRuntime.jsx', () => ({ default: () => <div>Audit runtime page</div> }));
vi.mock('./pages/AuditAgent.jsx', () => ({ default: () => <div>Audit agent page</div> }));
vi.mock('./pages/AuditReview.jsx', () => ({ default: () => <div>Audit review page</div> }));
vi.mock('./pages/Autonomy.jsx', () => ({ default: () => <div>Autonomy page</div> }));
vi.mock('./pages/PromptPackage.jsx', () => ({ default: () => <div>Prompt package page</div> }));
vi.mock('./pages/Artifacts.jsx', () => ({ default: () => <div>Artifacts page</div> }));
vi.mock('./pages/DeltaSummary.jsx', () => ({ default: () => <div>Delta summary page</div> }));
vi.mock('./pages/Users.jsx', () => ({ default: () => <div>Users page</div> }));
vi.mock('./pages/ProductPipelineMvp.jsx', () => ({ default: () => <div>Product pipeline page</div> }));
vi.mock('./pages/Benchmark.jsx', () => ({ default: () => <div>Benchmark page</div> }));
vi.mock('./pages/BenchmarkLab.jsx', () => ({ default: () => <div>Benchmark lab page</div> }));
vi.mock('./pages/FlowDebugger.jsx', () => ({ default: () => <div>Flow debugger page</div> }));
vi.mock('./pages/Schedule.jsx', () => ({ default: () => <div>Schedule page</div> }));

function renderAt(hash) {
  window.location.hash = hash;
  return render(<App />);
}

describe('App product owner catalog access', () => {
  beforeEach(() => {
    authState.user = { roles: ['PRODUCT_OWNER'] };
    authState.loading = false;
  });

  afterEach(() => {
    window.location.hash = '';
    vi.clearAllMocks();
    document.body.innerHTML = '';
  });

  it('lets product owner open a rule detail route', async () => {
    renderAt('#/rules/sample-rule');

    expect(await screen.findByText('Rule detail page')).toBeInTheDocument();
    expect(screen.queryByText('Overview page')).not.toBeInTheDocument();
  });

  it('lets product owner open a skill detail route', async () => {
    renderAt('#/skills/sample-skill');

    expect(await screen.findByText('Skill detail page')).toBeInTheDocument();
    expect(screen.queryByText('Overview page')).not.toBeInTheDocument();
  });

  it('still blocks product owner from create routes', async () => {
    renderAt('#/rules/create');

    await waitFor(() => {
      expect(screen.getByText('Overview page')).toBeInTheDocument();
    });
    expect(screen.queryByText('Rule detail page')).not.toBeInTheDocument();
  });

  it('lets product owner open a flow detail route', async () => {
    renderAt('#/flows/sample-flow');

    expect(await screen.findByText('Flow detail page')).toBeInTheDocument();
    expect(screen.queryByText('Overview page')).not.toBeInTheDocument();
  });

  it('blocks product owner from project rules route', async () => {
    renderAt('#/projects/project-1/rules');

    await waitFor(() => {
      expect(screen.getByText('Overview page')).toBeInTheDocument();
    });
    expect(screen.queryByText('Project rules page')).not.toBeInTheDocument();
  });
});
