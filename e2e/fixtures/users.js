// Suite C — RBAC gate inbox: user provisioning helpers.
// Точные тела запросов/поля сверены с живым стендом, см. e2e/fixtures/rbac-notes.md §2–3
// и backend-контроллеры (CreateUserRequest, UserManagementRestMapper, AuthController/AuthResponse).
import { readFileSync, mkdirSync, writeFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { dirname, resolve } from 'node:path';

const __dirname = dirname(fileURLToPath(import.meta.url));
// Пути можно переопределить через env (parallel e2e — каждый прогон в своём каталоге),
// иначе — исторические дефолты в каталоге e2e/.
const AUTH_DIR = process.env.E2E_AUTH_DIR
  ? resolve(process.env.E2E_AUTH_DIR)
  : resolve(__dirname, '../.auth');
const STORAGE_STATE_PATH = process.env.E2E_STORAGE_STATE
  ? resolve(process.env.E2E_STORAGE_STATE)
  : resolve(__dirname, '../storageState.json');

function adminToken() {
  const state = JSON.parse(readFileSync(STORAGE_STATE_PATH, 'utf8'));
  const ls = state.origins?.[0]?.localStorage ?? [];
  const token = ls.find((e) => e.name === 'authToken')?.value;
  if (!token) {
    throw new Error('authToken not found in storageState.json — run global-setup first');
  }
  return token;
}

/**
 * Создаёт пользователя через POST /api/admin/users. Идемпотентно: если username уже занят,
 * бэкенд отвечает 409 conflict с сообщением "Username '<name>' is already taken" — это трактуем
 * как успешный reuse (персистентный dev-стенд может уже содержать пользователя из прошлого прогона).
 *
 * ВАЖНО (см. rbac-notes.md §2): `roles` должно быть строго `null`, а НЕ пустым массивом `[]` —
 * бэкенд (`UserManagementRestMapper.parseRoles`) кидает 400 "At least one role is required" на пустой
 * массив, но пропускает валидацию, когда всё поле `roles` равно null (роль тогда выводится из
 * team_role/global_role).
 *
 * @param {import('@playwright/test').APIRequestContext} request
 * @param {{ username: string, password: string, globalRole?: string|null, teamRole?: string|null, teamId?: string|null }} opts
 * @returns {Promise<string>} username (для удобства цепочки вызовов)
 */
export async function createUser(request, { username, password, globalRole, teamRole, teamId }) {
  const token = adminToken();
  const res = await request.post('/api/admin/users', {
    headers: { Authorization: `Bearer ${token}`, 'Content-Type': 'application/json' },
    data: {
      username,
      display_name: username,
      password,
      roles: null,
      global_role: globalRole ?? null,
      team_role: teamRole ?? null,
      team_id: teamId ?? null,
    },
  });
  if (res.ok()) {
    return username;
  }
  if (res.status() === 409) {
    // Username уже занят — идемпотентный reuse, ожидаемо на персистентном dev-стенде.
    return username;
  }
  const body = await res.text();
  if (/taken|exist|занят|duplicate/i.test(body)) {
    return username;
  }
  throw new Error(`createUser(${username}) failed: HTTP ${res.status()} ${body}`);
}

/**
 * Логинится через POST /api/auth/login и сохраняет Playwright storageState с authToken в
 * localStorage, аналогично формату e2e/storageState.json (см. global-setup.js).
 * Точное поле токена в ответе — data.token (см. rbac-notes.md §3, AuthResponse.java).
 *
 * @param {import('@playwright/test').APIRequestContext} request
 * @param {string} username
 * @param {string} password
 * @returns {Promise<string>} путь к сохранённому storageState файлу
 */
export async function loginState(request, username, password) {
  const res = await request.post('/api/auth/login', {
    headers: { 'Content-Type': 'application/json' },
    data: { username, password },
  });
  if (!res.ok()) {
    throw new Error(`login ${username} failed: HTTP ${res.status()} ${await res.text()}`);
  }
  const json = await res.json();
  const token = json?.data?.token ?? json?.token;
  if (!token) {
    throw new Error(`login ${username}: no token in response ${JSON.stringify(json)}`);
  }

  mkdirSync(AUTH_DIR, { recursive: true });
  const statePath = resolve(AUTH_DIR, `${username}.json`);
  const baseURL = process.env.E2E_BASE_URL || 'http://localhost:4173';
  writeFileSync(
    statePath,
    JSON.stringify({
      cookies: [],
      origins: [{ origin: baseURL, localStorage: [{ name: 'authToken', value: token }] }],
    }),
  );
  return statePath;
}
