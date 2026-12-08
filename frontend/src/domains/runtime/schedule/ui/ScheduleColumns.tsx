import { RouterButton } from '@shared/index';
/**
 * ScheduleColumns — определение колонок таблицы расписаний.
 * Порт 1:1 из frontend/src/pages/Schedule.jsx:570-668.
 *
 * Вынесено из ScheduleListSection, чтобы держать секцию < 500 строк (R10).
 */

import type { ColumnsType } from 'antd/es/table';
import { Button, Dropdown, Space, Tag, Typography } from 'antd';
import {
  DeleteOutlined,
  EditOutlined,
  MoreOutlined,
  PauseCircleOutlined,
  PlayCircleOutlined,
  ReloadOutlined,
} from '@ant-design/icons';
import type { NavigateFunction } from 'react-router-dom';
import type { TFunction } from 'i18next';
import type { ScheduleRecord } from '../model';
import {
  gateModeLabels,
  overlapLabels,
  statusColor,
  type UseScheduleResult,
} from '../hooks';

const { Text } = Typography;

interface BuildColumnsArgs {
  projectById: Map<string, { name?: string }>;
  navigate: NavigateFunction;
  runAction: (action: string, row: ScheduleRecord) => void;
  t: TFunction;
}

export function ScheduleColumns({
  projectById,
  runAction,
  t,
}: BuildColumnsArgs): ColumnsType<ScheduleRecord> {
  const overlapLabelMap = overlapLabels(t);
  const gateModeLabelMap = gateModeLabels(t);
  return [
    {
      title: t('schedule.colProject'),
      dataIndex: 'project_id',
      render: (value: string, row: ScheduleRecord) => {
        const repositoryAliases = Array.isArray(row.repository_aliases)
          ? row.repository_aliases.filter(Boolean)
          : [];
        return (
          <Space direction="vertical" size={4}>
            <span>{projectById.get(value)?.name || value}</span>
            {repositoryAliases.length > 0 && (
              <Space size={[4, 4]} wrap>
                {repositoryAliases.map((alias) => (
                  <Tag key={alias} className="schedule-project-repository-tag">
                    {alias}
                  </Tag>
                ))}
              </Space>
            )}
          </Space>
        );
      },
    },
    {
      title: t('schedule.colFlow'),
      dataIndex: 'flow_canonical_name',
      ellipsis: true,
    },
    {
      title: t('schedule.colCron'),
      dataIndex: 'cron_expr',
      render: (value: string, row: ScheduleRecord) => (
        <Space direction="vertical" size={0}>
          <Text code>{value}</Text>
          <Text type="secondary">{row.timezone}</Text>
        </Space>
      ),
    },
    {
      title: t('schedule.colOverlap'),
      dataIndex: 'overlap_strategy',
      render: (value: string) => overlapLabelMap[value] || value || '—',
    },
    {
      title: t('runLaunch.fieldGateMode'),
      dataIndex: 'gate_mode',
      render: (value: string) => gateModeLabelMap[value] || value || '—',
    },
    {
      title: t('schedule.colStatus'),
      dataIndex: 'status',
      render: (value: string, row: ScheduleRecord) => (
        <Space direction="vertical" size={0}>
          <Tag color={statusColor(value)}>{value || t('common.unknown')}</Tag>
          {row.queue_one_pending && <Tag color="processing">{t('schedule.waitingForOverlap')}</Tag>}
        </Space>
      ),
    },
    {
      title: t('schedule.colLastRun'),
      key: 'last_run',
      render: (_: unknown, row: ScheduleRecord) => {
        if (row.last_launch_error_code || row.last_run_status === 'failed_to_create') {
          const blocked = row.last_launch_error_code === 'SCHEDULE_RUN_PARALLELISM_BLOCKED';
          return (
            <Space direction="vertical" size={4}>
              {row.last_run_id && row.last_run_status !== 'failed_to_create' && (
                <RouterButton type="link" size="small" to={`/run-console?runId=${row.last_run_id}`}>
                  {row.last_run_status || t('common.unknown')}
                </RouterButton>
              )}
              <Tag color={blocked ? 'warning' : 'error'}>
                {blocked ? t('schedule.parallelismBlocked') : row.last_launch_error_code || 'SCHEDULE_RUN_CREATE_FAILED'}
              </Tag>
              {row.last_launch_error_message && (
                <Text type="secondary" style={{ whiteSpace: 'normal', overflowWrap: 'anywhere' }}>
                  {row.last_launch_error_message}
                </Text>
              )}
            </Space>
          );
        }
        if (!row.last_run_id) return '—';
        return (
          <RouterButton
            type="link"
            size="small"
            to={`/run-console?runId=${row.last_run_id}`}
          >
            {row.last_run_status || t('common.unknown')}
          </RouterButton>
        );
      },
    },
    {
      title: t('schedule.colNextFire'),
      dataIndex: 'next_fire_at',
      render: (value: string) => (value ? new Date(value).toLocaleString() : '—'),
    },
    {
      title: '',
      key: 'actions',
      width: 56,
      render: (_: unknown, row: ScheduleRecord) => (
        <Dropdown
          trigger={['click']}
          menu={{
            onClick: ({ key }) => runAction(key, row),
            items: [
              { key: 'edit', icon: <EditOutlined />, label: t('common.edit') },
              { key: 'trigger', icon: <PlayCircleOutlined />, label: t('schedule.actionTrigger') },
              { key: 'pause', icon: <PauseCircleOutlined />, label: t('schedule.actionPause') },
              { key: 'resume', icon: <ReloadOutlined />, label: t('schedule.actionResume') },
              { type: 'divider' },
              {
                key: 'delete',
                icon: <DeleteOutlined />,
                label: t('schedule.actionDeletePermanently'),
                danger: true,
              },
            ],
          }}
        >
          <Button icon={<MoreOutlined />} />
        </Dropdown>
      ),
    },
  ];
}

export type { UseScheduleResult };
