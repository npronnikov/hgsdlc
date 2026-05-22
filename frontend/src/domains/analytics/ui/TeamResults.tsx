import { Button, Table, Tag, Tooltip, Typography } from 'antd';
import type { ColumnsType } from 'antd/es/table';
import { useTranslation } from 'react-i18next';
import type { AnalyticsMember, AnalyticsMetrics, AnalyticsTeam, AnalyticsTokenMetric, TeamAnalytics } from '../model/types';
import { AnalyticsSummary } from './AnalyticsSummary';
import { AnalyticsPeriod } from './AnalyticsPeriod';
import { formatMinutes } from '../model/formatMinutes';
import { formatTimingCoverage } from './formatTimingCoverage';

interface Row { key: string; name: string; team: AnalyticsTeam; member?: AnalyticsMember; automation?: boolean; metrics: AnalyticsMetrics; children?: Row[] }
export function TeamResults({ data, onMember }: { data: TeamAnalytics; onMember: (team: AnalyticsTeam, member: AnalyticsMember) => void }) {
  const { t, i18n } = useTranslation();
  const number = (v: number | null) => v == null ? '—' : v.toLocaleString(i18n.language);
  const countAndShare = (count: number, metrics: AnalyticsMetrics) => {
    const total = metrics.successful + metrics.failed + metrics.cancelled;
    return total === 0 ? '—' : `${number(count)} / ${number(Math.round(count * 1000 / total) / 10)}%`;
  };
  const timing = (value: number | null, coverage: number, total: number, ai = false) => <Tooltip
    title={formatTimingCoverage(t, ai ? 'analytics.aiTimingCoverage' : 'analytics.humanTimingCoverage', coverage, total)}><span tabIndex={0}>{formatMinutes(value)}</span></Tooltip>;
  const tokenValue = (metric: AnalyticsTokenMetric, row: Row) => {
    const total = row.metrics.successful + row.metrics.failed + row.metrics.cancelled;
    return <Tooltip title={t('analytics.tokenCoverage', { count: metric?.coverage ?? 0, total })}>
      <span>{number(metric?.value ?? null)}{metric?.value != null && metric.coverage < total ? '*' : ''}</span>
    </Tooltip>;
  };
  const rows: Row[] = data.teams.map(team => ({ key: team.id, name: team.name, team, metrics: team.metrics,
    children: [
      ...team.members.map(member => ({ key: `${team.id}:${member.username}`, name: member.display_name, team, member, metrics: member.metrics })),
      ...(team.automation ? [{ key: `automation:${team.id}`, name: t('analytics.automation'), team, automation: true, metrics: team.automation }] : []),
    ],
  }));
  const columns: ColumnsType<Row> = [
    { title: t('analytics.teamMember'), dataIndex: 'name', width: 220, render: (name: string, row) => row.member ?
      <div className="analytics-member-name"><Button type="link" title={name} onClick={() => onMember(row.team, row.member!)}>{name}</Button>
        {!row.member.current_member && <Tag>{t('analytics.outsideRoster')}</Tag>}</div> : <Typography.Text strong={!row.automation}>{name}</Typography.Text> },
    { title: t('analytics.totalRuns'), key: 'total', align: 'right', width: 110,
      render: (_, r) => number(r.metrics.successful + r.metrics.failed + r.metrics.cancelled) },
    { title: <Tooltip title={t('analytics.rateDefinition')}>{t('analytics.successful')}</Tooltip>, key: 'successful', align: 'right', width: 145,
      render: (_, r) => r.metrics.success_rate == null ? '—' : `${number(r.metrics.successful)} / ${number(r.metrics.success_rate)}%` },
    { title: <Tooltip title={t('analytics.interventionsDefinition')}>{t('analytics.interventions')}</Tooltip>, key: 'interventions', align: 'right', width: 180,
      render: (_, r) => `${number(r.metrics.rework_count)} / ${number(r.metrics.completed_takeover_count)}` },
    { title: <Tooltip title={t('analytics.humanWaitDefinition')}>{t('analytics.averageHumanWait')}</Tooltip>, key: 'humanWait', align: 'right', width: 175,
      render: (_, r) => timing(r.metrics.average_human_wait_minutes, r.metrics.human_wait_timing_coverage,
        r.metrics.human_gate_count) },
    { title: <Tooltip title={t('analytics.p90HumanWaitDefinition')}>{t('analytics.p90HumanWait')}</Tooltip>, key: 'p90HumanWait', align: 'right', width: 155,
      render: (_, r) => formatMinutes(r.metrics.p90_average_human_wait_minutes) },
    { title: <Tooltip title={t('analytics.shareDefinition')}>{t('analytics.humanErrors')}</Tooltip>, key: 'humanErrors', align: 'right', width: 145,
      render: (_, r) => countAndShare(r.metrics.human_errors, r.metrics) },
    { title: <Tooltip title={t('analytics.shareDefinition')}>{t('analytics.cancelled')}</Tooltip>, key: 'cancelled', align: 'right', width: 110,
      render: (_, r) => countAndShare(r.metrics.cancelled, r.metrics) },
    { title: <Tooltip title={t('analytics.aiExecutionDefinition')}>{t('analytics.averageAiExecution')}</Tooltip>, key: 'aiExecution', align: 'right', width: 155,
      render: (_, r) => timing(r.metrics.average_ai_execution_minutes, r.metrics.ai_timing_coverage,
        r.metrics.ai_node_count, true) },
    { title: <Tooltip title={t('analytics.shareDefinition')}>{t('analytics.applicationErrors')}</Tooltip>, key: 'applicationErrors', align: 'right', width: 145,
      render: (_, r) => countAndShare(r.metrics.application_errors, r.metrics) },
    { title: t('analytics.outputTokens'), key: 'outputTokens', align: 'right', width: 130,
      render: (_, r) => tokenValue(r.metrics.output_tokens, r) },
    { title: t('analytics.inputTokens'), key: 'inputTokens', align: 'right', width: 130,
      render: (_, r) => tokenValue(r.metrics.input_tokens, r) },
    { title: <Tooltip title={t('analytics.cacheHitDefinition')}>{t('analytics.cacheHit')}</Tooltip>, key: 'cacheHit', align: 'right', width: 130,
      render: (_, r) => tokenValue(r.metrics.cache_hit_tokens, r) },
  ];
  return <>
    <AnalyticsSummary metrics={data.summary} />
    <AnalyticsPeriod period={data.period} />
    <Table<Row> rowKey="key" columns={columns} dataSource={rows} expandable={{ defaultExpandAllRows: true }}
      pagination={false} scroll={{ x: 1930 }} locale={{ emptyText: t('analytics.noTeams') }} />
  </>;
}
