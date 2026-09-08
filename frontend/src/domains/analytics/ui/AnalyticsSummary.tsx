import { Card, Col, Row, Statistic, Typography } from 'antd';
import { useTranslation } from 'react-i18next';
import type { AnalyticsMetrics } from '../model/types';

export function AnalyticsSummary({ metrics: m }: { metrics: AnalyticsMetrics }) {
  const { t } = useTranslation();
  const difference = m.successful - m.previous_successful;
  const rateDifference = m.success_rate == null || m.previous_success_rate == null ? null :
    Math.round((m.success_rate - m.previous_success_rate) * 10) / 10;
  const signed = (n: number) => `${n > 0 ? '+' : ''}${n}`;
  const cards = [
    { title: t('analytics.successful'), value: m.successful, suffix: '', context: t('analytics.previousDelta', { delta: signed(difference), count: m.previous_successful }) },
    { title: t('analytics.successRate'), value: m.success_rate ?? '—', suffix: m.success_rate == null ? '' : '%',
      context: rateDifference == null ? t('analytics.noComparison') : t('analytics.rateDelta', { delta: signed(rateDifference) }) },
    { title: t('analytics.errors'), value: m.failed, suffix: '', context: t('analytics.cancelledCount', { count: m.cancelled }) },
    { title: t('analytics.activeMembers'), value: m.active_members, suffix: '', context: t('analytics.rosterCount', { count: m.current_members }) },
  ];
  return <Row gutter={[12, 12]}>{cards.map(card => <Col key={card.title} xs={24} sm={12} xl={6}>
    <Card size="small" className="metric-card overview-metric-card">
      <Statistic title={card.title} value={card.value} suffix={card.suffix} precision={typeof card.value === 'number' && card.suffix ? 1 : 0} />
      <Typography.Text type="secondary">{card.context}</Typography.Text>
    </Card>
  </Col>)}</Row>;
}
