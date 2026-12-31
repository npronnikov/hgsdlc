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
 *     Publish (опционально) / Audit / Hooks (через useRunHooksPolling).
 *
 * Контракт DOM/className 1:1 с v1. Машиная граница: композитор НЕ вызывает apiRequest,
 * только делегирует в hooks/use*.
 */

import { memo, useCallback, useState, type CSSProperties, type ReactNode } from 'react';
import { Button, Descriptions, Space, Spin, Table, Tabs, Tag, Typography } from 'antd';
import { useTranslation } from 'react-i18next';
import { GateClarificationHistory } from '@domains/runtime/gate';
import type { TFunction } from 'i18next';
import { MonacoEditor as Editor } from '@shared/ui/MonacoEditor';
import {
  configureMonacoThemes,
  detectLanguage,
  formatTokenCount,
  getMonacoThemeName,
  isRunActive,
  message,
  useRunHooksPolling,
  useThemeMode,
} from '@shared/index';
import { useNodeDetail } from '../hooks/useNodeDetail';
import { ExternalGatePanel } from './ExternalGatePanel';
import { useRunPublishActions } from '../hooks/useRunPublishActions';
import {
  READONLY_MONACO_VIEWER_OPTIONS,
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

type TabItem = { key: string; label: string; children: ReactNode; style?: CSSProperties };

function renderNodeTokenUsage(tokenUsage: Record<string, unknown> | null | undefined, t: TFunction): ReactNode {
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
      <span className="mono">{t('runDetail.tokenIn')} {formatTokenCount(tokenUsage.input_tokens)}</span>
      <span className="mono">{t('runDetail.tokenOut')} {formatTokenCount(tokenUsage.output_tokens)}</span>
      {tokenPart(t('runDetail.tokenCached'), tokenUsage.cached_input_tokens)}
      {tokenPart(t('runDetail.tokenCacheCreate'), tokenUsage.cache_creation_input_tokens)}
      {tokenPart(t('runDetail.tokenCacheRead'), tokenUsage.cache_read_input_tokens)}
      {tokenPart(t('runDetail.tokenReasoning'), tokenUsage.reasoning_output_tokens)}
      <span className="mono">{t('runDetail.tokenTotal')} {formatTokenCount(tokenUsage.total_tokens)}</span>
      {Number(tokenUsage.missing_node_executions || 0) > 0 ? <Tag color="warning">{t('runDetail.tokenPartial')}</Tag> : null}
    </Space>
  );
}

