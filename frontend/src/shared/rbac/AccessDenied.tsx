import { Button, Result } from 'antd';
import { RouterButton } from '@shared/ui/RouterButton';
import { useTranslation } from 'react-i18next';

import { useAuth } from '@shared/auth/AuthContext';

export function AccessDenied(): JSX.Element {
  const { t } = useTranslation();
  const { refreshUser, permissionsLoading } = useAuth();
  return <Result status="403" title={t('accessDenied.title')} subTitle={t('accessDenied.subtitle')}
    extra={<><RouterButton type="primary" to="/overview">{t('accessDenied.backToOverview')}</RouterButton>
      <Button loading={permissionsLoading} onClick={() => void refreshUser()}>{t('common.retry')}</Button></>} />;
}
