import { Alert, Card, Col, Drawer, Row, Table, Tooltip, Typography } from 'antd';
import type { ColumnsType } from 'antd/es/table';
import { useTranslation } from 'react-i18next';
import { Link } from 'react-router-dom';
import { StatusTag, isPlatformOperator, useAuth } from '@shared/index';
import { useMemberRuns } from '../hooks/useAnalyticsData';
import type { AnalyticsFilters, AnalyticsMember, AnalyticsRunDetail, AnalyticsTeam } from '../model/types';
import { AnalyticsSummary } from './AnalyticsSummary';
import { formatMinutes } from '../model/formatMinutes';
import { formatTimingCoverage } from './formatTimingCoverage';

export function MemberDrawer({ team, member, filters, onClose }: {
  team: AnalyticsTeam; member: AnalyticsMember; filters: AnalyticsFilters; onClose: () => void;
}) {
  const { t, i18n } = useTranslation();
  const { user } = useAuth();
  const { period, projectId } = filters;
  const { data, loading, error } = useMemberRuns({ period, projectId, teamId: team.id }, member.username);
  const runMinutes = (value: number, complete: boolean) => value == null ? '—' :
    <Tooltip title={complete ? undefined : t('analytics.incompleteTiming')}>
      <span tabIndex={complete ? undefined : 0}>{complete ? '' : '≥ '}{formatMinutes(value)}</span>
    </Tooltip>;
  const timingCards = [
    { title: t('analytics.averageAiExecution'), value: member.metrics.average_ai_execution_minutes,
      coverage: member.metrics.ai_timing_coverage, total: member.metrics.ai_node_count, coverageKey: 'analytics.aiTimingCoverage' },
    { title: t('analytics.averageHumanWait'), value: member.metrics.average_human_wait_minutes,
      coverage: member.metrics.human_wait_timing_coverage, total: member.metrics.human_gate_count, coverageKey: 'analytics.humanTimingCoverage' },
  ];
  const columns: ColumnsType<AnalyticsRunDetail> = [
    { title: t('analytics.run'), key: 'run', width: 150, render: (_, run) => <>
      {(isPlatformOperator(user) || user?.teamId === team.id) ? <Link to={`/run-console?runId=${encodeURIComponent(run.id)}`}>{run.id.slice(0, 8)}</Link> : run.id.slice(0, 8)}
      <div><Typography.Text type="secondary">{run.project_name}</Typography.Text></div>
    </> },
    { title: 'Flow', dataIndex: 'flow', width: 180 },
    { title: t('analytics.status'), key: 'status', width: 220, render: (_, run) => <><StatusTag value={run.status.toLowerCase()} />
      {run.error_code && <Tooltip title={run.error_code}><Typography.Text type="secondary" className="analytics-error-code" tabIndex={0}>{run.error_code}</Typography.Text></Tooltip>}</> },
    { title: t('analytics.finished'), dataIndex: 'finished_at', width: 180, className: 'analytics-nowrap', render: (v: string) => new Date(v).toLocaleString(i18n.language) },
    { title: t('analytics.aiExecution'), key: 'aiExecution', align: 'right', width: 120,
      render: (_, run) => runMinutes(run.ai_execution_minutes, run.ai_execution_complete) },
    { title: t('analytics.averageRunAiExecution'), dataIndex: 'average_ai_execution_minutes', align: 'right', width: 165, render: formatMinutes },
    { title: t('analytics.humanWait'), key: 'humanWait', align: 'right', width: 135,
      render: (_, run) => runMinutes(run.human_wait_minutes, run.human_wait_complete) },
    { title: t('analytics.interventions'), key: 'interventions', align: 'right', width: 125,
      render: (_, run) => run.rework_count == null || run.completed_takeover_count == null ? '—' :
        `${run.rework_count.toLocaleString(i18n.language)} / ${run.completed_takeover_count.toLocaleString(i18n.language)}` },
    { title: t('analytics.tokens'), dataIndex: 'known_tokens', align: 'right', width: 105, render: (v: number | null) => v?.toLocaleString(i18n.language) ?? '—' },
  ];
  return <Drawer open title={`${team.name} → ${member.display_name}`} width="min(1280px, 100vw)" onClose={onClose}>
    <AnalyticsSummary metrics={member.metrics} />
    <Row gutter={[12, 12]} className="analytics-timing-cards">{timingCards.map(card => <Col key={card.title} xs={24} sm={12}>
      <Card size="small" className="metric-card overview-metric-card">
        <Typography.Text type="secondary">{card.title}</Typography.Text>
        <Typography.Title level={4}>{formatMinutes(card.value)}</Typography.Title>
        <Typography.Text type="secondary">{formatTimingCoverage(t, card.coverageKey, card.coverage, card.total)}</Typography.Text>
      </Card>
    </Col>)}</Row>
    <Typography.Paragraph className="analytics-period" type="secondary">{t('analytics.memberDefinition')}</Typography.Paragraph>
    {error ? <Alert type="error" showIcon message={t('analytics.failedLoad')} description={error} /> :
      <Table rowKey="id" loading={loading} columns={columns} dataSource={data?.runs ?? []} scroll={{ x: 1380 }}
        pagination={{ pageSize: 20, showSizeChanger: false }} locale={{ emptyText: t('analytics.noRuns') }} />}
  </Drawer>;
}
