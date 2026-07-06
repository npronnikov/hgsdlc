import { useCallback, useEffect, useMemo, useState } from 'react';
import { Button, Card, Descriptions, Empty, List, Select, Space, Table, Tag, Typography } from 'antd';
import { message } from '../../ui/notifications.js';
import StatusTag from '../StatusTag.jsx';
import { apiRequest } from '../../api/request.js';

const { Text } = Typography;

function formatDate(value) {
  if (!value) {
    return '—';
  }
  return new Intl.DateTimeFormat('ru-RU', {
    dateStyle: 'short',
    timeStyle: 'medium',
  }).format(new Date(value));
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

const EVENT_TYPE_OPTIONS = [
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
];

const ACTOR_TYPE_OPTIONS = [
  { value: 'system', label: 'System' },
  { value: 'human', label: 'Human' },
  { value: 'agent', label: 'Agent' },
];

export default function AuditTab({
  runId,
  nodeExecutions = [],
  preFilterNodeExecutionId,
  hideNodeExecutionFilter = false,
  autoRefresh = false,
  refreshIntervalMs = 2000,
}) {
  const [events, setEvents] = useState([]);
  const [filterNodeExecutionId, setFilterNodeExecutionId] = useState(undefined);
  const [filterEventType, setFilterEventType] = useState(undefined);
  const [filterActorType, setFilterActorType] = useState(undefined);
  const [expandedEventKeys, setExpandedEventKeys] = useState([]);
  const [nextCursor, setNextCursor] = useState(null);
  const [hasMore, setHasMore] = useState(false);
  const [loading, setLoading] = useState(false);

  const nodeExecutionOptions = useMemo(() => {
    const seen = new Map();
    for (const execution of nodeExecutions) {
      if (execution.node_execution_id && !seen.has(execution.node_execution_id)) {
        seen.set(execution.node_execution_id, {
          value: execution.node_execution_id,
          label: `${execution.node_id} #${execution.attempt_no}`,
        });
      }
    }
    return Array.from(seen.values());
  }, [nodeExecutions]);

  useEffect(() => {
    if (hideNodeExecutionFilter) {
      setFilterNodeExecutionId(undefined);
      return;
    }
    setFilterNodeExecutionId(preFilterNodeExecutionId || undefined);
  }, [preFilterNodeExecutionId, runId, hideNodeExecutionFilter]);

  const effectiveNodeExecutionId = hideNodeExecutionFilter
    ? (preFilterNodeExecutionId || undefined)
    : filterNodeExecutionId;

  const fetchEvents = useCallback(async (cursor) => {
    if (!runId) {
      setEvents([]);
      setNextCursor(null);
      setHasMore(false);
      return;
    }
    setLoading(true);
    try {
      const params = new URLSearchParams();
      if (effectiveNodeExecutionId) params.set('nodeExecutionId', effectiveNodeExecutionId);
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
      setHasMore(Boolean(data.has_more));
    } catch (err) {
      message.error(err.message || 'Failed to load audit');
    } finally {
      setLoading(false);
    }
  }, [effectiveNodeExecutionId, filterActorType, filterEventType, runId]);

  useEffect(() => {
    fetchEvents(null);
  }, [fetchEvents]);

  useEffect(() => {
    if (!autoRefresh || !runId) {
      return undefined;
    }
    const timerId = window.setInterval(() => {
      fetchEvents(null);
    }, Math.max(1000, refreshIntervalMs));
    return () => window.clearInterval(timerId);
  }, [autoRefresh, fetchEvents, refreshIntervalMs, runId]);

  useEffect(() => {
    setExpandedEventKeys([]);
  }, [runId, effectiveNodeExecutionId, filterEventType, filterActorType]);

  const columns = [
    {
      title: 'Event',
      dataIndex: 'event_type',
      key: 'event_type',
      render: (value) => <Text strong>{value || '—'}</Text>,
    },
    {
      title: 'Actor',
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
    <div className="audit-tab-root">
      <Space wrap className="audit-tab-filters">
        {!hideNodeExecutionFilter && (
          <Select
            allowClear
            placeholder="Node execution"
            value={filterNodeExecutionId}
            onChange={setFilterNodeExecutionId}
            options={nodeExecutionOptions}
            style={{ minWidth: 180 }}
          />
        )}
        <Select
          allowClear
          placeholder="Event type"
          value={filterEventType}
          onChange={setFilterEventType}
          style={{ minWidth: 180 }}
          options={EVENT_TYPE_OPTIONS}
        />
        <Select
          allowClear
          placeholder="Actor type"
          value={filterActorType}
          onChange={setFilterActorType}
          style={{ minWidth: 120 }}
          options={ACTOR_TYPE_OPTIONS}
        />
      </Space>
      <div className="audit-tab-body">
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
          <div className="audit-load-more-wrap">
            <Button
              type="text"
              className="audit-load-more-button"
              onClick={() => fetchEvents(nextCursor)}
              loading={loading}
            >
              Load more
            </Button>
          </div>
        )}
      </div>
    </div>
  );
}
