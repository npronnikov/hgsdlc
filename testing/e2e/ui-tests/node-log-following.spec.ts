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

type ConsoleView = 'classic' | 'simple';
const editorSelector = ':is(.node-detail-log-editor, .simple-log-editor)';

function consoleTest(title: string, run: (page: Page, view: ConsoleView) => Promise<void>) {
  for (const view of ['classic', 'simple'] as const) {
    test(`${title} (${view})`, async ({ page }) => run(page, view));
  }
}

async function prepare(page: Page, view: ConsoleView | 'debugger', { running = true, language = 'en' } = {}) {
  page.on('pageerror', error => console.error('pageerror:', error.message));
  page.on('console', message => { if (message.type() === 'error') console.error('browser:', message.text()); });
  const logs = { stdout: lines('initial'), stderr: lines('error'), running };
  await page.addInitScript(language => {
    localStorage.setItem('authToken', 'ui-regression');
    localStorage.setItem('hg-i18n-lang', language);
  }, language);
  // Serve the installed editor, without depending on a CDN or Internet access.
  await page.route(/https:\/\/cdn\.jsdelivr\.net\/npm\/monaco-editor@[^/]+\/min\/vs\/(.*)/, async route => {
    const suffix = new URL(route.request().url()).pathname.split('/min/vs/')[1];
    await route.fulfill({ path: path.join(monacoAssets, suffix) });
  });
  await page.route(/^http:\/\/127\.0\.0\.1:15173\/api\//, async route => {
    const url = new URL(route.request().url());
    const endpoint = url.pathname.replace('/api', '');
    // Simple shows the active step. Its log stream can finish before the next run update.
    const status = view === 'simple' || logs.running ? 'running' : 'succeeded';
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
    else if (endpoint === '/runs/debug') data = [{ run_id: 'log-run', status }];
    else if (endpoint === '/runs/log-run') data = {
      run_id: 'log-run', status, current_node_id: 'logger', flow_canonical_name: 'log-flow@1.0',
      flow_snapshot: { nodes: [{ id: 'logger', kind: 'command', title: 'Logger', command: 'echo logs' }], edges: [] },
    };
    else if (endpoint === '/runs/log-run/nodes') data = [{
      node_execution_id: 'attempt-1', node_id: 'logger', node_kind: 'command', status,
      attempt_no: 1, started_at: '2026-09-21T10:00:00Z',
    }];
    else if (endpoint === '/runs/log-run/nodes/attempt-1/log-snapshot') {
      const text = logs[url.searchParams.get('source') === 'stderr' ? 'stderr' : 'stdout'];
      const rows = text.split('\n');
      const tail = url.searchParams.get('tail') === 'true';
      const cursor = Number(url.searchParams.get('cursor'));
      data = {
        content: tail ? rows.slice(-8).join('\n') : text.slice(cursor),
        lines: rows.length, offset: text.length, running: logs.running,
        resume: !tail && logs.running ? text.length : null,
      };
    } else if (endpoint.endsWith('/log')) {
      const source = url.searchParams.get('source') === 'stderr' ? 'stderr' : 'stdout';
      const text = logs[source];
      data = { content: text.slice(Number(url.searchParams.get('offset'))), offset: text.length, running: logs.running };
    } else if (endpoint.endsWith('/audit/count')) data = { count: 0 };
    else if (endpoint.endsWith('/audit/query')) data = { events: [] };
    else if (endpoint === '/settings/runtime') data = {};
    await route.fulfill({ json: { status: 'ok', data } });
  });
  if (view === 'debugger') {
    await page.goto('/#/flow-debug?flowId=log-flow&runId=log-run');
    await page.locator('.flow-debugger-right-column').getByText('logger', { exact: true }).click();
    await page.getByRole('tab', { name: 'Log', exact: true }).click();
  } else {
    await page.goto(`/#/run-console?runId=log-run&view=${view}`);
    if (view === 'classic') {
      await page.locator('.run-console-debug-exec-item').first().click();
    } else {
      const log = page.getByTestId('simple-log');
      await expect(log.getByTestId('simple-line')).toHaveCount(8);
      await expect(log.getByTestId('simple-line').last()).toContainText('initial line 99');
      await log.getByTestId('simple-expand').click();
    }
  }
  const viewer = view === 'simple' ? '.simple-log-editor' : '.node-detail-log-editor';
  await expect(page.locator(viewer).locator('.monaco-editor')).toBeVisible({ timeout: 30000 });
  return logs;
}

