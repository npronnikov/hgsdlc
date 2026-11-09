import { expect, test, type Locator, type Page } from '@playwright/test';
import { fileURLToPath } from 'node:url';
import { TESTIDS } from '../../frontend/src/shared/testids/testids';

const flowId = 'instruction-resizing';
const runId = 'instruction-resizing-run';
const gateId = 'instruction-resizing-gate';
const filePath = 'src/review.txt';
const fileContent = 'Review this first line.\nSecond line for selection.\nThird line.\n';
const kinds = ['ai', 'command', 'human_input', 'human_approval'] as const;
const envelope = (data: unknown) => ({ status: 'ok', data });

async function flowEditAction(page: Page): Promise<Locator> {
  await page.getByRole('button', { name: /^Actions/ }).click();
  return page.getByRole('menuitem', { name: /Edit$/ });
}

// Real application pages and CSS; only the relevant API responses are fixtures.
// The draft YAML must satisfy the live flow schema (POST /flows/validate is not mocked):
// title/canonical_name at flow level, routing_type for ai, execution_context + on_rework for gates,
// and a modifiable artifact_ref chain command → human_input for the input gate contract.
async function flowFixture(page: Page, locked = false) {
  let yaml = `id: ${flowId}\nversion: "0.1"\ncanonical_name: ${flowId}@0.1\ntitle: Instruction resizing\n`
    + `start_node_id: ai\nfailure_node_id: done\nnodes:\n`
    + `  - id: ai\n    type: ai\n    title: ai\n    instruction: Original ai instruction\n`
    + `    routing_type: static\n    execution_context: []\n    on_success:\n      transition: command\n`
    + `  - id: command\n    type: command\n    title: command\n    instruction: Original command instruction\n`
    + `    produced_artifacts:\n      - path: notes.md\n        scope: run\n        required: true\n`
    + `    on_success:\n      transition: human_input\n`
    + `  - id: human_input\n    type: human_input\n    title: human_input\n    instruction: Original human_input instruction\n`
    + `    execution_context:\n      - type: artifact_ref\n        path: notes.md\n        scope: run\n        required: true\n        modifiable: true\n        node_id: command\n`
    + `    produced_artifacts:\n      - path: notes.md\n        scope: run\n        required: true\n`
    + `    on_submit:\n      transition: human_approval\n    on_rework:\n      transition: command\n`
    + `  - id: human_approval\n    type: human_approval\n    title: human_approval\n    instruction: Original human_approval instruction\n`
    + `    execution_context: []\n    on_approve:\n      transition: done\n    on_rework:\n      transition: command\n`
    + `  - id: done\n    type: terminal\n    title: done\n    execution_context: []\n`;
  const saved: Record<string, unknown>[] = [];
  const data = () => ({ flow_id: flowId, flow_yaml: yaml, title: 'Instruction resizing',
    status: 'draft', version: '0.1', canonical_name: `${flowId}@0.1`, resource_version: 1,
    scope: 'organization', coding_agent: 'claude', start_node_id: 'ai', failure_node_id: 'done',
    publication_status: locked ? 'pending_approval' : undefined });
  await page.route(`**/api/flows/${flowId}{,/**}`, async (route) => {
    const path = new URL(route.request().url()).pathname;
    if (path.endsWith('/save')) {
      const body = route.request().postDataJSON();
      saved.push(body);
      yaml = body.flow_yaml;
      await route.fulfill({ json: envelope(data()) });
    } else {
      await route.fulfill({ json: envelope(path.endsWith('/versions') ? [data()] : data()) });
    }
  });
  await page.goto(`/#/flows/${flowId}`);
  await page.getByRole('tab', { name: 'Outline', exact: false }).click();
  await expect(page.getByRole('button', { name: 'Select node ai', exact: true })).toBeVisible();
  return saved;
}

async function selectInstruction(page: Page, kind: string) {
  await page.getByRole('button', { name: `Select node ${kind}`, exact: true }).click();
  await page.getByRole('tab', { name: 'Instruction', exact: true }).click();
  return page.locator('.node-inspector-instruction-editor:visible');
}

