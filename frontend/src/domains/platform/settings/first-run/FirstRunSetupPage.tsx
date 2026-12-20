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
  const { data, retry, addProvider, saveRuntime, saveModel, importCatalog } = useFirstRunSetup(admin);
  const [selectedStep, setSelectedStep] = useState<SetupStep>();
  const [providerId, setProviderId] = useState<string>();
  const [visited, setVisited] = useState<SetupStep[]>([]);
  const [busy, setBusy] = useState(false);
  const completionHeading = useRef<HTMLHeadingElement>(null);

  const active = selectedStep ?? (data ? nextSetupStep(data.status) : undefined);
  const setupComplete = Boolean(data && !active);
  useEffect(() => {
    if (active) setVisited((steps) => steps.includes(active) ? steps : [...steps, active]);
  }, [active]);
  useEffect(() => {
    if (setupComplete) completionHeading.current?.focus();
  }, [setupComplete]);

  if (!admin) return <Navigate to="/overview" replace />;
  if (setupComplete) {
    return (
      <section className="first-run-setup first-run-complete">
        <header className="first-run-step-heading">
          <h1 ref={completionHeading} tabIndex={-1}>{t('firstRun.completed')}</h1>
          <p>{t('firstRun.createProjectHint')}</p>
          {data && !data.status.compatible_flow && <p>{t('firstRun.noCompatibleFlow')}</p>}
        </header>
        <div className="first-run-actions">
          <RouterButton to="/projects" type="primary" replace>{t('firstRun.projects')}</RouterButton>
          <RouterButton to="/overview" replace>{t('firstRun.overview')}</RouterButton>
        </div>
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
                disabled: busy || setupSteps.slice(0, index).some((previous) => !completed[previous]),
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
                onBusyChange={setBusy}
                onContinue={(id) => {
                  setProviderId(id);
                  setSelectedStep(completed.scm && selectedStep === 'scm' ? 'catalog' : undefined);
                }}
              />
            )}
            {(active === 'catalog' || visited.includes('catalog')) && (
              <div hidden={active !== 'catalog'}>
                <FirstRunCatalogStep
                  runtime={data.runtime}
                  providers={providers}
                  providerId={providerId}
                  catalogConfigured={completed.catalog}
                  finalStep={completed.agent}
                  importCatalog={(source) => {
                    setSelectedStep('catalog');
                    return importCatalog(source);
                  }}
                  onBack={() => setSelectedStep('scm')}
                  onBusyChange={setBusy}
                  onFinished={() => setSelectedStep(undefined)}
                />
              </div>
            )}
            {(active === 'agent' || visited.includes('agent')) && (
              <div hidden={active !== 'agent'}>
                <FirstRunAgentStep
                  runtime={data.runtime}
                  onConfigurationSaved={(runtime) => {
                    setSelectedStep('agent');
                    saveRuntime(runtime);
                  }}
                  onSaved={(model, nextStatus) => {
                    saveModel(model, nextStatus);
                    setSelectedStep(undefined);
                  }}
                  onBack={() => setSelectedStep('catalog')}
                  onBusyChange={setBusy}
                />
              </div>
            )}
          </Card>
        </>
      )}
    </section>
  );
}
