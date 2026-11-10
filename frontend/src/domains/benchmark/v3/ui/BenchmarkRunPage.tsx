import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { Alert, Button, Card, Collapse, Descriptions, Drawer, Empty, Input, Modal, Select, Space, Spin, Table, Tabs, Typography } from 'antd';
import type { ColumnsType } from 'antd/es/table';
import { Link, useNavigate, useParams } from 'react-router-dom';
import { useTranslation } from 'react-i18next';
import { HeaderActionsPortal } from '@app/shell';
import {
  cancelBenchmarkCase, getBenchmarkCase, getBenchmarkReport, getJudgeLog, recordDecision, retryFinalJudge,
  type BenchmarkCase, type CaseDetail, type Decision, type Report,
} from '../api/benchmarkApi';
import { BenchmarkBadge, BenchmarkLabel } from './BenchmarkShared';
import './benchmark.css';

const stageKeys = ['flows', 'basket', 'gates', 'judge', 'review', 'results'] as const;

function value(number: number | null): string { return number == null ? '—' : Number.isInteger(number) ? String(number) : number.toFixed(1); }

function readableJudgeLog(raw: string): string {
  let output = '';
  for (const line of raw.split('\n').slice(0, -1)) {
    if (!line) continue;
    try {
      const event = JSON.parse(line) as { type?: string; data?: unknown };
      const data = event.data;
      if (event.type === 'agent_message_chunk' || event.type === 'agent_thought_chunk') {
        output += typeof data === 'string' ? data : '';
      } else if (event.type === 'tool_call' && data && typeof data === 'object') {
        const tool = data as { title?: string; kind?: string; status?: string };
        output += `\n[tool] ${tool.title || tool.kind || ''}${tool.status ? ` — ${tool.status}` : ''}\n`;
      } else if (event.type === 'tool_call_update' && data && typeof data === 'object') {
        const tool = data as { tool_call_id?: string; status?: string };
        output += `\n[tool] ${tool.tool_call_id || ''}${tool.status ? ` — ${tool.status}` : ''}\n`;
      } else if (event.type === 'done' || event.type === 'error') {
        output += `\n[${event.type}] ${typeof data === 'string' ? data : ''}\n`;
      }
    } catch { output += `${line}\n`; }
  }
  return output.trim();
}

function JudgeAttemptLog({ runId, caseId, evaluationId, running }: {
  runId: string; caseId: string; evaluationId: string; running: boolean;
}): JSX.Element {
  const { t } = useTranslation();
  const [stdout, setStdout] = useState('');
  const [stderr, setStderr] = useState('');
  const [error, setError] = useState<string | null>(null);
  const offsets = useRef({ stdout: 0, stderr: 0 });

  useEffect(() => {
    let active = true;
    let loading = false;
    const load = async (): Promise<void> => {
      if (loading) return;
      loading = true;
      let hasMore = false;
      try {
        await Promise.all((['stdout', 'stderr'] as const).map(async (source) => {
          for (let page = 0; page < 8 && active; page++) {
            const chunk = await getJudgeLog(runId, caseId, evaluationId, source, offsets.current[source]);
            if (!active) return;
            if (chunk.offset < offsets.current[source]) {
              offsets.current[source] = 0;
              if (source === 'stdout') setStdout(''); else setStderr('');
              continue;
            }
            offsets.current[source] = chunk.offset;
            if (chunk.content) {
              if (source === 'stdout') setStdout((previous) => previous + chunk.content);
              else setStderr((previous) => previous + chunk.content);
            }
            if (chunk.offset >= chunk.size || !chunk.content) break;
            if (page === 7) hasMore = true;
          }
        }));
        if (active) setError(null);
      } catch (cause) {
        if (active) setError(cause instanceof Error ? cause.message : t('benchRebuild.judgeLogFailed'));
      } finally {
        loading = false;
        if (active && hasMore) window.setTimeout(() => void load(), 500);
      }
    };
    void load();
    const timer = running ? window.setInterval(() => void load(), 3000) : undefined;
    return () => { active = false; if (timer) window.clearInterval(timer); };
  }, [runId, caseId, evaluationId, running, t]);

  return <div>
    {error && <Alert type="error" showIcon message={error} />}
    <Tabs size="small" items={[
      { key: 'stdout', label: t('benchRebuild.judgeLog'), children: <pre className="bm-json bm-judge-log">{readableJudgeLog(stdout)
        || t(running ? 'benchRebuild.judgeLogWaiting' : 'benchRebuild.judgeLogEmpty')}</pre> },
      { key: 'stderr', label: 'stderr', children: <pre className="bm-json bm-judge-log">{stderr
        || t(running ? 'benchRebuild.judgeLogWaiting' : 'benchRebuild.judgeLogEmpty')}</pre> },
    ]} />
  </div>;
}

