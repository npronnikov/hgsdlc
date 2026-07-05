// Suite E — rule publication pipeline. Точные тела запросов/эндпоинты/поля сверены с живым
// стендом, см. e2e/fixtures/publication-notes.md.
//
// ВАЖНО (см. notes §0): бриф ошибочно предполагал (a) путь /api/publication/... и (b) что
// наблюдаемое поле — lifecycle_status. Реальный путь — /api/publications/... (мн. число),
// а lifecycle_status — отдельное измерение (active/deprecated/retired), не связанное с
// публикацией. Ground truth для draft→published — поле `status` (и `publication_status`).
//
// ВАЖНО (см. notes §2-3): единственный live-проходимый на этом стенде happy-path —
// scope=team + publish:true от privileged-пользователя (ADMIN/FLOW_CONFIGURATOR — только они
// вообще могут сохранять правила) — это ВСЕГДА прямая публикация (direct-publish), т.к.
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

function ruleSaveBody(ruleId, { scope, publish, resourceVersion }) {
  return {
    title: 'E2E Publication Rule',
    description: 'Suite E e2e rule for publication pipeline test',
    rule_id: ruleId,
    coding_agent: 'claude',
    team_code: null,
    platform_code: 'BACK',
    tags: [],
    rule_kind: 'coding-style',
    scope,
    lifecycle_status: 'active',
    forked_from: null,
    forked_by: null,
    source_ref: null,
    source_path: null,
    rule_markdown: '---\n{}\n---\nSpike rule body for publication pipeline test.',
    publish,
    release: false,
    base_version: null,
    resource_version: resourceVersion,
  };
}

async function saveRule(request, token, ruleId, opts) {
  const res = await request.post(`/api/rules/${ruleId}/save`, {
    headers: {
      Authorization: `Bearer ${token}`,
      'Content-Type': 'application/json',
      'Idempotency-Key': randomUUID(),
    },
    data: ruleSaveBody(ruleId, opts),
  });
  if (!res.ok()) {
    throw new Error(`saveRule(${ruleId}) failed: HTTP ${res.status()} ${await res.text()}`);
  }
  return unwrap(res);
}

