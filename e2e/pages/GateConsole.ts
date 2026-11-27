import type { Locator, Page } from '@playwright/test';
import { TESTIDS } from '../../frontend/src/shared/testids/testids';

export class GateConsole {
  page: Page;

  constructor(page: Page) {
    this.page = page;
  }

  // Пункты Actions-меню с вариантами (approve/rework/takeover) открывают подменю
  // наведением, но hover сразу после открытия меню не срабатывает (анимация меню
  // «съедает» mouseenter и повторного события нет) — переповторяем hover, пока
  // подменю не появится, затем кликаем пункт (click сам ждёт видимости).
  private async openSubmenu(parent: Locator, item: Locator): Promise<void> {
    for (let attempt = 0; !(await item.isVisible().catch(() => false)); attempt++) {
      if (attempt >= 10) {
        throw new Error('submenu did not open after repeated hover');
      }
      await parent.hover();
      await this.page.waitForTimeout(200);
    }
    await item.click();
  }

  async approve(comment?: string): Promise<void> {
    await this.page.getByRole('button', { name: /^(Actions|Действия)$/ }).click();
    await this.openSubmenu(
      this.page.getByRole('menu').getByText(/^(Approve|Одобрить)$/),
      this.page.getByTestId(TESTIDS.gate.approveOpen),
    );
    const drawer = this.page.getByTestId(TESTIDS.gate.actionDrawer);
    await drawer.waitFor({ state: 'visible' });
    if (comment) {
      await drawer.getByTestId(TESTIDS.gate.approveComment).fill(comment);
    }
    await drawer.getByTestId(TESTIDS.gate.approveConfirm).click();
  }

  async requestApprovalReview(comment?: string): Promise<void> {
    await this.page.getByRole('button', { name: /^(Actions|Действия)$/ }).click();
    await this.openSubmenu(
      this.page.getByRole('menu').getByText(/^(Approve|Одобрить результат)$/),
      this.page.getByTestId(TESTIDS.gate.approveReviewOpen),
    );
    const drawer = this.page.getByTestId(TESTIDS.gate.actionDrawer);
    await drawer.waitFor({ state: 'visible' });
    if (comment) await drawer.getByTestId(TESTIDS.gate.approveComment).fill(comment);
    await drawer.getByTestId(TESTIDS.gate.approveConfirm).click();
  }

  async reviewDecision(verdict: 'approve' | 'rework', comment: string): Promise<void> {
    await this.page.getByRole('button', { name: /^(Actions|Действия)$/ }).click();
    await this.page.getByRole('menuitem', {
      name: verdict === 'approve' ? /^(Approve|Одобрить результат)$/ : /^(Rework|Отправить на доработку)$/,
    }).click({ timeout: 15_000 });
    const dialog = this.page.getByRole('dialog').filter({ hasText: /This decision cannot be changed\.|Это решение нельзя изменить\./ });
    await dialog.getByRole('textbox').fill(comment);
    await dialog.getByRole('button', { name: /^(Confirm decision|Подтвердить решение)$/ }).click();
  }

  async requestRework(instruction: string): Promise<void> {
    await this.page.getByRole('button', { name: /^(Actions|Действия)$/ }).click();
    await this.page.getByTestId(TESTIDS.gate.reworkOpen).click();
    const drawer = this.page.getByTestId(TESTIDS.gate.actionDrawer);
    await drawer.waitFor({ state: 'visible' });
    await drawer.getByTestId(TESTIDS.gate.reworkInstruction).fill(instruction);
    await drawer.getByTestId(TESTIDS.gate.reworkConfirm).click();
  }

  async open(runId: string, gateId: string, gateKind: string): Promise<void> {
    await this.page.goto(`/#/gate-input?runId=${runId}&gateId=${gateId}&gateKind=${gateKind}`);
  }

