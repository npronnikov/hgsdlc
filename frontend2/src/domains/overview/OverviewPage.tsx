import { useEffect, useMemo, useState, type ReactNode } from 'react';
import { Button, Card, Col, List, Row, Space, Typography } from 'antd';
import {
  CheckCircleOutlined,
  ClockCircleOutlined,
  DeploymentUnitOutlined,
  ExclamationCircleOutlined,
  WarningOutlined,
} from '@ant-design/icons';
import { useNavigate } from 'react-router-dom';
import { HeaderActionsPortal } from '@app/shell';
import {
  StatusTag,
  useAuth,
  getRunDetailPath,
  getRunsListPath,
  apiRequest,
  message,
} from '@shared/index';
import { formatDateTimeShortRu } from '@shared/lib/format';

const { Text } = Typography;
const numberFormat = new Intl.NumberFormat('ru-RU');
const REFRESH_INTERVAL_MS = 30_000;

/**
 * Перенос frontend/src/pages/Overview.jsx. Дашборд платформы: метрики, здоровье,
 * срочные гейты и последние запуски. Поллинг каждые 30s при видимой вкладке.
 * Тексты и поведение сохранены дословно.
 */

function formatNumber(value: number | null | undefined): string {
  return numberFormat.format(value || 0);
}

function shortId(value: string | null | undefined): string {
  if (!value) {
    return '—';
  }
  return String(value).slice(0, 8);
}

// ru-RU short/short (без секунд) — из shared (R7). В Overview секунды не нужны.
const formatDateTime = formatDateTimeShortRu;

function formatMinutesCompact(totalMinutes: number): string {
  if (!Number.isFinite(totalMinutes) || totalMinutes <= 0) {
    return '< 1m';
  }
  if (totalMinutes < 60) {
    return `${totalMinutes}m`;
  }
  const hours = Math.floor(totalMinutes / 60);
  const minutes = totalMinutes % 60;
  if (hours < 24) {
    return minutes > 0 ? `${hours}h ${minutes}m` : `${hours}h`;
  }
  const days = Math.floor(hours / 24);
  const restHours = hours % 24;
  return restHours > 0 ? `${days}d ${restHours}h` : `${days}d`;
}

function minutesSinceNow(value: string | null | undefined): number {
  if (!value) {
    return 0;
  }
  const parsed = new Date(value);
  if (Number.isNaN(parsed.getTime())) {
    return 0;
  }
  return Math.max(0, Math.floor((Date.now() - parsed.getTime()) / 60000));
}

function resolveHealthIcon(status: string | null | undefined): ReactNode {
  if (status === 'healthy') {
    return <CheckCircleOutlined />;
  }
  if (status === 'blocked') {
    return <ExclamationCircleOutlined />;
  }
  return <WarningOutlined />;
}

interface OverviewMetrics {
  active_runs?: number;
  waiting_gates?: number;
  awaiting_decision_gates?: number;
  published_flows?: number;
  draft_flows?: number;
  audit_events_24h?: number;
  failed_runs_24h?: number;
  median_gate_wait_minutes?: number;
  oldest_awaiting_decision_gate_minutes?: number;
}

interface OverviewHealth {
  status?: string;
  reason?: string;
  observed_at?: string | null;
}

interface OverviewRun {
  run_id: string;
  project?: string;
  flow?: string;
  status?: string;
  created_at?: string;
}

interface OverviewGate {
  run_id: string;
  gate_id: string;
  gate_kind: string;
  status?: string;
  title?: string;
  role?: string;
  opened_at?: string;
}

interface OverviewData {
  metrics: OverviewMetrics;
  health: OverviewHealth;
  recent_runs: OverviewRun[];
  gate_inbox: OverviewGate[];
}

interface Metric {
  key: string;
  icon: ReactNode;
  label: string;
  value: string;
  trend: string;
  onClick: () => void;
}

