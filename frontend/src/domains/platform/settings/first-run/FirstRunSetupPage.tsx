import { useEffect, useRef, useState } from 'react';
import { Button, Card, Spin, Steps } from 'antd';
import { Navigate } from 'react-router-dom';
import { useTranslation } from 'react-i18next';
import { canManageUsers, RouterButton, useAuth } from '@shared/index';
import { FirstRunAgentStep } from './FirstRunAgentStep';
import { FirstRunCatalogStep } from './FirstRunCatalogStep';
import { FirstRunScmStep } from './FirstRunScmStep';
import { completedSetupSteps, nextSetupStep, setupSteps, type SetupStep } from './model';
import { useFirstRunSetup } from './useFirstRunSetup';

export function FirstRunSetupPage(): JSX.Element {
  const { t } = useTranslation();
  const { user } = useAuth();
  const admin = canManageUsers(user);
  const { data, retry, addProvider, saveRuntime, importCatalog } = useFirstRunSetup(admin);
  const [selectedStep, setSelectedStep] = useState<SetupStep>();
  const [providerId, setProviderId] = useState<string>();
  const completionHeading = useRef<HTMLHeadingElement>(null);

  const active = selectedStep ?? (data ? nextSetupStep(data.status) : undefined);
  const setupComplete = Boolean(data && !active);
  useEffect(() => {
    if (setupComplete) completionHeading.current?.focus();
  }, [setupComplete]);

  if (!admin) return <Navigate to="/overview" replace />;
  if (setupComplete) {
    return (
      <section className="first-run-setup first-run-complete">
        <Card className="first-run-panel">
          <header className="first-run-step-heading">
            <h1 ref={completionHeading} tabIndex={-1}>{t('firstRun.completed')}</h1>
            <p>{t('firstRun.createProjectHint')}</p>
          </header>
          <div className="first-run-actions">
            <RouterButton to="/projects" type="primary" replace>{t('firstRun.projects')}</RouterButton>
            <RouterButton to="/overview" replace>{t('firstRun.overview')}</RouterButton>
          </div>
        </Card>
      </section>
    );
  }

  const completed = data && completedSetupSteps(data.status);
  const providers = data?.providers.filter((provider) => provider.enabled === true) ?? [];

  return (
    <section className="first-run-setup">
      <header className="first-run-heading">
        <h1>{t('firstRun.title')}</h1>
        <p>{t('firstRun.description')}</p>
      </header>
      {data === undefined && <div className="first-run-loading"><Spin aria-label={t('common.loading')} /></div>}
      {data === null && (
        <Card className="first-run-panel">
          <p className="first-run-error" role="alert">{t('firstRun.loadFailed')}</p>
          <div className="first-run-actions">
            <Button onClick={retry}>{t('common.retry')}</Button>
          </div>
        </Card>
      )}
      {data && completed && active && (
        <>
          <nav aria-label={t('firstRun.steps')} className="first-run-steps">
            <Steps
              size="small"
              current={setupSteps.indexOf(active)}
              responsive={false}
              onChange={(index) => setSelectedStep(setupSteps[index])}
              items={setupSteps.map((step, index) => ({
                title: t(`firstRun.${step}.label`),
                status: active === step ? 'process' : completed[step] ? 'finish' : 'wait',
                disabled: setupSteps.slice(0, index).some((previous) => !completed[previous]),
              }))}
            />
          </nav>
          <Card className="first-run-panel">
            <header className="first-run-step-heading">
              <h2>{t(`firstRun.${active}.title`)}</h2>
              <p>{t(`firstRun.${active}.description`)}</p>
            </header>
            {active === 'scm' && (
              <FirstRunScmStep
                options={data.runtime.scm_providers ?? []}
                providers={providers}
                providerId={providerId}
                addProvider={addProvider}
                onContinue={(id) => {
                  setProviderId(id);
                  setSelectedStep(undefined);
                }}
              />
            )}
            {active === 'agent' && (
              <FirstRunAgentStep
                runtime={data.runtime}
                onConfigurationSaved={saveRuntime}
                onSaved={(runtime, nextStatus) => {
                  saveRuntime(runtime, nextStatus);
                  setSelectedStep(undefined);
                }}
              />
            )}
            {active === 'catalog' && (
              <FirstRunCatalogStep
                runtime={data.runtime}
                providers={providers}
                providerId={providerId}
                importCatalog={(source) => {
                  setSelectedStep('catalog');
                  return importCatalog(source);
                }}
                onFinished={() => setSelectedStep(undefined)}
              />
            )}
          </Card>
        </>
      )}
    </section>
  );
}
