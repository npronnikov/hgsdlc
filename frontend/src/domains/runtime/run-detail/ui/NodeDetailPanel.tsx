/**
 * NodeDetailPanel — композитор деталей run / узла (порт
 * frontend/src/components/run/NodeDetailPanel.jsx, 1565 строк → ~300 строк).
 *
 * GOD-файл декомпозирован на 5 state-less секций (см. ui/) + 2 хука-композитора
 * (см. hooks/) + api-границу (см. api/). Здесь — только сборка табов и общее
 * состояние (activeTabKey/onTabChange/onRunUpdated от родителя).
 *
 * Две топ-режима:
 *   - nodeMode (nodeModel задан, runId может быть null): табы Node Instruction /
 *     Prompt / Artifacts / Summary / Log / Info / Audit.
 *   - runMode (nodeModel = null, runId задан): табы Run Info / Takeover /
 *     Publish / Audit / Hooks (через useRunHooksPolling).
 *
 * Контракт DOM/className 1:1 с v1. Машиная граница: композитор НЕ вызывает apiRequest,
 * только делегирует в hooks/use*.
 */

import { memo, useCallback, type ReactNode } from 'react';
import { Descriptions, Space, Spin, Table, Tabs, Tag, Typography } from 'antd';
import Editor from '@monaco-editor/react';
import {
  ACTIVE_RUN_STATUSES,
  configureMonacoThemes,
  detectLanguage,
  formatTokenCount,
  getMonacoThemeName,
  message,
  useRunHooksPolling,
  useThemeMode,
} from '@shared/index';
import { useNodeDetail } from '../hooks/useNodeDetail';
import { useRunPublishActions } from '../hooks/useRunPublishActions';
import {
  STATUS_COLORS,
  normalizeStepSummary,
  type NodeDetailPanelProps,
  type ProducedArtifactRow,
} from '../model';
import { AuditTab } from './AuditTab';
import { NodeExecutionContextView } from './NodeExecutionContextView';
import { NodeLogViewer } from './NodeLogViewer';
import { NodeSkillsList } from './NodeSkillsList';
import { PublishPipeline } from './PublishPipeline';
import { RunInfoTab, RunTakeoverTab } from './RunInfoTab';

const { Text } = Typography;

type TabItem = { key: string; label: string; children: ReactNode };

function renderNodeTokenUsage(tokenUsage: Record<string, unknown> | null | undefined): ReactNode {
  if (!tokenUsage) {
    return '—';
  }
  // Порт tokenPart() из components/run/TokenUsageSummary.jsx: только при count > 0.
  const tokenPart = (label: string, value: unknown): ReactNode => {
    const numeric = Number(value);
    if (!Number.isFinite(numeric) || numeric <= 0) {
      return null;
    }
    return <span className="mono">{label} {formatTokenCount(value)}</span>;
  };
  return (
    <Space size={6} wrap>
      <span className="mono">in {formatTokenCount(tokenUsage.input_tokens)}</span>
      <span className="mono">out {formatTokenCount(tokenUsage.output_tokens)}</span>
      {tokenPart('cached', tokenUsage.cached_input_tokens)}
      {tokenPart('cache create', tokenUsage.cache_creation_input_tokens)}
      {tokenPart('cache read', tokenUsage.cache_read_input_tokens)}
      {tokenPart('reasoning', tokenUsage.reasoning_output_tokens)}
      <span className="mono">total {formatTokenCount(tokenUsage.total_tokens)}</span>
      {Number(tokenUsage.missing_node_executions || 0) > 0 ? <Tag color="warning">partial</Tag> : null}
    </Space>
  );
}

function isPublishPhaseVisible(run: NodeDetailPanelProps['run']): boolean {
  return ['waiting_publish', 'publish_failed', 'completed'].includes(run?.status ?? '');
}

