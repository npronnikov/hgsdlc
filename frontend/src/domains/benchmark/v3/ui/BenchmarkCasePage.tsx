import { Alert, Button, Card, Collapse, Descriptions, Empty, Modal, Spin, Table, Tabs, Tag, Typography } from 'antd';
import { Link, useParams } from 'react-router-dom';
import { useTranslation } from 'react-i18next';
import { HeaderActionsPortal } from '@app/shell';
import { useBenchmarkCase, useJudgeAttemptLog } from '../hooks/useBenchmarkCase';
import type { BenchmarkTokenUsage } from '../api/benchmarkApi';
import { BenchmarkBadge } from './BenchmarkShared';
import './benchmark.css';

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
  const { stdout, stderr, error } = useJudgeAttemptLog(runId, caseId, evaluationId, running);

  return <div>
    {error && <Alert type="error" showIcon message={error} />}
    <Tabs size="small" items={[
      { key: 'stdout', label: t('benchRebuild.judgeOutput'), children: <pre className="bm-json bm-judge-log">{readableJudgeLog(stdout)
        || t(running ? 'benchRebuild.judgeLogWaiting' : 'benchRebuild.judgeLogEmpty')}</pre> },
      { key: 'stderr', label: t('benchRebuild.judgeErrors'), children: <pre className="bm-json bm-judge-log">{stderr
        || t(running ? 'benchRebuild.judgeLogWaiting' : 'benchRebuild.judgeLogEmpty')}</pre> },
    ]} />
  </div>;
}

const processMetricKeys = ['node_executions', 'gate_instances', 'rework_events', 'takeover_events'] as const;
const tokenMetricKeys = ['total_tokens', 'input_tokens', 'output_tokens', 'cached_input_tokens',
  'cache_creation_input_tokens', 'cache_read_input_tokens', 'reasoning_output_tokens'] as const;
type TokenMetricKey = typeof tokenMetricKeys[number];

