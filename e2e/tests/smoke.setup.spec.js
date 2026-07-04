import { test, expect } from '@playwright/test';

test('harness boots', async () => {
  expect(1 + 1).toBe(2);
});
