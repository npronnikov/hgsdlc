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
