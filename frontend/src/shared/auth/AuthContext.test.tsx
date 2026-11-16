import { act, cleanup, render, screen, waitFor } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { AuthProvider, useAuth } from './AuthContext';
import { apiRequest, UNAUTHORIZED_EVENT } from '@shared/api/request';
import { i18n } from '@shared/i18n';
import type { AuthUser, RoleCatalog } from './types';

vi.mock('@shared/api/request', async () => ({
  ...await vi.importActual<typeof import('@shared/api/request')>('@shared/api/request'), apiRequest: vi.fn(),
}));

// Проброс single-flight refresh: AuthContext-таймер обязан ходить через
// tryRefreshOidcSession (общий с transport-слоем), а не дублировать refresh.
const oidcRefresh = vi.hoisted(() => ({ tryRefresh: vi.fn() }));
vi.mock('./oidc', async () => ({
  ...await vi.importActual<typeof import('./oidc')>('./oidc'),
  tryRefreshOidcSession: (...args: unknown[]) => oidcRefresh.tryRefresh(...args),
}));
const catalog: RoleCatalog = {
  roles: [{ id: 'SERVER_ROLE', scope: 'team', label: 'Server role', category: 'member' }, { id: 'GLOBAL_INPUT', scope: 'global', label: 'Global role', category: 'global' }],
  assignments: { global_roles: ['GLOBAL_INPUT'], team_roles: ['SERVER_ROLE'], approval_assignees: ['SERVER_ROLE'], approval_reviewers: ['SERVER_ROLE'], human_input_roles: ['SERVER_ROLE', 'GLOBAL_INPUT'] },
  defaults: { approval_assignee: 'SERVER_ROLE', human_input_roles: ['SERVER_ROLE', 'GLOBAL_INPUT'] },
  constraints: { reviewers_exclude_assignee: true },
};
function deferred<T>() {
  let resolve!: (value: T) => void;
  let reject!: (reason: Error) => void;
  const promise = new Promise<T>((callback, fail) => { resolve = callback; reject = fail; });
  return { promise, resolve, reject };
}
let auth: ReturnType<typeof useAuth>;
function Consumer() {
  auth = useAuth();
  return <><output>{auth.user?.username || 'anonymous'}:{auth.roleCatalog?.roles[0]?.label || 'no catalog'}</output>
    <input aria-label="Draft" defaultValue="keep me" /><output aria-label="catalog error">{auth.roleCatalogError}</output></>;
}
beforeEach(async () => {
  localStorage.clear();
  await i18n.changeLanguage('en');
  vi.mocked(apiRequest).mockReset();
  oidcRefresh.tryRefresh.mockReset().mockResolvedValue('jwt-2');
});

describe('permission refresh request ownership', () => {
  const owner: AuthUser = { username: 'alice', roles: [], permissions: { catalog_edit: true } };
  async function setup() {
    localStorage.setItem('authToken', 'session');
    vi.mocked(apiRequest).mockImplementation(async (path) => path === '/auth/me' ? owner : catalog);
    render(<AuthProvider><Consumer /></AuthProvider>);
    await screen.findByText('alice:Server role');
  }

  it.each(['success', 'error', 'unauthorized'] as const)('ignores an older %s after newer permissions arrive', async (outcome) => {
    await setup();
    const older = deferred<AuthUser>();
    const newer = deferred<AuthUser>();
    vi.mocked(apiRequest).mockReturnValueOnce(older.promise).mockReturnValueOnce(newer.promise);
    let first!: Promise<void>;
    let second!: Promise<void>;
    act(() => { first = auth.refreshUser(); second = auth.refreshUser(); });
    await act(async () => { newer.resolve({ ...owner, permissions: { catalog_edit: false, users_manage: true } }); await second; });
    await act(async () => {
      if (outcome === 'success') older.resolve(owner);
      else older.reject(new Error(outcome === 'unauthorized' ? '401 unauthorized' : 'Offline'));
      await first;
    });
    expect(auth.user?.permissions).toEqual({ catalog_edit: false, users_manage: true });
    expect(auth.permissionsError).toBeNull();
    expect(auth.token).toBe('session');
  });

  it('keeps loading owned by the newest request while an older request finishes', async () => {
    await setup();
    const older = deferred<AuthUser>();
    const newer = deferred<AuthUser>();
    vi.mocked(apiRequest).mockReturnValueOnce(older.promise).mockReturnValueOnce(newer.promise);
    let first!: Promise<void>;
    let second!: Promise<void>;
    act(() => { first = auth.refreshUser(); second = auth.refreshUser(); });
    await act(async () => { older.resolve(owner); await first; });
    expect(auth.permissionsLoading).toBe(true);
    await act(async () => { newer.resolve({ ...owner, permissions: {} }); await second; });
    expect(auth.permissionsLoading).toBe(false);
  });

  it.each(['success', 'error'] as const)('ignores an old-session %s while a new session refresh is pending', async (outcome) => {
    await setup();
    const older = deferred<AuthUser>();
    const newer = deferred<AuthUser>();
    vi.mocked(apiRequest).mockImplementation(async (path) => {
      if (path === '/auth/login') return { token: 'bob-session', user: { username: 'bob', roles: [], permissions: { users_manage: true } } };
      if (path === '/auth/me') return localStorage.getItem('authToken') === 'session' ? older.promise : newer.promise;
      return catalog;
    });
    let first!: Promise<void>;
    let second!: Promise<void>;
    act(() => { first = auth.refreshUser(); });
    await act(() => auth.login('bob', 'secret'));
    act(() => { second = auth.refreshUser(); });
    await act(async () => { if (outcome === 'success') older.resolve(owner); else older.reject(new Error('401 unauthorized')); await first; });
    expect(auth.user?.username).toBe('bob');
    expect(auth.user?.permissions).toEqual({ users_manage: true });
    expect(auth.permissionsLoading).toBe(true);
    await act(async () => { newer.resolve({ username: 'bob', roles: [], permissions: {} }); await second; });
    expect(auth.permissionsLoading).toBe(false);
  });
});
afterEach(cleanup);

