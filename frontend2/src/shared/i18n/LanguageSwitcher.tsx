/**
 * Переключатель языка интерфейса (RU ↔ EN).
 *
 * Самодостаточный компонент (без props) — паттерн такой же, как у <VersionSwitcher/> и
 * <ThemeModeProvider/>: значение берёт из i18n.language, смену делает через setLocale()
 * (которая пишет localStorage и сразу меняет язык без reload). Монтируется в шапке AppShell
 * рядом с VersionSwitcher.
 *
 * AntD Segmented выбран для визуальной консистентности с VersionSwitcher.
 */
import { useEffect, useState } from 'react';
import { Segmented, Tooltip } from 'antd';
import { useTranslation } from 'react-i18next';
import {
  SUPPORTED_LOCALES,
  setLocale,
  LOCALE_STORAGE_KEY,
  type AppLocale,
} from '@shared/i18n/index';

interface LanguageOption {
  label: string;
  value: AppLocale;
}

const OPTIONS: readonly LanguageOption[] = [
  { label: 'RU', value: 'ru' },
  { label: 'EN', value: 'en' },
];

/**
 * Читает текущую локаль из i18n, приводя к типу AppLocale. Если в i18n.language
 * что-то непредвиденное (например, частичный тег 'ru-RU'), нормализуем через стартовый
 * символ. Гарантирует, что Segmented всегда показывает одно из SUPPORTED_LOCALES.
 */
function readCurrentLocale(rawLanguage: string | undefined): AppLocale {
  if (!rawLanguage) return 'en';
  const normalized = rawLanguage.toLowerCase();
  if (normalized.startsWith('ru')) return 'ru';
  return 'en';
}

export function LanguageSwitcher(): JSX.Element {
  const { i18n: instance, t } = useTranslation();
  const [current, setCurrent] = useState<AppLocale>(() => readCurrentLocale(instance.language));

  // i18n.language меняется асинхронно после changeLanguage — подписываемся через
  // languageChanged-событие, чтобы Segmented корректно отражал активный язык.
  useEffect(() => {
    const handler = (lng: string): void => {
      setCurrent(readCurrentLocale(lng));
    };
    instance.on('languageChanged', handler);
    return () => {
      instance.off('languageChanged', handler);
    };
  }, [instance]);

  const handleChange = (value: AppLocale): void => {
    if (!SUPPORTED_LOCALES.includes(value)) return;
    void setLocale(value);
  };

  return (
    <Tooltip title={t('language.switcherTooltip')}>
      <Segmented
        // data-testid для e2e/parity-тестов — единый паттерн с другими шапочными виджетами.
        data-testid="language-switcher"
        size="small"
        value={current}
        onChange={(value) => handleChange(value as AppLocale)}
        options={OPTIONS as unknown as { label: string; value: string }[]}
      />
    </Tooltip>
  );
}

export default LanguageSwitcher;

/**
 * Re-export констант для удобства тестов и для пользы других модулей.
 * LOCALE_STORAGE_KEY экспортирован также из index.ts — оставлено для обратной совместимости
 * с импортом прямо из файла компонента.
 */
export { LOCALE_STORAGE_KEY };
