import { expect, test, type Page } from '@playwright/test';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import type { editor } from '../../../frontend/node_modules/monaco-editor/esm/vs/editor/editor.api';
import { PERMISSION_KEYS } from '../../../frontend/src/shared/auth/types';

const monacoAssets = fileURLToPath(new URL('../../../frontend/node_modules/monaco-editor/min/vs/', import.meta.url));
const lines = (prefix: string, count = 100) => Array.from({ length: count }, (_, i) => `${prefix} line ${i}`).join('\n');
const scrollLineUpKey = process.platform === 'darwin' ? 'Control+PageUp' : 'Control+ArrowUp';
const scrollLineDownKey = process.platform === 'darwin' ? 'Control+PageDown' : 'Control+ArrowDown';
const cursorTopKey = process.platform === 'darwin' ? 'Meta+ArrowUp' : 'Control+Home';
const cursorBottomKey = process.platform === 'darwin' ? 'Meta+ArrowDown' : 'Control+End';

async function prepare(
  page: Page, debuggerView = false, running = true, stdout = lines('initial'),
  stdoutStream?: (offset: number) => string, stderr = lines('error'),
  legacyJson: boolean | 'unsupported' | 'missing' = false,
) {
  page.on('pageerror', error => console.error('pageerror:', error.message));
  page.on('console', message => { if (message.type() === 'error') console.error('browser:', message.text()); });
  const logs = { stdout, stderr, running, reads: { stdout: 0, stderr: 0 } };
  await page.addInitScript(() => {
    localStorage.setItem('authToken', 'ui-regression');
    localStorage.setItem('hg-i18n-lang', 'en');
  });
  // Serve the installed editor, without depending on a CDN or Internet access.
  await page.route(/https:\/\/cdn\.jsdelivr\.net\/npm\/monaco-editor@[^/]+\/min\/vs\/(.*)/, async route => {
    const suffix = new URL(route.request().url()).pathname.split('/min/vs/')[1];
    await route.fulfill({ path: path.join(monacoAssets, suffix) });
  });
  await page.route(/^http:\/\/127\.0\.0\.1:15173\/api\//, async route => {
    const url = new URL(route.request().url());
    const endpoint = url.pathname.replace('/api', '');
    let data: unknown = [];
    // AppShell блокирует раздел, если /auth/me не вернёт полный набор permissions.
    if (endpoint === '/auth/me') data = {
      username: 'ui-test', roles: ['ADMIN'],
      permissions: Object.fromEntries(PERMISSION_KEYS.map(key => [key, true])),
    };
    else if (endpoint === '/flows/log-flow') data = {
      flow_id: 'log-flow', canonical_name: 'log-flow@1.0', title: 'Log flow',
      flow_yaml: 'id: log-flow\nnodes:\n  - id: logger\n    type: command\n    command: echo logs\n',
    };
    else if (endpoint === '/flows/log-flow/versions') data = [{ version: '1.0', status: 'published', canonical_name: 'log-flow@1.0' }];
    else if (endpoint === '/runs/debug') data = [{ run_id: 'log-run', status: logs.running ? 'running' : 'succeeded' }];
    else if (endpoint === '/runs/log-run') data = {
      run_id: 'log-run', status: logs.running ? 'running' : 'succeeded', current_node_id: 'logger', flow_canonical_name: 'log-flow@1.0',
      flow_snapshot: { nodes: [{ id: 'logger', kind: 'command', title: 'Logger', command: 'echo logs' }], edges: [] },
    };
    else if (endpoint === '/runs/log-run/nodes') data = [{
      node_execution_id: 'attempt-1', node_id: 'logger', node_kind: 'command', status: logs.running ? 'running' : 'succeeded',
      attempt_no: 1, started_at: '2026-09-21T10:00:00Z',
    }];
    else if (endpoint.endsWith('/log')) {
      const source = url.searchParams.get('source') === 'stderr' ? 'stderr' : 'stdout';
      logs.reads[source]++;
      const text = logs[source];
      const offset = Number(url.searchParams.get('offset'));
      if (url.searchParams.get('stream') === 'true' && typeof legacyJson === 'string') {
        await route.fulfill({ status: legacyJson === 'unsupported' ? 501 : 404, body: '' });
        return;
      }
      if (source === 'stdout' && stdoutStream && url.searchParams.get('stream') === 'true') {
        await route.fulfill({ contentType: 'application/x-ndjson', body: stdoutStream(offset) });
        return;
      }
      // ASCII fixture, with the same byte cursor and record boundary as the Worker.
      const boundary = text.length - 3 * 1024 * 1024;
      const from = boundary > offset ? text.indexOf('\n', boundary - 1) + 1 : offset;
      const content = text.slice(from);
      const running = logs.running;
      if (!legacyJson && url.searchParams.get('stream') === 'true') {
        const frames = [];
        if (content) frames.push({ type: 'data', content, from, offset: text.length, running });
        frames.push({ type: 'end', content: '', offset: text.length, running, hasStderr: logs.stderr.length > 0 });
        await route.fulfill({ contentType: 'application/x-ndjson', body: frames.map(frame => JSON.stringify(frame)).join('\n') + '\n' });
        return;
      }
      data = { content, offset: text.length, running };
    } else if (endpoint.endsWith('/audit/count')) data = { count: 0 };
    else if (endpoint.endsWith('/audit/query')) data = { events: [] };
    else if (endpoint === '/settings/runtime') data = {};
    await route.fulfill({ json: { status: 'ok', data } });
  });
  if (debuggerView) {
    await page.goto('/#/flow-debug?flowId=log-flow&runId=log-run');
    await page.locator('.flow-debugger-right-column').getByText('logger', { exact: true }).click();
    await page.getByRole('tab', { name: 'Log', exact: true }).click();
  } else {
    await page.goto('/#/run-console?runId=log-run');
    await page.locator('.run-console-debug-exec-item').first().click();
  }
  await expect(page.locator('.node-detail-log-editor .monaco-editor')).toBeVisible({ timeout: 30000 });
  return logs;
}

