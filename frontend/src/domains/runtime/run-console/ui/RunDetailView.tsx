import React, {
  useCallback, useEffect, useLayoutEffect, useMemo, useRef, useState, type ReactNode,
} from 'react';
import { useTranslation } from 'react-i18next';
import { NavigateFunction, useNavigate } from 'react-router-dom';
import {
  Alert, Badge, Button, Card, Dropdown, Space, Switch, Tag, Tooltip, Typography,
} from 'antd';
import type { MenuProps } from 'antd';
import {
  ArrowUpOutlined, CompressOutlined, DownOutlined, ExpandOutlined, EyeInvisibleOutlined, MinusCircleOutlined,
  ReloadOutlined,
} from '@ant-design/icons';
import { HeaderActionsPortal, HeaderBreadcrumbChipsPortal } from '@app/shell';
import {
  StatusTag,
  formatStatusLabel,
  message,
  useFullscreen,
  TESTIDS,
  readStoredVisiblePanels,
  storeVisiblePanels,
} from '@shared/index';
import type { TFunction } from 'i18next';
import { isRunActive, isRunTerminal } from '@shared/lib/ACTIVE_RUN_STATUSES';
import {
  buildRetryableErrorCodeSet,
  normalizeRetryableErrorCode,
} from '@shared/lib/retryableNodeErrorCodes';
import {
  RunCodeEditor,
  HumanGatePanel,
  NodeDetailPanel,
  NodeExecDuration,
} from '@domains/runtime/run-detail';
import { LiveGraph } from '@domains/runtime/flow-graph';
import {
  formatDate,
  formatTokenCount,
  resolveRunType,
  resolveRunProjectName,
  resolveWorkflowConfigAgent,
  nodeTimelineColor,
  hasGateBeenNotified,
  markGateNotified,
} from '@domains/runtime/lib';
import {
  buildPanelsDropdownMenu,
  CenterCardShell,
  readStoredInfoPanelHeight,
  useInfoPanelResize,
} from '@domains/runtime/lib';
import {
  useRunDetail,
  useRunProjects,
  useRunDetailActions,
} from '../hooks';
import { RunModelResolutionNotice } from './RunModelResolutionNotice';

const { Text } = Typography;

const RUN_CONSOLE_VIEW_PANELS = [
  { key: 'run', labelKey: 'runConsole.panelRun' },
  { key: 'graph', labelKey: 'runConsole.panelGraph' },
  { key: 'timeline', labelKey: 'runConsole.executionTimeline' },
  { key: 'info', labelKey: 'runConsole.information' },
] as const;
const INFO_PANEL_HEIGHT_STORAGE_KEY = 'runConsole.infoPanelHeightPx';
const HIDDEN_PANELS_STORAGE_KEY = 'runConsole.hiddenPanels';
const RUN_CONSOLE_PANEL_KEYS = RUN_CONSOLE_VIEW_PANELS.map(({ key }) => key);

/* eslint-disable @typescript-eslint/no-explicit-any */

