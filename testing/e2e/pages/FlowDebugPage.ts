import { expect, type Page } from '@playwright/test';
import { TESTIDS } from '../../../frontend/src/shared/testids/testids';

export class FlowDebugPage {
  page: Page;

  constructor(page: Page) {
    this.page = page;
  }

  async open(flowCanonicalName: string): Promise<this> {
    await this.page.goto(`/#/flow-debug?flowId=${encodeURIComponent(flowCanonicalName)}`);
    return this;
  }

  /** Спиннер загрузки ушёл — меню Actions отрисовано. */
  async waitForLoaded(timeout = 30000): Promise<this> {
    await this.page.getByRole('button', { name: /^Actions/ }).waitFor({ state: 'visible', timeout });
    return this;
  }

  /** Проект выбирается в модалке Run Draft (паритет со страницей запуска). */
  async chooseProject(projectName: string): Promise<this> {
    const select = this.page.getByRole('dialog').getByTestId(TESTIDS.flowDebug.projectSelect);
    await select.locator('.ant-select-selector').click();
    const search = select.getByRole('combobox');
    await search.fill(projectName);
    await search.press('Enter');
    await expect(select).toContainText(projectName);
    return this;
  }

  async clickRunDraft(): Promise<this> {
    await this.openActions();
    await this.page.getByTestId(TESTIDS.flowDebug.runDraftOpen).click();
    return this;
  }

  async openActions(): Promise<this> {
    const button = this.page.locator('.page-header-controls').getByRole('button', { name: /^(Actions|Действия)/ });
    const menu = this.page.locator('.ant-dropdown:visible').getByRole('menu');
    await button.click();
    if (!(await menu.waitFor({ state: 'visible', timeout: 2000 }).then(() => true, () => false))) {
      await button.click();
      await menu.waitFor({ state: 'visible', timeout: 5000 });
    }
    return this;
  }

  dialog() {
    return this.page.getByRole('dialog');
  }

  async fillFeatureRequest(text: string): Promise<this> {
    await this.dialog().getByTestId(TESTIDS.flowDebug.runDraftFeatureRequest).fill(text);
    return this;
  }

  async confirmRunDraft(): Promise<this> {
    await this.dialog().getByTestId(TESTIDS.flowDebug.runDraftConfirm).click();
    return this;
  }

  runRow(runId: string) {
    return this.page.getByTestId(TESTIDS.flowDebug.runsRow).filter({ hasText: runId.slice(-6) });
  }
}
