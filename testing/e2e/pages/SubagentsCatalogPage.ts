import type { Page } from '@playwright/test';
import { TESTIDS } from '../../../frontend/src/shared/testids/testids';

export class SubagentsCatalogPage {
  page: Page;

  constructor(page: Page) {
    this.page = page;
  }

  async open(agent = 'claude'): Promise<this> {
    await this.page.goto(`/#/subagents?codingAgent=${agent}`);
    return this;
  }

  async search(text: string): Promise<this> {
    await this.page.getByTestId(TESTIDS.catalog.subagentSearch).fill(text);
    return this;
  }

  card(subagentId: string) {
    return this.page.getByTestId(TESTIDS.catalog.subagentCard(subagentId));
  }

  statusOf(subagentId: string) {
    return this.page.getByTestId(TESTIDS.catalog.subagentStatus(subagentId));
  }
}