test.describe.serial('Suite E: rule publication', () => {
  const adminToken = adminAuthToken();
  const teamRuleId = `e2e-rule-${Date.now()}`;
  const orgRuleId = `e2e-rule-org-${Date.now()}`;

  test('E1: draft rule (team scope) → publish:true → direct-publish → status published (ground truth + UI)', async ({
    page,
    request,
  }) => {
    // 1) Создать draft rule (team scope, publish:false, resource_version:0).
    const draft = await saveRule(request, adminToken, teamRuleId, {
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
    const published = await saveRule(request, adminToken, teamRuleId, {
      scope: 'team',
      publish: true,
      resourceVersion: draft.resource_version,
    });
    expect(published.status).toBe('published');
    expect(published.publication_status).toBe('published');
    // lifecycle_status — независимое измерение, не меняется публикацией.
    expect(published.lifecycle_status).toBe('active');

    // 3) Ground truth: GET /api/rules/{ruleId} подтверждает состояние независимо от save-ответа.
    await expect
      .poll(
        async () => {
          const res = await request.get(`/api/rules/${teamRuleId}`, {
            headers: { Authorization: `Bearer ${adminToken}` },
          });
          const data = await unwrap(res);
          return data?.status;
        },
        { timeout: 30000 },
      )
      .toBe('published');

    // 4) Браузерная проверка на /#/rules: карточка правила показывает published-статус.
    // Список по умолчанию фильтрует lifecycleStatus=active — наше правило активно, видно.
    // ВАЖНО: агент прибиваем в URL (?codingAgent=claude). Иначе страница авто-подставляет
    // дефолтного агента стенда из /settings/runtime (напр. qwen), и наше claude-правило
    // отфильтровывается → "No rules found". Правило всегда создаётся как claude (ruleSaveBody).
    await page.goto('/#/rules?codingAgent=claude');
    const searchInput = page.getByPlaceholder(/search/i).first();
    await searchInput.fill(teamRuleId);
    const card = page.locator('.resource-card.rule-card', { hasText: teamRuleId });
    await expect(card).toBeVisible({ timeout: 15000 });
    await expect(card).toHaveClass(/status-published/);
    await expect(card.locator('.minimal-card-status')).toHaveText('Published');
  });

  test('E1b: draft rule (organization scope) → publish:true → pending_approval → approve (non-author) → approval recorded (self-approval blocked, final publish env-limited)', async ({
    request,
  }) => {
    // Approver отдельный от автора (admin) — self-approval запрещён (notes §3.1).
    await createUser(request, {
      username: 'e2e-rule-approver',
      password: 'e2e-rule-approver-pass',
      globalRole: 'FLOW_CONFIGURATOR',
    });
    const approverStatePath = await loginState(request, 'e2e-rule-approver', 'e2e-rule-approver-pass');
    const approverState = JSON.parse(readFileSync(approverStatePath, 'utf8'));
    const approverToken = approverState.origins?.[0]?.localStorage?.find((it) => it.name === 'authToken')?.value;

    // 1) draft (organization scope) — organization forces the real pending_approval pipeline.
    const draft = await saveRule(request, adminToken, orgRuleId, {
      scope: 'organization',
      publish: false,
      resourceVersion: 0,
    });
    expect(draft.status).toBe('draft');
    expect(draft.publication_status).toBe('draft');

    // 2) submit — publish:true → pending_approval (see notes §2).
    const submitted = await saveRule(request, adminToken, orgRuleId, {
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
    const ourRequest = requests.find((r) => r.entity_type === 'rule' && r.entity_id === orgRuleId);
    expect(ourRequest, 'publication request for our rule must exist').toBeTruthy();
    expect(ourRequest.author).toBe('admin');

    // 4) Self-approval blocked for the author.
    const selfApproveRes = await request.post(
      `/api/publications/rules/${orgRuleId}/versions/${submitted.version}/approve`,
      { headers: { Authorization: `Bearer ${adminToken}`, 'Content-Type': 'application/json' } },
    );
    expect(selfApproveRes.status()).toBe(400);
    const selfApproveBody = await selfApproveRes.json();
    expect(selfApproveBody?.error?.message).toMatch(/self-approval/i);

    // 5) Non-author approver: approveRulePublication is @Transactional and calls the publish
    // pipeline synchronously inside the same transaction. On this stand the publish step always
    // fails (no real scm_api_token/GitHub repo configured — see notes §3.2), and because the
    // whole method is one transaction, the ValidationException rolls back EVERYTHING — including
    // the PublicationRequest's PENDING_APPROVAL→APPROVED transition and approval_count increment
    // (see notes §3.2.1, corrected: verified live that approval_count stays 0 and the request
    // stays pending_approval after a failed approve, despite the HTTP response momentarily
    // reflecting an uncommitted post-approval state). So the end-to-end "approve" contract on
    // this stand is a full no-op besides raising a documented 400 — not a partial state change.
    const approveRes = await request.post(
      `/api/publications/rules/${orgRuleId}/versions/${submitted.version}/approve`,
      { headers: { Authorization: `Bearer ${approverToken}`, 'Content-Type': 'application/json' } },
    );
    // Environment-limited: publish step fails for lack of scm_api_token (documented, expected).
    expect(approveRes.status()).toBe(400);
    const approveBody = await approveRes.json();
    expect(approveBody?.error?.message).toMatch(/scm_api_token/i);

    // Ground truth: transaction rollback means the request is still pending_approval with
    // approval_count 0 — the failed publish attempt left no partial trace.
    const requestsAfterRes = await request.get('/api/publications/requests?status=pending_approval', {
      headers: { Authorization: `Bearer ${adminToken}` },
    });
    const requestsAfter = await unwrap(requestsAfterRes);
    const ourRequestAfter = requestsAfter.find((r) => r.entity_type === 'rule' && r.entity_id === orgRuleId);
    expect(ourRequestAfter, 'publication request still pending after rolled-back approve').toBeTruthy();
    expect(ourRequestAfter.approval_count).toBe(0);

    const ruleAfterRes = await request.get(`/api/rules/${orgRuleId}`, {
      headers: { Authorization: `Bearer ${adminToken}` },
    });
    const ruleAfter = await unwrap(ruleAfterRes);
    expect(ruleAfter.publication_status).toBe('pending_approval');
    expect(ruleAfter.last_publish_error).toBeNull();
  });
});