async function gateFixture(page: Page) {
  const submitted: Record<string, unknown>[] = [];
  const comments: Record<string, unknown>[] = [];
  const gate = { gate_id: gateId, run_id: runId, node_id: 'review', gate_kind: 'human_approval',
    status: 'awaiting_decision', resource_version: 3, payload: { user_instructions: 'Review the file.' } };
  const review = () => ({
    gate_id: gateId, run_id: runId, phase: 'AWAITING_ASSIGNEE_DECISION', gate_version: 3,
    assignee_role: 'TEAM_MEMBER', initial_verdict: null, initial_decision_payload: null, cycle: null, slots: [],
    permissions: { can_approve: true, can_rework: true, can_start_review: false, can_comment: true,
      can_review_decide: false, can_takeover: false, reviewer_role: null, reviewer_slot_id: null,
      reviewer_slot_version: null },
    gate: { ...gate, status: 'AWAITING_ASSIGNEE_DECISION' },
    final_decision: null, comment_summary: { count: comments.length, latest_created_at: null }, role_candidates: [],
  });
  await page.route(`**/api/runs/${runId}`, (route) => route.fulfill({ json: envelope({
    run_id: runId, status: 'waiting_gate', ai_session_mode: 'shared_run_session', current_gate: gate,
  }) }));
  await page.route(`**/api/runtime/gates/${gateId}{,/**}`, async (route) => {
    const path = new URL(route.request().url()).pathname;
    if (path.endsWith('/review-comments') && route.request().method() === 'POST') {
      const body = route.request().postDataJSON();
      comments.push({ id: `comment-${comments.length + 1}`, gate_id: gateId, review_cycle_id: null,
        author_user_id: 'u1', author_username: 'admin', author_display_name: null, author_role: 'TEAM_MEMBER',
        created_at: '2026-10-24T00:00:00Z', context_type: 'CODE', replies: [],
        repository_alias: body.repository_alias, file_path: body.file_path, diff_side: body.diff_side,
        base_sha: body.base_sha, head_sha: body.head_sha, range: body.range,
        selected_text: body.selected_text, body: body.body, client_request_id: body.client_request_id });
      await route.fulfill({ json: envelope(comments.at(-1)) });
    } else if (path.endsWith('/review-comments')) {
      await route.fulfill({ json: envelope(comments) });
    } else if (path.endsWith('/review')) {
      await route.fulfill({ json: envelope(review()) });
    } else await route.fallback();
  });
  await page.route(`**/api/gates/${gateId}/**`, async (route) => {
    const path = new URL(route.request().url()).pathname;
    if (path.endsWith('/request-rework')) {
      submitted.push(route.request().postDataJSON());
      await route.fulfill({ json: envelope({}) });
    } else if (path.endsWith('/diff')) {
      await route.fulfill({ json: envelope({ repository_alias: 'repo', file_path: filePath,
        base_sha: 'base', head_sha: 'head', original_content: '', modified_content: fileContent }) });
    } else if (path.endsWith('/changes')) {
      await route.fulfill({ json: envelope({
        git_changes: [{ path: filePath, status: 'added', added: 3, removed: 0, is_binary: false }],
        git_summary: { files_changed: 1, added_lines: 3, removed_lines: 0, status_label: 'Ready' },
        focus_file_path: filePath, review_base_head_sha: 'base', review_head_sha: 'head',
      }) });
    } else await route.fallback();
  });
  // Use the installed Monaco assets instead of depending on CDN availability.
  await page.route('https://cdn.jsdelivr.net/npm/monaco-editor@*/min/vs/**', (route) => {
    const asset = new URL(route.request().url()).pathname.split('/min/vs/')[1]!;
    return route.fulfill({ path: fileURLToPath(new URL(`../../frontend/node_modules/monaco-editor/min/vs/${asset}`, import.meta.url)),
      headers: { 'access-control-allow-origin': '*' } });
  });
  await page.goto(`/#/human-gate?runId=${runId}&gateId=${gateId}`);
  // Approval actions (approve/rework) live behind the "Actions" dropdown; its presence
  // confirms the /review permissions read finished.
  await expect(page.getByRole('button', { name: 'Actions' })).toBeVisible();
  return submitted;
}

async function openReworkDrawer(page: Page) {
  await page.getByRole('button', { name: 'Actions' }).click();
  await page.getByTestId(TESTIDS.gate.reworkOpen).click();
}

async function dragHeight(page: Page, field: Locator, delta: number) {
  await field.evaluate((element) => element.scrollIntoView({ block: 'end' }));
  const box = await field.boundingBox();
  expect(box).not.toBeNull();
  await page.mouse.move(box!.x + box!.width - 4, box!.y + box!.height - 4);
  await page.mouse.down();
  await page.mouse.move(box!.x + box!.width - 4, box!.y + box!.height - 4 + delta, { steps: 15 });
  // Measure before releasing the pointer: polling only the final size hides easing lag.
  const duringDrag = await field.evaluate((element) => ({
    renderedHeight: element.getBoundingClientRect().height,
    requestedHeight: Number.parseFloat((element as HTMLTextAreaElement).style.height),
    heightTransitions: element.getAnimations().filter((animation) =>
      animation instanceof CSSTransition && animation.transitionProperty === 'height').length,
  }));
  await page.mouse.up();
  expect(duringDrag.heightTransitions, 'native resize must not animate height').toBe(0);
  expect(Math.abs(duringDrag.renderedHeight - duringDrag.requestedHeight),
    'rendered height must follow the drag immediately').toBeLessThan(2);
}