function renderTokenUsageSummary(tokenUsage: any, t: TFunction): ReactNode {
  if (!tokenUsage) {
    return <Text type="secondary">—</Text>;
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

export interface RunDetailViewProps {
  runId: string;
  navigate?: NavigateFunction;
}

export function RunDetailView({ runId }: RunDetailViewProps): JSX.Element {
  const { t } = useTranslation();
  const navigate = useNavigate();
  const { run, nodes, runtimeSettings, auditEventsCount, loading, reload } = useRunDetail({ runId });
  const { projects } = useRunProjects();
  const {
    recovering,
    failureSnapshotResult,
    failureSnapshotBusy,
    failureSnapshotCanResend,
    failureSnapshotCanRetryPush,
    cancelRunAction,
    retryPublishAction,
    saveFailureSnapshotAction,
    resendFailureSnapshotAction,
    retryFailureSnapshotPushAction,
    recoverRunAction,
    retryNodeAction,
  } = useRunDetailActions({
    runId,
    onAfterMutation: () => reload(),
  });
  const [selectedNodeId, setSelectedNodeId] = useState<string | null>(null);
  const [selectedNodeExecutionId, setSelectedNodeExecutionId] = useState<string | null>(null);
  const [graphFocusRequest, setGraphFocusRequest] = useState<{
    runId: string;
    nodeId: string;
    requestId: number;
  } | null>(null);
  const graphFocusSequenceRef = useRef(0);
  const [infoScope, setInfoScope] = useState<'flow' | 'node'>('flow');
  const [detailTabKey, setDetailTabKey] = useState('run-info');
  const [centerTab, setCenterTab] = useState('graph');
  // Keep-alive для табов code/gate: после первого открытия панель остаётся смонтированной
  // и скрывается CSS — иначе смена таба размонтирует HumanGatePanel/RunCodeEditor и теряет
  // созданные rework-запросы, комментарии и буфер правок (тот же приём, что у DraftsTab
  // во flow-debug). Тяжёлый graph остаётся условным — пользовательского стейта он не держит.
  const [openedCenterTabs, setOpenedCenterTabs] = useState<string[]>(['graph']);
  useLayoutEffect(() => {
    setOpenedCenterTabs((prev) => (prev.includes(centerTab) ? prev : [...prev, centerTab]));
  }, [centerTab]);
  const [visiblePanels, setVisiblePanels] = useState<string[]>(() =>
    readStoredVisiblePanels(HIDDEN_PANELS_STORAGE_KEY, RUN_CONSOLE_PANEL_KEYS));
  const [infoPanelHeightPx, setInfoPanelHeightPx] = useState<number | null>(() =>
    readStoredInfoPanelHeight(INFO_PANEL_HEIGHT_STORAGE_KEY),
  );
  const notificationPermissionPromiseRef = useRef<Promise<NotificationPermission> | null>(null);
  const notificationOwnerRef = useRef(0);
  const centerColumnRef = useRef<HTMLDivElement>(null);
  const graphPanelRef = useRef<HTMLDivElement>(null);
  const infoPanelRef = useRef<HTMLDivElement>(null);
  const timelinePanelRef = useRef<HTMLDivElement>(null);
  const [isGraphFullscreen, toggleGraphFullscreen] = useFullscreen(graphPanelRef);
  const [isInfoFullscreen, toggleInfoFullscreen] = useFullscreen(infoPanelRef);
  const [isTimelineFullscreen, toggleTimelineFullscreen] = useFullscreen(timelinePanelRef);

  const projectNames = useMemo(() => new Map(
    projects.map((project) => [project.id, project.name]),
  ), [projects]);

  // Стабильные колбэки тяжёлых детей (LiveGraph/NodeDetailPanel обёрнуты в memo):
  // без этого новая ссылка на каждый рендер сводила бы memo на нет.
  const handleNodeClick = useCallback((node: { id?: string } | null) => {
    setGraphFocusRequest(null);
    setSelectedNodeId(node?.id || null);
    setSelectedNodeExecutionId(null);
    setInfoScope('node');
    setDetailTabKey('info');
  }, []);

  const handleRunUpdated = useCallback(async (): Promise<void> => {
    await reload({ silent: true });
  }, [reload]);

  const notificationGateId = run?.current_gate?.gate_id;
  useEffect(() => {
    setGraphFocusRequest(null);
    setSelectedNodeId(null);
    setSelectedNodeExecutionId(null);
    setInfoScope('flow');
    setDetailTabKey('run-info');
    setCenterTab('graph');
    setOpenedCenterTabs(['graph']);
  }, [runId]);

  useEffect(() => {
    storeVisiblePanels(HIDDEN_PANELS_STORAGE_KEY, RUN_CONSOLE_PANEL_KEYS, visiblePanels);
  }, [visiblePanels]);

  useEffect(() => {
    // Leaving the canvas cancels its navigation intent; a later remount must
    // not replay an old timeline click after active-node following has resumed.
    if (centerTab !== 'graph' || !visiblePanels.includes('graph')) {
      setGraphFocusRequest(null);
    }
  }, [centerTab, visiblePanels]);

  useEffect(() => {
    const notificationRequestId = ++notificationOwnerRef.current;
    const isCurrentNotification = (): boolean => notificationOwnerRef.current === notificationRequestId;
    const invalidateNotification = (): void => {
      if (notificationOwnerRef.current === notificationRequestId) {
        notificationOwnerRef.current += 1;
      }
    };
    const gate = run?.current_gate;
    const gateId = gate?.gate_id;
    if (!runId || !gateId) {
      return invalidateNotification;
    }
    const gateNotificationKey = `${runId}:${gateId}`;
    if (hasGateBeenNotified(gateNotificationKey)) {
      return invalidateNotification;
    }
    markGateNotified(gateNotificationKey);
    const title = gate.gate_kind === 'human_input' ? t('runConsole.gateInputOpened') : t('runConsole.gateApprovalOpened');
    const body = gate.payload?.user_instructions
      ? String(gate.payload.user_instructions).slice(0, 160)
      : t('runConsole.gateNode', { node: gate.node_id || t('common.unknown') });
    message.info({
      key: `run-${runId}-gate-${gateId}`,
      content: `${title}. ${body}`,
      duration: 6,
    });
    if (typeof window === 'undefined' || !('Notification' in window)) {
      return invalidateNotification;
    }
    const notify = (): void => {
      try {
        new Notification(title, { body, tag: `run-${runId}-gate-${gateId}` });
      } catch (_) {
        // ignore browser notification errors
      }
    };
    if (window.Notification.permission === 'granted') {
      if (isCurrentNotification()) {
        notify();
      }
      return invalidateNotification;
    }
    if (window.Notification.permission === 'default') {
      const permissionRequest = notificationPermissionPromiseRef.current
        ?? window.Notification.requestPermission();
      notificationPermissionPromiseRef.current = permissionRequest;
      permissionRequest
        .then((permission) => {
          if (permission === 'granted' && isCurrentNotification()) {
            notify();
          }
        })
        .catch(() => {})
        .finally(() => {
          if (notificationPermissionPromiseRef.current === permissionRequest) {
            notificationPermissionPromiseRef.current = null;
          }
        });
    }
    return invalidateNotification;
    // Ownership is the logical run/gate pair. Polling commonly replaces the run and
    // current_gate objects even while the same gate remains open; depending on object
    // identity here would cancel an in-flight permission request without giving the
    // already-marked gate another chance to notify.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [notificationGateId, runId]);

  const prevGateIdRef = useRef<string | null>(null);
  // Срабатывает только при смене gate_id — сравниваем с предыдущим значением через реф.
  useEffect(() => {
    const gateId = run?.current_gate?.gate_id ?? null;
    if (gateId && gateId !== prevGateIdRef.current) {
      setCenterTab('gate');
      setVisiblePanels((prev) => (prev.includes('graph') ? prev : [...prev, 'graph']));
    } else if (!gateId && prevGateIdRef.current) {
      setCenterTab('graph');
    }
    prevGateIdRef.current = gateId ?? null;
  }, [run?.current_gate?.gate_id]);

  // Авто-выбор активной ноды: при реальной смене run.current_node_id выделяем
  // её в инфо-панели. Ручной выбор пользователем другой ноды (пока активная
  // нода не меняется) не перетирается — сравниваем с прошлым значением через реф.
  // Если выбранная нода уже завершилась (пользователь читает её результат) —
  // фокус с неё не уводим.
  const prevActiveNodeIdRef = useRef<string | null>(null);
  useEffect(() => {
    const activeNodeId = run?.current_node_id || null;
    const selectedExec = selectedNodeId ? latestNodeExecByNodeId[selectedNodeId] : null;
    const selectedFinished = !!selectedExec
      && ['succeeded', 'failed', 'cancelled'].includes(String(selectedExec.status));
    if (activeNodeId && activeNodeId !== prevActiveNodeIdRef.current && !selectedFinished) {
      setSelectedNodeId(activeNodeId);
      setSelectedNodeExecutionId(null);
      // Намеренно переводим инфо-панель в scope 'node' при смене активной ноды —
      // «всегда показываем активную ноду». Это перебивает ручной выбор scope 'flow'
      // именно при смене активной ноды (в пределах одной активной ноды выбор сохраняется).
      setInfoScope('node');
    }
    prevActiveNodeIdRef.current = activeNodeId;
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [run?.current_node_id]);

  const latestNodeExecByNodeId = useMemo<Record<string, any>>(() => {
    const latest: Record<string, any> = {};
    for (const exec of nodes) {
      const prev = latest[exec.node_id];
      if (!prev || new Date(exec.started_at) > new Date(prev.started_at)) {
        latest[exec.node_id] = exec;
      }
    }
    return latest;
  }, [nodes]);

  const selectedNodeExecution = useMemo<any>(() => {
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

  const selectedNodeModel = useMemo<any>(() => {
    if (!selectedNodeId) {
      return null;
    }
    const snapshotNodes = run?.flow_snapshot?.nodes || [];
    const snapshotNode = snapshotNodes.find((node: any) => node.id === selectedNodeId);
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
        subagentRefs: snapshotNode.subagent_refs || snapshotNode.subagentRefs || [],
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

  const retryableNodeErrorCodes = useMemo(
    () => buildRetryableErrorCodeSet(run?.retryable_node_error_codes),
    [run?.retryable_node_error_codes],
  );

  const latestRetryableFailedNode = nodes
    .filter((n) => n.status === 'failed'
      && retryableNodeErrorCodes.has(normalizeRetryableErrorCode(n.error_code)))
    .sort((a, b) => b.attempt_no - a.attempt_no)[0] || null;

  const canRetryFailedNode = run != null
    && run.status === 'failed'
    && retryableNodeErrorCodes.has(normalizeRetryableErrorCode(run.error_code))
    && latestRetryableFailedNode !== null;
  // у очищенного рана воркспейса нет — ретрай узла невозможен, только перезапуск Flow целиком
  const isRunCleared = Boolean(run?.cleared_at);
  const canRetryNode = canRetryFailedNode && !isRunCleared;

  const hidePanel = useCallback((panelKey: string) => {
    setVisiblePanels((prev) => prev.filter((key) => key !== panelKey));
  }, []);

  const showPanel = useCallback((panelKey: string) => {
    setVisiblePanels((prev) => (prev.includes(panelKey) ? prev : [...prev, panelKey]));
  }, []);

  const isRunPanelVisible = visiblePanels.includes('run');
  const isGraphPanelVisible = visiblePanels.includes('graph');
  const isTimelinePanelVisible = visiblePanels.includes('timeline');
  const isInfoPanelVisible = visiblePanels.includes('info');
  const isInfoOnlyLayout = isInfoPanelVisible && !isGraphPanelVisible;
  const hasResizableCenterPanels = isGraphPanelVisible && isInfoPanelVisible;

  const {
    isResizing: isInfoPanelResizing,
    startResize: startInfoPanelResize,
    resetHeight: resetInfoPanelHeight,
    handleKeyDown: handleInfoPanelResizerKeyDown,
  } = useInfoPanelResize({
    centerColumnRef,
    heightPx: infoPanelHeightPx,
    setHeightPx: setInfoPanelHeightPx,
    enabled: hasResizableCenterPanels,
    storageKey: INFO_PANEL_HEIGHT_STORAGE_KEY,
  });

  const centerColumnStyle = hasResizableCenterPanels && infoPanelHeightPx != null && Number.isFinite(infoPanelHeightPx)
    ? { '--run-console-info-panel-height': `${infoPanelHeightPx}px` }
    : undefined;

  if (!run) {
    return <Card loading={loading} />;
  }

  const runType = resolveRunType(run);
  const workspaceRoot = run.workspace_root || runtimeSettings?.workspace_root || '—';
  const workflowConfigAgent = resolveWorkflowConfigAgent(run);
  const projectName = resolveRunProjectName(run, projectNames.get(run.project_id));

  const runSummaryItems = [
    { key: 'section-live', section: t('runConsole.sectionLive') },
    { key: 'run-status', label: t('runConsole.runStatus'), tone: 'status', value: <StatusTag value={run.status} /> },
    ...(run.model_resolution ? [{
      key: 'selected-model',
      label: t('runConsole.selectedModel'),
      tone: 'status',
      value: <span className="mono">{run.model_resolution.selected_model || '—'}</span>,
    }] : []),
    { key: 'run-type', label: t('runConsole.runType'), tone: 'neutral', value: <span className="mono">{runType}</span> },
    { key: 'current-node', label: t('runConsole.currentNode'), tone: 'neutral', value: <span className="mono">{run.current_node_id || '—'}</span> },
    {
      key: 'current-gate',
      label: t('runConsole.currentGate'),
      tone: run.current_gate ? 'gate' : 'neutral',
      value: run.current_gate
        ? <StatusTag value={run.current_gate.status} />
        : <Text type="secondary">—</Text>,
    },
    {
      key: 'team',
      label: t('runConsole.team'),
      tone: run.team_name ? 'neutral' : 'neutral',
      value: run.team_name
        ? <span className="mono">{run.team_name}</span>
        : <Text type="secondary">—</Text>,
    },
    { key: 'section-context', section: t('runConsole.sectionContext') },
    { key: 'workflow', label: t('runInfo.workflow'), tone: 'neutral', value: <span className="mono">{run.flow_canonical_name || '—'}</span> },
    { key: 'project', label: t('runConsole.project'), tone: 'neutral', value: <span className="mono">{projectName}</span> },
    { key: 'workspace', label: t('runConsole.workspace'), tone: 'neutral', value: <span className="mono">{workspaceRoot}</span> },
    { key: 'workflow-config-agent', label: t('runConsole.workflowConfigAgent'), tone: 'neutral', value: <span className="mono">{workflowConfigAgent}</span> },
    { key: 'token-usage', label: t('runDetail.tokenUsage'), tone: 'metric', value: renderTokenUsageSummary(run.token_usage, t) },
    { key: 'audit-events', label: t('runConsole.auditEvents'), tone: 'metric', value: <span className="mono">{auditEventsCount}</span> },
  ];

  const infoPanelTitle = infoScope === 'node' && selectedNodeModel ? (
    <Space size={8} wrap>
      <Text strong style={{ fontSize: 13, lineHeight: 1.2 }}>
        {t('runConsole.nodeTitlePrefix', { title: selectedNodeModel.data?.title || selectedNodeModel.id })}
      </Text>
      <Tag>{selectedNodeModel.data?.nodeKind || '—'}</Tag>
      {selectedNodeExecution?.status && (
        <Tag>
          {formatStatusLabel(selectedNodeExecution.status)}
        </Tag>
      )}
    </Space>
  ) : t('runConsole.informationFlow');

  const gateTab = run?.current_gate ? {
    key: 'gate',
    label: (
      <Space size={4}>
        <Badge status="processing" />
        <span>Gate</span>
      </Space>
    ),
  } : null;
  const canStopRun = isRunActive(run.status);

  const centerTabs = [
    { key: 'graph', label: t('runConsole.panelGraph') },
    { key: 'code', label: t('runConsole.tabCode') },
    ...(gateTab ? [gateTab] : []),
  ];

  const viewsMenu = buildPanelsDropdownMenu({
    panels: RUN_CONSOLE_VIEW_PANELS,
    visiblePanels,
    t,
    groupLabelKey: 'runConsole.show',
    onToggle: (key) => {
      if (visiblePanels.includes(key)) {
        hidePanel(key);
      } else {
        showPanel(key);
      }
    },
  });

  // Действия над раном — только доступные: недоступные (в т.ч. из-за очищенного
  // воркспейса) не показываем вовсе, меню всегда отражает реальный набор операций.
  const runActions: MenuProps['items'] = [
    ...(run.status === 'publish_failed' && !isRunCleared ? [{
      key: 'retry-publish',
      icon: <ArrowUpOutlined />,
      label: t('runConsole.retryPublish'),
    }] : []),
    ...(run.failure_snapshot_available && run.publish_mode !== 'local' ? [{
      key: 'failure-snapshot',
      icon: <ArrowUpOutlined />,
      label: t('runConsole.failureSnapshotAction', { branch: `failure/${runId}` }),
      disabled: failureSnapshotBusy,
    }] : []),
    ...(run.status === 'crashed' && !isRunCleared ? [{
      key: 'recover-run',
      label: t('runConsole.recoverRun'),
      disabled: recovering,
    }] : []),
    ...(canRetryNode ? [{
      key: 'retry-node',
      icon: <ReloadOutlined />,
      label: t('runConsole.retryNode'),
    }] : []),
    // У debug-прогонов свой повтор во flow-debug; repeat-run не переносит debug_mode.
    ...(isRunTerminal(run.status) && !run.debug_mode ? [{
      key: 'repeat-run',
      icon: <ReloadOutlined />,
      label: <span data-testid="repeat-run">{t('runConsole.repeatRun')}</span>,
    }] : []),
    ...(canStopRun ? [{
      key: 'stop',
      danger: true,
      icon: <MinusCircleOutlined />,
      label: t('runConsole.stop'),
    }] : []),
  ];
  const onRunAction: MenuProps['onClick'] = ({ key }) => {
    if (key === 'retry-publish') {
      void retryPublishAction();
    } else if (key === 'failure-snapshot') {
      saveFailureSnapshotAction(run.repositories ?? []);
    } else if (key === 'recover-run') {
      void recoverRunAction();
    } else if (key === 'retry-node') {
      retryNodeAction();
    } else if (key === 'repeat-run') {
      navigate(`/run-launch?retryRunId=${runId}`);
    } else if (key === 'stop') {
      void cancelRunAction();
    }
  };

  return (
    <div className="flow-debugger-page run-console-debug-page">
      <HeaderBreadcrumbChipsPortal>
        <StatusTag value={run.status} data-testid="run-status" />
        {isRunCleared && (
          <Tooltip title={`${t('runConsole.clearedRunHint')}${run.cleared_at ? ` (${formatDate(run.cleared_at)})` : ''}`}>
            <Tag data-testid="run-cleared-tag">{t('runConsole.clearedRunBadge')}</Tag>
          </Tooltip>
        )}
      </HeaderBreadcrumbChipsPortal>
      <HeaderActionsPortal>
        <div className="page-header page-header-controls">
          <Space wrap>
            {runActions != null && runActions.length > 0 && (
              <Dropdown trigger={['click']} menu={{ items: runActions, onClick: onRunAction }}>
                <Button>{t('runConsole.actions')} <DownOutlined /></Button>
              </Dropdown>
            )}
            <Dropdown trigger={['click']} menu={viewsMenu}>
              <Button>{t('runConsole.views')} <DownOutlined /></Button>
            </Dropdown>
          </Space>
        </div>
      </HeaderActionsPortal>

      {(failureSnapshotResult || failureSnapshotCanResend) && (
        <Alert
          style={{ margin: '8px 12px' }}
          type={failureSnapshotResult?.status === 'succeeded' ? 'success' : 'warning'}
          showIcon
          message={failureSnapshotResult
            ? t('runConsole.failureSnapshotResult', { branch: failureSnapshotResult.branch })
            : t('runConsole.failureSnapshotUnverified')}
          description={failureSnapshotResult && (
            <ul style={{ marginBottom: 0 }}>
              {failureSnapshotResult.repositories?.map((repository) => (
                <li key={repository.alias}>
                  {repository.alias}: {repository.push_status ?? t('runConsole.failureSnapshotPending')}
                  {repository.error_code ? ` (${repository.error_code})` : ''}
                </li>
              ))}
            </ul>
          )}
          action={(
            <Space>
              {failureSnapshotCanResend && (
                <Button size="small" loading={failureSnapshotBusy} onClick={() => void resendFailureSnapshotAction()}>
                  {t('runConsole.failureSnapshotResend')}
                </Button>
              )}
              {failureSnapshotCanRetryPush && (
                <Button size="small" loading={failureSnapshotBusy} onClick={() => void retryFailureSnapshotPushAction()}>
                  {t('runConsole.failureSnapshotRetryPush')}
                </Button>
              )}
            </Space>
          )}
        />
      )}

      <div className={`flow-debugger-body run-console-debug-body${isInfoOnlyLayout ? ' run-console-debug-body--info-only' : ''}`}>
        {isRunPanelVisible && (
          <div className="flow-debugger-left-column run-console-debug-left-column">
            <Card className="flow-debugger-side-card run-console-debug-run-card">
              <div className="flow-debugger-panel-head">
                <Text strong style={{ fontSize: 12 }}>{t('runConsole.panelRun')}</Text>
                <Button
                  className="flow-debugger-hide-btn"
                  type="text"
                  size="small"
                  icon={<EyeInvisibleOutlined />}
                  onClick={() => hidePanel('run')}
                  title={t('runConsole.hide')}
                  aria-label={t('runConsole.ariaHidePanel', { panel: t('runConsole.panelRun') })}
                />
              </div>
              <div className="run-console-debug-run-body">
                <RunModelResolutionNotice
                  resolution={run.model_resolution || null}
                  launchSource={run.launch_source || null}
                />
                {runSummaryItems.map((item) => {
                  if ('section' in item && item.section) {
                    return (
                      <div key={item.key} className="run-console-debug-run-section">
                        <span>{item.section}</span>
                      </div>
                    );
                  }
                  const row = item as { key: string; label: string; tone?: string; value: ReactNode };
                  return (
                    <div key={row.key} className={`run-console-debug-run-row${row.tone ? ` is-${row.tone}` : ''}`}>
                      <div className="run-console-debug-run-label">{row.label}</div>
                      <div className="run-console-debug-run-value">{row.value}</div>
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
            style={centerColumnStyle as React.CSSProperties}
          >
            {isGraphPanelVisible && (
              <CenterCardShell
                panelRef={graphPanelRef}
                title={t('runConsole.panelExecutionConsole')}
                isFullscreen={isGraphFullscreen}
                onToggleFullscreen={toggleGraphFullscreen}
                fullscreenTitle={t('runConsole.fullscreen')}
                exitFullscreenTitle={t('runConsole.exitFullscreen')}
                fullscreenAria={t('runConsole.ariaFullscreen', { panel: t('runConsole.panelGraph') })}
                exitFullscreenAria={t('runConsole.ariaExitFullscreen', { panel: t('runConsole.panelGraph') })}
                onHide={() => hidePanel('graph')}
                hideTitle={t('runConsole.hide')}
                hideAria={t('runConsole.ariaHidePanel', { panel: t('runConsole.panelGraph') })}
                tabs={centerTabs}
                activeTab={centerTab}
                onTabChange={setCenterTab}
                tabTestId={(key) => TESTIDS.run.centerTab(key)}
              >
                <div style={{ flex: 1, minHeight: 0 }}>
                    {centerTab === 'graph' && (
                      run.flow_snapshot ? (
                        <LiveGraph
                          key={runId}
                          flowSnapshot={run.flow_snapshot}
                          nodeExecutions={nodes}
                          activeNodeId={run.current_node_id}
                          selectedNodeId={selectedNodeId}
                          focusRequest={graphFocusRequest?.runId === runId ? graphFocusRequest : null}
                          isActive={canStopRun}
                          onNodeClick={handleNodeClick}
                          initialDirection="TB"
                        />
                      ) : (
                        <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'center', height: '100%' }}>
                          <Text type="secondary">{t('runConsole.flowSnapshotUnavailable')}</Text>
                        </div>
                      )
                    )}
                    {openedCenterTabs.includes('code') && (
                      <div
                        style={{
                          height: '100%',
                          display: centerTab === 'code' ? 'flex' : 'none',
                          flexDirection: 'column',
                          overflow: 'hidden',
                        }}
                      >
                        <RunCodeEditor
                          runId={runId}
                          runStatus={run.status}
                          takeoverMode={run.current_gate?.payload?.takeover_mode || null}
                        />
                      </div>
                    )}
                    {centerTab === 'gate' && run.current_gate && isRunCleared && (
                      <Alert type="warning" showIcon message={t('runConsole.clearedRunHint')} />
                    )}
                    {openedCenterTabs.includes('gate') && run.current_gate && !isRunCleared && (
                      <div
                        key={run.current_gate.gate_id}
                        style={{
                          height: '100%',
                          display: centerTab === 'gate' ? 'flex' : 'none',
                          flexDirection: 'column',
                          overflow: 'hidden',
                        }}
                      >
                        <HumanGatePanel
                          runId={runId}
                          gateId={run.current_gate.gate_id}
                          active={centerTab === 'gate'}
                          onResolved={() => {
                            void reload({ silent: true });
                            setCenterTab('graph');
                          }}
                          onOpenCodeTab={() => setCenterTab('code')}
                          onTakeoverStarted={({ mode }) => {
                            if (mode === 'local') {
                              setCenterTab('code');
                            }
                          }}
                          compact
                        />
                      </div>
                    )}
                  </div>
              </CenterCardShell>
            )}

            {hasResizableCenterPanels && (
              <div
                className={`run-console-panel-resizer${isInfoPanelResizing ? ' is-active' : ''}`}
                role="separator"
                aria-orientation="horizontal"
                aria-label={t('runConsole.ariaResizeInfoPanel')}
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
                          checkedChildren={t('runConsole.switchNode')}
                          unCheckedChildren={t('runConsole.switchFlow')}
                          style={{ width: 'fit-content' }}
                        />
                        <Button
                          className="flow-debugger-hide-btn"
                          type="text"
                          size="small"
                          icon={isInfoFullscreen ? <CompressOutlined /> : <ExpandOutlined />}
                          onClick={toggleInfoFullscreen}
                          title={isInfoFullscreen ? t('runConsole.exitFullscreen') : t('runConsole.fullscreen')}
                          aria-label={isInfoFullscreen
                            ? t('runConsole.ariaExitFullscreen', { panel: t('runConsole.information') })
                            : t('runConsole.ariaFullscreen', { panel: t('runConsole.information') })}
                        />
                        <Button
                          className="flow-debugger-hide-btn"
                          type="text"
                          size="small"
                          icon={<EyeInvisibleOutlined />}
                          onClick={() => hidePanel('info')}
                          title={t('runConsole.hide')}
                          aria-label={t('runConsole.ariaHidePanel', { panel: t('runConsole.information') })}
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
                    onRunUpdated={handleRunUpdated}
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
                  <Text strong style={{ fontSize: 12 }}>{t('runConsole.executionTimeline')}</Text>
                  <Space size={4}>
                    <Button
                      className="flow-debugger-hide-btn"
                      type="text"
                      size="small"
                      icon={isTimelineFullscreen ? <CompressOutlined /> : <ExpandOutlined />}
                      onClick={toggleTimelineFullscreen}
                      title={isTimelineFullscreen ? t('runConsole.exitFullscreen') : t('runConsole.fullscreen')}
                      aria-label={isTimelineFullscreen
                        ? t('runConsole.ariaExitFullscreen', { panel: t('runConsole.executionTimeline') })
                        : t('runConsole.ariaFullscreen', { panel: t('runConsole.executionTimeline') })}
                    />
                    <Button
                      className="flow-debugger-hide-btn"
                      type="text"
                      size="small"
                      icon={<EyeInvisibleOutlined />}
                      onClick={() => hidePanel('timeline')}
                      title={t('runConsole.hide')}
                      aria-label={t('runConsole.ariaHidePanel', { panel: t('runConsole.executionTimeline') })}
                    />
                  </Space>
                </div>
              )}
            >
              <div className="run-console-debug-timeline-body">
                {nodes.length === 0 ? (
                  <Text type="secondary" style={{ fontSize: 12 }}>{t('runConsole.noExecutionsYet')}</Text>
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
                          setGraphFocusRequest(exec.node_id ? {
                            runId,
                            nodeId: exec.node_id,
                            requestId: ++graphFocusSequenceRef.current,
                          } : null);
                          showPanel('graph');
                          setCenterTab('graph');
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
                              <NodeExecDuration exec={exec} />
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

export default RunDetailView;
