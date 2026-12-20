import { useEffect, useMemo, useRef, useState, type ReactNode } from 'react';
import { Card, Col, List, Row, Space, Typography } from 'antd';
import { useTranslation } from 'react-i18next';
import {
  CheckCircleOutlined,
  ClockCircleOutlined,
  DeploymentUnitOutlined,
  ExclamationCircleOutlined,
  WarningOutlined,
} from '@ant-design/icons';
import { Link } from 'react-router-dom';
import { HeaderActionsPortal } from '@app/shell';
import {
  StatusTag,
  RouterButton,
  usePageNavigation,
  useAuth,
  getRunDetailPath,
  getRunsListPath,
  apiRequest,
  message,
} from '@shared/index';
import { formatDateTimeShortRu } from '@shared/lib/format';
import { getGateDetailPath } from '@shared/lib/runRoutes';
import { useRunPolling } from '@shared/lib/useRunPolling';
import { useRunEventFeed } from '@shared/lib/useRunEventFeed';

const { Text } = Typography;
const numberFormat = new Intl.NumberFormat('ru-RU');
const REFRESH_INTERVAL_MS = 60_000;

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
  to: string;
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
    reason: '',
    observed_at: null,
  },
  recent_runs: [],
  gate_inbox: [],
};

export function OverviewPage(): JSX.Element {
  const { t } = useTranslation();
  const navigation = usePageNavigation();
  const { user } = useAuth();
  const [loading, setLoading] = useState(false);
  const [lastUpdatedAt, setLastUpdatedAt] = useState<string | null>(null);
  const [overview, setOverview] = useState<OverviewData>(() => ({
    ...initialOverview,
    health: { status: 'degraded', reason: t('overview.healthLoading'), observed_at: null },
  }));

  const stream = useRunEventFeed({ view: 'overview' });
  const streamRef = useRef(stream);
  streamRef.current = stream;

  useEffect(() => {
    if (stream.invalidated) {
      setOverview(initialOverview);
      return;
    }
    if (!stream.ready || stream.overview == null) return;
    const data = stream.overview as Partial<OverviewData>;
    setOverview({
      metrics: data.metrics || {},
      health: data.health || { status: 'degraded', reason: t('overview.healthSignalUnavailable'), observed_at: null },
      recent_runs: data.recent_runs || [],
      gate_inbox: data.gate_inbox || [],
    });
    setLoading(false);
    setLastUpdatedAt(new Date().toISOString());
  }, [stream.invalidated, stream.ready, stream.overview, t]);

  useRunPolling(async (signal, reason): Promise<void> => {
    const invalidated = streamRef.current.invalidated;
    const silent = reason === 'poll';
    if (!silent) {
      setLoading(true);
    }
    try {
      const data = await apiRequest<Partial<OverviewData>>('/overview', { signal });
      if (signal.aborted || (streamRef.current.ready && streamRef.current.overview != null)
          || (streamRef.current.invalidated && !invalidated)) return;
      setOverview({
        metrics: data?.metrics || {},
        health: data?.health || { status: 'degraded', reason: t('overview.healthSignalUnavailable'), observed_at: null },
        recent_runs: data?.recent_runs || [],
        gate_inbox: data?.gate_inbox || [],
      });
      setLastUpdatedAt(new Date().toISOString());
    } catch (err) {
      if (!silent && !signal.aborted) {
        message.errorFrom(err, t('overview.loadFailed'));
      }
    } finally {
      if (!signal.aborted) {
        setLoading(false);
      }
    }
  }, [t, stream.scopeKey], { enabled: !stream.ready || stream.overview == null, intervalMs: REFRESH_INTERVAL_MS });

  const metrics = useMemo<Metric[]>(() => {
    const waitingDecision = Number(overview.metrics.awaiting_decision_gates || 0);
    return [
      {
        key: 'active-runs',
        icon: <DeploymentUnitOutlined />,
        label: t('overview.metricActiveRuns'),
        value: formatNumber(overview.metrics.active_runs),
        trend: t('overview.trendActiveRuns'),
        to: getRunsListPath({ status: 'active' }),
      },
      {
        key: 'waiting-gates',
        icon: <ClockCircleOutlined />,
        label: t('overview.metricWaitingGates'),
        value: formatNumber(overview.metrics.waiting_gates),
        trend: t('overview.awaitingDecision', { count: waitingDecision }),
        to: '/gates-inbox?kind=human_approval',
      },
      {
        key: 'failed-runs',
        icon: <ExclamationCircleOutlined />,
        label: t('overview.metricFailedRuns'),
        value: formatNumber(overview.metrics.failed_runs_24h),
        trend: t('overview.trendFailedRuns'),
        to: getRunsListPath({ status: 'failed_group' }),
      },
      {
        key: 'median-gate-wait',
        icon: <ClockCircleOutlined />,
        label: t('overview.metricMedianGateWait'),
        value: formatMinutesCompact(Number(overview.metrics.median_gate_wait_minutes || 0)),
        trend: t('overview.oldestDecisionWaits', { duration: formatMinutesCompact(Number(overview.metrics.oldest_awaiting_decision_gate_minutes || 0)) }),
        to: '/gates-inbox?kind=human_approval',
      },
      {
        key: 'published-flows',
        icon: <CheckCircleOutlined />,
        label: t('overview.metricPublishedFlows'),
        value: formatNumber(overview.metrics.published_flows),
        trend: t('overview.drafts', { count: Number(overview.metrics.draft_flows || 0) }),
        to: '/flows?status=published',
      },
      {
        key: 'audit-events',
        icon: <WarningOutlined />,
        label: t('overview.metricAuditEvents'),
        value: formatNumber(overview.metrics.audit_events_24h),
        trend: t('overview.trendAuditEvents'),
        to: getRunsListPath(),
      },
    ];
  }, [overview.metrics, t]);

  const healthUpdatedAt = overview.health?.observed_at || lastUpdatedAt;

  return (
    <div className="overview-page">
      <HeaderActionsPortal>
        <div className="page-header page-header-controls">
          <Space align="center" size={12}>
            <Text type="secondary">{t('overview.updatedAt', { value: formatDateTime(healthUpdatedAt) })}</Text>
          </Space>
        </div>
      </HeaderActionsPortal>

      <Card className="overview-health-card" loading={loading} size="small">
        <div className={`overview-health-status is-${overview.health?.status || 'degraded'}`}>
          <Space size={10}>
            {resolveHealthIcon(overview.health?.status)}
            <StatusTag value={overview.health?.status || 'degraded'} />
          </Space>
          <Text>{overview.health?.reason || t('overview.healthReasonUnavailable')}</Text>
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
              {...navigation(metric.to)}
            >
              <div className="overview-metric-head">
                <Link className="card-label hg-object-link" to={metric.to}>{metric.label}</Link>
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
            title={t('overview.urgentGates')}
            extra={<RouterButton size="small" type="default" to="/gates-inbox">{t('overview.openInbox')}</RouterButton>}
            loading={loading}
            size="small"
          >
            <List
              size="small"
              itemLayout="horizontal"
              dataSource={overview.gate_inbox}
              locale={{ emptyText: t('overview.noOpenGates') }}
              renderItem={(gate) => (
                <List.Item
                  className="overview-list-item"
                  {...navigation(getGateDetailPath(gate))}
                >
                  <List.Item.Meta
                    title={<Link className="hg-object-link" to={getGateDetailPath(gate)}>{gate.title}</Link>}
                    description={`${shortId(gate.run_id)} · ${gate.role || '—'} · ${t('overview.openedAgo', { duration: formatMinutesCompact(minutesSinceNow(gate.opened_at)) })}`}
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
            title={t('overview.recentRuns')}
            extra={<RouterButton size="small" type="default" to={getRunsListPath()}>{t('overview.viewAll')}</RouterButton>}
            loading={loading}
            size="small"
          >
            <List
              size="small"
              itemLayout="horizontal"
              dataSource={overview.recent_runs}
              locale={{ emptyText: t('overview.noRunsYet') }}
              renderItem={(item) => (
                <List.Item className="overview-list-item" {...navigation(getRunDetailPath(user, item.run_id))}>
                  <List.Item.Meta
                    title={<Link className="hg-object-link" to={getRunDetailPath(user, item.run_id)}>{item.project}</Link>}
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
