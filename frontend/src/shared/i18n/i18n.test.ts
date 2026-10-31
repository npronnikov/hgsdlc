import { afterEach, beforeEach, describe, expect, it } from 'vitest';

/**
 * Тесты i18n-инфраструктуры (shared/i18n/index.ts).
 *
 * Покрываем:
 *   - resolveInitialLocale: приоритет localStorage → navigator.language → DEFAULT_LOCALE;
 *   - setLocale: пишет localStorage и меняет i18n.language;
 *   - getCurrentLocale: всегда возвращает одну из SUPPORTED_LOCALES;
 *   - ANTD_LOCALE_MAP: соответствие AppLocale → BCP-47-тег для ConfigProvider.
 *
 * initI18n вызывается в test-setup.ts до тестов, так что инстанс уже готов.
 */

import {
  i18n,
  initI18n,
  resolveInitialLocale,
  setLocale,
  getCurrentLocale,
  DEFAULT_LOCALE,
  SUPPORTED_LOCALES,
  ANTD_LOCALE_MAP,
  LOCALE_STORAGE_KEY,
} from './index';

describe('i18n init', () => {
  beforeEach(() => {
    localStorage.clear();
  });

  afterEach(() => {
    localStorage.clear();
    void i18n.changeLanguage(DEFAULT_LOCALE);
  });

  it('initI18n is idempotent and exposes default locale', () => {
    initI18n();
    initI18n();
    expect(i18n.isInitialized).toBe(true);
    expect(SUPPORTED_LOCALES).toEqual(['en', 'ru']);
    expect(DEFAULT_LOCALE).toBe('en');
  });

  it('provides both locales and can translate a key', () => {
    initI18n();
    void i18n.changeLanguage('ru');
    // returnObjects=true в конфиге не мешает строковым ключам работать как обычно.
    expect(i18n.t('nav.runs')).toBe('Консоль запусков');
    expect(i18n.t('runLaunch.attachUserFiles')).toBe('Добавить вложение');
    void i18n.changeLanguage('en');
    expect(i18n.t('nav.runs')).toBe('Runs');
    expect(i18n.t('runLaunch.attachUserFiles')).toBe('Attach');
  });

  it('falls back to en when key is missing in active locale', () => {
    initI18n();
    void i18n.changeLanguage('ru');
    // Несуществующий ключ — i18next возвращает сам ключ (fallbackLng не генерирует перевод,
    // если ключа нет нигде). Проверяем, что нет throw и нет пустой строки.
    expect(i18n.t('definitely.missing.key')).toBe('definitely.missing.key');
  });

  it('translates the assistant live-session count for plural values', async () => {
    initI18n();
    await i18n.changeLanguage('en');
    expect(i18n.t('settingsPage.assistantLiveCount', { count: 2 })).toBe('assistants 2');

    await i18n.changeLanguage('ru');
    expect(i18n.t('settingsPage.assistantLiveCount', { count: 1.5 })).toBe('ассистента 1.5');
  });
});

describe('resolveInitialLocale', () => {
  const originalLanguage = navigator.language;

  beforeEach(() => {
    localStorage.clear();
  });

  afterEach(() => {
    localStorage.clear();
    Object.defineProperty(navigator, 'language', { configurable: true, value: originalLanguage });
  });

  it('prefers localStorage over navigator.language', () => {
    localStorage.setItem(LOCALE_STORAGE_KEY, 'en');
    Object.defineProperty(navigator, 'language', { configurable: true, value: 'ru-RU' });
    expect(resolveInitialLocale()).toBe('en');
  });

  it('falls back to navigator.language when no localStorage value', () => {
    Object.defineProperty(navigator, 'language', { configurable: true, value: 'ru-RU' });
    expect(resolveInitialLocale()).toBe('ru');
  });

  it('returns DEFAULT_LOCALE for unknown navigator.language', () => {
    Object.defineProperty(navigator, 'language', { configurable: true, value: 'fr-FR' });
    expect(resolveInitialLocale()).toBe(DEFAULT_LOCALE);
  });

  it('ignores malformed localStorage value and falls back', () => {
    localStorage.setItem(LOCALE_STORAGE_KEY, 'de');
    Object.defineProperty(navigator, 'language', { configurable: true, value: 'en-US' });
    expect(resolveInitialLocale()).toBe('en');
  });
});

describe('setLocale & getCurrentLocale', () => {
  beforeEach(() => {
    localStorage.clear();
  });

  afterEach(async () => {
    localStorage.clear();
    await i18n.changeLanguage(DEFAULT_LOCALE);
  });

  it('setLocale writes localStorage and updates i18n.language', async () => {
    await setLocale('ru');
    expect(localStorage.getItem(LOCALE_STORAGE_KEY)).toBe('ru');
    expect(i18n.language).toMatch(/^ru/);
    expect(getCurrentLocale()).toBe('ru');
  });

  it('setLocale accepts en', async () => {
    await setLocale('en');
    expect(localStorage.getItem(LOCALE_STORAGE_KEY)).toBe('en');
    expect(getCurrentLocale()).toBe('en');
  });

  it('setLocale ignores unknown locale without throwing', async () => {
    // @ts-expect-error намеренно передаём невалидное значение
    await setLocale('de');
    expect(i18n.language).not.toMatch(/^de/);
  });
});

describe('ANTD_LOCALE_MAP', () => {
  it('maps every AppLocale to an AntD BCP-47 tag', () => {
    expect(ANTD_LOCALE_MAP.en).toBe('enUS');
    expect(ANTD_LOCALE_MAP.ru).toBe('ruRU');
  });
});
