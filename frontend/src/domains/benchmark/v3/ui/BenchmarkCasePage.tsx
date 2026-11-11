import { useEffect, useState } from 'react';
import { DownOutlined, ExportOutlined, HolderOutlined } from '@ant-design/icons';
import { Alert, Button, Card, Dropdown, Empty, Modal, Select, Spin, Tabs, Tooltip } from 'antd';
import { Link, useParams } from 'react-router-dom';
import { useTranslation } from 'react-i18next';
import { setBenchmarkLiveState } from '@domains/assistant';
import { HeaderActionsPortal } from '@app/shell';
import { useBenchmarkCase } from '../hooks/useBenchmarkCase';
import { BenchmarkCaseComparison } from './BenchmarkCaseComparison';
import { BenchmarkJudgeLog } from './BenchmarkJudgeLog';
import { BenchmarkBadge } from './BenchmarkShared';
import './benchmark.css';

function CaseRunLink({ id, available }: { id: string | null; available: boolean }): JSX.Element {
  const { t } = useTranslation();
  if (!id) return <>—</>;
  return <Tooltip title={id}>{available
    ? <Link to={'/run-console?runId=' + id} className="bm-case-run-link" aria-label={id}>
      <code>{id.slice(0, 8)}</code><ExportOutlined aria-hidden="true" />
    </Link>
    : <span className="bm-muted"><code>{id.slice(0, 8)}</code> · {t('benchRebuild.unavailable')}</span>}
  </Tooltip>;
}

