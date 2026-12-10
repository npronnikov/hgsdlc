import { Space, Tabs, Typography } from 'antd';
import { useTranslation } from 'react-i18next';
import type { WorkerSelection } from '../hooks/useWorkerSelection';
import type { AcpStatus } from '../model';

interface WorkerTabsProps {
  selection: WorkerSelection;
  acpStatus?: AcpStatus | null;
}

export function WorkerTabs({ selection, acpStatus }: WorkerTabsProps): JSX.Element {
  const { t } = useTranslation();
  const { workers, selectedWorker, workerSelectionRequired, workerDiscoveryFailed, selectWorker } = selection;
  return (
    <>
      {workerSelectionRequired && workers.length > 0 && (
        <Tabs
          size="small"
          tabBarGutter={12}
          activeKey={selectedWorker?.worker_id}
          onChange={selectWorker}
          items={workers.map((worker) => ({
            key: worker.worker_id,
            label: <Typography.Text ellipsis style={{ display: 'block', maxWidth: 'min(24vw, 16rem)' }} title={worker.worker_id}>
              {worker.worker_id}
            </Typography.Text>,
          }))}
        />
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
          {acpStatus && (
            <Typography.Text type="secondary">
              {t('settingsPage.serverState.workerLiveAcp', { count: acpStatus.live_processes })}
            </Typography.Text>
          )}
        </Space>
      )}
      {workerDiscoveryFailed && (
        <Typography.Text type="danger">{t('settingsPage.serverState.workersFailed')}</Typography.Text>
      )}
      {workerSelectionRequired && workers.length === 0 && (
        <Typography.Text type="secondary">{t('settingsPage.serverState.noWorkers')}</Typography.Text>
      )}
    </>
  );
}
