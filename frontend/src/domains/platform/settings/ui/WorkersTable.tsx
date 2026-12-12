import { Alert, Badge, Button, Table, Tag, Tooltip, Typography } from 'antd';
import type { ColumnsType } from 'antd/es/table';
import { useTranslation } from 'react-i18next';
import type { WorkerSelection } from '../hooks/useWorkerSelection';
import type { ServerStateWorker } from '../model';
import { workerDisplayState } from './WorkerTabs';

export function WorkersTable({ selection }: { selection: WorkerSelection }): JSX.Element {
  const { t, i18n } = useTranslation();
  const { workers, selectedWorker, workerDiscoveryFailed, workerDirectoryLoaded, selectWorker } = selection;
  const columns: ColumnsType<ServerStateWorker> = [
    {
      title: t('settingsPage.serverState.workerColumn'),
      dataIndex: 'worker_id',
      render: (workerId: string, worker) => (
        <div className="worker-table-identity">
          <Tooltip title={workerId}>
            <Button
              type="link"
              size="small"
              className="worker-table-select"
              aria-pressed={workerId === selectedWorker?.worker_id}
              onClick={(event) => {
                event.stopPropagation();
                selectWorker(workerId);
              }}
            >
              {workerId === 'worker_solo' ? t('settingsPage.serverState.workerSolo') : workerId}
            </Button>
          </Tooltip>
          {worker.schedule_leader && <Tag>{t('settingsPage.serverState.scheduleLeader')}</Tag>}
        </div>
      ),
    },
    {
      title: t('settingsPage.status'),
      key: 'state',
      render: (_, worker) => {
        const state = workerDisplayState(worker);
        const badge = state === 'READY' ? 'success' : state === 'UNREACHABLE' ? 'error'
          : state === 'STOPPED' || state === 'UNKNOWN' ? 'default' : 'warning';
        const label = state === 'STOPPING' && !worker.online ? 'workerStopUnconfirmed' : `workerStates.${state}`;
        return <Badge status={badge} text={t(`settingsPage.serverState.${label}`)} />;
      },
    },
    {
      title: t('settingsPage.serverState.lastHeartbeat'),
      dataIndex: 'last_heartbeat_at',
      render: (value: string | undefined) => {
        if (!value) return '—';
        const date = new Date(value);
        const locale = i18n.resolvedLanguage;
        return <time dateTime={value} title={date.toLocaleString(locale)}>{date.toLocaleTimeString(locale)}</time>;
      },
    },
    {
      title: t('settingsPage.serverState.workerQueued'),
      dataIndex: 'queued_runs',
      align: 'right',
      render: (value?: number) => value ?? '—',
    },
    {
      title: t('settingsPage.serverState.workerRunning'),
      dataIndex: 'running_runs',
      align: 'right',
      render: (value?: number) => value ?? '—',
    },
  ];

  return (
    <div className="worker-table">
      {workerDiscoveryFailed && (
        <Alert type="error" showIcon message={t('settingsPage.serverState.workersFailed')} />
      )}
      <Table
        columns={columns}
        dataSource={workers}
        rowKey="worker_id"
        size="small"
        pagination={false}
        scroll={{ x: 550 }}
        loading={!workerDirectoryLoaded && !workerDiscoveryFailed}
        locale={{ emptyText: workerDiscoveryFailed ? '—' : t('settingsPage.serverState.noWorkers') }}
        onRow={(worker) => ({
          onClick: () => selectWorker(worker.worker_id),
          className: worker.worker_id === selectedWorker?.worker_id ? 'worker-table-row-selected' : undefined,
        })}
      />
      {workerDirectoryLoaded && !workerDiscoveryFailed && !workers.some((worker) => worker.schedule_leader) && (
        <Typography.Text type="secondary">{t('settingsPage.serverState.noScheduleLeader')}</Typography.Text>
      )}
    </div>
  );
}
