/**
 * OIDC-аутентификация (Authorization Code + PKCE S256) без внешних зависимостей —
 * только Web Crypto API. Провайдер — Keycloak (endpoint-схема
 * `${issuer}/protocol/openid-connect/{auth|token|logout}`).
 *
 * Поток:
 *   1. beginOidcLogin(): GET /api/auth/config → redirect на Keycloak с
 *      code_challenge (S256) и state; verifier+state живут в sessionStorage.
 *   2. Keycloak возвращает на `${origin}${pathname}#/login/callback?code=…&state=…`
 *      (HashRouter: маршрут — во фрагменте; параметры могут прийти и в search —
 *      Keycloak вставляет query ПЕРЕД фрагментом, старые версии — после).
 *   3. handleOidcCallback(): проверка state → обмен code+verifier на токены →
 *      сохранение в localStorage.
 *
 * Хранение: access_token пишется и в localStorage['authToken'] (его читает
 * shared/api/request.ts для Bearer), полный набор (refresh/id/expires_at/issuer) —
 * в localStorage['oidc.tokens']. Модуль НЕ импортирует shared/api/request.ts,
 * чтобы не создать import-cycle (eslint import/no-cycle): конфиг грузится сырым
 * fetch с тем же относительным './api'-префиксом и разворотом конверта.
 */

/** Тот же ключ, что TOKEN_KEY в shared/api/request.ts (см. комментарий выше). */
const AUTH_TOKEN_KEY = 'authToken';
/** Относительный API-префикс — дубль API_PREFIX из request.ts (без импорта ради отсутствия цикла). */
const API_PREFIX = './api';
const OIDC_TOKENS_KEY = 'oidc.tokens';
const OIDC_AUTH_REQUEST_KEY = 'oidc.auth.request';
/** Кэш /api/auth/config на жизнь вкладки (sessionStorage), чтобы не дёргать
 *  public-эндпоинт на каждом монтировании экрана входа. */
const OIDC_CONFIG_KEY = 'oidc.config';

/** Scope авторизации (openid + профиль для отображения имени). */
const AUTH_SCOPE = 'openid profile';
/** За сколько до expires_at запускать упреждающий refresh (мс). */
export const OIDC_REFRESH_BEFORE_MS = 60_000;
const DEFAULT_EXPIRES_IN_SECONDS = 300;

/** Параметры, которые Keycloak добавляет к callback-URL — вычищаем из адреса. */
const CALLBACK_QUERY_KEYS = ['code', 'state', 'error', 'error_description', 'session_state', 'iss'] as const;

export interface OidcProviderConfig {
  /** База issuer без хвостового '/': https://keycloakhost/realms/<realm>. */
  issuer: string;
  enabled: boolean;
  clientId: string;
}

/** Сохраняемая OIDC-сессия (localStorage['oidc.tokens']). */
export interface OidcTokens {
  access_token: string;
  refresh_token: string | null;
  id_token: string | null;
  /** Epoch-ms истечения access_token (now + expires_in * 1000). */
  expires_at: number;
  issuer: string;
  clientId: string;
}

export interface OidcCallbackResult {
  accessToken: string;
  /** Маршрут возврата из state (уже провалидирован, ведёт только внутрь приложения). */
  returnTo: string;
}

/** PKCE-запрос в полёте (sessionStorage): связка state ↔ verifier. */
interface OidcAuthRequest {
  state: string;
  verifier: string;
  issuer: string;
  clientId: string;
  redirectUri: string;
}

interface OidcTokenSet {
  accessToken: string;
  refreshToken: string | null;
  idToken: string | null;
  expiresIn: number | null;
}

export class OidcError extends Error {
  readonly code?: string;

  constructor(message: string, code?: string) {
    super(message);
    this.name = 'OidcError';
    this.code = code;
  }
}

// ---------------------------------------------------------------------------
// base64url / PKCE-примитивы (Web Crypto API)
// ---------------------------------------------------------------------------

/** Байты → base64url: base64 с заменой +/→-_ и без набивки '=' (RFC 7636 §4.2). */
function bytesToBase64Url(bytes: Uint8Array): string {
  let binary = '';
  for (const byte of bytes) binary += String.fromCharCode(byte);
  return btoa(binary).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/g, '');
}

