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
import type { ScheduleRecord } from '../model';
import {
  GATE_MODE_LABELS,
  OVERLAP_LABELS,
  statusColor,
  type UseScheduleResult,
} from '../hooks';

const { Text } = Typography;

interface BuildColumnsArgs {
  projectById: Map<string, { name?: string }>;
  navigate: NavigateFunction;
  runAction: (action: string, row: ScheduleRecord) => void;
}

export function ScheduleColumns({
  projectById,
  navigate,
  runAction,
}: BuildColumnsArgs): ColumnsType<ScheduleRecord> {
  return [
    {
      title: 'Project',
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
      title: 'Flow',
      dataIndex: 'flow_canonical_name',
      ellipsis: true,
    },
    {
      title: 'Cron',
      dataIndex: 'cron_expr',
      render: (value: string, row: ScheduleRecord) => (
        <Space direction="vertical" size={0}>
          <Text code>{value}</Text>
          <Text type="secondary">{row.timezone}</Text>
        </Space>
      ),
    },
    {
      title: 'Overlap',
      dataIndex: 'overlap_strategy',
      render: (value: string) => OVERLAP_LABELS[value] || value || '—',
    },
    {
      title: 'Gate mode',
      dataIndex: 'gate_mode',
      render: (value: string) => GATE_MODE_LABELS[value] || value || '—',
    },
    {
      title: 'Status',
      dataIndex: 'status',
      render: (value: string) => <Tag color={statusColor(value)}>{value || 'unknown'}</Tag>,
    },
    {
      title: 'Last run',
      key: 'last_run',
      render: (_: unknown, row: ScheduleRecord) => {
        if (!row.last_run_id) return '—';
        return (
          <Button
            type="link"
            size="small"
            onClick={() => navigate(`/run-console?runId=${row.last_run_id}`)}
          >
            {row.last_run_status || 'unknown'}
          </Button>
        );
      },
    },
    {
      title: 'Next fire',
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
              { key: 'edit', icon: <EditOutlined />, label: 'Edit' },
              { key: 'trigger', icon: <PlayCircleOutlined />, label: 'Trigger now' },
              { key: 'pause', icon: <PauseCircleOutlined />, label: 'Cancel (pause)' },
              { key: 'resume', icon: <ReloadOutlined />, label: 'Resume' },
              { type: 'divider' },
              {
                key: 'delete',
                icon: <DeleteOutlined />,
                label: 'Delete permanently',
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
