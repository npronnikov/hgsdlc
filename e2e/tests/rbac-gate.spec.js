import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { dirname, resolve } from 'node:path';
import { test, expect } from '@playwright/test';
import { setupSmokeRun } from '../fixtures/suite-b-setup.js';
import { createUser, loginState } from '../fixtures/users.js';

// Bearer-токен админа для прямых API-ассертов (APIRequestContext не подставляет его сам).
const __dirname = dirname(fileURLToPath(import.meta.url));
function adminAuthToken() {
  const statePath = process.env.E2E_STORAGE_STATE
    ? resolve(process.env.E2E_STORAGE_STATE)
    : resolve(__dirname, '../storageState.json');
  const state = JSON.parse(readFileSync(statePath, 'utf8'));
  return state.origins?.[0]?.localStorage?.find((it) => it.name === 'authToken')?.value;
}

test.describe.serial('Suite C: RBAC gate inbox', () => {
  let runId;
  let poStatePath;
  const PO = { username: 'po-e2e', password: 'po-e2e-pass' };

  test.beforeAll(async ({ request }) => {
    // setupSmokeRun создаёт проект (Default Team) + запускает smoke-flow до human_input-гейта
    // (assignee_role: PRODUCT_OWNER — см. e2e/fixtures/rbac-notes.md §4).
    const setup = await setupSmokeRun(request);
    runId = setup.runId;

    await createUser(request, {
      ...PO,
      teamRole: 'PRODUCT_OWNER',
      teamId: setup.teamId,
    });
    poStatePath = await loginState(request, PO.username, PO.password);
  });

  test('C1: PRODUCT_OWNER видит свой human_input-гейт в /gates-inbox и сабмитит', async ({ browser, request }) => {
    const ctx = await browser.newContext({ storageState: poStatePath });
    const page = await ctx.newPage();

    await page.goto('/#/gates-inbox');

    // Строка гейта нашего run видна в таблице (rowKey=gate_id, класс gates-inbox-row-human_input).
    // Фильтруем по run_id — колонка Run видна на desktop-вьюпорте (responsive: ['lg']).
    const row = page.locator('tr.gates-inbox-row').filter({ hasText: runId });
    await expect(row).toBeVisible({ timeout: 15000 });

    // Клик по строке ведёт на /#/gate-input?runId=...&gateId=...&gateKind=human_input
    // (см. GatesInbox.jsx onRow.onClick).
    await row.click();
    await page.waitForURL(/#\/gate-input\?/, { timeout: 15000 });

    const submitInput = page.getByRole('button', { name: 'Submit input' });
    await expect(submitInput).toBeVisible({ timeout: 30000 });

    // Обязателен реальный edit required-артефакта (input/questionnaire.json), иначе Submit — no-op
    // (см. rbac-notes.md §5 / flow-gate-notes.md §4).
    await page.getByRole('button', { name: /input\/questionnaire\.json/ }).click();
    await page.locator('textarea').first().fill('rbac gate e2e change summary');
    // .check() — полноценная симуляция pointer-события; голый DOM click/dispatchEvent на
    // antd Radio не гарантированно триггерит React state (см. rbac-notes.md §5).
    await page.locator('input[type=radio][value=low]').first().check();
    await submitInput.click();

    // Ground truth — API: run продвинулся на human_approval-гейт (submit прошёл, не no-op).
    const adminToken = adminAuthToken();
    await expect
      .poll(
        async () => {
          const res = await request.get(`/api/runs/${runId}`, {
            headers: { Authorization: `Bearer ${adminToken}` },
          });
          const json = await res.json();
          return json?.data?.current_gate?.gate_kind ?? json?.data?.current_node_id;
        },
        { timeout: 30000, intervals: [1000] },
      )
      .toBe('human_approval');

    await ctx.close();
  });

  test('C2: admin НЕ видит этот гейт в /gates-inbox (role-scoped)', async ({ request }) => {
    const adminToken = adminAuthToken();
    const res = await request.get('/api/gates/inbox', {
      headers: { Authorization: `Bearer ${adminToken}` },
    });
    expect(res.ok()).toBeTruthy();
    const json = await res.json();
    const list = Array.isArray(json?.data) ? json.data : [];
    expect(list).not.toContainEqual(expect.objectContaining({ run_id: runId }));
  });
});