export function BenchmarkCasePage(): JSX.Element {
  const { runId, caseId } = useParams();
  const { t } = useTranslation();
  const { detail, busy, error, load, clearError, retry, cancel } = useBenchmarkCase(runId, caseId);
  const [tab, setTab] = useState('comparison');
  const [contextVisible, setContextVisible] = useState(true);
  const [attemptId, setAttemptId] = useState<string | null>(null);

  const evaluations = detail && detail.data.id === caseId
    ? [...detail.evaluations].sort((a, b) => b.attempt - a.attempt) : [];
  const latest = evaluations[0];
  const selected = evaluations.find((evaluation) => evaluation.id === attemptId) ?? latest;
  const selectedEvaluationId = selected?.id;
  useEffect(() => {
    setBenchmarkLiveState({ route: `/benchmark/runs/${runId}/cases/${caseId}`,
      context: { evaluationId: selectedEvaluationId, tab } });
    return () => setBenchmarkLiveState(null);
  }, [runId, caseId, selectedEvaluationId, tab]);

  if ((!detail || detail.data.id !== caseId) && !error) return <div className="bm-loading"><Spin /></div>;
  if (!detail || detail.data.id !== caseId) return <Alert type="error" showIcon message={error}
    action={<Button onClick={() => void load()}>{t('common.retry')}</Button>} />;

  const item = detail.data;
  const viewingHistory = !!selected && selected.id !== latest?.id;
  const comparingPrevious = !viewingHistory && item.status === 'JUDGING';
  const comparison = selected?.status === 'VALID' ? selected
    : comparingPrevious ? evaluations.find((evaluation) => evaluation.status === 'VALID') : undefined;
  const selectedResult = selected?.status === 'VALID' ? selected.challenger : null;
  const headingStatus = item.status === 'EVALUATED' && selectedResult ? selectedResult.verdict : item.status;
  const canCancel = ['PENDING', 'PREPARING', 'RUNNING', 'ASSISTANCE_REQUIRED'].includes(item.status);
  const canRetry = ['EVALUATION_FAILED', 'EVALUATED'].includes(item.status);

  const emptyResult = <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description={t('benchRebuild.noScoresYet')} />;

  return <div className="bm-page bm-case-page">
    <HeaderActionsPortal>
      <Dropdown trigger={['click']} menu={{ items: [
        { key: 'refresh', label: t('benchRebuild.refresh') },
        { key: 'context', label: t(contextVisible ? 'benchRebuild.caseView.hideContext' : 'benchRebuild.caseView.showContext') },
        ...(canRetry && runId ? [{ key: 'retry', label: t('benchRebuild.retryJudge'), disabled: busy }] : []),
        ...(canCancel && runId ? [{ key: 'cancel', label: t('benchRebuild.cancelCase'), danger: true, disabled: busy }] : []),
      ], onClick: ({ key }) => {
        if (key === 'refresh') void load();
        if (key === 'context') setContextVisible(!contextVisible);
        if (key === 'retry') Modal.confirm({ title: t('benchRebuild.rerunJudgeConfirm'), onOk: retry });
        if (key === 'cancel') Modal.confirm({ title: t('benchRebuild.cancelCaseConfirm'), onOk: cancel });
      } }}>
        <Button className="bm-primary" type="primary" icon={<HolderOutlined aria-hidden />}>
          {t('common.actions')} <DownOutlined aria-hidden />
        </Button>
      </Dropdown>
    </HeaderActionsPortal>
    {error && <Alert type="error" showIcon message={error} closable onClose={clearError} />}
    {item.status === 'ASSISTANCE_REQUIRED' && item.candidateRunUuid && item.candidateRunAvailable && <Alert type="warning"
      showIcon message={t('benchRebuild.assistanceRequired')}
      action={<Link to={'/run-console?runId=' + item.candidateRunUuid}>{t('benchRebuild.openGate')}</Link>} />}
    {(item.errorMessage || item.healthReason) && <Alert type="warning" showIcon
      message={item.errorCode || t('benchRebuild.health')}
      description={item.errorMessage || item.healthReason} />}
    <header className="bm-case-header">
      <div className="bm-case-title"><h2>{t('benchRebuild.caseView.title', { caseNumber: item.ordinal })}</h2>
        <BenchmarkBadge value={headingStatus} /></div>
    </header>
    <div className={'bm-case-workbench' + (contextVisible ? '' : ' bm-case-workbench--expanded')}>
      <aside id="bm-case-context" className="bm-case-context" hidden={!contextVisible} aria-label={t('benchRebuild.caseView.context')}>
        <Card className="bm-sidebar bm-case-context-card" title={<div className="bm-case-context-heading">
          <h3>{t('runLaunch.fieldFeatureRequest')}</h3><BenchmarkBadge value={item.status} />
        </div>}>
          <section className="bm-case-context-section">
            <p className="bm-case-request">{item.featureRequest || '—'}</p>
          </section>
          <section className="bm-case-context-section">
            <h3>{t('benchRebuild.caseView.runs')}</h3>
            <div><span className="bm-case-context-label">{t('benchRebuild.reference')}</span>
              <CaseRunLink id={item.sourceRunUuid} available={item.sourceRunAvailable} /></div>
            <div><span className="bm-case-context-label">{t('benchRebuild.challenger')}</span>
              <CaseRunLink id={item.candidateRunUuid} available={item.candidateRunAvailable} />
              {item.candidateStatus && <small><BenchmarkBadge value={item.candidateStatus} /></small>}</div>
          </section>
          <section className="bm-case-context-section">
            <h3>{t('benchRebuild.finalJudge')}</h3>
            {evaluations.length > 1 ? <>
              <label className="bm-case-context-label" htmlFor="bm-case-attempt">{t('benchRebuild.caseView.attemptSelector')}</label>
              <Select id="bm-case-attempt" aria-label={t('benchRebuild.caseView.attemptSelector')} value={selected?.id}
                onChange={(value) => setAttemptId(value === latest?.id ? null : value)}
                options={evaluations.map((evaluation) => ({ value: evaluation.id,
                  label: t('benchRebuild.attempt') + ' ' + evaluation.attempt + ' · ' + t('benchRebuild.badge.' + evaluation.status) }))} />
            </> : <p>{selected ? t('benchRebuild.attempt') + ' ' + selected.attempt : t('benchRebuild.noScoresYet')}</p>}
            {selected && <div><BenchmarkBadge value={selected.status} /></div>}
            <details className="bm-case-identifiers"><summary>{t('benchRebuild.caseView.identifiers')}</summary>
              <dl><dt>{t('benchRebuild.case')}</dt><dd>{item.id}</dd>
                <dt>{t('benchRebuild.sourceRun')}</dt><dd>{item.sourceRunUuid}</dd>
                <dt>{t('benchRebuild.candidate')}</dt><dd>{item.candidateRunUuid || '—'}</dd></dl>
            </details>
          </section>
        </Card>
      </aside>
      <div className="bm-case-main">
        {item.status === 'JUDGING' && <Alert type="info" showIcon
          message={t(item.judgeStatus === 'PENDING' ? 'benchRebuild.judgeQueued' : 'benchRebuild.judgeRunning')} />}
        {viewingHistory && <Alert type="info" showIcon message={t('benchRebuild.caseView.viewingAttempt', {
          attempt: selected?.attempt, latest: latest?.attempt,
        })} />}
        {selected?.status !== 'VALID' && !!selected?.errors.length && <Alert type="error" showIcon
          message={t('benchRebuild.badge.' + selected.status)} description={selected.errors.join('; ')} />}
        <Tabs className="bm-case-tabs" activeKey={tab} onChange={setTab} destroyOnHidden items={[
          { key: 'comparison', label: t('benchRebuild.caseView.comparison'), children: <div className="bm-case-tab-content">
            {comparingPrevious && comparison && <Alert type="info" showIcon message={t('benchRebuild.previousComparison')}
              description={t('benchRebuild.caseView.scoresFromAttempt', { attempt: comparison.attempt })} />}
            {!comparison && emptyResult}
            <BenchmarkCaseComparison detail={detail} evaluation={comparison} />
          </div> },
          { key: 'judge', label: t('benchRebuild.caseView.judgeFindings'), children: selectedResult
            ? <section className="bm-case-report">
              <div className="bm-case-reading">
                <div className="bm-case-report-heading"><h3>{t('benchRebuild.candidateVerdict')}</h3><BenchmarkBadge value={selectedResult.verdict} /></div>
                <section><h4>{t('benchRebuild.caseView.summary')}</h4><p>{selectedResult.summary || '—'}</p></section>
                <section><h4>{t('benchRebuild.caseView.findings')}</h4>
                  {selectedResult.findings.length ? <ul className="bm-case-findings">
                    {selectedResult.findings.map((finding, index) => <li key={index}>{finding}</li>)}
                  </ul> : <p className="bm-muted">{t('benchRebuild.caseView.noFindings')}</p>}
                </section>
              </div>
            </section> : emptyResult },
          { key: 'evidence', label: t('benchRebuild.evidence'), children: detail.evidenceManifest
            ? <Card className="bm-case-evidence-card" title={t('benchRebuild.caseView.evidenceManifest')}>
              <pre className="bm-json bm-case-evidence">{JSON.stringify(detail.evidenceManifest, null, 2)}</pre>
            </Card> : <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description={t('benchRebuild.evidencePending')} /> },
          { key: 'log', label: t('benchRebuild.judgeLog'), children: selected && runId
            ? <Card className="bm-case-log-card" title={<>{t('benchRebuild.attempt')} {selected.attempt} <BenchmarkBadge value={selected.status} /></>}>
              <BenchmarkJudgeLog key={selected.id} runId={runId} caseId={item.id} evaluationId={selected.id}
                running={selected.status === 'RUNNING'} />
            </Card> : emptyResult },
        ]} />
      </div>
    </div>
  </div>;
}
