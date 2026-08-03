// Вспомогательные функции для AntD-компонентов в e2e: детерминированный выбор option в Select.
// Подробности обхода сложностей AntD (width:0, concurrent dropdowns, virtualization) — в README.
import type { Page, Locator } from '@playwright/test';

/**
 * Открыть Select и выбрать option по видимому тексту.
 * @param select — корень .ant-select (по data-testid)
 * @param optionText — видимый текст option (label)
 */
export async function chooseAntSelectOption(
  page: Page,
  select: Locator,
  optionText: string,
  { timeout = 5000 }: { timeout?: number } = {},
): Promise<void> {
  await select.scrollIntoViewIfNeeded().catch(() => {});
  const listId = await select.locator('input[role="combobox"]').getAttribute('aria-controls');
  await select.locator('.ant-select-selector').click();

  const dropdown = listId
    ? page.locator(`.ant-select-dropdown:has([id="${listId}"])`)
    : page.locator('.ant-select-dropdown:not(.ant-select-dropdown-hidden)');
  await dropdown.waitFor({ state: 'visible', timeout });
  const option = dropdown.locator('.ant-select-item-option-content', { hasText: optionText });

  // Короткий список — option уже в DOM.
  if (await option.count() > 0) {
    await option.first().click();
    return;
  }

  // Виртуализированный длинный список — скроллим holder, пока option не отрендерится.
  const holder = dropdown.locator('.rc-virtual-list-holder').first();
  const deadline = Date.now() + timeout;
  while (Date.now() < deadline) {
    await holder
      .evaluate((el) => {
        (el as HTMLElement).scrollTop += 240;
      })
      .catch(() => {});
    await page.waitForTimeout(40);
    if (await option.count() > 0) {
      await option.first().click();
      return;
    }
  }
  throw new Error(
    `AntD Select option "${optionText}" not found: list virtualized, option never rendered after scroll`,
  );
}
