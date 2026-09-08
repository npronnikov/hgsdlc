import { Button, Table, Tag, Tooltip, Typography } from 'antd';
import type { ColumnsType } from 'antd/es/table';
import { useTranslation } from 'react-i18next';
import type { AnalyticsMember, AnalyticsMetrics, AnalyticsTeam, TeamAnalytics } from '../model/types';
import { AnalyticsSummary } from './AnalyticsSummary';
import { AnalyticsPeriod } from './AnalyticsPeriod';
import { formatMinutes } from '../model/formatMinutes';

interface Row { key: string; name: string; team: AnalyticsTeam; member?: AnalyticsMember; automation?: boolean; metrics: AnalyticsMetrics; children?: Row[] }
export function TeamResults({ data, onMember }: { data: TeamAnalytics; onMember: (team: AnalyticsTeam, member: AnalyticsMember) => void }) {
  const { t, i18n } = useTranslation();
  const number = (v: number | null) => v == null ? '—' : v.toLocaleString(i18n.language);
  const minutes = (v: number | null) => v == null ? '—' : t('analytics.minutesValue', { value: formatMinutes(v) });
  const timing = (value: number | null, coverage: number, total: number) => <Tooltip
    title={t('analytics.timingCoverage', { count: coverage ?? 0, total })}><span tabIndex={0}>{minutes(value)}</span></Tooltip>;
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
    { title: t('analytics.successful'), key: 'successful', align: 'right', width: 100, render: (_, r) => number(r.metrics.successful) },
    { title: <Tooltip title={t('analytics.rateDefinition')}>{t('analytics.successRate')}</Tooltip>, key: 'rate', align: 'right', width: 110,
      render: (_, r) => r.metrics.success_rate == null ? '—' : `${number(r.metrics.success_rate)}%` },
    { title: t('analytics.errors'), key: 'failed', align: 'right', width: 80, render: (_, r) => number(r.metrics.failed) },
    { title: t('analytics.cancelled'), key: 'cancelled', align: 'right', width: 90, render: (_, r) => number(r.metrics.cancelled) },
    { title: <Tooltip title={t('analytics.durationDefinition')}>{t('analytics.duration')}</Tooltip>, key: 'duration', align: 'right', width: 100,
      render: (_, r) => formatMinutes(r.metrics.median_duration_minutes) },
    { title: <Tooltip title={t('analytics.aiExecutionDefinition')}>{t('analytics.averageAiExecution')}</Tooltip>, key: 'aiExecution', align: 'right', width: 155,
      render: (_, r) => timing(r.metrics.average_ai_execution_minutes, r.metrics.ai_timing_coverage,
        r.metrics.successful + r.metrics.failed + r.metrics.cancelled) },
    { title: <Tooltip title={t('analytics.humanWaitDefinition')}>{t('analytics.averageHumanWait')}</Tooltip>, key: 'humanWait', align: 'right', width: 175,
      render: (_, r) => timing(r.metrics.average_human_wait_minutes, r.metrics.human_wait_timing_coverage,
        r.metrics.successful + r.metrics.failed + r.metrics.cancelled) },
    { title: t('analytics.tokens'), key: 'tokens', align: 'right', width: 120, render: (_, r) =>
      <Tooltip title={t('analytics.tokenCoverage', { count: r.metrics.token_coverage, total: r.metrics.successful + r.metrics.failed + r.metrics.cancelled })}>
        <span>{number(r.metrics.known_tokens)}{r.metrics.known_tokens != null && r.metrics.token_coverage < r.metrics.successful + r.metrics.failed + r.metrics.cancelled ? '*' : ''}</span>
      </Tooltip> },
  ];
  return <>
    <AnalyticsSummary metrics={data.summary} />
    <AnalyticsPeriod period={data.period} />
    <Table<Row> rowKey="key" columns={columns} dataSource={rows} expandable={{ defaultExpandAllRows: true }}
      pagination={false} scroll={{ x: 1150 }} locale={{ emptyText: t('analytics.noTeams') }} />
  </>;
}
