/**
 * RegistryPage — реестр бенчмарков /benchmark: сводка из 4 KPI-плиток (как
 * Запуски/Заявки) + таблица 4 колонок (Статус 44px / Бенчмарк 25% / Проект /
 * Вердикт / Прогресс). Поиск — клиентский с дебаунсом, фильтры проект/статус —
 * серверные; клик по строке открывает сюит. Фильтры и кнопки — в панели хедера
 * (HeaderActionsPortal, как на других страницах).
 */

import { useEffect, useMemo, useState, type ReactNode } from 'react';
import { useTranslation } from 'react-i18next';
import { Link, useNavigate } from 'react-router-dom';
import { Alert, Button, Card, Empty, Input, Select, Table, Tooltip, message } from 'antd';
import type { ColumnsType } from 'antd/es/table';
import { ReloadOutlined, SearchOutlined } from '@ant-design/icons';
import { HeaderActionsPortal } from '@app/shell';
import { formatDate } from '@shared/index';
import type { SuiteRow, SuiteStatus } from '../../model/types';
import { dateNoYear } from '../../model/derived';
import { gatesI18nKey } from '../../model/constants';
import { useSuites } from '../../hooks/useSuites';
import { CandChips } from './CandChips';
import { SuiteStatusIcon } from './SuiteStatusIcon';
import { WorkBar } from './WorkBar';
import '../bench.css';

const MUTED: ReadonlySet<SuiteStatus> = new Set(['failed', 'cancelled']);
const LIVE: ReadonlySet<string> = new Set(['running', 'evaluating']);

const REGISTRY_SEARCH_DEBOUNCE_MS = 300;
const REGISTRY_SCROLL_Y_FULL_HEIGHT = 'calc(100dvh - 360px)';
const REGISTRY_PAGE_SIZE = 20;

