import { expect, type Page } from '@playwright/test';
import type { EventEmitter } from 'node:events';
import { test, elapsedTestTime } from '../../fixtures/assistant-test';
import { AssistantConsole } from '../../pages/AssistantConsole';
import { verifyGateHistory } from '../../lib/gate-ask';
import { TESTIDS } from '../../../../frontend/src/shared/testids/testids';

const gateId = 'gate-wait-fixture';
const answer = 'The same stub answer';
const envelope = (data: unknown) => JSON.stringify({ status: 'ok', data });
const askPattern = '**/api/gates/*/ask';

function signal() {
  let release!: () => void;
  const promise = new Promise<void>((resolve) => { release = resolve; });
  return { promise, release };
}

/** Real browser requests and DOM updates, with no app/backend timing dependency. */
async function mount(page: Page, options: {
  omitBubble?: boolean; noRequest?: boolean; oldAnswer?: string; prefix?: string; unrelatedFirst?: boolean;
} = {}) {
  const prefix = options.prefix ?? '';
  await page.route(`**${prefix}/__gate-wait`, (route) => route.fulfill({
    contentType: 'text/html', body: '<html><body></body></html>',
  }));
  await page.route(askPattern, (route) => route.fulfill({
    contentType: 'application/json', body: envelope({ answer }),
  }));
  await page.goto(`${prefix}/__gate-wait`);
  await page.evaluate(({ ids, gateId, options }) => {
    const window = document.createElement('div');
    window.dataset.testid = ids.window;
    const input = document.createElement('textarea');
    input.dataset.testid = ids.input;
    const send = document.createElement('button');
    send.dataset.testid = ids.send;
    send.textContent = 'Send';
    const append = (text: string) => {
      const bubble = document.createElement('div');
      bubble.dataset.testid = ids.bubble;
      bubble.textContent = text;
      window.append(bubble);
    };
    if (options.oldAnswer) append(options.oldAnswer);
    send.onclick = async () => {
      if (options.noRequest) return;
      try {
        if (options.unrelatedFirst) {
          for (const [id, question] of [['other-gate', input.value.trim()], [gateId, 'unrelated']]) {
            await fetch(`./api/gates/${id}/ask`, {
              method: 'POST', headers: { 'Content-Type': 'application/json' },
              body: JSON.stringify({ question }),
            });
          }
        }
        const response = await fetch(`./api/gates/${gateId}/ask`, {
          method: 'POST', headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify({ question: input.value.trim() }),
        });
        const body = await response.json();
        if (response.ok && body.status === 'ok' && typeof body.data?.answer === 'string' && !options.omitBubble) {
          append(body.data.answer);
        }
      } catch { /* Errors are observed by the page object, not an unhandled browser promise. */ }
    };
    window.append(input, send);
    document.body.append(window);
  }, { ids: {
    window: TESTIDS.assistant.window, input: TESTIDS.assistant.input,
    send: TESTIDS.assistant.send, bubble: TESTIDS.assistant.bubble('assistant'),
  }, gateId, options });
  return new AssistantConsole(page);
}

test('gate wait: immediate reply without typing, including an application prefix', async ({ page }) => {
  const assistant = await mount(page, { prefix: '/mounted' });
  expect(await assistant.askGate(gateId, 'question')).toBe(answer);
  await expect(page.getByTestId(TESTIDS.assistant.typing)).toHaveCount(0);
});

test('gate wait: waits for this delayed request and ignores other gates/questions', async ({ page }) => {
  const assistant = await mount(page, { unrelatedFirst: true });
  const arrived = signal();
  const release = signal();
  await page.route(askPattern, async (route) => {
    if (new URL(route.request().url()).pathname === `/api/gates/${gateId}/ask` &&
        route.request().postDataJSON().question === 'current') {
      arrived.release();
      await release.promise;
      await route.fulfill({ contentType: 'application/json', body: envelope({ answer }) });
    } else {
      // Selecting either unrelated request must fail, even after the real UI reply appears.
      await route.fulfill({ status: 500, json: { error: 'unrelated request must be ignored' } });
    }
  });
  let finished = false;
  const pending = assistant.askGate(gateId, 'current').then((reply) => { finished = true; return reply; });
  try {
    await arrived.promise;
    await page.evaluate(async ({ gateId }) => {
      for (const [id, question] of [['other-gate', 'current'], [gateId, 'unrelated']]) {
        await fetch(`./api/gates/${id}/ask`, {
          method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ question }),
        });
      }
    }, { gateId });
    expect(finished).toBe(false);
  } finally { release.release(); }
  expect(await pending).toBe(answer);
});

test('gate wait: successive identical answers each require a new bubble', async ({ page }) => {
  const assistant = await mount(page, { oldAnswer: answer });
  expect(await assistant.askGate(gateId, 'first')).toBe(answer);
  expect(await assistant.askGate(gateId, 'second')).toBe(answer);
  await expect(page.getByTestId(TESTIDS.assistant.bubble('assistant'))).toHaveCount(3);
});

test('gate wait: old identical answer cannot hide a missing UI update', async ({ page }) => {
  const assistant = await mount(page, { oldAnswer: answer, omitBubble: true });
  await expect(assistant.askGate(gateId, 'current', 1200)).rejects.toThrow(
    /\[gate-ask:ui\].*HTTP 200.*bubbles before=1, now=1/,
  );
});

