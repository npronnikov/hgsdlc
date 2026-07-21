import i18n from 'i18next';
import { initReactI18next } from 'react-i18next';
import en from './locales/en.json';
import ru from './locales/ru.json';

/**
 * i18n-ядро приложения (frontend2).
 *
 * Контракт:
 *   - Две локали: 'en' (по умолчанию) и 'ru'. Английский выбран базовым для единообразия
 *     с остальным репо — если ключ не найден, показываем английский fallback, а не ключ.
 *   - Значение сохраняется в localStorage['hg-i18n-lang'] и приоритетнее браузерных настроек:
 *     явный выбор пользователя всегда выигрывает у navigator.language.
 *   - Переводы вшиты в бандл (никакой ленивой подгрузки) — объём словаря мал, а один бандл
 *     упрощает CI/тесты и совместим с shareable-URL: смену языка делаем мгновенно, без reload.
 *
 * Паритет с существующими утилитами shared/uiVersion.ts и shared/theme/ThemeContext.tsx:
 * тот же стиль resolveInitial-функции с приоритетом localStorage → browser-default.
 */

export type AppLocale = 'en' | 'ru';

export const SUPPORTED_LOCALES: readonly AppLocale[] = ['en', 'ru'];
export const DEFAULT_LOCALE: AppLocale = 'en';
export const LOCALE_STORAGE_KEY = 'hg-i18n-lang';

/**
 * Соответствие локали приложения → BCP-47 тег, который ждут AntD ConfigProvider и dayjs.
 * Используется в app/main.tsx для синхронизации локалей сторонних библиотек.
 */
export const ANTD_LOCALE_MAP: Readonly<Record<AppLocale, string>> = {
  en: 'enUS',
  ru: 'ruRU',
};

function isAppLocale(value: unknown): value is AppLocale {
  return typeof value === 'string' && (SUPPORTED_LOCALES as readonly string[]).includes(value);
}

/**
 * Локаль при старте SPA. Приоритет:
 *   1) localStorage (явный выбор пользователя — самый сильный сигнал);
 *   2) navigator.language / navigator.languages (если начинается с 'ru' → 'ru');
 *   3) DEFAULT_LOCALE.
 *
 * window guard — на случай SSR/тестов без DOM.
 */
export function resolveInitialLocale(): AppLocale {
  if (typeof window === 'undefined') return DEFAULT_LOCALE;
  try {
    const stored = window.localStorage.getItem(LOCALE_STORAGE_KEY);
    if (isAppLocale(stored)) return stored;
  } catch {
    // localStorage может быть недоступен (private mode / disabled) — игнорируем.
  }
  const navLang = (typeof navigator !== 'undefined' && navigator.language) || '';
  if (navLang.toLowerCase().startsWith('ru')) return 'ru';
  return DEFAULT_LOCALE;
}

/**
 * Изменить активную локаль с записью в localStorage. Возвращает результат i18n.changeLanguage
 * (Promise) — вызывающая сторона может дождаться применения перевода, если это важно.
 */
export function setLocale(locale: AppLocale): Promise<unknown> {
  if (!isAppLocale(locale)) return Promise.resolve();
  try {
    window.localStorage.setItem(LOCALE_STORAGE_KEY, locale);
  } catch {
    // ignore
  }
  return i18n.changeLanguage(locale);
}

/**
 * Текущая локаль как AppLocale. После init() всегда возвращает одну из SUPPORTED_LOCALES,
 * никогда не отдавая наружу несогласованные значения.
 */
export function getCurrentLocale(): AppLocale {
  const current = i18n.language;
  return isAppLocale(current) ? current : DEFAULT_LOCALE;
}

/**
 * Инициализация i18next. Вызывается ровно один раз в app/main.tsx перед createRoot.
 * Повторный вызов безопасен — i18n.use/init идемпотентны на одном инстансе, поэтому
 * тесты могут переинициализировать конфиг без ошибок.
 */
export function initI18n(): typeof i18n {
  if (!i18n.isInitialized) {
    void i18n
      .use(initReactI18next)
      .init({
        resources: {
          en: { translation: en },
          ru: { translation: ru },
        },
        lng: resolveInitialLocale(),
        fallbackLng: DEFAULT_LOCALE,
        interpolation: {
          // React уже экранирует значения, поэтому i18next не должен дублировать.
          escapeValue: false,
        },
        returnObjects: true,
        react: {
          useSuspense: false,
        },
      });
  }
  return i18n;
}

export { i18n };
export default i18n;
