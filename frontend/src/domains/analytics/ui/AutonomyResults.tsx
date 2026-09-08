import { Alert, Empty, Spin } from 'antd';
import { useTranslation } from 'react-i18next';
import { AutonomySummaryCards, AutonomyFlowTable, buildSummaryCards } from '../autonomy';
import { useAnalyticsAutonomy } from '../hooks/useAnalyticsData';
import { AnalyticsPeriod } from './AnalyticsPeriod';

export function AutonomyResults({ projectId, period }: { projectId?: string; period: string }) {
  const { t } = useTranslation();
  const { data, loading, error } = useAnalyticsAutonomy(projectId, period);
  if (!projectId) return <Empty description={t('analytics.chooseProject')} />;
  if (error) return <Alert type="error" showIcon message={t('analytics.failedLoad')} description={error} />;
  if (loading) return <Spin />;
  return <div className="autonomy-page autonomy-page-focused">
    <AnalyticsPeriod period={data?.period} />
    <AutonomySummaryCards cards={buildSummaryCards(data, t)} loading={false} />
    <AutonomyFlowTable flows={data?.flows ?? []} loading={false} isEmpty={!data?.flows?.length} />
  </div>;
}
