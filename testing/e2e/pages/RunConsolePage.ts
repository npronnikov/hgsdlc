import type { Page } from '@playwright/test';
import { TESTIDS } from '../../../frontend/src/shared/testids/testids';

export class RunConsolePage {
  page: Page;

  constructor(page: Page) {
    this.page = page;
  }

  async open(runId: string): Promise<this> {
    await this.page.goto(`/#/run-console?runId=${runId}&view=classic`);
    return this;
  }

  async toggleMode(): Promise<void> {
    await this.page.getByTestId('profile-menu').click();
    await this.page.getByTestId('toggle-run-view').click();
  }

  async waitForGate(timeout = 30000): Promise<this> {
    await this.page.getByTestId(TESTIDS.gate.summaryCard).waitFor({ state: 'visible', timeout });
    return this;
  }

  statusBadge() {
    return this.page.getByTestId(TESTIDS.run.status);
  }

  async openFailureSnapshot(branch?: string) {
    await this.page.getByRole('button', { name: /Actions|Действия/ }).click();
    await this.page.getByRole('menuitem', { name: /Push to Git|Отправить в Git/ }).click();
    const field = this.page.getByTestId(TESTIDS.run.snapshotBranch);
    await field.waitFor();
    if (branch) await field.fill(branch);
    return field;
  }

  async openAtGate(runId: string): Promise<this> {
    await this.open(runId);
    await this.waitForGate();
    return this;
  }
}