function randomBytesBase64Url(byteLength: number): string {
  const bytes = new Uint8Array(byteLength);
  crypto.getRandomValues(bytes);
  return bytesToBase64Url(bytes);
}

/** code_verifier: 64 случайных байта → base64url (86 символов, в лимите RFC 43–128). */
export function generateCodeVerifier(): string {
  return randomBytesBase64Url(64);
}

/** code_challenge: base64url(SHA-256(verifier)) — метод S256. */
export async function generateCodeChallenge(verifier: string): Promise<string> {
  if (!crypto.subtle) {
    throw new OidcError('Web Crypto (crypto.subtle) is unavailable: PKCE requires a secure context (https / localhost)');
  }
  const digest = await crypto.subtle.digest('SHA-256', new TextEncoder().encode(verifier));
  return bytesToBase64Url(new Uint8Array(digest));
}

function generateStateValue(): string {
  return randomBytesBase64Url(32);
}

// ---------------------------------------------------------------------------
// Конфиг провайдера: GET /api/auth/config
// ---------------------------------------------------------------------------

let configFlight: Promise<OidcProviderConfig | null> | null = null;

function readCachedConfig(): OidcProviderConfig | null {
  try {
    const raw = sessionStorage.getItem(OIDC_CONFIG_KEY);
    if (!raw) return null;
    const parsed = JSON.parse(raw) as Partial<OidcProviderConfig> | null;
    if (!parsed || typeof parsed.issuer !== 'string' || typeof parsed.enabled !== 'boolean' || typeof parsed.clientId !== 'string') return null;
    return { issuer: parsed.issuer, enabled: parsed.enabled, clientId: parsed.clientId };
  } catch {
    return null;
  }
}

function normalizeIssuer(issuer: string): string {
  return issuer.replace(/\/+$/g, '');
}

/**
 * Разворачивает конфиг из ответа /api/auth/config: `{ enabled, issuer, clientId }`
 * (конверт {status:'ok',data} уже развёрнут getOidcConfig). Источник истины —
 * сервер: он же определяет режим (OIDC включён ⟺ настроен jwk-set-uri).
 */
function parseOidcConfig(payload: unknown): OidcProviderConfig | null {
  if (!payload || typeof payload !== 'object') return null;
  const { enabled, issuer, clientId } = payload as { enabled?: unknown; issuer?: unknown; clientId?: unknown };
  if (typeof enabled !== 'boolean' || !enabled) return null;
  if (typeof issuer !== 'string' || issuer.trim() === '') return null;
  if (typeof clientId !== 'string' || clientId.trim() === '') return null;
  return { issuer: normalizeIssuer(issuer.trim()), enabled, clientId: clientId.trim() };
}

/**
 * GET /api/auth/config (public). Никогда не бросает: недоступный/чужой
 * ответ → null → вызывающие деградируют на локальную форму логина.
 */
export function getOidcConfig(): Promise<OidcProviderConfig | null> {
  const cached = readCachedConfig();
  if (cached) return Promise.resolve(cached);
  if (configFlight) return configFlight;
  configFlight = (async () => {
    try {
      const response = await fetch(`${API_PREFIX}/auth/config`, { headers: { Accept: 'application/json' } });
      if (!response.ok) return null;
      const payload = (await response.json()) as { status?: string; data?: unknown } | null;
      const data = payload?.status === 'ok' && payload.data !== undefined ? payload.data : payload;
      const config = parseOidcConfig(data);
      if (config) sessionStorage.setItem(OIDC_CONFIG_KEY, JSON.stringify(config));
      return config;
    } catch {
      return null;
    } finally {
      configFlight = null;
    }
  })();
  return configFlight;
}

// ---------------------------------------------------------------------------
// Хранилище
// ---------------------------------------------------------------------------

