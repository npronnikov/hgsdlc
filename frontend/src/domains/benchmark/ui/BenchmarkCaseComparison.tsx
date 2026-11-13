import { Tag, Tooltip } from 'antd';
import { useTranslation } from 'react-i18next';
import type { BenchmarkTokenUsage, CaseDetail, Evaluation, ReferenceMetrics } from '../model/benchmarkTypes';
import { additionalJudgeFields, criticalMetrics, processMetrics, qualityMetrics, tokenDifference } from '../model/benchmarkCaseComparison';
import { BenchmarkBadge } from './BenchmarkShared';

const labels: Record<keyof ReferenceMetrics, string> = {
  completeness: 'completeness', correctness: 'correctness', test_coverage: 'caseView.testCoverage',
  critical_vulnerabilities: 'criticalVulnerabilities', critical_errors: 'criticalErrors',
};

function JudgeFieldValue({ value, locale }: { value: unknown; locale: string }): JSX.Element {
  const { t } = useTranslation();
  if (value == null) return <span className="bm-muted">{t('benchRebuild.caseView.noData')}</span>;
  if (typeof value === 'boolean') return <Tag>{t(value ? 'common.yes' : 'common.no')}</Tag>;
  if (typeof value === 'number') return <>{Number.isFinite(value) ? value.toLocaleString(locale) : '—'}</>;
  if (typeof value === 'object') return <details className="bm-case-field-details">
    <summary>{t('benchRebuild.caseView.structuredValue')}</summary>
    <pre>{JSON.stringify(value, null, 2)}</pre>
  </details>;
  return <span className="bm-case-field-text">{String(value)}</span>;
}

function TokenTotal({ usage, locale }: { usage: BenchmarkTokenUsage | null | undefined; locale: string }): JSX.Element {
  const { t } = useTranslation();
  if (!usage?.known || !Number.isFinite(usage.total_tokens)) return <>—</>;
  return <>{usage.total_tokens.toLocaleString(locale)}
    {usage.missing_node_executions > 0 && <Tag color="warning" className="bm-case-token-partial">
      {t('runDetail.tokenPartial')}
    </Tag>}
  </>;
}

export function BenchmarkCaseComparison({ detail, evaluation }: {
  detail: CaseDetail; evaluation: Evaluation | undefined;
}): JSX.Element {
  const { t, i18n } = useTranslation();
  const locale = i18n.resolvedLanguage?.startsWith('ru') ? 'ru-RU' : 'en-US';
  const extras = additionalJudgeFields(evaluation?.challenger);
  const metrics = detail.processMetrics as { reference?: Record<string, number>; challenger?: Record<string, number> } | null;
  const difference = tokenDifference(detail.tokenUsage?.reference, detail.tokenUsage?.challenger);
  const signed = (value: number) => value.toLocaleString(locale, { maximumFractionDigits: 1, signDisplay: 'exceptZero' });

  return <div className="bm-case-comparison">
      {(['reference', 'challenger'] as const).map((side) => {
        const isCandidate = side === 'challenger';
        const score = evaluation?.[side];
        const runUuid = isCandidate ? detail.data.candidateRunUuid : detail.data.sourceRunUuid;
        const verdict = isCandidate ? evaluation?.challenger?.verdict : null;
        const className = ['bm-case-run', isCandidate && 'bm-case-run--candidate',
          verdict && 'bm-case-run--' + verdict.toLowerCase()].filter(Boolean).join(' ');
        return <section key={side} aria-label={t('benchRebuild.' + side)} className={className}>
          <header className="bm-case-run-heading">
            <div><h3>{t('benchRebuild.' + side)}</h3>{isCandidate
              ? <BenchmarkBadge value={verdict || detail.data.candidateStatus} />
              : <Tag>{t('benchRebuild.acceptedBaseline')}</Tag>}</div>
            <span className="bm-code bm-muted">{runUuid?.slice(0, 8) || '—'}</span>
          </header>
          <div className="bm-case-score-heading">{t('benchRebuild.caseView.judgeScores')}</div>
          <div className="bm-case-scores">
            {qualityMetrics.map((key) => {
              const value = score?.[key];
              const known = typeof value === 'number' && Number.isFinite(value);
              return <div className="bm-case-score" key={key} role="group" aria-label={t('benchRebuild.' + labels[key])}>
                <Tooltip title={<><code>{key}</code> — {t('benchRebuild.caseView.metricHelp.' + key)}</>}>
                  <span className="bm-case-score-label">{t('benchRebuild.' + labels[key])}</span>
                </Tooltip>
                <strong>{known ? value.toLocaleString(locale) : '—'}</strong>
                <div className="bm-case-score-track" aria-hidden="true">
                  {known && <span style={{ width: Math.max(0, Math.min(100, value)) + '%' }} />}
                </div>
              </div>;
            })}
          </div>
          <table className="bm-case-metrics" aria-label={t('benchRebuild.caseView.judgeDetails')}>
            <tbody>
              {criticalMetrics.map((key) => <tr key={key}>
                <th scope="row"><Tooltip title={<><code>{key}</code> — {t('benchRebuild.caseView.criticalHelp')}</>}>
                  <span>{t('benchRebuild.' + labels[key])}</span>
                </Tooltip></th>
                <td>{score?.[key] ?? '—'}</td>
              </tr>)}
              {extras.map((key) => <tr key={key}>
                <th scope="row"><code>{key}</code></th>
                <td>{isCandidate
                  ? <JudgeFieldValue value={evaluation?.challenger?.[key]} locale={locale} />
                  : <Tooltip title={t('benchRebuild.caseView.notApplicable')}><span className="bm-muted"
                    aria-label={t('benchRebuild.caseView.notApplicable')}>—</span></Tooltip>}</td>
              </tr>)}
            </tbody>
          </table>
          <div className="bm-case-process-heading">{t('benchRebuild.processMetrics')}</div>
          <table className="bm-case-metrics" aria-label={t('benchRebuild.processMetrics')}>
            <tbody>
              <tr className={'bm-case-token-row' + (isCandidate && difference?.tokens
                ? difference.tokens > 0 ? ' bm-case-token-row--increase' : ' bm-case-token-row--decrease' : '')}>
                <th scope="row">{t('benchRebuild.tokenMetric.total_tokens')}</th>
                <td><TokenTotal usage={detail.tokenUsage?.[side]} locale={locale} />
                  {isCandidate && difference && <small className="bm-case-token-delta">
                    {signed(difference.tokens)}{difference.percent !== null && ' · ' + signed(difference.percent) + '%'}
                  </small>}
                </td>
              </tr>
              {processMetrics.map((key) => <tr key={key}>
                <th scope="row">{t('benchRebuild.metric.' + key)}</th>
                <td>{metrics?.[side]?.[key]?.toLocaleString(locale) ?? '—'}</td>
              </tr>)}
            </tbody>
          </table>
        </section>;
      })}
  </div>;
}
