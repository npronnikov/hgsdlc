import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { dirname, resolve } from 'node:path';
import { test, expect } from '@playwright/test';
import { setupSmokeRun } from '../fixtures/suite-b-setup.js';

// Bearer-токен для прямых API-вызовов (submit-input helper, ground-truth ассерты статуса).
const __dirname = dirname(fileURLToPath(import.meta.url));
function authToken() {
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

// Suite B доводит run только до ПЕРВОГО гейта (human_input). Rework/takeover живут на
// human_approval — нужно сперва отправить (submit) human_input, как это делает B2 в
// flow-gate.spec.js. Не выносим это в suite-b-setup.js (его контракт — только запуск run
// до первого гейта, см. gate-actions-notes.md §0): submit-input вызывается локально,
// тем же паттерном, что и authToken() выше.
async function submitInputGate(request, token, runId) {
  const bearer = { Authorization: `Bearer ${token}` };
  const run = await unwrap(await request.get(`/api/runs/${runId}`, { headers: bearer }));
  const gateId = run?.current_gate?.gate_id;
  if (!gateId) {
    throw new Error(`No current_gate on run ${runId}; status=${run?.status}`);
  }
  const questionnaire = {
    kind: 'human-form',
    title: 'Release readiness questionnaire',
    fields: [
      { id: 'summary', type: 'textarea', label: 'Change summary', required: true, value: 'gate-actions e2e edit' },
      { id: 'risk', type: 'radio', label: 'Risk level', required: true, options: ['low', 'medium', 'high'], value: 'low' },
      { id: 'areas', type: 'checkbox', label: 'Affected areas', options: ['backend', 'frontend', 'docs'], value: [] },
      { id: 'reviewer', type: 'text', label: 'Reviewer', value: '' },
    ],
  };
  const contentBase64 = Buffer.from(JSON.stringify(questionnaire), 'utf8').toString('base64');
  const res = await request.post(`/api/gates/${gateId}/submit-input`, {
    headers: { ...bearer, 'Content-Type': 'application/json' },
    data: {
      expected_gate_version: 0,
      artifacts: [
        {
          artifact_key: 'questionnaire',
          path: 'input/questionnaire.json',
          scope: 'run',
          content_base64: contentBase64,
        },
      ],
      comment: 'gate-actions e2e submit',
    },
  });
  if (!res.ok()) {
    throw new Error(`submit-input failed: HTTP ${res.status()} ${await res.text()}`);
  }
}

// Ждёт, пока run встанет на human_approval-гейт (после submit-input human_input-гейта).
async function waitForApprovalGate(request, token, runId, timeoutMs = 30000) {
  const bearer = { Authorization: `Bearer ${token}` };
  const deadline = Date.now() + timeoutMs;
  for (;;) {
    const run = await unwrap(await request.get(`/api/runs/${runId}`, { headers: bearer }));
    if (run?.current_gate?.gate_kind === 'human_approval') {
      return run.current_gate.gate_id;
    }
    if (run?.status === 'failed' || run?.status === 'error') {
      throw new Error(`Run reached ${run.status} before approval gate: ${JSON.stringify(run?.error_message)}`);
    }
    if (Date.now() > deadline) {
      throw new Error(`Timed out waiting for approval gate; last status=${run?.status}`);
    }
    await new Promise((r) => setTimeout(r, 500));
  }
}

test.describe.serial('Suite D: gate rework + takeover (agent-less)', () => {
  const token = authToken();
  const bearer = { Authorization: `Bearer ${token}` };

  // D1: Rework на human_approval без агента — см. gate-actions-notes.md §1. Rework-переход на
  // ai-ноду не может стартовать: backend бросает PRE_ATTEMPT_SHA_NOT_FOUND для
  // ai-apply-approval-rework. На текущем контракте это атомарно отклоняет решение: run остаётся
  // waiting_gate на human-approval-review, current_gate остаётся открытым.
  test('D1: rework на human_approval → agent-less стенд отклоняет rework и оставляет gate открытым', async ({ page, request }) => {
    const { runId } = await setupSmokeRun(request);
    await submitInputGate(request, token, runId);
    const approvalGateId = await waitForApprovalGate(request, token, runId);

    await page.goto(`/#/run-console?runId=${runId}`);

    const reworkRail = page.getByRole('button', { name: 'Rework', exact: true });
    await expect(reworkRail).toBeVisible({ timeout: 30000 });
    await reworkRail.click();

    const drawer = page.locator('.ant-drawer');
    await expect(drawer).toBeVisible({ timeout: 15000 });
    await expect(drawer.getByText('Request Project Rework')).toBeVisible();
    await drawer.locator('textarea').first().fill('please improve Sample.java (e2e)');

    const runBeforeRework = await unwrap(await request.get(`/api/runs/${runId}`, { headers: bearer }));
    const reworkRes = await request.post(`/api/gates/${approvalGateId}/request-rework`, {
      headers: { ...bearer, 'Content-Type': 'application/json' },
      data: {
        expected_gate_version: runBeforeRework?.current_gate?.resource_version ?? 0,
        comment: '',
        instruction: 'please improve Sample.java (e2e)',
        keep_changes: true,
        session_policy: 'new_session',
        reviewed_artifact_version_ids: [],
      },
    });
    expect(reworkRes.status()).toBe(400);
    const reworkBody = await reworkRes.json();
    expect(reworkBody?.error?.message).toMatch(/PRE_ATTEMPT_SHA_NOT_FOUND/);

    // Ground truth: request отклонён, гейт остаётся открытым.
    await expect
      .poll(
        async () => {
          const res = await request.get(`/api/runs/${runId}`, { headers: bearer });
          const json = await res.json();
          const run = json?.data;
          return {
            status: run?.status,
            current_node_id: run?.current_node_id,
            has_gate: !!run?.current_gate,
          };
        },
        { timeout: 30000, intervals: [1000] },
      )
      .toEqual({ status: 'waiting_gate', current_node_id: 'human-approval-review', has_gate: true });

    await expect(page.getByText('Gate', { exact: true })).toBeVisible({ timeout: 15000 });
  });

  // D2: Human Takeover на human_approval — работает чисто без агента (takeover — человеческий путь).
  // См. gate-actions-notes.md §2: run.status становится выделенным значением "human_takeover",
  // current_gate.status -> "takeover_in_progress". Стабильно и сразу наблюдаемо, без polling-гонок.
  test('D2: takeover/start на human_approval → run.status = human_takeover, гейт в takeover-режиме', async ({ page, request }) => {
    const { runId } = await setupSmokeRun(request);
    await submitInputGate(request, token, runId);
    await waitForApprovalGate(request, token, runId);

    await page.goto(`/#/run-console?runId=${runId}`);

    const takeoverRail = page.getByRole('button', { name: 'Human Takeover' });
    await expect(takeoverRail).toBeVisible({ timeout: 30000 });
    await takeoverRail.click({ force: true });
    await page.getByRole('menuitem', { name: 'Browser Editor' }).click();

    // Выбор режима открывает Drawer «Human Takeover» с подтверждающей кнопкой «Start takeover»
    // (см. GateTakeoverPanel.jsx) — сам API-вызов takeover/start уходит только после этого
    // подтверждения.
    const takeoverDrawer = page.locator('.ant-drawer');
    await expect(takeoverDrawer).toBeVisible({ timeout: 15000 });
    const startTakeover = takeoverDrawer.getByRole('button', { name: 'Start takeover' });
    await expect(startTakeover).toBeVisible();
    await startTakeover.click();

    // Ground truth: выделенное run-level значение статуса, не переиспользующее waiting_gate/running.
    await expect
      .poll(
        async () => {
          const res = await request.get(`/api/runs/${runId}`, { headers: bearer });
          const json = await res.json();
          return json?.data?.status;
        },
        { timeout: 30000, intervals: [1000] },
      )
      .toBe('human_takeover');

    // UI-подтверждение: рейл гейта переключается на Pull Diff / End Takeover, current_gate.status
    // отражается в левой панели, доступна кнопка End Takeover (устойчивый DOM, без зависимости от тоста).
    await expect(page.getByRole('button', { name: 'End Takeover' })).toBeVisible({ timeout: 15000 });
    await expect(page.getByText('Human Takeover', { exact: true }).first()).toBeVisible();
  });
});
