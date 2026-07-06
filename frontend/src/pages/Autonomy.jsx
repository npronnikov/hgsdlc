import { useEffect, useMemo, useState } from 'react';
import {
  Alert,
  Card,
  Col,
  Empty,
  Row,
  Segmented,
  Space,
  Table,
  Tooltip,
  Typography,
  } from 'antd';
import { message } from '../ui/notifications.js';
import { useParams } from 'react-router-dom';
import HeaderActionsPortal from '../components/HeaderActionsPortal.jsx';
import { apiRequest } from '../api/request.js';
import {
  ACTUAL_GATES_TOOLTIP,
  WAIT_TIME_TOOLTIP,
  buildGateDeltaSummary,
  buildGateSummary,
  buildWaitSummary,
  buildWaitTotalSummary,
} from '../utils/autonomyTableCopy.js';
import { buildProjectAutonomyCompareLabel } from '../utils/projectAutonomy.js';

const { Text } = Typography;

const numberFormat = new Intl.NumberFormat('ru-RU');
const AUTONOMY_FLOWS_PAGE_SIZE = 10;
const PERIOD_OPTIONS = [
  { key: '7d', label: '7 days' },
  { key: '30d', label: '30 days' },
  { key: '90d', label: '90 days' },
];

function formatInteger(value) {
  return numberFormat.format(value || 0);
}

function formatDecimal(value) {
  const numeric = Number(value || 0);
  return Number.isInteger(numeric) ? `${numeric}` : `${numeric.toFixed(2).replace(/\.?0+$/, '')}`;
}

function formatMinutes(value) {
  const minutes = Number(value || 0);
  if (minutes < 60) {
    return `${formatDecimal(minutes)} min`;
  }
  const hours = Math.floor(minutes / 60);
  const restMinutes = Math.round((minutes % 60) * 100) / 100;
  return restMinutes > 0 ? `${hours} h ${formatDecimal(restMinutes)} min` : `${hours} h`;
}

function signedValue(value, suffix = '') {
  const numeric = Number(value || 0);
  if (numeric === 0) {
    return `0${suffix}`;
  }
  return `${numeric > 0 ? '+' : ''}${formatDecimal(numeric)}${suffix}`;
}

function deltaTone(value, invert = false) {
  const numeric = Number(value || 0);
  if (numeric === 0) {
    return 'neutral';
  }
  const positive = invert ? numeric < 0 : numeric > 0;
  return positive ? 'positive' : 'negative';
}

function rankRowClassName(_, index, total) {
  if (index < 2) {
    return 'autonomy-table-row autonomy-table-row-top';
  }
  if (index >= total - 1) {
    return 'autonomy-table-row autonomy-table-row-bottom';
  }
  return 'autonomy-table-row';
}

