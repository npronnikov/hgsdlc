import type { Page } from '@playwright/test';
import { chooseAntSelectOption } from '../lib/antd';
import { TESTIDS } from '../../frontend/src/shared/testids/testids';

export class FlowDebugPage {
  page: Page;

  constructor(page: Page) {
    this.page = page;
  }

  async open(flowCanonicalName: string): Promise<this> {
    await this.page.goto(`/#/flow-debug?flowId=${encodeURIComponent(flowCanonicalName)}`);
    return this;
  }

  /** Спиннер загрузки ушёл — header с кнопкой Run Draft отрисован. */
  async waitForLoaded(timeout = 30000): Promise<this> {
    await this.page.getByTestId(TESTIDS.flowDebug.runDraftOpen).waitFor({ state: 'visible', timeout });
    return this;
  }

  /** Проект выбирается в модалке Run Draft (паритет со страницей запуска). */
  async chooseProject(projectName: string): Promise<this> {
    await chooseAntSelectOption(
      this.page,
      this.page.getByRole('dialog').getByTestId(TESTIDS.flowDebug.projectSelect),
      projectName,
    );
    return this;
  }

  async clickRunDraft(): Promise<this> {
    await this.page.getByTestId(TESTIDS.flowDebug.runDraftOpen).click();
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
