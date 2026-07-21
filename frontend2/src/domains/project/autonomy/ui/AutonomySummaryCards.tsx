/**
 * AutonomySummaryCards — state-less grid карточек-метрик.
 * Порт дословный render-блока <Row gutter={[12,12]}>...</Row> из pages/Autonomy.jsx.
 */

import { Card, Col, Row, Tooltip, Typography } from 'antd';
import type { SummaryCard } from '../lib';

const { Text } = Typography;

interface AutonomySummaryCardsProps {
  cards: SummaryCard[];
  loading: boolean;
}

export function AutonomySummaryCards({ cards, loading }: AutonomySummaryCardsProps): JSX.Element {
  return (
    <Row gutter={[12, 12]}>
      {cards.map((card) => (
        <Col key={card.key} xs={24} sm={12} lg={8} xl={6}>
          <Tooltip title={card.tooltip} placement="top">
            <Card className="metric-card overview-metric-card autonomy-top-card" size="small" loading={loading}>
              <div className="overview-metric-head">
                <Text type="secondary" className="card-label">{card.title}</Text>
              </div>
              <div className="metric-value">{card.value}</div>
              <Text className={`autonomy-delta autonomy-delta-${card.tone}`}>{card.delta}</Text>
              <div className="autonomy-card-context">
                <Text type="secondary">{card.context}</Text>
              </div>
            </Card>
          </Tooltip>
        </Col>
      ))}
    </Row>
  );
}
