import { useState } from 'react';
import { Alert, Button, Card, Spin, Steps } from 'antd';
import { Navigate, useNavigate } from 'react-router-dom';
import { useTranslation } from 'react-i18next';
import { canManageUsers, RouterButton, useAuth } from '@shared/index';
import { FirstRunAgentStep } from './FirstRunAgentStep';
import { FirstRunCatalogStep } from './FirstRunCatalogStep';
import { FirstRunScmStep } from './FirstRunScmStep';
import { useDeferFirstRunSetup } from './FirstRunSetupEntry';
import { completedSetupSteps, nextSetupStep, setupSteps, type SetupStep } from './model';
import { useFirstRunSetup } from './useFirstRunSetup';

export function FirstRunSetupPage(): JSX.Element {
  const { t } = useTranslation();
  const { user } = useAuth();
  const admin = canManageUsers(user);
  const navigate = useNavigate();
  const defer = useDeferFirstRunSetup();
  const { data, retry, addProvider, saveRuntime, importCatalog } = useFirstRunSetup(admin);
  const [selectedStep, setSelectedStep] = useState<SetupStep>();
  const [providerId, setProviderId] = useState<string>();

  if (!admin) return <Navigate to="/overview" replace />;

  const status = data?.status;
  const completed = status && completedSetupSteps(status);
  const active = selectedStep ?? (status ? nextSetupStep(status) : undefined);
  const activeIndex = active ? setupSteps.indexOf(active) : setupSteps.length;
  const providerLabels = data?.providers.filter((provider) => provider.enabled === true) ?? [];
  const projectProvider = providerLabels.find((provider) => provider.id === providerId)
    ?? providerLabels.find((provider) => provider.id === data?.runtime.catalog_scm_provider_id)
    ?? providerLabels[0];

  function leave() {
    defer();
    navigate('/overview', { replace: true, state: { firstRunDeferred: true } });
  }

  return (
    <section className="first-run-setup">
      <header className="first-run-heading">
        <h1>{t('firstRun.title')}</h1>
        <p>{t('firstRun.description')}</p>
      </header>
      {data === undefined && <div className="first-run-loading"><Spin aria-label={t('common.loading')} /></div>}
      {data === null && (
        <Alert
          type="error"
          showIcon
          message={t('firstRun.loadFailed')}
          action={<Button onClick={retry}>{t('common.retry')}</Button>}
        />
      )}
      {data && completed && (
        <>
          <nav aria-label={t('firstRun.steps')} className="first-run-steps">
            <Steps
              size="small"
              current={activeIndex}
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
            {active ? (
              <>
                <header className="first-run-step-heading">
                  <h2>{t(`firstRun.${active}.title`)}</h2>
                  <p>{t(`firstRun.${active}.description`)}</p>
                </header>
                {active === 'scm' && (
                  <FirstRunScmStep
                    options={data.runtime.scm_providers ?? []}
                    providers={providerLabels}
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
                    providers={providerLabels}
                    providerId={providerId}
                    importCatalog={(source) => {
                      setSelectedStep('catalog');
                      return importCatalog(source);
                    }}
                    onFinished={(id) => {
                      setProviderId(id);
                      setSelectedStep(undefined);
                    }}
                  />
                )}
              </>
            ) : (
              <>
                <header className="first-run-step-heading">
                  <h2>{t('firstRun.completed')}</h2>
                  <p>{t(data.status.compatible_flow ? 'firstRun.createProjectHint' : 'firstRun.noCompatibleFlow')}</p>
                </header>
                <div className="first-run-actions">
                  {data.status.compatible_flow && projectProvider ? (
                    <RouterButton
                      type="primary"
                      to={`/projects?new=1&scmProvider=${encodeURIComponent(projectProvider.id)}`}
                    >
                      {t('firstRun.createProject')}
                    </RouterButton>
                  ) : <Button type="primary" onClick={leave}>{t('firstRun.overview')}</Button>}
                </div>
              </>
            )}
          </Card>
        </>
      )}
      {(active || !data) && (
        <div className="first-run-defer">
          <Button type="text" onClick={leave}>{t('firstRun.defer')}</Button>
        </div>
      )}
    </section>
  );
}
