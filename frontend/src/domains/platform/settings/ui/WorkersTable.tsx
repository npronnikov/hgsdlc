import { Alert, Badge, Button, Table, Tooltip } from 'antd';
import type { ColumnsType } from 'antd/es/table';
import { useTranslation } from 'react-i18next';
import type { WorkerSelection } from '../hooks/useWorkerSelection';
import type { ServerStateWorker } from '../model';
import { getWorkerStatus } from './WorkerTabs';

export function WorkersTable({ selection }: { selection: WorkerSelection }): JSX.Element {
  const { t, i18n } = useTranslation();
  const { workers, selectedWorker, workerDiscoveryFailed, workerDirectoryLoaded, selectWorker } = selection;
  const columns: ColumnsType<ServerStateWorker> = [
    {
      title: t('settingsPage.serverState.workerColumn'),
      dataIndex: 'worker_id',
      width: '33%',
      render: (workerId: string) => (
        <Tooltip title={workerId}>
          <Button
            type="text"
            size="small"
            className="worker-table-select"
            aria-pressed={workerId === selectedWorker?.worker_id}
            aria-controls="worker-details"
            onClick={(event) => {
              event.stopPropagation();
              selectWorker(workerId);
            }}
          >
            {workerId === 'worker_solo' ? t('settingsPage.serverState.workerSolo') : workerId}
          </Button>
        </Tooltip>
      ),
    },
    {
      title: t('settingsPage.status'),
      key: 'state',
      width: '18%',
      render: (_, worker) => {
        const { badge, labelKey } = getWorkerStatus(worker);
        return <>
          <Badge status={badge} text={t(labelKey)} />
          {worker.recovery_problem && (
            <div className="worker-table-recovery">
              {t(`settingsPage.serverState.workerRecovery.${worker.recovery_problem.code}`)}
            </div>
          )}
        </>;
      },
    },
    ...(!selection.schedulerEmbedded ? [{
      title: t('settingsPage.serverState.scheduleLeader'),
      dataIndex: 'schedule_leader',
      width: '17%',
      render: (leader?: boolean) => t(leader ? 'common.yes' : 'common.no'),
    }] : []),
    {
      title: t('settingsPage.serverState.lastHeartbeat'),
      dataIndex: 'last_heartbeat_at',
      width: '13%',
      className: 'worker-table-time',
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
      className: 'worker-table-count',
      render: (value?: number) => value ?? '—',
    },
    {
      title: t('settingsPage.serverState.workerRunning'),
      dataIndex: 'running_runs',
      align: 'right',
      className: 'worker-table-count',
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
        tableLayout="fixed"
        pagination={false}
        scroll={{ x: 680 }}
        loading={!workerDirectoryLoaded && !workerDiscoveryFailed}
        locale={{ emptyText: workerDiscoveryFailed ? '—' : t('settingsPage.serverState.noWorkers') }}
        onRow={(worker) => ({
          onClick: () => selectWorker(worker.worker_id),
          className: worker.worker_id === selectedWorker?.worker_id
            ? 'worker-table-row worker-table-row-selected' : 'worker-table-row',
        })}
      />
    </div>
  );
}
