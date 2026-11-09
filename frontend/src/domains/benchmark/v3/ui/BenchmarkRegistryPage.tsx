import { useCallback, useEffect, useMemo, useState } from 'react';
import { Alert, Button, Card, Empty, Select, Spin, Table } from 'antd';
import type { ColumnsType } from 'antd/es/table';
import { Link, useNavigate } from 'react-router-dom';
import { useTranslation } from 'react-i18next';
import { HeaderActionsPortal } from '@app/shell';
import { listProjects, type Project } from '@domains/project/projects/api/projectsApi';
import { listBenchmarkRuns, type BenchmarkRun } from '../api/benchmarkApi';
import { BenchmarkBadge } from './BenchmarkShared';
import './benchmark.css';

export function BenchmarkRegistryPage(): JSX.Element {
  const { t, i18n } = useTranslation();
  const dateLocale = i18n.resolvedLanguage?.startsWith('ru') ? 'ru-RU' : 'en-US';
  const navigate = useNavigate();
  const [projects, setProjects] = useState<Project[]>([]);
  const [runs, setRuns] = useState<BenchmarkRun[]>([]);
  const [projectId, setProjectId] = useState<string | undefined>();
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);

  const load = useCallback(async (silent = false) => {
    if (!silent) setLoading(true);
    setError(null);
    try {
      const available = await listProjects();
      setProjects(available);
      const fetched = await Promise.all(available.map((project) => listBenchmarkRuns(project.id)));
      setRuns(fetched.flat().sort((a, b) => b.createdAt.localeCompare(a.createdAt)));
    } catch (cause) {
      setError(cause instanceof Error ? cause.message : t('benchRebuild.loadFailed'));
    } finally {
      if (!silent) setLoading(false);
    }
  }, [t]);

  useEffect(() => { void load(); }, [load]);
  useEffect(() => {
    if (!runs.some((run) => run.status === 'RUNNING')) return;
    const timer = window.setInterval(() => void load(true), 5000);
    return () => window.clearInterval(timer);
  }, [runs, load]);

  const filtered = useMemo(() => projectId ? runs.filter((run) => run.projectId === projectId) : runs, [runs, projectId]);
  const complete = filtered.filter((run) => run.status === 'COMPLETED').length;
  const waiting = filtered.filter((run) => run.cases.some((item) => item.status === 'ASSISTANCE_REQUIRED')).length;
  const latestCheck = filtered.flatMap((run) => run.cases).map((item) => item.healthCheckedAt)
    .filter((item): item is string => Boolean(item)).sort().at(-1);

  const columns: ColumnsType<BenchmarkRun> = [
    {
      title: t('benchRebuild.run'), dataIndex: 'id', key: 'id', width: 235,
      render: (value: string, run) => <div><Link to={`/benchmark/${run.id}`}><strong>{`BM-${value.slice(0, 8).toUpperCase()}`}</strong></Link>
        <small>{new Date(run.createdAt).toLocaleString(dateLocale)}</small></div>,
    },
    {
      title: t('benchRebuild.referenceChallenger'), key: 'flows',
      render: (_, run) => <span className="bm-code">{run.referenceFlow}<br />→ {run.challengerFlow}</span>,
    },
    { title: t('benchRebuild.basket'), key: 'basket', render: (_, run) => run.basketId?.slice(0, 8) || '—' },
    {
      title: t('benchRebuild.modeGates'), key: 'mode',
      render: (_, run) => <><BenchmarkBadge value={run.comparisonMode} /><BenchmarkBadge value={run.gateMode} /></>,
    },
    { title: t('benchRebuild.cases'), key: 'cases', width: 90, render: (_, run) => run.cases.length },
    { title: t('benchRebuild.status'), key: 'status', width: 190, render: (_, run) => <BenchmarkBadge value={run.status} /> },
  ];

  return <div className="bm-page">
    <HeaderActionsPortal>
      <Button className="bm-primary" type="primary" onClick={() => navigate('/benchmark/new')}>
        {t('benchRebuild.newRun')}
      </Button>
    </HeaderActionsPortal>
    {error && <Alert type="error" showIcon message={error} action={<Button onClick={() => void load()}>{t('common.retry')}</Button>} />}
    <div className="bm-stats">
      <Card><strong>{filtered.length}</strong><span>{t('benchRebuild.runsCount')}</span><p>{complete} {t('benchRebuild.completed')} · {waiting} {t('benchRebuild.waitingHuman')}</p></Card>
      <Card><strong>{filtered.reduce((sum, run) => sum + run.cases.length, 0)}</strong><span>{t('benchRebuild.casesCount')}</span><p>{t('benchRebuild.fromProduction')}</p></Card>
      <Card><strong>{latestCheck ? new Date(latestCheck).toLocaleTimeString(dateLocale, { hour: '2-digit', minute: '2-digit' }) : '—'}</strong>
        <span>{t('benchRebuild.lastHealth')}</span><p>{t('benchRebuild.healthScope')}</p></Card>
    </div>
    <Card className="bm-table-card" title={t('benchRebuild.recentRuns')} extra={<Select allowClear placeholder={t('benchRebuild.allProjects')}
      style={{ width: 220 }} value={projectId} onChange={setProjectId} options={projects.map((project) => ({ value: project.id, label: project.name }))} />}>
      {loading ? <div className="bm-loading"><Spin /></div> : filtered.length ?
        <Table rowKey="id" dataSource={filtered} columns={columns} pagination={{ pageSize: 10 }} scroll={{ x: 950 }}
          onRow={(run) => ({ onClick: () => navigate(`/benchmark/${run.id}`), className: 'bm-click-row' })} /> :
        <Empty description={t('benchRebuild.noRuns')} />}
    </Card>
  </div>;
}
