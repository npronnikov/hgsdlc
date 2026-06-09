import React, { useMemo, useState } from 'react';
import {
  Card,
  Col,
  Progress,
  Row,
  Segmented,
  Space,
  Table,
  Typography,
} from 'antd';
import HeaderActionsPortal from '../components/HeaderActionsPortal.jsx';
import { autonomyPeriods } from '../data/autonomyMock.js';
import { buildAutonomyDashboardSnapshot } from '../utils/autonomyDashboard.js';

const { Text } = Typography;

const numberFormat = new Intl.NumberFormat('ru-RU');
const AUTONOMY_FLOWS_PAGE_SIZE = 10;

function formatInteger(value) {
  return numberFormat.format(value || 0);
}

function formatMinutes(value) {
  const minutes = Number(value || 0);
  if (minutes < 60) {
    return `${minutes} min`;
  }
  const hours = Math.floor(minutes / 60);
  const restMinutes = minutes % 60;
  return restMinutes > 0 ? `${hours} h ${restMinutes} min` : `${hours} h`;
}

function signedValue(value, suffix = '') {
  const numeric = Number(value || 0);
  if (numeric === 0) {
    return `0${suffix}`;
  }
  return `${numeric > 0 ? '+' : ''}${numeric}${suffix}`;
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
  const [selectedPeriodKey, setSelectedPeriodKey] = useState(autonomyPeriods[1]?.key || '30d');

  const snapshot = useMemo(() => {
    const selectedPeriod = autonomyPeriods.find((item) => item.key === selectedPeriodKey) || autonomyPeriods[0];
    return buildAutonomyDashboardSnapshot(selectedPeriod);
  }, [selectedPeriodKey]);

  const summaryCards = useMemo(() => ([
    {
      key: 'weighted-autonomy',
      title: 'Weighted autonomy index',
      value: `${snapshot.summary.weightedAutonomyScore}%`,
      delta: `${signedValue(snapshot.summary.deltaWeightedAutonomyScore, ' pp')} vs previous period`,
      tone: deltaTone(snapshot.summary.deltaWeightedAutonomyScore),
      context: `${snapshot.summary.flowCount} flows in project`,
    },
    {
      key: 'human-gates-per-run',
      title: 'Human gates per run',
      value: `${snapshot.summary.avgHumanGatesPerRun}`,
      delta: `${signedValue(snapshot.summary.deltaAvgHumanGatesPerRun)} vs previous period`,
      tone: deltaTone(snapshot.summary.deltaAvgHumanGatesPerRun, true),
      context: `Previous ${snapshot.summary.previousAvgHumanGatesPerRun}`,
    },
    {
      key: 'gate-time',
      title: 'Avg gate time per run',
      value: formatMinutes(snapshot.summary.avgHumanGateMinutesPerRun),
      delta: `${signedValue(snapshot.summary.deltaAvgHumanGateMinutesPerRun, ' min')} vs previous period`,
      tone: deltaTone(snapshot.summary.deltaAvgHumanGateMinutesPerRun, true),
      context: `Previous ${formatMinutes(snapshot.summary.previousAvgHumanGateMinutesPerRun)}`,
    },
    {
      key: 'total-human-time',
      title: 'Total human time',
      value: formatMinutes(snapshot.summary.humanGateMinutes),
      delta: `${snapshot.summary.deltaHumanGateMinutesPct} vs previous period`,
      tone: deltaTone(snapshot.summary.deltaHumanGateMinutes, true),
      context: `Previous ${formatMinutes(snapshot.summary.previousHumanGateMinutes)}`,
    },
    {
      key: 'reworks',
      title: 'Reworks',
      value: formatInteger(snapshot.summary.reworks),
      delta: `${snapshot.summary.deltaReworksPct} vs previous period`,
      tone: deltaTone(snapshot.summary.deltaReworks, true),
      context: `Previous ${formatInteger(snapshot.summary.previousReworks)}`,
    },
    {
      key: 'flow-runs',
      title: 'Flow runs',
      value: formatInteger(snapshot.summary.totalRuns),
      delta: `${snapshot.summary.deltaTotalRunsPct} vs previous period`,
      tone: deltaTone(snapshot.summary.deltaTotalRuns),
      context: `Previous ${formatInteger(snapshot.summary.previousTotalRuns)}`,
    },
  ]), [snapshot.summary]);

  const flowColumns = useMemo(() => ([
    {
      title: 'Flow',
      dataIndex: 'name',
      key: 'name',
      width: 340,
      render: (value, row, index) => {
        const runShare = snapshot.summary.totalRuns > 0
          ? Math.round((row.totalRuns / snapshot.summary.totalRuns) * 100)
          : 0;

        return (
          <div className="autonomy-rank-cell">
            <div className="autonomy-rank-index">{index + 1}</div>
            <div className="autonomy-rank-main">
              <div className="autonomy-rank-head">
                <div>
                  <div className="autonomy-project-name">{value}</div>
                  <Text type="secondary">
                    {row.nodes} nodes / {row.humanGates} gates
                  </Text>
                </div>
                <div className="autonomy-score-stack">
                  <span className="autonomy-score-value">{row.autonomyScore}%</span>
                  <span className="autonomy-score-caption">structural index</span>
                </div>
              </div>
              <div className="autonomy-flow-share">
                <Progress
                  percent={runShare}
                  size="small"
                  showInfo={false}
                  strokeColor="var(--primary)"
                  trailColor="var(--surface-inset)"
                />
                <Text type="secondary">{runShare}% of all runs in period</Text>
              </div>
            </div>
          </div>
        );
      },
    },
    {
      title: 'Adoption in period',
      key: 'runs',
      width: 220,
      render: (_, row) => (
        <div className="autonomy-human-load-cell">
          <div className="autonomy-human-load-main">{formatInteger(row.totalRuns)} runs</div>
          <Text className={`autonomy-delta autonomy-delta-${deltaTone(row.deltaTotalRuns)}`}>
            {signedValue(row.deltaTotalRuns)} runs
          </Text>
          <Text type="secondary">{row.deltaTotalRunsPct} vs previous period</Text>
        </div>
      ),
    },
    {
      title: 'Human effort',
      key: 'human-effort',
      width: 280,
      render: (_, row) => (
        <div className="autonomy-human-load-cell">
          <div className="autonomy-human-load-main">{formatMinutes(row.avgHumanGateMinutesPerRun)} / run</div>
          <Text className={`autonomy-delta autonomy-delta-${deltaTone(row.deltaAvgHumanGateMinutesPerRun, true)}`}>
            {signedValue(row.deltaAvgHumanGateMinutesPerRun, ' min')}
          </Text>
          <Text type="secondary">
            {formatMinutes(row.humanGateMinutes)} total, previous {formatMinutes(row.previousHumanGateMinutes)}
          </Text>
        </div>
      ),
    },
    {
      title: 'Rework',
      key: 'rework',
      width: 200,
      render: (_, row) => (
        <div className="autonomy-risk-cell">
          <div className="autonomy-risk-text autonomy-risk-text-warn">{formatInteger(row.reworks)} reworks</div>
          <div className={`autonomy-risk-text autonomy-delta-${deltaTone(row.deltaReworks, true)}`}>
            {signedValue(row.deltaReworks)}
          </div>
          <Text type="secondary">{row.deltaReworksPct} vs previous period</Text>
        </div>
      ),
    },
  ]), [snapshot.summary.totalRuns]);

  return (
    <div className="autonomy-page autonomy-page-focused">
      <HeaderActionsPortal>
        <div className="page-header page-header-controls autonomy-header-actions">
          <Space size={12}>
            <Text type="secondary">{snapshot.compareLabel}</Text>
            <Segmented
              value={selectedPeriodKey}
              options={autonomyPeriods.map((period) => ({ label: period.label, value: period.key }))}
              onChange={setSelectedPeriodKey}
            />
          </Space>
        </div>
      </HeaderActionsPortal>

      <Row gutter={[12, 12]}>
        {summaryCards.map((card) => (
          <Col key={card.key} xs={24} sm={12} lg={8} xl={8}>
            <Card className="metric-card overview-metric-card autonomy-top-card" size="small">
              <div className="overview-metric-head">
                <Text type="secondary" className="card-label">{card.title}</Text>
              </div>
              <div className="metric-value">{card.value}</div>
              <Text className={`autonomy-delta autonomy-delta-${card.tone}`}>{card.delta}</Text>
              <div className="autonomy-card-context">
                <Text type="secondary">{card.context}</Text>
              </div>
            </Card>
          </Col>
        ))}
      </Row>

      <Card title="Flow breakdown inside the project" size="small" className="autonomy-table-card">
        <Table
          rowKey="id"
          columns={flowColumns}
          dataSource={snapshot.flows}
          size="small"
          pagination={{
            pageSize: AUTONOMY_FLOWS_PAGE_SIZE,
            showSizeChanger: false,
            hideOnSinglePage: true,
          }}
          rowClassName={(_, index) => rankRowClassName(_, index, snapshot.flows.length)}
          scroll={{ x: 1040 }}
        />
      </Card>
    </div>
  );
}
