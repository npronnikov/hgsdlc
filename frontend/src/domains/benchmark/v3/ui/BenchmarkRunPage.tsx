import { useCallback, useEffect, useMemo, useState } from 'react';
import { Alert, Button, Card, Collapse, Descriptions, Dropdown, Empty, Input, Modal, Select, Spin, Table, Tabs, Typography } from 'antd';
import { DownOutlined, HolderOutlined } from '@ant-design/icons';
import type { ColumnsType } from 'antd/es/table';
import { Link, useNavigate, useParams } from 'react-router-dom';
import { useTranslation } from 'react-i18next';
import { HeaderActionsPortal } from '@app/shell';
import { deleteBenchmarkRun, getBenchmarkReport, recordDecision, type BenchmarkCase, type Decision, type Report } from '../api/benchmarkApi';
import { BenchmarkBadge, BenchmarkLabel } from './BenchmarkShared';
import { getBenchmarkRecommendation } from '../model/benchmarkRecommendation';
import './benchmark.css';

const stageKeys = ['flows', 'basket', 'gates', 'judge', 'review', 'results'] as const;
const canDeleteRun = (status: string): boolean => ['COMPLETED', 'FAILED', 'CANCELLED', 'DRAFT'].includes(status);

function value(number: number | null): string { return number == null ? '—' : Number.isInteger(number) ? String(number) : number.toFixed(1); }

