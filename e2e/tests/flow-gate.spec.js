import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { dirname, resolve } from 'node:path';
import { test, expect } from '@playwright/test';
import { setupSmokeRun } from '../fixtures/suite-b-setup.js';

// Bearer-токен для прямых API-ассертов статуса (APIRequestContext не подставляет его сам).
const __dirname = dirname(fileURLToPath(import.meta.url));
function authToken() {
  const statePath = process.env.E2E_STORAGE_STATE
    ? resolve(process.env.E2E_STORAGE_STATE)
    : resolve(__dirname, '../storageState.json');
  const state = JSON.parse(readFileSync(statePath, 'utf8'));
  return state.origins?.[0]?.localStorage?.find((it) => it.name === 'authToken')?.value;
}

test.describe.serial('Suite B: flow lifecycle + gate', () => {
  let runId;
  const token = authToken();
  const bearer = { Authorization: `Bearer ${token}` };

  test.beforeAll(async ({ request }) => {
    ({ runId } = await setupSmokeRun(request));
  });

  test('B1–B3: smoke-flow → human_input → human_approval → completed', async ({ page, request }) => {
    // B1: run уже запущен через API, command-нода отработала → идём в Run Console.
    // admin (роль ADMIN) остаётся на /run-console (не редиректится на /product-pipeline).
    // Приложение на HashRouter — маршрут и query живут в hash-фрагменте.
    await page.goto(`/#/run-console?runId=${runId}`);

    // Вкладка «Gate» авто-открывается на human_input. Дожидаемся action-рейла гейта.
    const submitInput = page.getByRole('button', { name: 'Submit input' });
    await expect(submitInput).toBeVisible({ timeout: 30000 });

    // B2: human_input. Открываем опросник input/questionnaire.json и заполняем ОБА
    // обязательных поля формы: «Change summary» (textarea) и «Risk level» (radio).
    // Без заполнения required-поля Risk level клиентская валидация блокирует Submit
    // (тост «Required: Risk level»), а без изменения обязательного артефакта Submit — no-op.
    await page.getByRole('button', { name: /input\/questionnaire\.json/ }).click();
    await page.locator('textarea').first().fill('e2e change summary');
    await page.locator('input[type=radio][value=low]').first().check();
    await submitInput.click();

    // Переход на approval-гейт: на рейле появляется кнопка Approve.
    const approveRail = page.getByRole('button', { name: 'Approve' });
    await expect(approveRail).toBeVisible({ timeout: 30000 });

    // B3: human_approval → Approve открывает правый Drawer «Approve Project Changes»
    // со ВТОРОЙ кнопкой Approve в футере — подтверждаем, скоупясь на .ant-drawer.
    await approveRail.click();
    const drawer = page.locator('.ant-drawer');
    await expect(drawer).toBeVisible({ timeout: 15000 });
    await drawer.getByRole('button', { name: 'Approve' }).click();

    // Ассерт финального статуса — ground truth через API (надёжнее UI-тега).
    await expect
      .poll(
        async () => {
          const res = await request.get(`/api/runs/${runId}`, { headers: bearer });
          const json = await res.json();
          return json?.data?.status;
        },
        { timeout: 30000, intervals: [1000] },
      )
      .toBe('completed');
  });
});
