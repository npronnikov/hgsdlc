import { RunConsolePage } from '../../pages/RunConsolePage';
import { expect } from '@playwright/test';
import { test } from '../../fixtures/assistant-test';
import { World } from '../../fixtures/api-world';
import { AssistantConsole } from '../../pages/AssistantConsole';
import { TESTIDS } from '../../../../frontend/src/shared/testids/testids';
import { chooseAntSelectOption } from '../../lib/antd';
import { verifyGateHistory } from '../../lib/gate-ask';

test('Simple Mode — независимая прокрутка правой панели на компьютере и телефоне', async ({ request, page }) => {
  test.setTimeout(90_000);
  const world = new World(request);
  await world.withProject();
  await world.publishFlow('ai-gate-smoke');
  await world.launchRun({ debugMode: false });
  const gate = await world.waitForGate('human_approval', 60_000);
  await page.goto('/#/run-console?runId=' + world.runId + '&view=simple');
  await chooseAntSelectOption(page, page.getByTestId(TESTIDS.assistant.sessionSelect), 'ai-refine');
  const assistant = new AssistantConsole(page);
  await assistant.askGate(gate, Array.from({ length: 42 }, (_, i) => 'Review change ' + (i + 1)).join('\n'));

  const feed = page.getByTestId('simple-feed');
  const messages = page.getByTestId(TESTIDS.assistant.messages);
  const input = page.getByTestId(TESTIDS.assistant.input);
  const reply = page.getByTestId(TESTIDS.assistant.bubble('assistant')).last();
  const composer = input.locator('..');
  const distanceFromEnd = () => messages.evaluate(el => el.scrollHeight - el.scrollTop - el.clientHeight);
  await expect.poll(distanceFromEnd).toBeLessThanOrEqual(1);
  for (const width of [1280, 390]) {
    await page.setViewportSize({ width, height: 900 });
    const wide = width === 1280;
    await expect(page.getByTestId('simple-divider')).toHaveCount(wide ? 1 : 0);
    if (!wide) {
      await expect(assistant.panel()).toBeHidden();
      await assistant.open();
    }
    await expect(assistant.panel()).toHaveCount(1);
    await expect(messages).toHaveCSS('overflow-y', 'auto');
    await input.fill('Line one\nLine two\nLine three');
    await expect(input).toBeFocused();
    // Wait for the textarea's three-row autosize transition before measuring scroll movement.
    await expect.poll(() => input.evaluate(el =>
      el.clientHeight >= 3 * parseFloat(getComputedStyle(el).lineHeight) && el.getAnimations().length === 0,
    )).toBe(true);
    await messages.evaluate(el => { el.scrollTop = el.scrollHeight; });
    const initial = await feed.evaluate(el => el.scrollTop);
    const box = (await composer.boundingBox())!;
    const tail = (await reply.boundingBox())!;
    expect(tail.y + tail.height).toBeLessThan(box.y);
    expect(box.y - tail.y - tail.height).toBeLessThan(48);
    await expect(reply).toBeInViewport({ ratio: 1 });
    const position = await messages.evaluate(el => el.scrollTop);
    // Move the answer under the top edge of the composer and hit-test the overlapping text.
    await messages.evaluate((el, by) => { el.scrollTop -= by; }, box.y - tail.y + 4);
    const behind = (await reply.boundingBox())!;
    expect(behind.y).toBeGreaterThan(box.y);
    expect(await messages.evaluate((el, y) => el.getBoundingClientRect().bottom > y, behind.y + 5)).toBe(true);
    expect(await composer.evaluate((el, y) => {
      const { left, width } = el.getBoundingClientRect();
      return el.contains(document.elementFromPoint(left + width / 2, y));
    }, behind.y + 5)).toBe(true);
    expect(await composer.boundingBox()).toEqual(box);
    expect(await messages.evaluate(el => el.scrollTop)).toBeLessThan(position);
    expect(await feed.evaluate(el => el.scrollTop)).toBe(initial);
    await messages.evaluate(el => { el.scrollTop = el.scrollHeight; });
    await expect(reply).toBeInViewport({ ratio: 1 });
    await expect(input).toHaveValue('Line one\nLine two\nLine three');
    await input.clear();
  }

  // Scroll over chat text, then deliver a real reply while the reader is away from the end.
  await messages.hover();
  await page.mouse.wheel(0, -250);
  await expect.poll(distanceFromEnd).toBeGreaterThan(150);
  const reading = await messages.evaluate(el => el.scrollTop);
  await assistant.askGate(gate, 'Which file should I review next?');
  const jump = page.getByTestId(TESTIDS.assistant.newMessages);
  await expect(jump).toBeInViewport();
  expect(await messages.evaluate(el => el.scrollTop)).toBe(reading);
  await jump.click();
  await expect.poll(distanceFromEnd).toBeLessThanOrEqual(1);
  await expect(reply).toBeInViewport({ ratio: 1 });
  await expect(jump).toBeHidden();
});

