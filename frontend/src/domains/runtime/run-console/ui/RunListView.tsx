import { useMemo, useState, type ReactNode } from 'react';
import { useTranslation } from 'react-i18next';
import { NavigateFunction } from 'react-router-dom';
import { Button, Card, Empty, Input, Select, Space, Table, Tooltip } from 'antd';
import { ReloadOutlined, SearchOutlined } from '@ant-design/icons';
import { HeaderActionsPortal } from '@app/shell';
import {
  StatusTag,
  formatStatusLabel,
  isPlatformOperator,
  getRunDetailPath,
  useAuth,
} from '@shared/index';
import type { RoleHaver } from '@shared/rbac/roleModel';
import { isRunActive } from '@shared/lib/ACTIVE_RUN_STATUSES';
import {
  formatDate,
  formatRunIdLabel,
  normalizeSearch,
  resolveRunProjectName,
} from '@domains/runtime/lib';
import { useRunList } from '../hooks';

const FAILED_GROUP_STATUSES = ['failed', 'publish_failed', 'cancelled', 'crashed'];
const RUN_LIST_PAGE_SIZE = 10;
const RUN_LIST_SCROLL_Y_FULL_HEIGHT = 'calc(100dvh - 330px)';

/** Debug-ран ведёт в flow-debug только платформенным операторам (ADMIN/FLOW_CONFIGURATOR);
 *  остальные роли (TEAM_MEMBER, PRODUCT_OWNER) — на обычный run-detail. */
export function canOpenDebugFromRun(
  record: { debug_mode?: boolean; flow_canonical_name?: string | null },
  user: RoleHaver,
): boolean {
  return Boolean(record.debug_mode && record.flow_canonical_name && isPlatformOperator(user));
}

type Breakpoint = 'xs' | 'sm' | 'md' | 'lg' | 'xl' | 'xxl';

/* eslint-disable @typescript-eslint/no-explicit-any */

export interface RunListViewProps {
  navigate: NavigateFunction;
  initialStatusFilter?: string | null;
  initialProjectFilter?: string | null;
  initialSearchText?: string | null;
}