async function copyTextToClipboard(text: string): Promise<void> {
  if (navigator.clipboard?.writeText) {
    try {
      await navigator.clipboard.writeText(text);
      return;
    } catch {
      // permission denied / non-secure context → legacy fallback
    }
  }
  if (typeof document.execCommand !== 'function') {
    throw new Error('Clipboard API is unavailable');
  }
  const textarea = document.createElement('textarea');
  textarea.value = text;
  textarea.style.position = 'fixed';
  textarea.style.opacity = '0';
  document.body.appendChild(textarea);
  textarea.select();
  try {
    if (!document.execCommand('copy')) {
      throw new Error('Clipboard API is unavailable');
    }
  } finally {
    document.body.removeChild(textarea);
  }
}

function NodeDetailPanelImpl({
  nodeModel,
  nodeExecution,
  runId,
  run = null,
  nodeExecutions = [],
  activeTabKey = null,
  onTabChange = null,
  onRunUpdated,
}: NodeDetailPanelProps): JSX.Element {
  const { isDark } = useThemeMode();
  const monacoTheme = getMonacoThemeName(isDark);

  const nodeKind = nodeModel?.data?.nodeKind || nodeModel?.nodeKind || '';
  const normalizedNodeKind = String(nodeKind || '').toLowerCase();
  const isAiNode = normalizedNodeKind === 'ai';
  const isCommandNode = normalizedNodeKind === 'command';
  const isHumanInputNode = normalizedNodeKind === 'human_input';
  const isHumanGateNode = normalizedNodeKind === 'human_input' || normalizedNodeKind === 'human_approval';
  const isArtifactsTabEligibleNode = isAiNode || isCommandNode || isHumanInputNode;
  const isRunActive = (ACTIVE_RUN_STATUSES as readonly string[]).includes(String(run?.status || ''));

  const detail = useNodeDetail({
    nodeModel,
    nodeExecution,
    runId,
    isAiNode,
    isArtifactsTabEligibleNode,
  });

  const { retryPublish, retryPublishLoading, recoverRun, recoverRunLoading } = useRunPublishActions({
    runId,
    onRunUpdated,
  });

  const { inboundHooks, outboundRecords, loading: hooksLoading } = useRunHooksPolling(runId, {
    enabled: activeTabKey === 'hooks',
    poll: (ACTIVE_RUN_STATUSES as readonly string[]).includes(run?.status ?? ''),
  });

  const fullUserRequest = String(run?.feature_request || '');
  const hasUserRequest = fullUserRequest.trim().length > 0;
  const runRepositories = Array.isArray(run?.repositories) ? run.repositories : [];
  const primaryRunRepository = runRepositories[0] || null;
  const publishCommitSha = primaryRunRepository?.publish_commit_sha || null;
  const publishPrUrl = primaryRunRepository?.pr_url || null;
  const publishPrNumber = primaryRunRepository?.pr_number || null;
  const takeoverPayload = run?.current_gate?.payload && typeof run.current_gate.payload === 'object' && !Array.isArray(run.current_gate.payload)
    ? run.current_gate.payload
    : {};

  const copyFullUserRequest = useCallback(async (): Promise<void> => {
    if (!hasUserRequest) {
      return;
    }
    try {
      await copyTextToClipboard(fullUserRequest);
      message.success('User request copied');
    } catch (err) {
      message.errorFrom(err, 'Failed to copy user request');
    }
  }, [fullUserRequest, hasUserRequest]);

  // ───── RUN MODE: узел не выбран, есть runId ─────
  if (!nodeModel) {
    if (!runId) {
      return (
        <div style={{ padding: 24, color: '#888' }}>
          <Text type="secondary">Select a run to view details</Text>
        </div>
      );
    }

    const publishPhaseVisible = isPublishPhaseVisible(run);
    const runTabItems: TabItem[] = [
      {
        key: 'run-info',
        label: 'Run Info',
        children: (
          <RunInfoTab
            run={run}
            isRunActive={isRunActive}
            hasUserRequest={hasUserRequest}
            copyFullUserRequest={copyFullUserRequest}
            recoverRunLoading={recoverRunLoading}
            onRecoverRun={recoverRun}
          />
        ),
      },
      ...(run?.status === 'human_takeover'
        ? [{
            key: 'takeover',
            label: 'Takeover',
            children: <RunTakeoverTab takeoverPayload={takeoverPayload} />,
          }]
        : []),
      {
        key: 'publish',
        label: 'Publish',
        children: (
          <PublishPipeline
            run={run}
            primaryRunRepository={primaryRunRepository}
            publishPhaseVisible={publishPhaseVisible}
            publishCommitSha={publishCommitSha}
            publishPrUrl={publishPrUrl}
            publishPrNumber={publishPrNumber}
            retryPublishLoading={retryPublishLoading}
            onRetryPublish={retryPublish}
          />
        ),
      },
      {
        key: 'audit',
        label: 'Audit',
        children: (
          <AuditTab
            runId={runId}
            nodeExecutions={nodeExecutions}
            autoRefresh={isRunActive}
            refreshIntervalMs={2000}
          />
        ),
      },
      {
        key: 'hooks',
        label: 'Hooks',
        children: (
          <Space direction="vertical" size={12} style={{ width: '100%' }}>
            <Table
              title={() => 'Incoming'}
              rowKey="id"
              size="small"
              loading={hooksLoading}
              pagination={false}
              dataSource={inboundHooks}
              columns={[
                { title: 'Hook', dataIndex: 'hook_name' },
                { title: 'Value', dataIndex: 'value', ellipsis: true },
                { title: 'Updated', dataIndex: 'updated_at', render: (value: unknown) => value ? new Date(value as string).toLocaleString() : '—' },
              ]}
              locale={{ emptyText: 'No incoming hook values' }}
            />
            <Table
              title={() => 'Outgoing'}
              rowKey="id"
              size="small"
              loading={hooksLoading}
              pagination={false}
              dataSource={outboundRecords}
              columns={[
                { title: 'Hook', dataIndex: 'hook_name' },
                { title: 'Event', dataIndex: 'event' },
                { title: 'HTTP', dataIndex: 'http_status', render: (value: unknown) => (value as number) ?? '—' },
                { title: 'Error', dataIndex: 'error', ellipsis: true, render: (value: unknown) => (value as string) || '—' },
                { title: 'Fired', dataIndex: 'fired_at', render: (value: unknown) => value ? new Date(value as string).toLocaleString() : '—' },
              ]}
              locale={{ emptyText: 'No outgoing hook records' }}
            />
          </Space>
        ),
      },
    ];

    const runActiveTab = activeTabKey && runTabItems.some((item) => item.key === activeTabKey)
      ? activeTabKey
      : undefined;

    return (
      <div style={{ height: '100%', display: 'flex', flexDirection: 'column' }}>
        <Tabs
          activeKey={runActiveTab}
          onChange={onTabChange || undefined}
          destroyOnHidden
          style={{ flex: 1, overflow: 'auto', padding: '0 8px' }}
          items={runTabItems}
        />
      </div>
    );
  }

  // ───── NODE MODE: узел выбран ─────
  const instruction = nodeModel?.data?.instruction || nodeModel?.instruction || '';
  const producedArtifacts = nodeModel?.data?.producedArtifacts || nodeModel?.producedArtifacts || [];
  const configuredSkillRefs = nodeModel?.data?.skillRefs || nodeModel?.skillRefs || [];
  const configuredSubagentRefs = nodeModel?.data?.subagentRefs || nodeModel?.subagentRefs || [];

  const status = nodeExecution?.status;

  const configTab: ReactNode = (
    <div className="node-detail-tab-stack node-detail-config-tab">
      {instruction && (
        <div className="node-detail-editor-fill">
          <Editor
            height="100%"
            language="markdown"
            value={instruction}
            beforeMount={configureMonacoThemes}
            theme={monacoTheme}
            options={{ readOnly: true, minimap: { enabled: false }, scrollBeyondLastLine: false, wordWrap: 'on' }}
          />
        </div>
      )}
      {!instruction && <Text type="secondary">No node instruction</Text>}
      <NodeExecutionContextView
        executionContextRows={detail.executionContextRows}
        producedArtifacts={producedArtifacts}
        configuredSkillRefs={configuredSkillRefs}
        configuredSubagentRefs={configuredSubagentRefs}
      />
    </div>
  );

  const promptTab: ReactNode = !isAiNode ? (
    <div className="node-detail-tab-fill node-detail-tab-centered">
      <Text type="secondary">Prompt is available only for AI nodes.</Text>
    </div>
  ) : !nodeExecution ? (
    <div className="node-detail-tab-fill node-detail-tab-centered">
      <Text type="secondary">No execution yet</Text>
    </div>
  ) : detail.promptLoading ? (
    <div className="node-detail-tab-fill node-detail-tab-centered">
      <Spin />
    </div>
  ) : detail.promptError ? (
    <div className="node-detail-tab-fill node-detail-tab-centered">
      <Text type="danger">{detail.promptError}</Text>
    </div>
  ) : detail.renderedPrompt ? (
    <div className="node-detail-editor-fill">
      <Editor
        height="100%"
        language="markdown"
        value={detail.renderedPrompt}
        beforeMount={configureMonacoThemes}
        theme={monacoTheme}
        options={{ readOnly: true, minimap: { enabled: false }, scrollBeyondLastLine: false, wordWrap: 'on' }}
      />
    </div>
  ) : (
    <div className="node-detail-tab-fill node-detail-tab-centered">
      <Text type="secondary">Prompt is not available for this execution.</Text>
    </div>
  );

  const logTab: ReactNode = nodeExecution ? (
    <div className="node-detail-tab-fill">
      <NodeLogViewer
        runId={runId}
        nodeExecutionId={nodeExecution.node_execution_id}
        monacoTheme={monacoTheme}
      />
    </div>
  ) : (
    <div className="node-detail-tab-fill node-detail-tab-centered">
      <Text type="secondary">No execution yet</Text>
    </div>
  );

  const nodeModelValue = isAiNode
    ? (nodeExecution?.effective_model || nodeExecution?.requested_model || nodeModel?.data?.model || nodeModel?.model || 'default')
    : null;
  const requestedNodeModel = nodeExecution?.requested_model || nodeModel?.data?.model || nodeModel?.model || null;
  const showModelFallback = isAiNode
    && Boolean(nodeExecution?.effective_model)
    && Boolean(requestedNodeModel)
    && nodeExecution?.effective_model !== requestedNodeModel;

  const infoTab: ReactNode = nodeExecution ? (
    <div className="node-detail-info-tab">
      <Descriptions size="small" column={1} bordered>
        <Descriptions.Item label="Status">
          <Tag color={STATUS_COLORS[status ?? ''] || 'default'}>{status}</Tag>
        </Descriptions.Item>
        <Descriptions.Item label="Attempt">{nodeExecution.attempt_no ?? '—'}</Descriptions.Item>
        <Descriptions.Item label="Started">
          {nodeExecution.started_at ? new Date(nodeExecution.started_at).toLocaleString() : '—'}
        </Descriptions.Item>
        <Descriptions.Item label="Finished">
          {nodeExecution.finished_at ? new Date(nodeExecution.finished_at).toLocaleString() : '—'}
        </Descriptions.Item>
        {isAiNode && (
          <Descriptions.Item label="Node Model">
            <Space size={6} wrap>
              <span className="mono">{nodeModelValue}</span>
              {showModelFallback && requestedNodeModel && <Tag color="warning">fallback from {requestedNodeModel}</Tag>}
            </Space>
          </Descriptions.Item>
        )}
        {isAiNode && (
          <Descriptions.Item label="Token Usage">
            {renderNodeTokenUsage(nodeExecution.token_usage)}
          </Descriptions.Item>
        )}
        {nodeExecution.error_code && (
          <Descriptions.Item label="Error Code">
            <Tag color="error">{nodeExecution.error_code}</Tag>
          </Descriptions.Item>
        )}
        {nodeExecution.error_message && (
          <Descriptions.Item label="Error">{nodeExecution.error_message}</Descriptions.Item>
        )}
      </Descriptions>

      {isAiNode && (
        <NodeSkillsList
          monacoTheme={monacoTheme}
          skillRefs={detail.executionSkillRefs}
          subagentRefs={detail.executionSubagentRefs}
          skillContents={detail.skillContents}
          loading={detail.skillsLoading}
          error={detail.skillsError}
        />
      )}
    </div>
  ) : (
    <Text type="secondary">No execution yet</Text>
  );

  const summaryTab: ReactNode = !nodeExecution ? (
    <div className="node-detail-tab-fill node-detail-tab-centered">
      <Text type="secondary">No execution yet</Text>
    </div>
  ) : (() => {
    const summary = normalizeStepSummary(nodeExecution.step_summary_json);
    if (summary.isEmpty) {
      return (
        <div className="node-detail-tab-fill node-detail-tab-centered">
          <Text type="secondary">Step summary is not available for this execution.</Text>
        </div>
      );
    }
    return (
      <div className="node-detail-tab-stack">
        {summary.invalidJson && (
          <Text type="warning">Summary is not valid JSON. Showing raw content.</Text>
        )}
        <div className="node-detail-editor-fill">
          <Editor
            height="100%"
            language={summary.language}
            value={summary.content}
            beforeMount={configureMonacoThemes}
            theme={monacoTheme}
            options={{ readOnly: true, minimap: { enabled: false }, scrollBeyondLastLine: false, wordWrap: 'on' }}
          />
        </div>
      </div>
    );
  })();

  const auditTab: ReactNode = nodeExecution ? (
    <AuditTab
      runId={runId}
      nodeExecutions={nodeExecutions}
      preFilterNodeExecutionId={nodeExecution.node_execution_id}
      hideNodeExecutionFilter
      autoRefresh={isRunActive}
      refreshIntervalMs={2000}
    />
  ) : (
    <Text type="secondary">No execution yet</Text>
  );

  const artifactsTab: ReactNode = (
    <div className="node-detail-tab-fill">
      <div className="node-detail-artifacts-layout">
        <div className="node-detail-artifacts-list">
          {detail.artifactsLoading ? (
            <div className="node-detail-tab-fill node-detail-tab-centered">
              <Spin />
            </div>
          ) : (
            <Table<ProducedArtifactRow>
              size="small"
              bordered
              pagination={false}
              rowKey="key"
              dataSource={detail.producedArtifactRows}
              rowClassName={(row) => (row.key === detail.selectedProducedArtifactKey ? 'node-detail-artifact-row-selected' : '')}
              onRow={(row) => ({
                onClick: () => detail.setSelectedProducedArtifactKey(row.key),
              })}
              columns={[
                {
                  title: '#',
                  dataIndex: 'index',
                  key: 'index',
                  width: 44,
                  render: (value) => <span className="mono">{String(value ?? '')}</span>,
                },
                {
                  title: 'Path',
                  dataIndex: 'path',
                  key: 'path',
                  render: (value) => <span className="mono">{(value as string) || '—'}</span>,
                },
                {
                  title: 'Scope',
                  dataIndex: 'scope',
                  key: 'scope',
                  width: 88,
                  render: (value) => <Tag>{String(value ?? '')}</Tag>,
                },
                {
                  title: 'Status',
                  key: 'status',
                  width: 104,
                  render: (_, row) => (row.artifact
                    ? <Tag color="success">available</Tag>
                    : <Tag color="default">missing</Tag>),
                },
              ]}
            />
          )}
          {!detail.artifactsLoading && detail.artifactsError && (
            <Text type="danger">{detail.artifactsError}</Text>
          )}
        </div>
        <div className="node-detail-artifacts-content">
          {!detail.selectedProducedArtifactRow ? (
            <div className="node-detail-tab-fill node-detail-tab-centered">
              <Text type="secondary">Select a produced artifact</Text>
            </div>
          ) : !detail.selectedProducedArtifactRow.artifact ? (
            <div className="node-detail-tab-fill node-detail-tab-centered">
              <Text type="secondary">No materialized content for selected declaration yet.</Text>
            </div>
          ) : detail.artifactContentLoading ? (
            <div className="node-detail-tab-fill node-detail-tab-centered">
              <Spin />
            </div>
          ) : detail.artifactContentError ? (
            <div className="node-detail-tab-fill node-detail-tab-centered">
              <Text type="danger">{detail.artifactContentError}</Text>
            </div>
          ) : (
            <>
              <Space size={12} wrap style={{ marginBottom: 8 }}>
                <Text type="secondary">Key: <span className="mono">{String(detail.selectedProducedArtifactRow.artifact.artifact_key)}</span></Text>
                <Text type="secondary">Version: <span className="mono">v{String(detail.selectedProducedArtifactRow.artifact.version_no)}</span></Text>
                <Text type="secondary">Size: {detail.selectedProducedArtifactRow.artifact.size_bytes
                  ? `${detail.selectedProducedArtifactRow.artifact.size_bytes} B`
                  : '—'}
                </Text>
              </Space>
              <div className="node-detail-editor-fill">
                <Editor
                  height="100%"
                  language={detectLanguage(String(detail.selectedProducedArtifactRow.artifact.path ?? ''))}
                  value={detail.selectedArtifactContent}
                  beforeMount={configureMonacoThemes}
                  theme={monacoTheme}
                  options={{ readOnly: true, minimap: { enabled: false }, scrollBeyondLastLine: false, wordWrap: 'on' }}
                />
              </div>
            </>
          )}
        </div>
      </div>
    </div>
  );

  const detailTabItems: TabItem[] = [
    { key: 'config', label: 'Node Instruction', children: configTab },
    { key: 'prompt', label: 'Prompt', children: promptTab },
    ...(isArtifactsTabEligibleNode && detail.producedArtifactRows.length > 0
      ? [{ key: 'artifacts', label: 'Artifacts', children: artifactsTab }]
      : []),
    ...((isAiNode || isHumanGateNode) ? [{ key: 'summary', label: 'Summary', children: summaryTab }] : []),
    { key: 'log', label: 'Log', children: logTab },
    { key: 'info', label: 'Info', children: infoTab },
    { key: 'audit', label: 'Audit', children: auditTab },
  ];

  const detailActiveTab = activeTabKey && detailTabItems.some((item) => item.key === activeTabKey)
    ? activeTabKey
    : undefined;

  return (
    <div style={{ height: '100%', display: 'flex', flexDirection: 'column' }}>
      <Tabs
        activeKey={detailActiveTab}
        onChange={onTabChange || undefined}
        destroyOnHidden
        className="node-detail-tabs"
        style={{ flex: 1, minHeight: 0 }}
        items={detailTabItems}
      />
    </div>
  );
}

// memo: панель с Monaco-редактором тяжёлая. Пропсы стабильны (nodeModel/
// nodeExecution — useMemo в RunDetailView, run/nodeExecutions — после
// skip-unchanged поллинга, onRunUpdated/onTabChange — стабильные ссылки), так
// что ре-рендеры родителя по другим причинам её не задевают.
export const NodeDetailPanel = memo(NodeDetailPanelImpl);

export default NodeDetailPanel;