function readAuthRequest(): OidcAuthRequest | null {
  try {
    const raw = sessionStorage.getItem(OIDC_AUTH_REQUEST_KEY);
    if (!raw) return null;
    const parsed = JSON.parse(raw) as Partial<OidcAuthRequest> | null;
    if (!parsed || typeof parsed.state !== 'string' || typeof parsed.verifier !== 'string'
      || typeof parsed.issuer !== 'string' || typeof parsed.clientId !== 'string' || typeof parsed.redirectUri !== 'string') return null;
    return { state: parsed.state, verifier: parsed.verifier, issuer: parsed.issuer, clientId: parsed.clientId, redirectUri: parsed.redirectUri };
  } catch {
    return null;
  }
}

function writeAuthRequest(request: OidcAuthRequest): void {
  sessionStorage.setItem(OIDC_AUTH_REQUEST_KEY, JSON.stringify(request));
}

function clearAuthRequest(): void {
  sessionStorage.removeItem(OIDC_AUTH_REQUEST_KEY);
}

function readTokens(): OidcTokens | null {
  try {
    const raw = localStorage.getItem(OIDC_TOKENS_KEY);
    if (!raw) return null;
    const parsed = JSON.parse(raw) as Partial<OidcTokens> | null;
    if (!parsed || typeof parsed.access_token !== 'string' || parsed.access_token === ''
      || typeof parsed.expires_at !== 'number' || typeof parsed.issuer !== 'string'
      || typeof parsed.clientId !== 'string') return null;
    return {
      access_token: parsed.access_token,
      refresh_token: typeof parsed.refresh_token === 'string' ? parsed.refresh_token : null,
      id_token: typeof parsed.id_token === 'string' ? parsed.id_token : null,
      expires_at: parsed.expires_at,
      issuer: parsed.issuer,
      clientId: parsed.clientId,
    };
  } catch {
    return null;
  }
}

function persistTokens(issuer: string, clientId: string, set: OidcTokenSet, previous: OidcTokens | null): OidcTokens {
  const tokens: OidcTokens = {
    access_token: set.accessToken,
    // Keycloak ротирует refresh_token: старый живёт только если новый не выдали.
    refresh_token: set.refreshToken ?? previous?.refresh_token ?? null,
    id_token: set.idToken ?? previous?.id_token ?? null,
    expires_at: Date.now() + (set.expiresIn ?? DEFAULT_EXPIRES_IN_SECONDS) * 1000,
    issuer,
    clientId,
  };
  localStorage.setItem(OIDC_TOKENS_KEY, JSON.stringify(tokens));
  // Тот же слот, что у локальной сессии: request.ts вешает Bearer из него.
  localStorage.setItem(AUTH_TOKEN_KEY, tokens.access_token);
  return tokens;
}

/** true, если в localStorage лежит OIDC-сессия (не локальный authToken). */
export function isOidcSession(): boolean {
  return readTokens() !== null;
}

export function getAccessToken(): string | null {
  return readTokens()?.access_token ?? null;
}

export function getTokenExpiry(): number | null {
  return readTokens()?.expires_at ?? null;
}

/** Полная зачистка локальной OIDC-сессии (обе записи, включая authToken). */
export function clearOidcSession(): void {
  localStorage.removeItem(OIDC_TOKENS_KEY);
  localStorage.removeItem(AUTH_TOKEN_KEY);
}

// ---------------------------------------------------------------------------
// URL-утилиты
// ---------------------------------------------------------------------------

/** База приложения: origin + текущий document-pathname. Инвариантна к HashRouter
 *  (маршрут живёт во фрагменте) и к деплою под префиксом reverse-proxy. */
function appBase(): string {
  return `${window.location.origin}${window.location.pathname}`;
}

function buildRedirectUri(): string {
  return `${appBase()}#/login/callback`;
}

/** Маршрут только внутри приложения: начинается с '/' и не '//', '/\\' (open-redirect guard). */
function sanitizeReturnPath(value: unknown): string | null {
  if (typeof value !== 'string') return null;
  const path = value.trim();
  if (!path.startsWith('/') || path.startsWith('//') || path.startsWith('/\\')) return null;
  return path;
}

/** Исходный маршрут для возврата после логина (из location.hash), по умолчанию /overview. */
function currentAppRoute(): string {
  const hash = window.location.hash;
  if (!hash.startsWith('#/')) return '/overview';
  return sanitizeReturnPath(hash.slice(1)) ?? '/overview';
}

interface CallbackParams {
  code: string | null;
  state: string | null;
  error: string | null;
  errorDescription: string | null;
}