export function RunListView({
  navigate,
  initialStatusFilter,
  initialProjectFilter,
  initialSearchText,
}: RunListViewProps): JSX.Element {
  const { t } = useTranslation();
  const { user } = useAuth();
  const { runs, projects, loading, reload } = useRunList();
  const [searchText, setSearchText] = useState(initialSearchText || '');
  const [statusFilter, setStatusFilter] = useState<string | null>(initialStatusFilter || null);
  const [projectFilter, setProjectFilter] = useState<string | null>(initialProjectFilter || null);

  const projectNames = useMemo(() => {
    const next = new Map<string, string>();
    for (const project of projects) {
      next.set(project.id, project.name);
    }
    return next;
  }, [projects]);

  const rows = useMemo(() => {
    const query = normalizeSearch(searchText);
    return runs
      .map((run) => ({
        ...run,
        project_name: projectNames.get(run.project_id) || run.project_id || '—',
      }))
      .filter((run) => {
        if (statusFilter === 'active' && !isRunActive(run.status)) {
          return false;
        }
        if (statusFilter === 'failed_group' && !FAILED_GROUP_STATUSES.includes(run.status)) {
          return false;
        }
        if (statusFilter && !['active', 'failed_group'].includes(statusFilter) && run.status !== statusFilter) {
          return false;
        }
        if (projectFilter && run.project_id !== projectFilter) {
          return false;
        }
        if (!query) {
          return true;
        }
        const searchable = [
          run.run_id,
          run.project_name,
          run.target_branch,
          run.flow_canonical_name,
          run.status,
          run.publish_status,
          run.current_node_id,
        ]
          .filter(Boolean)
          .join(' ')
          .toLowerCase();
        return searchable.includes(query);
      });
  }, [projectFilter, projectNames, runs, searchText, statusFilter]);

  const statusOptions = useMemo(() => {
    const set = new Set(runs.map((run) => run.status).filter(Boolean));
    return [
      { value: 'active', label: t('runConsole.statusActive') },
      { value: 'failed_group', label: t('runConsole.statusFailedGroup') },
      ...Array.from(set).map((value) => ({ value, label: formatStatusLabel(value) })),
    ];
  }, [runs, t]);

  const projectOptions = useMemo(() => projects.map((project) => ({
    value: project.id,
    label: project.name,
  })), [projects]);

  const stats = useMemo(() => {
    const total = rows.length;
    const active = rows.filter((run) => isRunActive(run.status)).length;
    const waitingGate = rows.filter((run) => run.status === 'waiting_gate').length;
    const publishFailed = rows.filter((run) => run.status === 'publish_failed').length;
    const completed = rows.filter((run) => run.status === 'completed').length;
    return {
      total,
      active,
      waitingGate,
      publishFailed,
      completed,
    };
  }, [rows]);

  const columns = [
    {
      title: t('runConsole.colRun'),
      key: 'run',
      render: (_: unknown, run: any): ReactNode => {
        const projectName = resolveRunProjectName(run);
        return (
          <div className="run-console-run-cell">
            <div className="run-console-run-main mono">{formatRunIdLabel(run)}</div>
            <div className="run-console-run-meta">
              <span className="mono">{run.flow_canonical_name || '—'}</span>
              <span>{projectName}</span>
            </div>
          </div>
        );
      },
    },
    {
      title: t('runConsole.colStarted'),
      dataIndex: 'created_at',
      key: 'created_at',
      width: 180,
      responsive: ['md' as Breakpoint],
      render: (value: string): ReactNode => <span className="mono">{formatDate(value)}</span>,
    },
    {
      title: t('runConsole.colProject'),
      dataIndex: 'project_name',
      key: 'project_name',
      width: 220,
      responsive: ['xl' as Breakpoint],
    },
    {
      title: t('runConsole.colUser'),
      dataIndex: 'created_by',
      key: 'created_by',
      width: 130,
      responsive: ['lg' as Breakpoint],
      render: (value: string): ReactNode => <span>{value || '—'}</span>,
    },
    {
      title: t('runConsole.colFeatureRequest'),
      dataIndex: 'feature_request',
      key: 'feature_request',
      width: 260,
      responsive: ['xl' as Breakpoint],
      render: (value: string): ReactNode =>
        value ? (
          <Tooltip title={value} styles={{ root: { maxWidth: 480 }, body: { whiteSpace: 'pre-wrap' } }}>
            <span className="run-console-feature-request">{value}</span>
          </Tooltip>
        ) : (
          '—'
        ),
    },
    {
      title: t('runConsole.colBranch'),
      dataIndex: 'target_branch',
      key: 'target_branch',
      width: 140,
      responsive: ['lg' as Breakpoint],
      render: (value: string): ReactNode => <span className="mono">{value || '—'}</span>,
    },
    {
      title: t('runConsole.colNode'),
      dataIndex: 'current_node_id',
      key: 'current_node_id',
      width: 170,
      responsive: ['xl' as Breakpoint],
      render: (value: string): ReactNode => <span className="mono">{value || '—'}</span>,
    },
    {
      title: t('runConsole.colStatus'),
      dataIndex: 'status',
      key: 'status',
      width: 140,
      render: (value: string): ReactNode => <StatusTag value={value} />,
    },
    {
      title: t('runConsole.colPublish'),
      dataIndex: 'publish_status',
      key: 'publish_status',
      width: 140,
      responsive: ['lg' as Breakpoint],
      render: (value: string): ReactNode => (value ? <StatusTag value={value} /> : '—'),
    },
  ];

  return (
    <div className="cards-page run-console-page">
      <HeaderActionsPortal>
        <div className="page-header page-header-controls run-console-header">
          <Space wrap className="run-console-list-controls">
            <Input
              allowClear
              value={searchText}
              onChange={(event) => setSearchText(event.target.value)}
              placeholder={t('runConsole.searchPlaceholder')}
              prefix={<SearchOutlined />}
              style={{ width: 320 }}
            />
            <Select
              allowClear
              value={statusFilter}
              onChange={(value: string | undefined) => setStatusFilter(value || null)}
              options={statusOptions}
              placeholder={t('runConsole.colStatus')}
              optionFilterProp="label"
              style={{ width: 180 }}
            />
            <Select
              allowClear
              value={projectFilter}
              onChange={(value: string | undefined) => setProjectFilter(value || null)}
              options={projectOptions}
              placeholder={t('runConsole.colProject')}
              optionFilterProp="label"
              style={{ width: 220 }}
            />
            <Button onClick={() => void reload()} loading={loading} icon={<ReloadOutlined />}>{t('common.refresh')}</Button>
          </Space>
        </div>
      </HeaderActionsPortal>

      <div className="run-console-summary-grid">
        <Card className="run-console-summary-card" hoverable size="small">
          <div className="card-label">{t('runConsole.totalRuns')}</div>
          <div className="run-console-summary-value">{stats.total}</div>
        </Card>
        <Card className="run-console-summary-card run-console-summary-card-active" hoverable size="small">
          <div className="card-label">{t('runConsole.active')}</div>
          <div className="run-console-summary-value">{stats.active}</div>
        </Card>
        <Card className="run-console-summary-card run-console-summary-card-waiting" hoverable size="small">
          <div className="card-label">{t('runConsole.waitingGate')}</div>
          <div className="run-console-summary-value">{stats.waitingGate}</div>
        </Card>
        <Card className="run-console-summary-card run-console-summary-card-failed" hoverable size="small">
          <div className="card-label">{t('runConsole.publishFailed')}</div>
          <div className="run-console-summary-value">{stats.publishFailed}</div>
        </Card>
        <Card className="run-console-summary-card run-console-summary-card-success" hoverable size="small">
          <div className="card-label">{t('runConsole.completed')}</div>
          <div className="run-console-summary-value">{stats.completed}</div>
        </Card>
      </div>

      <Card className="run-console-list-table-card run-console-list-table-card--full-height">
        {rows.length === 0 ? (
          <Empty description={t('runConsole.noRunsMatch')} />
        ) : (
          <Table
            rowKey="run_id"
            loading={loading}
            columns={columns}
            dataSource={rows}
            tableLayout="fixed"
            sticky
            scroll={{ x: 1100, y: RUN_LIST_SCROLL_Y_FULL_HEIGHT }}
            pagination={{ pageSize: RUN_LIST_PAGE_SIZE, showSizeChanger: false, hideOnSinglePage: true }}
            rowClassName={(record: any) => `run-console-row run-console-row-${record.status || 'unknown'}`}
            onRow={(record: any) => ({
              onClick: () => {
                if (canOpenDebugFromRun(record, user)) {
                  navigate(`/flow-debug?flowId=${encodeURIComponent(record.flow_canonical_name)}&runId=${record.run_id}`);
                  return;
                }
                navigate(getRunDetailPath(user, record.run_id));
              },
              style: { cursor: 'pointer' },
            })}
          />
        )}
      </Card>
    </div>
  );
}

export default RunListView;