async function metrics(page: Page) {
  return page.evaluate(() => {
    const monaco = (window as unknown as { monaco: { editor: { getEditors(): editor.IStandaloneCodeEditor[] } } }).monaco;
    const instance = monaco.editor.getEditors().find(e => e.getDomNode()?.closest('.node-detail-log-editor'))!;
    const model = instance.getModel()!;
    const line = model.getLineCount();
    const end = instance.getScrolledVisiblePosition({ lineNumber: line, column: model.getLineMaxColumn(line) });
    const height = instance.getLayoutInfo().height;
    return {
      value: model.getValue(), top: instance.getScrollTop(), height,
      gap: instance.getScrollHeight() - instance.getScrollTop() - height,
      endVisible: !!end && end.top >= 0 && end.top + end.height <= height + 1,
      selection: instance.getSelection(),
    };
  });
}

test('uses the old endpoint only on explicit lack of support', async ({ page }) => {
  const logs = await prepare(page, false, false, lines('old worker'), undefined, '', 'unsupported');
  await expect.poll(async () => (await metrics(page)).value).toBe(logs.stdout);
  expect(logs.reads.stdout).toBe(2);
});

test('never retries a missing attempt through the old endpoint', async ({ page }) => {
  const logs = await prepare(page, false, false, '', undefined, '', 'missing');
  await expect(page.locator('.node-detail-log-notice[role="alert"]')).toBeVisible();
  expect(logs.reads.stdout).toBe(1);
});

test('reads a legacy JSON envelope without probing stderr or repeating a completed request', async ({ page }) => {
  const logs = await prepare(page, false, false, lines('legacy'), undefined, lines('error'), true);
  await expect.poll(async () => (await metrics(page)).value).toBe(logs.stdout);
  await expectTail(page);
  expect(logs.reads).toEqual({ stdout: 1, stderr: 0 });
  await page.getByText('Stderr', { exact: true }).click();
  await expect.poll(async () => (await metrics(page)).value).toBe(logs.stderr);
  expect(logs.reads).toEqual({ stdout: 1, stderr: 1 });
});

test('stops polling after a stable terminal snapshot and keeps the final text', async ({ page }) => {
  const logs = await prepare(page, false, true, lines('live'));
  await expectTail(page);
  const initialReads = logs.reads.stdout;
  logs.stdout += '\nTERMINAL-LINE';
  logs.running = false;
  await expect.poll(async () => (await metrics(page)).value).toBe(logs.stdout);
  await expect.poll(() => logs.reads.stdout).toBe(initialReads + 2);
  // One normal idle interval must elapse without a background read.
  await page.waitForTimeout(5500);
  expect(logs.reads.stdout).toBe(initialReads + 2);
  expect(logs.reads.stderr).toBe(0);
});

test('discovers late stderr without downloading it and polls only the selected source', async ({ page }) => {
  const logs = await prepare(page, false, true, lines('initial'), undefined, '');
  await expectTail(page);
  await expect(page.getByText('Stderr', { exact: true })).toHaveCount(0);
  logs.stderr = lines('late');
  await expect(page.getByText('Stderr', { exact: true })).toBeVisible({ timeout: 8000 });
  expect(logs.reads.stderr).toBe(0);
  await page.getByText('Stderr', { exact: true }).click();
  await expect.poll(async () => (await metrics(page)).value).toBe(logs.stderr);
  const previous = logs.reads.stdout;
  logs.stderr += '\nnew stderr';
  await expect.poll(async () => (await metrics(page)).value.endsWith('new stderr')).toBe(true);
  expect(logs.reads.stdout).toBe(previous);
  await page.getByText('Stdout', { exact: true }).click();
  await expect.poll(async () => (await metrics(page)).value).toBe(logs.stdout);
});