export function BenchmarkCasePage(): JSX.Element {
  const { runId, caseId } = useParams();
  const { t, i18n } = useTranslation();
  const dateLocale = i18n.resolvedLanguage?.startsWith('ru') ? 'ru-RU' : 'en-US';
  const { detail, busy, error, load, clearError, retry, cancel } = useBenchmarkCase(runId, caseId);

  if (!detail && !error) return <div className="bm-loading"><Spin /></div>;
  if (!detail) return <Alert type="error" showIcon message={error}
    action={<Button onClick={() => void load()}>{t('common.retry')}</Button>} />;

  const item = detail.data;
  const metrics = detail.processMetrics as {
    reference?: Record<string, number>; challenger?: Record<string, number>;
  } | null;
  const tokenValue = (usage: BenchmarkTokenUsage | null | undefined, key: TokenMetricKey) => {
    if (!usage?.known || !Number.isFinite(usage[key])) return '—';
    return <span>{usage[key].toLocaleString(dateLocale)}{key === 'total_tokens' && usage.missing_node_executions > 0
      && <Tag color="warning" className="bm-case-token-partial">{t('runDetail.tokenPartial')}</Tag>}</span>;
  };
  const metricRows = processMetricKeys.map((key) => ({
    key, label: t(`benchRebuild.metric.${key}`),
    reference: metrics?.reference?.[key] ?? '—', challenger: metrics?.challenger?.[key] ?? '—',
  }));
  const tokenRows = tokenMetricKeys.map((key) => ({
    key, label: t(`benchRebuild.tokenMetric.${key}`),
    reference: tokenValue(detail.tokenUsage?.reference, key),
    challenger: tokenValue(detail.tokenUsage?.challenger, key),
  }));
  return <div className="bm-page bm-case-page">
    <HeaderActionsPortal><Button onClick={() => void load()}>{t('benchRebuild.refresh')}</Button></HeaderActionsPortal>
    {error && <Alert type="error" showIcon message={error} closable onClose={clearError} />}
    {item.status === 'ASSISTANCE_REQUIRED' && item.candidateRunUuid && item.candidateRunAvailable && <Alert type="warning"
      showIcon message={t('benchRebuild.assistanceRequired')}
      action={<Link to={`/run-console?runId=${item.candidateRunUuid}`}>{t('benchRebuild.openGate')}</Link>} />}
    {(item.errorMessage || item.healthReason) && <Alert type="warning" showIcon
      message={item.errorCode || t('benchRebuild.health')}
      description={item.errorMessage || item.healthReason} />}
    <Card title={t('benchRebuild.case')} extra={runId && ['PENDING', 'PREPARING', 'RUNNING', 'ASSISTANCE_REQUIRED'].includes(item.status) &&
      <Button danger loading={busy} onClick={() => Modal.confirm({
        title: t('benchRebuild.cancelCaseConfirm'), onOk: cancel,
      })}>{t('benchRebuild.cancelCase')}</Button>}>
      <Descriptions column={{ xs: 1, sm: 1, md: 2, lg: 2, xl: 2, xxl: 2 }} bordered size="small" items={[
        { key: 'request', label: t('runLaunch.fieldFeatureRequest'), span: 2, children: item.featureRequest || '—' },
        { key: 'source', label: t('benchRebuild.sourceRun'), children: item.sourceRunAvailable
          ? <Link to={`/run-console?runId=${item.sourceRunUuid}`}>{item.sourceRunUuid}</Link>
          : <span>{item.sourceRunUuid} · {t('benchRebuild.unavailable')}</span> },
        { key: 'candidate', label: t('benchRebuild.candidate'), children: item.candidateRunUuid
          ? item.candidateRunAvailable
            ? <Link to={`/run-console?runId=${item.candidateRunUuid}`}>{item.candidateRunUuid}</Link>
            : <span>{item.candidateRunUuid} · {t('benchRebuild.unavailable')}</span> : '—' },
        { key: 'status', label: t('benchRebuild.status'), children: <BenchmarkBadge value={item.status} /> },
        { key: 'candidateStatus', label: t('benchRebuild.candidateStatus'), children: <BenchmarkBadge value={item.candidateStatus} /> },
        { key: 'currentNode', label: t('benchRebuild.currentNode'), children: item.candidateNodeId || '—' },
        { key: 'health', label: t('benchRebuild.health'), children: <BenchmarkBadge value={item.availabilityStatus} /> },
        { key: 'checked', label: t('benchRebuild.lastHealth'), children: item.healthCheckedAt
          ? new Date(item.healthCheckedAt).toLocaleString(dateLocale) : '—' },
      ]} />
      <div className="bm-case-metrics">
        <Typography.Title level={5}>{t('benchRebuild.processMetrics')}</Typography.Title>
        <Table size="small" rowKey="key" pagination={false} scroll={{ x: 600 }}
          dataSource={[...metricRows, ...tokenRows]} columns={[
            { title: t('benchRebuild.metricName'), dataIndex: 'label', key: 'label' },
            { title: t('benchRebuild.sourceRun'), dataIndex: 'reference', key: 'reference' },
            { title: t('benchRebuild.candidate'), dataIndex: 'challenger', key: 'challenger' },
          ]} rowClassName={(row) => row.key === 'total_tokens' ? 'bm-case-token-total' : ''} />
      </div>
    </Card>
    <Card title={t('benchRebuild.finalJudge')} extra={['EVALUATION_FAILED', 'EVALUATED'].includes(item.status) && runId &&
      <Button loading={busy} onClick={() => Modal.confirm({
        title: t('benchRebuild.rerunJudgeConfirm'), onOk: retry,
      })}>{t('benchRebuild.retryJudge')}</Button>}>
      {item.status === 'JUDGING' && <Alert type="info" showIcon
        message={t(item.judgeStatus === 'PENDING' ? 'benchRebuild.judgeQueued' : 'benchRebuild.judgeRunning')} />}
      <Tabs items={[
        { key: 'result', label: t('benchRebuild.verdict'), children: detail.evaluations.length
          ? detail.evaluations.map((evaluation) => <div key={evaluation.id} className="bm-evaluation">
            <p>{t('benchRebuild.attempt')} {evaluation.attempt} <BenchmarkBadge value={evaluation.status} /></p>
            {evaluation.status === 'VALID' ? <div className="bm-review-grid">
              <div><strong>{t('benchRebuild.reference')}</strong><p>{evaluation.reference?.summary}</p><BenchmarkBadge value={evaluation.reference?.verdict} />
                <ul>{evaluation.reference?.findings.map((finding, index) => <li key={index}>{finding}</li>)}</ul></div>
              <div><strong>{t('benchRebuild.challenger')}</strong><p>{evaluation.challenger?.summary}</p><BenchmarkBadge value={evaluation.challenger?.verdict} />
                <ul>{evaluation.challenger?.findings.map((finding, index) => <li key={index}>{finding}</li>)}</ul></div>
            </div> : <Typography.Text type="secondary">{evaluation.errors.join('; ')}</Typography.Text>}
          </div>) : <Empty description={t('benchRebuild.noScoresYet')} /> },
        { key: 'log', label: t('benchRebuild.judgeLog'), children: detail.evaluations.length && runId
          ? detail.evaluations.map((evaluation) => <div key={evaluation.id} className="bm-evaluation">
            <p>{t('benchRebuild.attempt')} {evaluation.attempt} <BenchmarkBadge value={evaluation.status} /></p>
            <JudgeAttemptLog runId={runId} caseId={item.id} evaluationId={evaluation.id}
              running={evaluation.status === 'RUNNING'} />
          </div>) : <Empty description={t('benchRebuild.noScoresYet')} /> },
      ]} />
    </Card>
    <Collapse items={[{ key: 'evidence', label: t('benchRebuild.evidence'), children: <pre className="bm-json">{
      detail.evidenceManifest ? JSON.stringify(detail.evidenceManifest, null, 2) : t('benchRebuild.evidencePending')
    }</pre> }]} />
  </div>;
}
