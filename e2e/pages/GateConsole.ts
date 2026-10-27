import type { Page } from '@playwright/test';
import { TESTIDS } from '../../frontend/src/shared/testids/testids';

export class GateConsole {
  page: Page;

  constructor(page: Page) {
    this.page = page;
  }

  async approve(comment?: string): Promise<void> {
    await this.page.getByRole('button', { name: /^(Actions|Действия)$/ }).click();
    // С reviewers прямое одобрение находится в подменю, открываемом наведением.
    await this.page.getByRole('menu').getByText(/^(Approve|Одобрить)$/).hover();
    await this.page.getByTestId(TESTIDS.gate.approveOpen).click();
    const drawer = this.page.getByTestId(TESTIDS.gate.actionDrawer);
    await drawer.waitFor({ state: 'visible' });
    if (comment) {
      await drawer.getByTestId(TESTIDS.gate.approveComment).fill(comment);
    }
    await drawer.getByTestId(TESTIDS.gate.approveConfirm).click();
  }

  async takeOver(): Promise<void> {
    await this.page.getByRole('button', { name: /^(Actions|Действия)$/ }).click();
    await this.page.getByTestId(TESTIDS.gate.takeoverStart).click();
    await this.page.getByRole('menuitem', { name: 'Browser Editor' }).click();
    const confirm = this.page.getByTestId(TESTIDS.gate.takeoverConfirm);
    await confirm.waitFor({ state: 'visible' });
    await confirm.click();
  }
}