export default function Autonomy() {
  const { projectId } = useParams();
  const [selectedPeriodKey, setSelectedPeriodKey] = useState('30d');
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState('');
  const [data, setData] = useState(null);

  useEffect(() => {
    if (!projectId) {
      return undefined;
    }
    let active = true;
    const load = async () => {
      setLoading(true);
      setError('');
      try {
        const response = await apiRequest(`/projects/${projectId}/autonomy?period=${selectedPeriodKey}`);
        if (!active) {
          return;
        }
        setData(response);
      } catch (err) {
        if (!active) {
          return;
        }
        setError(err.message || 'Failed to load autonomy analytics');
        message.error(err.message || 'Failed to load autonomy analytics');
      } finally {
        if (active) {
          setLoading(false);
        }
      }
    };
    load();
    return () => {
      active = false;
    };
  }, [projectId, selectedPeriodKey]);

  const summaryCards = useMemo(() => {
    const summary = data?.summary;
    if (!summary) {
      return [];
    }
    return [
      {
        key: 'weighted-autonomy',
        title: 'Weighted autonomy index',
        value: `${summary.weighted_structural_autonomy_index_pct}%`,
        delta: `${signedValue(summary.delta_weighted_structural_autonomy_index_pp, ' pp')} vs previous period`,
        tone: deltaTone(summary.delta_weighted_structural_autonomy_index_pp),
        context: `${formatInteger(data?.flows?.length || 0)} flows in union view`,
        tooltip: 'Weighted structural autonomy index across the project flow union. Higher value means a larger share of the flow structure can complete without human gates. Delta shows change in percentage points versus the previous period.',
      },
      {
        key: 'input-gates-per-run',
        title: 'Avg input gates per run',
        value: formatDecimal(summary.avg_input_gate_instances_per_successful_run),
        delta: `${signedValue(summary.delta_avg_input_gate_instances_per_successful_run)} vs previous period`,
        tone: deltaTone(summary.delta_avg_input_gate_instances_per_successful_run, true),
        context: `${formatInteger(summary.successful_runs_current)} successful runs`,
        tooltip: 'Average number of human input gate instances per successful run in the selected period. Lower is better. Delta shows how much this average changed versus the previous period.',
      },
      {
        key: 'approval-gates-per-run',
        title: 'Avg approval gates per run',
        value: formatDecimal(summary.avg_approval_gate_instances_per_successful_run),
        delta: `${signedValue(summary.delta_avg_approval_gate_instances_per_successful_run)} vs previous period`,
        tone: deltaTone(summary.delta_avg_approval_gate_instances_per_successful_run, true),
        context: `${formatInteger(summary.successful_runs_previous)} previous successful runs`,
        tooltip: 'Average number of human approval gate instances per successful run in the selected period. Lower is better. Delta shows how much this average changed versus the previous period.',
      },
      {
        key: 'input-wait',
        title: 'Avg input wait per run',
        value: formatMinutes(summary.avg_input_gate_wait_minutes_per_successful_run),
        delta: `${signedValue(summary.delta_avg_input_gate_wait_minutes_per_successful_run, ' min')} vs previous period`,
        tone: deltaTone(summary.delta_avg_input_gate_wait_minutes_per_successful_run, true),
        context: `${formatMinutes(summary.input_gate_wait_minutes_total)} total in period`,
        tooltip: 'Average time successful runs spent waiting at human input gates. Lower is better. Total shows the full accumulated wait time across the selected period. Delta compares the average per run against the previous period.',
      },
      {
        key: 'approval-wait',
        title: 'Avg approval wait per run',
        value: formatMinutes(summary.avg_approval_gate_wait_minutes_per_successful_run),
        delta: `${signedValue(summary.delta_avg_approval_gate_wait_minutes_per_successful_run, ' min')} vs previous period`,
        tone: deltaTone(summary.delta_avg_approval_gate_wait_minutes_per_successful_run, true),
        context: `${formatMinutes(summary.approval_gate_wait_minutes_total)} total in period`,
        tooltip: 'Average time successful runs spent waiting at human approval gates. Lower is better. Total shows the full accumulated wait time across the selected period. Delta compares the average per run against the previous period.',
      },
      {
        key: 'reworks',
        title: 'Reworks',
        value: formatInteger(summary.rework_requested_count),
        delta: `${signedValue(summary.delta_rework_requested_count)} vs previous period`,
        tone: deltaTone(summary.delta_rework_requested_count, true),
        context: 'Count of REWORK_REQUESTED gate events',
        tooltip: 'Total number of rework requests raised by gates in the selected period. Higher value means more runs were sent back for additional work. Delta compares the count with the previous period.',
      },
      {
        key: 'successful-runs',
        title: 'Successful runs',
        value: formatInteger(summary.successful_runs_current),
        delta: `${signedValue(summary.delta_successful_runs)} vs previous period`,
        tone: deltaTone(summary.delta_successful_runs),
        context: `Previous ${formatInteger(summary.successful_runs_previous)}`,
        tooltip: 'Number of successful production runs included in the selected period. This is the base volume used by the per-run averages. Delta compares current successful run count with the previous period.',
      },
      {
        key: 'bypassed-runs',
        title: 'Runs with gates bypassed',
        value: formatInteger(summary.successful_runs_with_gates_bypassed_current),
        delta: `${signedValue(summary.delta_successful_runs_with_gates_bypassed)} vs previous period`,
        tone: deltaTone(summary.delta_successful_runs_with_gates_bypassed, true),
        context: `Previous ${formatInteger(summary.successful_runs_with_gates_bypassed_previous)}`,
        tooltip: 'Number of successful runs where at least one gate was bypassed. This highlights diagnostic or policy exceptions rather than normal autonomous execution. Delta compares the count with the previous period.',
      },
    ];
  }, [data]);

  const flowColumns = useMemo(() => ([
    {
      title: 'Flow',
      dataIndex: 'flow_canonical_name',
      key: 'flow_canonical_name',
      width: 320,
      render: (value, row, index) => (
        <div className="autonomy-rank-cell">
          <div className="autonomy-rank-index">{index + 1}</div>
          <div className="autonomy-rank-main">
            <div className="autonomy-rank-head">
              <div>
                <div className="autonomy-project-name">{value}</div>
                <Text type="secondary">
                  {formatDecimal(row.structural.nodes_avg)} nodes / {formatDecimal(row.structural.input_gates_avg + row.structural.approval_gates_avg)} human gates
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
      render: (_, row) => (
        <div className="autonomy-human-load-cell">
          <div className="autonomy-human-load-main">{formatInteger(row.successful_runs_current)} runs</div>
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
      render: (_, row) => (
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
      render: (_, row) => (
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
      render: (_, row) => (
        <div className="autonomy-risk-cell">
          <div className="autonomy-risk-text autonomy-risk-text-warn">{formatInteger(row.rework.rework_requested_count)} reworks</div>
          <div className={`autonomy-risk-text autonomy-delta-${deltaTone(row.rework.delta_rework_requested_count, true)}`}>
            {signedValue(row.rework.delta_rework_requested_count)}
          </div>
        </div>
      ),
    },
  ]), []);

  const compareLabel = useMemo(() => buildProjectAutonomyCompareLabel(data?.period), [data?.period]);
  const isEmpty = data
    && Number(data?.summary?.successful_runs_current || 0) === 0
    && Number(data?.summary?.successful_runs_previous || 0) === 0;

  return (
    <div className="autonomy-page autonomy-page-focused">
      <HeaderActionsPortal>
        <div className="page-header page-header-controls autonomy-header-actions">
          <Space size={12}>
            <Text type="secondary">{compareLabel}</Text>
            <Segmented
              value={selectedPeriodKey}
              options={PERIOD_OPTIONS.map((period) => ({ label: period.label, value: period.key }))}
              onChange={setSelectedPeriodKey}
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

      <Row gutter={[12, 12]}>
        {summaryCards.map((card) => (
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

      <Card title="Flow breakdown inside the project" size="small" className="autonomy-table-card autonomy-table-card-screen" loading={loading}>
        {isEmpty ? (
          <Empty description="No completed production runs for the selected period" />
        ) : (
          <Table
            rowKey="flow_canonical_name"
            columns={flowColumns}
            dataSource={data?.flows || []}
            size="small"
            pagination={{
              pageSize: AUTONOMY_FLOWS_PAGE_SIZE,
              showSizeChanger: false,
              hideOnSinglePage: true,
            }}
            rowClassName={(_, index) => rankRowClassName(_, index, (data?.flows || []).length)}
            scroll={{ x: 1180, y: 'calc(100vh - 460px)' }}
          />
        )}
      </Card>
    </div>
  );
}
