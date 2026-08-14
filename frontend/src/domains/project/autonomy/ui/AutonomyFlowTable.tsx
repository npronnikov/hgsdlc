/**
 * AutonomyFlowTable — state-less таблица flow breakdown.
 * Порт дословный render-блока <Card title="Flow breakdown...">...</Card> из pages/Autonomy.jsx.
 */

import { Card, Empty, Table, Tooltip, Typography } from 'antd';
import type { ColumnsType } from 'antd/es/table';
import { useTranslation } from 'react-i18next';
import {
  buildGateSummary,
  buildGateDeltaSummary,
  buildWaitSummary,
  buildWaitTotalSummary,
} from '../../lib/autonomyTableCopy';
import {
  deltaTone,
  formatDecimal,
  formatInteger,
  formatMinutes,
  rankRowClassName,
  signedValue,
} from '../lib';
import type { AutonomyFlowRow } from '../model';

const { Text } = Typography;

const AUTONOMY_FLOWS_PAGE_SIZE = 10;

interface AutonomyFlowTableProps {
  flows: AutonomyFlowRow[];
  loading: boolean;
  isEmpty: boolean;
}

export function AutonomyFlowTable({ flows, loading, isEmpty }: AutonomyFlowTableProps): JSX.Element {
  const { t } = useTranslation();
  const columns: ColumnsType<AutonomyFlowRow> = [
    {
      title: 'Flow',
      dataIndex: 'flow_canonical_name',
      key: 'flow_canonical_name',
      width: 320,
      render: (value: string, row: AutonomyFlowRow, index: number) => (
        <div className="autonomy-rank-cell">
          <div className="autonomy-rank-index">{index + 1}</div>
          <div className="autonomy-rank-main">
            <div className="autonomy-rank-head">
              <div>
                <div className="autonomy-project-name">{value}</div>
                <Text type="secondary">
                  {t('autonomy.nodesCount', {
                    count: Number(formatDecimal(row.structural.nodes_avg)) || 0,
                  })}{' '}/{' '}
                  {t('autonomy.humanGatesCount', {
                    count:
                      Number(formatDecimal(row.structural.input_gates_avg + row.structural.approval_gates_avg)) || 0,
                  })}
                </Text>
              </div>
              <div className="autonomy-score-stack">
                <span className="autonomy-score-value">{row.structural.autonomy_index_pct_avg}%</span>
                <span className="autonomy-score-caption">{row.row_status}</span>
              </div>
            </div>
          </div>
        </div>
      ),
    },
    {
      title: t('autonomy.colRuns'),
      key: 'runs',
      width: 180,
      render: (_value: unknown, row: AutonomyFlowRow) => (
        <div className="autonomy-human-load-cell">
          <div className="autonomy-human-load-main">
            {t('autonomy.runsCount', { count: Number(formatInteger(row.successful_runs_current)) || 0 })}
          </div>
          <Text className={`autonomy-delta autonomy-delta-${deltaTone(row.delta_successful_runs)}`}>
            {t('autonomy.runsCount', { count: Number(signedValue(row.delta_successful_runs)) || 0 })}
          </Text>
          <Text type="secondary">{t('autonomy.previousCount', { count: Number(formatInteger(row.successful_runs_previous)) || 0 })}</Text>
        </div>
      ),
    },
    {
      title: t('autonomy.colActualGates'),
      key: 'actual',
      width: 280,
      render: (_value: unknown, row: AutonomyFlowRow) => (
        <Tooltip title={t('autonomy.actualGatesTooltip')} placement="top">
          <div className="autonomy-human-load-cell">
            <div className="autonomy-human-load-main">
              {buildGateSummary(
                formatDecimal(row.actual.avg_input_gate_instances_per_successful_run),
                formatDecimal(row.actual.avg_approval_gate_instances_per_successful_run),
                t,
              )}
            </div>
            <Text type="secondary">
              {buildGateDeltaSummary(
                signedValue(row.actual.delta_avg_input_gate_instances_per_successful_run),
                signedValue(row.actual.delta_avg_approval_gate_instances_per_successful_run),
                t,
              )}
            </Text>
          </div>
        </Tooltip>
      ),
    },
    {
      title: t('autonomy.waitTime'),
      key: 'wait_time',
      width: 300,
      render: (_value: unknown, row: AutonomyFlowRow) => (
        <Tooltip title={t('autonomy.waitTimeTooltip')} placement="top">
          <div className="autonomy-human-load-cell">
            <div className="autonomy-human-load-main">
              {buildWaitSummary(
                formatMinutes(row.wait_time.avg_input_gate_wait_minutes_per_successful_run),
                formatMinutes(row.wait_time.avg_approval_gate_wait_minutes_per_successful_run),
                t,
              )}
            </div>
            <Text type="secondary">
              {buildWaitTotalSummary(
                formatMinutes(row.wait_time.input_gate_wait_minutes_total),
                formatMinutes(row.wait_time.approval_gate_wait_minutes_total),
                t,
              )}
            </Text>
          </div>
        </Tooltip>
      ),
    },
    {
      title: t('autonomy.rework'),
      key: 'rework',
      width: 180,
      render: (_value: unknown, row: AutonomyFlowRow) => (
        <div className="autonomy-risk-cell">
          <div className="autonomy-risk-text autonomy-risk-text-warn">
            {t('autonomy.reworksCount', { count: Number(formatInteger(row.rework.rework_requested_count)) || 0 })}
          </div>
          <div
            className={`autonomy-risk-text autonomy-delta-${deltaTone(row.rework.delta_rework_requested_count, true)}`}
          >
            {signedValue(row.rework.delta_rework_requested_count)}
          </div>
        </div>
      ),
    },
  ];

  return (
    <Card
      title={t('autonomy.flowBreakdown')}
      size="small"
      className="autonomy-table-card autonomy-table-card-screen"
      loading={loading}
    >
      {isEmpty ? (
        <Empty description={t('autonomy.noCompletedRuns')} />
      ) : (
        <Table<AutonomyFlowRow>
          rowKey="flow_canonical_name"
          columns={columns}
          dataSource={flows}
          size="small"
          pagination={{
            pageSize: AUTONOMY_FLOWS_PAGE_SIZE,
            showSizeChanger: false,
            hideOnSinglePage: true,
          }}
          rowClassName={(_record, index) => rankRowClassName(index, flows.length)}
          scroll={{ x: 1180, y: 'calc(100vh - 460px)' }}
        />
      )}
    </Card>
  );
}
