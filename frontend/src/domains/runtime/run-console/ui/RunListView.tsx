import { useEffect, useMemo, useState, type MouseEvent as ReactMouseEvent, type ReactNode } from 'react';
import { useTranslation } from 'react-i18next';
import { Link, NavigateFunction } from 'react-router-dom';
import { Button, Card, Empty, Input, Select, Space, Table, Tooltip } from 'antd';
import { ClearOutlined, ReloadOutlined, SearchOutlined } from '@ant-design/icons';
import { HeaderActionsPortal } from '@app/shell';
import {
  StatusTag,
  formatStatusLabel,
  canDebugFlow,
  getRunDetailPath,
  useAuth,
} from '@shared/index';
import type { PermissionHaver } from '@shared/rbac/roleModel';
import { ALL_RUN_STATUSES } from '@shared/lib/ACTIVE_RUN_STATUSES';
import {
  formatDate,
  resolveRunProjectName,
} from '@domains/runtime/lib';
import { useRunList } from '../hooks';

const RUN_LIST_PAGE_SIZE_OPTIONS = [10, 20, 50, 100];
const RUN_LIST_SEARCH_DEBOUNCE_MS = 300;
const RUN_LIST_SCROLL_Y_FULL_HEIGHT = 'calc(100dvh - 330px)';

/** Debug runs open in flow-debug when the server grants that capability. */
export function canOpenDebugFromRun(
  record: { debug_mode?: boolean; flow_canonical_name?: string | null },
  user: PermissionHaver,
): boolean {
  return Boolean(record.debug_mode && record.flow_canonical_name && canDebugFlow(user));
}

type Breakpoint = 'xs' | 'sm' | 'md' | 'lg' | 'xl' | 'xxl';