export function BenchmarkRunPage(): JSX.Element {
  const { runId: id } = useParams();
  const navigate = useNavigate();
  const { t, i18n } = useTranslation();
  const dateLocale = i18n.resolvedLanguage?.startsWith('ru') ? 'ru-RU' : 'en-US';
  const [report, setReport] = useState<Report | null>(null);
  const [tab, setTab] = useState('overall');
  const [stage, setStage] = useState<(typeof stageKeys)[number]>('results');
  const [decisionOpen, setDecisionOpen] = useState(false);
  const [deleteOpen, setDeleteOpen] = useState(false);
  const [decision, setDecision] = useState<Decision['decision']>('ACCEPT');
  const [comment, setComment] = useState('');
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);

  const load = useCallback(async () => {
    if (!id) return;
    try { setReport(await getBenchmarkReport(id)); setError(null); }
    catch (cause) { setError(cause instanceof Error ? cause.message : t('benchRebuild.loadFailed')); }
  }, [id, t]);

  useEffect(() => { void load(); }, [load]);
  useEffect(() => {
    if (report?.run.status !== 'RUNNING' && !(report?.run.status === 'COMPLETED' && !report.summary)) return;
    const timer = window.setInterval(() => void load(), 5000);
    return () => window.clearInterval(timer);
  }, [report?.run.status, report?.summary, load]);

  const act = async (operation: () => Promise<unknown>): Promise<void> => {
    setBusy(true); setError(null);
    try { await operation(); await load(); }
    catch (cause) { setError(cause instanceof Error ? cause.message : t('benchRebuild.saveFailed')); }
    finally { setBusy(false); }
  };

  const saveDecision = (): void => {
    if (!id || !report?.recommendation) return;
    void act(async () => { await recordDecision(id, report.recommendation!.id, decision, comment); setDecisionOpen(false); setComment(''); });
  };

  const remove = async (): Promise<void> => {
    if (!id || !report || busy) return;
    setBusy(true); setError(null);
    try {
      await deleteBenchmarkRun(id);
      setDeleteOpen(false);
      navigate(`/benchmark/${report.run.benchmarkId}`);
    } catch (cause) { setError(cause instanceof Error ? cause.message : t('benchRebuild.deleteFailed')); }
    finally { setBusy(false); }
  };

  const cases = report?.run.cases || [];
  const evaluated = cases.filter((item) => item.status === 'EVALUATED').length;
  const latestEvaluations = useMemo(() => {
    const map = new Map<string, Report['evaluations'][number]>();
    for (const item of report?.evaluations || []) map.set(item.caseId, item);
    return map;
  }, [report?.evaluations]);

  const columns: ColumnsType<BenchmarkCase> = [
    { title: '#', dataIndex: 'ordinal', key: 'ordinal', width: 65 },
    { title: t('benchRebuild.case'), key: 'case', render: (_, item) => <Link to={`/benchmark/runs/${id}/cases/${item.id}`}>
      {item.sourceRunUuid.slice(0, 8)}</Link> },
    { title: t('benchRebuild.candidate'), key: 'candidate', render: (_, item) => item.candidateRunUuid
      ? item.candidateRunAvailable
        ? <Link to={`/run-console?runId=${item.candidateRunUuid}`}>{item.candidateRunUuid.slice(0, 8)}</Link>
        : `${item.candidateRunUuid.slice(0, 8)} · ${t('benchRebuild.unavailable')}` : '—' },
    { title: t('benchRebuild.candidateStatus'), key: 'candidateStatus', render: (_, item) => <BenchmarkBadge value={item.candidateStatus} /> },
    { title: t('benchRebuild.currentNode'), key: 'candidateNodeId', render: (_, item) => item.candidateNodeId || '—' },
    { title: t('benchRebuild.finalJudge'), key: 'judgeStatus', render: (_, item) => <BenchmarkBadge value={item.judgeStatus} /> },
    { title: t('benchRebuild.status'), key: 'status', render: (_, item) => <BenchmarkBadge value={item.status} /> },
    { title: t('benchRebuild.error'), key: 'error', render: (_, item) => item.errorMessage
      ? <Typography.Text type="danger">{item.errorMessage}</Typography.Text> : '—' },
    { title: t('benchRebuild.verdict'), key: 'verdict', render: (_, item) => {
      const evaluation = latestEvaluations.get(item.id);
      return evaluation?.status === 'VALID' ? <BenchmarkLabel value={evaluation.challenger?.verdict} /> : '—';
    } },
  ];

  if (!report && !error) return <div className="bm-loading"><Spin /></div>;
  if (!report) return <Alert type="error" showIcon message={error} action={<Button onClick={() => void load()}>{t('common.retry')}</Button>} />;

  const run = report.run;
  const summary = report.summary;
  const guidance = getBenchmarkRecommendation(report);
  const canRecordDecision = Boolean(report.recommendation && guidance.flow
    && report.recommendation.flow === guidance.flow);
  const aliases = run.repositoryAliases || [];
  const envKeys = run.envKeys || [];
  const gateBindings = Object.entries(run.externalGateBindings || {});
  const date = (instant: string | null): string => instant ? new Date(instant).toLocaleString(dateLocale) : '—';
  return <div className="bm-page bm-run-page">
    <HeaderActionsPortal>
      <Dropdown trigger={['click']} menu={{ items: [
        ...(canRecordDecision ? [{ key: 'decision', label: t('benchRebuild.userDecision') }] : []),
        { key: 'refresh', label: t('benchRebuild.refresh') },
        { key: 'delete', label: t('benchRebuild.deleteRun'), danger: true, disabled: !canDeleteRun(run.status) },
      ], onClick: ({ key }) => {
        if (key === 'decision') setDecisionOpen(true);
        if (key === 'refresh') void load();
        if (key === 'delete') setDeleteOpen(true);
      } }}>
        <Button className="bm-primary" type="primary" icon={<HolderOutlined aria-hidden="true" />}>
          {t('common.actions')} <DownOutlined aria-hidden="true" />
        </Button>
      </Dropdown>
    </HeaderActionsPortal>
    {error && <Alert type="error" showIcon message={error} closable onClose={() => setError(null)} />}
    <div className="bm-layout">
      <Card className="bm-sidebar" title={t('benchRebuild.steps')}>
        {stageKeys.map((name, index) => <button type="button" key={name} className={stage === name ? 'active' : ''}
          aria-current={stage === name ? 'step' : undefined} onClick={() => setStage(name)}>
          <b>{index + 1}</b><span>{t(`benchRebuild.step.${name}`)}</span></button>)}
      </Card>
      <div className="bm-run-content">
        {stage === 'flows' ? <Card title={t('benchRebuild.step.flows')}>
          <Descriptions column={1} bordered size="small" items={[
            { key: 'project', label: t('benchRebuild.project'), children: run.projectId },
            { key: 'reference', label: t('benchRebuild.referenceFlow'), children: run.referenceFlow },
            { key: 'challenger', label: t('benchRebuild.challengerFlow'), children: run.challengerFlow },
            { key: 'comparison', label: t('benchRebuild.comparison'), children: <BenchmarkBadge value={run.comparisonMode} /> },
            { key: 'aliases', label: t('benchRebuild.aliases'), children: aliases.length ? aliases.join(', ') : '—' },
            { key: 'env', label: t('runLaunch.envVarsTitle'), children: envKeys.length
              ? <>{envKeys.map((key) => <code key={key} className="bm-inline-code">{`env.${key}`}</code>)}
                <Typography.Text type="secondary">{t('benchRebuild.envValuesHidden')}</Typography.Text></> : '—' },
          ]} />
        </Card> : stage === 'basket' ? <Card className="bm-table-card" title={t('benchRebuild.step.basket')}
          extra={<Typography.Text type="secondary">{run.basketId || '—'}</Typography.Text>}>
          <Table rowKey="id" dataSource={cases} pagination={{ pageSize: 10 }} scroll={{ x: 900 }} columns={[
            { title: '#', dataIndex: 'ordinal', key: 'ordinal', width: 65 },
            { title: t('benchRebuild.sourceRun'), key: 'source', render: (_, item: BenchmarkCase) => item.sourceRunAvailable
              ? <Link to={`/run-console?runId=${item.sourceRunUuid}`}>{item.sourceRunUuid.slice(0, 8)}</Link>
              : item.sourceRunUuid.slice(0, 8) },
            { title: t('runLaunch.fieldFeatureRequest'), dataIndex: 'featureRequest', key: 'featureRequest' },
            { title: t('benchRebuild.health'), key: 'health', render: (_, item: BenchmarkCase) =>
              <BenchmarkBadge value={item.availabilityStatus} /> },
            { title: t('benchRebuild.lastHealth'), key: 'checked', render: (_, item: BenchmarkCase) => date(item.healthCheckedAt) },
          ]} />
        </Card> : stage === 'gates' ? <>
          <Card title={t('benchRebuild.step.gates')}>
            <Descriptions column={1} bordered size="small" items={[
              { key: 'mode', label: t('benchRebuild.gateMode'), children: <BenchmarkBadge value={run.gateMode} /> },
              { key: 'behavior', label: t('benchRebuild.gateBehavior'),
                children: t(`benchRebuild.gate.${run.gateMode}.description`) },
              { key: 'adapters', label: t('runLaunch.externalGatesTitle'), children: gateBindings.length
                ? gateBindings.map(([node, adapter]) => <p key={node} className="bm-setting-row"><code>{node}</code> → <code>{adapter}</code></p>)
                : t('benchRebuild.noExplicitAdapter') },
            ]} />
          </Card>
          {cases.some((item) => item.status === 'ASSISTANCE_REQUIRED' || item.candidateStatus === 'WAITING_GATE') &&
            <Card className="bm-table-card" title={t('benchRebuild.waitingHuman')}>
              <Table rowKey="id" dataSource={cases.filter((item) => item.status === 'ASSISTANCE_REQUIRED'
                || item.candidateStatus === 'WAITING_GATE')} pagination={false} columns={columns.filter((column) =>
                ['ordinal', 'candidate', 'candidateStatus', 'status'].includes(String(column.key)))} />
            </Card>}
        </> : stage === 'judge' ? <Card title={t('benchRebuild.step.judge')}>
          {report.judge ? <>
            <Descriptions column={1} bordered size="small" items={[
              { key: 'name', label: t('benchRebuild.judgeName'), children: report.judge.name },
              { key: 'model', label: t('benchRebuild.judgeModel'), children: report.judge.model },
              { key: 'skills', label: t('nav.skills'), children: report.judge.skills?.join(', ') || '—' },
              { key: 'subagents', label: t('nav.subagents'), children: report.judge.subagents?.join(', ') || '—' },
              { key: 'additional', label: t('benchRebuild.additionalJudgeInstruction'),
                children: report.judge.additionalInstruction || '—' },
              { key: 'additionalSchema', label: t('benchRebuild.additionalJudgeSchema'),
                children: report.judge.additionalSchemaJson
                  ? <pre className="bm-readonly-text">{report.judge.additionalSchemaJson}</pre> : '—' },
            ]} />
            <Collapse className="bm-readonly-sections" items={[
              { key: 'instruction', label: t('benchRebuild.judgeInstruction'),
                children: <pre className="bm-readonly-text">{report.judge.instruction}</pre> },
              { key: 'schema', label: t('benchRebuild.jsonSchema'),
                children: <pre className="bm-readonly-text">{report.judge.schemaJson}</pre> },
            ]} />
          </> : <Empty description={t('benchRebuild.noScoresYet')} />}
        </Card> : stage === 'review' ? <Card title={t('benchRebuild.step.review')}>
          <Descriptions column={1} bordered size="small" items={[
            { key: 'id', label: t('benchRebuild.run'), children: run.id },
            { key: 'status', label: t('benchRebuild.status'), children: <BenchmarkBadge value={run.status} /> },
            { key: 'flows', label: t('benchRebuild.referenceChallenger'),
              children: <>{run.referenceFlow} → {run.challengerFlow}</> },
            { key: 'mode', label: t('benchRebuild.modeGates'),
              children: <><BenchmarkBadge value={run.comparisonMode} /><BenchmarkBadge value={run.gateMode} /></> },
            { key: 'basket', label: t('benchRebuild.basket'), children: run.basketId || '—' },
            { key: 'cases', label: t('benchRebuild.cases'), children: cases.length },
            { key: 'aliases', label: t('benchRebuild.aliases'), children: aliases.join(', ') || '—' },
            { key: 'env', label: t('runLaunch.envVarsTitle'), children: envKeys.join(', ') || '—' },
            { key: 'adapters', label: t('runLaunch.externalGatesTitle'), children: gateBindings.length
              ? gateBindings.map(([node, adapter]) => `${node}: ${adapter}`).join(', ')
              : t('benchRebuild.noExplicitAdapter') },
            { key: 'judge', label: t('benchRebuild.finalJudge'),
              children: report.judge ? `${report.judge.name} · ${report.judge.model}` : '—' },
            { key: 'created', label: t('benchRebuild.createdAt'), children: date(run.createdAt) },
            { key: 'started', label: t('benchRebuild.startedAt'), children: date(run.startedAt) },
            { key: 'finished', label: t('benchRebuild.finishedAt'), children: date(run.finishedAt) },
            { key: 'hash', label: t('benchRebuild.configHash'), children: <code>{run.configHash || '—'}</code> },
          ]} />
        </Card> : <>
        <div className="bm-stats bm-run-stats">
          <Card className="metric-card overview-metric-card" size="small">
            <Typography.Text type="secondary" className="card-label">{t('benchRebuild.casesCompleted')}</Typography.Text>
            <div className="metric-value">{evaluated} / {cases.length}</div>
            <Typography.Text type="secondary"><BenchmarkLabel value={run.status} /></Typography.Text>
          </Card>
          <Card className="metric-card overview-metric-card" size="small">
            <Typography.Text type="secondary" className="card-label">{t('benchRebuild.gateMode')}</Typography.Text>
            <div className="metric-value"><BenchmarkLabel value={run.gateMode} /></div>
            <Typography.Text type="secondary">{cases.some((item) => item.status === 'ASSISTANCE_REQUIRED')
              ? t('benchRebuild.waitingHuman') : t('benchRebuild.runProgress')}</Typography.Text>
          </Card>
          <Card className="metric-card overview-metric-card" size="small">
            <Typography.Text type="secondary" className="card-label">{t('benchRebuild.evaluation')}</Typography.Text>
            <div className="metric-value">{t('benchRebuild.finalJudge')}</div>
            <Typography.Text type="secondary">{report.judge?.model || '—'}</Typography.Text>
          </Card>
        </div>
        {cases.some((item) => item.status === 'ASSISTANCE_REQUIRED') && <Alert type="warning" showIcon
          message={t('benchRebuild.assistanceRequired')}
          description={t('benchRebuild.assistanceHint')} />}
        {summary && cases.some((item) => item.status === 'JUDGING') && <Alert type="info" showIcon
          message={t('benchRebuild.previousComparison')} />}
        {run.status !== 'DRAFT' && <Card className="bm-table-card" title={t('benchRebuild.candidateRuns')}>
          <Table rowKey="id" dataSource={cases} pagination={{ pageSize: 10 }} scroll={{ x: 1100 }}
            columns={columns.filter((column) => column.key !== 'verdict')} />
        </Card>}
        <Card className="bm-table-card bm-results-card">
          <Tabs activeKey={tab} onChange={setTab} items={[
            { key: 'overall', label: t('benchRebuild.overall') },
            { key: 'cases', label: t('benchRebuild.byCase') },
          ]} />
          {tab === 'overall' ? summary ? <>
            <div className={`bm-recommendation bm-recommendation--${guidance.tone}`}>
              <small>{t('benchRebuild.systemRecommendation')}</small>
              <h2>{t(`benchRebuild.recommendation.${guidance.kind}.title`)}</h2>
              <p>{t(`benchRebuild.recommendation.${guidance.kind}.reason`, {
                reference: run.referenceFlow, challenger: run.challengerFlow,
                challengerFails: summary.challenger.fail,
                comparable: summary.comparable_cases, total: summary.total_cases,
              })}</p>
              <span>{summary.comparable_cases} / {summary.total_cases} {t('benchRebuild.comparableCases')}</span>
            </div>
            <Card className="bm-inner-card" title={t('benchRebuild.overallByFlow')}>
              <Table pagination={false} rowKey="role" scroll={{ x: 850 }} dataSource={[
                { flow: run.referenceFlow, role: t('benchRebuild.reference'), isReference: true as const, ...summary.reference },
                { flow: run.challengerFlow, role: t('benchRebuild.challenger'), isReference: false as const, ...summary.challenger },
              ]} columns={[
                { title: t('benchRebuild.flow'), dataIndex: 'flow', key: 'flow', render: (text: string, row) => <><strong>{text}</strong><small>{row.role}</small></> },
                { title: t('benchRebuild.completeness'), dataIndex: 'completeness', key: 'completeness', render: value },
                { title: t('benchRebuild.correctness'), dataIndex: 'correctness', key: 'correctness', render: value },
                { title: t('benchRebuild.testCoverage'), dataIndex: 'test_coverage', key: 'test_coverage', render: value },
                { title: t('benchRebuild.criticalVulnerabilities'), dataIndex: 'critical_vulnerabilities', key: 'critical_vulnerabilities', render: value },
                { title: t('benchRebuild.criticalErrors'), dataIndex: 'critical_errors', key: 'critical_errors', render: value },
                { title: t('benchRebuild.verdict'), key: 'verdict', render: (_, row) => row.isReference
                  ? t('benchRebuild.acceptedBaseline')
                  : t('benchRebuild.verdictCount', { pass: row.pass, fail: row.fail }) },
              ]} />
              <p className="bm-muted">{t('benchRebuild.metricExplanation')}</p>
              <p className="bm-muted">{t('benchRebuild.coverage')}: {(summary.coverage * 100).toFixed(0)}%</p>
            </Card>
            {report.decisions.length > 0 && <Card className="bm-inner-card" title={t('benchRebuild.decisionHistory')}>
              {report.decisions.map((item) => <p key={item.id}><BenchmarkBadge value={item.decision} /> {item.actor} · {new Date(item.at).toLocaleString(dateLocale)} {item.comment}</p>)}
            </Card>}
          </> : <Empty description={t('benchRebuild.noScoresYet')} /> : <Table rowKey="id" dataSource={cases}
            columns={columns} pagination={{ pageSize: 10 }} scroll={{ x: 900 }} />}
        </Card>
        </>}
      </div>
    </div>
    <Modal title={t('benchRebuild.userDecision')} open={decisionOpen} onCancel={() => setDecisionOpen(false)}
      onOk={saveDecision} confirmLoading={busy} okText={t('benchRebuild.saveDecision')}>
      <Select value={decision} style={{ width: '100%', marginBottom: 16 }} onChange={setDecision}
        options={(['ACCEPT', 'REJECT', 'DEFER'] as const).map((value) => ({ value, label: t(`benchRebuild.decision.${value}`) }))} />
      <Input.TextArea rows={4} value={comment} onChange={(event) => setComment(event.target.value)}
        placeholder={t('benchRebuild.decisionComment')} />
    </Modal>
    <Modal title={t('benchRebuild.deleteRun')} open={deleteOpen} onCancel={() => { if (!busy) setDeleteOpen(false); }}
      okText={t('benchRebuild.deleteRun')} okButtonProps={{ danger: true }} confirmLoading={busy}
      onOk={() => void remove()}>
      <p>{t('benchRebuild.deleteRunConfirm')}</p>
    </Modal>
  </div>;
}
