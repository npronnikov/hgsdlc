/**
 * AdapterSummary — сводка ответа адаптера в панели узла external_gate:
 * результат билда, число тестов и упавшие тесты, console-выдержка,
 * ссылка на билд/отчёт и сырой JSON свёрнуто.
 */

import { Descriptions, Tag, Typography } from 'antd';
import { useTranslation } from 'react-i18next';

import { TESTIDS } from '@shared/testids/testids';
import type { StepSummary, StepSummaryFailure } from './ExternalGatePanel';

type Reason = NonNullable<StepSummary['reason']>;
type Tests = NonNullable<Reason['tests']>;

interface AdapterSummaryProps {
  reason: Reason;
  tests: Tests | null;
  summary: StepSummary | null;
}

function sourceLabel(source: string | undefined): string {
  if (source === 'POLL') {
    return 'polling';
  }
  if (source === 'CALLBACK') {
    return 'callback';
  }
  return source ?? '';
}

// URL приходит из внешней системы (build_url в callback/опросе): рендерим ссылкой
// только http(s) — остальное максимум текстом, никогда не href
function safeHref(value: unknown): string | null {
  return typeof value === 'string' && /^https?:\/\//i.test(value.trim()) ? value.trim() : null;
}

export function AdapterSummary({ reason, tests, summary }: AdapterSummaryProps): JSX.Element {
  const { t } = useTranslation();
  const isFailure = /FAIL|CANCEL|CANCELLED|DEADLINE/.test(reason.code ?? '');
  const failures: StepSummaryFailure[] = tests?.failures ?? [];
  const buildHref = safeHref(reason.build_url);
  const reportHref = safeHref(reason.report_url);

  return (
    <div
      style={{
        marginBottom: 12,
        padding: '10px 12px',
        border: '1px solid var(--border, #d9d9d9)',
        borderRadius: 8,
        background: isFailure ? 'rgba(255,77,79,0.06)' : 'rgba(82,196,26,0.06)',
      }}
      data-testid={TESTIDS.runDetail.externalGateSummary}
    >
      <div style={{ display: 'flex', flexWrap: 'wrap', gap: 6, alignItems: 'center', marginBottom: 6 }}>
        <Typography.Text strong>{t('runDetail.externalGateSummaryTitle')}</Typography.Text>
        {reason.code && <Tag color={isFailure ? 'error' : 'success'}>{reason.code}</Tag>}
        {reason.jenkins_result && <Tag>{reason.jenkins_result}</Tag>}
        {reason.resolution_source && (
          <Tag color="processing">{sourceLabel(reason.resolution_source)}</Tag>
        )}
      </div>

      {reason.message && (
        <Typography.Paragraph style={{ marginBottom: 8 }} data-testid="external-gate-summary-message">
          {reason.message}
        </Typography.Paragraph>
      )}

      {reason.build_number != null && (
        <div style={{ marginBottom: 6, fontSize: 12 }}>
          {t('runDetail.externalGateSummaryBuild')}: <b>#{reason.build_number}</b>
          {buildHref && (
            <>
              {' · '}
              <a href={buildHref} target="_blank" rel="noreferrer">
                {t('runDetail.externalGateSummaryBuildLink')}
              </a>
            </>
          )}
          {reportHref && (
            <>
              {' · '}
              <a href={reportHref} target="_blank" rel="noreferrer">
                {t('runDetail.externalGateSummaryReportLink')}
              </a>
            </>
          )}
          {reason.build_url && !buildHref && (
            <>
              {' · '}
              <span style={{ wordBreak: 'break-all' }}>{reason.build_url}</span>
            </>
          )}
          {reason.report_url && !reportHref && (
            <>
              {' · '}
              <span style={{ wordBreak: 'break-all' }}>{reason.report_url}</span>
            </>
          )}
        </div>
      )}

      {tests && (
        <Descriptions
          size="small"
          style={{ marginBottom: failures.length ? 8 : 0 }}
          items={[
            {
              key: 'tests',
              label: t('runDetail.externalGateSummaryTests'),
              children: (
                <span>
                  <Tag color="success">{t('runDetail.externalGateSummaryPassed', { count: tests.passed ?? 0 })}</Tag>
                  <Tag color="error">{t('runDetail.externalGateSummaryFailed', { count: tests.failed ?? 0 })}</Tag>
                  <Tag>{t('runDetail.externalGateSummarySkipped', { count: tests.skipped ?? 0 })}</Tag>
                </span>
              ),
            },
          ]}
        />
      )}

      {failures.length > 0 && (
        <ul style={{ margin: '0 0 8px', paddingLeft: 18, fontSize: 12 }}>
          {failures.map((failure, index) => (
            <li key={`${failure.class_name}-${failure.test_name}-${index}`}>
              <Typography.Text code>{failure.class_name}</Typography.Text>
              {' :: '}
              <Typography.Text strong>{failure.test_name}</Typography.Text>
              {failure.message && <Typography.Text type="secondary"> — {failure.message}</Typography.Text>}
            </li>
          ))}
          {tests?.failures_truncated && (
            <li>
              <Typography.Text type="secondary">{t('runDetail.externalGateSummaryTruncated')}</Typography.Text>
            </li>
          )}
        </ul>
      )}

      {reason.console_excerpt && (
        <div style={{ marginBottom: 8 }}>
          <Typography.Text type="secondary" style={{ fontSize: 11 }}>
            {t('runDetail.externalGateSummaryConsole')}
            {reason.console_truncated ? ` · ${t('runDetail.externalGateSummaryTruncated')}` : ''}
          </Typography.Text>
          <pre
            style={{
              margin: '4px 0 0',
              padding: 8,
              maxHeight: 160,
              overflow: 'auto',
              borderRadius: 6,
              background: 'rgba(0,0,0,0.03)',
              fontSize: 11,
              whiteSpace: 'pre-wrap',
            }}
          >
            {reason.console_excerpt}
          </pre>
        </div>
      )}

      <details>
        <summary style={{ fontSize: 11, color: 'var(--text-muted, #888)', cursor: 'pointer' }}>
          {t('runDetail.externalGateSummaryRaw')}
        </summary>
        <pre style={{ margin: '4px 0 0', fontSize: 10.5, whiteSpace: 'pre-wrap' }}>
          {JSON.stringify(summary, null, 2)}
        </pre>
      </details>
    </div>
  );
}