test('retains accepted frames across premature EOF and resumes after manual retry', async ({ page }) => {
  const calls: number[] = [];
  await prepare(page, false, false, '', (offset) => {
    calls.push(offset);
    if (calls.length === 1) {
      return '{"type":"data","content":"first","offset":12,"running":false}\n{"type":"data","content":"unconfirmed';
    }
    if (calls.length <= 4) return '';
    return '{"type":"data","content":" second","from":12,"offset":19,"running":false}\n'
      + '{"type":"end","content":"","from":19,"offset":19,"size":19,"running":false,"complete":true}\n';
  });
  await expect.poll(async () => (await metrics(page)).value).toBe('first');
  const alert = page.locator('.node-detail-log-notice[role="alert"]');
  await expect(alert).toContainText('Could not finish reading the log.', { timeout: 22000 });
  expect(calls).toEqual([0, 12, 12, 12]);
  await alert.getByRole('button', { name: 'Retry' }).click();
  await expect.poll(async () => (await metrics(page)).value).toBe('first second');
  await expect(alert).toHaveCount(0);
  expect(calls).toEqual([0, 12, 12, 12, 12]);
});

test('explains why an oversized agent record leaves the editor empty', async ({ page }) => {
  await prepare(page, false, false, '', () =>
    '{"type":"end","hasStderr":true,"content":"","from":4000000,"offset":4000000,"size":4000000,"running":false,"complete":true,"oversizedEvent":true}\n');
  await expect(page.locator('.node-detail-log-notice')).toContainText('An AI event larger than 3 MiB was skipped');
  await expect.poll(async () => (await metrics(page)).value).toBe('');
  await page.getByText('Stderr', { exact: true }).click();
  await expect(page.locator('.node-detail-log-notice')).toHaveCount(0);
});

test('shows a fixed notice on opening a completed large log only for the trimmed source', async ({ page }) => {
  const end = lines('tail') + '\nLAST-RECORD';
  await prepare(page, false, false, 'a'.repeat(3 * 1024 * 1024) + '\n' + end);
  const notice = page.locator('.node-detail-log-notice');
  await expect(notice).toHaveText('Log exceeds 3 MiB. Only the end of the file is shown.');
  await expect.poll(async () => (await metrics(page)).value).toBe(end);
  await expectTail(page);
  const top = (await notice.boundingBox())!.y;
  await page.locator('.node-detail-log-editor').hover();
  await page.mouse.wheel(0, -500);
  await expect.poll(async () => (await metrics(page)).gap).toBeGreaterThan(0);
  expect((await notice.boundingBox())!.y).toBe(top);
  await page.getByText('Stderr', { exact: true }).click();
  await expect(notice).toHaveCount(0);
  await page.getByText('Stdout', { exact: true }).click();
  await expect(notice).toBeVisible();
});

test('keeps a large tail stable while reading history and replaces it on jump', async ({ page }) => {
  const logs = await prepare(page);
  await expectTail(page);
  await expect(page.locator('.node-detail-log-notice')).toHaveCount(0);
  logs.stdout = 'a'.repeat(3 * 1024 * 1024) + '\n' + lines('new window') + '\nWINDOW-END';
  await expect.poll(async () => (await metrics(page)).value.endsWith('WINDOW-END')).toBe(true);
  await expect(page.getByText(/Only the end of the file is shown/)).toBeVisible();
  await expectTail(page);
  await page.locator('.node-detail-log-editor').hover();
  await page.mouse.wheel(0, -500);
  const jump = page.getByRole('button', { name: 'Jump to end of log', exact: true });
  await expect(jump).toBeVisible();
  const before = await metrics(page);
  logs.stdout += '\n' + 'b'.repeat(3 * 1024 * 1024) + '\n' + lines('latest') + '\nLATEST-END';
  await expect(page.getByText(/Updates paused/)).toBeVisible({ timeout: 8000 });
  expect((await metrics(page)).value).toBe(before.value);
  await page.getByRole('button', { name: 'Show latest' }).click();
  await expect.poll(async () => (await metrics(page)).value).toBe(lines('latest') + '\nLATEST-END');
  await expectTail(page);
});

