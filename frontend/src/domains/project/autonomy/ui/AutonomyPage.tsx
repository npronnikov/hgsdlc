/**
 * AutonomyPage — thin composer (port of pages/Autonomy.jsx).
 * Хук управляет state, здесь — только header actions + summary cards + flow table.
 */

import { useMemo, useState } from 'react';
import { Alert, Segmented, Space, Typography } from 'antd';
import { useParams } from 'react-router-dom';
import { HeaderActionsPortal } from '@app/shell';
import { buildProjectAutonomyCompareLabel } from '../../lib';
import { useProjectAutonomy } from '../hooks';
import { buildSummaryCards } from '../lib';
import { AutonomySummaryCards } from './AutonomySummaryCards';
import { AutonomyFlowTable } from './AutonomyFlowTable';

const { Text } = Typography;

const PERIOD_OPTIONS = [
  { key: '7d', label: '7 days' },
  { key: '30d', label: '30 days' },
  { key: '90d', label: '90 days' },
];

export function AutonomyPage(): JSX.Element {
  const { projectId } = useParams<{ projectId?: string }>();
  const [selectedPeriodKey, setSelectedPeriodKey] = useState<string>('30d');
  const { data, loading, error } = useProjectAutonomy(projectId, selectedPeriodKey);

  const summaryCards = useMemo(() => buildSummaryCards(data), [data]);
  const compareLabel = useMemo(
    () => buildProjectAutonomyCompareLabel(data?.period ?? null),
    [data?.period],
  );
  const flows = data?.flows || [];
  const isEmpty =
    !!data &&
    Number(data?.summary?.successful_runs_current || 0) === 0 &&
    Number(data?.summary?.successful_runs_previous || 0) === 0;

  return (
    <div className="autonomy-page autonomy-page-focused">
      <HeaderActionsPortal>
        <div className="page-header page-header-controls autonomy-header-actions">
          <Space size={12}>
            <Text type="secondary">{compareLabel}</Text>
            <Segmented
              value={selectedPeriodKey}
              options={PERIOD_OPTIONS.map((period) => ({
                label: period.label,
                value: period.key,
              }))}
              onChange={(value) => setSelectedPeriodKey(String(value))}
            />
          </Space>
        </div>
      </HeaderActionsPortal>

      {error ? (
        <Alert
          type="error"
          showIcon
          message="Failed to load autonomy analytics"
          description={error}
          style={{ marginBottom: 12 }}
        />
      ) : null}

      <AutonomySummaryCards cards={summaryCards} loading={loading} />

      <AutonomyFlowTable flows={flows} loading={loading} isEmpty={isEmpty} />
    </div>
  );
}
