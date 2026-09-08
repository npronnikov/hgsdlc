import { useEffect, useState } from 'react';
import { Alert, Button, Select, Space, Spin, Tabs, Typography } from 'antd';
import { useLocation, useSearchParams } from 'react-router-dom';
import { useTranslation } from 'react-i18next';
import { HeaderActionsPortal } from '@app/shell';
import { ReloadOutlined } from '@ant-design/icons';
import { useAuth } from '@shared/index';
import { useAnalyticsOptions, useTeamAnalytics } from '../hooks/useAnalyticsData';
import type { AnalyticsMember, AnalyticsTeam } from '../model/types';
import { TeamResults } from './TeamResults';
import { AutonomyResults } from './AutonomyResults';
import { MemberDrawer } from './MemberDrawer';
import './analytics.css';

export function AnalyticsPage() {
  const { t } = useTranslation();
  const { user } = useAuth();
  const { search } = useLocation();
  const requested = new URLSearchParams(search);
  const defaultTeamId = typeof user?.teamId === 'string' && !requested.has('team_id') && !requested.has('project_id')
    ? user.teamId : undefined;
  // Router defaults apply only initially, so clearing the team does not select it again.
  const [params, setParams] = useSearchParams(defaultTeamId ? { team_id: defaultTeamId } : undefined);
  const tab = params.get('tab') === 'autonomy' ? 'autonomy' : 'teams';
  useEffect(() => {
    const next = new URLSearchParams(params);
    next.set('tab', tab);
    if (new URLSearchParams(search).toString() === next.toString()) return;
    setParams(next, { replace: true });
  }, [params, search, setParams, tab]);
  const requestedPeriod = params.get('period') ?? '30d';
  const period = ['7d', '30d', '90d'].includes(requestedPeriod) ? requestedPeriod : '30d';
  const teamId = params.get('team_id') || undefined;
  const projectId = params.get('project_id') || undefined;
  const [selected, setSelected] = useState<{ team: AnalyticsTeam; member: AnalyticsMember; scope: string } | null>(null);
  const [refresh, setRefresh] = useState(0);
  const options = useAnalyticsOptions(refresh);
  const projects = (options.data?.projects ?? []).filter(p => !teamId || p.team_id === teamId);
  const invalid = !!options.data && ((!!teamId && !options.data.teams.some(t => t.id === teamId)) ||
    (!!projectId && !projects.some(p => p.id === projectId)));
  const results = useTeamAnalytics({ period, teamId, projectId }, tab === 'teams' && !!options.data && !invalid, refresh);
  const scope = `${period}:${teamId ?? ''}:${projectId ?? ''}:${tab}:${refresh}`;

  const update = (values: Record<string, string | undefined>) => {
    const next = new URLSearchParams(params);
    for (const [key, value] of Object.entries(values)) { if (value) next.set(key, value); else next.delete(key); }
    setSelected(null);
    setParams(next);
  };
  const error = options.error || results.error;
  return <section className="analytics-page">
    <HeaderActionsPortal>
      <div className="page-header page-header-controls">
        <Button aria-label={t('common.refresh')} icon={<ReloadOutlined />} loading={options.loading || results.loading}
          onClick={() => { setSelected(null); setRefresh(n => n + 1); }}>{t('common.refresh')}</Button>
      </div>
    </HeaderActionsPortal>
    <div className="analytics-heading">
      <div><Typography.Title level={3}>{t('analytics.title')}</Typography.Title>
        <Typography.Text type="secondary">{t('analytics.subtitle')}</Typography.Text></div>
    </div>
    <Space wrap className="analytics-filters" size="middle">
      <label>{t('analytics.period')}<Select aria-label={t('analytics.period')} value={period}
        onChange={value => update({ period: value })} options={[7, 30, 90].map(n => ({ value: `${n}d`, label: t('analytics.days', { count: n }) }))} /></label>
      <label>{t('analytics.team')}<Select aria-label={t('analytics.team')} value={teamId} allowClear showSearch optionFilterProp="label"
        placeholder={t('analytics.allTeams')} loading={options.loading} onChange={value => update({ team_id: value, project_id: undefined })}
        options={(options.data?.teams ?? []).map(team => ({ value: team.id, label: team.name }))} /></label>
      <label>{t('analytics.project')}<Select aria-label={t('analytics.project')} value={projectId} allowClear showSearch optionFilterProp="label"
        placeholder={tab === 'autonomy' ? t('analytics.chooseProject') : t('analytics.allProjects')} loading={options.loading}
        onChange={value => update({ project_id: value })} options={projects.map(p => ({ value: p.id, label: p.name }))} /></label>
    </Space>
    <Tabs activeKey={tab} onChange={value => update({ tab: value })} items={[
      { key: 'teams', label: t('analytics.teamsTab') },
      { key: 'autonomy', label: t('analytics.autonomyTab') },
    ]} />
    {invalid ? <Alert type="error" showIcon message={t('analytics.invalidScope')} /> : error ?
      <Alert type="error" showIcon message={t('analytics.failedLoad')} description={error} /> : options.loading ? <Spin /> :
        tab === 'autonomy' ? <AutonomyResults key={refresh} projectId={projectId} period={period} /> :
          results.loading ? <Spin /> : results.data ? <TeamResults data={results.data}
            onMember={(team, member) => setSelected({ team, member, scope })} /> : null}
    {selected && selected.scope === scope && !error && !invalid && <MemberDrawer
      key={`${scope}:${selected.team.id}:${selected.member.username}`} team={selected.team} member={selected.member}
      filters={{ period, teamId, projectId }} onClose={() => setSelected(null)} />}
  </section>;
}
