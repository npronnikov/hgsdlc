import { RunEventSessionContext } from './RunEventSessionContext';
import { createContext, useCallback, useContext, useEffect, useMemo, useRef, useState, type ReactNode } from 'react';
import { useTranslation } from 'react-i18next';
import { apiRequest, UNAUTHORIZED_EVENT } from '@shared/api/request';
import {
  clearOidcSession,
  getOidcConfig,
  getTokenExpiry,
  handleOidcCallback,
  isOidcCallback,
  isOidcSession,
  logoutOidc,
  tryRefreshOidcSession,
  OIDC_REFRESH_BEFORE_MS,
} from './oidc';
import { isRoleCatalog, type AuthUser, type RoleCatalog } from './types';
export type { AuthUser, Role, RoleCatalog, RoleDescriptor, PermissionKey } from './types';

interface LoginResponse { token: string; user: AuthUser }

/** Режим входа поверх локальной формы: OIDC single sign-on (Keycloak + PKCE). */
interface OidcUiState { enabled: boolean; loading: boolean }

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
  /** OIDC-режим экрана входа: enabled из /api/auth/config, loading пока конфиг едет. */
  oidc: OidcUiState;
  /** Куда вернуть пользователя после обмена кода (исходный маршрут из state). */
  oidcReturnPath: string | null;
  /** Ошибка обмена authorization-code — показывает /login/callback. */
  oidcCallbackError: string | null;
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
  const [oidc, setOidc] = useState<OidcUiState>({ enabled: false, loading: true });
  const [oidcReturnPath, setOidcReturnPath] = useState<string | null>(null);
  const [oidcCallbackError, setOidcCallbackError] = useState<string | null>(null);
  const [catalogState, setCatalogState] = useState<{ key: string; data: RoleCatalog | null; loading: boolean; error: string | null }>({ key: '', data: null, loading: false, error: null });
  const sessionRevision = useRef(0);
  const permissionsRevision = useRef(0);
  const catalogRevision = useRef(0);
  // Обмен authorization-code одноразовый: монтирование/перемонтирование провайдера
  // не должно дёргать handleOidcCallback повторно (код уже израсходован).
  const oidcCallbackHandled = useRef(false);
  // Ключ сессии — пользователь и локаль, без токена: токен ротируется каждые
  // ~4 минуты в SSO (и может отсутствовать вовсе в proxy/BFF-режиме, когда
  // /auth/me аутентифицируется прокси) — каталог ролей не должен ни
  // перезагружаться на каждую ротацию, ни оставаться незагруженным без токена.
  const sessionKey = user ? `${user.id ?? user.username}:${locale}` : '';
  const currentSessionKey = useRef(sessionKey);
  currentSessionKey.current = sessionKey;

  const clearSession = useCallback(() => {
    sessionRevision.current += 1;
    catalogRevision.current += 1;
    currentSessionKey.current = '';
    localStorage.removeItem(TOKEN_KEY);
    // OIDC-запись сессии умирает вместе с локальной: иначе останется refresh_token,
    // из-за которого transport начнёт refresh на ровном месте.
    clearOidcSession();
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
    // Возврат с Keycloak: URL несёт code+state (см. oidc.ts, откуда угодно —
    // маршрутизация тут ни при чём). Обмениваем код на токены, пишем в token-state —
    // дальше этот же эффект на новой итерации поднимает /auth/me как обычно.
    if (isOidcCallback() && !oidcCallbackHandled.current) {
      oidcCallbackHandled.current = true;
      setLoading(true);
      void handleOidcCallback().then((result) => {
        if (!active || revision !== sessionRevision.current) {
          // Сессия сменилась, пока летел обмен: токены никому не нужны — чистим.
          clearOidcSession();
          return;
        }
        setOidcReturnPath(result.returnTo);
        setToken(result.accessToken);
      }).catch((error: unknown) => {
        if (!active || revision !== sessionRevision.current) return;
        clearSession();
        setOidcCallbackError(error instanceof Error ? error.message : 'OIDC sign-in failed');
        setLoading(false);
      });
      return () => { active = false; };
    }
    if (user) { setLoading(false); return; }
    // Dual-mode: даже без локального токена пробуем /auth/me — за аутентифицирующим
    // прокси/BFF запрос пойдёт через него, и прокси добавит свой Authorization.
    // Если ответ 200 — пользователь аутентифицирован прокси, показываем приложение.
    // Если 401 — обычный флоу (local форма или OIDC PKCE через /api/auth/config).
    void apiRequest<AuthUser>('/auth/me').then((me) => {
      if (active && revision === sessionRevision.current) setUser(me);
    }).catch(() => {
      if (active && revision === sessionRevision.current) clearSession();
    }).finally(() => { if (active) setLoading(false); });
    return () => { active = false; };
  }, [token, user, clearSession]);

  // Конфиг OIDC нужен только экрану входа: спрашиваем, когда сессии нет
  // (включая возврат на /login после logout). Кэшируется в oidc.ts.
  useEffect(() => {
    let active = true;
    if (token || isOidcCallback()) return;
    void getOidcConfig().then((config) => {
      if (active) setOidc({ enabled: Boolean(config?.enabled), loading: false });
    });
    return () => { active = false; };
  }, [token]);

  // OIDC: упреждающий refresh за 60 c до exp — чтобы UI не ловил 401-вспышки.
  // Если окно уже наступило (delay<=0), обновляемся сразу. Единый single-flight
  // с transport-слоем (tryRefreshOidcSession): прямой вызов refresh гнал бы
  // второй параллельный refresh_token-грант при 401 (ротация Keycloak →
  // проигравший получает invalid_grant → внезапный логаут).
  useEffect(() => {
    if (!token || !user || !isOidcSession()) return;
    const expiry = getTokenExpiry();
    if (!expiry) return;
    const delay = Math.max(expiry - OIDC_REFRESH_BEFORE_MS - Date.now(), 0);
    const timer = setTimeout(() => {
      void tryRefreshOidcSession().then((accessToken) => {
        if (accessToken) { setToken(accessToken); } else { clearSession(); }
      });
    }, delay);
    return () => clearTimeout(timer);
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
    // Локальный логин замещает любую OIDC-сессию (взаимоисключающие режимы).
    clearOidcSession();
    localStorage.setItem(TOKEN_KEY, response.token);
    setToken(response.token);
    setUser(response.user);
    setLoading(false);
    setPermissionsLoading(false);
    setPermissionsError(null);
  }, []);

  const logout = useCallback(async () => {
    if (isOidcSession()) {
      // OIDC: серверной сессии у backend нет (stateless JWT) — уходим на
      // end_session Keycloak. Сначала logoutOidc: он читает id_token/issuer из
      // хранилища (их несёт id_token_hint), затем сам чистит локальную сессию.
      try { await logoutOidc(); } catch { /* Redirect уже назначен. */ }
      clearSession();
      return;
    }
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
    oidc, oidcReturnPath, oidcCallbackError,
  }), [user, token, loading, login, logout, refreshUser, permissionsLoading, permissionsError, catalogState, sessionKey, reloadRoleCatalog, oidc, oidcReturnPath, oidcCallbackError]);
  const runEventSession = user ? `${user.id ?? user.username}:${sessionRevision.current}` : null;
  return (
    <AuthContext.Provider value={value}>
      <RunEventSessionContext.Provider value={runEventSession}>{children}</RunEventSessionContext.Provider>
    </AuthContext.Provider>
  );
}

export function useAuth(): AuthContextValue {
  const context = useContext(AuthContext);
  if (!context) throw new Error('useAuth must be used within AuthProvider');
  return context;
}
