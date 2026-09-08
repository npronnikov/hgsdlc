import { Button, Result } from 'antd';
import { useNavigate } from 'react-router-dom';
import { useTranslation } from 'react-i18next';

import type { Role } from '@shared/auth/AuthContext';

/**
 * Экран «нет доступа» для route-guard'ов.
 *
 * Раньше guard'ы делали молчаливый <Navigate to="/overview" replace/>: пользователь кликал
 * по карточке каталога и без объяснений оказывался на обзоре — неотличимо от бага. Теперь
 * отказ виден и называет роль, которой не хватает.
 */
export function AccessDenied({ requiredRoles }: { requiredRoles?: Role[] }): JSX.Element {
  const { t } = useTranslation();
  const navigate = useNavigate();
  const roles = (requiredRoles ?? []).join(', ');
  return (
    <Result
      status="403"
      title={t('accessDenied.title')}
      subTitle={roles ? t('accessDenied.subtitleWithRoles', { roles }) : t('accessDenied.subtitle')}
      extra={(
        <Button type="primary" onClick={() => navigate('/overview')}>
          {t('accessDenied.backToOverview')}
        </Button>
      )}
    />
  );
}