test('Direct Simple Mode entry at an AI approval Gate keeps the conversation across views', async ({ request, page }) => {
  test.setTimeout(100_000);
  const world = new World(request);
  await world.withProject();
  await world.publishFlow('ai-gate-smoke');
  const featureRequest = ['Check the order export.', 'Verify the filter.', 'Review the changes.', 'Report any errors.'].join('\n');
  await world.launchRun({ debugMode: false, featureRequest });
  await world.waitForGate('human_approval', 60_000);
  const gate = await world.currentGateId();
  await page.goto('/#/run-console?runId=' + world.runId + '&view=simple');
  const assistant = new AssistantConsole(page);
  const input = page.getByTestId(TESTIDS.assistant.input);
  const session = page.getByTestId(TESTIDS.assistant.sessionSelect);
  await expect(session).toBeVisible({ timeout: 15_000 });
  await chooseAntSelectOption(page, session, 'ai-refine');
  const heading = page.getByTestId('simple-request');
  await expect(heading).toHaveText(featureRequest);
  const heightInLines = () => heading.evaluate(element =>
    Math.round(element.clientHeight / parseFloat(getComputedStyle(element).lineHeight)));
  await expect.poll(heightInLines).toBe(3);
  await page.getByTestId('simple-expand-request').click();
  await expect.poll(heightInLines).toBe(4);
  await page.getByTestId('simple-expand-request').click();
  await expect.poll(heightInLines).toBe(3);
  const question = 'Which changes are ready for review?';
  const reply = await assistant.askGate(gate, question);
  await expect(input).toBeEnabled();
  const history = await request.get('/api/gates/' + gate + '/chat', { headers: world.authHeaders() });
  await verifyGateHistory(history, gate, question, reply);

  await page.setViewportSize({ width: 1080, height: 660 });
  await page.getByTestId('simple-toggle-gate').click();
  await expect(page.getByTestId(TESTIDS.gate.summaryCard)).toBeVisible();
  const feed = page.getByTestId('simple-feed');
  const run = page.getByTestId('simple-run');
  const workbench = run.getByTestId('simple-workbench');
  const checkGateHeight = async () => {
    await expect.poll(async () => {
      const area = (await run.boundingBox())!;
      const gatePanel = (await workbench.boundingBox())!;
      return Math.abs(area.y + area.height - gatePanel.y - gatePanel.height);
    }).toBeLessThanOrEqual(1);
    expect(await feed.evaluate(el => el.scrollHeight - el.clientHeight)).toBeLessThanOrEqual(1);
  };
  const checkWideGate = async () => {
    await expect(input).toBeHidden();
    await expect(run.getByTestId('simple-divider')).toHaveCount(0);
    await expect.poll(async () => Math.abs((await run.boundingBox())!.width - (await workbench.boundingBox())!.width))
      .toBeLessThanOrEqual(1);
    await checkGateHeight();
  };
  await checkWideGate();
  await page.setViewportSize({ width: 1800, height: 1100 });
  await checkWideGate();
  await run.getByTestId('simple-toggle-chat').click();
  await expect(input).toBeVisible();
  await checkGateHeight();
  await run.getByTestId('simple-toggle-chat').click();
  await run.getByTestId('simple-params').click();
  await checkWideGate();
  await run.getByTestId('simple-params').click();
  await run.getByTestId('simple-toggle-chat').click();

  // The narrow sidebar must not add its history to the Gate's scroll range.
  await page.setViewportSize({ width: 720, height: 660 });
  await expect(run.getByTestId('simple-divider')).toHaveCount(0);
  await expect(assistant.panel()).toBeHidden();
  const pinned = await heading.boundingBox();
  const gateArea = await workbench.boundingBox();
  await assistant.open();
  await expect(input).toBeInViewport();
  expect(await workbench.boundingBox()).toEqual(gateArea);
  expect(await heading.boundingBox()).toEqual(pinned);
  await expect(feed.getByTestId(TESTIDS.assistant.messages)).toHaveCount(0);

  // Delay delivery of the actual response until the embedded view has been removed.
  let release!: () => void;
  const deliver = new Promise<void>(resolve => { release = resolve; });
  const path = '/api/gates/' + gate + '/ask';
  await page.route('**' + path, async route => {
    const response = await route.fetch();
    await deliver;
    await route.fulfill({ response });
  });
  const sent = page.waitForRequest(req => req.method() === 'POST' && req.url().endsWith(path));
  await input.fill('What should I check first?');
  await assistant.send();
  await sent;
  await assistant.close();
  await expect(run.getByTestId('simple-toggle-chat')).toBeFocused();
  await new RunConsolePage(page).toggleMode();
  await expect(page.getByTestId('simple-run')).toBeHidden();
  const received = page.waitForResponse(response => response.url().endsWith(path));
  release();
  expect((await received).ok()).toBe(true);
  await new RunConsolePage(page).toggleMode();
  await expect(run).toBeVisible();
  await expect(assistant.panel()).toBeHidden();
  await assistant.open();
  await expect(page.getByTestId(TESTIDS.assistant.bubble('assistant'))).toHaveCount(2);
  await expect.poll(() => workbench.boundingBox()).toEqual(gateArea);
  await expect(heading).toBeInViewport();
  await expect(input).toBeEnabled();

  const fullscreen = page.getByTestId('simple-fullscreen');
  const messages = page.getByTestId(TESTIDS.assistant.messages);
  await expect(messages).toBeVisible();
  await input.fill('Review draft');
  await page.setViewportSize({ width: 1440, height: 900 });
  await expect(assistant.panel()).toBeHidden();
  await assistant.open();
  await expect(run.getByTestId('simple-divider')).toBeVisible();
  await fullscreen.click();
  await expect(messages).toBeHidden();
  await expect(input).toBeHidden();
  await expect(session).toBeHidden();
  await expect(feed).toHaveCSS('margin-bottom', '0px');
  await expect(page.getByTestId(TESTIDS.gate.summaryCard)).toBeVisible();
  await fullscreen.click();
  await expect(messages).toBeVisible();
  await expect(messages).toContainText(question);
  await expect(input).toBeInViewport();
  await expect(input).toHaveValue('Review draft');
  await expect(session).toBeVisible();
});