/**
 * Параметры ответа Keycloak. Keycloak (и OIDC-спека) вставляет query ПЕРЕД
 * фрагментом (?code=…#/login/callback), но наивные IdP/прокси дописывают
 * '?code=…' прямо в конец redirect_uri — тогда параметры оказываются внутри
 * фрагмента (#/login/callback?code=…). Читаем оба места, search приоритетнее.
 */
function readCallbackParams(): CallbackParams {
  const search = new URLSearchParams(window.location.search);
  const hash = window.location.hash;
  const hashQueryIndex = hash.indexOf('?');
  const hashParams = hashQueryIndex === -1 ? new URLSearchParams() : new URLSearchParams(hash.slice(hashQueryIndex + 1));
  const pick = (key: string): string | null => search.get(key) ?? hashParams.get(key);
  const error = pick('error');
  const errorDescription = pick('error_description');
  return {
    code: pick('code'),
    state: pick('state'),
    error,
    errorDescription: error ? errorDescription : null,
  };
}

/** true, если текущий URL — ответ провайдера авторизации (код или ошибка + state). */
export function isOidcCallback(): boolean {
  if (typeof window === 'undefined') return false;
  const { code, state, error } = readCallbackParams();
  return Boolean((code || error) && state);
}

/** Вычищает code/state/error из адреса (history.replaceState), чтобы код не
 *  утекал в share-ссылки, историю и повторные рендеры. */
function stripCallbackParamsFromUrl(): void {
  try {
    const url = new URL(window.location.href);
    let changed = false;
    for (const key of CALLBACK_QUERY_KEYS) {
      if (url.searchParams.has(key)) {
        url.searchParams.delete(key);
        changed = true;
      }
    }
    const hash = url.hash;
    const queryIndex = hash.indexOf('?');
    if (queryIndex !== -1) {
      const hashParams = new URLSearchParams(hash.slice(queryIndex + 1));
      let hashChanged = false;
      for (const key of CALLBACK_QUERY_KEYS) {
        if (hashParams.has(key)) {
          hashParams.delete(key);
          hashChanged = true;
        }
      }
      if (hashChanged) {
        const rest = hashParams.toString();
        url.hash = rest ? `${hash.slice(0, queryIndex)}?${rest}` : hash.slice(0, queryIndex);
        changed = true;
      }
    }
    if (changed) window.history.replaceState(window.history.state, '', url);
  } catch {
    // history/URL API недоступны (exotic sandbox) — параметры останутся в адресе,
    // но на поток аутентификации это не влияет.
  }
}

// ---------------------------------------------------------------------------
// Вход: redirect на Keycloak
// ---------------------------------------------------------------------------

/**
 * Полностраничный переход (auth- или end_session-эндпоинт) уже назначен
 * присвоением window.location.href. Страница вот-вот выгрузится, и любой
 * новый redirect из ещё живого SPA (например, авто-редирект LoginPage,
 * смонтировавшегося после logout-рендера) перехватит его: end_session
 * отменяется, Keycloak выдаёт код умирающей сессии, и обмен на callback
 * падает с invalid_grant «Code not valid». Флаг живёт только в памяти
 * страницы — после выгрузки он умирает вместе с ней.
 */
let redirectInFlight = false;

/** True, если страница уже уходит на IdP (вход или end_session). */
export function isOidcRedirectInFlight(): boolean {
  return redirectInFlight;
}

/** Только для тестов: сброс флага, живущего в памяти страницы. */
export function _resetOidcRedirectInFlightForTests(): void {
  redirectInFlight = false;
}

/**
 * Редирект на authorization-endpoint Keycloak с PKCE S256. state = `<nonce>.<returnTo>`:
 * nonce защищает от CSRF (сверка с sessionStorage), returnTo — исходный маршрут
 * приложения, куда вернём пользователя после обмена кода.
 */