const initialOverview: OverviewData = {
  metrics: {
    active_runs: 0,
    waiting_gates: 0,
    awaiting_decision_gates: 0,
    published_flows: 0,
    draft_flows: 0,
    audit_events_24h: 0,
    failed_runs_24h: 0,
    median_gate_wait_minutes: 0,
    oldest_awaiting_decision_gate_minutes: 0,
  },
  health: {
    status: 'degraded',
    reason: 'Overview is loading',
    observed_at: null,
  },
  recent_runs: [],
  gate_inbox: [],
};

export function OverviewPage(): JSX.Element {
  const navigate = useNavigate();
  const { user } = useAuth();
  const [loading, setLoading] = useState(false);
  const [lastUpdatedAt, setLastUpdatedAt] = useState<string | null>(null);
  const [overview, setOverview] = useState<OverviewData>(initialOverview);

  const load = async ({ silent = false } = {}): Promise<void> => {
    if (!silent) {
      setLoading(true);
    }
    try {
      const data = await apiRequest<Partial<OverviewData>>('/overview');
      setOverview({
        metrics: data?.metrics || {},
        health: data?.health || { status: 'degraded', reason: 'Health signal is unavailable', observed_at: null },
        recent_runs: data?.recent_runs || [],
        gate_inbox: data?.gate_inbox || [],
      });
      setLastUpdatedAt(new Date().toISOString());
    } catch (err) {
      if (!silent) {
        message.errorFrom(err, 'Failed to load overview');
      }
    } finally {
      if (!silent) {
        setLoading(false);
      }
    }
  };

  useEffect(() => {
    void load();
  }, []);

  useEffect(() => {
    const intervalId = window.setInterval(() => {
      if (document.visibilityState === 'visible') {
        void load({ silent: true });
      }
    }, REFRESH_INTERVAL_MS);

    return () => {
      window.clearInterval(intervalId);
    };
  }, []);

  const metrics = useMemo<Metric[]>(() => {
    const waitingDecision = Number(overview.metrics.awaiting_decision_gates || 0);
    return [
      {
        key: 'active-runs',
        icon: <DeploymentUnitOutlined />,
        label: 'Active Runs',
        value: formatNumber(overview.metrics.active_runs),
        trend: 'Live execution footprint',
        onClick: () => navigate(getRunsListPath({ status: 'active' })),
      },
      {
        key: 'waiting-gates',
        icon: <ClockCircleOutlined />,
        label: 'Waiting Gates',
        value: formatNumber(overview.metrics.waiting_gates),
        trend: `${formatNumber(waitingDecision)} awaiting decision`,
        onClick: () => navigate('/gates-inbox?status=awaiting_decision'),
      },
      {
        key: 'failed-runs',
        icon: <ExclamationCircleOutlined />,
        label: 'Failed Runs (24h)',
        value: formatNumber(overview.metrics.failed_runs_24h),
        trend: 'Includes runtime and publish failures',
        onClick: () => navigate(getRunsListPath({ status: 'failed_group' })),
      },
      {
        key: 'median-gate-wait',
        icon: <ClockCircleOutlined />,
        label: 'Median Gate Wait',
        value: formatMinutesCompact(Number(overview.metrics.median_gate_wait_minutes || 0)),
        trend: `Oldest decision waits ${formatMinutesCompact(Number(overview.metrics.oldest_awaiting_decision_gate_minutes || 0))}`,
        onClick: () => navigate('/gates-inbox?status=awaiting_decision'),
      },
      {
        key: 'published-flows',
        icon: <CheckCircleOutlined />,
        label: 'Published Flows',
        value: formatNumber(overview.metrics.published_flows),
        trend: `${formatNumber(overview.metrics.draft_flows)} drafts`,
        onClick: () => navigate('/flows?status=published'),
      },
      {
        key: 'audit-events',
        icon: <WarningOutlined />,
        label: 'Audit Events (24h)',
        value: formatNumber(overview.metrics.audit_events_24h),
        trend: 'Trace volume across runtime events',
        onClick: () => navigate(getRunsListPath()),
      },
    ];
  }, [navigate, overview.metrics]);

  const healthUpdatedAt = overview.health?.observed_at || lastUpdatedAt;

  return (
    <div className="overview-page">
      <HeaderActionsPortal>
        <div className="page-header page-header-controls">
          <Space align="center" size={12}>
            <Text type="secondary">Updated: {formatDateTime(healthUpdatedAt)}</Text>
          </Space>
        </div>
      </HeaderActionsPortal>

      <Card className="overview-health-card" loading={loading} size="small">
        <div className={`overview-health-status is-${overview.health?.status || 'degraded'}`}>
          <Space size={10}>
            {resolveHealthIcon(overview.health?.status)}
            <StatusTag value={overview.health?.status || 'degraded'} />
          </Space>
          <Text>{overview.health?.reason || 'Health reason is unavailable'}</Text>
        </div>
      </Card>

      <Row gutter={[12, 12]} style={{ marginTop: 12 }}>
        {metrics.map((metric) => (
          <Col key={metric.key} xs={24} sm={12} lg={8} xxl={4}>
            <Card
              className="metric-card metric-card-clickable overview-metric-card"
              loading={loading}
              hoverable
              size="small"
              onClick={metric.onClick}
            >
              <div className="overview-metric-head">
                <Text type="secondary" className="card-label">{metric.label}</Text>
                <span className="overview-metric-icon">{metric.icon}</span>
              </div>
              <div className="metric-value">{metric.value}</div>
              <Text type="secondary">{metric.trend}</Text>
            </Card>
          </Col>
        ))}
      </Row>

      <Row gutter={[12, 12]} style={{ marginTop: 12 }}>
        <Col xs={24} lg={12}>
          <Card
            className="overview-detail-card"
            title="Urgent Gates"
            extra={<Button size="small" type="default" onClick={() => navigate('/gates-inbox?status=awaiting_decision')}>Open inbox</Button>}
            loading={loading}
            size="small"
          >
            <List
              size="small"
              itemLayout="horizontal"
              dataSource={overview.gate_inbox}
              locale={{ emptyText: 'No open gates' }}
              renderItem={(gate) => (
                <List.Item
                  className="overview-list-item"
                  onClick={() => {
                    const gatePath = gate.gate_kind === 'human_input' ? '/gate-input' : '/gate-approval';
                    navigate(`${gatePath}?runId=${gate.run_id}&gateId=${gate.gate_id}&gateKind=${gate.gate_kind}`);
                  }}
                >
                  <List.Item.Meta
                    title={gate.title}
                    description={`${shortId(gate.run_id)} · ${gate.role || '—'} · opened ${formatMinutesCompact(minutesSinceNow(gate.opened_at))} ago`}
                  />
                  <Space>
                    <StatusTag value={gate.gate_kind} />
                    <StatusTag value={gate.status} />
                  </Space>
                </List.Item>
              )}
            />
          </Card>
        </Col>
        <Col xs={24} lg={12}>
          <Card
            className="overview-detail-card"
            title="Recent Runs"
            extra={<Button size="small" type="default" onClick={() => navigate(getRunsListPath())}>View all</Button>}
            loading={loading}
            size="small"
          >
            <List
              size="small"
              itemLayout="horizontal"
              dataSource={overview.recent_runs}
              locale={{ emptyText: 'No runs yet' }}
              renderItem={(item) => (
                <List.Item className="overview-list-item" onClick={() => navigate(getRunDetailPath(user, item.run_id))}>
                  <List.Item.Meta
                    title={item.project}
                    description={`${item.flow || '—'} · ${formatDateTime(item.created_at)}`}
                  />
                  <Space>
                    <StatusTag value={item.status} />
                    <Text className="mono">{shortId(item.run_id)}</Text>
                  </Space>
                </List.Item>
              )}
            />
          </Card>
        </Col>
      </Row>
    </div>
  );
}
