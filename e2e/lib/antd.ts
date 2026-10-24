// Вспомогательные функции для AntD-компонентов в e2e: детерминированный выбор option в Select.
// Подробности обхода сложностей AntD (width:0, concurrent dropdowns, virtualization) — в README.
import type { Page, Locator } from '@playwright/test';

/**
 * Нормализация для сверки «значение ↔ видимый label»: antd рендерит в option только
 * label (локализованный), а тесты часто знают значение (id роли, 'TEAM_MEMBER').
 * 'TEAM_MEMBER' ≡ 'Team member' — сравниваем без регистра/пробелов/подчёркиваний.
 */
function normalize(value: string): string {
  return value.trim().toLowerCase().replace(/[\s_-]+/g, '');
}

/** Индекс отрисованного option, чей label нормализованно равен искомому тексту; -1 если нет. */
async function findOptionByNormalizedLabel(dropdown: Locator, optionText: string): Promise<number> {
  return dropdown.evaluate(
    (root, target) => {
      const normalize = (value: string): string => value.trim().toLowerCase().replace(/[\s_-]+/g, '');
      const options = Array.from(root.querySelectorAll<HTMLElement>('.ant-select-item-option'));
      for (let i = 0; i < options.length; i++) {
        const option = options[i]!;
        const label = option.querySelector('.ant-select-item-option-content')?.textContent
          ?? option.title
          ?? '';
        if (normalize(label) === target) {
          return i;
        }
      }
      return -1;
    },
    normalize(optionText),
  );
}

/** Кликнуть найденный option: точное совпадение текста, иначе нормализованное (value ↔ label). */
async function clickMatchedOption(dropdown: Locator, optionText: string): Promise<boolean> {
  // Точное совпадение по видимому тексту — основной путь (label уже отрисован).
  const option = dropdown.locator('.ant-select-item-option-content', { hasText: optionText });
  if (await option.count() > 0) {
    await option.first().click();
    return true;
  }
  // Значение вместо label ('TEAM_MEMBER' → локализованный option «Team member»).
  const index = await findOptionByNormalizedLabel(dropdown, optionText);
  if (index >= 0) {
    await dropdown.locator('.ant-select-item-option').nth(index).locator('.ant-select-item-option-content').click();
    return true;
  }
  return false;
}

/**
 * Открыть Select и выбрать option по видимому тексту или значению
 * ('TEAM_MEMBER' выберет локализованный option «Team member»).
 * @param select — корень .ant-select (по data-testid)
 * @param optionText — видимый текст option (label) или его значение (id)
 */
export async function chooseAntSelectOption(
  page: Page,
  select: Locator,
  optionText: string,
  { timeout = 5000 }: { timeout?: number } = {},
): Promise<void> {
  await select.scrollIntoViewIfNeeded().catch(() => {});
  // Select может быть заблокирован, пока грузится каталог опций (например, роли) — ждём готовности.
  const combobox = select.locator('input[role="combobox"]');
  const disabledDeadline = Date.now() + timeout;
  while ((await select.evaluate((el) => el.classList.contains('ant-select-disabled')).catch(() => false))) {
    if (Date.now() > disabledDeadline) {
      throw new Error(`AntD Select is disabled (options catalog not loaded) for option "${optionText}"`);
    }
    await page.waitForTimeout(50);
  }
  const listId = await combobox.getAttribute('aria-controls');
  await select.locator('.ant-select-selector').click();

  const dropdown = listId
    ? page.locator(`.ant-select-dropdown:has([id="${listId}"])`)
    : page.locator('.ant-select-dropdown:not(.ant-select-dropdown-hidden)');
  await dropdown.waitFor({ state: 'visible', timeout });

  // Короткий список — option уже в DOM.
  if (await clickMatchedOption(dropdown, optionText)) {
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
    if (await clickMatchedOption(dropdown, optionText)) {
      return;
    }
  }
  const rendered = await dropdown.locator('.ant-select-item-option-content').allInnerTexts();
  throw new Error(
    `AntD Select option "${optionText}" not found; rendered options: [${rendered.join(' | ')}]`,
  );
}
