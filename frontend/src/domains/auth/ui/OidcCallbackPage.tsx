import { RouterButton } from '@shared/index';
import { useEffect } from 'react';
import { Alert, Spin } from 'antd';
import { useNavigate } from 'react-router-dom';
import { useTranslation } from 'react-i18next';
import { useAuth } from '@shared/auth/AuthContext';

/**
 * /login/callback — приёмная точка возврата с Keycloak (HashRouter: `#/login/callback`).
 * Сам обмен code→tokens делает AuthProvider на монтировании (см. AuthContext: он
 * срабатывает независимо от того, каким маршрутом встретился URL с code/state);
 * страница остаётся презентационной: спиннер, ошибка обмена, редирект на маршрут
 * из state (oidcReturnPath) или на /login, если сюда пришли без кода.
 */
export function OidcCallbackPage(): JSX.Element {
  const { t } = useTranslation();
  const navigate = useNavigate();
  const { user, loading, oidcReturnPath, oidcCallbackError } = useAuth();

  useEffect(() => {
    if (loading) return;
    if (user) {
      const returnTo = oidcReturnPath && oidcReturnPath.startsWith('/') ? oidcReturnPath : '/overview';
      navigate(returnTo, { replace: true });
    } else if (!oidcCallbackError) {
      // Прямое открытие роута без code: показывать нечего — на экран входа.
      navigate('/login', { replace: true });
    }
  }, [loading, user, oidcReturnPath, oidcCallbackError, navigate]);

  if (oidcCallbackError) {
    return (
      <div style={{ minHeight: '100vh', display: 'grid', placeItems: 'center', padding: 24 }}>
        <Alert
          type="error"
          showIcon
          message={t('login.oidcCallbackFailed')}
          description={oidcCallbackError}
          action={(
            <RouterButton size="small" to="/login" replace>
              {t('login.oidcBackToLogin')}
            </RouterButton>
          )}
        />
      </div>
    );
  }

  return (
    <div style={{ minHeight: '100vh', display: 'grid', placeItems: 'center' }} aria-live="polite">
      <Spin size="large" />
    </div>
  );
}
