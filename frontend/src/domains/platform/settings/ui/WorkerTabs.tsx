import { Badge, Tabs, Tooltip, Typography } from 'antd';
import type { BadgeProps } from 'antd';
import { useTranslation } from 'react-i18next';
import type { WorkerSelection } from '../hooks/useWorkerSelection';
import { formatBytes } from '../lib';
import type { AcpStatus, DiskSpaceInfo, ServerStateWorker } from '../model';

interface WorkerTabsProps {
  selection: WorkerSelection;
  acpStatus?: AcpStatus | null;
  showPools?: boolean;
  showOverview?: boolean;
}

export function WorkerTabs({
  selection, acpStatus, showPools = acpStatus != null, showOverview = true,
}: WorkerTabsProps): JSX.Element {
  const { t } = useTranslation();
  const { workers, selectedWorker, workerSelectionRequired, workerDirectoryLoaded, workerDiscoveryFailed, selectWorker } = selection;
  return (
    <>
      {workers.length > 0 && (
        <Tabs
          size="small"
          tabBarGutter={12}
          activeKey={selectedWorker?.worker_id}
          onChange={selectWorker}
          items={workers.map((worker) => {
            const { badge, labelKey } = getWorkerStatus(worker);
            const statusName = t(labelKey);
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
      {showOverview && selectedWorker && (
        <WorkerOverview worker={selectedWorker} acpStatus={acpStatus} showPools={showPools} />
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

export function getWorkerStatus(worker: ServerStateWorker): { badge: BadgeProps['status']; labelKey: string } {
  const state = worker.shutdown_state ?? (worker.online || worker.state === 'STARTING'
    ? worker.state ?? 'UNKNOWN' : 'UNREACHABLE');
  const badge = state === 'READY' ? 'success' : state === 'UNREACHABLE' ? 'error'
    : state === 'STOPPED' || state === 'UNKNOWN' ? 'default' : 'warning';
  const label = state === 'STOPPING' && !worker.online ? 'workerStopUnconfirmed' : `workerStates.${state}`;
  return { badge, labelKey: `settingsPage.serverState.${label}` };
}

interface WorkerOverviewProps {
  worker: ServerStateWorker;
  acpStatus?: AcpStatus | null;
  disk?: DiskSpaceInfo | null;
  showPools: boolean;
}

export function WorkerOverview({ worker, acpStatus, disk, showPools }: WorkerOverviewProps): JSX.Element | null {
  const { t } = useTranslation();
  const pool = showPools ? acpStatus?.pool : undefined;
  const poolLimit = acpStatus?.max_live_processes ?? 0;
  const configuredCapacity = worker.configured_capacity;
  const workerStats = [
    { key: 'workerQueued', value: worker.queued_runs },
    { key: 'workerRunning', value: worker.running_runs },
    { key: 'workerThreads', value: acpStatus?.configured_threads },
    { key: 'workerCapacity', value: pool && poolLimit === configuredCapacity ? undefined : configuredCapacity },
  ].filter(({ value }) => value != null);
  const showWorkspace = Boolean(worker.workspace_root) || disk !== undefined;
  if (!workerStats.length && !showWorkspace && !showPools) return null;
  const byteUnits = ['Bytes', 'Kb', 'Mb', 'Gb', 'Tb']
    .map((unit) => t(`settingsPage.unit${unit}`));

  return (
    <div className="worker-overview">
      {workerStats.length > 0 && (
        <div className="worker-overview-section">
          <h3>{t('settingsPage.serverState.workerLoad')}</h3>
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
        <div className="worker-overview-section">
          <div className="worker-overview-pool-header">
            <h3>{t('settingsPage.serverState.poolTitle')}</h3>
            {pool && (
              <Typography.Text strong>
                {t('settingsPage.serverState.poolOccupied', { used: pool.occupied, limit: poolLimit })}
              </Typography.Text>
            )}
          </div>
          {pool ? (
            <>
              {poolLimit > 0 && (
                <div
                  className="worker-overview-pool-slots"
                  role="meter"
                  aria-label={t('settingsPage.serverState.poolTitle')}
                  aria-valuemin={0}
                  aria-valuemax={poolLimit}
                  aria-valuenow={Math.min(poolLimit, pool.occupied)}
                  aria-valuetext={t('settingsPage.serverState.poolOccupied', { used: pool.occupied, limit: poolLimit })}
                >
                  {Array.from({ length: poolLimit }, (_, index) => (
                    <span key={index} aria-hidden="true" data-occupied={index < pool.occupied} />
                  ))}
                </div>
              )}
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
      {showWorkspace && (
        <div className="worker-overview-section">
          <h3>{t('settingsPage.serverState.workerWorkspace')}</h3>
          {disk && (
            <Typography.Text className="worker-overview-disk">
              {t('settingsPage.diskFreeSpace', {
                free: formatBytes(disk.free_bytes, byteUnits),
                total: formatBytes(disk.total_bytes, byteUnits),
              })}
            </Typography.Text>
          )}
          {disk === null && (
            <Typography.Text type="secondary" className="worker-overview-disk">
              {t('settingsPage.serverState.diskUnavailable')}
            </Typography.Text>
          )}
          <div className="worker-overview-workspace">
            {worker.workspace_root ? <code>{worker.workspace_root}</code> : t('settingsPage.workspaceRootPending')}
          </div>
        </div>
      )}
    </div>
  );
}
