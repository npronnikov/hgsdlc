import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { fireEvent, render, screen, waitFor } from '@testing-library/react';

/**
 * Тесты компонента <LanguageSwitcher/>.
 *
 * Контракт v2:
 *   - рендерит Segmented с RU/EN;
 *   - по клику вызывает setLocale() → меняет i18n.language + пишет localStorage;
 *   - отражает активный язык в value Segmented.
 *
 * i18n инициализирован в test-setup.ts, поэтому хуки useTranslation работают сразу.
 */

import { i18n, LOCALE_STORAGE_KEY } from '@shared/i18n/index';
import { LanguageSwitcher } from './LanguageSwitcher';

describe('<LanguageSwitcher />', () => {
  beforeEach(async () => {
    localStorage.clear();
    await i18n.changeLanguage('en');
  });

  afterEach(async () => {
    localStorage.clear();
    await i18n.changeLanguage('en');
  });

  it('renders RU and EN options', () => {
    render(<LanguageSwitcher />);
    expect(screen.getByText('RU')).toBeInTheDocument();
    expect(screen.getByText('EN')).toBeInTheDocument();
  });

  it('shows EN as active when i18n.language is "en"', () => {
    render(<LanguageSwitcher />);
    // antd Segmented помечает активный <label> классом `ant-segmented-item-selected`,
    // а его внутренний <input type="radio"> получает атрибут `checked`.
    const enControl = screen.getByText('EN').closest('label');
    expect(enControl?.classList.contains('ant-segmented-item-selected')).toBe(true);
    expect(enControl?.querySelector('input[checked]')).not.toBeNull();
  });

  it('switches to RU on click and persists to localStorage', async () => {
    render(<LanguageSwitcher />);
    fireEvent.click(screen.getByText('RU'));

    await waitFor(() => {
      expect(i18n.language).toMatch(/^ru/);
    });
    expect(localStorage.getItem(LOCALE_STORAGE_KEY)).toBe('ru');

    // Segmented отрисовался заново с активным RU после события languageChanged.
    const ruControl = screen.getByText('RU').closest('label');
    expect(ruControl?.classList.contains('ant-segmented-item-selected')).toBe(true);
  });

  it('reflects externally-driven i18n language change', async () => {
    render(<LanguageSwitcher />);
    await i18n.changeLanguage('ru');

    await waitFor(() => {
      const ruControl = screen.getByText('RU').closest('label');
      expect(ruControl?.classList.contains('ant-segmented-item-selected')).toBe(true);
    });
  });
});
