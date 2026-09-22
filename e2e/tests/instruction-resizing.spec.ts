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

// Real application pages and CSS; only the relevant API responses are fixtures.
async function flowFixture(page: Page, locked = false) {
  let yaml = `id: ${flowId}\nversion: "0.1"\nstart_node_id: ai\nfailure_node_id: done\nnodes:\n`;
  for (const [index, kind] of kinds.entries()) {
    const route = kind === 'human_input' ? 'on_submit' : kind === 'human_approval' ? 'on_approve' : 'on_success';
    yaml += `  - id: ${kind}\n    type: ${kind}\n    title: ${kind}\n    instruction: Original ${kind} instruction\n    ${route}:\n      transition: ${kinds[index + 1] ?? 'done'}\n`;
  }
  yaml += '  - id: done\n    type: terminal\n';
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
  const gate = { gate_id: gateId, run_id: runId, node_id: 'review', gate_kind: 'human_approval',
    status: 'awaiting_decision', resource_version: 3, payload: { user_instructions: 'Review the file.' } };
  await page.route(`**/api/runs/${runId}`, (route) => route.fulfill({ json: envelope({
    run_id: runId, status: 'waiting_gate', ai_session_mode: 'shared_run_session', current_gate: gate,
  }) }));
  await page.route(`**/api/gates/${gateId}/**`, async (route) => {
    const path = new URL(route.request().url()).pathname;
    if (path.endsWith('/request-rework')) {
      submitted.push(route.request().postDataJSON());
      await route.fulfill({ json: envelope({}) });
    } else if (path.endsWith('/diff')) {
      await route.fulfill({ json: envelope({ original_content: '', modified_content: fileContent }) });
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
  await expect(page.getByTestId(TESTIDS.gate.reworkOpen)).toBeEnabled();
  return submitted;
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

async function openReworkRequest(page: Page, scope: string) {
  const editor = page.locator('.monaco-editor:visible').first();
  await expect(editor.locator('.view-lines')).toContainText('Review this first line.');
  await editor.click();
  if (scope === 'selection') await page.keyboard.press('ControlOrMeta+a');
  await editor.click({ button: 'right' });
  await page.locator('.human-gate-rework-context-menu').getByRole('button').click();
  const dialog = page.getByRole('dialog', { name: 'Request Rework', exact: true });
  await expect(dialog).toContainText(scope === 'selection' ? 'selected code fragment' : 'whole file');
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
    await page.getByRole('button', { name: 'Edit', exact: true }).click();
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
  await page.getByTestId(TESTIDS.gate.reworkOpen).click();
  const edited = await verifyResize(page, page.getByTestId(TESTIDS.gate.reworkInstruction));
  await page.getByTestId(TESTIDS.gate.reworkConfirm).click();
  await expect.poll(() => submitted.length).toBe(1);
  expect(submitted[0]).toEqual({ expected_gate_version: 3, comment: '', instruction: edited,
    keep_changes: true, session_policy: 'resume_previous_session', reviewed_artifact_version_ids: [] });
});

for (const scope of ['file', 'selection']) {
  test(`instruction resize: rework ${scope}`, async ({ page }) => {
    const submitted = await gateFixture(page);
    const dialog = await openReworkRequest(page, scope);
    const edited = await verifyResize(page, dialog.locator('textarea:visible'));
    await dialog.getByRole('button', { name: 'Add request', exact: true }).click();
    await expect(dialog).not.toBeVisible();
    await page.getByTestId(TESTIDS.gate.reworkOpen).click();
    await page.getByTestId(TESTIDS.gate.reworkConfirm).click();
    await expect.poll(() => submitted.length).toBe(1);
    const instruction = String(submitted[0]!.instruction);
    expect(instruction).toContain(`Path: ${filePath}\nScope: ${scope}\nInstruction: ${edited}`);
    if (scope === 'selection') {
      expect(instruction).toContain('Range: L1:C1 - L4:C1');
      expect(instruction).toContain(`Selected fragment:\n\x60\x60\x60\n${fileContent}`);
    }
    expect(Object.keys(submitted[0]!).sort()).toEqual([
      'comment', 'expected_gate_version', 'instruction', 'keep_changes', 'reviewed_artifact_version_ids', 'session_policy',
    ]);
  });
}

test('instruction resize: protected draft remains disabled', async ({ page }) => {
  await flowFixture(page, true);
  await expect(page.getByRole('button', { name: 'Edit', exact: true })).toBeDisabled();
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
      await page.getByRole('button', { name: 'Edit', exact: true }).click();
      field = await selectInstruction(page, 'command');
      action = page.getByRole('button', { name: 'Save', exact: true });
    } else {
      await gateFixture(page);
      if (container === 'drawer') {
        await page.getByTestId(TESTIDS.gate.reworkOpen).click();
        field = page.getByTestId(TESTIDS.gate.reworkInstruction);
        action = page.getByTestId(TESTIDS.gate.reworkConfirm);
      } else {
        const dialog = await openReworkRequest(page, 'selection');
        field = dialog.locator('textarea:visible');
        action = dialog.getByRole('button', { name: 'Add request', exact: true });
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
