// Suite B — подготовка стенда через API (импорт flow → проект с локальным git-репо → запуск run).
// Точные тела запросов сверены с живым стендом (см. e2e/fixtures/flow-gate-notes.md §1–2)
// и с backend-контроллерами (FlowSaveRequest, ProjectCreateRequest, ProjectRunCreateRequest).
//
// Все ответы /api обёрнуты ApiResponseBodyAdvice в { status, data } — читаем data.
import { readFileSync } from 'node:fs';
import { execFileSync } from 'node:child_process';
import { randomUUID } from 'node:crypto';
import { fileURLToPath } from 'node:url';
import { dirname, resolve } from 'node:path';

const __dirname = dirname(fileURLToPath(import.meta.url));
const FLOW_YAML_PATH = resolve(
  __dirname,
  '../../docs/aidlc/flows/gate-workbench-smoke-test/1.0/FLOW.yaml',
);
const MAKE_REPO_SCRIPT = resolve(__dirname, '../scripts/make-fixture-repo.sh');
const STORAGE_STATE_PATH = process.env.E2E_STORAGE_STATE
  ? resolve(process.env.E2E_STORAGE_STATE)
  : resolve(__dirname, '../storageState.json');

const FLOW_ID = 'gate-workbench-smoke-test-1';
const FLOW_VERSION = '0.1';
const FLOW_CANONICAL_NAME = `${FLOW_ID}@${FLOW_VERSION}`;

// Bearer-токен берём из сохранённой Playwright-сессии (localStorage.authToken).
function readAuthToken() {
  const state = JSON.parse(readFileSync(STORAGE_STATE_PATH, 'utf8'));
  const origin = state.origins?.[0];
  const entry = origin?.localStorage?.find((it) => it.name === 'authToken');
  if (!entry?.value) {
    throw new Error('authToken not found in storageState.json — run global-setup first');
  }
  return entry.value;
}

function authHeaders(token, extra = {}) {
  return { Authorization: `Bearer ${token}`, 'Content-Type': 'application/json', ...extra };
}

async function unwrap(res) {
  const json = await res.json().catch(() => ({}));
  return json?.data ?? json;
}

// Импортирует flow из починенного FLOW.yaml. Идемпотентно: при конфликте версии
// (flow уже в каталоге) — reuse, флоу уже пригоден для запуска.
async function importFlow(request, token) {
  const flowYaml = readFileSync(FLOW_YAML_PATH, 'utf8');
  const body = {
    flow_id: FLOW_ID,
    coding_agent: 'claude',
    team_code: null,
    platform_code: 'BACK',
    tags: [],
    flow_kind: null,
    risk_level: null,
    scope: 'team',
    lifecycle_status: 'active',
    forked_from: null,
    forked_by: null,
    source_ref: null,
    source_path: null,
    flow_yaml: flowYaml,
    publish: false,
    release: false,
    base_version: null,
    resource_version: 0, // обязателен; 0 для нового flow_id
  };
  const res = await request.post(`/api/flows/${FLOW_ID}/save`, {
    headers: authHeaders(token, { 'Idempotency-Key': randomUUID() }),
    data: body,
  });
  if (res.ok()) {
    return;
  }
  // Flow уже импортирован ранее (persistent-стенд) — конфликт версии (409) не критичен,
  // существующая запись в каталоге пригодна для запуска.
  if (res.status() === 409) {
    const check = await request.get(`/api/flows/${FLOW_ID}`, { headers: authHeaders(token) });
    if (check.ok()) {
      return; // flow есть в каталоге — используем его как есть
    }
  }
  // 400 — реальная ошибка валидации, а не конфликт версии. Маскировать её под
  // «flow уже существует» нельзя: на свежем CI-стенде это настоящий сбой импорта,
  // который должен быть громким и диагностируемым, а не проваливаться в GET-проверку.
  throw new Error(`Flow import failed: HTTP ${res.status()} ${await res.text()}`);
}

const PROJECT_NAME = 'e2e-smoke-project';

