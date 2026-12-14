import type { Page } from '@playwright/test';
import { chooseAntSelectOption } from '../lib/antd';
import { TESTIDS } from '../../../frontend/src/shared/testids/testids';

export class AdminUsersPage {
  page: Page;

  constructor(page: Page) {
    this.page = page;
  }

  async open(): Promise<this> {
    await this.page.goto('/#/users');
    return this;
  }

  async clickNewTeam(): Promise<this> {
    await this.page.getByTestId(TESTIDS.admin.newTeam).click();
    return this;
  }

  async clickNewUser(): Promise<this> {
    await this.page.getByTestId(TESTIDS.admin.newUser).click();
    return this;
  }

  dialog() {
    return this.page.getByRole('dialog');
  }

  async choose(selectTestid: string, optionText: string): Promise<this> {
    await chooseAntSelectOption(this.page, this.dialog().getByTestId(selectTestid), optionText);
    return this;
  }

  teamCardByName(name: string) {
    return this.page.getByTestId(TESTIDS.admin.teamCard).filter({ hasText: name });
  }

  userRowByUsername(username: string) {
    return this.page.getByTestId(TESTIDS.admin.userRow).filter({ hasText: username });
  }
}
