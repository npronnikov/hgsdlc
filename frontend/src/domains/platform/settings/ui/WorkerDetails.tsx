import { Badge, Tabs } from 'antd';
import { useTranslation } from 'react-i18next';
import { useWorkerAcpStatus, useWorkerDiskSpace } from '../hooks/useWorkerProbe';
import type { WorkerSelection } from '../hooks/useWorkerSelection';
import type { ServerStateWorker } from '../model';
import { AppLogsSection } from './AppLogsSection';
import { ServerStateSection } from './ServerStateSection';
import { SystemJobsSection } from './SystemJobsSection';
import { WorkerRecoveryControl, WorkerRecoveryHistory } from './WorkerRecoveryControl';
import { WorkerShutdownControl } from './WorkerShutdownControl';
import { WorkerOverview, getWorkerStatus } from './WorkerTabs';

interface WorkerDetailsProps {
  worker: ServerStateWorker;
  selection: WorkerSelection & { refreshDirectory: () => void };
  readOnly: boolean;
  monacoTheme: string;
}

function WorkerOverviewPanel({ worker, selection, readOnly }: Pick<WorkerDetailsProps, 'worker' | 'selection' | 'readOnly'>) {
  const acpStatus = useWorkerAcpStatus(selection, !readOnly);
  const disk = useWorkerDiskSpace(selection, true);
  return <WorkerOverview worker={worker} acpStatus={acpStatus} disk={disk ?? null} showPools={!readOnly} />;
}

export function WorkerDetails({ worker, selection, readOnly, monacoTheme }: WorkerDetailsProps): JSX.Element {
  const { t, i18n } = useTranslation();
  const canViewAppLogs = !readOnly;
  const { badge, labelKey } = getWorkerStatus(worker);
  const workerName = worker.worker_id === 'worker_solo'
    ? t('settingsPage.serverState.workerSolo') : worker.worker_id;
  const separator = workerName.lastIndexOf('/');
  const hasScope = separator > 0 && separator < workerName.length - 1;
  const scheduleLeader = !selection.schedulerEmbedded && worker.schedule_leader;
  const heartbeat = worker.last_heartbeat_at ? new Date(worker.last_heartbeat_at) : undefined;

  return (
    <section className="worker-details" id="worker-details" aria-labelledby="worker-details-name">
      <header className="worker-details-header">
        <div className="worker-details-identity">
          <div className="worker-details-title">
            <h2 id="worker-details-name" aria-label={hasScope ? workerName : undefined}>
              {hasScope ? workerName.slice(separator + 1) : workerName}
            </h2>
            <Badge className="worker-details-status" status={badge} text={t(labelKey)} />
          </div>
          {(hasScope || heartbeat || scheduleLeader) && (
            <div className="worker-details-meta">
              {hasScope && <code>{workerName.slice(0, separator)}</code>}
              {heartbeat && (
                <span>
                  {t('settingsPage.serverState.lastHeartbeat')}{' '}
                  <time dateTime={worker.last_heartbeat_at} title={heartbeat.toLocaleString(i18n.resolvedLanguage)}>
                    {heartbeat.toLocaleTimeString(i18n.resolvedLanguage)}
                  </time>
                </span>
              )}
              {scheduleLeader && <span>{t('settingsPage.serverState.scheduleLeader')}</span>}
            </div>
          )}
        </div>
        {!readOnly && <WorkerShutdownControl worker={worker} refreshDirectory={selection.refreshDirectory} />}
      </header>
      {worker.recovery_problem && (
        <WorkerRecoveryControl key={worker.worker_id} worker={worker} refreshDirectory={selection.refreshDirectory} />
      )}
      <Tabs
        className="worker-details-tabs"
        size="small"
        defaultActiveKey="overview"
        destroyOnHidden
        items={[
          {
            key: 'overview',
            label: t('settingsPage.monitoringOverview'),
            children: <WorkerOverviewPanel worker={worker} selection={selection} readOnly={readOnly} />,
          },
          {
            key: 'memory',
            label: t('settingsPage.monitoringMetrics'),
            children: <ServerStateSection mode="memory" readOnly={readOnly} workerSelection={selection} />,
          },
          {
            key: 'jobs',
            label: t('settingsPage.monitoringJobs'),
            children: <SystemJobsSection workerSelection={selection} />,
          },
          {
            key: 'cleanup',
            label: t('settingsPage.monitoringCleanup'),
            children: <ServerStateSection key={worker.worker_id} mode="cleanup" readOnly={readOnly} workerSelection={selection} />,
          },
          ...(canViewAppLogs ? [{
            key: 'log',
            label: t('settingsPage.monitoringLog'),
            children: <AppLogsSection monacoTheme={monacoTheme} workerSelection={selection} />,
          }] : []),
          {
            key: 'recovery',
            label: t('settingsPage.serverState.workerRecovery.history'),
            children: <WorkerRecoveryHistory decisions={worker.recovery_confirmations ?? []} />,
          },
        ]}
      />
    </section>
  );
}