export async function beginOidcLogin(): Promise<void> {
  const config = await getOidcConfig();
  if (!config || !config.enabled) throw new OidcError('Single sign-on is not enabled for this deployment');

  const verifier = generateCodeVerifier();
  const codeChallenge = await generateCodeChallenge(verifier);
  const returnTo = currentAppRoute();
  // returnTo кодируем, чтобы '.'/'?' внутри пути не ломали разбор state.
  const state = `${generateStateValue()}.${encodeURIComponent(returnTo)}`;
  const request: OidcAuthRequest = {
    state,
    verifier,
    issuer: config.issuer,
    clientId: config.clientId,
    redirectUri: buildRedirectUri(),
  };
  writeAuthRequest(request);

  const params = new URLSearchParams({
    client_id: request.clientId,
    response_type: 'code',
    scope: AUTH_SCOPE,
    redirect_uri: request.redirectUri,
    code_challenge: codeChallenge,
    code_challenge_method: 'S256',
    state: request.state,
  });
  redirectInFlight = true;
  window.location.href = `${request.issuer}/protocol/openid-connect/auth?${params.toString()}`;
}

// ---------------------------------------------------------------------------
// Callback: обмен кода на токены
// ---------------------------------------------------------------------------

interface TokenEndpointError {
  error?: unknown;
  error_description?: unknown;
}

async function postTokenEndpoint(issuer: string, clientId: string, grant: Record<string, string>): Promise<OidcTokenSet> {
  const body = new URLSearchParams({ ...grant, client_id: clientId });
  let response: Response;
  try {
    response = await fetch(`${issuer}/protocol/openid-connect/token`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/x-www-form-urlencoded' },
      body: body.toString(),
    });
  } catch (cause) {
    throw new OidcError(`OIDC token endpoint is unreachable: ${cause instanceof Error ? cause.message : String(cause)}`, 'network_error');
  }

  const payload = await response.json().catch(() => null) as (Record<string, unknown> & TokenEndpointError) | null;
  if (!response.ok) {
    const code = typeof payload?.error === 'string' ? payload.error : undefined;
    const description = typeof payload?.error_description === 'string' ? payload.error_description : '';
    const detail = [code, description].filter(Boolean).join(': ');
    throw new OidcError(`OIDC token endpoint returned ${response.status}${detail ? ` (${detail})` : ''}`, code ?? `http_${response.status}`);
  }

  const accessToken = payload?.access_token;
  if (typeof accessToken !== 'string' || accessToken === '') throw new OidcError('OIDC token response has no access_token', 'invalid_token_response');
  return {
    accessToken,
    refreshToken: typeof payload?.refresh_token === 'string' ? payload.refresh_token : null,
    idToken: typeof payload?.id_token === 'string' ? payload.id_token : null,
    expiresIn: typeof payload?.expires_in === 'number' && payload.expires_in > 0 ? payload.expires_in : null,
  };
}

/** Разбор returnTo из провалидированного state: всё после первой точки. */
function returnToFromState(state: string): string {
  const separatorIndex = state.indexOf('.');
  if (separatorIndex === -1) return '/overview';
  try {
    return sanitizeReturnPath(decodeURIComponent(state.slice(separatorIndex + 1))) ?? '/overview';
  } catch {
    return '/overview';
  }
}

let callbackFlight: Promise<OidcCallbackResult> | null = null;

async function completeCallback(): Promise<OidcCallbackResult> {
  const params = readCallbackParams();
  // Чистим адрес ДО обмена: code одноразовый и не должен оставаться в URL.
  stripCallbackParamsFromUrl();
  try {
    if (params.error) {
      throw new OidcError(`OIDC provider returned an error: ${params.error}${params.errorDescription ? ` (${params.errorDescription})` : ''}`, params.error);
    }
    if (!params.code || !params.state) throw new OidcError('OIDC callback is missing code/state', 'invalid_callback');
    const request = readAuthRequest();
    if (!request || request.state !== params.state) {
      throw new OidcError('OIDC state does not match the login request — restart sign-in', 'state_mismatch');
    }
    const set = await postTokenEndpoint(request.issuer, request.clientId, {
      grant_type: 'authorization_code',
      code: params.code,
      redirect_uri: request.redirectUri,
      code_verifier: request.verifier,
    });
    const tokens = persistTokens(request.issuer, request.clientId, set, readTokens());
    return { accessToken: tokens.access_token, returnTo: returnToFromState(request.state) };
  } finally {
    // Запрос одноразовый независимо от исхода обмена.
    clearAuthRequest();
  }
}

