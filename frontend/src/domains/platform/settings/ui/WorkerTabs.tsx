import { Space, Tabs, Tag, Typography } from 'antd';
import { useTranslation } from 'react-i18next';
import type { WorkerSelection } from '../hooks/useWorkerSelection';
import type { AcpStatus } from '../model';

interface WorkerTabsProps {
  selection: WorkerSelection;
  acpStatus?: AcpStatus | null;
  showPools?: boolean;
}

export function WorkerTabs({ selection, acpStatus, showPools = acpStatus != null }: WorkerTabsProps): JSX.Element {
  const { t } = useTranslation();
  const { workers, selectedWorker, workerSelectionRequired, workerDirectoryLoaded, workerDiscoveryFailed, selectWorker } = selection;
  const state = selectedWorker?.shutdown_state ?? (selectedWorker?.online || selectedWorker?.state === 'STARTING'
    ? selectedWorker.state : 'UNREACHABLE');
  const stopUnconfirmed = state === 'STOPPING' && !selectedWorker?.online;
  const pool = acpStatus?.pool;
  return (
    <>
      {workers.length > 0 && (
        <Tabs
          size="small"
          tabBarGutter={12}
          activeKey={selectedWorker?.worker_id}
          onChange={selectWorker}
          items={workers.map((worker) => ({
            key: worker.worker_id,
            label: <Typography.Text ellipsis style={{ display: 'block', maxWidth: 'min(24vw, 16rem)' }} title={worker.worker_id}>
              {worker.worker_id === 'worker_solo' ? t('settingsPage.serverState.workerSolo') : worker.worker_id}
            </Typography.Text>,
          }))}
        />
      )}
      {selectedWorker && state && (
        <Space size={12} wrap>
          <Tag color={stopUnconfirmed ? 'warning' : state === 'READY' ? 'success' : state === 'UNREACHABLE' ? 'error' : 'default'}>
            {t(stopUnconfirmed ? 'settingsPage.serverState.workerStopUnconfirmed'
              : `settingsPage.serverState.workerStates.${state}`)}
          </Tag>
          {selectedWorker.workspace_root && <Typography.Text code>{selectedWorker.workspace_root}</Typography.Text>}
        </Space>
      )}
      {selectedWorker?.queued_runs != null && (
        <Space size={12} wrap>
          <Typography.Text type="secondary">
            {t('settingsPage.serverState.workerQueued', { count: selectedWorker.queued_runs })}
          </Typography.Text>
          <Typography.Text type="secondary">
            {t('settingsPage.serverState.workerRunning', { count: selectedWorker.running_runs })}
          </Typography.Text>
          <Typography.Text type="secondary">
            {t('settingsPage.serverState.workerCapacity', { count: selectedWorker.configured_capacity })}
          </Typography.Text>
          {acpStatus?.configured_threads != null && (
            <Typography.Text type="secondary">
              {t('settingsPage.serverState.workerThreads', { count: acpStatus.configured_threads })}
            </Typography.Text>
          )}
        </Space>
      )}
      {showPools && selectedWorker && (
        <div style={{ marginBlock: 12 }}>
          <Typography.Text strong>{t('settingsPage.serverState.poolTitle')}</Typography.Text>
          <div>
            {pool ? (
              <Space size={12} wrap>
                <Typography.Text>{t('settingsPage.serverState.poolOccupied', { used: pool.occupied, limit: acpStatus.max_live_processes })}</Typography.Text>
                <Typography.Text type="secondary">{t('settingsPage.serverState.poolRun', { used: pool.run_slots })}</Typography.Text>
                <Typography.Text type="secondary">{t('settingsPage.serverState.poolAssistant', { used: pool.assistant_slots, limit: pool.assistant_limit })}</Typography.Text>
                <Typography.Text type="secondary">{t('settingsPage.serverState.poolBenchmark', { used: pool.benchmark_slots, limit: pool.benchmark_limit })}</Typography.Text>
                {pool.model_probe_slots > 0 && (
                  <Typography.Text type="secondary">{t('settingsPage.serverState.poolModelProbe', { used: pool.model_probe_slots })}</Typography.Text>
                )}
              </Space>
            ) : <Typography.Text type="secondary">{t('settingsPage.serverState.poolUnavailable')}</Typography.Text>}
          </div>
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
