import type { Page } from '@playwright/test';
import { TESTIDS } from '../../../frontend/src/shared/testids/testids';

export interface HumanInputForm {
  summary?: string;
  risk?: string;
  areas?: string[];
  reviewer?: string;
}

export class GateInputPage {
  page: Page;

  constructor(page: Page) {
    this.page = page;
  }

  async open(runId: string, gateId: string, kind = 'human_input'): Promise<this> {
    await this.page.goto(`/#/gate-input?runId=${runId}&gateId=${gateId}&gateKind=${kind}`);
    return this;
  }

  async waitForForm(timeout = 20000): Promise<this> {
    await this.page.getByTestId(TESTIDS.humanInput.input('summary')).waitFor({ state: 'visible', timeout });
    return this;
  }

  async fillForm({ summary, risk = 'low', areas = [], reviewer }: HumanInputForm = {}): Promise<this> {
    if (summary !== undefined) {
      await this.page.getByTestId(TESTIDS.humanInput.input('summary')).fill(summary);
    }
    if (risk) {
      await this.page.getByTestId(TESTIDS.humanInput.option('risk', risk)).click();
    }
    for (const area of areas) {
      await this.page.getByTestId(TESTIDS.humanInput.option('areas', area)).click();
    }
    if (reviewer !== undefined) {
      await this.page.getByTestId(TESTIDS.humanInput.input('reviewer')).fill(reviewer);
    }
    return this;
  }

  async submit(): Promise<this> {
    await this.page.getByTestId(TESTIDS.gate.summaryCard).getByRole('button', { name: /^(Actions|Действия)$/ }).click();
    await this.page.getByTestId(TESTIDS.gate.submitInput).click();
    return this;
  }
}
