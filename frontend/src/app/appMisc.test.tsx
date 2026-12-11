// Слитный сьют: 3 исходных файлов (рецепт merge-suites v2 + канонический мок-харнесс).

import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { render, screen } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { Suspense } from 'react';
import type { AuthUser, Role } from '@shared/auth/AuthContext';
import { canEditCatalog, canViewCatalog } from '@shared/rbac/roleModel';
import { ErrorBoundary } from './ErrorBoundary';
import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';

/**
 * RBAC маршрутов каталога — на РЕАЛЬНОЙ таблице routes.tsx.
 *
 * Прошлая версия монтировала рукописную копию роутов: тест был зелёным независимо от того,
 * что написано в routes.tsx, и регресс в реальной таблице (снятый guard, разъехавшийся
 * список ролей) не падал. Теперь рендерится AppRoutes; страницы и shell замоканы лёгкими
 * заглушками, чтобы не тянуть Monaco/ReactFlow и проверять именно guard'ы.
 *
 * authState вынесен в vi.hoisted, чтобы vi.mock мог ссылаться на него.
 */
const authState = vi.hoisted(() => ({
  user: null as AuthUser | null,
  loading: false,
}));

vi.mock('@shared/auth/AuthContext', async () => {
  const actual = await vi.importActual<typeof import('@shared/auth/AuthContext')>(
    '@shared/auth/AuthContext',
  );
  return {
    ...actual,
    useAuth: () => ({
      user: authState.user,
      loading: authState.loading,
      token: 'stub',
      login: vi.fn(),
      logout: vi.fn(),
      refreshUser: vi.fn(),
    }),
  };
});

// Заглушка shell: реальный AppShell тянет меню, темы и ассистента — для guard'ов достаточно Outlet.
vi.mock('@app/shell', async () => {
  const { Outlet } = await vi.importActual<typeof import('react-router-dom')>('react-router-dom');
  return { AppShell: () => <Outlet /> };
});
vi.mock('@domains/assistant', () => ({
  AssistantOverlay: ({ hidden = false }: { hidden?: boolean }) => (hidden ? null : <div>Assistant overlay</div>),
}));

const page = (label: string) => () => <div>{label}</div>;

vi.mock('@domains/auth', () => ({ LoginPage: page('Login page') }));
vi.mock('@domains/overview', () => ({ OverviewPage: page('Overview page') }));
vi.mock('@domains/catalog', () => ({
  FlowsPage: page('Flows list page'),
  SkillsPage: page('Skills list page'),
  SubagentsPage: page('Subagents list page'),
  SkillEditorPage: page('Skill detail page'),
  SubagentEditorPage: page('Subagent detail page'),
  RequestsPage: page('Requests page'),
}));
vi.mock('@domains/runtime', () => ({
  FlowEditorPage: page('Flow detail page'),
  FlowDebuggerPage: page('Flow debug page'),
  RunConsolePage: page('Run console page'),
  RunLaunchPage: page('Run launch page'),
  SchedulePage: page('Schedule page'),
  GatesInboxPage: page('Gates inbox page'),
  AuditRuntimePage: page('Audit runtime page'),
  AuditAgentPage: page('Audit agent page'),
  AuditReviewPage: page('Audit review page'),
  ArtifactsPage: page('Artifacts page'),
  DeltaSummaryPage: page('Delta summary page'),
  PromptPackagePage: page('Prompt package page'),
  HumanGatePage: page('Human gate page'),
}));
vi.mock('@domains/project', () => ({
  ProjectsPage: page('Projects page'),
  ProjectSettingsPage: page('Project settings page'),
  UsersPage: page('Users page'),
  ProductPipelinePage: page('Product pipeline page'),
}));
vi.mock('@domains/platform', () => ({ SettingsPage: page('Settings page') }));
vi.mock('@domains/activity', () => ({ UserActivityPage: page('User activity page') }));

// Импорт после vi.mock — иначе routes.tsx подтянет настоящие страницы.
const { AppRoutes } = await import('./routes');

