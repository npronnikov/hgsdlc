/**
 * AutonomyFlowTable — state-less таблица flow breakdown.
 * Порт дословный render-блока <Card title="Flow breakdown...">...</Card> из pages/Autonomy.jsx.
 */

import { Card, Empty, Table, Tooltip, Typography } from 'antd';
import type { ColumnsType } from 'antd/es/table';
import { ACTUAL_GATES_TOOLTIP, WAIT_TIME_TOOLTIP } from '../../lib/autonomyTableCopy';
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
                  {formatDecimal(row.structural.nodes_avg)} nodes /{' '}
                  {formatDecimal(row.structural.input_gates_avg + row.structural.approval_gates_avg)}{' '}
                  human gates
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
      title: 'Runs',
      key: 'runs',
      width: 180,
      render: (_value: unknown, row: AutonomyFlowRow) => (
        <div className="autonomy-human-load-cell">
          <div className="autonomy-human-load-main">
            {formatInteger(row.successful_runs_current)} runs
          </div>
          <Text className={`autonomy-delta autonomy-delta-${deltaTone(row.delta_successful_runs)}`}>
            {signedValue(row.delta_successful_runs)} runs
          </Text>
          <Text type="secondary">Previous {formatInteger(row.successful_runs_previous)}</Text>
        </div>
      ),
    },
    {
      title: 'Actual gates / run',
      key: 'actual',
      width: 280,
      render: (_value: unknown, row: AutonomyFlowRow) => (
        <Tooltip title={ACTUAL_GATES_TOOLTIP} placement="top">
          <div className="autonomy-human-load-cell">
            <div className="autonomy-human-load-main">
              {buildGateSummary(
                formatDecimal(row.actual.avg_input_gate_instances_per_successful_run),
                formatDecimal(row.actual.avg_approval_gate_instances_per_successful_run),
              )}
            </div>
            <Text type="secondary">
              {buildGateDeltaSummary(
                signedValue(row.actual.delta_avg_input_gate_instances_per_successful_run),
                signedValue(row.actual.delta_avg_approval_gate_instances_per_successful_run),
              )}
            </Text>
          </div>
        </Tooltip>
      ),
    },
    {
      title: 'Wait time',
      key: 'wait_time',
      width: 300,
      render: (_value: unknown, row: AutonomyFlowRow) => (
        <Tooltip title={WAIT_TIME_TOOLTIP} placement="top">
          <div className="autonomy-human-load-cell">
            <div className="autonomy-human-load-main">
              {buildWaitSummary(
                formatMinutes(row.wait_time.avg_input_gate_wait_minutes_per_successful_run),
                formatMinutes(row.wait_time.avg_approval_gate_wait_minutes_per_successful_run),
              )}
            </div>
            <Text type="secondary">
              {buildWaitTotalSummary(
                formatMinutes(row.wait_time.input_gate_wait_minutes_total),
                formatMinutes(row.wait_time.approval_gate_wait_minutes_total),
              )}
            </Text>
          </div>
        </Tooltip>
      ),
    },
    {
      title: 'Rework',
      key: 'rework',
      width: 180,
      render: (_value: unknown, row: AutonomyFlowRow) => (
        <div className="autonomy-risk-cell">
          <div className="autonomy-risk-text autonomy-risk-text-warn">
            {formatInteger(row.rework.rework_requested_count)} reworks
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
      title="Flow breakdown inside the project"
      size="small"
      className="autonomy-table-card autonomy-table-card-screen"
      loading={loading}
    >
      {isEmpty ? (
        <Empty description="No completed production runs for the selected period" />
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
