// Suite E — subagent publication pipeline. Точные тела запросов/эндпоинты/поля сверены с живым
// стендом, см. e2e/fixtures/publication-notes.md.
//
// ВАЖНО (см. notes §0): бриф ошибочно предполагал (a) путь /api/publication/... и (b) что
// наблюдаемое поле — lifecycle_status. Реальный путь — /api/publications/... (мн. число),
// а lifecycle_status — отдельное измерение (active/deprecated/retired), не связанное с
// публикацией. Ground truth для draft→published — поле `status` (и `publication_status`).
//
// ВАЖНО (см. notes §2-3): единственный live-проходимый на этом стенде happy-path —
// scope=team + publish:true от privileged-пользователя (ADMIN/FLOW_CONFIGURATOR — только они
// вообще могут сохранять catalog-сущность) — это ВСЕГДА прямая публикация (direct-publish), т.к.
// team-scope publish пайплайн коротит на db_finalize без реального git/PR. Organization-scope
// approve пайплайн реален (self-approval guard, approval_count), но требует настоящий
// scm_api_token/GitHub API для финального publish — на этом стенде токен не настроен, поэтому
// approve вызывается и наблюдается (E1b), но ожидаемо заканчивается publication_status=failed,
// а не published. Это задокументированное ограничение стенда, не баг теста.
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { dirname, resolve } from 'node:path';
import { test, expect } from '@playwright/test';
import { randomUUID } from 'node:crypto';
import { createUser, loginState } from '../fixtures/users.js';

const __dirname = dirname(fileURLToPath(import.meta.url));

function adminAuthToken() {
  const statePath = process.env.E2E_STORAGE_STATE
    ? resolve(process.env.E2E_STORAGE_STATE)
    : resolve(__dirname, '../storageState.json');
  const state = JSON.parse(readFileSync(statePath, 'utf8'));
  return state.origins?.[0]?.localStorage?.find((it) => it.name === 'authToken')?.value;
}

async function unwrap(res) {
  const json = await res.json().catch(() => ({}));
  return json?.data ?? json;
}

function subagentSaveBody(subagentId, { scope, publish, resourceVersion }) {
  return {
    name: 'E2E Publication Subagent',
    description: 'Suite E e2e subagent for publication pipeline test',
    subagent_id: subagentId,
    coding_agent: 'claude',
    team_code: 'DEFAULT',
    platform_code: 'BACK',
    tags: [],
    scope,
    lifecycle_status: 'active',
    forked_from: null,
    forked_by: null,
    source_ref: null,
    source_path: null,
    definition_content: '---\nname: e2e-publication-subagent\ndescription: Suite E e2e subagent\n---\n\nReview publication pipeline changes.',
    publish,
    release: false,
    base_version: null,
    resource_version: resourceVersion,
  };
}

async function saveSubagent(request, token, subagentId, opts) {
  const res = await request.post(`/api/subagents/${subagentId}/save`, {
    headers: {
      Authorization: `Bearer ${token}`,
      'Content-Type': 'application/json',
      'Idempotency-Key': randomUUID(),
    },
    data: subagentSaveBody(subagentId, opts),
  });
  if (!res.ok()) {
    throw new Error(`saveSubagent(${subagentId}) failed: HTTP ${res.status()} ${await res.text()}`);
  }
  return unwrap(res);
}