const operatorPermissions = { catalog_view: true, catalog_edit: true, publication_view: true, run_console: true, run_list: true, product_launch: true, benchmark: true, project_settings_edit: true, flow_debug: true };
const memberPermissions = { catalog_view: true, catalog_edit: false, run_console: true, run_list: true, product_launch: false, benchmark: false, project_settings_edit: true, flow_debug: false };
// Captured server response fixtures, never the production frontend policy.
const serverPermissions: Record<string, AuthUser['permissions']> = {
  ADMIN: { ...operatorPermissions, users_manage: true, user_activity_view: true },
  AUDITOR: { user_activity_view: true },
  FLOW_CONFIGURATOR: { ...operatorPermissions, users_manage: false },
  PRODUCT_OWNER: { catalog_view: true, catalog_edit: false, product_launch: true, run_list: true, run_console: false, project_settings_edit: false },
  TEAM_MEMBER: memberPermissions, DEV: memberPermissions, QA: memberPermissions, SA: memberPermissions,
};
function setUser(roles: Role[]): void {
  authState.user = { username: 'alice', roles, permissions: serverPermissions[roles[0] || ''] || {} };
  authState.loading = false;
}

function setNoUser(): void {
  authState.user = null;
  authState.loading = false;
}

function setLoading(): void {
  authState.loading = true;
}

// AccessDenied рендерит antd <Result status="403">. Проверяем по классу, а не по тексту,
// чтобы тест не зависел от активной локали i18n.
function expectAccessDenied(container: HTMLElement): void {
  expect(container.querySelector('.ant-result-403')).toBeInTheDocument();
}

function renderAt(initialPath: string): ReturnType<typeof render> {
  return render(
    <MemoryRouter initialEntries={[initialPath]}>
      <Suspense fallback={<div>loading</div>}>
        <AppRoutes />
      </Suspense>
    </MemoryRouter>,
  );
}

