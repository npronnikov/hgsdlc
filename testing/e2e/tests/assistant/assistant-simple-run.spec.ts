import { RunConsolePage } from '../../pages/RunConsolePage';
import { expect } from '@playwright/test';
import { test } from '../../fixtures/assistant-test';
import { World } from '../../fixtures/api-world';
import { AssistantConsole } from '../../pages/AssistantConsole';
import { TESTIDS } from '../../../../frontend/src/shared/testids/testids';
import { chooseAntSelectOption } from '../../lib/antd';
import { verifyGateHistory } from '../../lib/gate-ask';

test('Simple Mode — одна прокрутка для запуска и чата, последний ответ доступен целиком', async ({ request, page }) => {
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
  const distanceFromEnd = () => feed.evaluate(el => el.scrollHeight - el.scrollTop - el.clientHeight);
  await expect.poll(distanceFromEnd).toBeLessThanOrEqual(1);
  for (const width of [1280, 390]) {
    await page.setViewportSize({ width, height: 900 });
    await input.fill('Line one\nLine two\nLine three');
    await expect(input).toBeFocused();
    // Wait for the textarea's three-row autosize transition before measuring scroll movement.
    await expect.poll(() => input.evaluate(el =>
      el.clientHeight >= 3 * parseFloat(getComputedStyle(el).lineHeight) && el.getAnimations().length === 0,
    )).toBe(true);
    await feed.evaluate(el => { el.scrollTop = el.scrollHeight; });
    await expect(messages).toHaveCSS('overflow-y', 'visible');
    expect(await messages.evaluate(el => el.scrollHeight - el.clientHeight)).toBeLessThanOrEqual(1);
    const box = (await composer.boundingBox())!;
    const tail = (await reply.boundingBox())!;
    expect(tail.y + tail.height).toBeLessThan(box.y);
    expect(box.y - tail.y - tail.height).toBeLessThan(48);
    await expect(reply).toBeInViewport({ ratio: 1 });
    const position = await feed.evaluate(el => el.scrollTop);
    // Move the answer under the top edge of the composer and hit-test the overlapping text.
    await feed.evaluate((el, by) => { el.scrollTop -= by; }, box.y - tail.y + 4);
    const behind = (await reply.boundingBox())!;
    expect(behind.y).toBeGreaterThan(box.y);
    expect(await messages.evaluate((el, y) => el.getBoundingClientRect().bottom > y, behind.y + 5)).toBe(true);
    expect(await composer.evaluate((el, y) => {
      const { left, width } = el.getBoundingClientRect();
      return el.contains(document.elementFromPoint(left + width / 2, y));
    }, behind.y + 5)).toBe(true);
    expect(await composer.boundingBox()).toEqual(box);
    expect(await feed.evaluate(el => el.scrollTop)).toBeLessThan(position);
    expect(await messages.evaluate(el => el.scrollTop)).toBe(0);
    await feed.evaluate(el => { el.scrollTop = el.scrollHeight; });
    await expect(reply).toBeInViewport({ ratio: 1 });
    await expect(input).toHaveValue('Line one\nLine two\nLine three');
    await input.clear();
  }

  // Scroll over chat text, then deliver a real reply while the reader is away from the end.
  await messages.hover();
  await page.mouse.wheel(0, -250);
  await expect.poll(distanceFromEnd).toBeGreaterThan(150);
  const reading = await feed.evaluate(el => el.scrollTop);
  await assistant.askGate(gate, 'Which file should I review next?');
  const jump = page.getByTestId(TESTIDS.assistant.newMessages);
  await expect(jump).toBeInViewport();
  expect(await feed.evaluate(el => el.scrollTop)).toBe(reading);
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
  await expect.poll(() => feed.evaluate(el => el.scrollHeight - el.clientHeight)).toBeGreaterThan(30);
  const pinned = await heading.boundingBox();
  await feed.evaluate(el => { el.scrollTop = 30; });
  await expect.poll(() => feed.evaluate(el => el.scrollTop)).toBe(30);
  expect(await heading.boundingBox()).toEqual(pinned);
  await expect(input).toBeInViewport();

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
  await new RunConsolePage(page).toggleMode();
  await expect(page.getByTestId('simple-run')).toBeHidden();
  const received = page.waitForResponse(response => response.url().endsWith(path));
  release();
  expect((await received).ok()).toBe(true);
  await new RunConsolePage(page).toggleMode();
  await expect(page.getByTestId(TESTIDS.assistant.bubble('assistant'))).toHaveCount(2);
  // Remounting the conversation must not move the reader away from the Gate.
  await page.evaluate(() => new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve))));
  expect(await feed.evaluate(el => el.scrollTop)).toBe(30);
  await expect(heading).toBeInViewport();
  await expect(input).toBeEnabled();

  const fullscreen = page.getByTestId('simple-fullscreen');
  const messages = page.getByTestId(TESTIDS.assistant.messages);
  await expect(messages).toBeVisible();
  await input.fill('Review draft');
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
