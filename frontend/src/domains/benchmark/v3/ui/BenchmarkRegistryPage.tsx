import { useCallback, useEffect, useMemo, useState } from 'react';
import { Alert, Button, Card, Empty, Select, Spin, Table, Typography } from 'antd';
import { CheckCircleOutlined, ClockCircleOutlined, ExperimentOutlined } from '@ant-design/icons';
import type { ColumnsType } from 'antd/es/table';
import { Link, useNavigate } from 'react-router-dom';
import { useTranslation } from 'react-i18next';
import { HeaderActionsPortal } from '@app/shell';
import { listProjects, type Project } from '@domains/project/projects/api/projectsApi';
import { listBenchmarks, type BenchmarkDefinition } from '../api/benchmarkApi';
import { BenchmarkBadge } from './BenchmarkShared';
import './benchmark.css';

export function BenchmarkRegistryPage(): JSX.Element {
  const { t, i18n } = useTranslation();
  const dateLocale = i18n.resolvedLanguage?.startsWith('ru') ? 'ru-RU' : 'en-US';
  const navigate = useNavigate();
  const [projects, setProjects] = useState<Project[]>([]);
  const [benchmarks, setBenchmarks] = useState<BenchmarkDefinition[]>([]);
  const [projectId, setProjectId] = useState<string | undefined>();
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);

  const load = useCallback(async (silent = false) => {
    if (!silent) setLoading(true);
    setError(null);
    try {
      const available = await listProjects();
      setProjects(available);
      const fetched = await Promise.all(available.map((project) => listBenchmarks(project.id)));
      setBenchmarks(fetched.flat().sort((a, b) => b.updatedAt.localeCompare(a.updatedAt)));
    } catch (cause) {
      setError(cause instanceof Error ? cause.message : t('benchRebuild.loadFailed'));
    } finally {
      if (!silent) setLoading(false);
    }
  }, [t]);

  useEffect(() => { void load(); }, [load]);
  useEffect(() => {
    if (!benchmarks.some((benchmark) => benchmark.runs.some((run) => run.status === 'RUNNING'))) return;
    const timer = window.setInterval(() => void load(true), 5000);
    return () => window.clearInterval(timer);
  }, [benchmarks, load]);

  const filtered = useMemo(() => projectId ? benchmarks.filter((item) => item.projectId === projectId) : benchmarks, [benchmarks, projectId]);
  const allRuns = filtered.flatMap((benchmark) => benchmark.runs);
  const complete = allRuns.filter((run) => run.status === 'COMPLETED').length;
  const waiting = allRuns.filter((run) => run.cases.some((item) => item.status === 'ASSISTANCE_REQUIRED')).length;
  const latestCheck = allRuns.flatMap((run) => run.cases).map((item) => item.healthCheckedAt)
    .filter((item): item is string => Boolean(item)).sort().at(-1);

  const columns: ColumnsType<BenchmarkDefinition> = [
    {
      title: t('benchRebuild.run'), dataIndex: 'id', key: 'id', width: 235,
      render: (value: string, benchmark) => <div><Link to={`/benchmark/${benchmark.id}`}><strong>{`BM-${value.slice(0, 8).toUpperCase()}`}</strong></Link>
        <small>{new Date(benchmark.updatedAt).toLocaleString(dateLocale)}</small></div>,
    },
    {
      title: t('benchRebuild.referenceChallenger'), key: 'flows',
      render: (_, benchmark) => <span className="bm-code">{benchmark.basket.referenceFlow}<br />→ {benchmark.config.challengerFlow}</span>,
    },
    { title: t('benchRebuild.basket'), key: 'basket', render: (_, benchmark) => benchmark.basket.cases.length },
    {
      title: t('benchRebuild.modeGates'), key: 'mode',
      render: (_, benchmark) => <BenchmarkBadge value={benchmark.config.gateMode} />,
    },
    { title: t('benchRebuild.runsCount'), key: 'runs', width: 110, render: (_, benchmark) => benchmark.runs.length },
    { title: t('benchRebuild.lastRun'), key: 'status', width: 190, render: (_, benchmark) =>
      benchmark.runs[0] ? <BenchmarkBadge value={benchmark.runs[0].status} /> : t('benchRebuild.noBenchmarkRuns') },
  ];

  return <div className="bm-page bm-viewport-page">
    <HeaderActionsPortal>
      <Button className="bm-primary" type="primary" onClick={() => navigate('/benchmark/new')}>
        {t('benchRebuild.newRun')}
      </Button>
    </HeaderActionsPortal>
    {error && <Alert type="error" showIcon message={error} action={<Button onClick={() => void load()}>{t('common.retry')}</Button>} />}
    <div className="bm-stats">
      <Card className="metric-card overview-metric-card" hoverable size="small" loading={loading}>
        <div className="overview-metric-head"><Typography.Text type="secondary" className="card-label">{t('benchRebuild.title')}</Typography.Text>
          <span className="overview-metric-icon"><ExperimentOutlined /></span></div>
        <div className="metric-value">{filtered.length}</div>
        <Typography.Text type="secondary">{allRuns.length} {t('benchRebuild.runsCount')} · {complete} {t('benchRebuild.completed')}</Typography.Text>
      </Card>
      <Card className="metric-card overview-metric-card" hoverable size="small" loading={loading}>
        <div className="overview-metric-head"><Typography.Text type="secondary" className="card-label">{t('benchRebuild.casesCount')}</Typography.Text>
          <span className="overview-metric-icon"><CheckCircleOutlined /></span></div>
        <div className="metric-value">{allRuns.reduce((sum, run) => sum + run.cases.length, 0)}</div>
        <Typography.Text type="secondary">{waiting} {t('benchRebuild.waitingHuman')}</Typography.Text>
      </Card>
      <Card className="metric-card overview-metric-card" hoverable size="small" loading={loading}>
        <div className="overview-metric-head"><Typography.Text type="secondary" className="card-label">{t('benchRebuild.lastHealth')}</Typography.Text>
          <span className="overview-metric-icon"><ClockCircleOutlined /></span></div>
        <div className="metric-value">{latestCheck ? new Date(latestCheck).toLocaleTimeString(dateLocale, { hour: '2-digit', minute: '2-digit' }) : '—'}</div>
        <Typography.Text type="secondary">{t('benchRebuild.healthScope')}</Typography.Text>
      </Card>
    </div>
    <Card className="bm-table-card bm-table-card--fill" title={t('benchRebuild.title')} extra={<Select allowClear placeholder={t('benchRebuild.allProjects')}
      style={{ width: 220 }} value={projectId} onChange={setProjectId} options={projects.map((project) => ({ value: project.id, label: project.name }))} />}>
      {loading ? <div className="bm-loading"><Spin /></div> : filtered.length ?
        <Table rowKey="id" dataSource={filtered} columns={columns} pagination={{ pageSize: 10 }} scroll={{ x: 950, y: '100%' }}
          onRow={(benchmark) => ({ onClick: () => navigate(`/benchmark/${benchmark.id}`), className: 'bm-click-row' })} /> :
        <Empty description={t('benchRebuild.noRuns')} />}
    </Card>
  </div>;
}