describe('App.productOwnerCatalogAccess', () => {
describe('Catalog access RBAC (v2 guards)', () => {
  beforeEach(() => {
    setUser(['PRODUCT_OWNER']);
  });

  afterEach(() => {
    setNoUser();
    authState.loading = false;
    vi.clearAllMocks();
    document.body.innerHTML = '';
  });

  describe('PRODUCT_OWNER', () => {
    it('can open a skill detail route', async () => {
      setUser(['PRODUCT_OWNER']);
      renderAt('/skills/sample-skill');

      expect(await screen.findByText('Skill detail page')).toBeInTheDocument();
      expect(screen.queryByText('Overview page')).not.toBeInTheDocument();
    });

    it('can open a flow detail route', async () => {
      setUser(['PRODUCT_OWNER']);
      renderAt('/flows/sample-flow');

      expect(await screen.findByText('Flow detail page')).toBeInTheDocument();
      expect(screen.queryByText('Overview page')).not.toBeInTheDocument();
    });

    it('is NOT allowed on the skill create route (catalog editor only)', async () => {
      setUser(['PRODUCT_OWNER']);
      const { container } = renderAt('/skills/create');

      // RequireAnyRole показывает экран отказа, а не молча редиректит на /overview
      expectAccessDenied(container);
      expect(screen.queryByText('Skill detail page')).not.toBeInTheDocument();
      expect(screen.queryByText('Overview page')).not.toBeInTheDocument();
    });

    it('can open the read-only project settings route', async () => {
      setUser(['PRODUCT_OWNER']);
      renderAt('/projects/project-1/settings');

      expect(await screen.findByText('Project settings page')).toBeInTheDocument();
    });
  });

  describe('TEAM_MEMBER', () => {
    it('can open a skill detail route (read-only catalog access)', async () => {
      setUser(['TEAM_MEMBER']);
      renderAt('/skills/sample-skill');

      expect(await screen.findByText('Skill detail page')).toBeInTheDocument();
    });

    it('can open a flow detail route (read-only catalog access)', async () => {
      setUser(['TEAM_MEMBER']);
      renderAt('/flows/sample-flow');

      expect(await screen.findByText('Flow detail page')).toBeInTheDocument();
    });

    it('is NOT allowed on the skill create route', async () => {
      setUser(['TEAM_MEMBER']);
      const { container } = renderAt('/skills/create');

      expectAccessDenied(container);
      expect(screen.queryByText('Skill detail page')).not.toBeInTheDocument();
    });
  });

  describe.each(['DEV', 'QA', 'SA'] as Role[])('%s technical team routes', (role) => {
    it.each([
      ['/flows', 'Flows list page'],
      ['/run-launch', 'Run launch page'],
      ['/schedule', 'Schedule page'],
      ['/projects/project-1/settings', 'Project settings page'],
    ])('allows %s', async (path, label) => {
      setUser([role]);
      renderAt(path);
      expect(await screen.findByText(label)).toBeInTheDocument();
    });
    it.each(['/product-pipeline', '/users', '/skills/create', '/benchmark'])('denies %s', (path) => {
      setUser([role]);
      const { container } = renderAt(path);
      expectAccessDenied(container);
    });
  });

  describe('catalog list routes', () => {
    it.each<[string, string]>([
      ['/flows', 'Flows list page'],
      ['/skills', 'Skills list page'],
      ['/subagents', 'Subagents list page'],
    ])('%s opens for a catalog viewer', async (path, label) => {
      setUser(['TEAM_MEMBER']);
      renderAt(path);
      expect(await screen.findByText(label)).toBeInTheDocument();
    });

    it.each(['/flows', '/skills', '/subagents'])(
      '%s is guarded for a user without catalog roles',
      (path) => {
        // Списочные роуты были без guard'а: пункт меню видно, список открывается,
        // а карточка выкидывает. Гейт на списке — часть контракта, а не косметика.
        setUser([]);
        const { container } = renderAt(path);
        expectAccessDenied(container);
      },
    );
  });

  describe('ADMIN / FLOW_CONFIGURATOR', () => {
    it('admin can open skill create route', async () => {
      setUser(['ADMIN']);
      renderAt('/skills/create');

      expect(await screen.findByText('Skill detail page')).toBeInTheDocument();
    });

    it('flow configurator can open skill create route', async () => {
      setUser(['FLOW_CONFIGURATOR']);
      renderAt('/skills/create');

      expect(await screen.findByText('Skill detail page')).toBeInTheDocument();
    });

    it('admin can open project settings', async () => {
      setUser(['ADMIN']);
      renderAt('/projects/project-1/settings');

      expect(await screen.findByText('Project settings page')).toBeInTheDocument();
    });
  });

  describe('flow-debug route guard (план 0.2)', () => {
    it('denies PRODUCT_OWNER', async () => {
      setUser(['PRODUCT_OWNER']);
      const { container } = renderAt('/flow-debug');
      expect(screen.queryByText('Flow debug page')).toBeNull();
      expectAccessDenied(container);
    });

    it('denies TEAM_MEMBER', async () => {
      setUser(['TEAM_MEMBER']);
      const { container } = renderAt('/flow-debug');
      expect(screen.queryByText('Flow debug page')).toBeNull();
      expectAccessDenied(container);
    });

    it.each<[string, Role[]]>([
      ['ADMIN', ['ADMIN']],
      ['FLOW_CONFIGURATOR', ['FLOW_CONFIGURATOR']],
    ])('renders for %s', async (_, roles) => {
      setUser(roles);
      renderAt('/flow-debug');
      expect(await screen.findByText('Flow debug page')).toBeInTheDocument();
    });
  });

  it('accepts an unfamiliar role with server capabilities and denies familiar roles without them', async () => {
    authState.user = { username: 'custom', roles: ['NEW_SERVER_ROLE'], permissions: { catalog_edit: true } };
    const first = renderAt('/skills/create');
    expect(await screen.findByText('Skill detail page')).toBeInTheDocument();
    first.unmount();
    authState.user = { username: 'admin', roles: ['ADMIN'], permissions: { catalog_edit: false } };
    expectAccessDenied(renderAt('/skills/create').container);
  });

  describe('RequireAuth', () => {
    it('redirects to /login when there is no user', async () => {
      setNoUser();
      renderAt('/skills/sample-skill');

      expect(await screen.findByText('Login page')).toBeInTheDocument();
      expect(screen.queryByText('Skill detail page')).not.toBeInTheDocument();
    });

    it('shows the spinner when loading', async () => {
      setLoading();
      const { container } = renderAt('/skills/sample-skill');

      // antd Spin рендерит .ant-spin. Не должно быть ни страницы деталей, ни /login.
      expect(container.querySelector('.ant-spin')).toBeInTheDocument();
      expect(screen.queryByText('Skill detail page')).not.toBeInTheDocument();
      expect(screen.queryByText('Login page')).not.toBeInTheDocument();
    });
  });

  describe('user activity journal route', () => {
    it('is closed to a regular user', () => {
      expectAccessDenied(renderAt('/user-activity').container);
    });

    it('opens for the auditor, who lands on the journal, and for the administrator', async () => {
      setUser(['AUDITOR']);
      const auditor = renderAt('/');
      expect(await screen.findByText('User activity page')).toBeInTheDocument();
      auditor.unmount();
      setUser(['ADMIN']);
      renderAt('/user-activity');
      expect(await screen.findByText('User activity page')).toBeInTheDocument();
    });
  });

  describe('assistant overlay', () => {
    it('is not mounted for the auditor: assistant API is closed for the role on the server', async () => {
      setUser(['AUDITOR']);
      renderAt('/');

      expect(await screen.findByText('User activity page')).toBeInTheDocument();
      expect(screen.queryByText('Assistant overlay')).not.toBeInTheDocument();
    });

    it('stays mounted for the other roles', async () => {
      setUser(['ADMIN']);
      renderAt('/');

      expect(await screen.findByText('Overview page')).toBeInTheDocument();
      expect(screen.getByText('Assistant overlay')).toBeInTheDocument();
    });
  });

  describe('roleModel catalog helpers (parity with v1 CATALOG_*_ROLES)', () => {
    it('PRODUCT_OWNER can view but cannot edit catalog', async () => {
      const po = { roles: ['PRODUCT_OWNER'] as Role[], permissions: serverPermissions.PRODUCT_OWNER };
      expect(canViewCatalog(po)).toBe(true);
      expect(canEditCatalog(po)).toBe(false);
    });

    it('ADMIN/FLOW_CONFIGURATOR can both view and edit catalog', async () => {
      const admin = { roles: ['ADMIN'] as Role[], permissions: serverPermissions.ADMIN };
      const fc = { roles: ['FLOW_CONFIGURATOR'] as Role[], permissions: serverPermissions.FLOW_CONFIGURATOR };
      expect(canViewCatalog(admin)).toBe(true);
      expect(canEditCatalog(admin)).toBe(true);
      expect(canViewCatalog(fc)).toBe(true);
      expect(canEditCatalog(fc)).toBe(true);
    });

    it('TEAM_MEMBER can view but cannot edit catalog', async () => {
      const tm = { roles: ['TEAM_MEMBER'] as Role[], permissions: serverPermissions.TEAM_MEMBER };
      expect(canViewCatalog(tm)).toBe(true);
      expect(canEditCatalog(tm)).toBe(false);
    });
  });
});
});