async function settleField(field: Locator) {
  await expect(field).toBeVisible();
  await field.click();
  // Native popup scale animations can still affect descendants after a click.
  await field.evaluate(async (element) => {
    const pending: Promise<unknown>[] = [];
    for (let parent: Element | null = element; parent; parent = parent.parentElement) {
      for (const animation of parent.getAnimations()) {
        if (animation.effect?.getTiming().iterations !== Infinity) pending.push(animation.finished.catch(() => {}));
      }
    }
    await Promise.all(pending);
  });
}

async function verifyResize(page: Page, field: Locator) {
  await settleField(field);
  const initial = await field.boundingBox();
  const value = await field.inputValue();
  await dragHeight(page, field, 220);
  await expect.poll(async () => (await field.boundingBox())!.height).toBeGreaterThan(initial!.height + 170);
  const enlarged = (await field.boundingBox())!;
  expect(Math.abs(enlarged.width - initial!.width)).toBeLessThan(2);
  await expect(field).toHaveValue(value);
  const edited = `${value}\n${'long'.repeat(100)}\n${Array.from({ length: 30 }, (_, i) => `Instruction line ${i}`).join('\n')}`.trim();
  await field.fill(edited);
  await expect(field).toHaveValue(edited);
  expect(Math.abs((await field.boundingBox())!.height - enlarged.height)).toBeLessThan(2);
  expect(Math.abs((await field.boundingBox())!.width - initial!.width)).toBeLessThan(2);
  const screenshot = test.info().outputPath('instruction-enlarged.png');
  await field.screenshot({ path: screenshot });
  await test.info().attach('instruction-enlarged', { path: screenshot, contentType: 'image/png' });
  await dragHeight(page, field, -150);
  await expect.poll(async () => (await field.boundingBox())!.height).toBeLessThan(enlarged.height - 100);
  expect(await field.evaluate((element) => element.scrollHeight > element.clientHeight)).toBe(true);
  return edited;
}

// Rework requests on approval gates are review comments: select code, right-click, "Add review comment".
async function openReworkRequest(page: Page) {
  const editor = page.locator('.monaco-editor:visible').first();
  await expect(editor.locator('.view-lines')).toContainText('Review this first line.');
  await editor.click();
  // The playwright config pins a Windows Chrome UA, so Monaco always applies Windows key
  // bindings: Control+A is select-all on every host. ControlOrMeta would send Cmd+A on a
  // macOS host, which those Windows bindings do not map.
  await page.keyboard.press('Control+a');
  await editor.click({ button: 'right' });
  await page.locator('.human-gate-rework-context-menu').getByRole('button').click();
  const dialog = page.getByRole('dialog', { name: 'Add review comment', exact: true });
  await expect(dialog).toContainText(filePath);
  return dialog;
}

test.use({ viewport: { width: 1600, height: 1200 } });

test.beforeEach(async ({ page }) => {
  // Exercise the application's system-font fallback without external font/CDN timing.
  await page.route('https://fonts.googleapis.com/**', (route) => route.fulfill({ contentType: 'text/css', body: '' }));
});

for (const kind of kinds) {
  test(`instruction resize: flow ${kind}`, async ({ page }) => {
    const saved = await flowFixture(page);
    await (await flowEditAction(page)).click();
    const field = await selectInstruction(page, kind);
    const edited = await verifyResize(page, field);
    await page.getByRole('button', { name: 'Save', exact: true }).click();
    await expect.poll(() => saved.length).toBe(1);
    expect(saved[0]!.flow_yaml).not.toMatch(/instruction-textarea|height:|width:/);
    await page.reload();
    await page.getByRole('tab', { name: 'Outline', exact: false }).click();
    // Existing Flow serialization uses a YAML literal block with a final newline.
    await expect(await selectInstruction(page, kind)).toHaveValue(`${edited}\n`);
  });
}