describe('AuthProvider server metadata lifecycle', () => {
  it('loads once per session, uses locale, and keeps an editing draft on failed retry', async () => {
    localStorage.setItem('authToken', 'session');
    vi.mocked(apiRequest).mockImplementation(async (path) => path === '/auth/me'
      ? { username: 'alice', roles: ['UNKNOWN'], permissions: { catalog_view: true } } : catalog);
    render(<AuthProvider><Consumer /></AuthProvider>);
    await screen.findByText('alice:Server role');
    expect(apiRequest).toHaveBeenCalledWith('/auth/role-catalog', { headers: { 'Accept-Language': 'en' } });
    expect(vi.mocked(apiRequest).mock.calls.filter(([path]) => path === '/auth/role-catalog')).toHaveLength(1);
    vi.mocked(apiRequest).mockRejectedValueOnce(new Error('Offline'));
    await act(() => auth.reloadRoleCatalog());
    expect(screen.getByLabelText('catalog error')).toHaveTextContent('Offline');
    expect(screen.getByLabelText('Draft')).toHaveValue('keep me');
    expect(auth.roleCatalog).toBeNull();
  });
  it('invalidates catalog immediately on locale changes and ignores the late previous locale', async () => {
    localStorage.setItem('authToken', 'session');
    const oldCatalog = deferred<RoleCatalog>();
    const newCatalog = deferred<RoleCatalog>();
    vi.mocked(apiRequest).mockImplementation(async (path, options) => path === '/auth/me'
      ? { username: 'alice', roles: [] }
      : (options?.headers as Record<string, string>)['Accept-Language'] === 'ru' ? newCatalog.promise : oldCatalog.promise);
    render(<AuthProvider><Consumer /></AuthProvider>);
    await waitFor(() => expect(apiRequest).toHaveBeenCalledWith('/auth/role-catalog', { headers: { 'Accept-Language': 'en' } }));
    await act(() => i18n.changeLanguage('ru'));
    await act(async () => { newCatalog.resolve({ ...catalog, roles: [{ ...catalog.roles[0]!, label: 'Russian label' }, catalog.roles[1]!] }); });
    expect(screen.getByText('alice:Russian label')).toBeInTheDocument();
    await act(async () => { oldCatalog.resolve(catalog); });
    expect(screen.getByText('alice:Russian label')).toBeInTheDocument();
  });
  it('does not apply previous actor catalog responses after login and logout', async () => {
    localStorage.setItem('authToken', 'alice-session');
    const previous = deferred<RoleCatalog>();
    vi.mocked(apiRequest).mockImplementation(async (path) => {
      // Dual-mode: после logout проба /auth/me должна видеть «нет сессии»
      if (path === '/auth/me') {
        if (!localStorage.getItem('authToken')) throw new Error('401-Unauthorized: user is not authorized');
        return { username: 'alice', roles: [] };
      }
      if (path === '/auth/login') return { token: 'bob-session', user: { username: 'bob', roles: [] } };
      if (path === '/auth/logout') return null;
      return localStorage.getItem('authToken') === 'alice-session' ? previous.promise : catalog;
    });
    render(<AuthProvider><Consumer /></AuthProvider>);
    await waitFor(() => expect(apiRequest).toHaveBeenCalledWith('/auth/role-catalog', expect.anything()));
    await act(() => auth.login('bob', 'secret'));
    await screen.findByText('bob:Server role');
    await act(async () => { previous.resolve({ ...catalog, roles: [{ ...catalog.roles[0]!, label: 'Old actor' }, catalog.roles[1]!] }); });
    expect(screen.getByText('bob:Server role')).toBeInTheDocument();
    await act(() => auth.logout());
    expect(screen.getByText('anonymous:no catalog')).toBeInTheDocument();
    expect(localStorage.getItem('authToken')).toBeNull();
  });
  it('rejects malformed catalogs and clears metadata on unauthorized events', async () => {
    localStorage.setItem('authToken', 'session');
    vi.mocked(apiRequest).mockImplementation(async (path) => path === '/auth/me' ? { username: 'alice', roles: [] } : { roles: [] });
    render(<AuthProvider><Consumer /></AuthProvider>);
    await waitFor(() => expect(auth.roleCatalogError).toBeTruthy());
    expect(auth.roleCatalog).toBeNull();
    act(() => window.dispatchEvent(new Event(UNAUTHORIZED_EVENT)));
    expect(auth.user).toBeNull();
    expect(auth.roleCatalogError).toBeNull();
  });
  it('ignores late me and catalog responses after logout', async () => {
    localStorage.setItem('authToken', 'session');
    const pendingMe = deferred<{ username: string; roles: string[] }>();
    vi.mocked(apiRequest).mockImplementation(async (path) => {
      // Dual-mode: проба /auth/me без сессии должна получать 401
      if (path === '/auth/me') {
        if (!localStorage.getItem('authToken')) throw new Error('401-Unauthorized: user is not authorized');
        return pendingMe.promise;
      }
      return null;
    });
    const first = render(<AuthProvider><Consumer /></AuthProvider>);
    await act(() => auth.logout());
    await act(async () => { pendingMe.resolve({ username: 'old', roles: ['ADMIN'] }); });
    expect(auth.user).toBeNull();
    first.unmount();
    localStorage.setItem('authToken', 'next-session');
    const pendingCatalog = deferred<RoleCatalog>();
    vi.mocked(apiRequest).mockImplementation(async (path) => {
      if (path === '/auth/me') {
        if (!localStorage.getItem('authToken')) throw new Error('401-Unauthorized: user is not authorized');
        return { username: 'next', roles: [] };
      }
      return path === '/auth/role-catalog' ? pendingCatalog.promise : null;
    });
    render(<AuthProvider><Consumer /></AuthProvider>);
    await waitFor(() => expect(auth.roleCatalogLoading).toBe(true));
    await act(() => auth.logout());
    await act(async () => { pendingCatalog.resolve(catalog); });
    expect(auth.roleCatalog).toBeNull();
    expect(auth.user).toBeNull();
  });

});

