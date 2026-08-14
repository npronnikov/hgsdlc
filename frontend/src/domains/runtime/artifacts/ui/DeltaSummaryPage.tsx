/**
 * Перенос frontend/src/pages/DeltaSummary.jsx (79 строк) — 1:1, без изменения контракта.
 *
 * Сетевую загрузку делегирует в hooks/useDeltaSummary.ts (машинная граница ui→api);
 * производные метрики — useMemo, как в v1. В v1 статических data-testid не было —
 * здесь их тоже нет (R9 1:1).
 */

import { useMemo } from 'react';
import { Card, Col, Empty, Row, Typography } from 'antd';
import { useSearchParams } from 'react-router-dom';
import { useTranslation } from 'react-i18next';
import { StatusTag } from '@shared/index';
import { useDeltaSummary } from '../hooks';

const { Title, Text } = Typography;

interface Metric {
  label: string;
  value: string;
}

export function DeltaSummaryPage(): JSX.Element {
  const { t } = useTranslation();
  const [searchParams] = useSearchParams();
  const runId = searchParams.get('runId');
  const { run, artifacts, nodes } = useDeltaSummary(runId);

  const metrics = useMemo<Metric[]>(() => {
    const kinds = (key: string): number => artifacts.filter((item) => item.kind === key).length;
    return [
      { label: 'artifact_versions', value: String(artifacts.length) },
      { label: 'produced', value: String(kinds('produced')) },
      { label: 'mutations', value: String(kinds('mutation')) },
      { label: 'node_executions', value: String(nodes.length) },
    ];
  }, [artifacts, nodes]);

  if (!runId) {
    return <Empty description={t('inbox.addRunIdDeltaSummary')} />;
  }

  return (
    <div>
      <div className="page-header">
        <Title level={3} style={{ margin: 0 }}>{t('inbox.deltaSummaryTitle')}</Title>
      </div>
      <Row gutter={[16, 16]}>
        {metrics.map((item) => (
          <Col xs={24} sm={12} lg={6} key={item.label}>
            <Card className="metric-card">
              <Text className="card-label" type="secondary">{item.label}</Text>
              <div className="metric-value">{item.value}</div>
            </Card>
          </Col>
        ))}
      </Row>
      <Card style={{ marginTop: 16 }}>
        <div>
          <Text className="muted">run_status</Text>
          <div>{run?.status ? <StatusTag value={run.status} /> : '—'}</div>
        </div>
        <div style={{ marginTop: 12 }}>
          <Text className="muted">current_node_id</Text>
          <div>{run?.current_node_id || '—'}</div>
        </div>
      </Card>
    </div>
  );
}

export default DeltaSummaryPage;
