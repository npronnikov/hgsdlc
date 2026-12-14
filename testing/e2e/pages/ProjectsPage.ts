import type { Page } from '@playwright/test';
import { chooseAntSelectOption } from '../lib/antd';
import { TESTIDS } from '../../../frontend/src/shared/testids/testids';

export class ProjectsPage {
  page: Page;

  constructor(page: Page) {
    this.page = page;
  }

  async open(): Promise<this> {
    await this.page.goto('/#/projects');
    return this;
  }

  async clickNew(): Promise<this> {
    await this.page.getByTestId(TESTIDS.project.new).click();
    return this;
  }

  dialog() {
    return this.page.getByRole('dialog');
  }

  async chooseTeam(teamName: string): Promise<this> {
    await chooseAntSelectOption(this.page, this.dialog().getByTestId(TESTIDS.project.team), teamName);
    return this;
  }

  cardByName(name: string) {
    return this.page.getByTestId(TESTIDS.project.card).filter({ hasText: name });
  }
}
