import { createContext, useCallback, useContext, useEffect, useMemo, useRef, useState, type ReactNode } from 'react';
import { useTranslation } from 'react-i18next';
import { apiRequest, UNAUTHORIZED_EVENT } from '@shared/api/request';
import { isRoleCatalog, type AuthUser, type RoleCatalog } from './types';
export type { AuthUser, Role, RoleCatalog, RoleDescriptor, PermissionKey } from './types';

interface LoginResponse { token: string; user: AuthUser }
interface AuthContextValue {
  user: AuthUser | null;
  token: string | null;
  loading: boolean;
  login: (username: string, password: string) => Promise<void>;
  logout: () => Promise<void>;
  refreshUser: () => Promise<void>;
  permissionsLoading: boolean;
  permissionsError: string | null;
  roleCatalog: RoleCatalog | null;
  roleCatalogLoading: boolean;
  roleCatalogError: string | null;
  reloadRoleCatalog: () => Promise<void>;
}
const AuthContext = createContext<AuthContextValue | null>(null);
const TOKEN_KEY = 'authToken';

export function AuthProvider({ children }: { children: ReactNode }) {
  const { i18n, t } = useTranslation();
  const locale = i18n.language || 'en';
  const [user, setUser] = useState<AuthUser | null>(null);
  const [token, setToken] = useState<string | null>(() => localStorage.getItem(TOKEN_KEY));
  const [loading, setLoading] = useState(true);
  const [permissionsLoading, setPermissionsLoading] = useState(false);
  const [permissionsError, setPermissionsError] = useState<string | null>(null);
  const [catalogState, setCatalogState] = useState<{ key: string; data: RoleCatalog | null; loading: boolean; error: string | null }>({ key: '', data: null, loading: false, error: null });
  const sessionRevision = useRef(0);
  const permissionsRevision = useRef(0);
  const catalogRevision = useRef(0);
  const sessionKey = token && user ? `${token}:${user.username}:${locale}` : '';
  const currentSessionKey = useRef(sessionKey);
  currentSessionKey.current = sessionKey;

  const clearSession = useCallback(() => {
    sessionRevision.current += 1;
    catalogRevision.current += 1;
    currentSessionKey.current = '';
    localStorage.removeItem(TOKEN_KEY);
    setToken(null);
    setUser(null);
    setPermissionsLoading(false);
    setPermissionsError(null);
    setCatalogState({ key: '', data: null, loading: false, error: null });
  }, []);

  const refreshUser = useCallback(async () => {
    const revision = sessionRevision.current;
    const requestRevision = ++permissionsRevision.current;
    const ownsRequest = () => revision === sessionRevision.current && requestRevision === permissionsRevision.current;
    setPermissionsLoading(true);
    setPermissionsError(null);
    try {
      const me = await apiRequest<AuthUser>('/auth/me');
      if (ownsRequest()) setUser(me);
    } catch (error) {
      if (!ownsRequest()) return;
      if ((error as Error).message.startsWith('401') || (error as { status?: number }).status === 401) clearSession();
      else {
        setUser((existing) => existing ? { ...existing, permissions: {} } : null);
        setPermissionsError((error as Error).message || 'Authorization refresh failed');
      }
    } finally {
      if (ownsRequest()) setPermissionsLoading(false);
    }
  }, [clearSession]);

  useEffect(() => {
    let active = true;
    const revision = sessionRevision.current;
    if (!token || user) { setLoading(false); return; }
    void apiRequest<AuthUser>('/auth/me').then((me) => {
      if (active && revision === sessionRevision.current) setUser(me);
    }).catch(() => {
      if (active && revision === sessionRevision.current) clearSession();
    }).finally(() => { if (active) setLoading(false); });
    return () => { active = false; };
  }, [token, user, clearSession]);

  useEffect(() => {
    window.addEventListener(UNAUTHORIZED_EVENT, clearSession);
    return () => window.removeEventListener(UNAUTHORIZED_EVENT, clearSession);
  }, [clearSession]);

  const reloadRoleCatalog = useCallback(async () => {
    const key = sessionKey;
    const revision = ++catalogRevision.current;
    if (!key) return;
    setCatalogState({ key, data: null, loading: true, error: null });
    try {
      const data = await apiRequest<unknown>('/auth/role-catalog', { headers: { 'Accept-Language': locale } });
      if (revision !== catalogRevision.current || key !== currentSessionKey.current) return;
      if (!isRoleCatalog(data)) throw new Error(t('auth.roleCatalogInvalid'));
      setCatalogState({ key, data, loading: false, error: null });
    } catch (error) {
      if (revision !== catalogRevision.current || key !== currentSessionKey.current) return;
      if ((error as Error).message.startsWith('401') || (error as { status?: number }).status === 401) { clearSession(); return; }
      setCatalogState({ key, data: null, loading: false, error: (error as Error).message || t('auth.roleCatalogError') });
    }
  }, [sessionKey, locale, clearSession, t]);

  useEffect(() => {
    void reloadRoleCatalog();
    return () => { catalogRevision.current += 1; };
  }, [reloadRoleCatalog]);

  const login = useCallback(async (username: string, password: string) => {
    const revision = ++sessionRevision.current;
    catalogRevision.current += 1;
    currentSessionKey.current = '';
    const response = await apiRequest<LoginResponse>('/auth/login', { method: 'POST', body: { username, password } });
    if (revision !== sessionRevision.current) return;
    localStorage.setItem(TOKEN_KEY, response.token);
    setToken(response.token);
    setUser(response.user);
    setLoading(false);
    setPermissionsLoading(false);
    setPermissionsError(null);
  }, []);

  const logout = useCallback(async () => {
    const request = apiRequest('/auth/logout', { method: 'POST' });
    clearSession();
    try { await request; } catch { /* Local logout remains effective. */ }
  }, [clearSession]);

  const value = useMemo<AuthContextValue>(() => ({
    user, token, loading, login, logout, refreshUser, permissionsLoading, permissionsError,
    roleCatalog: catalogState.key === sessionKey ? catalogState.data : null,
    roleCatalogLoading: Boolean(sessionKey) && (catalogState.key !== sessionKey || catalogState.loading),
    roleCatalogError: catalogState.key === sessionKey ? catalogState.error : null,
    reloadRoleCatalog,
  }), [user, token, loading, login, logout, refreshUser, permissionsLoading, permissionsError, catalogState, sessionKey, reloadRoleCatalog]);
  return <AuthContext.Provider value={value}>{children}</AuthContext.Provider>;
}

export function useAuth(): AuthContextValue {
  const context = useContext(AuthContext);
  if (!context) throw new Error('useAuth must be used within AuthProvider');
  return context;
}
