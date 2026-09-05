import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { render, screen } from '@testing-library/react';
import { MemoryRouter, Navigate, Outlet, Route, Routes } from 'react-router-dom';
import type { ReactNode } from 'react';

import type { AuthUser, Role } from '@shared/auth/AuthContext';
import {
  RequireAuth,
  RequireAnyRole,
  RequireRole,
} from '@shared/rbac/guards';
import { canEditCatalog, canViewCatalog } from '@shared/rbac/roleModel';

/**
 * Перенос frontend/src/App.productOwnerCatalogAccess.test.jsx.
 *
 * В v1 тест монтировал <App/> с замоканным роутером и пачкой страниц, проверяя route-guards
 * через hash-навигацию. В v2 архитектура разрезана: guards живут в @shared/rbac/guards.tsx и
 * импортируются из декларативной таблицы маршрутов (routes.tsx). Здесь guards тестируются
 * изолированно — без монтирования всего App и без mock'ов страниц, что и быстрее, и устойчивее
 * к рефакторингу UI.
 *
 * Сохранены ключевые инварианты v1:
 *   - PRODUCT_OWNER может открывать каталог (skill/flow/subagents detail routes).
 *   - PRODUCT_OWNER НЕ может редактировать каталог (catalog editor role guard редиректит).
 *   - loading/no-user обрабатываются RequireAuth (Spin / Navigate на /login).
 *   - ADMIN/FLOW_CONFIGURATOR имеет полный доступ к каталогу (canEditCatalog = true).
 *
 * authState вынесен в vi.hoisted, чтобы vi.mock мог ссылаться на него и при этом mock
 * хойстился выше импортов без необходимости ручного переноса импортов ниже vi.mock.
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
    }),
  };
});

function setUser(roles: Role[]): void {
  authState.user = { username: 'alice', roles };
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

// Семантический обёрточный компонент (нужен потому, что RequireAuth в routes.tsx обёрнут вокруг
// AppShell, внутри которого живут вложенные маршруты; эмулируем ту же иерархию через Outlet).
function CatalogSection(): ReactNode {
  return <Outlet />;
}

// Тестовый стенд: семейство routes, повторяющих инвариант guarding'а каталога из routes.tsx.
function renderAt(initialPath: string): ReturnType<typeof render> {
  return render(
    <MemoryRouter initialEntries={[initialPath]}>
      <Routes>
        <Route
          path="/"
          element={
            <RequireAuth>
              <CatalogSection />
            </RequireAuth>
          }
        >
          <Route index element={<Navigate to="/overview" replace />} />
          <Route path="overview" element={<div>Overview page</div>} />
          <Route
            path="skills/:skillId"
            element={
              <RequireAnyRole roles={['ADMIN', 'FLOW_CONFIGURATOR', 'PRODUCT_OWNER', 'TEAM_MEMBER']}>
                <div>Skill detail page</div>
              </RequireAnyRole>
            }
          />
          <Route
            path="skills/create"
            element={
              <RequireAnyRole roles={['ADMIN', 'FLOW_CONFIGURATOR']}>
                <div>Skill create page</div>
              </RequireAnyRole>
            }
          />
          <Route
            path="flows/:flowId"
            element={
              <RequireAnyRole roles={['ADMIN', 'FLOW_CONFIGURATOR', 'PRODUCT_OWNER', 'TEAM_MEMBER']}>
                <div>Flow detail page</div>
              </RequireAnyRole>
            }
          />
          <Route
            path="projects/:projectId/settings"
            element={
              <RequireRole role="ADMIN">
                <div>Project settings page</div>
              </RequireRole>
            }
          />
          <Route
            path="flow-debug"
            element={
              <RequireAnyRole roles={['ADMIN', 'FLOW_CONFIGURATOR']}>
                <div>Flow debug page</div>
              </RequireAnyRole>
            }
          />
        </Route>
        <Route path="/login" element={<div>Login page</div>} />
      </Routes>
    </MemoryRouter>,
  );
}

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
    it('can open a skill detail route', () => {
      setUser(['PRODUCT_OWNER']);
      renderAt('/skills/sample-skill');

      expect(screen.getByText('Skill detail page')).toBeInTheDocument();
      expect(screen.queryByText('Overview page')).not.toBeInTheDocument();
    });

    it('can open a flow detail route', () => {
      setUser(['PRODUCT_OWNER']);
      renderAt('/flows/sample-flow');

      expect(screen.getByText('Flow detail page')).toBeInTheDocument();
      expect(screen.queryByText('Overview page')).not.toBeInTheDocument();
    });

    it('is NOT allowed on the skill create route (catalog editor only)', () => {
      setUser(['PRODUCT_OWNER']);
      const { container } = renderAt('/skills/create');

      // RequireAnyRole показывает экран отказа, а не молча редиректит на /overview
      expectAccessDenied(container);
      expect(screen.queryByText('Skill create page')).not.toBeInTheDocument();
      expect(screen.queryByText('Overview page')).not.toBeInTheDocument();
    });

    it('cannot open project settings (access denied)', () => {
      setUser(['PRODUCT_OWNER']);
      const { container } = renderAt('/projects/project-1/settings');

      expectAccessDenied(container);
      expect(screen.queryByText('Project settings page')).not.toBeInTheDocument();
    });
  });

  describe('TEAM_MEMBER', () => {
    it('can open a skill detail route (read-only catalog access)', () => {
      setUser(['TEAM_MEMBER']);
      renderAt('/skills/sample-skill');

      expect(screen.getByText('Skill detail page')).toBeInTheDocument();
    });

    it('can open a flow detail route (read-only catalog access)', () => {
      setUser(['TEAM_MEMBER']);
      renderAt('/flows/sample-flow');

      expect(screen.getByText('Flow detail page')).toBeInTheDocument();
    });

    it('is NOT allowed on the skill create route', () => {
      setUser(['TEAM_MEMBER']);
      const { container } = renderAt('/skills/create');

      expectAccessDenied(container);
      expect(screen.queryByText('Skill create page')).not.toBeInTheDocument();
    });
  });

  describe('ADMIN / FLOW_CONFIGURATOR', () => {
    it('admin can open skill create route', () => {
      setUser(['ADMIN']);
      renderAt('/skills/create');

      expect(screen.getByText('Skill create page')).toBeInTheDocument();
    });

    it('flow configurator can open skill create route', () => {
      setUser(['FLOW_CONFIGURATOR']);
      renderAt('/skills/create');

      expect(screen.getByText('Skill create page')).toBeInTheDocument();
    });

    it('admin can open project settings', () => {
      setUser(['ADMIN']);
      renderAt('/projects/project-1/settings');

      expect(screen.getByText('Project settings page')).toBeInTheDocument();
    });
  });

  describe('flow-debug route guard (план 0.2)', () => {
    it('denies PRODUCT_OWNER', () => {
      setUser(['PRODUCT_OWNER']);
      const { container } = renderAt('/flow-debug');
      expect(screen.queryByText('Flow debug page')).toBeNull();
      expectAccessDenied(container);
    });

    it('denies TEAM_MEMBER', () => {
      setUser(['TEAM_MEMBER']);
      const { container } = renderAt('/flow-debug');
      expect(screen.queryByText('Flow debug page')).toBeNull();
      expectAccessDenied(container);
    });

    it.each<[string, Role[]]>([
      ['ADMIN', ['ADMIN']],
      ['FLOW_CONFIGURATOR', ['FLOW_CONFIGURATOR']],
    ])('renders for %s', (_, roles) => {
      setUser(roles);
      renderAt('/flow-debug');
      expect(screen.getByText('Flow debug page')).toBeInTheDocument();
    });
  });

  describe('RequireAuth', () => {
    it('redirects to /login when there is no user', () => {
      setNoUser();
      renderAt('/skills/sample-skill');

      expect(screen.getByText('Login page')).toBeInTheDocument();
      expect(screen.queryByText('Skill detail page')).not.toBeInTheDocument();
    });

    it('shows the spinner when loading', () => {
      setLoading();
      const { container } = renderAt('/skills/sample-skill');

      // antd Spin рендерит .ant-spin. Не должно быть ни страницы деталей, ни /login.
      expect(container.querySelector('.ant-spin')).toBeInTheDocument();
      expect(screen.queryByText('Skill detail page')).not.toBeInTheDocument();
      expect(screen.queryByText('Login page')).not.toBeInTheDocument();
    });
  });

  describe('roleModel catalog helpers (parity with v1 CATALOG_*_ROLES)', () => {
    it('PRODUCT_OWNER can view but cannot edit catalog', () => {
      const po = { roles: ['PRODUCT_OWNER'] as Role[] };
      expect(canViewCatalog(po)).toBe(true);
      expect(canEditCatalog(po)).toBe(false);
    });

    it('ADMIN/FLOW_CONFIGURATOR can both view and edit catalog', () => {
      const admin = { roles: ['ADMIN'] as Role[] };
      const fc = { roles: ['FLOW_CONFIGURATOR'] as Role[] };
      expect(canViewCatalog(admin)).toBe(true);
      expect(canEditCatalog(admin)).toBe(true);
      expect(canViewCatalog(fc)).toBe(true);
      expect(canEditCatalog(fc)).toBe(true);
    });

    it('TEAM_MEMBER can view but cannot edit catalog', () => {
      const tm = { roles: ['TEAM_MEMBER'] as Role[] };
      expect(canViewCatalog(tm)).toBe(true);
      expect(canEditCatalog(tm)).toBe(false);
    });
  });
});