test('renders stdout before the final stream frame arrives', async ({ page }) => {
  await page.addInitScript(() => {
    const original = window.fetch;
    window.fetch = async (input, init) => {
      const url = new URL(input instanceof Request ? input.url : String(input), location.href);
      if (!url.pathname.endsWith('/log') || url.searchParams.get('source') !== 'stdout'
          || url.searchParams.get('stream') !== 'true') return original(input, init);
      const encoder = new TextEncoder();
      const body = new ReadableStream({
        start(controller) {
          const first = encoder.encode(JSON.stringify({ type: 'data', content: 'начало', offset: 12, running: false }) + '\n');
          controller.enqueue(first.slice(0, first.length - 7));
          controller.enqueue(first.slice(first.length - 7));
          window.addEventListener('finish-log', () => {
            const block = ('x'.repeat(127) + '\n').repeat(2048);
            let offset = 12;
            for (let i = 0; i < 12; i++) {
              const from = offset;
              // The first frame already contains 12 UTF-8 bytes.
              const content = i === 0 ? block.slice(12) : block;
              offset += content.length;
              controller.enqueue(encoder.encode(JSON.stringify({ type: 'data', content, from, offset, running: false }) + '\n'));
            }
            controller.enqueue(encoder.encode(JSON.stringify({ type: 'end', content: '', offset, running: false }) + '\n'));
            controller.close();
          }, { once: true });
        },
      });
      return new Response(body, { headers: { 'Content-Type': 'application/x-ndjson' } });
    };
  });
  await prepare(page, false, false);
  await expect.poll(async () => (await metrics(page)).value).toBe('начало');
  await page.evaluate(() => window.dispatchEvent(new Event('finish-log')));
  await expect.poll(() => page.evaluate(() => {
    const monaco = (window as unknown as { monaco: { editor: { getEditors(): editor.IStandaloneCodeEditor[] } } }).monaco;
    const instance = monaco.editor.getEditors().find(e => e.getDomNode()?.closest('.node-detail-log-editor'));
    return instance?.getValue() === 'начало' + ('x'.repeat(127) + '\n').repeat(2048 * 12).slice(12);
  }), { timeout: 15000 }).toBe(true);
  await expect(page.locator('.node-detail-log-notice')).toHaveCount(0);
});

test('follows successive large chunks to their actual end', async ({ page }) => {
  const logs = await prepare(page);
  for (let i = 0; i < 3; i++) {
    logs.stdout += '\n' + lines(`chunk-${i}`) + `\nEND-${i}`;
    await expect.poll(async () => (await metrics(page)).value.endsWith(`END-${i}`)).toBe(true);
  }
  await expectTail(page);
  const result = await metrics(page);
  await test.info().attach('scroll-metrics', { body: JSON.stringify(result, null, 2), contentType: 'application/json' });
  expect(result.gap).toBeLessThanOrEqual(1);
  expect(result.endVisible).toBe(true);
});

async function expectTail(page: Page) {
  await expect.poll(async () => {
    const result = await metrics(page);
    return result.gap <= 1 && result.endVisible;
  }).toBe(true);
}

async function settleScroll(page: Page) {
  await page.evaluate(() => new Promise<void>(resolve => {
    requestAnimationFrame(() => requestAnimationFrame(() => resolve()));
  }));
}

for (const scenario of [
  { name: 'running console', debuggerView: false, running: true },
  { name: 'completed console', debuggerView: false, running: false },
  { name: 'running debugger', debuggerView: true, running: true },
]) {
  test(`pauses on the first keyboard scroll of one line in ${scenario.name}`, async ({ page }) => {
    const logs = await prepare(page, scenario.debuggerView, scenario.running);
    await expectTail(page);
    await page.locator('.node-detail-log-editor .monaco-editor').click({ position: { x: 120, y: 50 } });
    await page.keyboard.press(cursorBottomKey);
    await expectTail(page);
    const before = await metrics(page);
    await page.keyboard.press(scrollLineUpKey);
    await settleScroll(page);
    const after = await metrics(page);
    expect(after.gap).toBeGreaterThan(0);
    expect(after.top).toBeLessThan(before.top);
    const jump = page.getByRole('button', { name: 'Jump to end of log', exact: true });
    await expect(jump).toBeVisible();
    if (!scenario.running) {
      await page.keyboard.press(scrollLineUpKey);
      await page.keyboard.press(scrollLineDownKey);
      await settleScroll(page);
      expect((await metrics(page)).top).toBe(after.top);
      await expect(jump).toBeVisible();
    }
    await page.screenshot({ path: test.info().outputPath('first-upward-step.png') });

    async function appendAndWaitForDisplay(text: string) {
      const reads = logs.reads.stdout;
      logs.stdout += text;
      // Allow the next poll to start before timing the editor update.
      await expect.poll(() => logs.reads.stdout).toBeGreaterThan(reads);
      await expect.poll(async () => (await metrics(page)).value.endsWith(text)).toBe(true);
    }

    if (scenario.running) {
      await appendAndWaitForDisplay('\n' + lines('after small scroll') + '\nSMALL-SCROLL-END');
      await settleScroll(page);
      expect((await metrics(page)).top).toBe(after.top);
      expect((await metrics(page)).selection).toEqual(after.selection);
    }
    await page.keyboard.press(scrollLineUpKey);
    await settleScroll(page);
    expect((await metrics(page)).top).toBeLessThan(after.top);
    await expect(jump).toBeVisible();
    await page.keyboard.press(cursorBottomKey);
    await expectTail(page);
    await expect(jump).toBeHidden();
    await page.keyboard.press(scrollLineUpKey);
    await expect(jump).toBeVisible();
    await jump.click();
    await expectTail(page);
    if (scenario.running) {
      await appendAndWaitForDisplay('\nRESUMED-END');
      await expectTail(page);
    }
  });
}

