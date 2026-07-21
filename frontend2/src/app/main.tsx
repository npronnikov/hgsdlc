import { useEffect, useState } from 'react';
import { createRoot } from 'react-dom/client';
import { App as AntdApp, ConfigProvider } from 'antd';
import enUS from 'antd/es/locale/en_US';
import ruRU from 'antd/es/locale/ru_RU';
import dayjs from 'dayjs';
import 'dayjs/locale/ru';
import 'dayjs/locale/en';
import { App } from './App';
import 'antd/dist/reset.css';
import '../styles/theme.css';
import '../styles/styles.css';
import {
  ThemeModeProvider,
  useThemeMode,
  buildAntdTheme,
  configureNotifications,
  NotificationBootstrap,
  NOTIFICATION_CONFIG,
  ensureCryptoRandomUUID,
  syncUrlWithVersion,
  i18n,
  initI18n,
  type AppLocale,
} from '@shared/index';

ensureCryptoRandomUUID();
configureNotifications(NOTIFICATION_CONFIG);
// i18n инициализируется один раз до первого рендера, чтобы useTranslation в любом
// компоненте (включая AppShell) сразу получал готовый инстанс с актуальной локалью.
initI18n();
// Поднимаем ?ver=v1|v2 в URL из localStorage — чтобы nginx-роутинг и shareable-URL
// были консистентны. Без reload, чисто history.replaceState.
syncUrlWithVersion();

const ANTD_LOCALES: Record<AppLocale, typeof enUS> = {
  en: enUS,
  ru: ruRU,
};

function dayjsLocaleFor(locale: AppLocale): string {
  return locale === 'ru' ? 'ru' : 'en';
}

function mapLanguageTag(lng: string | undefined): AppLocale {
  return String(lng || '').toLowerCase().startsWith('ru') ? 'ru' : 'en';
}

function ThemedApp(): JSX.Element {
  const { isDark } = useThemeMode();
  // i18n.language — источник правды для AntD-locale/dayjs. При смене языка через
  // LanguageSwitcher подписка ниже перерисует ConfigProvider (новый AntD-locale),
  // переключит dayjs и, как следствие, форматы дат/DatePicker во всём приложении.
  const [locale, setLocaleState] = useState<AppLocale>(() => mapLanguageTag(i18n.language));

  useEffect(() => {
    const handler = (lng: string): void => {
      const next = mapLanguageTag(lng);
      dayjs.locale(dayjsLocaleFor(next));
      setLocaleState(next);
    };
    i18n.on('languageChanged', handler);
    // Приводим dayjs к той же локали, что в i18n при старте — на случай, если
    // в localStorage был сохранён 'ru'.
    dayjs.locale(dayjsLocaleFor(locale));
    return () => {
      i18n.off('languageChanged', handler);
    };
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  return (
    <ConfigProvider
      locale={ANTD_LOCALES[locale]}
      theme={buildAntdTheme(isDark ? 'dark' : 'light')}
    >
      <AntdApp notification={NOTIFICATION_CONFIG}>
        <NotificationBootstrap />
        <App />
      </AntdApp>
    </ConfigProvider>
  );
}

const root = document.getElementById('app');
if (root) {
  createRoot(root).render(
    <ThemeModeProvider>
      <ThemedApp />
    </ThemeModeProvider>,
  );
}