export function RegistryPage(): JSX.Element {
  const { t } = useTranslation();
  const navigate = useNavigate();
  const { suites, projects, loading, loadFailed, filters, applyFilters, reload } = useSuites();
  const [searchInput, setSearchInput] = useState('');
  const [search, setSearch] = useState('');

  // клиентский поиск по названию/автору/проекту — с дебаунсом, как в run-console
  useEffect(() => {
    const timer = setTimeout(() => setSearch(searchInput.trim().toLowerCase()), REGISTRY_SEARCH_DEBOUNCE_MS);
    return () => clearTimeout(timer);
  }, [searchInput]);

  const rows = useMemo(() => {
    const filtered = search
      ? suites.filter((s) =>
          [s.name, s.author, s.project ?? ''].some((v) => v.toLowerCase().includes(search)),
        )
      : suites;
    // свежие сверху; живых не пинним — поллинг переставлял бы строки под чтением
    return [...filtered].sort((a, b) => (a.createdAt < b.createdAt ? 1 : -1));
  }, [suites, search]);

  const kpi = useMemo(
    () => ({
      total: suites.length,
      live: suites.filter((s) => LIVE.has(s.status)).length,
      done: suites.filter((s) => s.status === 'completed').length,
      failed: suites.filter((s) => s.status === 'failed').length,
    }),
    [suites],
  );

  const projectOptions = useMemo(
    () => projects.map((p) => ({ value: p.id, label: p.name })),
    [projects],
  );

  const statusOptions = useMemo(
    () => [
      { value: 'running', label: t('bench.suite.status.running') },
      { value: 'evaluating', label: t('bench.suite.status.evaluating') },
      { value: 'completed', label: t('bench.suite.status.completed') },
      { value: 'failed', label: t('bench.suite.status.failed') },
      { value: 'cancelled', label: t('bench.suite.status.cancelled') },
    ],
    [t],
  );

  const columns: ColumnsType<SuiteRow> = [
    {
      title: (
        <Tooltip title={t('bench.registry.colStatus')}>
          <span className="bench-col-status" />
        </Tooltip>
      ),
      key: 'status',
      width: 44,
      render: (_, s): ReactNode => <SuiteStatusIcon status={s.status} />,
    },
    {
      title: t('bench.registry.colExperiment'),
      key: 'name',
      width: '25%',
      sorter: (a, b) => a.name.localeCompare(b.name),
      render: (_, s): ReactNode => {
        const runs = s.shape.tasks * s.shape.variants;
        return (
          <div>
            <div className="bench-name">
              <Link to={`/benchmark/${s.id}`}>{s.name}</Link>
            </div>
            <Tooltip
              title={t('bench.common.rowHint', {
                author: s.author,
                created: formatDate(s.createdAt),
                sid: s.id,
              })}
            >
              <div className="bench-hint">
                <span className="sc-shape" title={t('bench.common.scaleHint')}>
                  {s.shape.variants}×{s.shape.tasks}
                </span>
                {' · '}
                <b>
                  {runs} {t('bench.plural.runs', { count: runs })}
                </b>
                {' · '}
                {s.author}
                {' · '}
                {dateNoYear(s.createdAt)}
              </div>
            </Tooltip>
          </div>
        );
      },
    },
    {
      title: t('bench.registry.colProject'),
      key: 'project',
      width: 190,
      responsive: ['lg'],
      render: (_, s): ReactNode => (
        <div className="pmeta">
          <div className="p-name" title={s.project ?? undefined}>
            {s.project ?? '—'}
          </div>
          <div className="p-sub">
            <span>{t(`bench.gates.${gatesI18nKey(s.gates)}`)}</span>
            {s.judgeFlow && (
              <Tooltip title={s.judgeFlow}>
                <code>{s.judgeFlow}</code>
              </Tooltip>
            )}
          </div>
        </div>
      ),
    },
    {
      title: t('bench.registry.colProgress'),
      key: 'progress',
      render: (_, s): ReactNode => (
        <div>
          <WorkBar
            status={s.status}
            shape={s.shape}
            byCand={s.byCand}
            doneCount={s.doneCount}
            showCounter={false}
          />
          <CandChips
            status={s.status}
            avgByCand={s.avgByCand}
            nReady={s.nReady}
            tasksTotal={s.shape.tasks}
          />
        </div>
      ),
    },
  ];

  const onRefresh = async (): Promise<void> => {
    if (await reload()) message.success(t('bench.registry.refreshedToast'));
  };

  const anyNarrowing = Boolean(filters.projectId || filters.status || search);

  return (
    <div className="bench-page bench-registry cards-page">
      <HeaderActionsPortal>
        <div className="page-header page-header-controls bench-header-controls">
          <Input
            allowClear
            value={searchInput}
            onChange={(e) => setSearchInput(e.target.value)}
            prefix={<SearchOutlined />}
            placeholder={t('bench.registry.searchPlaceholder')}
            style={{ width: 260 }}
          />
          <Select
            allowClear
            showSearch
            optionFilterProp="label"
            value={filters.projectId ?? undefined}
            onChange={(value: string | undefined) => applyFilters({ projectId: value || null })}
            options={projectOptions}
            placeholder={t('bench.registry.projectAll')}
            style={{ minWidth: 170 }}
          />
          <Select
            allowClear
            value={filters.status ?? undefined}
            onChange={(value: string | undefined) =>
              applyFilters({ status: value ? (value as SuiteStatus) : null })
            }
            options={statusOptions}
            placeholder={t('bench.registry.statusAny')}
            style={{ minWidth: 140 }}
          />
          <Button
            loading={loading}
            onClick={() => void onRefresh()}
            icon={<ReloadOutlined />}
          >
            {t('bench.registry.refresh')}
          </Button>
          <Button type="primary" onClick={() => navigate('/benchmark/new')}>
            {t('bench.suite.newSuite')}
          </Button>
        </div>
      </HeaderActionsPortal>

      {suites.length > 0 || loading ? (
        <div className="bench-summary-grid">
          <Card className="bench-summary-card" hoverable size="small">
            <div className="card-label">{t('bench.registry.kpiTotal')}</div>
            <div className="bench-summary-value">{kpi.total}</div>
          </Card>
          <Card className="bench-summary-card bench-summary-card-live" hoverable size="small">
            <div className="card-label">{t('bench.registry.kpiLive')}</div>
            <div className="bench-summary-value">{kpi.live}</div>
          </Card>
          <Card className="bench-summary-card bench-summary-card-done" hoverable size="small">
            <div className="card-label">{t('bench.registry.kpiDone')}</div>
            <div className="bench-summary-value">{kpi.done}</div>
          </Card>
          <Card className="bench-summary-card bench-summary-card-failed" hoverable size="small">
            <div className="card-label">{t('bench.registry.kpiFailed')}</div>
            <div className="bench-summary-value">{kpi.failed}</div>
          </Card>
        </div>
      ) : null}

      <Card className="bench-table-card">
        {loadFailed ? (
          <Alert type="error" showIcon message={t('bench.registry.loadFailed')} />
        ) : suites.length === 0 && !loading ? (
          anyNarrowing ? (
            <Empty description={t('bench.registry.noMatch')} />
          ) : (
            <div className="empty">
              <div className="big">{t('bench.registry.empty')}</div>
              <Button type="primary" onClick={() => navigate('/benchmark/new')}>
                {t('bench.suite.newSuite')}
              </Button>
            </div>
          )
        ) : rows.length === 0 && !loading ? (
          <Empty description={t('bench.registry.noMatch')} />
        ) : (
          <Table<SuiteRow>
            rowKey="id"
            loading={loading}
            columns={columns}
            dataSource={rows}
            tableLayout="fixed"
            sticky
            scroll={{ x: 980, y: REGISTRY_SCROLL_Y_FULL_HEIGHT }}
            pagination={{
              pageSize: REGISTRY_PAGE_SIZE,
              hideOnSinglePage: true,
              showSizeChanger: false,
            }}
            rowClassName={(s) => (MUTED.has(s.status) ? 'muted' : '')}
            onRow={(s) => ({
              onClick: () => navigate(`/benchmark/${s.id}`),
              style: { cursor: 'pointer' },
            })}
          />
        )}
      </Card>
    </div>
  );
}

export default RegistryPage;
