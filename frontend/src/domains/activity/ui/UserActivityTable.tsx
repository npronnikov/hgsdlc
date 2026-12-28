/**
 * UserActivityTable — таблица журнала: время, пользователь, тип, действие, результат, IP.
 * Постраничная пагинация — как в списке запусков: номера страниц по общему числу строк выборки
 * и выбор размера страницы.
 *
 * Журнал без контекста (читатель — не аудитор): сервер отдаёт только факт записи, и таблица показывает
 * ровно его — «Скрыто» вместо того, чего в строке нет, и название типа вместо фразы о событии.
 */
import { Table } from 'antd';
import type { ColumnsType, TablePaginationConfig } from 'antd/es/table';
import { useTranslation } from 'react-i18next';
import { TESTIDS } from '@shared/index';
import {
  ACTIVITY_PAGE_SIZE_OPTIONS,
  activityResultLabel,
  activityResultTone,
  activityTypeLabel,
  activityTypeTone,
  activityEventCaption,
  formatActivityTime,
  shortId,
  type ActivityLabel,
  type UserActivityEvent,
} from '../model';
import { ActivityChip } from './ActivityChip';

interface UserActivityTableProps {
  events: UserActivityEvent[];
  loading: boolean;
  emptyText: React.ReactNode;
  onRowClick: (event: UserActivityEvent) => void;
  /** листание — как в списке запусков: номер страницы с единицы, размер и общее число строк выборки */
  page: number;
  pageSize: number;
  total: number;
  onPageChange: (page: number, pageSize: number) => void;
  /** журнал без контекста: читателю доступны только факты записи — кто, над чем и откуда, скрыто */
  masked: boolean;
}

export function UserActivityTable({
  events,
  loading,
  emptyText,
  onRowClick,
  page,
  pageSize,
  total,
  onPageChange,
  masked,
}: UserActivityTableProps): JSX.Element {
  const { t } = useTranslation();
  const label: ActivityLabel = t;
  // как в списке запусков: текущая страница, размер и общее число строк выборки;
  // пагинатор отдаёт data-атрибуты своему корню — по ним страницу журнала находят тесты
  const pager: TablePaginationConfig & { 'data-testid': string } = {
    current: page,
    pageSize,
    total,
    onChange: onPageChange,
    pageSizeOptions: ACTIVITY_PAGE_SIZE_OPTIONS,
    showSizeChanger: true,
    className: 'activity-pagination',
    'data-testid': TESTIDS.userActivity.pagination,
  };

  const columns: ColumnsType<UserActivityEvent> = [
    {
      title: t('activity.colTime'),
      dataIndex: 'occurred_at',
      width: 190,
      // время журнала — UTC с секундами и отметкой пояса, в каком поясе ни был бы браузер
      render: (value: string) => <span className="activity-time">{formatActivityTime(value)}</span>,
    },
    {
      title: t('activity.colUser'),
      dataIndex: 'user_id',
      width: 190,
      // без контекста — «Скрыто», а не пустая ячейка: пустая читалась бы как системное событие
      render: (_: unknown, row: UserActivityEvent) => (
        <span className={masked ? 'activity-masked-value' : 'mono'}>
          {masked ? t('activity.maskedValue') : row.username_snapshot || row.user_id}
        </span>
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
          {/* подпись — кнопка: строка открывается и с клавиатуры (Enter, пробел), а не только кликом по строке */}
          <button
            type="button"
            className="activity-action-title"
            onClick={(event) => {
              // кнопка сама открывает карточку: клику не нужно всплывать до обработчика строки
              event.stopPropagation();
              onRowClick(row);
            }}
            data-testid={TESTIDS.userActivity.eventOpen}
          >
            {/* без контекста подпись — название типа: во фразе о событии остались бы пустые имена */}
            {activityEventCaption(row, masked, label)}
          </button>
          <div className="activity-action-meta">
            <span className="mono">{row.action}</span>
            {!masked && row.entity_id ? <><span className="activity-dot">•</span><span className="mono" title={row.entity_id}>{shortId(row.entity_id)}</span></> : null}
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
      // без контекста — «Скрыто», а не прочерк: прочерк означал бы, что адреса у события не было
      render: (ip: string | undefined) => (masked
        ? <span className="activity-ip activity-masked-value">{t('activity.maskedValue')}</span>
        : <span className="mono activity-ip">{ip || '—'}</span>),
    },
  ];

  return (
    <Table<UserActivityEvent>
      // у строки без контекста номера строки нет: её узнают по положению на странице
      rowKey={(row, index) => String(row.seq ?? index)}
      loading={loading}
      dataSource={events}
      columns={columns}
      data-testid={TESTIDS.userActivity.table}
      className="activity-table"
      pagination={pager}
      // строка без результата (поле не пришло) — просто строка, без тона результата
      rowClassName={(row) => {
        const result = typeof row.result === 'string' ? row.result.toLowerCase() : '';
        return result ? `activity-row activity-row-${result}` : 'activity-row';
      }}
      onRow={(row) => ({ onClick: () => onRowClick(row), 'data-testid': TESTIDS.userActivity.row })}
      locale={{ emptyText }}
    />
  );
}
