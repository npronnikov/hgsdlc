import { Button, Result } from 'antd';
import { useNavigate } from 'react-router-dom';
import { useTranslation } from 'react-i18next';

import { useAuth } from '@shared/auth/AuthContext';

export function AccessDenied(): JSX.Element {
  const { t } = useTranslation();
  const navigate = useNavigate();
  const { refreshUser, permissionsLoading } = useAuth();
  return <Result status="403" title={t('accessDenied.title')} subTitle={t('accessDenied.subtitle')}
    extra={<><Button type="primary" onClick={() => navigate('/overview')}>{t('accessDenied.backToOverview')}</Button>
      <Button loading={permissionsLoading} onClick={() => void refreshUser()}>{t('common.retry')}</Button></>} />;
}
