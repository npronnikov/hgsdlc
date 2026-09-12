/**
 * RegistryPage — реестр экспериментов /benchmark (макет §6): заголовок + подзаголовок,
 * фильтры проект/статус и кнопки — в панели хедера (HeaderActionsPortal, как на других
 * страницах); таблица 3 колонки (Статус 44px / Эксперимент 25% / Прогресс), легенда,
 * empty-state.
 */

import { useMemo, type ReactNode } from 'react';
import { useTranslation } from 'react-i18next';
import { Link, useNavigate } from 'react-router-dom';
import { Alert, Button, Card, Select, Table, Tooltip, message } from 'antd';
import type { ColumnsType } from 'antd/es/table';
import { HeaderActionsPortal } from '@app/shell';
import { formatDate } from '@shared/index';
import type { SuiteRow, SuiteStatus } from '../../model/types';
import { dateNoYear, scoreColor } from '../../model/derived';
import { useSuites } from '../../hooks/useSuites';
import { CandChips } from './CandChips';
import { SuiteStatusIcon } from './SuiteStatusIcon';
import { WorkBar } from './WorkBar';
import '../bench.css';

const MUTED: ReadonlySet<SuiteStatus> = new Set(['failed', 'cancelled']);

/** Легенда реестра: глифы кандидатов, цветовая лесенка баллов (живыми цветами), квадраты прогресса. */
function RegistryLegend(): JSX.Element {
  const { t } = useTranslation();
  return (
    <div className="legend-note">
      <div>
        <span className="lgly">● ■ ◆ ✦ ⬢</span> — {t('bench.registry.legendGlyphs')}
      </div>
      <div>
        {t('bench.registry.legendScore')}{' '}
        <b style={{ color: scoreColor(5) }}>4.8–5</b>
        {' · '}
        <b style={{ color: scoreColor(4.2) }}>4–4.8</b>
        {' · '}
        <b style={{ color: scoreColor(3.2) }}>3–4</b>
        {' · '}
        <b style={{ color: scoreColor(1) }}>0–3</b>
        {' · '}
        {t('bench.registry.legendFrac')}
      </div>
      <div>{t('bench.registry.legendSquare')}</div>
    </div>
  );
}

export function RegistryPage(): JSX.Element {
  const { t } = useTranslation();
  const navigate = useNavigate();
  const { suites, projects, loading, loadFailed, filters, applyFilters, reload } = useSuites();

  const projectOptions = useMemo(
    () => [
      { value: '', label: t('bench.registry.projectAll') },
      ...projects.map((p) => ({ value: p.id, label: p.name })),
    ],
    [projects, t],
  );

  const statusOptions = useMemo(
    () => [
      { value: '', label: t('bench.registry.statusAny') },
      { value: 'running', label: t('bench.suite.status.running') },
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

  return (
    <div className="bench-page bench-registry cards-page">
      <HeaderActionsPortal>
        <div className="page-header page-header-controls bench-header-controls">
          <Select
            value={filters.projectId ?? ''}
            onChange={(value: string) => applyFilters({ projectId: value || null })}
            options={projectOptions}
            style={{ minWidth: 170 }}
          />
          <Select
            value={filters.status ?? ''}
            onChange={(value: string) =>
              applyFilters({ status: value ? (value as SuiteStatus) : null })
            }
            options={statusOptions}
            style={{ minWidth: 140 }}
          />
          <Button loading={loading} onClick={() => void onRefresh()}>
            {t('bench.registry.refresh')}
          </Button>
          <Button type="primary" onClick={() => navigate('/benchmark/new')}>
            {t('bench.suite.newSuite')}
          </Button>
        </div>
      </HeaderActionsPortal>
      <Card>
        {loadFailed ? (
          <Alert type="error" showIcon message={t('bench.registry.loadFailed')} />
        ) : suites.length === 0 && !loading ? (
          <div className="empty">
            <div className="big">{t('bench.registry.empty')}</div>
            <Button type="primary" onClick={() => navigate('/benchmark/new')}>
              {t('bench.suite.newSuite')}
            </Button>
          </div>
        ) : (
          <>
            <Table<SuiteRow>
              rowKey="id"
              loading={loading}
              columns={columns}
              dataSource={suites}
              tableLayout="fixed"
              pagination={false}
              rowClassName={(s) => (MUTED.has(s.status) ? 'muted' : '')}
            />
            <RegistryLegend />
          </>
        )}
      </Card>
    </div>
  );
}

export default RegistryPage;
