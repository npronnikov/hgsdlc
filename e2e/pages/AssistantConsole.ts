import type { Page } from '@playwright/test';
import { TESTIDS } from '../../frontend/src/shared/testids/testids';

/**
 * Page object for the global floating AI-assistant overlay (AssistantOverlay).
 *
 * Drives the chat window purely through TESTIDS.assistant.* — the frozen
 * contract consumed by the assistant e2e specs. Real model turns are slow, so
 * every read of a reply defaults to a 60s timeout (see waitForReply).
 */
export class AssistantConsole {
  page: Page;

  constructor(page: Page) {
    this.page = page;
  }

  /** Click the launcher (only present when the window is closed), wait for the window. */
  async open(): Promise<void> {
    if (await this.isOpen()) return;
    await this.page.getByTestId(TESTIDS.assistant.launcher).click();
    await this.window().waitFor({ state: 'visible' });
  }

  /** Close the window via the header close button. */
  async close(): Promise<void> {
    if (!(await this.isOpen())) return;
    await this.page.getByTestId(TESTIDS.assistant.close).click();
    await this.window().waitFor({ state: 'detached' });
  }

  /** True while the assistant window is attached to the DOM. */
  async isOpen(): Promise<boolean> {
    return (await this.window().count()) > 0;
  }

  /**
   * Start a fresh conversation (stub-mode "New chat" button) and wait for it to
   * be ready: input cleared and no message bubbles. This guards the next ask()
   * against racing the overlay's async load of the previous (newest) conversation
   * on open() — the root cause of cross-test conversation pollution.
   */
  async newChat(): Promise<void> {
    await this.page.getByTestId(TESTIDS.assistant.newChat).click();
    const inputSel = `[data-testid="${TESTIDS.assistant.input}"]`;
    await this.page.waitForFunction(
      (sel) => {
        const ta = document.querySelector(sel) as HTMLTextAreaElement | HTMLInputElement | null;
        if (!ta) return false;
        return ta.value === '' && document.querySelectorAll('[data-testid^="assistant-bubble-"]').length === 0;
      },
      inputSel,
      { timeout: 10000 },
    );
  }

  /** Delete the active conversation (header trash button). */
  async deleteConversation(): Promise<void> {
    await this.page.getByTestId(TESTIDS.assistant.clear).click();
  }

  /** The conversation Select (chats + run-gate rows); visible on every screen
   *  except the standalone gate pages (former forced gate mode). */
  conversationSelect() {
    return this.page.getByTestId(TESTIDS.assistant.convoSelect);
  }

  /** Open the conversation Select dropdown (portal-rendered options). */
  async openConversations(): Promise<void> {
    await this.conversationSelect().click();
  }

  /** Pick a selector row (a chat or a gate row) by visible label. */
  async pickConversationRow(label: string): Promise<void> {
    await this.openConversations();
    await this.optionRow(label).click();
  }

  private optionRow(label: string) {
    return this.page
      .locator('.ant-select-dropdown .ant-select-item-option', { hasText: label })
      .first();
  }

  /** Toggle "Show all chats"/"Chats for this screen" in the selector footer. */
  async toggleAllChats(): Promise<void> {
    await this.openConversations();
    await this.page.getByTestId(TESTIDS.assistant.scopeToggle).click();
  }

  /** Type into the input textarea. */
  async fill(text: string): Promise<void> {
    await this.page.getByTestId(TESTIDS.assistant.input).fill(text);
  }

  /** Click the Send button. */
  async send(): Promise<void> {
    await this.page.getByTestId(TESTIDS.assistant.send).click();
  }

  /**
   * Fill + send, then wait for the assistant's reply. Real model turns are slow,
   * so the default timeout is 60s. Returns the last assistant bubble text.
   */
  async ask(question: string, timeoutMs = 60000): Promise<string> {
    await this.fill(question);
    await this.send();
    return this.waitForReply(timeoutMs);
  }

