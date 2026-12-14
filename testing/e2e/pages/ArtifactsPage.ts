import type { Page } from '@playwright/test';
import { TESTIDS } from '../../../frontend/src/shared/testids/testids';

export class ArtifactsPage {
  page: Page;

  constructor(page: Page) {
    this.page = page;
  }

  async open(runId: string): Promise<this> {
    await this.page.goto(`/#/artifacts?runId=${runId}`);
    return this;
  }

  item(artifactKey: string) {
    return this.page.getByTestId(TESTIDS.artifact.item(artifactKey));
  }

  empty() {
    return this.page.getByTestId(TESTIDS.artifact.empty);
  }
}
