import { createRoot } from 'react-dom/client';
import { App as AntdApp, ConfigProvider, theme as antdTheme } from 'antd';
import App from './App.jsx';
import 'antd/dist/reset.css';
import './styles.css';
import { ThemeModeProvider, useThemeMode } from './theme/ThemeContext.jsx';
import { ensureCryptoRandomUUID } from './utils/ensureCryptoRandomUUID.js';
import {
  configureNotifications,
  NotificationBootstrap,
  NOTIFICATION_CONFIG,
} from './ui/notifications.js';
import { syncUrlWithVersion } from './uiVersion.js';

ensureCryptoRandomUUID();
configureNotifications(NOTIFICATION_CONFIG);
// Поднимаем ?ver=v1|v2 в URL из localStorage — чтобы nginx-роутинг и shareable-URL
// были консистентны. Без reload, чисто history.replaceState.
syncUrlWithVersion();

function ThemedApp() {
  const { isDark } = useThemeMode();
  const palette = isDark
    ? {
      primary: '#10b981',
      info: '#3b82f6',
      success: '#10b981',
      warning: '#f59e0b',
      error: '#ef4444',
      text: '#e6e9ef',
      textSecondary: '#a8b0bd',
      bgLayout: '#0a0c10',
      bgContainer: '#0f1218',
      bgElevated: '#141821',
      border: '#1f2532',
    }
    : {
      primary: '#10b981',
      info: '#1d4ed8',
      success: '#059669',
      warning: '#b45309',
      error: '#b91c1c',
      text: '#0d1117',
      textSecondary: '#4b5260',
      bgLayout: '#f7f8fa',
      bgContainer: '#ffffff',
      bgElevated: '#f3f5f8',
      border: '#e3e6ec',
    };

  const theme = {
    algorithm: isDark ? antdTheme.darkAlgorithm : antdTheme.defaultAlgorithm,
    token: {
      colorPrimary: palette.primary,
      colorInfo: palette.info,
      colorSuccess: palette.success,
      colorWarning: palette.warning,
      colorError: palette.error,
      colorText: palette.text,
      colorTextSecondary: palette.textSecondary,
      colorBgLayout: palette.bgLayout,
      colorBgContainer: palette.bgContainer,
      colorBgElevated: palette.bgElevated,
      colorBorder: palette.border,
      borderRadius: 6,
      borderRadiusLG: 8,
      borderRadiusSM: 4,
      fontFamily: 'Inter, Segoe UI, sans-serif',
      fontSize: 13,
      fontSizeSM: 12,
      fontSizeLG: 14,
      controlHeight: 32,
      controlHeightSM: 26,
      controlHeightLG: 36,
      padding: 14,
      paddingSM: 10,
      paddingXS: 6,
    },
    components: {
      Button: {
        borderRadius: 6,
        controlHeight: 32,
        controlHeightSM: 26,
        controlHeightLG: 36,
        fontWeight: 500,
      },
      Card: {
        borderRadiusLG: 8,
        paddingLG: 14,
        padding: 12,
      },
      Modal: {
        borderRadiusLG: 8,
        borderRadiusSM: 4,
      },
      Drawer: {
        borderRadiusLG: 8,
      },
      Input: {
        borderRadius: 6,
        controlHeight: 32,
      },
      Select: {
        borderRadius: 6,
        controlHeight: 32,
      },
      Layout: {
        headerHeight: 56,
      },
    },
  };

  return (
    <ConfigProvider theme={theme}>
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
    </ThemeModeProvider>
  );
}
