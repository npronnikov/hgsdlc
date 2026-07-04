import { test, expect } from '@playwright/test';

// A1 и A2 проверяют сам логин/логаут — работаем без сохранённой сессии.
test.describe('Auth (без сессии)', () => {
  test.use({ storageState: { cookies: [], origins: [] } });

  test('A1: успешный логин admin/admin → /overview', async ({ page }) => {
    await page.goto('/login');
    await page.locator('#username').fill('admin');
    await page.locator('#password').fill('admin');
    await page.locator('button[type="submit"]').click();
    await expect(page).toHaveURL(/\/overview$/);
  });

  test('A1b: неверный пароль → видимая ошибка, остаёмся на /login', async ({ page }) => {
    await page.goto('/login');
    await page.locator('#username').fill('admin');
    await page.locator('#password').fill('wrong-password');
    await page.locator('button[type="submit"]').click();
    // AntD <Alert> с текстом ошибки логина.
    await expect(page.locator('.ant-alert-error')).toBeVisible();
    await expect(page).toHaveURL(/\/login/);
  });

  test('A2: защищённый маршрут без сессии → редирект на /login', async ({ page }) => {
    await page.goto('/overview');
    await expect(page).toHaveURL(/\/login/);
  });
});

// A3 использует storageState (залогинен как admin).
test.describe('Navigation (залогинен)', () => {
  test('A3: после логина доступен /overview и виден навигационный шелл', async ({ page }) => {
    await page.goto('/overview');
    await expect(page).toHaveURL(/\/overview$/);
    // Боковое меню AntD присутствует (шелл отрисован).
    await expect(page.locator('.ant-menu, nav').first()).toBeVisible();
  });
});
