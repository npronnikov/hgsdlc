import { useCallback, useEffect, useState } from 'react';
import { Alert, Button, Card, Descriptions, Dropdown, Empty, Modal, Spin, Table } from 'antd';
import { DownOutlined, HolderOutlined } from '@ant-design/icons';
import { Link, useNavigate, useParams } from 'react-router-dom';
import { useTranslation } from 'react-i18next';
import { HeaderActionsPortal } from '@app/shell';
import { deleteBenchmark, deleteBenchmarkRun, getBenchmark, launchBenchmark, type BenchmarkDefinition, type BenchmarkRun } from '../api/benchmarkApi';
import { BenchmarkBadge } from './BenchmarkShared';
import './benchmark.css';

const canDeleteRun = (run: BenchmarkRun): boolean => ['COMPLETED', 'FAILED', 'CANCELLED', 'DRAFT'].includes(run.status);

export function BenchmarkDefinitionPage(): JSX.Element {
  const { benchmarkId } = useParams();
  const { t, i18n } = useTranslation();
  const navigate = useNavigate();
  const dateLocale = i18n.resolvedLanguage?.startsWith('ru') ? 'ru-RU' : 'en-US';
  const [benchmark, setBenchmark] = useState<BenchmarkDefinition | null>(null);
  const [loading, setLoading] = useState(true);
  const [busy, setBusy] = useState(false);
  const [deleteTarget, setDeleteTarget] = useState<BenchmarkRun | 'benchmark' | null>(null);
  const [error, setError] = useState<string | null>(null);

  const load = useCallback(async () => {
    if (!benchmarkId) return;
    try { setBenchmark(await getBenchmark(benchmarkId)); setError(null); }
    catch (cause) { setError(cause instanceof Error ? cause.message : t('benchRebuild.loadFailed')); }
    finally { setLoading(false); }
  }, [benchmarkId, t]);

  useEffect(() => { void load(); }, [load]);
  useEffect(() => {
    if (!benchmark?.runs.some((run) => run.status === 'RUNNING')) return;
    const timer = window.setInterval(() => void load(), 5000);
    return () => window.clearInterval(timer);
  }, [benchmark?.runs, load]);

  const launch = async (): Promise<void> => {
    if (!benchmark || busy) return;
    setBusy(true); setError(null);
    try {
      const run = await launchBenchmark(benchmark.id, benchmark.resourceVersion, benchmark.basket.resourceVersion);
      navigate(`/benchmark/runs/${run.id}`);
    } catch (cause) { setError(cause instanceof Error ? cause.message : t('benchRebuild.saveFailed')); }
    finally { setBusy(false); }
  };

  const remove = async (): Promise<void> => {
    if (!benchmark || !deleteTarget || busy) return;
    setBusy(true); setError(null);
    try {
      if (deleteTarget === 'benchmark') {
        await deleteBenchmark(benchmark.id);
        navigate('/benchmark');
      } else {
        await deleteBenchmarkRun(deleteTarget.id);
        setDeleteTarget(null);
        setBenchmark(await getBenchmark(benchmark.id));
      }
    } catch (cause) { setError(cause instanceof Error ? cause.message : t('benchRebuild.deleteFailed')); }
    finally { setBusy(false); }
  };

  if (loading && !benchmark) return <div className="bm-loading"><Spin /></div>;
  if (!benchmark) return <Alert type="error" showIcon message={error} action={<Button onClick={() => void load()}>{t('common.retry')}</Button>} />;

  return <div className="bm-page bm-viewport-page bm-definition-page">
    <HeaderActionsPortal>
      <Dropdown trigger={['click']} menu={{ items: [
        { key: 'launch', label: benchmark.runs.length ? t('benchRebuild.launchAgain') : t('benchRebuild.launch') },
        { key: 'edit', label: t('benchRebuild.editDraft') },
        { key: 'delete', label: t('benchRebuild.deleteBenchmark'), danger: true,
          disabled: benchmark.runs.some((run) => !canDeleteRun(run)) },
      ], onClick: ({ key }) => {
        if (key === 'launch') void launch();
        if (key === 'edit') navigate(`/benchmark/new?benchmarkId=${benchmark.id}`);
        if (key === 'delete') setDeleteTarget('benchmark');
      } }}>
        <Button className="bm-primary" type="primary" loading={busy} icon={<HolderOutlined aria-hidden="true" />}>
          {t('common.actions')} <DownOutlined aria-hidden="true" />
        </Button>
      </Dropdown>
    </HeaderActionsPortal>
    {error && <Alert type="error" showIcon message={error} closable onClose={() => setError(null)} />}
    <div className="bm-definition-grid">
      <Card title={`${t('benchRebuild.benchmarkSingular')} BM-${benchmark.id.slice(0, 8).toUpperCase()}`}>
        <Descriptions column={1} bordered size="small" items={[
          { key: 'project', label: t('benchRebuild.project'), children: benchmark.projectId },
          { key: 'reference', label: t('benchRebuild.referenceFlow'), children: benchmark.basket.referenceFlow },
          { key: 'challenger', label: t('benchRebuild.challengerFlow'), children: benchmark.config.challengerFlow },
          { key: 'basket', label: t('benchRebuild.basket'), children: benchmark.basket.cases.length },
          { key: 'gate', label: t('benchRebuild.gateMode'), children: <BenchmarkBadge value={benchmark.config.gateMode} /> },
          { key: 'judge', label: t('benchRebuild.finalJudge'), children: `${benchmark.config.judgeName} · ${benchmark.config.judgeModel}` },
          { key: 'skills', label: t('nav.skills'), children: benchmark.config.skills.join(', ') || '—' },
          { key: 'subagents', label: t('nav.subagents'), children: benchmark.config.subagents.join(', ') || '—' },
          { key: 'env', label: t('runLaunch.envVarsTitle'), children: benchmark.envKeys.join(', ') || '—' },
        ]} />
      </Card>
      <Card className="bm-table-card" title={t('benchRebuild.step.basket')}>
        <Table rowKey="id" dataSource={benchmark.basket.cases} pagination={{ pageSize: 10 }} scroll={{ x: 650 }} columns={[
          { title: t('benchRebuild.sourceRun'), key: 'source', render: (_, item) =>
            <Link to={`/run-console?runId=${item.sourceRunId}`}>{item.sourceRunId.slice(0, 8)}</Link> },
          { title: t('runLaunch.fieldFeatureRequest'), dataIndex: 'featureRequest', key: 'request' },
          { title: t('benchRebuild.health'), key: 'health', render: (_, item) => <BenchmarkBadge value={item.healthStatus} /> },
        ]} />
      </Card>
    </div>
    <Card className="bm-table-card bm-table-card--fill" title={t('benchRebuild.recentRuns')}>
      {benchmark.runs.length ? <Table<BenchmarkRun> rowKey="id" dataSource={benchmark.runs}
        columns={[
          { title: t('benchRebuild.run'), key: 'id', render: (_, run) =>
            <Link to={`/benchmark/runs/${run.id}`}>{`BM-${run.id.slice(0, 8).toUpperCase()}`}</Link> },
          { title: t('benchRebuild.createdAt'), key: 'created', render: (_, run) =>
            new Date(run.createdAt).toLocaleString(dateLocale) },
          { title: t('benchRebuild.configVersion'), dataIndex: 'benchmarkVersion', key: 'configVersion' },
          { title: t('benchRebuild.status'), key: 'status', render: (_, run) => <BenchmarkBadge value={run.status} /> },
          { title: t('benchRebuild.cases'), key: 'cases', render: (_, run) => run.cases.length },
          { title: t('common.actions'), key: 'actions', render: (_, run) => <Button danger size="small"
            disabled={!canDeleteRun(run)} title={!canDeleteRun(run) ? t('benchRebuild.deleteActiveHint') : undefined}
            onClick={() => setDeleteTarget(run)}>
            {t('benchRebuild.deleteRun')}
          </Button> },
        ]} pagination={{ pageSize: 10 }} scroll={{ x: 900, y: '100%' }} /> : <Empty description={t('benchRebuild.noBenchmarkRuns')} />}
    </Card>
    <Modal open={deleteTarget !== null} title={t(deleteTarget === 'benchmark' ? 'benchRebuild.deleteBenchmark' : 'benchRebuild.deleteRun')}
      okText={t(deleteTarget === 'benchmark' ? 'benchRebuild.deleteBenchmark' : 'benchRebuild.deleteRun')}
      okButtonProps={{ danger: true }} confirmLoading={busy} onOk={() => void remove()}
      onCancel={() => { if (!busy) setDeleteTarget(null); }}>
      <p>{deleteTarget === 'benchmark'
        ? t('benchRebuild.deleteBenchmarkConfirm', { count: benchmark.runs.length })
        : t('benchRebuild.deleteRunConfirm')}</p>
    </Modal>
  </div>;
}
