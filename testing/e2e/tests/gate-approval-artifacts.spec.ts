import { test, expect } from '@playwright/test';
import { World } from '../fixtures/api-world';
import { GateConsole } from '../pages/GateConsole';

test('approval opens the referenced final report and keeps the draft behind All Run artifacts', async ({ page, request }) => {
  const world = new World(request);
  await world.withProject();
  await world.importFlow('approval-run-context');
  await world.launchRun();
  const gateId = await world.waitForGate('human_approval');
  await new GateConsole(page).open(world.runId!, gateId, 'human_approval');

  const artifact = (path: string) => page.getByTitle(`.hgsdlc/nodes/${path}`, { exact: true }).and(page.getByRole('button'));
  const draft = artifact('draft/attempt-1/report.md');
  const status = artifact('draft/attempt-1/status.json');
  const all = page.getByRole('checkbox', { name: /^(All Run artifacts|Все артефакты Run)$/ });
  const ready = page.getByText('Готово к согласованию', { exact: true });

  await expect(artifact('final/attempt-1/report.md')).toBeVisible();
  await expect(ready).toBeVisible();
  await expect(draft).toHaveCount(0);
  await expect(status).toHaveCount(0);
  await all.check();
  await expect(status).toBeVisible();
  await draft.click();
  await expect(page.getByText('Черновик', { exact: true })).toBeVisible();
  await all.uncheck();
  await expect(draft).toHaveCount(0);
  await expect(ready).toBeVisible();
});