test('preserves sub-line movements without snapping on reversing downward near the end', async ({ page }) => {
  await prepare(page);
  await expectTail(page);
  const bottom = (await metrics(page)).top;
  const jump = page.getByRole('button', { name: 'Jump to end of log', exact: true });
  // Exact geometry coverage complements native keyboard/wheel/scrollbar tests.
  // Monaco normalizes small mouse.wheel deltas, so those cannot prove pixel steps.
  async function moveTo(top: number) {
    await page.evaluate(top => {
      const monaco = (window as unknown as { monaco: { editor: { getEditors(): editor.IStandaloneCodeEditor[]; ScrollType: { Immediate: number } } } }).monaco;
      const instance = monaco.editor.getEditors().find(e => e.getDomNode()?.closest('.node-detail-log-editor'))!;
      instance.setScrollTop(top, monaco.editor.ScrollType.Immediate);
    }, top);
    await settleScroll(page);
  }
  for (const distance of [1, 3, 5]) {
    await moveTo(bottom - distance);
    expect((await metrics(page)).top).toBe(bottom - distance);
    await expect(jump).toBeVisible();
  }
  await moveTo(bottom - 4);
  expect((await metrics(page)).top).toBe(bottom - 4);
  await expect(jump).toBeVisible();
  await moveTo(bottom);
  await expectTail(page);
  await expect(jump).toBeHidden();
});

for (const theme of ['light', 'dark']) {
  test(`floating end button uses the reference geometry in ${theme} theme`, async ({ page }) => {
    await page.addInitScript(theme => localStorage.setItem('hg-theme-mode', theme), theme);
    await prepare(page, false, false);
    await expectTail(page);
    const viewer = page.locator('.node-detail-log-editor');
    const jump = page.getByRole('button', { name: 'Jump to end of log', exact: true });
    await expect(jump).toBeHidden();
    const original = await viewer.boundingBox();
    await expect(page.locator('.node-detail-log-viewer .node-detail-log-controls')).toHaveCount(0);
    await expect(page.locator('.node-detail-tabs > .ant-tabs-nav .node-detail-log-controls')).toBeVisible();
    await viewer.locator('.monaco-editor').click({ position: { x: 120, y: 50 } });
    await page.keyboard.press(cursorBottomKey);
    await page.keyboard.press(scrollLineUpKey);
    await expect(jump).toBeVisible();
    await expect(jump).toHaveCSS('transform', 'matrix(1, 0, 0, 1, 0, 0)');
    expect((await viewer.boundingBox())!.height).toBe(original!.height);
    const bounds = (await jump.boundingBox())!;
    const face = jump.locator('.node-detail-log-jump-face');
    const visual = (await face.boundingBox())!;
    const rail = (await viewer.locator('.monaco-scrollable-element.editor-scrollable > .scrollbar.vertical').boundingBox())!;
    expect(bounds.width).toBe(40);
    expect(bounds.height).toBe(40);
    expect(visual.width).toBe(32);
    expect(visual.height).toBe(32);
    expect(rail.x - visual.x - visual.width).toBeCloseTo(16, 0);
    expect(original!.y + original!.height - visual.y - visual.height).toBeCloseTo(16, 0);
    expect(bounds.x + bounds.width).toBeLessThan(rail.x);
    await page.screenshot({ path: test.info().outputPath(`floating-${theme}.png`) });
    const normalColor = await face.evaluate(el => getComputedStyle(el).backgroundColor);
    await jump.hover();
    await expect(page.getByRole('tooltip')).toHaveText('Jump to end of log');
    await expect(page.locator('.node-log-jump-tooltip')).toHaveCSS('opacity', '1');
    await page.screenshot({ path: test.info().outputPath(`tooltip-${theme}.png`) });
    expect(await face.evaluate(el => getComputedStyle(el).backgroundColor)).not.toBe(normalColor);
    await page.mouse.down();
    const pressedColor = await face.evaluate(el => getComputedStyle(el).backgroundColor);
    expect(pressedColor).not.toBe(normalColor);
    await page.mouse.move(0, 0);
    await page.mouse.up();
    await jump.focus();
    // Enter keyboard modality: programmatic focus after mouse input deliberately
    // does not match :focus-visible in Chromium.
    await page.keyboard.press('Tab');
    await page.keyboard.press('Shift+Tab');
    await expect(jump).toBeFocused();
    await expect(jump).toHaveCSS('outline-style', 'solid');
    await jump.press('Enter');
    await expectTail(page);
    await expect(jump).toBeHidden();
    expect(await page.evaluate(() => {
      const monaco = (window as unknown as { monaco: { editor: { getEditors(): editor.IStandaloneCodeEditor[] } } }).monaco;
      return monaco.editor.getEditors().find(e => e.getDomNode()?.closest('.node-detail-log-editor'))!.hasTextFocus();
    })).toBe(true);
    await page.getByRole('tab', { name: 'Info', exact: true }).click();
    await expect(page.locator('.node-detail-log-controls-host')).toBeEmpty();
  });
}