export function BenchmarkRunPage(): JSX.Element {
  const { runId: id } = useParams();
  const { t, i18n } = useTranslation();
  const dateLocale = i18n.resolvedLanguage?.startsWith('ru') ? 'ru-RU' : 'en-US';
  const navigate = useNavigate();
  const [report, setReport] = useState<Report | null>(null);
  const [detail, setDetail] = useState<CaseDetail | null>(null);
  const [activeCase, setActiveCase] = useState<string | null>(null);
  const [tab, setTab] = useState('overall');
  const [stage, setStage] = useState<(typeof stageKeys)[number]>('results');
  const [decisionOpen, setDecisionOpen] = useState(false);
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

  useEffect(() => {
    if (!id || !activeCase) { setDetail(null); return; }
    let active = true;
    getBenchmarkCase(id, activeCase).then((value) => { if (active) setDetail(value); })
      .catch((cause) => { if (active) setError(cause instanceof Error ? cause.message : t('benchRebuild.loadFailed')); });
    return () => { active = false; };
  }, [id, activeCase, report, t]);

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

  const cases = report?.run.cases || [];
  const evaluated = cases.filter((item) => item.status === 'EVALUATED').length;
  const latestEvaluations = useMemo(() => {
    const map = new Map<string, Report['evaluations'][number]>();
    for (const item of report?.evaluations || []) map.set(item.caseId, item);
    return map;
  }, [report?.evaluations]);

  const columns: ColumnsType<BenchmarkCase> = [
    { title: '#', dataIndex: 'ordinal', key: 'ordinal', width: 65 },
    { title: t('benchRebuild.case'), key: 'case', render: (_, item) => <Button type="link" onClick={() => setActiveCase(item.id)}>
      {item.sourceRunUuid.slice(0, 8)}</Button> },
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
      return evaluation?.status === 'VALID' ? <span><BenchmarkLabel value={evaluation.reference?.verdict} /> → <BenchmarkLabel value={evaluation.challenger?.verdict} /></span> : '—';
    } },
  ];

  if (!report && !error) return <div className="bm-loading"><Spin /></div>;
  if (!report) return <Alert type="error" showIcon message={error} action={<Button onClick={() => void load()}>{t('common.retry')}</Button>} />;

  const run = report.run;
  const summary = report.summary;
  const aliases = run.repositoryAliases || [];
  const envKeys = run.envKeys || [];
  const gateBindings = Object.entries(run.externalGateBindings || {});
  const date = (instant: string | null): string => instant ? new Date(instant).toLocaleString(dateLocale) : '—';
  return <div className="bm-page bm-run-page">
    <HeaderActionsPortal><Space>
      <Button onClick={() => navigate(run.benchmarkId ? `/benchmark/${run.benchmarkId}` : '/benchmark')}>
        {t('benchRebuild.backToBenchmark')}</Button>
      <Button onClick={() => void load()}>{t('benchRebuild.refresh')}</Button>
    </Space></HeaderActionsPortal>
    {error && <Alert type="error" showIcon message={error} closable onClose={() => setError(null)} />}
    <div className="bm-layout">
      <div className="bm-side-stack"><Card className="bm-sidebar" title={t('benchRebuild.steps')}>
        {stageKeys.map((name, index) => <button type="button" key={name} className={stage === name ? 'active' : ''}
          aria-current={stage === name ? 'step' : undefined} onClick={() => setStage(name)}>
          <b>{index + 1}</b><span>{t(`benchRebuild.step.${name}`)}</span></button>)}
      </Card><Card title={t('benchRebuild.frozenConfig')}><p><BenchmarkBadge value={run.comparisonMode} /> <BenchmarkBadge value={run.gateMode} /></p>
        <p className="bm-muted">{t('benchRebuild.configHash')}: <code>{run.configHash || '—'}</code></p>
        <p className="bm-muted">{t('benchRebuild.basket')}: <code>{run.basketId?.slice(0, 8) || '—'}</code></p>
      </Card></div>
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
          <Card><strong>{evaluated} / {cases.length}</strong><span>{t('benchRebuild.casesCompleted')}</span><p><BenchmarkLabel value={run.status} /></p></Card>
          <Card><strong><BenchmarkLabel value={run.gateMode} /></strong><span>{t('benchRebuild.gateMode')}</span><p>{cases.some((item) => item.status === 'ASSISTANCE_REQUIRED')
            ? t('benchRebuild.waitingHuman') : t('benchRebuild.runProgress')}</p></Card>
          <Card><strong>{t('benchRebuild.finalJudge')}</strong><span>{t('benchRebuild.evaluation')}</span><p>{report.judge?.model || '—'}</p></Card>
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
            <div className="bm-recommendation">
              <small>{t('benchRebuild.systemRecommendation')}</small>
              <h2>{report.recommendation?.flow || t('benchRebuild.inconclusive')}</h2>
              <p>{report.recommendation?.reason || t('benchRebuild.noComparable')}</p>
              <span>{summary.comparable_cases} / {summary.total_cases} {t('benchRebuild.comparableCases')}</span>
            </div>
            <Card className="bm-inner-card" title={t('benchRebuild.overallByFlow')}
              extra={report.recommendation && <Button onClick={() => setDecisionOpen(true)}>{t('benchRebuild.userDecision')}</Button>}>
              <Table pagination={false} rowKey="flow" scroll={{ x: 850 }} dataSource={[
                { flow: run.referenceFlow, role: t('benchRebuild.reference'), ...summary.reference },
                { flow: run.challengerFlow, role: t('benchRebuild.challenger'), ...summary.challenger },
              ]} columns={[
                { title: t('benchRebuild.flow'), dataIndex: 'flow', key: 'flow', render: (text: string, row) => <><strong>{text}</strong><small>{row.role}</small></> },
                { title: t('benchRebuild.completeness'), dataIndex: 'completeness', key: 'completeness', render: value },
                { title: t('benchRebuild.correctness'), dataIndex: 'correctness', key: 'correctness', render: value },
                { title: t('benchRebuild.testCoverage'), dataIndex: 'test_coverage', key: 'test_coverage', render: value },
                { title: t('benchRebuild.criticalVulnerabilities'), dataIndex: 'critical_vulnerabilities', key: 'critical_vulnerabilities', render: value },
                { title: t('benchRebuild.criticalErrors'), dataIndex: 'critical_errors', key: 'critical_errors', render: value },
                { title: t('benchRebuild.verdict'), key: 'verdict', render: (_, row) => t('benchRebuild.verdictCount', { pass: row.pass, fail: row.fail }) },
              ]} />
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
    <Drawer title={`${t('benchRebuild.case')} ${detail?.data.ordinal || ''}`} open={Boolean(activeCase)} width={720}
      onClose={() => setActiveCase(null)}>
      {!detail ? <Spin /> : <Space direction="vertical" size="large" style={{ width: '100%' }}>
        <Descriptions column={1} bordered size="small" items={[
          { key: 'source', label: t('benchRebuild.sourceRun'), children: detail.data.sourceRunAvailable
            ? <Link to={`/run-console?runId=${detail.data.sourceRunUuid}`}>{detail.data.sourceRunUuid}</Link>
            : <span>{detail.data.sourceRunUuid} · {t('benchRebuild.unavailable')}</span> },
          { key: 'candidate', label: t('benchRebuild.candidate'), children: detail.data.candidateRunUuid
            ? detail.data.candidateRunAvailable
              ? <Link to={`/run-console?runId=${detail.data.candidateRunUuid}`}>{detail.data.candidateRunUuid}</Link>
              : <span>{detail.data.candidateRunUuid} · {t('benchRebuild.unavailable')}</span> : '—' },
          { key: 'status', label: t('benchRebuild.status'), children: <BenchmarkBadge value={detail.data.status} /> },
          { key: 'candidateStatus', label: t('benchRebuild.candidateStatus'), children: <BenchmarkBadge value={detail.data.candidateStatus} /> },
          { key: 'currentNode', label: t('benchRebuild.currentNode'), children: detail.data.candidateNodeId || '—' },
          { key: 'health', label: t('benchRebuild.health'), children: <BenchmarkBadge value={detail.data.availabilityStatus} /> },
          { key: 'checked', label: t('benchRebuild.lastHealth'), children: detail.data.healthCheckedAt
            ? new Date(detail.data.healthCheckedAt).toLocaleString(dateLocale) : '—' },
        ]} />
        {detail.data.status === 'ASSISTANCE_REQUIRED' && detail.data.candidateRunUuid && detail.data.candidateRunAvailable && <Alert type="warning"
          showIcon message={t('benchRebuild.assistanceRequired')}
          action={<Link to={`/run-console?runId=${detail.data.candidateRunUuid}`}>{t('benchRebuild.openGate')}</Link>} />}
        {(detail.data.errorMessage || detail.data.healthReason) && <Alert type="warning" showIcon
          message={detail.data.errorCode || t('benchRebuild.health')}
          description={detail.data.errorMessage || detail.data.healthReason} />}
        {['EVALUATION_FAILED', 'EVALUATED'].includes(detail.data.status) && id && <Button loading={busy}
          onClick={() => Modal.confirm({
            title: t('benchRebuild.rerunJudgeConfirm'),
            onOk: () => act(async () => { await retryFinalJudge(id, detail.data.id); setDetail(await getBenchmarkCase(id, detail.data.id)); }),
          })}>
          {t('benchRebuild.retryJudge')}</Button>}
        {id && ['PENDING', 'PREPARING', 'RUNNING', 'ASSISTANCE_REQUIRED'].includes(detail.data.status) &&
          <Button danger loading={busy} onClick={() => Modal.confirm({
            title: t('benchRebuild.cancelCaseConfirm'),
            onOk: () => act(async () => { await cancelBenchmarkCase(id, detail.data.id); setDetail(await getBenchmarkCase(id, detail.data.id)); }),
          })}>{t('benchRebuild.cancelCase')}</Button>}
        <Card title={t('benchRebuild.evidence')}><pre className="bm-json">{detail.evidenceManifest
          ? JSON.stringify(detail.evidenceManifest, null, 2) : t('benchRebuild.evidencePending')}</pre></Card>
        <Card title={t('benchRebuild.processMetrics')}><pre className="bm-json">{detail.processMetrics
          ? JSON.stringify(detail.processMetrics, null, 2) : '—'}</pre></Card>
        <Card title={t('benchRebuild.finalJudge')}>
          {detail.data.status === 'JUDGING' && <Alert type="info" showIcon
            message={t(detail.data.judgeStatus === 'PENDING' ? 'benchRebuild.judgeQueued' : 'benchRebuild.judgeRunning')} />}
          {detail.evaluations.length ? detail.evaluations.map((item) => <div key={item.id} className="bm-evaluation">
            <p>{t('benchRebuild.attempt')} {item.attempt} <BenchmarkBadge value={item.status} /></p>
            {item.status === 'VALID' ? <div className="bm-review-grid">
              <div><strong>{t('benchRebuild.reference')}</strong><p>{item.reference?.summary}</p><BenchmarkBadge value={item.reference?.verdict} />
                <ul>{item.reference?.findings.map((finding, index) => <li key={index}>{finding}</li>)}</ul></div>
              <div><strong>{t('benchRebuild.challenger')}</strong><p>{item.challenger?.summary}</p><BenchmarkBadge value={item.challenger?.verdict} />
                <ul>{item.challenger?.findings.map((finding, index) => <li key={index}>{finding}</li>)}</ul></div>
            </div> : <Typography.Text type="secondary">{item.errors.join('; ')}</Typography.Text>}
            {id && <Collapse size="small" items={[{ key: 'log', label: t('benchRebuild.judgeLog'),
              children: <JudgeAttemptLog runId={id} caseId={detail.data.id} evaluationId={item.id}
                running={item.status === 'RUNNING'} /> }]} />}
          </div>) : <Empty description={t('benchRebuild.noScoresYet')} />}
        </Card>
      </Space>}
    </Drawer>
    <Modal title={t('benchRebuild.userDecision')} open={decisionOpen} onCancel={() => setDecisionOpen(false)}
      onOk={saveDecision} confirmLoading={busy} okText={t('benchRebuild.saveDecision')}>
      <Select value={decision} style={{ width: '100%', marginBottom: 16 }} onChange={setDecision}
        options={(['ACCEPT', 'REJECT', 'DEFER'] as const).map((value) => ({ value, label: t(`benchRebuild.decision.${value}`) }))} />
      <Input.TextArea rows={4} value={comment} onChange={(event) => setComment(event.target.value)}
        placeholder={t('benchRebuild.decisionComment')} />
    </Modal>
  </div>;
}