/**
 * Обмен authorization-code на токены (один общий flight на все вызовы — код
 * одноразовый, параллельный повторный вызов получил бы invalid_grant).
 * Сохраняет access/refresh/id/expires_at в localStorage и возвращает результат.
 */
export function handleOidcCallback(): Promise<OidcCallbackResult> {
  if (!callbackFlight) {
    callbackFlight = completeCallback().finally(() => {
      callbackFlight = null;
    });
  }
  return callbackFlight;
}

// ---------------------------------------------------------------------------
// Refresh
// ---------------------------------------------------------------------------

async function refreshTokens(): Promise<string> {
  const current = readTokens();
  if (!current) throw new OidcError('No OIDC session to refresh', 'no_session');
  if (!current.refresh_token) throw new OidcError('OIDC session has no refresh_token', 'no_refresh_token');
  const set = await postTokenEndpoint(current.issuer, current.clientId, {
    grant_type: 'refresh_token',
    refresh_token: current.refresh_token,
  });
  // Сессия могла измениться, пока шёл запрос. Зачищенное хранилище (logout в
  // этой вкладке) — не воскресаем: no_session, вызывающие не чистят повторно.
  // Ротация параллельной вкладкой (refresh_token уже другой) — сессия жива:
  // адоптируем её токены, а не затираем своими и не разлогиниваем все вкладки.
  const storedNow = readTokens();
  if (storedNow === null) {
    throw new OidcError('OIDC session ended while refreshing', 'no_session');
  }
  if (storedNow.refresh_token !== current.refresh_token) {
    return storedNow.access_token;
  }
  const tokens = persistTokens(current.issuer, current.clientId, set, current);
  return tokens.access_token;
}

/** Refresh по refresh_token; при отказе провайдера локальная сессия сбрасывается. */
export async function refreshOidcToken(): Promise<string> {
  try {
    return await refreshTokens();
  } catch (error) {
    if (error instanceof OidcError && error.code !== 'network_error' && error.code !== 'no_session') {
      // Токены отклонены провайдером (expired/revoked) — сидеть с ними нельзя.
      clearOidcSession();
    }
    throw error;
  }
}

let refreshFlight: Promise<string | null> | null = null;

/**
 * Refresh для transport-слоя (request.ts): никогда не бросает, single-flight —
 * параллельные 401 делят один refresh, а не устраивают гонку refresh-токенов.
 * null → refresh невозможен/не удался, вызывающий обрабатывает 401 как раньше.
 */
export function tryRefreshOidcSession(): Promise<string | null> {
  if (!refreshFlight) {
    refreshFlight = refreshOidcToken()
      .then((accessToken: string) => accessToken)
      .catch(() => null)
      .finally(() => {
        refreshFlight = null;
      });
  }
  return refreshFlight;
}

// ---------------------------------------------------------------------------
// Logout
// ---------------------------------------------------------------------------

/**
 * URL end_session Keycloak: id_token_hint пропускает экран подтверждения,
 * post_logout_redirect_uri возвращает на экран входа приложения.
 * Выделен в чистую функцию для тестирования (jsdom не позволяет перехватить
 * присвоение window.location.href).
 */
export function buildEndSessionUrl(issuer: string, idToken: string | null): string {
  const params = new URLSearchParams({ post_logout_redirect_uri: `${appBase()}#/login` });
  if (idToken) params.set('id_token_hint', idToken);
  return `${normalizeIssuer(issuer)}/protocol/openid-connect/logout?${params.toString()}`;
}

/**
 * Logout: очистка локальной сессии + redirect на end_session Keycloak.
 */
export async function logoutOidc(): Promise<void> {
  const tokens = readTokens();
  const issuer = tokens?.issuer ?? (await getOidcConfig())?.issuer;
  clearOidcSession();
  if (!issuer) {
    // issuer недоступен (конфиг отвалился, запись битая) — локальный выход на /login.
    redirectInFlight = true;
    window.location.assign(`${appBase()}#/login`);
    return;
  }
  redirectInFlight = true;
  window.location.href = buildEndSessionUrl(issuer, tokens?.id_token ?? null);
}