test('follows wrapped lines, resize, hidden layout and final output in both sources', async ({ page }) => {
  const logs = await prepare(page);
  await expectTail(page);
  logs.stdout += '\n' + 'wrapped '.repeat(2000) + 'WRAPPED-END';
  await expect.poll(async () => (await metrics(page)).value.endsWith('WRAPPED-END')).toBe(true);
  await expectTail(page);
  // The model line count stays the same while visual lines are appended.
  logs.stdout += ' continued'.repeat(2000) + 'CONTINUED-END';
  await expect.poll(async () => (await metrics(page)).value.endsWith('CONTINUED-END')).toBe(true);
  await expectTail(page);
  await page.setViewportSize({ width: 1050, height: 760 });
  await expectTail(page);
  await page.locator('.node-detail-log-viewer').evaluate(el => { (el as HTMLElement).style.display = 'none'; });
  logs.stdout += '\n' + lines('hidden') + '\nHIDDEN-END';
  await expect.poll(async () => (await metrics(page)).value.endsWith('HIDDEN-END')).toBe(true);
  await page.locator('.node-detail-log-viewer').evaluate(el => { (el as HTMLElement).style.display = ''; });
  await expectTail(page);
  await page.getByText('Stderr', { exact: true }).click();
  await expect.poll(async () => (await metrics(page)).value.startsWith('error')).toBe(true);
  await expectTail(page);
  // Idle stderr polls every 5 s. Verify the response and rendering separately.
  const previousOffset = logs.stderr.length;
  const finalError = page.waitForResponse(response => {
    const url = new URL(response.url());
    return url.pathname.endsWith('/log') && url.searchParams.get('source') === 'stderr'
      && url.searchParams.get('offset') === String(previousOffset);
  }, { timeout: 7000 });
  logs.stderr += '\n' + lines('final error') + '\nFINAL-ERROR';
  logs.running = false;
  expect(await (await finalError).text()).toContain('FINAL-ERROR');
  await expect.poll(async () => (await metrics(page)).value.endsWith('FINAL-ERROR')).toBe(true);
  await expectTail(page);
  await page.getByText('Stdout', { exact: true }).click();
  await expect.poll(async () => (await metrics(page)).value.endsWith('HIDDEN-END')).toBe(true);
  await expectTail(page);
  await page.screenshot({ path: test.info().outputPath('following.png') });
});

test('preserves history and selection, resumes by keyboard button and manual scrollbar', async ({ page }) => {
  const logs = await prepare(page);
  await expectTail(page);
  await page.locator('.node-detail-log-editor').hover();
  await page.mouse.wheel(0, -500);
  const jump = page.getByRole('button', { name: 'Jump to end of log', exact: true });
  await expect(jump).toBeVisible();
  await page.evaluate(() => {
    const instance = (window as unknown as { monaco: { editor: { getEditors(): editor.IStandaloneCodeEditor[] } } })
      .monaco.editor.getEditors().find(e => e.getDomNode()?.closest('.node-detail-log-editor'))!;
    instance.setSelection({ startLineNumber: 70, startColumn: 1, endLineNumber: 70, endColumn: 8 });
  });
  const before = await metrics(page);
  logs.stdout += '\n' + lines('history update') + '\nHISTORY-END';
  await expect.poll(async () => (await metrics(page)).value.endsWith('HISTORY-END')).toBe(true);
  expect((await metrics(page)).top).toBe(before.top);
  expect((await metrics(page)).selection).toEqual(before.selection);
  await page.screenshot({ path: test.info().outputPath('history.png') });
  await jump.focus();
  await page.keyboard.press('Enter');
  await expectTail(page);
  // Exercise Monaco keyboard navigation, not a programmatic scroll API.
  await page.locator('.node-detail-log-editor .monaco-editor').click({ position: { x: 120, y: 50 } });
  await page.keyboard.press(cursorTopKey);
  await expect(jump).toBeVisible();
  await page.keyboard.press(cursorBottomKey);
  await expect(jump).toBeHidden();
  logs.stdout += '\nKEYBOARD-END';
  await expect.poll(async () => (await metrics(page)).value.endsWith('KEYBOARD-END')).toBe(true);
  await expectTail(page);
  // Drag the actual scrollbar thumb up and back down.
  const track = page.locator('.node-detail-log-editor .monaco-scrollable-element.editor-scrollable > .scrollbar.vertical');
  const thumb = track.locator('.slider');
  let box = (await thumb.boundingBox())!;
  const rail = (await track.boundingBox())!;
  await page.mouse.move(box.x + box.width / 2, box.y + box.height / 2);
  await page.mouse.down();
  await page.mouse.move(box.x + box.width / 2, rail.y + rail.height / 2, { steps: 6 });
  await page.mouse.up();
  await expect(jump).toBeVisible();
  box = (await thumb.boundingBox())!;
  await page.mouse.move(box.x + box.width / 2, box.y + box.height / 2);
  await page.mouse.down();
  await page.mouse.move(box.x + box.width / 2, rail.y + rail.height, { steps: 6 });
  await page.mouse.up();
  await expect(jump).toBeHidden();
  logs.stdout += '\nSCROLLBAR-END';
  await expect.poll(async () => (await metrics(page)).value.endsWith('SCROLLBAR-END')).toBe(true);
  await expectTail(page);
});