for (const response of [
  { name: 'HTTP 500', status: 500, body: '{"error":{"message":"agent unavailable"}}', error: /HTTP 500.*agent unavailable/ },
  { name: 'API error', status: 200, body: '{"status":"error","error":{"message":"bad session"}}', error: /HTTP 200.*invalid API success envelope.*bad session/ },
  { name: 'invalid JSON', status: 200, body: '<html>proxy error</html>', error: /HTTP 200.*invalid JSON.*proxy error/ },
  { name: 'null data', status: 200, body: envelope(null), error: /HTTP 200.*empty or invalid assistant answer/ },
  { name: 'empty answer', status: 200, body: envelope({ answer: '  ' }), error: /HTTP 200.*empty or invalid assistant answer/ },
]) {
  test(`gate wait: diagnoses ${response.name}`, async ({ page }) => {
    const assistant = await mount(page);
    await page.route(askPattern, (route) => route.fulfill({
      status: response.status, contentType: 'application/json', body: response.body,
    }));
    await expect(assistant.askGate(gateId, 'question')).rejects.toThrow(response.error);
  });
}

test('gate wait: missing request and click failure release listeners', async ({ page }) => {
  const assistant = await mount(page, { noRequest: true });
  const emitter = page as unknown as EventEmitter;
  const counts = ['request', 'response', 'requestfailed'].map((event) => emitter.listenerCount(event));
  await expect(assistant.askGate(gateId, 'question', 1200)).rejects.toThrow(/gate-ask:request.*deadline exceeded/);
  expect(['request', 'response', 'requestfailed'].map((event) => emitter.listenerCount(event))).toEqual(counts);
  await page.getByTestId(TESTIDS.assistant.send).evaluate((button) => { button.style.display = 'none'; });
  await expect(assistant.askGate(gateId, 'question', 1200)).rejects.toThrow(/gate-ask:click/);
  expect(['request', 'response', 'requestfailed'].map((event) => emitter.listenerCount(event))).toEqual(counts);
});

test('gate wait: distinguishes a transport failure', async ({ page }) => {
  const assistant = await mount(page);
  await page.route(askPattern, (route) => route.abort('connectionreset'));
  await expect(assistant.askGate(gateId, 'question')).rejects.toThrow(/gate-ask:transport.*ERR_CONNECTION_RESET/);
});

test('gate wait: distinguishes a response deadline', async ({ page }) => {
  const assistant = await mount(page);
  const release = signal();
  await page.route(askPattern, async (route) => {
    await release.promise;
    await route.abort();
  });
  try {
    await expect(assistant.askGate(gateId, 'question', 1200)).rejects.toThrow(/gate-ask:response\].*deadline exceeded/);
  } finally { release.release(); }
});

test('gate wait: diagnostic body is bounded and structured credentials are redacted', async ({ page }) => {
  const assistant = await mount(page);
  await page.route(askPattern, (route) => route.fulfill({ status: 500, json: {
    error: { token: 'token-secret', password: 'password-secret', authorization: 'Bearer secret', cookie: 'cookie-secret' },
    message: 'x'.repeat(4000),
  } }));
  const error = await assistant.askGate(gateId, 'question').catch((e: Error) => e);
  expect(error).toBeInstanceOf(Error);
  const message = (error as Error).message;
  expect(message).toContain('[redacted]');
  expect(message).toContain('[truncated]');
  expect(message).not.toMatch(/token-secret|password-secret|Bearer secret|cookie-secret/);
  expect(message.length).toBeLessThan(2300);
});

test('gate wait: caps its deadline below the test timeout', async ({ page }) => {
  const assistant = await mount(page, { noRequest: true });
  test.setTimeout(elapsedTestTime() + 2500);
  await expect(assistant.askGate(gateId, 'question', 60000)).rejects.toThrow(/gate-ask:request.*deadline exceeded/);
});

const history = [
  { role: 'user', content: 'current question' },
  { role: 'agent', content: answer },
];
for (const entry of [
  { name: 'current exchange', status: 200, body: envelope(history), error: undefined },
  { name: 'HTTP failure', status: 503, body: 'history unavailable', error: /gate-ask:history.*HTTP 503.*history unavailable/ },
  { name: 'invalid shape', status: 200, body: envelope({}), error: /invalid history message list/ },
  { name: 'missing question', status: 200, body: envelope(history.slice(1)), error: /current question is missing/ },
  { name: 'missing answer', status: 200, body: envelope(history.slice(0, 1)), error: /current answer is missing/ },
  { name: 'another turn', status: 200, body: envelope([history[0], { role: 'user', content: 'other' }, history[1]]), error: /current answer is missing/ },
]) {
  test(`gate history: ${entry.name}`, async ({ page }) => {
    await page.route('**/api/gates/*/chat', (route) => route.fulfill({
      status: entry.status, contentType: 'application/json', body: entry.body,
    }));
    const response = await page.goto(`/api/gates/${gateId}/chat`);
    expect(response).not.toBeNull();
    const result = verifyGateHistory(response!, gateId, 'current question', answer);
    if (entry.error) await expect(result).rejects.toThrow(entry.error);
    else await result;
  });
}
