import { createContext, useContext, useState, type PropsWithChildren } from 'react';
import { Alert, Spin } from 'antd';
import { Navigate, useLocation } from 'react-router-dom';
import { useTranslation } from 'react-i18next';
import { canManageUsers, RouterButton, useAuth } from '@shared/index';
import { nextSetupStep } from './model';
import { useFirstRunStatus } from './useFirstRunSetup';
import './firstRunSetup.css';

const SetupEntryContext = createContext({ deferred: false, defer: () => {} });

export function FirstRunSetupProvider({ children }: PropsWithChildren): JSX.Element {
  const [deferred, setDeferred] = useState(false);
  return (
    <SetupEntryContext.Provider value={{ deferred, defer: () => setDeferred(true) }}>
      {children}
    </SetupEntryContext.Provider>
  );
}

export function useDeferFirstRunSetup(): () => void {
  return useContext(SetupEntryContext).defer;
}

export function FirstRunSetupEntry({ children }: PropsWithChildren): JSX.Element {
  const { t } = useTranslation();
  const { user } = useAuth();
  const { deferred } = useContext(SetupEntryContext);
  const location = useLocation();
  const admin = canManageUsers(user);
  const status = useFirstRunStatus(admin);
  if (admin && status === undefined) {
    return <div className="first-run-loading"><Spin aria-label={t('common.loading')} /></div>;
  }
  if (status && nextSetupStep(status)) {
    if (!deferred && location.state?.firstRunDeferred !== true) return <Navigate to="/first-run-setup" replace />;
    return (
      <>
        <Alert
          className="first-run-resume"
          type="info"
          showIcon
          message={t('firstRun.title')}
          action={<RouterButton to="/first-run-setup">{t('firstRun.resume')}</RouterButton>}
        />
        {children}
      </>
    );
  }
  return <>{children}</>;
}
