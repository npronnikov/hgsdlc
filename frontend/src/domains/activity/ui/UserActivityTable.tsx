/**
 * UserActivityTable — таблица журнала: время, пользователь, тип, действие, результат, IP.
 * Пагинация курсорная («Показать ещё»): новые события не сдвигают уже открытые строки.
 */
import { Button, Table } from 'antd';
import type { ColumnsType } from 'antd/es/table';
import { CalendarOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import { formatDate, TESTIDS } from '@shared/index';
import {
  activityResultLabel,
  activityResultTone,
  activityTypeLabel,
  activityTypeTone,
  describeActivityEvent,
  type ActivityLabel,
  type UserActivityEvent,
} from '../model';
import { ActivityChip } from './ActivityChip';

interface UserActivityTableProps {
  events: UserActivityEvent[];
  loading: boolean;
  loadingMore: boolean;
  hasMore: boolean;
  emptyText: React.ReactNode;
  onRowClick: (event: UserActivityEvent) => void;
  onLoadMore: () => void;
}

function shortId(value: string | undefined): string {
  return value && value.length > 12 ? `${value.slice(0, 8)}…` : value ?? '';
}

export function UserActivityTable({
  events,
  loading,
  loadingMore,
  hasMore,
  emptyText,
  onRowClick,
  onLoadMore,
}: UserActivityTableProps): JSX.Element {
  const { t } = useTranslation();
  const label: ActivityLabel = t;

  const columns: ColumnsType<UserActivityEvent> = [
    {
      title: t('activity.colTime'),
      dataIndex: 'occurred_at',
      width: 170,
      render: (value: string) => <span className="activity-time">{formatDate(value)}</span>,
    },
    {
      title: t('activity.colUser'),
      dataIndex: 'user_id',
      width: 190,
      render: (_: unknown, row: UserActivityEvent) => (
        <div className="activity-user">
          <span className="mono">{row.username_snapshot || row.user_id}</span>
          {row.is_scheduled && (
            <div className="activity-user-scheduled">
              <CalendarOutlined /> {t('activity.scheduledBadge')}
            </div>
          )}
        </div>
      ),
    },
    {
      title: t('activity.colType'),
      dataIndex: 'event_type',
      width: 190,
      render: (type: UserActivityEvent['event_type']) => (
        <ActivityChip tone={activityTypeTone(type)}>{activityTypeLabel(type, label)}</ActivityChip>
      ),
    },
    {
      title: t('activity.colAction'),
      dataIndex: 'action',
      render: (_: unknown, row: UserActivityEvent) => (
        <div className="activity-action">
          <div className="activity-action-title">{describeActivityEvent(row, label)}</div>
          <div className="activity-action-meta">
            <span className="mono">{row.action}</span>
            {row.entity_id ? <><span className="activity-dot">•</span><span className="mono" title={row.entity_id}>{shortId(row.entity_id)}</span></> : null}
          </div>
        </div>
      ),
    },
    {
      title: t('activity.colResult'),
      dataIndex: 'result',
      width: 120,
      render: (result: UserActivityEvent['result']) => (
        <ActivityChip tone={activityResultTone(result)}>{activityResultLabel(result, label)}</ActivityChip>
      ),
    },
    {
      title: t('activity.colIp'),
      dataIndex: 'ip',
      width: 140,
      render: (ip: string | undefined) => <span className="mono activity-ip">{ip || '—'}</span>,
    },
  ];

  return (
    <Table<UserActivityEvent>
      rowKey="seq"
      loading={loading}
      dataSource={events}
      columns={columns}
      data-testid={TESTIDS.userActivity.table}
      className="activity-table"
      pagination={false}
      rowClassName={(row) => `activity-row activity-row-${row.result.toLowerCase()}`}
      onRow={(row) => ({ onClick: () => onRowClick(row), 'data-testid': TESTIDS.userActivity.row })}
      locale={{ emptyText }}
      footer={() => (hasMore ? (
        <div className="activity-load-more">
          <Button
            type="text"
            loading={loadingMore}
            onClick={onLoadMore}
            data-testid={TESTIDS.userActivity.loadMore}
          >
            {t('activity.loadMore')}
          </Button>
        </div>
      ) : null)}
    />
  );
}