test('instruction resize: general rework', async ({ page }) => {
  const submitted = await gateFixture(page);
  await openReworkDrawer(page);
  const edited = await verifyResize(page, page.getByTestId(TESTIDS.gate.reworkInstruction));
  await page.getByTestId(TESTIDS.gate.reworkConfirm).click();
  await expect.poll(() => submitted.length).toBe(1);
  expect(submitted[0]).toEqual({ expected_gate_version: 3, comment: '', instruction: edited,
    keep_changes: true, session_policy: 'resume_previous_session', reviewed_artifact_version_ids: [],
    review_comments_included: true });
});

test('instruction resize: rework comment', async ({ page }) => {
  const submitted = await gateFixture(page);
  const dialog = await openReworkRequest(page);
  const edited = await verifyResize(page, dialog.locator('textarea:visible'));
  await dialog.getByRole('button', { name: 'Save comment', exact: true }).click();
  await expect(dialog).not.toBeVisible();
  await openReworkDrawer(page);
  await page.getByTestId(TESTIDS.gate.reworkConfirm).click();
  await expect.poll(() => submitted.length).toBe(1);
  // Selected review comments compose into the rework instruction (manual instruction stays empty).
  const instruction = String(submitted[0]!.instruction);
  expect(instruction).toContain(`repo/${filePath} · HEAD · L1:1–L4:1`);
  expect(instruction).toContain(`• admin (TEAM_MEMBER): ${edited}`);
  expect(Object.keys(submitted[0]!).sort()).toEqual([
    'comment', 'expected_gate_version', 'instruction', 'keep_changes', 'review_comments_included',
    'reviewed_artifact_version_ids', 'session_policy',
  ]);
});

test('instruction resize: protected draft remains disabled', async ({ page }) => {
  await flowFixture(page, true);
  await expect(await flowEditAction(page)).toHaveAttribute('aria-disabled', 'true');
  await page.keyboard.press('Escape');
  for (const kind of kinds) await expect(await selectInstruction(page, kind)).toBeDisabled();
});

for (const kind of kinds) {
  test(`instruction resize: read-only flow ${kind} follows the pointer`, async ({ page }) => {
    await flowFixture(page);
    const field = await selectInstruction(page, kind);
    await expect(field).toBeDisabled();
    const value = await field.inputValue();
    const initial = (await field.boundingBox())!;
    await dragHeight(page, field, 220);
    expect((await field.boundingBox())!.height).toBeGreaterThan(initial.height + 200);
    await dragHeight(page, field, -150);
    expect((await field.boundingBox())!.height).toBeLessThan(initial.height + 100);
    await expect(field).toBeDisabled();
    await expect(field).toHaveValue(value);
  });
}

for (const container of ['inspector', 'drawer', 'modal']) {
  test(`instruction resize: short viewport ${container}`, async ({ page }) => {
    let field: Locator;
    let action: Locator;
    if (container === 'inspector') {
      await flowFixture(page);
      await (await flowEditAction(page)).click();
      field = await selectInstruction(page, 'command');
      action = page.getByRole('button', { name: 'Save', exact: true });
    } else {
      await gateFixture(page);
      if (container === 'drawer') {
        await openReworkDrawer(page);
        field = page.getByTestId(TESTIDS.gate.reworkInstruction);
        action = page.getByTestId(TESTIDS.gate.reworkConfirm);
      } else {
        const dialog = await openReworkRequest(page);
        field = dialog.locator('textarea:visible');
        action = dialog.getByRole('button', { name: 'Save comment', exact: true });
      }
    }
    await settleField(field);
    await field.fill('Long instruction without spaces: ' + 'abc'.repeat(800));
    const initial = (await field.boundingBox())!;
    await dragHeight(page, field, 650);
    await expect.poll(async () => (await field.boundingBox())!.height).toBeGreaterThan(initial.height + 600);
    await page.setViewportSize({ width: 1200, height: 560 });
    await field.evaluate((element) => element.scrollIntoView({ block: 'end' }));
    const enlarged = (await field.boundingBox())!;
    expect(enlarged.height).toBeGreaterThan(560);
    expect(enlarged.y + enlarged.height).toBeLessThanOrEqual(561);
    expect(enlarged.x + enlarged.width).toBeLessThanOrEqual(1200);
    await dragHeight(page, field, -300);
    await expect.poll(async () => (await field.boundingBox())!.height).toBeLessThan(enlarged.height - 250);
    await action.click({ trial: true });
    await expect(action).toBeInViewport();
    const screenshot = test.info().outputPath(`short-viewport-${container}.png`);
    await page.screenshot({ path: screenshot });
    await test.info().attach(`short-viewport-${container}`, { path: screenshot, contentType: 'image/png' });
  });
}