function isPublishPhaseVisible(run: NodeDetailPanelProps['run']): boolean {
  // awaiting_merge — publish-фаза живёт до мёрджа PR-группы человеком в GitVerse:
  // кубики и живой статус PR должны показываться ровно в этом статусе.
  return ['waiting_publish', 'publish_failed', 'completed', 'awaiting_merge'].includes(run?.status ?? '');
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
  panelVisible = true,
  onTabChange = null,
  showPublicationTab = true,
  onRunUpdated,
}: NodeDetailPanelProps): JSX.Element {
  const { isDark } = useThemeMode();
  const { t } = useTranslation();
  const monacoTheme = getMonacoThemeName(isDark);
  const [logControlsContainer, setLogControlsContainer] = useState<HTMLDivElement | null>(null);
  const [uncontrolledTab, setUncontrolledTab] = useState<string | null>(null);
  const visibleTab = activeTabKey ?? uncontrolledTab ?? (nodeModel ? 'config' : 'run-info');
  const handleTabChange = useCallback((key: string) => {
    setUncontrolledTab(key);
    onTabChange?.(key);
  }, [onTabChange]);

  const nodeKind = nodeModel?.data?.nodeKind || nodeModel?.nodeKind || '';
  const normalizedNodeKind = String(nodeKind || '').toLowerCase();
  const isAiNode = normalizedNodeKind === 'ai';
  const isCommandNode = normalizedNodeKind === 'command';
  const isHumanInputNode = normalizedNodeKind === 'human_input';
  const isHumanGateNode = normalizedNodeKind === 'human_input' || normalizedNodeKind === 'human_approval';
  const isArtifactsTabEligibleNode = isAiNode || isCommandNode || isHumanInputNode;
  const runActive = isRunActive(String(run?.status || ''));

  const detail = useNodeDetail({
    nodeModel,
    nodeExecution,
    runId,
    isAiNode,
    isArtifactsTabEligibleNode,
    currentGate: panelVisible ? run?.current_gate : null,
    onRunUpdated,
    promptVisible: panelVisible && (visibleTab === 'prompt' || visibleTab === 'info'),
  });

  const { retryPublish, retryPublishLoading, recoverRun, recoverRunLoading } = useRunPublishActions({
    runId,
    onRunUpdated,
  });

  const { outboundRecords, loading: hooksLoading } = useRunHooksPolling(runId, {
    enabled: panelVisible && !nodeModel && visibleTab === 'hooks',
    poll: true,
  });

  const fullUserRequest = String(run?.feature_request || '');
  const hasUserRequest = fullUserRequest.trim().length > 0;
  const runRepositories = Array.isArray(run?.repositories) ? run.repositories : [];
  const takeoverPayload = run?.current_gate?.payload && typeof run.current_gate.payload === 'object' && !Array.isArray(run.current_gate.payload)
    ? run.current_gate.payload
    : {};

  const isExternalGateNode = normalizedNodeKind === 'external_gate';

const copyFullUserRequest = useCallback(async (): Promise<void> => {
    if (!hasUserRequest) {
      return;
    }
    try {
      await copyTextToClipboard(fullUserRequest);
      message.success(t('runDetail.userRequestCopied'));
    } catch (err) {
      message.errorFrom(err, t('runDetail.copyUserRequestFailed'));
    }
  }, [fullUserRequest, hasUserRequest, t]);

  // ───── RUN MODE: узел не выбран, есть runId ─────
  if (!nodeModel) {
    if (!runId) {
      return (
        <div style={{ padding: 24, color: '#888' }}>
          <Text type="secondary">{t('runDetail.selectRunPrompt')}</Text>
        </div>
      );
    }

    const publishPhaseVisible = isPublishPhaseVisible(run);
    const runTabItems: TabItem[] = [
      {
        key: 'run-info',
        label: t('runDetail.tabRunInfo'),
        children: (
          <RunInfoTab
            run={run}
            isRunActive={runActive}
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
            label: t('runDetail.tabTakeover'),
            children: <RunTakeoverTab takeoverPayload={takeoverPayload} />,
          }]
        : []),
      ...(showPublicationTab ? [{
        key: 'publish',
        label: t('runDetail.tabPublish'),
        children: (
          <PublishPipeline
            run={run}
            repositories={runRepositories}
            publishPhaseVisible={publishPhaseVisible}
            visible={panelVisible}
            retryPublishLoading={retryPublishLoading}
            onRetryPublish={retryPublish}
          />
        ),
      }] : []),
      {
        key: 'audit',
        label: t('runDetail.tabAudit'),
        children: (
          <AuditTab
            runId={runId}
            nodeExecutions={nodeExecutions}
            autoRefresh={runActive}
            enabled={panelVisible}
            refreshIntervalMs={5000}
          />
        ),
      },
      {
        key: 'hooks',
        label: t('runDetail.tabHooks'),
        children: (
          <Space direction="vertical" size={12} style={{ width: '100%' }}>
            <Table
              title={() => t('runDetail.hooksOutgoing')}
              rowKey="id"
              size="small"
              loading={hooksLoading}
              pagination={false}
              dataSource={outboundRecords}
              columns={[
                { title: t('runDetail.hooksColHook'), dataIndex: 'hook_name' },
                { title: t('runDetail.hooksColEvent'), dataIndex: 'event' },
                { title: 'HTTP', dataIndex: 'http_status', render: (value: unknown) => (value as number) ?? '—' },
                { title: t('runDetail.hooksColError'), dataIndex: 'error', ellipsis: true, render: (value: unknown) => (value as string) || '—' },
                { title: t('runDetail.hooksColFired'), dataIndex: 'fired_at', render: (value: unknown) => value ? new Date(value as string).toLocaleString() : '—' },
              ]}
              locale={{ emptyText: t('runDetail.noOutgoingHooks') }}
            />
          </Space>
        ),
      },
    ];

    const runActiveTab = runTabItems.some((item) => item.key === visibleTab)
      ? visibleTab
      : 'run-info';

    return (
      <div style={{ height: '100%', display: 'flex', flexDirection: 'column' }}>
        <Tabs
          activeKey={runActiveTab}
          onChange={handleTabChange}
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
            options={READONLY_MONACO_VIEWER_OPTIONS}
          />
        </div>
      )}
      {!instruction && <Text type="secondary">{t('runDetail.noInstruction')}</Text>}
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
      <Text type="secondary">{t('runDetail.promptAiOnly')}</Text>
    </div>
  ) : !nodeExecution ? (
    <div className="node-detail-tab-fill node-detail-tab-centered">
      <Text type="secondary">{t('runDetail.noExecution')}</Text>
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
        options={READONLY_MONACO_VIEWER_OPTIONS}
      />
    </div>
  ) : (
    <div className="node-detail-tab-fill node-detail-tab-centered">
      <Text type="secondary">{t('runDetail.promptUnavailable')}</Text>
    </div>
  );

  const logTab: ReactNode = nodeExecution ? (
    <div className="node-detail-tab-fill">
      <NodeLogViewer
        runId={runId}
        nodeExecutionId={nodeExecution.node_execution_id}
        attemptStatus={nodeExecution.status}
        monacoTheme={monacoTheme}
        visible={panelVisible}
        controlsContainer={logControlsContainer}
      />
    </div>
  ) : (
    <div className="node-detail-tab-fill node-detail-tab-centered">
      <Text type="secondary">{t('runDetail.noExecution')}</Text>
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
        <Descriptions.Item label={t('runDetail.fieldStatus')}>
          <Tag color={STATUS_COLORS[status ?? ''] || 'default'}>{status}</Tag>
        </Descriptions.Item>
        <Descriptions.Item label={t('runDetail.fieldAttempt')}>{nodeExecution.attempt_no ?? '—'}</Descriptions.Item>
        {isExternalGateNode && (
          <Descriptions.Item label={t('runDetail.externalGateTitle')}>
            <ExternalGatePanel
              key={nodeExecution.node_execution_id}
              runId={runId}
              nodeExecutionId={String(nodeExecution.node_execution_id ?? '')}
              active={runActive}
              visible={panelVisible}
            />
          </Descriptions.Item>
        )}
        <Descriptions.Item label={t('runDetail.fieldStarted')}>
          {nodeExecution.started_at ? new Date(nodeExecution.started_at).toLocaleString() : '—'}
        </Descriptions.Item>
        <Descriptions.Item label={t('runDetail.fieldFinished')}>
          {nodeExecution.finished_at ? new Date(nodeExecution.finished_at).toLocaleString() : '—'}
        </Descriptions.Item>
        {isAiNode && (
          <Descriptions.Item label={t('runDetail.fieldNodeModel')}>
            <Space size={6} wrap>
              <span className="mono">{nodeModelValue}</span>
              {showModelFallback && requestedNodeModel && (
                <Tag color="warning">{t('runDetail.modelFallbackFrom', { model: requestedNodeModel })}</Tag>
              )}
            </Space>
          </Descriptions.Item>
        )}
        {isAiNode && (
          <Descriptions.Item label={t('runDetail.tokenUsage')}>
            {renderNodeTokenUsage(nodeExecution.token_usage, t)}
          </Descriptions.Item>
        )}
        {nodeExecution.error_code && (
          <Descriptions.Item label={t('runDetail.fieldErrorCode')}>
            <Tag color="error">{nodeExecution.error_code}</Tag>
          </Descriptions.Item>
        )}
        {nodeExecution.error_message && (
          <Descriptions.Item label={t('runDetail.fieldError')}>{nodeExecution.error_message}</Descriptions.Item>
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
    <Text type="secondary">{t('runDetail.noExecution')}</Text>
  );

  const summaryTab: ReactNode = !nodeExecution ? (
    <div className="node-detail-tab-fill node-detail-tab-centered">
      <Text type="secondary">{t('runDetail.noExecution')}</Text>
    </div>
  ) : (() => {
    const summary = normalizeStepSummary(nodeExecution.step_summary_json);
    if (summary.isEmpty) {
      return (
        <div className="node-detail-tab-fill node-detail-tab-centered">
          <Text type="secondary">{t('runDetail.summaryUnavailable')}</Text>
        </div>
      );
    }
    return (
      <div className="node-detail-tab-stack">
        {summary.invalidJson && (
          <Text type="warning">{t('runDetail.summaryInvalidJson')}</Text>
        )}
        <div className="node-detail-editor-fill">
          <Editor
            height="100%"
            language={summary.language}
            value={summary.content}
            beforeMount={configureMonacoThemes}
            theme={monacoTheme}
            options={READONLY_MONACO_VIEWER_OPTIONS}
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
      autoRefresh={runActive}
      enabled={panelVisible}
      refreshIntervalMs={5000}
    />
  ) : (
    <Text type="secondary">{t('runDetail.noExecution')}</Text>
  );

  const artifactsTab: ReactNode = (
    <div className="node-detail-tab-fill">
      <div className="node-detail-artifacts-layout">
        <div className="node-detail-artifacts-list">
          {(detail.canDownloadArtifact || detail.artifactDownloadError) && (
            <Space wrap size={8} style={{ flexShrink: 0 }}>
              {detail.canDownloadArtifact && (
                <Button
                  data-testid="run-artifact-download"
                  size="small"
                  loading={detail.artifactDownloadBusy}
                  onClick={() => void detail.downloadSelectedArtifact()}
                >
                  {t('runDetail.downloadArtifact')}
                </Button>
              )}
              {detail.artifactDownloadBusy && (
                <Button size="small" onClick={detail.cancelArtifactDownload}>
                  {t('common.cancel')}
                </Button>
              )}
              {detail.artifactDownloadError && (
                <Text role="alert" type="danger">{detail.artifactDownloadError}</Text>
              )}
            </Space>
          )}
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
                  title: t('runInfo.path'),
                  dataIndex: 'path',
                  key: 'path',
                  render: (value) => <span className="mono">{(value as string) || '—'}</span>,
                },
                {
                  title: t('runInfo.scope'),
                  dataIndex: 'scope',
                  key: 'scope',
                  width: 88,
                  render: (value) => <Tag>{String(value ?? '')}</Tag>,
                },
                {
                  title: t('runDetail.fieldStatus'),
                  key: 'status',
                  width: 104,
                  render: (_, row) => (row.artifact
                    ? <Tag color="success">{t('runDetail.artifactAvailable')}</Tag>
                    : <Tag color="default">{t('runDetail.artifactMissing')}</Tag>),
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
              <Text type="secondary">{t('runDetail.selectArtifact')}</Text>
            </div>
          ) : !detail.selectedProducedArtifactRow.artifact ? (
            <div className="node-detail-tab-fill node-detail-tab-centered">
              <Text type="secondary">{t('runDetail.noArtifactContent')}</Text>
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
                <Text type="secondary">{t('runDetail.artifactKeyLabel')} <span className="mono">{String(detail.selectedProducedArtifactRow.artifact.artifact_key)}</span></Text>
                <Text type="secondary">{t('runDetail.artifactVersionLabel')} <span className="mono">v{String(detail.selectedProducedArtifactRow.artifact.version_no)}</span></Text>
                <Text type="secondary">{t('runDetail.artifactSizeLabel')} {detail.selectedProducedArtifactRow.artifact.size_bytes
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
                  options={READONLY_MONACO_VIEWER_OPTIONS}
                />
              </div>
            </>
          )}
        </div>
      </div>
    </div>
  );

  const detailTabItems: TabItem[] = [
    { key: 'config', label: t('runInfo.nodeInstruction'), children: configTab },
    { key: 'prompt', label: t('runDetail.tabPrompt'), children: promptTab },
    ...(isArtifactsTabEligibleNode && detail.producedArtifactRows.length > 0
      ? [{ key: 'artifacts', label: t('runDetail.tabArtifacts'), children: artifactsTab }]
      : []),
    ...((isAiNode || isHumanGateNode || isExternalGateNode)
      ? [{ key: 'summary', label: t('runDetail.tabSummary'), children: summaryTab }]
      : []),
    { key: 'log', label: t('runDetail.tabLog'), children: logTab },
    { key: 'info', label: t('runDetail.tabInfo'), children: infoTab },
    ...(isAiNode && runId && nodeExecution?.node_execution_id ? [{
      key: 'clarifications',
      label: t('clarification.history'),
      style: { overflowY: 'auto' } satisfies CSSProperties,
      children: <GateClarificationHistory runId={runId} executionId={nodeExecution.node_execution_id}
        revision={run?.resource_version} onAnswered={onRunUpdated} />,
    }] : []),
    { key: 'audit', label: t('runDetail.tabAudit'), children: auditTab },
  ];

  const detailActiveTab = detailTabItems.some((item) => item.key === visibleTab)
    ? visibleTab
    : 'config';

  return (
    <div style={{ height: '100%', display: 'flex', flexDirection: 'column' }}>
      <Tabs
        activeKey={detailActiveTab}
        onChange={handleTabChange}
        destroyOnHidden
        className="node-detail-tabs"
        tabBarExtraContent={<div ref={setLogControlsContainer} className="node-detail-log-controls-host" />}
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