  async openRework(): Promise<Locator> {
    const direct = this.page.getByTestId(TESTIDS.gate.reworkOpen);
    const actions = this.page.getByRole('button', { name: /^(Actions|Действия)$/ });
    await direct.or(actions).first().waitFor({ state: 'visible' });
    if (!(await direct.isVisible())) await actions.click();
    await direct.click();
    const drawer = this.page.getByTestId(TESTIDS.gate.actionDrawer);
    await drawer.waitFor({ state: 'visible' });
    return drawer;
  }

  async includeReworkBranch(body: string, included: boolean): Promise<void> {
    const drawer = this.page.getByTestId(TESTIDS.gate.actionDrawer);
    await drawer.getByRole('checkbox', { name: new RegExp(body) }).setChecked(included);
  }

  async openArtifactSource(path: string): Promise<void> {
    const artifacts = this.page.getByRole('radio', { name: /^(Artifacts|Артефакты)$/ });
    const showDiff = this.page.getByRole('button', { name: /^(Show diff|Показать diff)$/ });
    await artifacts.or(showDiff).first().waitFor({ state: 'attached' });
    if (await showDiff.isVisible()) await showDiff.click();
    await artifacts.locator('..').click();
    await this.page.getByTitle(path, { exact: true }).and(this.page.getByRole('button')).click();
    await this.page.getByRole('radio', { name: /^(Source|Исходник)$/ }).locator('..').click();
  }

  async editInputSource(path: string, content: string): Promise<void> {
    const showDiff = this.page.getByRole('button', { name: /^(Show diff|Показать diff)$/ });
    if (await showDiff.isVisible()) await showDiff.click();
    await this.page.getByRole('radio', { name: /^(Editable|Редактируемые) \(/ }).locator('..').click();
    await this.page.getByTitle(path, { exact: true }).and(this.page.getByRole('button')).click();
    await this.page.getByRole('radio', { name: /^(Source|Исходник)$/ }).locator('..').click();
    await this.page.locator('.monaco-editor:visible .view-lines .view-line').first().click();
    await this.page.keyboard.press('ControlOrMeta+A');
    await this.page.keyboard.insertText(content);
  }

  async commentOnFirstSourceLine(body: string): Promise<void> {
    const line = this.page.locator('.monaco-editor:visible .view-lines .view-line').first();
    await line.click();
    await this.page.keyboard.press('Home');
    await this.page.keyboard.press('Shift+End');
    await line.click({ button: 'right' });
    await this.page.getByText(/^(Add review comment|Добавить комментарий ревью)$/).click();
    await this.page.getByTestId(TESTIDS.gate.commentBody).fill(body);
    await this.page.getByTestId(TESTIDS.gate.commentSave).click();
  }

  async reworkPreview(): Promise<string> {
    const preview = this.page.getByTestId(TESTIDS.gate.reworkPreview);
    await this.page.locator('details').filter({ has: preview }).locator('summary').click();
    return await preview.textContent() ?? '';
  }

  async replyToComment(id: string, body: string): Promise<void> {
    const history = this.page.getByRole('button', { name: /^(Discussion history|История обсуждений)$/ });
    if (await history.isVisible()) await history.click();
    const thread = this.page.locator(`[data-comment-id="${id}"]`);
    await thread.getByTestId(TESTIDS.gate.commentReplyBody).fill(body);
    await thread.getByTestId(TESTIDS.gate.commentReplySend).click();
  }

  async confirmRework(): Promise<void> {
    await this.page.getByTestId(TESTIDS.gate.actionDrawer).getByTestId(TESTIDS.gate.reworkConfirm).click();
  }

  async takeOver(): Promise<void> {
    await this.page.getByRole('button', { name: /^(Actions|Действия)$/ }).click();
    await this.openSubmenu(
      this.page.getByTestId(TESTIDS.gate.takeoverStart),
      this.page.getByRole('menuitem', { name: 'Browser Editor' }),
    );
    const confirm = this.page.getByTestId(TESTIDS.gate.takeoverConfirm);
    await confirm.waitFor({ state: 'visible' });
    await confirm.click();
  }
}
