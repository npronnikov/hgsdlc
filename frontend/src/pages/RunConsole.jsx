import React, { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import {
  Badge,
  Button,
  Card,
  Col,
  Collapse,
  Descriptions,
  Dropdown,
  Empty,
  Input,
  List,
  Modal,
  Row,
  Select,
  Space,
  Switch,
  Table,
  Tabs,
  Tag,
  Timeline,
  Typography,
  message,
} from 'antd';
import {
  BranchesOutlined,
  CheckCircleOutlined,
  ClockCircleOutlined,
  CompressOutlined,
  CloudUploadOutlined,
  CloseCircleOutlined,
  DownOutlined,
  ExpandOutlined,
  EyeInvisibleOutlined,
  EyeOutlined,
  LinkOutlined,
  LoadingOutlined,
  MinusCircleOutlined,
  ReloadOutlined,
  SearchOutlined,
  SyncOutlined,
} from '@ant-design/icons';
import { useNavigate, useSearchParams } from 'react-router-dom';
import HeaderActionsPortal from '../components/HeaderActionsPortal.jsx';
import HeaderBreadcrumbChipsPortal from '../components/HeaderBreadcrumbChipsPortal.jsx';
import StatusTag, { formatStatusLabel } from '../components/StatusTag.jsx';
import HumanGatePanel from '../components/run/HumanGatePanel.jsx';
import LiveGraph from '../components/run/LiveGraph.jsx';
import NodeDetailPanel from '../components/run/NodeDetailPanel.jsx';
import { apiRequest } from '../api/request.js';
import { shouldShowRunConsoleGate } from '../utils/runConsoleGatePolicy.js';

const { Text } = Typography;
const ACTIVE_RUN_STATUSES = ['created', 'running', 'waiting_gate', 'human_takeover', 'waiting_publish', 'publish_failed'];
const FAILED_GROUP_STATUSES = ['failed', 'publish_failed', 'cancelled', 'crashed'];
const RUN_CONSOLE_VIEW_PANELS = [
  { key: 'run', label: 'Run' },
  { key: 'graph', label: 'Graph' },
  { key: 'timeline', label: 'Execution Timeline' },
  { key: 'info', label: 'Information' },
];
const MAX_NOTIFIED_GATES = 20;
const NOTIFIED_GATES_STORAGE_KEY = 'runConsole.notifiedGates';
const INFO_PANEL_HEIGHT_STORAGE_KEY = 'runConsole.infoPanelHeightPx';
const INFO_PANEL_DEFAULT_HEIGHT_RATIO = 0.34;
const INFO_PANEL_MIN_HEIGHT_PX = 220;
const GRAPH_PANEL_MIN_HEIGHT_PX = 260;
const PANEL_RESIZER_HEIGHT_PX = 10;
const RUN_LIST_PAGE_SIZE = 10;
const RUN_LIST_SCROLL_Y_FULL_HEIGHT = 'calc(100dvh - 330px)';

function readNotifiedGatesFromSession() {
  if (typeof window === 'undefined' || !window.sessionStorage) {
    return [];
  }
  try {
    const raw = window.sessionStorage.getItem(NOTIFIED_GATES_STORAGE_KEY);
    if (!raw) {
      return [];
    }
    const parsed = JSON.parse(raw);
    if (!Array.isArray(parsed)) {
      return [];
    }
    return parsed.filter((value) => typeof value === 'string' && value.length > 0);
  } catch (_) {
    return [];
  }
}

function writeNotifiedGatesToSession(keys) {
  if (typeof window === 'undefined' || !window.sessionStorage) {
    return;
  }
  try {
    window.sessionStorage.setItem(NOTIFIED_GATES_STORAGE_KEY, JSON.stringify(keys));
  } catch (_) {
    // ignore session storage errors
  }
}

function hasGateBeenNotified(key) {
  return readNotifiedGatesFromSession().includes(key);
}

function markGateNotified(key) {
  const current = readNotifiedGatesFromSession().filter((item) => item !== key);
  current.push(key);
  const trimmed = current.slice(-MAX_NOTIFIED_GATES);
  writeNotifiedGatesToSession(trimmed);
}

function readStoredInfoPanelHeight() {
  if (typeof window === 'undefined' || !window.localStorage) {
    return null;
  }
  try {
    const raw = window.localStorage.getItem(INFO_PANEL_HEIGHT_STORAGE_KEY);
    const parsed = Number.parseFloat(raw || '');
    if (!Number.isFinite(parsed) || parsed <= 0) {
      return null;
    }
    return parsed;
  } catch (_) {
    return null;
  }
}

function storeInfoPanelHeight(height) {
  if (typeof window === 'undefined' || !window.localStorage || !Number.isFinite(height) || height <= 0) {
    return;
  }
  try {
    window.localStorage.setItem(INFO_PANEL_HEIGHT_STORAGE_KEY, String(Math.round(height)));
  } catch (_) {
    // ignore localStorage errors
  }
}

function formatDate(value) {
  if (!value) {
    return '—';
  }
  return new Intl.DateTimeFormat('ru-RU', {
    dateStyle: 'short',
    timeStyle: 'medium',
  }).format(new Date(value));
}

function formatTokenCount(value) {
  const numeric = Number(value);
  if (!Number.isFinite(numeric)) {
    return '—';
  }
  return new Intl.NumberFormat('en-US').format(numeric);
}

function renderTokenUsageSummary(tokenUsage) {
  if (!tokenUsage) {
    return <Text type="secondary">—</Text>;
  }
  return (
    <Space size={6} wrap>
      <span className="mono">in {formatTokenCount(tokenUsage.input_tokens)}</span>
      <span className="mono">out {formatTokenCount(tokenUsage.output_tokens)}</span>
      <span className="mono">total {formatTokenCount(tokenUsage.total_tokens)}</span>
      {Number(tokenUsage.missing_node_executions || 0) > 0 ? <Tag color="warning">partial</Tag> : null}
    </Space>
  );
}

function resolveRunType(run) {
  if (String(run?.flow_canonical_name || '').startsWith('benchmark:')) {
    return 'benchmark';
  }
  if (run?.debug_mode) {
    return 'debug';
  }
  return 'production';
}

function formatRunIdLabel(run) {
  const runId = run?.run_id || '—';
  return `[${resolveRunType(run)}]: ${runId}`;
}

function resolveRunProjectName(run, projectName) {
  return projectName || run?.project_name || run?.project_id || '—';
}

function resolveWorkflowConfigAgent(run) {
  const snapshot = run?.flow_snapshot;
  if (snapshot && typeof snapshot === 'object' && !Array.isArray(snapshot)) {
    return snapshot.coding_agent || snapshot.codingAgent || '—';
  }
  if (typeof snapshot === 'string' && snapshot.trim()) {
    try {
      const parsed = JSON.parse(snapshot);
      return parsed?.coding_agent || parsed?.codingAgent || '—';
    } catch (_) {
      return '—';
    }
  }
  return run?.coding_agent || '—';
}

function normalizeSearch(value) {
  return String(value || '').trim().toLowerCase();
}

function shortSha(value) {
  if (!value) {
    return '—';
  }
  return String(value).slice(0, 10);
}

function publishStageClass(status) {
  if (status === 'succeeded') return 'is-success';
  if (status === 'failed') return 'is-failed';
  if (status === 'running' || status === 'pending') return 'is-active';
  if (status === 'skipped') return 'is-muted';
  return 'is-default';
}

function publishStageIcon(stageKey, status) {
  if (status === 'running') return <LoadingOutlined />;
  if (status === 'pending') return <SyncOutlined />;
  if (status === 'succeeded') return <CheckCircleOutlined />;
  if (status === 'failed') return <CloseCircleOutlined />;
  if (status === 'skipped') return <MinusCircleOutlined />;
  if (stageKey === 'push') return <CloudUploadOutlined />;
  if (stageKey === 'pr') return <BranchesOutlined />;
  return <SyncOutlined />;
}

function isPublishPhaseVisible(run) {
  return ['waiting_publish', 'publish_failed', 'completed'].includes(run?.status);
}

function publishHeadline(run) {
  if (['created', 'running', 'waiting_gate', 'human_takeover'].includes(run.status)) {
    return 'Publish not started yet';
  }
  if (['failed', 'cancelled', 'crashed'].includes(run.status)) {
    return 'Publish skipped';
  }
  if (run.publish_status === 'failed') {
    return 'Publish failed';
  }
  if (run.publish_status === 'succeeded' && run.publish_mode === 'pr') {
    return 'Published with Pull Request';
  }
  if (run.publish_status === 'succeeded' && run.publish_mode === 'branch') {
    return 'Published to branch';
  }
  if (run.publish_status === 'succeeded' && run.publish_mode === 'direct_push') {
    return 'Published directly to target branch';
  }
  if (run.publish_status === 'succeeded' && run.publish_mode === 'local') {
    return 'Published locally (legacy mode)';
  }
  if (run.publish_status === 'running') {
    return 'Publishing in progress';
  }
  if (run.publish_status === 'pending') {
    return 'Awaiting publish execution';
  }
  return 'Publish pipeline';
}

function publishSubtitle(run) {
  if (['created', 'running', 'waiting_gate', 'human_takeover'].includes(run.status)) {
    return 'Workflow is still in progress. Publish starts after terminal node.';
  }
  if (['failed', 'cancelled', 'crashed'].includes(run.status)) {
    return 'Run ended before publish phase, so publish pipeline was skipped.';
  }
  if (run.publish_mode === 'branch') {
    return 'Runtime prepares final commit and pushes work branch without creating pull request.';
  }
  if (run.publish_mode === 'direct_push') {
    return 'Runtime prepares final commit and pushes HEAD directly to target branch without PR.';
  }
  if (run.publish_mode === 'local') {
    return 'Legacy mode: runtime prepares a final local commit without push and without PR.';
  }
  if (run.publish_mode === 'pr') {
    return 'Runtime prepares final commit, pushes work branch and opens pull request.';
  }
  return 'Publish mode is not set for this run.';
}

function formatAuditValue(value) {
  if (value === null || value === undefined) {
    return '—';
  }
  if (typeof value === 'boolean') {
    return value ? 'true' : 'false';
  }
  if (typeof value === 'number') {
    return String(value);
  }
  if (typeof value === 'string') {
    return value;
  }
  return JSON.stringify(value, null, 2);
}

function prettifyKey(key) {
  return String(key || '')
    .replace(/_/g, ' ')
    .replace(/\b\w/g, (match) => match.toUpperCase());
}

function isPlainObject(value) {
  return value && typeof value === 'object' && !Array.isArray(value);
}

function renderAuditData(value, path = 'root') {
  if (value === null || value === undefined) {
    return <Text type="secondary">—</Text>;
  }

  if (typeof value === 'string') {
    const multiline = value.includes('\n') || value.length > 160;
    return multiline ? <pre className="code-block">{value}</pre> : <span>{value}</span>;
  }

  if (typeof value === 'number' || typeof value === 'boolean') {
    return <span>{String(value)}</span>;
  }

  if (Array.isArray(value)) {
    if (value.length === 0) {
      return <Text type="secondary">—</Text>;
    }
    const allPrimitive = value.every((item) => item === null || ['string', 'number', 'boolean'].includes(typeof item));
    if (allPrimitive) {
      return (
        <List
          size="small"
          dataSource={value}
          renderItem={(item, index) => (
            <List.Item key={`${path}-${index}`}>
              <span>{formatAuditValue(item)}</span>
            </List.Item>
          )}
        />
      );
    }
    return <pre className="code-block">{JSON.stringify(value, null, 2)}</pre>;
  }

  if (isPlainObject(value)) {
    return (
      <Descriptions bordered size="small" column={1}>
        {Object.entries(value).map(([key, nestedValue]) => (
          <Descriptions.Item key={`${path}-${key}`} label={prettifyKey(key)}>
            {renderAuditData(nestedValue, `${path}-${key}`)}
          </Descriptions.Item>
        ))}
      </Descriptions>
    );
  }

  return <pre className="code-block">{JSON.stringify(value, null, 2)}</pre>;
}

function renderAgentInputSection(agentInput) {
  if (!isPlainObject(agentInput)) {
    return null;
  }

  return (
    <Card size="small" title="Agent Input">
      <Descriptions bordered size="small" column={1}>
        <Descriptions.Item label="Start Node">
          {agentInput.startNode ? 'true' : 'false'}
        </Descriptions.Item>
        <Descriptions.Item label="Task">
          {agentInput.task ? <pre className="code-block">{agentInput.task}</pre> : <Text type="secondary">—</Text>}
        </Descriptions.Item>
        <Descriptions.Item label="Request clarification">
          {agentInput.requestClarification
            ? <pre className="code-block">{agentInput.requestClarification}</pre>
            : <Text type="secondary">—</Text>}
        </Descriptions.Item>
        <Descriptions.Item label="Node Instruction">
          {agentInput.nodeInstruction
            ? <pre className="code-block">{agentInput.nodeInstruction}</pre>
            : <Text type="secondary">—</Text>}
        </Descriptions.Item>
        <Descriptions.Item label="Inputs">
          {renderAuditData(agentInput.inputs, 'agent-inputs')}
        </Descriptions.Item>
        <Descriptions.Item label="Expected Results">
          {renderAuditData(agentInput.expectedResults, 'agent-expected')}
        </Descriptions.Item>
      </Descriptions>
    </Card>
  );
}

function renderResolvedContextSection(resolvedContext) {
  if (!Array.isArray(resolvedContext) || resolvedContext.length === 0) {
    return <Text type="secondary">—</Text>;
  }
  return (
    <Space direction="vertical" size={8} style={{ width: '100%' }}>
      {resolvedContext.map((entry, index) => {
        if (!isPlainObject(entry)) {
          return (
            <Card key={`context-${index}`} size="small">
              {renderAuditData(entry, `resolved-context-${index}`)}
            </Card>
          );
        }
        const transferMode = entry.transfer_mode || 'by_ref';
        const inlineTokensApprox = typeof entry.size_tokens_approx === 'number'
          ? entry.size_tokens_approx
          : (typeof entry.size_bytes === 'number' && entry.size_bytes > 0
            ? Math.max(1, Math.round(entry.size_bytes / 4))
            : null);
        return (
          <Card key={`context-${index}`} size="small">
            <Space direction="vertical" size={6} style={{ width: '100%', paddingInline: 6 }}>
              <Space size={8} wrap>
                <Text className="mono">{entry.type || 'unknown'}</Text>
                {'artifact_ref' === entry.type && (
                  <Tag color={transferMode === 'by_value' ? 'gold' : 'blue'}>
                    transfer: {transferMode}
                  </Tag>
                )}
                {entry.artifact_key && <Text className="mono">{entry.artifact_key}</Text>}
              </Space>
              {entry.path && (
                <Text type="secondary" style={{ wordBreak: 'break-all' }}>
                  Path: <span className="mono">{entry.path}</span>
                </Text>
              )}
              {entry.source_node_id && <Text type="secondary">Source node: <span className="mono">{entry.source_node_id}</span></Text>}
              {transferMode === 'by_value' && inlineTokensApprox !== null && (
                <Text type="secondary">
                  Inline size: ~{inlineTokensApprox} tokens
                  {typeof entry.size_bytes === 'number' ? ` (${entry.size_bytes} B)` : ''}
                </Text>
              )}
            </Space>
          </Card>
        );
      })}
    </Space>
  );
}

function renderAuditSections(item) {
  const payload = item.payload || {};
  const sections = [];

  sections.push(
    <Card key="meta" size="small" title="Event">
      <Descriptions bordered size="small" column={1}>
        <Descriptions.Item label="Sequence No">{item.sequence_no}</Descriptions.Item>
        <Descriptions.Item label="Event Type">{item.event_type}</Descriptions.Item>
        <Descriptions.Item label="Time">{formatDate(item.event_time)}</Descriptions.Item>
        <Descriptions.Item label="Actor">{item.actor_id || item.actor_type}</Descriptions.Item>
        <Descriptions.Item label="Node Execution Id">{item.node_execution_id || '—'}</Descriptions.Item>
        <Descriptions.Item label="Gate Id">{item.gate_id || '—'}</Descriptions.Item>
      </Descriptions>
    </Card>,
  );

  if (payload.agent_input) {
    sections.push(<div key="agent-input">{renderAgentInputSection(payload.agent_input)}</div>);
  }

  if (payload.rendered_prompt) {
    sections.push(
      <Card key="prompt" size="small" title="Prompt Package">
        <pre className="code-block">{payload.rendered_prompt}</pre>
      </Card>,
    );
  }

  if (payload.resolved_context) {
    sections.push(
      <Card key="context" size="small" title="Resolved Context">
        {renderResolvedContextSection(payload.resolved_context)}
      </Card>,
    );
  }

  if (payload.runtime_files) {
    sections.push(
      <Card key="runtime-files" size="small" title="Runtime Files">
        {renderAuditData(payload.runtime_files, 'runtime-files')}
      </Card>,
    );
  }

  const remainingPayload = Object.fromEntries(
    Object.entries(payload).filter(([key]) => !['agent_input', 'rendered_prompt', 'resolved_context', 'runtime_files'].includes(key)),
  );

  if (Object.keys(remainingPayload).length > 0) {
    sections.push(
      <Card key="details" size="small" title="Details">
        {renderAuditData(remainingPayload, 'remaining-payload')}
      </Card>,
    );
  }

  return <Space direction="vertical" size={12} style={{ width: '100%' }}>{sections}</Space>;
}

function AuditTab({ runId, nodes, preFilterNodeId }) {
  const [events, setEvents] = useState([]);
  const [filterNodeId, setFilterNodeId] = useState(undefined);
  const [filterEventType, setFilterEventType] = useState(undefined);
  const [filterActorType, setFilterActorType] = useState(undefined);
  const [expandedEventKeys, setExpandedEventKeys] = useState([]);
  const [nextCursor, setNextCursor] = useState(null);
  const [hasMore, setHasMore] = useState(false);
  const [loading, setLoading] = useState(false);

  const nodeOptions = useMemo(() => {
    const seen = new Map();
    for (const n of nodes) {
      if (n.node_execution_id && !seen.has(n.node_execution_id)) {
        seen.set(n.node_execution_id, { value: n.node_execution_id, label: `${n.node_id} #${n.attempt_no}` });
      }
    }
    return Array.from(seen.values());
  }, [nodes]);

  useEffect(() => {
    setFilterNodeId(preFilterNodeId || undefined);
  }, [preFilterNodeId]);

  const fetchEvents = async (cursor) => {
    setLoading(true);
    try {
      const params = new URLSearchParams();
      if (filterNodeId) params.set('nodeExecutionId', filterNodeId);
      if (filterEventType) params.set('eventType', filterEventType);
      if (filterActorType) params.set('actorType', filterActorType);
      if (cursor) params.set('cursor', String(cursor));
      params.set('limit', '50');
      const data = await apiRequest(`/runs/${runId}/audit/query?${params.toString()}`);
      if (cursor) {
        setEvents((prev) => [...prev, ...(data.events || [])]);
      } else {
        setEvents(data.events || []);
      }
      setNextCursor(data.next_cursor || null);
      setHasMore(data.has_more || false);
    } catch (err) {
      message.error(err.message || 'Failed to load audit');
    } finally {
      setLoading(false);
    }
  };

  useEffect(() => {
    fetchEvents(null);
  }, [runId, filterNodeId, filterEventType, filterActorType]);

  useEffect(() => {
    setExpandedEventKeys([]);
  }, [runId, filterNodeId, filterEventType, filterActorType]);

  const columns = [
    {
      title: 'Event',
      dataIndex: 'event_type',
      key: 'event_type',
      render: (value) => <Text strong>{value || '—'}</Text>,
    },
    {
      title: 'Status',
      dataIndex: 'actor_type',
      key: 'actor_type',
      width: 130,
      render: (value) => <StatusTag value={value || '—'} />,
    },
    {
      title: 'Sequence',
      dataIndex: 'sequence_no',
      key: 'sequence_no',
      width: 120,
      align: 'left',
      render: (value) => <span className="mono">{value ?? '—'}</span>,
    },
    {
      title: 'Time',
      dataIndex: 'event_time',
      key: 'event_time',
      width: 180,
      render: (value) => <span className="mono">{formatDate(value)}</span>,
    },
  ];

  return (
    <div>
      <Space wrap style={{ marginBottom: 12 }}>
        <Select
          allowClear
          placeholder="Node execution"
          value={filterNodeId}
          onChange={setFilterNodeId}
          options={nodeOptions}
          style={{ minWidth: 180 }}
        />
        <Select
          allowClear
          placeholder="Event type"
          value={filterEventType}
          onChange={setFilterEventType}
          style={{ minWidth: 180 }}
          options={[
            { value: 'prompt_package_built', label: 'prompt_package_built' },
            { value: 'agent_invocation_started', label: 'agent_invocation_started' },
            { value: 'agent_invocation_finished', label: 'agent_invocation_finished' },
            { value: 'command_invocation_started', label: 'command_invocation_started' },
            { value: 'command_invocation_finished', label: 'command_invocation_finished' },
            { value: 'gate_opened', label: 'gate_opened' },
            { value: 'gate_approved', label: 'gate_approved' },
            { value: 'gate_rework_requested', label: 'gate_rework_requested' },
            { value: 'gate_input_submitted', label: 'gate_input_submitted' },
            { value: 'node_execution_started', label: 'node_execution_started' },
            { value: 'node_execution_succeeded', label: 'node_execution_succeeded' },
            { value: 'node_execution_failed', label: 'node_execution_failed' },
          ]}
        />
        <Select
          allowClear
          placeholder="Actor type"
          value={filterActorType}
          onChange={setFilterActorType}
          style={{ minWidth: 120 }}
          options={[
            { value: 'system', label: 'System' },
            { value: 'human', label: 'Human' },
            { value: 'agent', label: 'Agent' },
          ]}
        />
      </Space>
      {events.length === 0 && !loading ? (
        <Empty description="No audit events" />
      ) : (
        <Table
          size="small"
          rowKey="event_id"
          loading={loading}
          columns={columns}
          dataSource={events}
          pagination={false}
          expandable={{
            expandedRowRender: (record) => renderAuditSections(record),
            expandedRowKeys: expandedEventKeys,
            onExpand: (expanded, record) => {
              setExpandedEventKeys(expanded ? [record.event_id] : []);
            },
          }}
        />
      )}
      {hasMore && (
        <Button
          style={{ marginTop: 12 }}
          onClick={() => fetchEvents(nextCursor)}
          loading={loading}
        >
          Load more
        </Button>
      )}
    </div>
  );
}

function RunListView({ navigate, initialStatusFilter, initialProjectFilter, initialSearchText }) {
  const [runs, setRuns] = useState([]);
  const [projects, setProjects] = useState([]);
  const [loading, setLoading] = useState(false);
  const [searchText, setSearchText] = useState(initialSearchText || '');
  const [statusFilter, setStatusFilter] = useState(initialStatusFilter || null);
  const [projectFilter, setProjectFilter] = useState(initialProjectFilter || null);

  const load = async () => {
    setLoading(true);
    try {
      const [runsData, projectsData] = await Promise.all([
        apiRequest('/runs?limit=200'),
        apiRequest('/projects'),
      ]);
      setRuns(runsData || []);
      setProjects(projectsData || []);
    } catch (err) {
      message.error(err.message || 'Failed to load latest runs');
    } finally {
      setLoading(false);
    }
  };

  useEffect(() => {
    load();
  }, []);

  const projectNames = useMemo(() => {
    const next = new Map();
    for (const project of projects) {
      next.set(project.id, project.name);
    }
    return next;
  }, [projects]);

  const rows = useMemo(() => {
    const query = normalizeSearch(searchText);
    return runs
      .map((run) => ({
        ...run,
        project_name: projectNames.get(run.project_id) || run.project_id || '—',
      }))
      .filter((run) => {
        if (statusFilter === 'active' && !ACTIVE_RUN_STATUSES.includes(run.status)) {
          return false;
        }
        if (statusFilter === 'failed_group' && !FAILED_GROUP_STATUSES.includes(run.status)) {
          return false;
        }
        if (statusFilter && !['active', 'failed_group'].includes(statusFilter) && run.status !== statusFilter) {
          return false;
        }
        if (projectFilter && run.project_id !== projectFilter) {
          return false;
        }
        if (!query) {
          return true;
        }
        const searchable = [
          run.run_id,
          run.project_name,
          run.target_branch,
          run.flow_canonical_name,
          run.status,
          run.publish_status,
          run.current_node_id,
        ]
          .filter(Boolean)
          .join(' ')
          .toLowerCase();
        return searchable.includes(query);
      });
  }, [projectFilter, projectNames, runs, searchText, statusFilter]);

  const statusOptions = useMemo(() => {
    const set = new Set(runs.map((run) => run.status).filter(Boolean));
    return [
      { value: 'active', label: 'Active (created/running/waiting)' },
      { value: 'failed_group', label: 'Failed Group (failed/publish_failed/cancelled)' },
      ...Array.from(set).map((value) => ({ value, label: formatStatusLabel(value) })),
    ];
  }, [runs]);

  const projectOptions = useMemo(() => projects.map((project) => ({
    value: project.id,
    label: project.name,
  })), [projects]);

  const stats = useMemo(() => {
    const total = rows.length;
    const active = rows.filter((run) => ACTIVE_RUN_STATUSES.includes(run.status)).length;
    const waitingGate = rows.filter((run) => run.status === 'waiting_gate').length;
    const publishFailed = rows.filter((run) => run.status === 'publish_failed').length;
    const completed = rows.filter((run) => run.status === 'completed').length;
    return {
      total,
      active,
      waitingGate,
      publishFailed,
      completed,
    };
  }, [rows]);

  const columns = [
    {
      title: 'Run',
      key: 'run',
      render: (_, run) => {
        const projectName = resolveRunProjectName(run);
        return (
          <div className="run-console-run-cell">
            <div className="run-console-run-main mono">{formatRunIdLabel(run)}</div>
            <div className="run-console-run-meta">
              <span className="mono">{run.flow_canonical_name || '—'}</span>
              <span>{projectName}</span>
            </div>
          </div>
        );
      },
    },
    {
      title: 'Started',
      dataIndex: 'created_at',
      key: 'created_at',
      width: 180,
      responsive: ['md'],
      render: (value) => <span className="mono">{formatDate(value)}</span>,
    },
    {
      title: 'Project',
      dataIndex: 'project_name',
      key: 'project_name',
      width: 220,
      responsive: ['xl'],
    },
    {
      title: 'Branch',
      dataIndex: 'target_branch',
      key: 'target_branch',
      width: 140,
      responsive: ['lg'],
      render: (value) => <span className="mono">{value || '—'}</span>,
    },
    {
      title: 'Node',
      dataIndex: 'current_node_id',
      key: 'current_node_id',
      width: 170,
      responsive: ['xl'],
      render: (value) => <span className="mono">{value || '—'}</span>,
    },
    {
      title: 'Status',
      dataIndex: 'status',
      key: 'status',
      width: 140,
      render: (value) => <StatusTag value={value} />,
    },
    {
      title: 'Publish',
      dataIndex: 'publish_status',
      key: 'publish_status',
      width: 140,
      responsive: ['lg'],
      render: (value) => value ? <StatusTag value={value} /> : '—',
    },
  ];

  return (
    <div className="cards-page run-console-page">
      <HeaderActionsPortal>
        <div className="page-header page-header-controls run-console-header">
          <Space wrap className="run-console-list-controls">
            <Input
              allowClear
              value={searchText}
              onChange={(event) => setSearchText(event.target.value)}
              placeholder="Search run id, flow, branch, node"
              prefix={<SearchOutlined />}
              style={{ width: 320 }}
            />
            <Select
              allowClear
              value={statusFilter}
              onChange={(value) => setStatusFilter(value || null)}
              options={statusOptions}
              placeholder="Status"
              optionFilterProp="label"
              style={{ width: 180 }}
            />
            <Select
              allowClear
              value={projectFilter}
              onChange={(value) => setProjectFilter(value || null)}
              options={projectOptions}
              placeholder="Project"
              optionFilterProp="label"
              style={{ width: 220 }}
            />
            <Button onClick={load} loading={loading} icon={<ReloadOutlined />}>Refresh</Button>
          </Space>
        </div>
      </HeaderActionsPortal>

      <div className="run-console-summary-grid">
        <Card className="run-console-summary-card" hoverable size="small">
          <div className="card-label">Total Runs</div>
          <div className="run-console-summary-value">{stats.total}</div>
        </Card>
        <Card className="run-console-summary-card run-console-summary-card-active" hoverable size="small">
          <div className="card-label">Active</div>
          <div className="run-console-summary-value">{stats.active}</div>
        </Card>
        <Card className="run-console-summary-card run-console-summary-card-waiting" hoverable size="small">
          <div className="card-label">Waiting Gate</div>
          <div className="run-console-summary-value">{stats.waitingGate}</div>
        </Card>
        <Card className="run-console-summary-card run-console-summary-card-failed" hoverable size="small">
          <div className="card-label">Publish Failed</div>
          <div className="run-console-summary-value">{stats.publishFailed}</div>
        </Card>
        <Card className="run-console-summary-card run-console-summary-card-success" hoverable size="small">
          <div className="card-label">Completed</div>
          <div className="run-console-summary-value">{stats.completed}</div>
        </Card>
      </div>

      <Card className="run-console-list-table-card run-console-list-table-card--full-height">
        {rows.length === 0 ? (
          <Empty description="No runs match current filters" />
        ) : (
          <Table
            rowKey="run_id"
            loading={loading}
            columns={columns}
            dataSource={rows}
            tableLayout="fixed"
            sticky
            scroll={{ x: 1100, y: RUN_LIST_SCROLL_Y_FULL_HEIGHT }}
            pagination={{ pageSize: RUN_LIST_PAGE_SIZE, showSizeChanger: false, hideOnSinglePage: true }}
            rowClassName={(record) => `run-console-row run-console-row-${record.status || 'unknown'}`}
            onRow={(record) => ({
              onClick: () => {
                if (record.debug_mode && record.flow_canonical_name) {
                  navigate(`/flow-debug?flowId=${encodeURIComponent(record.flow_canonical_name)}&runId=${record.run_id}`);
                  return;
                }
                navigate(`/run-console?runId=${record.run_id}`);
              },
              style: { cursor: 'pointer' },
            })}
          />
        )}
      </Card>
    </div>
  );
}

const FINISHED_STATUSES = ['succeeded', 'failed', 'cancelled'];
const ACTIVE_STATUSES = ['running', 'waiting_gate'];

function nodeTimelineColor(status) {
  if (status === 'succeeded') return '#16a34a';
  if (status === 'failed') return '#dc2626';
  if (ACTIVE_STATUSES.includes(status)) return '#2563eb';
  if (status === 'created') return '#94a3b8';
  if (status === 'cancelled') return '#64748b';
  return '#d4d4d8';
}

function nodeTimelineIcon(status) {
  if (status === 'succeeded') return <CheckCircleOutlined style={{ fontSize: 12 }} />;
  if (status === 'failed') return <CloseCircleOutlined style={{ fontSize: 12 }} />;
  if (status === 'running') return <LoadingOutlined style={{ fontSize: 12 }} />;
  if (status === 'waiting_gate') return <SyncOutlined style={{ fontSize: 12 }} />;
  if (status === 'cancelled') return <MinusCircleOutlined style={{ fontSize: 12 }} />;
  return <ClockCircleOutlined style={{ fontSize: 12 }} />;
}

function formatDuration(totalSeconds) {
  const safeSeconds = Math.max(0, Number.isFinite(totalSeconds) ? Math.floor(totalSeconds) : 0);
  const hours = Math.floor(safeSeconds / 3600);
  const minutes = Math.floor((safeSeconds % 3600) / 60);
  const seconds = safeSeconds % 60;
  if (hours > 0) {
    return `${hours}:${String(minutes).padStart(2, '0')}:${String(seconds).padStart(2, '0')}`;
  }
  return `${minutes}:${String(seconds).padStart(2, '0')}`;
}

function formatNodeExecutionDuration(exec, nowTimestamp) {
  const startedAt = exec?.started_at ? new Date(exec.started_at).getTime() : NaN;
  if (!Number.isFinite(startedAt)) {
    return '—';
  }
  const finishedAt = exec?.finished_at ? new Date(exec.finished_at).getTime() : NaN;
  const effectiveEnd = Number.isFinite(finishedAt) ? finishedAt : nowTimestamp;
  const diffMs = Math.max(0, effectiveEnd - startedAt);
  return formatDuration(diffMs / 1000);
}

function NodeLogTab({ runId, nodeExecutionId }) {
  const [logContent, setLogContent] = useState('');
  const [offset, setOffset] = useState(0);
  const [running, setRunning] = useState(true);
  const preRef = useRef(null);
  const autoScroll = useRef(true);

  const handleScroll = () => {
    const el = preRef.current;
    if (!el) return;
    const atBottom = el.scrollHeight - el.scrollTop - el.clientHeight < 40;
    autoScroll.current = atBottom;
  };

  useEffect(() => {
    setLogContent('');
    setOffset(0);
    setRunning(true);
    autoScroll.current = true;
  }, [nodeExecutionId]);

  useEffect(() => {
    if (!nodeExecutionId) return undefined;
    let cancelled = false;
    const poll = async () => {
      if (cancelled) return;
      try {
        const data = await apiRequest(
          `/runs/${runId}/nodes/${nodeExecutionId}/log?offset=${offset}`
        );
        if (cancelled) return;
        if (data.content) {
          setLogContent((prev) => prev + data.content);
        }
        setOffset(data.offset);
        setRunning(data.running);
      } catch (_) { /* ignore polling errors */ }
    };
    poll();
    const timerId = window.setInterval(poll, running ? 1500 : 5000);
    return () => { cancelled = true; window.clearInterval(timerId); };
  }, [runId, nodeExecutionId, offset, running]);

  useEffect(() => {
    if (autoScroll.current && preRef.current) {
      preRef.current.scrollTop = preRef.current.scrollHeight;
    }
  }, [logContent]);

  if (!nodeExecutionId) {
    return <Empty description="Select a node in the timeline" />;
  }

  return (
    <pre
      ref={preRef}
      onScroll={handleScroll}
      className="node-log-pre"
    >
      {logContent || (running ? 'Waiting for output...' : 'Log is empty.')}
    </pre>
  );
}

function RunDetailView({ runId }) {
  const [run, setRun] = useState(null);
  const [nodes, setNodes] = useState([]);
  const [projects, setProjects] = useState([]);
  const [runtimeSettings, setRuntimeSettings] = useState(null);
  const [auditEventsCount, setAuditEventsCount] = useState(0);
  const [loading, setLoading] = useState(false);
  const [recovering, setRecovering] = useState(false);
  const [selectedNodeId, setSelectedNodeId] = useState(null);
  const [selectedNodeExecutionId, setSelectedNodeExecutionId] = useState(null);
  const [infoScope, setInfoScope] = useState('flow');
  const [detailTabKey, setDetailTabKey] = useState('run-info');
  const [centerTab, setCenterTab] = useState('graph');
  const [visiblePanels, setVisiblePanels] = useState(['run', 'graph', 'timeline', 'info']);
  const [isGraphFullscreen, setIsGraphFullscreen] = useState(false);
  const [isInfoFullscreen, setIsInfoFullscreen] = useState(false);
  const [isTimelineFullscreen, setIsTimelineFullscreen] = useState(false);
  const [infoPanelHeightPx, setInfoPanelHeightPx] = useState(() => readStoredInfoPanelHeight());
  const [isInfoPanelResizing, setIsInfoPanelResizing] = useState(false);
  const [nowTimestamp, setNowTimestamp] = useState(() => Date.now());
  const notificationPermissionRequestedRef = useRef(false);
  const centerColumnRef = useRef(null);
  const graphPanelRef = useRef(null);
  const infoPanelRef = useRef(null);
  const timelinePanelRef = useRef(null);

  const clampInfoPanelHeight = useCallback((height) => {
    const containerHeight = centerColumnRef.current?.clientHeight || 0;
    if (!Number.isFinite(height)) {
      return INFO_PANEL_MIN_HEIGHT_PX;
    }
    if (containerHeight <= 0) {
      return Math.max(INFO_PANEL_MIN_HEIGHT_PX, Math.round(height));
    }
    const rawMax = containerHeight - GRAPH_PANEL_MIN_HEIGHT_PX - PANEL_RESIZER_HEIGHT_PX;
    const minHeight = Math.min(INFO_PANEL_MIN_HEIGHT_PX, Math.max(120, rawMax));
    const maxHeight = Math.max(minHeight, rawMax);
    return Math.min(maxHeight, Math.max(minHeight, Math.round(height)));
  }, []);

  const load = async ({ silent = false, includeRuntimeSettings = true } = {}) => {
    if (!runId) {
      return;
    }
    setLoading(true);
    try {
      const settingsRequest = includeRuntimeSettings
        ? apiRequest('/settings/runtime')
        : Promise.resolve(null);
      const [runResult, nodeResult, settingsResult, auditResult] = await Promise.allSettled([
        apiRequest(`/runs/${runId}`),
        apiRequest(`/runs/${runId}/nodes`),
        settingsRequest,
        apiRequest(`/runs/${runId}/audit`),
      ]);

      const errors = [];
      if (runResult.status === 'fulfilled') {
        setRun(runResult.value);
      } else {
        errors.push(runResult.reason);
      }

      if (nodeResult.status === 'fulfilled') {
        setNodes(nodeResult.value || []);
      } else {
        errors.push(nodeResult.reason);
      }

      if (includeRuntimeSettings) {
        if (settingsResult.status === 'fulfilled') {
          setRuntimeSettings(settingsResult.value || null);
        } else {
          errors.push(settingsResult.reason);
        }
      }

      if (auditResult.status === 'fulfilled') {
        setAuditEventsCount(Array.isArray(auditResult.value) ? auditResult.value.length : 0);
      } else {
        errors.push(auditResult.reason);
      }

      const expectedFailures = includeRuntimeSettings ? 4 : 3;
      if (!silent && errors.length === expectedFailures) {
        message.error(errors[0]?.message || 'Failed to load run');
      }
    } finally {
      setLoading(false);
    }
  };

  useEffect(() => {
    if (runId) {
      localStorage.setItem('lastRunId', runId);
    }
    notificationPermissionRequestedRef.current = false;
    setSelectedNodeId(null);
    setSelectedNodeExecutionId(null);
    setInfoScope('flow');
    setDetailTabKey('run-info');
    setCenterTab('graph');
    setVisiblePanels(['run', 'graph', 'timeline', 'info']);
    load();
  }, [runId]);

  useEffect(() => {
    let cancelled = false;
    apiRequest('/projects')
      .then((data) => {
        if (!cancelled) {
          setProjects(data || []);
        }
      })
      .catch(() => {});
    return () => {
      cancelled = true;
    };
  }, []);

  useEffect(() => {
    const gate = run?.current_gate;
    const gateId = gate?.gate_id;
    if (!runId || !gateId) {
      return;
    }
    const gateNotificationKey = `${runId}:${gateId}`;
    if (hasGateBeenNotified(gateNotificationKey)) {
      return;
    }
    markGateNotified(gateNotificationKey);
    const title = gate.gate_kind === 'human_input' ? 'Human Input Gate opened' : 'Human Approval Gate opened';
    const body = gate.payload?.user_instructions
      ? String(gate.payload.user_instructions).slice(0, 160)
      : `Node: ${gate.node_id || 'unknown'}`;
    message.info({
      key: `run-${runId}-gate-${gateId}`,
      content: `${title}. ${body}`,
      duration: 6,
    });
    if (typeof window === 'undefined' || !('Notification' in window)) {
      return;
    }
    const notify = () => {
      try {
        new Notification(title, { body, tag: `run-${runId}-gate-${gateId}` });
      } catch (_) {
        // ignore browser notification errors
      }
    };
    if (window.Notification.permission === 'granted') {
      notify();
      return;
    }
    if (window.Notification.permission === 'default' && !notificationPermissionRequestedRef.current) {
      notificationPermissionRequestedRef.current = true;
      window.Notification.requestPermission()
        .then((permission) => {
          if (permission === 'granted') {
            notify();
          }
        })
        .catch(() => {});
    }
  }, [run?.current_gate, runId]);

  useEffect(() => {
    if (!runId) {
      return undefined;
    }
    if (run && !ACTIVE_RUN_STATUSES.includes(run.status)) {
      return undefined;
    }
    const timerId = window.setInterval(() => {
      load({ silent: true, includeRuntimeSettings: false });
    }, 2000);
    return () => window.clearInterval(timerId);
  }, [runId, run?.status]);

  useEffect(() => {
    const hasActiveExecution = nodes.some((exec) => ACTIVE_STATUSES.includes(exec.status));
    if (!hasActiveExecution) {
      return undefined;
    }
    const timerId = window.setInterval(() => {
      setNowTimestamp(Date.now());
    }, 1000);
    return () => window.clearInterval(timerId);
  }, [nodes]);

  useEffect(() => {
    const onFullscreenChange = () => {
      setIsGraphFullscreen(document.fullscreenElement === graphPanelRef.current);
      setIsInfoFullscreen(document.fullscreenElement === infoPanelRef.current);
      setIsTimelineFullscreen(document.fullscreenElement === timelinePanelRef.current);
    };
    document.addEventListener('fullscreenchange', onFullscreenChange);
    return () => {
      document.removeEventListener('fullscreenchange', onFullscreenChange);
    };
  }, []);

  const prevGateIdRef = useRef(null);
  useEffect(() => {
    const gateId = shouldShowRunConsoleGate(run) ? run?.current_gate?.gate_id : null;
    if (gateId && gateId !== prevGateIdRef.current) {
      setCenterTab('gate');
      setVisiblePanels((prev) => (prev.includes('graph') ? prev : [...prev, 'graph']));
    } else if (!gateId && prevGateIdRef.current) {
      setCenterTab('graph');
    }
    prevGateIdRef.current = gateId ?? null;
  }, [run?.current_gate?.gate_id]);

  const projectNamesById = useMemo(() => {
    const next = new Map();
    for (const project of projects) {
      next.set(project.id, project.name);
    }
    return next;
  }, [projects]);

  const runProjectName = resolveRunProjectName(
    run,
    run?.project_id ? projectNamesById.get(run.project_id) : null,
  );

  const latestNodeExecByNodeId = useMemo(() => {
    const latest = {};
    for (const exec of nodes) {
      const prev = latest[exec.node_id];
      if (!prev || new Date(exec.started_at) > new Date(prev.started_at)) {
        latest[exec.node_id] = exec;
      }
    }
    return latest;
  }, [nodes]);

  const selectedNodeExecution = useMemo(() => {
    const byExecutionId = selectedNodeExecutionId
      ? nodes.find((node) => node.node_execution_id === selectedNodeExecutionId) || null
      : null;
    if (byExecutionId) {
      return byExecutionId;
    }
    if (!selectedNodeId) {
      return null;
    }
    return latestNodeExecByNodeId[selectedNodeId] || null;
  }, [latestNodeExecByNodeId, nodes, selectedNodeExecutionId, selectedNodeId]);

  const selectedNodeModel = useMemo(() => {
    if (!selectedNodeId) {
      return null;
    }
    const snapshotNodes = run?.flow_snapshot?.nodes || [];
    const snapshotNode = snapshotNodes.find((node) => node.id === selectedNodeId);
    if (!snapshotNode) {
      return { id: selectedNodeId, data: { nodeKind: selectedNodeExecution?.node_kind || '' } };
    }
    return {
      id: snapshotNode.id,
      data: {
        title: snapshotNode.title || snapshotNode.id,
        instruction: snapshotNode.instruction || '',
        executionContext: snapshotNode.execution_context || snapshotNode.executionContext || [],
        producedArtifacts: snapshotNode.produced_artifacts || snapshotNode.producedArtifacts || [],
        skillRefs: snapshotNode.skill_refs || snapshotNode.skillRefs || [],
        model: snapshotNode.model || '',
        nodeKind: snapshotNode.node_kind || snapshotNode.nodeKind || snapshotNode.type || selectedNodeExecution?.node_kind || '',
      },
    };
  }, [run?.flow_snapshot?.nodes, selectedNodeExecution?.node_kind, selectedNodeId]);

  useEffect(() => {
    if (infoScope === 'node' && !selectedNodeModel) {
      setInfoScope('flow');
    }
  }, [infoScope, selectedNodeModel]);

  const cancelRun = async () => {
    try {
      await apiRequest(`/runs/${runId}/cancel`, { method: 'POST' });
      await load();
    } catch (err) {
      message.error(err.message || 'Failed to cancel run');
    }
  };

  const retryPublish = async () => {
    try {
      await apiRequest(`/runs/${runId}/publish/retry`, { method: 'POST' });
      message.success('Publish retry requested');
      await load();
    } catch (err) {
      message.error(err.message || 'Failed to retry publish');
    }
  };

  const recoverRun = async () => {
    try {
      setRecovering(true);
      await apiRequest(`/runs/${runId}/recover`, { method: 'POST' });
      message.success('Run recovery requested');
      await load();
    } catch (err) {
      message.error(err.message || 'Failed to recover run');
    } finally {
      setRecovering(false);
    }
  };

  const RETRYABLE_AI_ERROR_CODES = [
    'NODE_VALIDATION_FAILED',
    'AGENT_EXECUTION_FAILED',
    'AGENT_SESSION_RESUME_FAILED',
  ];

  const latestRetryableFailedAiNode = nodes
    .filter((n) => n.status === 'failed'
      && n.node_kind === 'ai'
      && RETRYABLE_AI_ERROR_CODES.includes(n.error_code))
    .sort((a, b) => b.attempt_no - a.attempt_no)[0] || null;

  const canRetryAiNode = run != null
    && run.status === 'failed'
    && RETRYABLE_AI_ERROR_CODES.includes(run.error_code)
    && latestRetryableFailedAiNode !== null;

  const retryAiNode = () => {
    Modal.confirm({
      title: 'Retry AI node from checkpoint?',
      content: 'Runtime will reset workspace to the node pre-attempt checkpoint and start a new attempt on the same AI node.',
      okText: 'Retry',
      cancelText: 'Cancel',
      onOk: async () => {
        try {
          await apiRequest(`/runs/${runId}/retry`, { method: 'POST' });
          message.success('Retry requested');
          await load();
        } catch (err) {
          message.error(err.message || 'Failed to retry');
        }
      },
    });
  };

  const hidePanel = useCallback((panelKey) => {
    setVisiblePanels((prev) => prev.filter((key) => key !== panelKey));
  }, []);

  const showPanel = useCallback((panelKey) => {
    setVisiblePanels((prev) => (prev.includes(panelKey) ? prev : [...prev, panelKey]));
  }, []);

  const toggleFullscreen = useCallback(async (ref) => {
    try {
      if (!ref.current) {
        return;
      }
      if (document.fullscreenElement === ref.current) {
        await document.exitFullscreen();
        return;
      }
      if (!document.fullscreenElement) {
        await ref.current.requestFullscreen();
      }
    } catch {
      // ignore fullscreen API failures
    }
  }, []);

  const isRunPanelVisible = visiblePanels.includes('run');
  const isGraphPanelVisible = visiblePanels.includes('graph');
  const isTimelinePanelVisible = visiblePanels.includes('timeline');
  const isInfoPanelVisible = visiblePanels.includes('info');
  const isInfoOnlyLayout = isInfoPanelVisible && !isGraphPanelVisible;
  const hasResizableCenterPanels = isGraphPanelVisible && isInfoPanelVisible;

  useEffect(() => {
    if (!hasResizableCenterPanels) {
      return undefined;
    }
    const normalizeInfoHeight = () => {
      setInfoPanelHeightPx((prev) => {
        const fallback = (centerColumnRef.current?.clientHeight || 0) * INFO_PANEL_DEFAULT_HEIGHT_RATIO;
        const nextValue = Number.isFinite(prev) && prev > 0 ? prev : fallback;
        return clampInfoPanelHeight(nextValue);
      });
    };
    normalizeInfoHeight();
    window.addEventListener('resize', normalizeInfoHeight);
    return () => {
      window.removeEventListener('resize', normalizeInfoHeight);
    };
  }, [clampInfoPanelHeight, hasResizableCenterPanels]);

  useEffect(() => {
    if (!Number.isFinite(infoPanelHeightPx) || infoPanelHeightPx <= 0) {
      return;
    }
    storeInfoPanelHeight(infoPanelHeightPx);
  }, [infoPanelHeightPx]);

  const startInfoPanelResize = useCallback((event) => {
    if (!hasResizableCenterPanels || !Number.isFinite(infoPanelHeightPx)) {
      return;
    }
    if (event.button !== 0) {
      return;
    }
    event.preventDefault();
    const startY = event.clientY;
    const startHeight = infoPanelHeightPx;
    setIsInfoPanelResizing(true);
    const previousCursor = document.body.style.cursor;
    const previousUserSelect = document.body.style.userSelect;
    document.body.style.cursor = 'row-resize';
    document.body.style.userSelect = 'none';

    const handleMouseMove = (moveEvent) => {
      const delta = moveEvent.clientY - startY;
      setInfoPanelHeightPx(clampInfoPanelHeight(startHeight - delta));
    };

    const stopResize = () => {
      document.body.style.cursor = previousCursor;
      document.body.style.userSelect = previousUserSelect;
      setIsInfoPanelResizing(false);
      window.removeEventListener('mousemove', handleMouseMove);
      window.removeEventListener('mouseup', stopResize);
    };

    window.addEventListener('mousemove', handleMouseMove);
    window.addEventListener('mouseup', stopResize);
  }, [clampInfoPanelHeight, hasResizableCenterPanels, infoPanelHeightPx]);

  const resetInfoPanelHeight = useCallback(() => {
    const containerHeight = centerColumnRef.current?.clientHeight || 0;
    const defaultHeight = containerHeight > 0
      ? containerHeight * INFO_PANEL_DEFAULT_HEIGHT_RATIO
      : INFO_PANEL_MIN_HEIGHT_PX;
    setInfoPanelHeightPx(clampInfoPanelHeight(defaultHeight));
  }, [clampInfoPanelHeight]);

  const handleInfoPanelResizerKeyDown = useCallback((event) => {
    if (!hasResizableCenterPanels || !Number.isFinite(infoPanelHeightPx)) {
      return;
    }
    if (event.key === 'Home') {
      event.preventDefault();
      setInfoPanelHeightPx(clampInfoPanelHeight(INFO_PANEL_MIN_HEIGHT_PX));
      return;
    }
    if (event.key === 'End') {
      event.preventDefault();
      const containerHeight = centerColumnRef.current?.clientHeight || 0;
      setInfoPanelHeightPx(clampInfoPanelHeight(containerHeight));
      return;
    }
    if (event.key === 'Enter') {
      event.preventDefault();
      resetInfoPanelHeight();
      return;
    }
    const step = event.shiftKey ? 40 : 20;
    if (event.key === 'ArrowUp') {
      event.preventDefault();
      setInfoPanelHeightPx(clampInfoPanelHeight(infoPanelHeightPx + step));
    } else if (event.key === 'ArrowDown') {
      event.preventDefault();
      setInfoPanelHeightPx(clampInfoPanelHeight(infoPanelHeightPx - step));
    }
  }, [clampInfoPanelHeight, hasResizableCenterPanels, infoPanelHeightPx, resetInfoPanelHeight]);

  const centerColumnStyle = hasResizableCenterPanels && Number.isFinite(infoPanelHeightPx)
    ? { '--run-console-info-panel-height': `${infoPanelHeightPx}px` }
    : undefined;

  if (!run) {
    return <Card loading={loading} />;
  }

  const runType = resolveRunType(run);
  const workspaceRoot = run.workspace_root || runtimeSettings?.workspace_root || '—';
  const workflowConfigAgent = resolveWorkflowConfigAgent(run);

  const runSummaryItems = [
    { key: 'section-live', section: 'Live' },
    { key: 'run-status', label: 'Run Status', tone: 'status', value: <StatusTag value={run.status} /> },
    { key: 'run-type', label: 'Run Type', tone: 'neutral', value: <span className="mono">{runType}</span> },
    { key: 'current-node', label: 'Current Node', tone: 'neutral', value: <span className="mono">{run.current_node_id || '—'}</span> },
    {
      key: 'current-gate',
      label: 'Current Gate',
      tone: run.current_gate ? 'gate' : 'neutral',
      value: run.current_gate
        ? <StatusTag value={run.current_gate.status} />
        : <Text type="secondary">—</Text>,
    },
    {
      key: 'publish-status',
      label: 'Publish Status',
      tone: run.publish_status ? 'status' : 'neutral',
      value: run.publish_status
        ? <StatusTag value={run.publish_status} />
        : <Text type="secondary">—</Text>,
    },
    { key: 'section-context', section: 'Context' },
    { key: 'workflow', label: 'Workflow', tone: 'neutral', value: <span className="mono">{run.flow_canonical_name || '—'}</span> },
    { key: 'target-branch', label: 'Target Branch', tone: 'neutral', value: <span className="mono">{run.target_branch || '—'}</span> },
    { key: 'workspace', label: 'Workspace', tone: 'neutral', value: <span className="mono">{workspaceRoot}</span> },
    { key: 'workflow-config-agent', label: 'Workflow Config Agent', tone: 'neutral', value: <span className="mono">{workflowConfigAgent}</span> },
    { key: 'token-usage', label: 'Token Usage', tone: 'metric', value: renderTokenUsageSummary(run.token_usage) },
    { key: 'audit-events', label: 'Audit Events', tone: 'metric', value: <span className="mono">{auditEventsCount}</span> },
  ];

  const infoPanelTitle = infoScope === 'node' && selectedNodeModel ? (
    <Space size={8} wrap>
      <Text strong style={{ fontSize: 13, lineHeight: 1.2 }}>
        Node: {selectedNodeModel.data?.title || selectedNodeModel.id}
      </Text>
      <Tag>{selectedNodeModel.data?.nodeKind || '—'}</Tag>
      {selectedNodeExecution?.status && (
        <Tag>
          {formatStatusLabel(selectedNodeExecution.status)}
        </Tag>
      )}
    </Space>
  ) : 'Information (Flow)';

  const gateTab = shouldShowRunConsoleGate(run) ? {
    key: 'gate',
    label: (
      <Space size={4}>
        <Badge status="processing" />
        <span>Gate</span>
      </Space>
    ),
  } : null;

  const centerTabs = [
    { key: 'graph', label: 'Graph' },
    ...(gateTab ? [gateTab] : []),
  ];

  const viewsMenu = {
    className: 'panels-dropdown-menu',
    items: [
      {
        key: 'show',
        type: 'group',
        label: 'Show',
        children: RUN_CONSOLE_VIEW_PANELS.map((panel) => {
          const visible = visiblePanels.includes(panel.key);
          return {
            key: panel.key,
            icon: (
              <span className={`flow-debugger-view-menu-icon ${visible ? 'is-visible' : 'is-hidden'}`}>
                {visible ? <EyeOutlined /> : <EyeInvisibleOutlined />}
              </span>
            ),
            label: (
              <span className={`flow-debugger-view-menu-label ${visible ? 'is-visible' : 'is-hidden'}`}>
                {panel.label}
              </span>
            ),
          };
        }),
      },
    ],
    onClick: ({ key }) => {
      if (visiblePanels.includes(key)) {
        hidePanel(key);
      } else {
        showPanel(key);
      }
    },
  };

  return (
    <div className="flow-debugger-page run-console-debug-page">
      <HeaderBreadcrumbChipsPortal>
        <StatusTag value={run.status} />
      </HeaderBreadcrumbChipsPortal>
      <HeaderActionsPortal>
        <div className="page-header page-header-controls">
          <Space wrap>
            {run.status === 'publish_failed' && (
              <Button type="primary" onClick={retryPublish}>
                Retry publish
              </Button>
            )}
            {run.status === 'crashed' && (
              <Button type="primary" onClick={recoverRun} loading={recovering}>
                Recover run
              </Button>
            )}
            {canRetryAiNode && (
              <Button type="primary" onClick={retryAiNode} icon={<ReloadOutlined />}>
                Retry AI node
              </Button>
            )}
            <Button
              type="default"
              danger
              onClick={cancelRun}
              icon={<MinusCircleOutlined />}
              disabled={['completed', 'failed', 'cancelled', 'crashed'].includes(run.status)}
            >
              Stop
            </Button>
            <Dropdown trigger={['click']} menu={viewsMenu}>
              <Button>Views <DownOutlined /></Button>
            </Dropdown>
          </Space>
        </div>
      </HeaderActionsPortal>

      <div className={`flow-debugger-body run-console-debug-body${isInfoOnlyLayout ? ' run-console-debug-body--info-only' : ''}`}>
        {isRunPanelVisible && (
          <div className="flow-debugger-left-column run-console-debug-left-column">
            <Card className="flow-debugger-side-card run-console-debug-run-card">
              <div className="flow-debugger-panel-head">
                <Text strong style={{ fontSize: 12 }}>Run</Text>
                <Button
                  className="flow-debugger-hide-btn"
                  type="text"
                  size="small"
                  icon={<EyeInvisibleOutlined />}
                  onClick={() => hidePanel('run')}
                  title="Hide"
                  aria-label="Hide run panel"
                />
              </div>
              <div className="run-console-debug-run-body">
                {runSummaryItems.map((item) => {
                  if (item.section) {
                    return (
                      <div key={item.key} className="run-console-debug-run-section">
                        <span>{item.section}</span>
                      </div>
                    );
                  }
                  return (
                    <div key={item.key} className={`run-console-debug-run-row${item.tone ? ` is-${item.tone}` : ''}`}>
                      <div className="run-console-debug-run-label">{item.label}</div>
                      <div className="run-console-debug-run-value">{item.value}</div>
                    </div>
                  );
                })}
              </div>
            </Card>
          </div>
        )}

        {(isGraphPanelVisible || isInfoPanelVisible) && (
          <div
            ref={centerColumnRef}
            className={`flow-debugger-center-column${isInfoOnlyLayout ? ' flow-debugger-center-column--info-only' : ''}${hasResizableCenterPanels ? ' flow-debugger-center-column--resizable' : ''}`}
            style={centerColumnStyle}
          >
            {isGraphPanelVisible && (
              <div ref={graphPanelRef} className="flow-debugger-graph-shell">
                <Card className="flow-debugger-center-card">
                  <div className="flow-debugger-panel-head">
                    <Text strong style={{ fontSize: 12 }}>Graph</Text>
                    <Space size={4}>
                      <Button
                        className="flow-debugger-hide-btn"
                        type="text"
                        size="small"
                        icon={isGraphFullscreen ? <CompressOutlined /> : <ExpandOutlined />}
                        onClick={() => toggleFullscreen(graphPanelRef)}
                        title={isGraphFullscreen ? 'Exit fullscreen' : 'Fullscreen'}
                        aria-label={isGraphFullscreen ? 'Exit fullscreen for graph panel' : 'Fullscreen graph panel'}
                      />
                      <Button
                        className="flow-debugger-hide-btn"
                        type="text"
                        size="small"
                        icon={<EyeInvisibleOutlined />}
                        onClick={() => hidePanel('graph')}
                        title="Hide"
                        aria-label="Hide graph panel"
                      />
                    </Space>
                  </div>
                  <div style={{ display: 'flex', borderBottom: '1px solid var(--border)', padding: '0 4px', flexShrink: 0 }}>
                    {centerTabs.map((tab) => (
                      <div
                        key={tab.key}
                        style={{
                          padding: '8px 12px',
                          cursor: 'pointer',
                          fontSize: 13,
                          borderBottom: centerTab === tab.key ? '2px solid #1677ff' : '2px solid transparent',
                          color: centerTab === tab.key ? '#1677ff' : undefined,
                          userSelect: 'none',
                        }}
                        onClick={() => setCenterTab(tab.key)}
                      >
                        {tab.label}
                      </div>
                    ))}
                  </div>
                  <div style={{ flex: 1, minHeight: 0 }}>
                    {centerTab === 'graph' && (
                      run.flow_snapshot ? (
                        <LiveGraph
                          flowSnapshot={run.flow_snapshot}
                          nodeExecutions={nodes}
                          activeNodeId={run.current_node_id}
                          isActive={ACTIVE_RUN_STATUSES.includes(run.status)}
                          onNodeClick={(node) => {
                            setSelectedNodeId(node?.id || null);
                            setSelectedNodeExecutionId(null);
                            setInfoScope('node');
                            setDetailTabKey('info');
                          }}
                        />
                      ) : (
                        <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'center', height: '100%' }}>
                          <Text type="secondary">Flow snapshot is unavailable for this run</Text>
                        </div>
                      )
                    )}
                    {centerTab === 'gate' && shouldShowRunConsoleGate(run) && run.current_gate && (
                      <div style={{ height: '100%', display: 'flex', flexDirection: 'column', overflow: 'hidden' }}>
                        <HumanGatePanel
                          runId={runId}
                          gateId={run.current_gate.gate_id}
                          onResolved={() => {
                            load({ silent: true });
                            setCenterTab('graph');
                          }}
                          compact
                        />
                      </div>
                    )}
                  </div>
                </Card>
              </div>
            )}

            {hasResizableCenterPanels && (
              <div
                className={`run-console-panel-resizer${isInfoPanelResizing ? ' is-active' : ''}`}
                role="separator"
                aria-orientation="horizontal"
                aria-label="Resize information panel"
                tabIndex={0}
                onMouseDown={startInfoPanelResize}
                onDoubleClick={resetInfoPanelHeight}
                onKeyDown={handleInfoPanelResizerKeyDown}
              />
            )}

            {isInfoPanelVisible && (
              <div
                ref={infoPanelRef}
                className={`flow-debugger-info-shell${hasResizableCenterPanels ? ' flow-debugger-info-shell--resizable' : ''}`}
              >
                <Card
                  className="flow-debugger-bottom-card"
                  size="small"
                  title={(
                    <div className="flow-debugger-panel-head flow-debugger-panel-head--card-title">
                      <div className="flow-debugger-panel-title">{infoPanelTitle}</div>
                      <Space size={8}>
                        <Switch
                          checked={infoScope === 'node'}
                          onChange={(checked) => setInfoScope(checked ? 'node' : 'flow')}
                          disabled={!selectedNodeModel}
                          checkedChildren="Node"
                          unCheckedChildren="Flow"
                          style={{ width: 'fit-content' }}
                        />
                        <Button
                          className="flow-debugger-hide-btn"
                          type="text"
                          size="small"
                          icon={isInfoFullscreen ? <CompressOutlined /> : <ExpandOutlined />}
                          onClick={() => toggleFullscreen(infoPanelRef)}
                          title={isInfoFullscreen ? 'Exit fullscreen' : 'Fullscreen'}
                          aria-label={isInfoFullscreen ? 'Exit fullscreen for information panel' : 'Fullscreen information panel'}
                        />
                        <Button
                          className="flow-debugger-hide-btn"
                          type="text"
                          size="small"
                          icon={<EyeInvisibleOutlined />}
                          onClick={() => hidePanel('info')}
                          title="Hide"
                          aria-label="Hide information panel"
                        />
                      </Space>
                    </div>
                  )}
                >
                  <NodeDetailPanel
                    nodeModel={infoScope === 'node' ? selectedNodeModel : null}
                    nodeExecution={infoScope === 'node' ? selectedNodeExecution : null}
                    runId={runId}
                    run={run}
                    nodeExecutions={nodes}
                    activeTabKey={detailTabKey}
                    onTabChange={setDetailTabKey}
                    onRunUpdated={async () => {
                      await load({ silent: true });
                    }}
                  />
                </Card>
              </div>
            )}
          </div>
        )}

        {isTimelinePanelVisible && (
          <div ref={timelinePanelRef} className="flow-debugger-right-column run-console-debug-right-column">
            <Card
              className="flow-debugger-right-card"
              size="small"
              title={(
                <div className="flow-debugger-panel-head flow-debugger-panel-head--card-title">
                  <Text strong style={{ fontSize: 12 }}>Execution Timeline</Text>
                  <Space size={4}>
                    <Button
                      className="flow-debugger-hide-btn"
                      type="text"
                      size="small"
                      icon={isTimelineFullscreen ? <CompressOutlined /> : <ExpandOutlined />}
                      onClick={() => toggleFullscreen(timelinePanelRef)}
                      title={isTimelineFullscreen ? 'Exit fullscreen' : 'Fullscreen'}
                      aria-label={isTimelineFullscreen ? 'Exit fullscreen for timeline panel' : 'Fullscreen timeline panel'}
                    />
                    <Button
                      className="flow-debugger-hide-btn"
                      type="text"
                      size="small"
                      icon={<EyeInvisibleOutlined />}
                      onClick={() => hidePanel('timeline')}
                      title="Hide"
                      aria-label="Hide timeline panel"
                    />
                  </Space>
                </div>
              )}
            >
              <div className="run-console-debug-timeline-body">
                {nodes.length === 0 ? (
                  <Text type="secondary" style={{ fontSize: 12 }}>No executions yet</Text>
                ) : (
                  [...nodes].reverse().map((exec) => {
                    const isActive = exec.node_execution_id === selectedNodeExecutionId;
                    return (
                      <button
                        key={exec.node_execution_id}
                        type="button"
                        className={`run-console-debug-exec-item${isActive ? ' is-active' : ''}`}
                        onClick={() => {
                          setSelectedNodeId(exec.node_id || null);
                          setSelectedNodeExecutionId(exec.node_execution_id || null);
                          setInfoScope('node');
                          setDetailTabKey(exec.status === 'failed' ? 'audit' : 'log');
                        }}
                      >
                        <span
                          className="run-console-debug-exec-dot"
                          style={{ background: nodeTimelineColor(exec.status) }}
                        />
                        <span className="run-console-debug-exec-main">
                          <span className="run-console-debug-exec-node">{exec.node_id}</span>
                          <span className="run-console-debug-exec-meta">
                            <Tag style={{ margin: 0, fontSize: 10 }}>{exec.node_kind}</Tag>
                            <span className="mono">#{exec.attempt_no}</span>
                            <span className="run-console-debug-exec-right">
                              <span>{formatStatusLabel(exec.status)}</span>
                              <span className="mono run-console-debug-exec-duration">{formatNodeExecutionDuration(exec, nowTimestamp)}</span>
                            </span>
                          </span>
                        </span>
                      </button>
                    );
                  })
                )}
              </div>
            </Card>
          </div>
        )}
      </div>
    </div>
  );
}

export default function RunConsole() {
  const navigate = useNavigate();
  const [searchParams] = useSearchParams();
  const runId = searchParams.get('runId');
  const statusFilter = searchParams.get('status');
  const projectFilter = searchParams.get('projectId');
  const searchText = searchParams.get('search');

  if (!runId) {
    return (
      <RunListView
        key={`${statusFilter || ''}:${projectFilter || ''}:${searchText || ''}`}
        navigate={navigate}
        initialStatusFilter={statusFilter}
        initialProjectFilter={projectFilter}
        initialSearchText={searchText}
      />
    );
  }

  return <RunDetailView runId={runId} />;
}