describe('ErrorBoundary.test', () => {
function Boom(): never {
  throw new Error('kaboom');
}

describe('ErrorBoundary', () => {
  let consoleSpy: ReturnType<typeof vi.spyOn>;

  beforeEach(() => {
    // componentDidCatch + React логируют ошибку — глушим шум в выводе тестов.
    consoleSpy = vi.spyOn(console, 'error').mockImplementation(() => {});
  });

  afterEach(() => {
    consoleSpy.mockRestore();
  });

  it('renders children when there is no error', () => {
    render(
      <ErrorBoundary>
        <span>healthy content</span>
      </ErrorBoundary>,
    );
    expect(screen.getByText('healthy content')).toBeInTheDocument();
  });

  it('renders fallback with error message and reload button when a child throws', () => {
    render(
      <ErrorBoundary>
        <Boom />
      </ErrorBoundary>,
    );
    expect(screen.getByText('Something went wrong')).toBeInTheDocument();
    expect(screen.getByText('kaboom')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Reload' })).toBeInTheDocument();
  });
});
});

describe('favicon.test', () => {
describe('application favicon', () => {
  it('links the restored SVG favicon from the application HTML', () => {
    const frontendRoot = resolve(import.meta.dirname, '../..');
    const html = readFileSync(resolve(frontendRoot, 'index.html'), 'utf8');
    const favicon = readFileSync(resolve(frontendRoot, 'public/favicon.svg'), 'utf8');

    expect(html).toContain(
      '<link rel="icon" type="image/svg+xml" href="/favicon.svg" />',
    );
    expect(favicon).toContain('<svg');
    expect(favicon).toContain('fill="#F7F9FC"');
  });
});
});
