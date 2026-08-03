/**
 * AuditTab — порт frontend/src/components/run/AuditTab.jsx (449 строк). 1:1 перенос.
 *
 * Таблица audit-событий run с фильтрами по node-execution/event-type/actor-type,
 * пагинацией cursor-load-more и auto-refresh пока run активен. Контракт DOM/className 1:1.
 *
 * Машиная граница: вся data/state/logic инкапсулирована в useAuditEvents —
 * компонент pure (только отрисовка), без apiRequest.
 */

import { type ReactNode } from 'react';
import { Button, Card, Descriptions, Empty, List, Select, Space, Table, Tag, Typography } from 'antd';
import { StatusTag } from '@shared/index';
import { formatDateTimeRu as formatDate } from '@shared/lib/format';
import { useAuditEvents } from '../hooks/useAuditEvents';
import type { AuditEvent, AuditTabProps } from '../model';

const { Text } = Typography;

function formatAuditValue(value: unknown): string {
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

function prettifyKey(key: string): string {
  return String(key || '')
    .replace(/_/g, ' ')
    .replace(/\b\w/g, (match) => match.toUpperCase());
}

function isPlainObject(value: unknown): value is Record<string, unknown> {
  return !!value && typeof value === 'object' && !Array.isArray(value);
}

function renderAuditData(value: unknown, path = 'root'): ReactNode {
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

function renderAgentInputSection(agentInput: Record<string, unknown>): ReactNode {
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
          {agentInput.task ? <pre className="code-block">{String(agentInput.task)}</pre> : <Text type="secondary">—</Text>}
        </Descriptions.Item>
        <Descriptions.Item label="Request clarification">
          {agentInput.requestClarification
            ? <pre className="code-block">{String(agentInput.requestClarification)}</pre>
            : <Text type="secondary">—</Text>}
        </Descriptions.Item>
        <Descriptions.Item label="Node Instruction">
          {agentInput.nodeInstruction
            ? <pre className="code-block">{String(agentInput.nodeInstruction)}</pre>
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

function renderResolvedContextSection(resolvedContext: unknown): ReactNode {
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
        const transferMode = (entry.transfer_mode as string) || 'by_ref';
        const sizeTokensApprox = typeof entry.size_tokens_approx === 'number'
          ? entry.size_tokens_approx
          : (typeof entry.size_bytes === 'number' && entry.size_bytes > 0
            ? Math.max(1, Math.round(entry.size_bytes / 4))
            : null);
        return (
          <Card key={`context-${index}`} size="small">
            <Space direction="vertical" size={6} style={{ width: '100%', paddingInline: 6 }}>
              <Space size={8} wrap>
                <Text className="mono">{(entry.type as string) || 'unknown'}</Text>
                {'artifact_ref' === entry.type && (
                  <Tag color={transferMode === 'by_value' ? 'gold' : 'blue'}>
                    transfer: {transferMode}
                  </Tag>
                )}
                {Boolean(entry.artifact_key) && <Text className="mono">{String(entry.artifact_key)}</Text>}
              </Space>
              {Boolean(entry.path) && (
                <Text type="secondary" style={{ wordBreak: 'break-all' }}>
                  Path: <span className="mono">{String(entry.path)}</span>
                </Text>
              )}
              {Boolean(entry.source_node_id) && <Text type="secondary">Source node: <span className="mono">{String(entry.source_node_id)}</span></Text>}
              {transferMode === 'by_value' && sizeTokensApprox !== null && (
                <Text type="secondary">
                  Inline size: ~{sizeTokensApprox} tokens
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

function renderAuditSections(item: AuditEvent): ReactNode {
  const payload = (item.payload || {}) as Record<string, unknown>;
  const sections: ReactNode[] = [];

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
    sections.push(<div key="agent-input">{renderAgentInputSection(payload.agent_input as Record<string, unknown>)}</div>);
  }

  if (payload.rendered_prompt) {
    sections.push(
      <Card key="prompt" size="small" title="Prompt Package">
        <pre className="code-block">{String(payload.rendered_prompt)}</pre>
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

export function AuditTab({
  runId,
  nodeExecutions = [],
  preFilterNodeExecutionId,
  hideNodeExecutionFilter = false,
  autoRefresh = false,
  refreshIntervalMs = 2000,
}: AuditTabProps): JSX.Element {
  const audit = useAuditEvents({
    runId,
    nodeExecutions,
    preFilterNodeExecutionId,
    hideNodeExecutionFilter,
    autoRefresh,
    refreshIntervalMs,
  });

  const columns = [
    {
      title: 'Event',
      dataIndex: 'event_type',
      key: 'event_type',
      render: (value: unknown) => <Text strong>{(value as string) || '—'}</Text>,
    },
    {
      title: 'Actor',
      dataIndex: 'actor_type',
      key: 'actor_type',
      width: 130,
      render: (value: unknown) => <StatusTag value={(value as string) || '—'} />,
    },
    {
      title: 'Sequence',
      dataIndex: 'sequence_no',
      key: 'sequence_no',
      width: 120,
      align: 'left' as const,
      render: (value: unknown) => <span className="mono">{(value as number | string) ?? '—'}</span>,
    },
    {
      title: 'Time',
      dataIndex: 'event_time',
      key: 'event_time',
      width: 180,
      render: (value: unknown) => <span className="mono">{formatDate(value as string)}</span>,
    },
  ];

  return (
    <div className="audit-tab-root">
      <Space wrap className="audit-tab-filters">
        {!hideNodeExecutionFilter && (
          <Select
            allowClear
            placeholder="Node execution"
            value={audit.filterNodeExecutionId}
            onChange={audit.setFilterNodeExecutionId}
            options={audit.nodeExecutionOptions}
            style={{ minWidth: 180 }}
          />
        )}
        <Select
          allowClear
          placeholder="Event type"
          value={audit.filterEventType}
          onChange={audit.setFilterEventType}
          style={{ minWidth: 180 }}
          options={EVENT_TYPE_OPTIONS}
        />
        <Select
          allowClear
          placeholder="Actor type"
          value={audit.filterActorType}
          onChange={audit.setFilterActorType}
          style={{ minWidth: 120 }}
          options={ACTOR_TYPE_OPTIONS}
        />
      </Space>
      <div className="audit-tab-body">
        {audit.events.length === 0 && !audit.loading ? (
          <Empty description="No audit events" />
        ) : (
          <Table
            size="small"
            rowKey="event_id"
            loading={audit.loading}
            columns={columns as never}
            dataSource={audit.events}
            pagination={false}
            expandable={{
              expandedRowRender: (record: AuditEvent) => renderAuditSections(record),
              expandedRowKeys: audit.expandedEventKeys,
              onExpand: (expanded: boolean, record: AuditEvent) => {
                audit.setExpandedEventKeys(expanded ? [record.event_id] : []);
              },
            }}
          />
        )}
        {audit.hasMore && (
          <div className="audit-load-more-wrap">
            <Button
              type="text"
              className="audit-load-more-button"
              onClick={() => audit.fetchMore(audit.nextCursor)}
              loading={audit.loading}
            >
              Load more
            </Button>
          </div>
        )}
      </div>
    </div>
  );
}

export default AuditTab;