test('Simple Mode — разделитель и скрытие чата сохраняют выбранную ширину и черновик', async ({ request, page }) => {
  const world = new World(request);
  await world.withProject();
  await world.publishFlow('ai-gate-smoke');
  await world.launchRun({ debugMode: false });
  const gate = await world.waitForGate('human_approval', 60_000);
  await page.setViewportSize({ width: 1440, height: 900 });
  await page.goto('/#/run-console?runId=' + world.runId + '&view=simple');
  await chooseAntSelectOption(page, page.getByTestId(TESTIDS.assistant.sessionSelect), 'ai-refine');
  const assistant = new AssistantConsole(page);
  const question = 'Which changes are ready for review?';
  await assistant.askGate(gate, question);
  const run = page.getByTestId('simple-run');
  const divider = run.getByTestId('simple-divider');
  const toggle = run.getByTestId('simple-toggle-chat');
  const input = page.getByTestId(TESTIDS.assistant.input);
  const messages = page.getByTestId(TESTIDS.assistant.messages);
  const status = run.getByTestId('simple-summary');
  const width = () => status.evaluate(el => el.clientWidth);
  await expect(divider).toHaveAttribute('aria-orientation', 'vertical');
  await expect(divider).toHaveAttribute('aria-valuenow', '70');
  const before = await width();
  await input.fill('Draft for review');
  const box = (await divider.boundingBox())!;
  const area = (await run.boundingBox())!;
  await expect(assistant.panel()).toHaveCount(1);
  const chatWidth = (await assistant.panel().boundingBox())!.width;
  expect(Math.abs(chatWidth - (area.width - box.width) * 0.3)).toBeLessThanOrEqual(1);
  const x = box.x + box.width / 2;
  const y = box.y + box.height / 2;
  await page.mouse.move(x, y);
  await page.mouse.down();
  await page.mouse.move(x + 95, y, { steps: 6 });
  await page.mouse.up();
  await expect.poll(width).toBe(before + 95);
  await divider.press('ArrowLeft');
  await expect.poll(width).toBe(before + 71);
  expect((await status.boundingBox())!.x + await width()).toBeLessThan((await messages.boundingBox())!.x);
  await toggle.click();
  await expect(toggle).toHaveAttribute('aria-expanded', 'false');
  await expect(divider).toHaveCount(0);
  await expect(input).toBeHidden();
  await expect(messages).toBeHidden();
  await expect(page.getByTestId(TESTIDS.assistant.launcher)).toHaveCount(0);
  for (const section of [run.getByTestId('simple-task'), status]) {
    const centered = (await section.boundingBox())!;
    expect(Math.abs(centered.width - area.width * 0.7)).toBeLessThanOrEqual(1);
    expect(Math.abs(centered.x + centered.width / 2 - area.x - area.width / 2)).toBeLessThanOrEqual(1);
  }
  const hiddenChatWidth = await width();
  const gateToggle = run.getByTestId('simple-toggle-gate');
  await gateToggle.click();
  await expect(page.getByTestId(TESTIDS.gate.summaryCard)).toBeVisible();
  expect(Math.abs((await run.getByTestId('simple-workbench').boundingBox())!.width - area.width)).toBeLessThanOrEqual(1);
  await toggle.click();
  await expect(input).toHaveValue('Draft for review');
  await gateToggle.click();
  await expect(input).toBeHidden();
  await expect.poll(width).toBe(hiddenChatWidth);
  await toggle.click();
  await expect.poll(width).toBe(before + 71);
  await expect(input).toHaveValue('Draft for review');
  await expect(messages).toContainText(question);
  await toggle.click();
  await page.reload();
  await expect(toggle).toHaveAttribute('aria-expanded', 'false');
  await expect(input).toBeHidden();
  await toggle.click();
  await expect.poll(width).toBe(before + 71);
  await expect(messages).toContainText(question);
  await divider.press('End');
  await expect(input).toBeInViewport();
  expect(await run.evaluate(el => el.scrollWidth <= el.clientWidth)).toBe(true);
  await divider.dblclick();
  await expect.poll(width).toBe(before);
  await divider.press('ArrowLeft');
  await divider.press('Enter');
  await expect.poll(width).toBe(before);
  await page.setViewportSize({ width: 390, height: 844 });
  await expect(divider).toHaveCount(0);
  await expect(toggle).toHaveAttribute('aria-expanded', 'false');
  await expect(assistant.panel()).toBeHidden();
  const url = page.url();
  await assistant.open();
  await expect(assistant.panel()).toBeInViewport({ ratio: 1 });
  await expect(page.getByTestId(TESTIDS.assistant.close)).toBeInViewport({ ratio: 1 });
  await input.fill('Mobile draft');
  await assistant.close();
  await expect(toggle).toBeFocused();
  await expect(page).toHaveURL(url);
  await expect(input).toBeHidden();
  await expect(messages).toBeHidden();
  await expect(run.getByTestId('simple-feed')).toHaveCSS('margin-bottom', '0px');
  await toggle.click();
  await expect(input).toHaveValue('Mobile draft');
  await expect(input).toBeInViewport();
  await expect(messages).toContainText(question);
  await assistant.close();
  await page.setViewportSize({ width: 1440, height: 900 });
  await expect.poll(width).toBe(before);
  await expect(input).toHaveValue('Mobile draft');
});
