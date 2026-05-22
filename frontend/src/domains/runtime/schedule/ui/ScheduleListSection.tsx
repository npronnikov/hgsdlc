/**
 * ScheduleListSection — таблица расписаний + summary-карточки + фильтры в шапке.
 * Порт 1:1 из frontend/src/pages/Schedule.jsx:741-822 (header actions, summary-grid, table).
 *
 * R9 DOM-контракт: классы `requests-header`, `requests-summary-grid`,
 * `requests-summary-card` (+success/-pending/-failed/-progress), `requests-summary-value`,
 * `requests-table-card`, `schedule-table`, `requests-row`, `requests-row-${status}` сохранены.
 *
 * Колонки таблицы вынесены в ScheduleColumns (этот файл).
 */

import { Button, Card, Input, Select, Space, Table } from 'antd';
import {
  PlusOutlined,
  ReloadOutlined,
  SearchOutlined,
} from '@ant-design/icons';
import { useNavigate } from 'react-router-dom';
import { useTranslation } from 'react-i18next';
import { HeaderActionsPortal } from '@app/shell';
import { scheduleStatusOptions, type UseScheduleResult } from '../hooks';
import type { ScheduleRecord } from '../model';
import { ScheduleColumns } from './ScheduleColumns';

interface ScheduleListSectionProps {
  vm: UseScheduleResult;
}

export function ScheduleListSection({ vm }: ScheduleListSectionProps): JSX.Element {
  const { t } = useTranslation();
  const navigate = useNavigate();
  const {
    loading,
    rows,
    stats,
    projectOptions,
    projectFilter,
    setProjectFilter,
    statusFilter,
    setStatusFilter,
    searchText,
    setSearchText,
    loadData,
    openCreateDialog,
    projectById,
    runAction,
    toRequestRowStatus,
  } = vm;

  const columns = ScheduleColumns({
    projectById,
    navigate,
    runAction,
    t,
  });

  return (
    <>
      <HeaderActionsPortal>
        <div className="page-header page-header-controls requests-header">
          <Space wrap>
            <Input
              allowClear
              value={searchText}
              onChange={(event) => setSearchText(event.target.value)}
              placeholder={t('schedule.searchPlaceholder')}
              prefix={<SearchOutlined />}
              style={{ width: 280 }}
            />
            <Select
              allowClear
              style={{ width: 220 }}
              value={projectFilter}
              onChange={(value) => setProjectFilter(value || null)}
              options={projectOptions}
              placeholder={t('schedule.filterByProject')}
              optionLabelProp="label"
              optionFilterProp="label"
              showSearch
            />
            <Select
              allowClear
              style={{ width: 180 }}
              value={statusFilter}
              onChange={(value) => setStatusFilter(value || null)}
              options={scheduleStatusOptions(t)}
              placeholder={t('schedule.filterByStatus')}
              optionLabelProp="label"
              optionFilterProp="label"
            />
            <Button icon={<ReloadOutlined />} onClick={() => void loadData()} loading={loading}>
              {t('common.refresh')}
            </Button>
            <Button type="primary" icon={<PlusOutlined />} onClick={openCreateDialog}>
              {t('schedule.newSchedule')}
            </Button>
          </Space>
        </div>
      </HeaderActionsPortal>

      <div className="requests-summary-grid">
        <Card className="requests-summary-card" hoverable size="small">
          <div className="card-label">{t('schedule.statTotal')}</div>
          <div className="requests-summary-value">{stats.total}</div>
        </Card>
        <Card
          className="requests-summary-card requests-summary-card-success"
          hoverable
          size="small"
        >
          <div className="card-label">{t('schedule.statActive')}</div>
          <div className="requests-summary-value">{stats.active}</div>
        </Card>
        <Card
          className="requests-summary-card requests-summary-card-pending"
          hoverable
          size="small"
        >
          <div className="card-label">{t('schedule.statPaused')}</div>
          <div className="requests-summary-value">{stats.paused}</div>
        </Card>
        <Card
          className="requests-summary-card requests-summary-card-failed"
          hoverable
          size="small"
        >
          <div className="card-label">{t('schedule.statFailedLastRun')}</div>
          <div className="requests-summary-value">{stats.failedLastRun}</div>
        </Card>
        <Card
          className="requests-summary-card requests-summary-card-progress"
          hoverable
          size="small"
        >
          <div className="card-label">{t('schedule.statQueuePending')}</div>
          <div className="requests-summary-value">{stats.queuePending}</div>
        </Card>
      </div>

      <Card className="requests-table-card">
        <Table<ScheduleRecord>
          rowKey="id"
          loading={loading}
          dataSource={rows}
          columns={columns}
          className="schedule-table"
          pagination={{ pageSize: 20, showSizeChanger: false }}
          rowClassName={(row) =>
            `requests-row requests-row-${toRequestRowStatus(row.status)}`
          }
        />
      </Card>
    </>
  );
}
