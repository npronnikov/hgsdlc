import React from 'react';
import { createRoot } from 'react-dom/client';
import { ConfigProvider, theme as antdTheme } from 'antd';
import App from './App.jsx';
import 'antd/dist/reset.css';
import './styles.css';
import { ThemeModeProvider, useThemeMode } from './theme/ThemeContext.jsx';
import { ensureCryptoRandomUUID } from './utils/ensureCryptoRandomUUID.js';

ensureCryptoRandomUUID();

function ThemedApp() {
  const { isDark } = useThemeMode();
  const palette = isDark
    ? {
      primary: '#14b8a6',
      info: '#38bdf8',
      success: '#22c55e',
      warning: '#f59e0b',
      error: '#ef4444',
      text: '#e5e7eb',
      textSecondary: '#cbd5e1',
      bgLayout: '#0b1220',
      bgContainer: '#111827',
    }
    : {
      primary: '#0f766e',
      info: '#0891b2',
      success: '#16a34a',
      warning: '#d97706',
      error: '#dc2626',
      text: '#111827',
      textSecondary: '#4b5563',
      bgLayout: '#f6f7fb',
      bgContainer: '#ffffff',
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
      borderRadius: 4,
      borderRadiusLG: 6,
      borderRadiusSM: 4,
      fontFamily: 'Space Grotesk, Segoe UI, sans-serif',
    },
    components: {
      Button: {
        borderRadius: 4,
      },
      Card: {
        borderRadiusLG: 6,
      },
      Modal: {
        borderRadiusLG: 6,
        borderRadiusSM: 4,
      },
      Drawer: {
        borderRadiusLG: 6,
      },
      Input: {
        borderRadius: 4,
      },
      Select: {
        borderRadius: 4,
      },
    },
  };

  return (
    <ConfigProvider theme={theme}>
      <App />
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