test('uses the same behavior in the flow debugger and leaves other tabs alone', async ({ page }) => {
  const logs = await prepare(page, true);
  await expectTail(page);
  logs.stdout += '\n' + lines('debugger') + '\nDEBUGGER-END';
  await expect.poll(async () => (await metrics(page)).value.endsWith('DEBUGGER-END')).toBe(true);
  await expectTail(page);
  await page.locator('.node-detail-log-editor').hover();
  await page.mouse.wheel(0, -400);
  const jump = page.getByRole('button', { name: 'Jump to end of log', exact: true });
  await expect(jump).toBeVisible();
  const before = (await metrics(page)).top;
  logs.stdout += '\nDEBUGGER-HISTORY-END';
  await expect.poll(async () => (await metrics(page)).value.endsWith('DEBUGGER-HISTORY-END')).toBe(true);
  expect((await metrics(page)).top).toBe(before);
  await jump.click();
  await expectTail(page);
  await page.screenshot({ path: test.info().outputPath('debugger.png') });
  await page.getByRole('tab', { name: 'Info', exact: true }).click();
  await expect(page.locator('.node-detail-log-editor')).toBeHidden();
  await expect(page.getByRole('tab', { name: 'Info', exact: true })).toHaveAttribute('aria-selected', 'true');
  logs.stdout += '\nINACTIVE-TAB-END';
  await page.getByRole('tab', { name: 'Log', exact: true }).click();
  await expect.poll(async () => (await metrics(page)).value.endsWith('INACTIVE-TAB-END')).toBe(true);
  await expectTail(page);
});

test('keeps following paused when increasing the panel height clamps the scrollbar', async ({ page }) => {
  const logs = await prepare(page);
  await expectTail(page);
  await page.locator('.node-detail-log-editor').hover();
  await page.mouse.wheel(0, -60);
  const jump = page.getByRole('button', { name: 'Jump to end of log', exact: true });
  await expect(jump).toBeVisible();
  await page.setViewportSize({ width: 1440, height: 1600 });
  await page.getByRole('separator', { name: 'Resize information panel' }).press('End');
  await expect.poll(async () => (await metrics(page)).gap).toBeLessThanOrEqual(1);
  await expect(jump).toBeHidden();
  const before = (await metrics(page)).top;
  logs.stdout += '\n' + lines('after resize') + '\nRESIZED-END';
  await expect.poll(async () => (await metrics(page)).value.endsWith('RESIZED-END')).toBe(true);
  expect((await metrics(page)).top).toBe(before);
  await expect(jump).toBeVisible();
});

async function setLogTop(page: Page, top: number) {
  await page.evaluate(top => {
    const monaco = (window as unknown as { monaco: { editor: { getEditors(): editor.IStandaloneCodeEditor[]; ScrollType: { Immediate: number } } } }).monaco;
    monaco.editor.getEditors().find(e => e.getDomNode()?.closest('.node-detail-log-editor'))!
      .setScrollTop(top, monaco.editor.ScrollType.Immediate);
  }, top);
  await settleScroll(page);
}

