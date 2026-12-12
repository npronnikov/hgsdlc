import { Badge, Progress, Tabs, Tooltip, Typography } from 'antd';
import type { ReactNode } from 'react';
import { useTranslation } from 'react-i18next';
import type { WorkerSelection } from '../hooks/useWorkerSelection';
import type { AcpStatus } from '../model';

interface WorkerTabsProps {
  selection: WorkerSelection;
  acpStatus?: AcpStatus | null;
  showPools?: boolean;
  action?: ReactNode;
}

export function WorkerTabs({ selection, acpStatus, showPools = acpStatus != null, action }: WorkerTabsProps): JSX.Element {
  const { t } = useTranslation();
  const { workers, selectedWorker, workerSelectionRequired, workerDirectoryLoaded, workerDiscoveryFailed, selectWorker } = selection;
  const pool = showPools ? acpStatus?.pool : undefined;
  const poolLimit = acpStatus?.max_live_processes;
  const configuredCapacity = selectedWorker?.configured_capacity;
  const workerStats = [
    { key: 'workerQueued', value: selectedWorker?.queued_runs },
    { key: 'workerRunning', value: selectedWorker?.running_runs },
    { key: 'workerThreads', value: acpStatus?.configured_threads },
    { key: 'workerCapacity', value: pool && poolLimit === configuredCapacity ? undefined : configuredCapacity },
  ].filter(({ value }) => value != null);
  return (
    <>
      {workers.length > 0 && (
        <Tabs
          size="small"
          tabBarGutter={12}
          activeKey={selectedWorker?.worker_id}
          onChange={selectWorker}
          items={workers.map((worker) => {
            const state = worker.shutdown_state ?? (worker.online || worker.state === 'STARTING'
              ? worker.state ?? 'UNKNOWN' : 'UNREACHABLE');
            const badge = state === 'READY' ? 'success'
              : state === 'STOPPED' || state === 'UNREACHABLE' ? 'error' : 'warning';
            const statusName = t(state === 'STOPPING' && !worker.online
              ? 'settingsPage.serverState.workerStopUnconfirmed' : `settingsPage.serverState.workerStates.${state}`);
            const workerName = worker.worker_id === 'worker_solo' ? t('settingsPage.serverState.workerSolo') : worker.worker_id;

            return {
              key: worker.worker_id,
              label: (
                <Tooltip title={`${workerName} · ${statusName}`}>
                  <span className="worker-tab-label" aria-description={statusName}>
                    <Badge status={badge} aria-hidden="true" />
                    <Typography.Text ellipsis>{workerName}</Typography.Text>
                  </span>
                </Tooltip>
              ),
            };
          })}
        />
      )}
      {selectedWorker && (workerStats.length > 0 || showPools || action) && (
        <div className="worker-overview">
          {(workerStats.length > 0 || showPools) && (
            <div className="worker-overview-body">
              {workerStats.length > 0 && (
                <div>
                  <Typography.Text strong>{t('settingsPage.serverState.workerLoad')}</Typography.Text>
                  <dl className="worker-overview-stats">
                    {workerStats.map(({ key, value }) => (
                      <div key={key}>
                        <dt>{t(`settingsPage.serverState.${key}`)}</dt>
                        <dd>{value}</dd>
                      </div>
                    ))}
                  </dl>
                </div>
              )}
              {showPools && (
                <div>
                  <div className="worker-overview-pool-header">
                    <Typography.Text strong>{t('settingsPage.serverState.poolTitle')}</Typography.Text>
                    {pool && (
                      <Typography.Text strong>
                        {t('settingsPage.serverState.poolOccupied', { used: pool.occupied, limit: poolLimit })}
                      </Typography.Text>
                    )}
                  </div>
                  {pool ? (
                    <>
                      <Progress
                        aria-hidden="true"
                        percent={poolLimit && poolLimit > 0 ? Math.min(100, 100 * pool.occupied / poolLimit) : 0}
                        showInfo={false}
                        size="small"
                      />
                      <ul className="worker-overview-pool-stats">
                        <li>{t('settingsPage.serverState.poolRun', { used: pool.run_slots })}</li>
                        <li>{t('settingsPage.serverState.poolAssistant', { used: pool.assistant_slots, limit: pool.assistant_limit })}</li>
                        <li>{t('settingsPage.serverState.poolBenchmark', { used: pool.benchmark_slots, limit: pool.benchmark_limit })}</li>
                        {pool.model_probe_slots > 0 && (
                          <li>{t('settingsPage.serverState.poolModelProbe', { used: pool.model_probe_slots })}</li>
                        )}
                      </ul>
                    </>
                  ) : <Typography.Text type="secondary">{t('settingsPage.serverState.poolUnavailable')}</Typography.Text>}
                </div>
              )}
            </div>
          )}
          {action && <div className="worker-overview-action">{action}</div>}
        </div>
      )}
      {workerDiscoveryFailed && (
        <Typography.Text type="danger">{t('settingsPage.serverState.workersFailed')}</Typography.Text>
      )}
      {workerSelectionRequired && workerDirectoryLoaded && !workerDiscoveryFailed && workers.length === 0 && (
        <Typography.Text type="secondary">{t('settingsPage.serverState.noWorkers')}</Typography.Text>
      )}
    </>
  );
}
