import { randomUUID } from 'node:crypto';
import { expect, test, type APIRequestContext, type Browser } from '@playwright/test';
import { World } from '../fixtures/api-world';
import { GateConsole } from '../pages/GateConsole';

test.use({ actionTimeout: 15_000 });

type Review = {
  phase: string;
  assignee_role: string;
  cycle: { status: string } | null;
  slots: Array<{ reviewer_role: string; status: string }>;
};

async function reviewState(request: APIRequestContext, world: World, gateId: string): Promise<Review> {
  const response = await request.get(`/api/runtime/gates/${gateId}/review`, { headers: world.authHeaders() });
  expect(response.ok(), await response.text()).toBeTruthy();
  return ((await response.json()) as { data: Review }).data;
}

async function reviewJourney(browser: Browser, request: APIRequestContext, secondVerdict: 'approve' | 'rework') {
  const world = new World(request);
  const suffix = randomUUID().slice(0, 8);
  const users = {
    dev: `review_dev_${suffix}`,
    qa: `review_qa_${suffix}`,
    sa: `review_sa_${suffix}`,
  };
  await world.withProject();
  await world.importFlow('multi-review');
  for (const [role, username] of Object.entries(users)) {
    await world.withUser({ username, password: 'e2e-review-pass', teamRole: role.toUpperCase() });
  }
  await world.launchRun();
  const gateId = await world.waitForGate('human_approval');

  const asUser = async (username: string, act: (gate: GateConsole) => Promise<void>) => {
    const context = await browser.newContext({ storageState: await world.userStorageStatePath(username) });
    try {
      const page = await context.newPage();
      await page.goto(`/#/gate-approval?runId=${world.runId}&gateId=${gateId}`);
      await act(new GateConsole(page));
    } finally {
      await context.close();
    }
  };

  try {
    expect((await reviewState(request, world, gateId)).assignee_role).toBe('DEV');
    await asUser(users.dev, (gate) => gate.requestApprovalReview('DEV requests QA and SA review'));
    await expect.poll(async () => (await reviewState(request, world, gateId)).slots.map(slot => slot.reviewer_role))
      .toEqual(['QA', 'SA']);

    await asUser(users.qa, (gate) => gate.reviewDecision('approve', 'QA approved'));
    await expect.poll(async () => (await reviewState(request, world, gateId)).slots.map(slot => slot.status))
      .toEqual(['APPROVED', 'PENDING']);
    expect((await world.getRun()).status).toBe('waiting_gate');

    await asUser(users.sa, (gate) => gate.reviewDecision(secondVerdict, `SA ${secondVerdict}`));
    const finalStatus = secondVerdict === 'approve' ? 'COMPLETED_UNANIMOUS' : 'RETURNED_TO_ASSIGNEE';
    await expect.poll(async () => (await reviewState(request, world, gateId)).cycle?.status)
      .toBe(finalStatus);

    if (secondVerdict === 'rework') {
      await expect.poll(async () => (await reviewState(request, world, gateId)).phase)
        .toBe('AWAITING_FINAL_ASSIGNEE_DECISION');
      expect((await world.getRun()).status).toBe('waiting_gate');
      await asUser(users.dev, (gate) => gate.approve('DEV accepts after mixed review'));
    }
    await world.waitForStatus('completed', 60_000);
    expect((await reviewState(request, world, gateId)).phase).toBe('APPROVED');
  } finally {
    try {
      if (world.runId && (await world.getRun()).status === 'waiting_gate') await world.cancelRun();
    } catch {
      // Keep the original test failure when the request context has already closed.
    }
  }
}

test('DEV sends QA and SA a review; the run completes only after both approve', async ({ browser, request }) => {
  test.setTimeout(120_000);
  await reviewJourney(browser, request, 'approve');
});

test('mixed QA and SA verdicts return the final decision to DEV', async ({ browser, request }) => {
  test.setTimeout(120_000);
  await reviewJourney(browser, request, 'rework');
});