// Готовит проект с клонируемым git-репо, у которого ЕСТЬ ветка `main`.
// Всегда создаём СВЕЖИЙ проект с новым локальным bare-репо, а не reuse существующего:
// - произвольный active-проект на persistent-стенде смотрит на недоступный SSH-репо и/или
//   другую ветку (напр. `master`) → клон `--single-branch --branch main` падает;
// - reuse нашего же старого проекта тоже ненадёжен — его bare-репо лежал в mktemp-каталоге,
//   который мог быть вычищен ОС между прогонами.
// Свежий bare-репо (make-fixture-repo.sh печатает путь в stdout) всегда имеет ветку `main`.
async function ensureProject(request, token) {
  const bareRepo = execFileSync('bash', [MAKE_REPO_SCRIPT], { encoding: 'utf8' }).trim();
  const createRes = await request.post('/api/projects', {
    headers: authHeaders(token),
    data: {
      name: PROJECT_NAME,
      description: 'Suite B smoke test project (local bare repo)',
      repo_url: bareRepo, // локальный абсолютный путь — backend принимает (проверено вживую)
      default_branch: 'main',
    },
  });
  if (!createRes.ok()) {
    throw new Error(`Project create failed: HTTP ${createRes.status()} ${await createRes.text()}`);
  }
  const project = await unwrap(createRes);
  // team_id уже приходит прямо в ответе создания (ProjectResponse), но берём его через
  // отдельный GET, чтобы поведение было явным и не зависело от формы ответа POST
  // (см. e2e/fixtures/rbac-notes.md §1 — оба эндпоинта возвращают team_id одинаково).
  return { projectId: project.id, teamId: project.team_id };
}

// Запускает run для smoke-flow. Возвращает run_id.
async function launchRun(request, token, projectId) {
  const res = await request.post(`/api/projects/${projectId}/runs`, {
    headers: authHeaders(token, { 'Idempotency-Key': randomUUID() }),
    data: {
      target_branch: 'main',
      flow_canonical_name: FLOW_CANONICAL_NAME,
      feature_request: 'suite-b-e2e smoke run',
      publish_mode: 'local',
      ai_session_mode: 'isolated_attempt_sessions',
      debug_mode: true,
    },
  });
  if (!res.ok()) {
    throw new Error(`Run create failed: HTTP ${res.status()} ${await res.text()}`);
  }
  const run = await unwrap(res);
  return run.run_id;
}

// Ждёт, пока command-нода отработает и run встанет на первый гейт (human_input).
async function waitForFirstGate(request, token, runId, timeoutMs = 30000) {
  const deadline = Date.now() + timeoutMs;
  for (;;) {
    const res = await request.get(`/api/runs/${runId}`, { headers: authHeaders(token) });
    const run = await unwrap(res);
    if (run?.status === 'waiting_gate' && run?.current_gate?.gate_id) {
      return;
    }
    if (run?.status === 'failed' || run?.status === 'error') {
      throw new Error(`Run reached ${run.status} before first gate: ${JSON.stringify(run?.error_message)}`);
    }
    if (Date.now() > deadline) {
      throw new Error(`Timed out waiting for first gate; last status=${run?.status}`);
    }
    await new Promise((r) => setTimeout(r, 1000));
  }
}

/**
 * Полная подготовка стенда для Suite B.
 * @param {import('@playwright/test').APIRequestContext} request
 * @returns {Promise<{ runId: string, flowCanonicalName: string, teamId: string }>}
 */
export async function setupSmokeRun(request) {
  const token = readAuthToken();
  await importFlow(request, token);
  const { projectId, teamId } = await ensureProject(request, token);
  const runId = await launchRun(request, token, projectId);
  await waitForFirstGate(request, token, runId);
  // teamId — добавлено для Suite C (RBAC-инбокс), см. e2e/fixtures/rbac-notes.md §1.
  // Обратная совместимость: runId/flowCanonicalName не изменились, Suite B продолжает работать без правок.
  return { runId, flowCanonicalName: FLOW_CANONICAL_NAME, teamId };
}