async function metrics(page: Page) {
  // A Simple source switch remounts Monaco when the new snapshot arrives.
  return page.locator(editorSelector).locator('.monaco-editor').evaluate(element => {
    const monaco = (window as unknown as { monaco: { editor: { getEditors(): editor.IStandaloneCodeEditor[] } } }).monaco;
    const instance = monaco.editor.getEditors().find(e => e.getDomNode() === element)!;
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

test('Simple log controls fit narrow screens in all three display modes', async ({ page }) => {
  await prepare(page, 'simple', { language: 'ru' });
  const log = page.getByTestId('simple-log');
  for (const width of [390, 320]) {
    await page.setViewportSize({ width, height: 844 });
    for (const mode of ['simple-tail', 'simple-collapse', 'simple-expand']) {
      const control = log.getByTestId(mode);
      await control.click();
      await expect(log.getByRole('radio', { name: await control.innerText(), exact: true })).toBeChecked();
      await expect.poll(() => log.evaluate(el => el.scrollWidth - el.clientWidth)).toBe(0);
      const labels = log.locator('.ant-segmented-item-label');
      await expect(labels).toHaveCount(mode === 'simple-expand' ? 5 : 3);
      expect(await labels.evaluateAll(items => items.every(el => el.scrollWidth <= el.clientWidth))).toBe(true);
    }
  }
});

consoleTest('follows successive large chunks to their actual end', async (page, view) => {
  const logs = await prepare(page, view);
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
  { name: 'running console', view: 'classic', running: true },
  { name: 'completed console', view: 'classic', running: false },
  { name: 'running Simple console', view: 'simple', running: true },
  { name: 'running debugger', view: 'debugger', running: true },
] as const) {
  test(`pauses on the first keyboard scroll of one line in ${scenario.name}`, async ({ page }) => {
    const logs = await prepare(page, scenario.view, { running: scenario.running });
    await expectTail(page);
    await page.locator(editorSelector).locator('.monaco-editor').click({ position: { x: 120, y: 50 } });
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

    if (scenario.running) {
      logs.stdout += '\n' + lines('after small scroll') + '\nSMALL-SCROLL-END';
      await expect.poll(async () => (await metrics(page)).value.endsWith('SMALL-SCROLL-END')).toBe(true);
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
      logs.stdout += '\nRESUMED-END';
      await expect.poll(async () => (await metrics(page)).value.endsWith('RESUMED-END')).toBe(true);
      await expectTail(page);
    }
  });
}

consoleTest('preserves sub-line movements without snapping on reversing downward near the end', async (page, view) => {
  await prepare(page, view);
  await expectTail(page);
  const bottom = (await metrics(page)).top;
  const jump = page.getByRole('button', { name: 'Jump to end of log', exact: true });
  // Exact geometry coverage complements native keyboard/wheel/scrollbar tests.
  // Monaco normalizes small mouse.wheel deltas, so those cannot prove pixel steps.
  for (const distance of [1, 3, 5]) {
    await setLogTop(page, bottom - distance);
    expect((await metrics(page)).top).toBe(bottom - distance);
    await expect(jump).toBeVisible();
  }
  await setLogTop(page, bottom - 4);
  expect((await metrics(page)).top).toBe(bottom - 4);
  await expect(jump).toBeVisible();
  await setLogTop(page, bottom);
  await expectTail(page);
  await expect(jump).toBeHidden();
});

for (const theme of ['light', 'dark']) {
  consoleTest(`floating end button uses the reference geometry in ${theme} theme`, async (page, view) => {
    await page.addInitScript(theme => localStorage.setItem('hg-theme-mode', theme), theme);
    await prepare(page, view, { running: view === 'simple' });
    await expectTail(page);
    const viewer = page.locator(editorSelector);
    const jump = page.getByRole('button', { name: 'Jump to end of log', exact: true });
    await expect(jump).toBeHidden();
    // The Simple frame has a border. Measure from the actual editor edge in both views.
    const canvas = viewer.locator('.monaco-editor');
    const original = await canvas.boundingBox();
    if (view === 'classic') {
      await expect(page.locator('.node-detail-log-viewer .node-detail-log-controls')).toHaveCount(0);
      await expect(page.locator('.node-detail-tabs > .ant-tabs-nav .node-detail-log-controls')).toBeVisible();
    } else {
      await expect(page.getByTestId('simple-log').getByRole('radio', { name: 'stdout' })).toBeChecked();
    }
    await canvas.click({ position: { x: 120, y: 50 } });
    await page.keyboard.press(cursorBottomKey);
    await page.keyboard.press(scrollLineUpKey);
    await expect(jump).toBeVisible();
    await expect(jump).toHaveCSS('transform', 'matrix(1, 0, 0, 1, 0, 0)');
    expect((await canvas.boundingBox())!.height).toBe(original!.height);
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
    expect(await page.evaluate(selector => {
      const monaco = (window as unknown as { monaco: { editor: { getEditors(): editor.IStandaloneCodeEditor[] } } }).monaco;
      return monaco.editor.getEditors().find(e => e.getDomNode()?.closest(selector))!.hasTextFocus();
    }, editorSelector)).toBe(true);
    if (view === 'simple') {
      await page.getByTestId('simple-tail').click();
      await expect(viewer).toBeHidden();
      await expect(page.getByTestId('simple-line')).toHaveCount(8);
      return;
    }
    await page.getByRole('tab', { name: 'Info', exact: true }).click();
    await expect(page.locator('.node-detail-log-controls-host')).toBeEmpty();
  });
}

consoleTest('follows wrapped lines, resize, hidden layout and final output in both sources', async (page, view) => {
  const logs = await prepare(page, view);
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
  const viewer = view === 'simple' ? page.getByTestId('simple-log') : page.locator('.node-detail-log-viewer');
  await viewer.evaluate(el => { (el as HTMLElement).style.display = 'none'; });
  logs.stdout += '\n' + lines('hidden') + '\nHIDDEN-END';
  await expect.poll(async () => (await metrics(page)).value.endsWith('HIDDEN-END')).toBe(true);
  await viewer.evaluate(el => { (el as HTMLElement).style.display = ''; });
  await expectTail(page);
  await page.getByText(/^stderr$/i).click();
  await expect.poll(async () => (await metrics(page)).value.startsWith('error')).toBe(true);
  await expectTail(page);
  logs.stderr += '\n' + lines('final error') + '\nFINAL-ERROR';
  logs.running = false;
  // Classic polls both streams. After an empty stderr response the next poll alone takes 5 seconds.
  await expect.poll(async () => (await metrics(page)).value.endsWith('FINAL-ERROR'), { timeout: 8000 }).toBe(true);
  await expectTail(page);
  await page.getByText(/^stdout$/i).click();
  await expect.poll(async () => (await metrics(page)).value.endsWith('HIDDEN-END')).toBe(true);
  await expectTail(page);
  await page.screenshot({ path: test.info().outputPath('following.png') });
});

consoleTest('preserves history and selection, resumes by keyboard button and manual scrollbar', async (page, view) => {
  const logs = await prepare(page, view);
  await expectTail(page);
  await page.locator(editorSelector).hover();
  await page.mouse.wheel(0, -500);
  const jump = page.getByRole('button', { name: 'Jump to end of log', exact: true });
  await expect(jump).toBeVisible();
  await page.evaluate(selector => {
    const instance = (window as unknown as { monaco: { editor: { getEditors(): editor.IStandaloneCodeEditor[] } } })
      .monaco.editor.getEditors().find(e => e.getDomNode()?.closest(selector))!;
    instance.setSelection({ startLineNumber: 70, startColumn: 1, endLineNumber: 70, endColumn: 8 });
  }, editorSelector);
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
  await page.locator(editorSelector).locator('.monaco-editor').click({ position: { x: 120, y: 50 } });
  await page.keyboard.press(cursorTopKey);
  await expect(jump).toBeVisible();
  await page.keyboard.press(cursorBottomKey);
  await expect(jump).toBeHidden();
  logs.stdout += '\nKEYBOARD-END';
  await expect.poll(async () => (await metrics(page)).value.endsWith('KEYBOARD-END')).toBe(true);
  await expectTail(page);
  // Drag the actual scrollbar thumb up and back down.
  const track = page.locator(editorSelector).locator('.monaco-scrollable-element.editor-scrollable > .scrollbar.vertical');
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
  const logs = await prepare(page, 'debugger');
  await expectTail(page);
  logs.stdout += '\n' + lines('debugger') + '\nDEBUGGER-END';
  await expect.poll(async () => (await metrics(page)).value.endsWith('DEBUGGER-END')).toBe(true);
  await expectTail(page);
  await page.locator(editorSelector).hover();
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
  await expect(page.locator(editorSelector)).toBeHidden();
  await expect(page.getByRole('tab', { name: 'Info', exact: true })).toHaveAttribute('aria-selected', 'true');
  logs.stdout += '\nINACTIVE-TAB-END';
  await page.getByRole('tab', { name: 'Log', exact: true }).click();
  await expect.poll(async () => (await metrics(page)).value.endsWith('INACTIVE-TAB-END')).toBe(true);
  await expectTail(page);
});

consoleTest('keeps following paused when increasing the panel height clamps the scrollbar', async (page, view) => {
  const logs = await prepare(page, view);
  await expectTail(page);
  await page.locator(editorSelector).hover();
  await page.mouse.wheel(0, -60);
  const jump = page.getByRole('button', { name: 'Jump to end of log', exact: true });
  await expect(jump).toBeVisible();
  await page.setViewportSize({ width: 1440, height: 1600 });
  if (view === 'classic') await page.getByRole('separator', { name: 'Resize information panel' }).press('End');
  await expect.poll(async () => (await metrics(page)).gap).toBeLessThanOrEqual(1);
  await expect(jump).toBeHidden();
  const before = (await metrics(page)).top;
  logs.stdout += '\n' + lines('after resize') + '\nRESIZED-END';
  await expect.poll(async () => (await metrics(page)).value.endsWith('RESIZED-END')).toBe(true);
  expect((await metrics(page)).top).toBe(before);
  await expect(jump).toBeVisible();
});

async function setLogTop(page: Page, top: number) {
  await page.evaluate(({ top, selector }) => {
    const monaco = (window as unknown as { monaco: { editor: { getEditors(): editor.IStandaloneCodeEditor[]; ScrollType: { Immediate: number } } } }).monaco;
    monaco.editor.getEditors().find(e => e.getDomNode()?.closest(selector))!
      .setScrollTop(top, monaco.editor.ScrollType.Immediate);
  }, { top, selector: editorSelector });
  await settleScroll(page);
}

consoleTest('animates both visibility directions and reverses without intercepting hidden input', async (page, view) => {
  await prepare(page, view, { running: view === 'simple' });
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
  expect(await page.locator(editorSelector).locator('.monaco-editor').evaluate(el => el.contains(document.activeElement))).toBe(true);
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

consoleTest('cancels hidden tooltip timers and allows hovering and dismissing the popup', async (page, view) => {
  await prepare(page, view, { running: view === 'simple' });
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

consoleTest('reduced motion keeps the delay but removes button and tooltip transitions', async (page, view) => {
  await page.emulateMedia({ reducedMotion: 'reduce' });
  await prepare(page, view, { running: view === 'simple' });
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