test.describe.serial('Suite E: subagent publication', () => {
  const adminToken = adminAuthToken();
  const teamSubagentId = `e2e-subagent-${Date.now()}`;
  const orgSubagentId = `e2e-subagent-org-${Date.now()}`;

  test('E1: draft subagent (team scope) → publish:true → direct-publish → status published (ground truth + UI)', async ({
    page,
    request,
  }) => {
    // 1) Создать draft subagent (team scope, publish:false, resource_version:0).
    const draft = await saveSubagent(request, adminToken, teamSubagentId, {
      scope: 'team',
      publish: false,
      resourceVersion: 0,
    });
    expect(draft.status).toBe('draft');
    expect(draft.publication_status).toBe('draft');
    expect(draft.lifecycle_status).toBe('active');

    // 2) "Submit" на публикацию — это НЕ отдельный вызов, а повторный save с publish:true
    // (см. notes §2). Для scope=team + admin (privileged user) это триггерит прямую
    // публикацию (direct-publish) через тот же publication pipeline, минуя ручной approve
    // (approve для team-scope структурно недостижим — см. notes §2-3.3).
    const published = await saveSubagent(request, adminToken, teamSubagentId, {
      scope: 'team',
      publish: true,
      resourceVersion: draft.resource_version,
    });
    expect(published.status).toBe('published');
    expect(published.publication_status).toBe('published');
    // lifecycle_status — независимое измерение, не меняется публикацией.
    expect(published.lifecycle_status).toBe('active');

    // 3) Ground truth: GET /api/subagents/{subagentId} подтверждает состояние независимо от save-ответа.
    await expect
      .poll(
        async () => {
          const res = await request.get(`/api/subagents/${teamSubagentId}`, {
            headers: { Authorization: `Bearer ${adminToken}` },
          });
          const data = await unwrap(res);
          return data?.status;
        },
        { timeout: 30000 },
      )
      .toBe('published');

    // 4) Браузерная проверка на /#/subagents: карточка subagent показывает published-статус.
    // Список по умолчанию фильтрует lifecycleStatus=active — наша сущность активна, видно.
    // ВАЖНО: агент прибиваем в URL (?codingAgent=claude). Иначе страница авто-подставляет
    // дефолтного агента стенда из /settings/runtime (напр. qwen), и наша claude-сущность
    // отфильтровывается. Subagent всегда создаётся как claude (subagentSaveBody).
    await page.goto('/#/subagents?codingAgent=claude');
    const searchInput = page.getByPlaceholder(/search/i).first();
    await searchInput.fill(teamSubagentId);
    const card = page.locator('.resource-card.subagent-card', { hasText: teamSubagentId });
    await expect(card).toBeVisible({ timeout: 15000 });
    await expect(card).toHaveClass(/status-published/);
    await expect(card.locator('.subagent-card-status')).toHaveText('Published');
  });

  test('E1b: draft subagent (organization scope) → publish:true → pending_approval → approve (non-author) → approval recorded (self-approval blocked, final publish env-limited)', async ({
    request,
  }) => {
    // Approver отдельный от автора (admin) — self-approval запрещён (notes §3.1).
    await createUser(request, {
      username: 'e2e-subagent-approver',
      password: 'e2e-subagent-approver-pass',
      globalRole: 'FLOW_CONFIGURATOR',
    });
    const approverStatePath = await loginState(request, 'e2e-subagent-approver', 'e2e-subagent-approver-pass');
    const approverState = JSON.parse(readFileSync(approverStatePath, 'utf8'));
    const approverToken = approverState.origins?.[0]?.localStorage?.find((it) => it.name === 'authToken')?.value;

    // 1) draft (organization scope) — organization forces the real pending_approval pipeline.
    const draft = await saveSubagent(request, adminToken, orgSubagentId, {
      scope: 'organization',
      publish: false,
      resourceVersion: 0,
    });
    expect(draft.status).toBe('draft');
    expect(draft.publication_status).toBe('draft');

    // 2) submit — publish:true → pending_approval (see notes §2).
    const submitted = await saveSubagent(request, adminToken, orgSubagentId, {
      scope: 'organization',
      publish: true,
      resourceVersion: draft.resource_version,
    });
    expect(submitted.publication_status).toBe('pending_approval');

    // 3) Ground truth: publication request exists and is pending.
    const requestsRes = await request.get('/api/publications/requests?status=pending_approval', {
      headers: { Authorization: `Bearer ${adminToken}` },
    });
    const requests = await unwrap(requestsRes);
    const ourRequest = requests.find((r) => r.entity_type === 'subagent' && r.entity_id === orgSubagentId);
    expect(ourRequest, 'publication request for our subagent must exist').toBeTruthy();
    expect(ourRequest.author).toBe('admin');

    // 4) Self-approval blocked for the author.
    const selfApproveRes = await request.post(
      `/api/publications/subagents/${orgSubagentId}/versions/${submitted.version}/approve`,
      { headers: { Authorization: `Bearer ${adminToken}`, 'Content-Type': 'application/json' } },
    );
    expect(selfApproveRes.status()).toBe(400);
    const selfApproveBody = await selfApproveRes.json();
    expect(selfApproveBody?.error?.message).toMatch(/self-approval/i);

    // 5) Non-author approver: approveSubagentPublication approves the request, then starts the
    // publish pipeline. On this stand the publish step fails (no scm_api_token/GitHub repo
    // configured), and the failure is persisted through REQUIRES_NEW tx boundaries.
    const approveRes = await request.post(
      `/api/publications/subagents/${orgSubagentId}/versions/${submitted.version}/approve`,
      { headers: { Authorization: `Bearer ${approverToken}`, 'Content-Type': 'application/json' } },
    );
    // Environment-limited: publish step fails for lack of scm_api_token (documented, expected).
    expect(approveRes.status()).toBe(400);
    const approveBody = await approveRes.json();
    expect(approveBody?.error?.message).toMatch(/scm_api_token/i);

    // Ground truth: failed publish attempt leaves request/subagent in failed publication state.
    const requestsAfterRes = await request.get('/api/publications/requests?status=failed', {
      headers: { Authorization: `Bearer ${adminToken}` },
    });
    const requestsAfter = await unwrap(requestsAfterRes);
    const ourRequestAfter = requestsAfter.find((r) => r.entity_type === 'subagent' && r.entity_id === orgSubagentId);
    expect(ourRequestAfter, 'publication request failed after environment-limited publish').toBeTruthy();
    expect(ourRequestAfter.approval_count).toBe(1);
    expect(ourRequestAfter.last_error).toMatch(/scm_api_token/i);

    const subagentAfterRes = await request.get(`/api/subagents/${orgSubagentId}`, {
      headers: { Authorization: `Bearer ${adminToken}` },
    });
    const subagentAfter = await unwrap(subagentAfterRes);
    expect(subagentAfter.publication_status).toBe('failed');
    expect(subagentAfter.last_publish_error).toMatch(/scm_api_token/i);
  });
});
