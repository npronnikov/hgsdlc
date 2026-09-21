import { test as base, type TestInfo } from '@playwright/test';

const starts = new WeakMap<TestInfo, number>();

/** Auto fixture starts before page/request setup and shares the test's timeout. */
export const test = base.extend<{ gateTurnBudget: void }>({
  gateTurnBudget: [async ({}, use, info) => {
    starts.set(info, Date.now());
    try { await use(); } finally { starts.delete(info); }
  }, { auto: true }],
});

export function elapsedTestTime(): number {
  const start = starts.get(test.info());
  if (start === undefined) throw new Error('Gate checks require the assistant-test fixture');
  return Date.now() - start;
}