test('animates both visibility directions and reverses without intercepting hidden input', async ({ page }) => {
  await prepare(page, false, false);
  await expectTail(page);
  const bottom = (await metrics(page)).top;
  const jump = page.locator('.node-detail-log-jump');
  await setLogTop(page, bottom - 100);
  // Переход стартует после асинхронного React-ререндера: без ожидания проба берётся
  // до применения класса и видит пустой список анимаций (под нагрузкой — регулярно).
  const entry = await jump.evaluate(async el => {
    const deadline = performance.now() + 5000;
    let transitions = el.getAnimations() as CSSTransition[];
    while (!transitions.some(a => a.playState === 'running') && performance.now() < deadline) {
      await new Promise(resolve => requestAnimationFrame(resolve));
      transitions = el.getAnimations() as CSSTransition[];
    }
    for (const animation of transitions) { animation.pause(); animation.currentTime = 80; }
    return { properties: transitions.map(a => a.transitionProperty), opacity: Number(getComputedStyle(el).opacity) };
  });
  expect(entry.properties).toEqual(expect.arrayContaining(['opacity', 'transform']));
  expect(entry.opacity).toBeGreaterThan(0);
  expect(entry.opacity).toBeLessThan(1);
  await jump.evaluate(el => el.getAnimations().forEach(animation => animation.finish()));
  await jump.focus();
  await setLogTop(page, bottom);
  const exit = await jump.evaluate(async el => {
    const deadline = performance.now() + 5000;
    let transitions = el.getAnimations() as CSSTransition[];
    while (!transitions.some(a => a.playState === 'running') && performance.now() < deadline) {
      await new Promise(resolve => requestAnimationFrame(resolve));
      transitions = el.getAnimations() as CSSTransition[];
    }
    for (const animation of transitions) { animation.pause(); animation.currentTime = 80; }
    return { opacity: Number(getComputedStyle(el).opacity), pointer: getComputedStyle(el).pointerEvents, tabIndex: (el as HTMLElement).tabIndex };
  });
  expect(exit.opacity).toBeGreaterThan(0);
  expect(exit.opacity).toBeLessThan(1);
  expect(exit.pointer).toBe('none');
  expect(exit.tabIndex).toBe(-1);
  expect(await page.locator('.node-detail-log-editor .monaco-editor').evaluate(el => el.contains(document.activeElement))).toBe(true);
  await setLogTop(page, bottom - 100);
  await setLogTop(page, bottom);
  await setLogTop(page, bottom - 100);
  await expect(jump).toHaveCSS('opacity', '1');
  await expect(jump).toHaveCSS('visibility', 'visible');
  expect((await metrics(page)).top).toBe(bottom - 100);
  await setLogTop(page, bottom);
  await expect(jump).toBeHidden();
  expect(await jump.evaluate(el => {
    const rect = el.getBoundingClientRect();
    return el.contains(document.elementFromPoint(rect.x + 20, rect.y + 20));
  })).toBe(false);
});

test('cancels hidden tooltip timers and allows hovering and dismissing the popup', async ({ page }) => {
  await prepare(page, false, false);
  await expectTail(page);
  await page.evaluate(() => {
    document.addEventListener('transitionrun', event => {
      if ((event.target as Element).classList.contains('node-log-jump-tooltip')) {
        document.documentElement.dataset.logTooltipMotion =
          `${document.documentElement.dataset.logTooltipMotion ?? ''} ${event.propertyName}`;
      }
    });
  });
  const bottom = (await metrics(page)).top;
  const jump = page.getByRole('button', { name: 'Jump to end of log', exact: true });
  const tooltip = page.getByRole('tooltip');
  await setLogTop(page, bottom - 100);
  await jump.hover();
  await expect(tooltip).toBeHidden();
  await setLogTop(page, bottom);
  await page.mouse.move(0, 0);
  await setLogTop(page, bottom - 100);
  // Observe past the old delay to detect a stale popup, not merely immediate absence.
  await page.waitForTimeout(2200);
  await expect(tooltip).toBeHidden();
  await jump.hover();
  await expect(tooltip).toBeVisible();
  await expect(page.locator('html')).toHaveAttribute('data-log-tooltip-motion', /opacity/);
  await expect(page.locator('html')).toHaveAttribute('data-log-tooltip-motion', /transform/);
  await tooltip.hover();
  await expect(tooltip).toBeVisible();
  await page.keyboard.press('Escape');
  await expect(tooltip).toBeHidden();
  await page.mouse.move(0, 0);
  await jump.hover();
  await expect(tooltip).toBeVisible();
  await jump.click();
  await expectTail(page);
  await expect(tooltip).toBeHidden();
});

test('reduced motion keeps the delay but removes button and tooltip transitions', async ({ page }) => {
  await page.emulateMedia({ reducedMotion: 'reduce' });
  await prepare(page, false, false);
  await expectTail(page);
  const bottom = (await metrics(page)).top;
  const jump = page.locator('.node-detail-log-jump');
  await setLogTop(page, bottom - 100);
  await expect(jump).toHaveCSS('opacity', '1');
  await expect(jump).toHaveCSS('transform', 'none');
  expect(await jump.evaluate(el => el.getAnimations().length)).toBe(0);
  await jump.hover();
  await page.waitForTimeout(1500);
  await expect(page.getByRole('tooltip')).toBeHidden();
  await expect(page.getByRole('tooltip')).toBeVisible();
  await expect(page.locator('.node-log-jump-tooltip')).toHaveCSS('transition-duration', '0s');
  expect(await page.locator('.node-log-jump-tooltip').evaluate(el => el.getAnimations().length)).toBe(0);
  await setLogTop(page, bottom);
  await expect(jump).toHaveCSS('visibility', 'hidden');
  await expect(jump).toHaveCSS('pointer-events', 'none');
  await expect(jump).toHaveAttribute('tabindex', '-1');
});
