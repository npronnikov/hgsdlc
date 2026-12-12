import { expect, test } from '@playwright/test';

test('website uses its own API and does not install a worker or expose desktop controls', async ({ page, baseURL }) => {
  await page.addInitScript(() => localStorage.setItem('hg.server:/', 'https://old-server.invalid'));
  const me = page.waitForResponse(new URL('/api/auth/me', baseURL).href);
  await page.goto('/#/overview');
  expect((await me).ok()).toBe(true);
  await expect(page.getByTestId('profile-menu')).toBeVisible();
  await expect(page.locator('link[rel="manifest"]')).toHaveCount(0);
  expect(await page.evaluate(async () => (await navigator.serviceWorker.getRegistrations()).length)).toBe(0);
  await page.getByTestId('profile-menu').click();
  await expect(page.getByRole('menuitem', { name: /Logout|Выйти/i })).toBeVisible();
  await expect(page.getByTestId('desktop-settings')).toHaveCount(0);
});

test('website retires only its previous worker at the matching scope', async ({ page }) => {
  await page.addInitScript(() => {
    Object.defineProperty(navigator.serviceWorker, 'getRegistration', {
      value: async () => ({
        scope: new URL('./', location.href).href,
        active: { scriptURL: new URL(location.search === '?other' ? 'other.js' : 'sw.js', location.href).href },
        unregister: async () => { sessionStorage.setItem('removed', 'yes'); },
      }),
    });
  });
  await page.goto('/?other#/overview');
  await expect(page.getByTestId('profile-menu')).toBeVisible();
  expect(await page.evaluate(() => sessionStorage.getItem('removed'))).toBeNull();
  await page.goto('/#/overview');
  await expect(page.getByTestId('profile-menu')).toBeVisible();
  expect(await page.evaluate(() => sessionStorage.getItem('removed'))).toBe('yes');
});
