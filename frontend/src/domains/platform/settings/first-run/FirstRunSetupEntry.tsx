import type { PropsWithChildren } from 'react';
import { Spin } from 'antd';
import { Navigate } from 'react-router-dom';
import { useTranslation } from 'react-i18next';
import { canManageUsers, useAuth } from '@shared/index';
import { nextSetupStep } from './model';
import { useFirstRunStatus } from './useFirstRunSetup';
import './firstRunSetup.css';

export function FirstRunSetupEntry({ children }: PropsWithChildren): JSX.Element {
  const { t } = useTranslation();
  const { user } = useAuth();
  const admin = canManageUsers(user);
  const status = useFirstRunStatus(admin);
  if (admin && status === undefined) {
    return <div className="first-run-loading"><Spin aria-label={t('common.loading')} /></div>;
  }
  if (status && nextSetupStep(status)) {
    return <Navigate to="/first-run-setup" replace />;
  }
  return <>{children}</>;
}