describe('oidc proactive refresh and proxy sessions', () => {
  it('proactive refresh goes through the shared single-flight and applies the new token', async () => {
    localStorage.setItem('authToken', 'jwt-1');
    localStorage.setItem('oidc.tokens', JSON.stringify({
      access_token: 'jwt-1', refresh_token: 'rt1', id_token: null,
      // окно refresh наступает через ~60 c (TTL 120 c − упреждение 60 c)
      expires_at: Date.now() + 120_000,
      issuer: 'http://kc.local/realms/hg', clientId: 'hgsdlc-frontend',
    }));
    vi.mocked(apiRequest).mockImplementation(async (path) => path === '/auth/me'
      ? { username: 'sso-user', roles: [], permissions: {} }
      : catalog);
    vi.useFakeTimers();
    try {
      render(<AuthProvider><Consumer /></AuthProvider>);
      // Проба /auth/me и каталог — микрозадачи, таймер ещё далеко
      await act(async () => { await Promise.resolve(); });
      expect(screen.getByText('sso-user:Server role')).toBeInTheDocument();
      expect(oidcRefresh.tryRefresh).not.toHaveBeenCalled();

      await act(async () => { await vi.advanceTimersByTimeAsync(60_000); });

      expect(oidcRefresh.tryRefresh).toHaveBeenCalledTimes(1);
      expect(auth.token).toBe('jwt-2');
    } finally {
      vi.useRealTimers();
    }
  });

  it('loads the role catalog for a proxy-authenticated session without a local token', async () => {
    // Dual-mode: /auth/me отвечает 200 без локального токена (аутентифицирующий
    // прокси) — пользователь вошёл, каталог ролей должен загрузиться
    vi.mocked(apiRequest).mockImplementation(async (path) => path === '/auth/me'
      ? { username: 'proxy-user', roles: [], permissions: { catalog_view: true } }
      : catalog);
    render(<AuthProvider><Consumer /></AuthProvider>);
    await screen.findByText('proxy-user:Server role');
    expect(apiRequest).toHaveBeenCalledWith('/auth/role-catalog', { headers: { 'Accept-Language': 'en' } });
    expect(auth.token).toBeNull();
    expect(auth.user?.username).toBe('proxy-user');
  });
});