  /**
   * Wait until the typing indicator is gone AND the last assistant bubble holds
   * stable non-empty text; return that text. The typing indicator must appear
   * first (confirming the turn started) — this guards against returning a stale
   * bubble from a previous turn. Real turns are slow → default 60s.
   */
  async waitForReply(timeoutMs = 60000): Promise<string> {
    const typing = this.page.getByTestId(TESTIDS.assistant.typing);

    // The turn must start: the typing indicator appears shortly after send.
    try {
      await typing.first().waitFor({ state: 'visible', timeout: Math.min(timeoutMs, 15000) });
    } catch {
      throw new Error('Assistant did not start a turn (typing indicator never appeared)');
    }

    // The turn must finish: the typing indicator is removed from the DOM.
    await typing.first().waitFor({ state: 'detached', timeout: timeoutMs });

    // Settle: poll until the last assistant bubble holds stable non-empty text
    // (guards against reading mid-React-flush right after typing vanishes).
    const settleDeadline = Date.now() + 5000;
    let prev = await this.lastAssistantText();
    while (Date.now() < settleDeadline) {
      await this.page.waitForTimeout(300);
      const cur = await this.lastAssistantText();
      if (cur.trim() && cur === prev) return cur;
      prev = cur;
    }
    const last = await this.lastAssistantText();
    if (last.trim()) return last;
    throw new Error(`Assistant reply did not stabilize within ${timeoutMs}ms`);
  }

  /**
   * Send `question` and sample the growing assistant bubble WHILE the turn
   * streams. Returns the distinct non-empty bubble texts observed in order
   * (proving progressive chunked delivery — a real stream populates the DOM over
   * time, not in one buffered shot) plus the final stable reply. The stream is
   * NOT intercepted: the page consumes the genuine NDJSON directly. Real turns
   * are slow → default 60s.
   */
  async streamedReply(question: string, timeoutMs = 60000): Promise<{ samples: string[]; final: string }> {
    await this.fill(question);
    await this.send();
    const typing = this.page.getByTestId(TESTIDS.assistant.typing);

    try {
      await typing.first().waitFor({ state: 'visible', timeout: Math.min(timeoutMs, 15000) });
    } catch {
      throw new Error('Assistant did not start a turn (typing indicator never appeared)');
    }

    const samples: string[] = [];
    const seen = new Set<string>();
    const streamDeadline = Date.now() + timeoutMs;
    while (Date.now() < streamDeadline && (await typing.first().count()) > 0) {
      const t = (await this.lastAssistantText()).trim();
      if (t && !seen.has(t)) {
        seen.add(t);
        samples.push(t);
      }
      await this.page.waitForTimeout(400);
    }

    // typing detached → settle to a stable final bubble.
    const settleDeadline = Date.now() + 5000;
    let prev = await this.lastAssistantText();
    while (Date.now() < settleDeadline) {
      await this.page.waitForTimeout(300);
      const cur = await this.lastAssistantText();
      if (cur.trim() && cur === prev) break;
      prev = cur;
    }
    const final = (await this.lastAssistantText()).trim();
    if (final && !seen.has(final)) samples.push(final);
    return { samples, final };
  }

  /** Text of the most recent assistant bubble ('' if there is none). */
  async lastAssistantText(): Promise<string> {
    const bubbles = this.page.getByTestId(TESTIDS.assistant.bubble('assistant'));
    if ((await bubbles.count()) === 0) return '';
    return (await bubbles.last().textContent()) ?? '';
  }

  /** All message bubbles in DOM order, each tagged by role. */
  async bubbleTexts(): Promise<{ role: 'user' | 'assistant'; text: string }[]> {
    return await this.page.evaluate(() => {
      const els = Array.from(document.querySelectorAll('[data-testid^="assistant-bubble-"]'));
      return els.map((el) => {
        const id = el.getAttribute('data-testid') ?? '';
        const role: 'user' | 'assistant' = id.endsWith('-user') ? 'user' : 'assistant';
        return { role, text: el.textContent ?? '' };
      });
    });
  }

  private window() {
    return this.page.getByTestId(TESTIDS.assistant.window);
  }
}