/** Маршрут запуска: Debug-раны открываются в flow-debug, остальные — по роли пользователя. */
export function getRunTargetPath(
  record: { run_id: string; debug_mode?: boolean; flow_canonical_name?: string | null },
  user: PermissionHaver,
): string {
  if (canOpenDebugFromRun(record, user)) {
    return `/flow-debug?flowId=${encodeURIComponent(record.flow_canonical_name || '')}&runId=${record.run_id}`;
  }
  return getRunDetailPath(user, record.run_id);
}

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
  const {
    runs, projects, creators, loading, reload,
    page, pageSize, total, stats, filters, applyFilters, onPageChange,
  } = useRunList({ initialStatusFilter, initialProjectFilter, initialSearchText });
  const [searchInput, setSearchInput] = useState(initialSearchText || '');

  // поиск уходит на сервер с дебаунсом — не дёргаем API на каждый символ
  useEffect(() => {
    const timer = setTimeout(() => {
      if (searchInput !== filters.search) {
        applyFilters({ search: searchInput });
      }
    }, RUN_LIST_SEARCH_DEBOUNCE_MS);
    return () => clearTimeout(timer);
  }, [applyFilters, filters.search, searchInput]);

  const projectNames = useMemo(() => {
    const next = new Map<string, string>();
    for (const project of projects) {
      next.set(project.id, project.name);
    }
    return next;
  }, [projects]);

  const rows = useMemo(() => runs.map((run) => ({
    ...run,
    project_name: projectNames.get(run.project_id) || run.project_id || '—',
  })), [projectNames, runs]);

  const statusOptions = useMemo(() => [
    { value: 'active', label: t('runConsole.statusActive') },
    { value: 'failed_group', label: t('runConsole.statusFailedGroup') },
    ...ALL_RUN_STATUSES.map((value) => ({ value, label: formatStatusLabel(value) })),
  ], [t]);

  const projectOptions = useMemo(() => projects.map((project) => ({
    value: project.id,
    label: project.name,
  })), [projects]);

  const userOptions = useMemo(() => creators.map((username) => ({
    value: username,
    label: username,
  })), [creators]);

  const columns = [
    {
      title: t('runConsole.colProject'),
      dataIndex: 'project_name',
      key: 'project_name',
      width: 280,
      render: (_: unknown, run: any): ReactNode => {
        const projectName = resolveRunProjectName(run);
        return (
          // Настоящий <a> (HashRouter Link): средний клик, ctrl/cmd+клик и «открыть
          // в новой вкладке» работают нативно; onClick не всплывает в row-обработчик.
          <Link
            to={getRunTargetPath(run, user)}
            className="run-console-run-link"
            data-testid="run-list-row-link"
            onClick={(event) => event.stopPropagation()}
          >
            <div className="run-console-run-cell">
              <div className="run-console-run-main">
                {projectName} [source branch: {run.target_branch || '—'}]
              </div>
              <div className="run-console-run-meta">
                <span className="mono">{run.flow_canonical_name || '—'}</span>
              </div>
            </div>
          </Link>
        );
      },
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
      title: t('runConsole.colUser'),
      dataIndex: 'created_by',
      key: 'created_by',
      width: 130,
      responsive: ['lg' as Breakpoint],
      render: (value: string): ReactNode => <span>{value || '—'}</span>,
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
      render: (value: string, run: any): ReactNode => (
        <Space size={4}>
          <StatusTag value={value} />
          {run.current_gate?.status && <StatusTag value={run.current_gate.status} />}
          {Boolean(run.cleared_at) && (
            <Tooltip title={t('runConsole.clearedRunHint')}>
              <ClearOutlined
                data-testid="run-cleared-icon"
                style={{ color: 'var(--ant-color-text-tertiary, #8c8c8c)' }}
              />
            </Tooltip>
          )}
        </Space>
      ),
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

  // Новая вкладка: HashRouter-адрес = текущий pathname + '#' + маршрут запуска.
  const openRunInNewTab = (record: { run_id: string; debug_mode?: boolean; flow_canonical_name?: string | null }): void => {
    window.open(`${window.location.pathname}#${getRunTargetPath(record, user)}`, '_blank');
  };

  return (
    <div className="cards-page run-console-page">
      <HeaderActionsPortal>
        <div className="page-header page-header-controls run-console-header">
          <Space wrap className="run-console-list-controls">
            <Input
              allowClear
              value={searchInput}
              onChange={(event) => setSearchInput(event.target.value)}
              placeholder={t('runConsole.searchPlaceholder')}
              prefix={<SearchOutlined />}
              style={{ width: 320 }}
            />
            <Select
              allowClear
              value={filters.status}
              onChange={(value: string | undefined) => applyFilters({ status: value || null })}
              options={statusOptions}
              placeholder={t('runConsole.colStatus')}
              optionFilterProp="label"
              style={{ width: 180 }}
            />
            <Select
              allowClear
              showSearch
              value={filters.projectId}
              onChange={(value: string | undefined) => applyFilters({ projectId: value || null })}
              options={projectOptions}
              placeholder={t('runConsole.colProject')}
              optionFilterProp="label"
              style={{ width: 220 }}
            />
            <Select
              allowClear
              showSearch
              value={filters.createdBy}
              onChange={(value: string | undefined) => applyFilters({ createdBy: value || null })}
              options={userOptions}
              placeholder={t('runConsole.colUser')}
              optionFilterProp="label"
              style={{ width: 180 }}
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
        {rows.length === 0 && !loading ? (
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
            pagination={{
              current: page + 1,
              pageSize,
              total,
              onChange: onPageChange,
              pageSizeOptions: RUN_LIST_PAGE_SIZE_OPTIONS,
              showSizeChanger: true,
            }}
            rowClassName={(record: any) => `run-console-row run-console-row-${record.status || 'unknown'}`}
            onRow={(record: any) => ({
              onClick: (event: ReactMouseEvent) => {
                // Cmd/Ctrl+клик — новая вкладка (на трекпаде/Magic Mouse среднего клика нет)
                if (event.metaKey || event.ctrlKey) {
                  event.preventDefault();
                  openRunInNewTab(record);
                  return;
                }
                navigate(getRunTargetPath(record, user));
              },
              // Средний клик по любой точке строки — новая вкладка (по ссылке в
              // первой колонке браузер делает это сам; здесь покрываем остальное).
              onAuxClick: (event: ReactMouseEvent) => {
                if (event.button !== 1) return;
                event.preventDefault();
                event.stopPropagation();
                openRunInNewTab(record);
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
