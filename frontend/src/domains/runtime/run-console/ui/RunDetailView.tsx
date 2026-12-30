import { createPortal } from 'react-dom';
import { useRunAssistant } from '@domains/assistant';
import { availableRunActions } from '../model/simpleRun';
import { SimpleRun } from './SimpleRun';
import { useDiagnosis } from '../hooks/useSimpleRun';
import { followMenuLinkOnEnter } from '@shared/lib/pageNavigation';
import { PermissionVisibilityContext, usePermissionVisibility } from '@shared/rbac/PermissionVisibility';
import React, {
  useCallback, useEffect, useLayoutEffect, useMemo, useRef, useState, type ReactNode,
} from 'react';
import { useTranslation } from 'react-i18next';
import { Link, NavigateFunction } from 'react-router-dom';
import {
  Alert, Badge, Button, Card, Dropdown, Space, Switch, Tag, Tooltip, Typography,
} from 'antd';
import type { MenuProps } from 'antd';
import {
  ArrowUpOutlined, CompressOutlined, DownOutlined, ExpandOutlined, LeftOutlined, RightOutlined, MinusCircleOutlined,
  HolderOutlined, ReloadOutlined,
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
import { isRunActive } from '@shared/lib/ACTIVE_RUN_STATUSES';
import {
  RunCodeEditor,
  HumanGatePanel,
  NodeDetailPanel,
  NodeExecDuration,
} from '@domains/runtime/run-detail';
import { LiveGraph } from '@domains/runtime/flow-graph';
import { GateClarificationPanel, useGateCommandStatus, type GateDraftFields } from '@domains/runtime/gate';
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
  CenterCardShell,
  ExecutionTimelineEmptyState,
  readStoredInfoPanelHeight,
  useInfoPanelResize,
} from '@domains/runtime/lib';
import {
  useRunDetail,
  useRunProjects,
  useRunDetailActions,
} from '../hooks';
import { CollapsiblePanel } from '@domains/runtime/lib';
import { RunModelResolutionNotice } from './RunModelResolutionNotice';

const { Text } = Typography;

const INFO_PANEL_HEIGHT_STORAGE_KEY = 'runConsole.infoPanelHeightPx';
const HIDDEN_PANELS_STORAGE_KEY = 'runConsole.hiddenPanels';
const RUN_CONSOLE_PANEL_KEYS = ['run', 'timeline', 'info'] as const;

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
  simple?: boolean;
  canOperate?: boolean;
}

interface GateDraft {
  fields: GateDraftFields;
  pending?: { sent: GateDraftFields; commandId: string };
}

function withoutSent(fields: GateDraftFields, sent: GateDraftFields) {
  return Object.fromEntries(Object.entries(fields).filter(([key, value]) => sent[key] !== value));
}

function updateDraft(drafts: Record<string, GateDraft>, id: string, fields: GateDraftFields, pending = drafts[id]?.pending) {
  if (!Object.keys(fields).length) {
    if (!drafts[id]) return drafts;
    const next = { ...drafts };
    delete next[id];
    return next;
  }
  // An edit supersedes only the matching field, not the rest of the pending submission.
  const sent = pending && Object.entries(pending.sent).filter(([key, value]) => fields[key] === value);
  return { ...drafts, [id]: { fields, pending: pending && sent?.length
    ? { commandId: pending.commandId, sent: Object.fromEntries(sent) } : undefined } };
}

function ClosedGateDraft({ gateId, runId, draft, save }: {
  gateId: string; runId: string; draft: GateDraft; save: (id: string, fields: GateDraftFields) => void;
}) {
  const { t } = useTranslation();
  const { fields, pending } = draft;
  const status = useGateCommandStatus(runId, gateId, pending?.commandId, false, !!pending, runId);
  useLayoutEffect(() => {
    if (pending && status === 'applied') save(gateId, withoutSent(fields, pending.sent));
  }, [fields, gateId, pending, save, status]);

  const hidden = pending && (status === 'accepted' || status === 'applied') ? pending.sent : {};
  const text = Object.values(withoutSent(fields, hidden)).join('\n\n');
  if (!text) return null;
  return <Alert type="info" closable onClose={() => save(gateId, hidden)}
    message={t('simpleRun.closedDraft')} description={<textarea readOnly value={text} rows={3}
      aria-label={t('simpleRun.closedDraft')} style={{ width: '100%' }} />} />;
}

export function RunDetailView({ runId, simple = false, canOperate = true }: RunDetailViewProps): JSX.Element {
  const { t } = useTranslation();
  const { run, nodes, nodesStale, auditEventsCount, loading, reload, staleSince, denied, revoke, onReadError } = useRunDetail({ runId });
  const diagnosis = useDiagnosis(runId, ['failed', 'crashed', 'publish_failed'].includes(run?.status)
    ? [run.status, run.error_code, run.current_node_id, run.resource_version].join('/') : '', simple, onReadError);
  // Reparent the existing workbench without remounting editors, gate forms or discussions.
  const [workbench] = useState(() => {
    const element = document.createElement('div');
    element.style.height = '100%';
    return element;
  });
  const attach = useCallback((element: HTMLDivElement | null) => {
    if (element) element.appendChild(workbench);
  }, [workbench]);
  const [selection, setSelection] = useState<{ gateId: string | null; panel: 'code' | 'gate' } | null>(null);
  const [mountedGateId, setMountedGateId] = useState<string | null>(null);
  const [classicVisited, setClassicVisited] = useState(!simple);
  useEffect(() => { if (!simple) setClassicVisited(true); }, [simple]);
  const [visited, setVisited] = useState(simple);
  useEffect(() => { if (simple) setVisited(true); }, [simple]);
  const { projects } = useRunProjects();
  const {
    recovering,
    failureSnapshotBusy,
    cancelRunAction,
    retryPublishAction,
    saveFailureSnapshotAction,
    recoverRunAction,
    retryNodeAction,
  } = useRunDetailActions({
    runId,
    enabled: !!run && canOperate,
    confirmationScope: JSON.stringify([run?.status, run?.cleared_at, run?.current_node_id, run?.finished_at]),
    snapshotAvailable: run?.failure_snapshot_available === true,
    retryScope: JSON.stringify([diagnosis?.retryable, diagnosis?.execution]),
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
  const [isGraphFullscreen, toggleGraphFullscreen] = useFullscreen(graphPanelRef);
  const [isInfoFullscreen, toggleInfoFullscreen] = useFullscreen(infoPanelRef);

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

  const pageVisible = usePermissionVisibility();
  const gateAllowed = run?.current_gate?.can_open !== false
    && (canOperate || (run?.current_gate?.can_open === true && !run.current_gate.event_payload_pending));
  const notificationGateId = gateAllowed ? run?.current_gate?.gate_id : undefined;
  const clarificationGateId = run?.current_gate?.gate_kind === 'ai_clarification'
    ? run.current_gate.gate_id : run?.queued_reason === 'ai_clarification' ? run.queued_gate_id : null;
  const displayedGateId = run?.current_gate?.gate_id ?? clarificationGateId ?? null;
  // A new version of the same Gate can arrive before its permissions are refreshed.
  // Keep the draft mounted but hide the panel and its portals until the full response.
  const retainGate = gateAllowed || (simple && mountedGateId === displayedGateId && !!mountedGateId
    && run?.current_gate?.can_open === true && run.current_gate.event_payload_pending === true);
  const gateOpen = !!displayedGateId && ['waiting_gate', 'human_takeover', 'queued'].includes(run?.status);
  const simplePanel = selection?.gateId === displayedGateId
    && (selection?.panel !== 'code' || canOperate)
    && (!gateOpen || (selection?.panel === 'gate' ? retainGate : gateAllowed)) ? selection?.panel : null;
  // Keep editors alive after first use so switching views preserves local drafts.
  const [editorVisited, setEditorVisited] = useState(false);
  useLayoutEffect(() => {
    if (!canOperate) {
      setEditorVisited(false);
      setSelection(current => current?.panel === 'code' ? null : current);
    } else if ((simple ? simplePanel : centerTab) === 'code') setEditorVisited(true);
  }, [canOperate, centerTab, simple, simplePanel]);
  const setSimplePanel = (panel: 'code' | 'gate' | null) => setSelection(panel && { gateId: displayedGateId, panel });
  const showGate = simple ? gateAllowed && gateOpen && simplePanel === 'gate' : centerTab === 'gate';
  useLayoutEffect(() => {
    setSelection(null);
    setMountedGateId(null);
  }, [displayedGateId, runId, retainGate]);
  useLayoutEffect(() => {
    if (showGate && displayedGateId) setMountedGateId(displayedGateId);
  }, [showGate, displayedGateId]);
  useEffect(() => {
    setGraphFocusRequest(null);
    setSelectedNodeId(null);
    setSelectedNodeExecutionId(null);
    setInfoScope('flow');
    setDetailTabKey('run-info');
    setCenterTab('graph');
    setEditorVisited(false);
  }, [runId]);

  useEffect(() => {
    storeVisiblePanels(HIDDEN_PANELS_STORAGE_KEY, RUN_CONSOLE_PANEL_KEYS, visiblePanels);
  }, [visiblePanels]);

  useEffect(() => {
    // Leaving the canvas cancels its navigation intent; a later remount must
    // not replay an old timeline click after active-node following has resumed.
    if (centerTab !== 'graph') {
      setGraphFocusRequest(null);
    }
  }, [centerTab]);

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
    if (!runId || !gateId || !notificationGateId) {
      return invalidateNotification;
    }
    const gateNotificationKey = `${runId}:${gateId}`;
    if (hasGateBeenNotified(gateNotificationKey)) {
      return invalidateNotification;
    }
    markGateNotified(gateNotificationKey);
    const title = gate.gate_kind === 'ai_clarification' ? t('clarification.opened')
      : gate.gate_kind === 'human_input' ? t('runConsole.gateInputOpened') : t('runConsole.gateApprovalOpened');
    const body = gate.payload?.user_instructions
      ? String(gate.payload.user_instructions).slice(0, 160)
      : t('runConsole.gateNode', { node: gate.node_id || t('common.unknown') });
    if (!simple) message.info({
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
    const gateId = displayedGateId;
    if (gateId && gateId !== prevGateIdRef.current) {
      setCenterTab('gate');
    } else if (!gateId && prevGateIdRef.current) {
      setCenterTab('graph');
    }
    prevGateIdRef.current = gateId ?? null;
  }, [displayedGateId]);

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
    if (!selectedNodeId || (nodesStale && selectedNodeId === run?.current_node_id)) {
      return null;
    }
    return latestNodeExecByNodeId[selectedNodeId] || null;
  }, [latestNodeExecByNodeId, nodes, selectedNodeExecutionId, selectedNodeId, nodesStale, run?.current_node_id]);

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

  const isRunCleared = Boolean(run?.cleared_at);

  const hidePanel = useCallback((panelKey: string) => {
    setVisiblePanels((prev) => prev.filter((key) => key !== panelKey));
  }, []);

  const showPanel = useCallback((panelKey: string) => {
    setVisiblePanels((prev) => (prev.includes(panelKey) ? prev : [...prev, panelKey]));
  }, []);

  const isRunPanelVisible = visiblePanels.includes('run');
  const isTimelinePanelVisible = visiblePanels.includes('timeline');
  const isInfoPanelVisible = visiblePanels.includes('info');
  const hasResizableCenterPanels = isInfoPanelVisible;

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

  const [gateDrafts, setGateDrafts] = useState<Record<string, GateDraft>>({});
  const saveDraft = useCallback((id: string, fields: GateDraftFields) => {
    setGateDrafts(old => updateDraft(old, id, fields));
  }, []);
  const submittedDraft = useCallback((id: string, sent: GateDraftFields, commandId?: string) => {
    setGateDrafts(old => {
      const current = old[id];
      if (!current || !Object.keys(sent).some(key => current.fields[key] === sent[key])) return old;
      return commandId ? updateDraft(old, id, current.fields, { sent, commandId })
        : updateDraft(old, id, withoutSent(current.fields, sent));
    });
  }, []);
  useLayoutEffect(() => { if (!run) setGateDrafts({}); }, [run]);
  const [gateFullscreen, setGateFullscreen] = useState(false);
  useRunAssistant(runId, !!run,
    run?.current_gate?.gate_kind === 'ai_clarification' ? null : notificationGateId ?? null,
    revoke, simple && gateFullscreen);
  if (!run) {
    return <Card loading={loading}>{!loading && <Alert showIcon type="error"
      message={t(denied ? 'simpleRun.denied' : 'runConsole.loadRunFailed')}
      action={!denied && <Button onClick={() => void reload()}>{t('simpleRun.refresh')}</Button>} />}</Card>;
  }

  const runType = resolveRunType(run);
  const workerName = run.worker_id === 'worker_solo' ? t('settingsPage.serverState.workerSolo') : run.worker_id;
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
      tone: displayedGateId ? 'gate' : 'neutral',
      value: run.current_gate
        ? <StatusTag value={run.current_gate.status} />
        : clarificationGateId ? <Text>{t('clarification.queued')}</Text> : <Text type="secondary">—</Text>,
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
    { key: 'worker', label: t('runConsole.workerOwner'), tone: 'neutral', value: <span title={run.worker_id ?? undefined}>{workerName || '—'}</span> },
    { key: 'workspace', label: t('runConsole.workspace'), tone: 'neutral', value: <span className="mono">{run.workspace_root || '—'}</span> },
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

  const gateTab = displayedGateId ? {
    key: 'gate',
    label: (
      <Space size={4}>
        <Badge status="processing" />
        <span>{clarificationGateId ? t('clarification.title') : 'Gate'}</span>
      </Space>
    ),
  } : null;
  const runIsActive = isRunActive(run.status);

  const centerTabs = [
    { key: 'graph', label: t('runConsole.panelGraph') },
    ...(canOperate ? [{ key: 'code', label: t('runConsole.tabCode') }] : []),
    ...(gateTab ? [gateTab] : []),
  ];

  const { actions, primary } = availableRunActions(run, diagnosis, {
    recovering, snapshotBusy: failureSnapshotBusy, canOperate,
  });
  const runActions: MenuProps['items'] = actions.map(action => {
    switch (action.key) {
      case 'retry-publish': return { ...action, icon: <ArrowUpOutlined />, label: t('runConsole.retryPublish') };
      case 'failure-snapshot': return { ...action, icon: <ArrowUpOutlined />, label: run.failure_snapshot_available === null
        ? t('runConsole.failureSnapshotWorkerUnavailable')
        : t('runConsole.failureSnapshotAction') };
      case 'recover-run': return { ...action, label: t('runConsole.recoverRun') };
      case 'retry-node': return { ...action, icon: <ReloadOutlined />, label: t('runConsole.retryNode') };
      case 'repeat-run': return { ...action, onClick: followMenuLinkOnEnter, icon: <ReloadOutlined />,
        label: <Link className="hg-menu-link" to={`/run-launch?retryRunId=${runId}`} data-testid="repeat-run">{t('runConsole.repeatRun')}</Link> };
      case 'stop': return { ...action, danger: true, icon: <MinusCircleOutlined />, label: t('runConsole.stop') };
    }
  });
  const performAction = (key: string) => {
    if (!actions.some(action => action.key === key && !action.disabled)) return;
    if (key === 'retry-publish') {
      void retryPublishAction();
    } else if (key === 'failure-snapshot') {
      saveFailureSnapshotAction(run.repositories ?? []);
    } else if (key === 'recover-run') {
      void recoverRunAction();
    } else if (key === 'retry-node') {
      retryNodeAction();
    } else if (key === 'stop') {
      void cancelRunAction();
    }
  };

  const onRunAction: MenuProps['onClick'] = ({ key }) => performAction(key);
  const showCode = simple ? simplePanel === 'code' && !isRunCleared : centerTab === 'code';
  const mountGate = retainGate && (showGate || (mountedGateId && mountedGateId === displayedGateId));
  const openCode = canOperate ? () => {
    if (simple) setSimplePanel('code');
    else setCenterTab('code');
  } : undefined;

  return (
    <div className="flow-debugger-page run-console-debug-page">
      <HeaderBreadcrumbChipsPortal>
        <StatusTag value={run.status} data-testid="run-status" data-simple-run={simple || undefined} />
        {isRunCleared && (
          <Tooltip title={`${t('runConsole.clearedRunHint')}${run.cleared_at ? ` (${formatDate(run.cleared_at)})` : ''}`}>
            <Tag data-testid="run-cleared-tag">{t('runConsole.clearedRunBadge')}</Tag>
          </Tooltip>
        )}
      </HeaderBreadcrumbChipsPortal>
      <HeaderActionsPortal>
        <div className="page-header page-header-controls run-mode-controls">
          <Space wrap>
            {runActions != null && runActions.length > 0 && (
              <Dropdown trigger={['click']} menu={{ items: runActions, onClick: onRunAction }}>
                <Button type="primary" aria-label={t('runConsole.actionsForRun')} title={t('runConsole.actionsForRun')} icon={<HolderOutlined aria-hidden="true" />}>
                  <span className="run-mode-action-label">{t('runConsole.actions')} <DownOutlined /></span>
                </Button>
              </Dropdown>
            )}
          </Space>
        </div>
      </HeaderActionsPortal>

      {Object.entries(gateDrafts).map(([id, draft]) => id !== displayedGateId && (
        <ClosedGateDraft key={id} runId={runId} gateId={id} draft={draft} save={saveDraft} />
      ))}
      {(simple || visited) && <SimpleRun canOperate={canOperate} onFullscreenChange={setGateFullscreen} active={simple} run={run} nodes={nodes} project={projectName} onDenied={onReadError}
        diagnosis={diagnosis} nodesStale={nodesStale} staleSince={staleSince} gate={gateOpen} gateAllowed={gateAllowed} attach={attach} code={simplePanel === 'code' && !isRunCleared}
        gateVisible={gateOpen && simplePanel === 'gate'} toggleGate={() => setSimplePanel(showGate ? null : 'gate')}
        toggleCode={() => setSimplePanel(showCode ? null : 'code')} primary={primary} editorAvailable={editorVisited && !isRunCleared} onAction={performAction} />}
      {createPortal(<>
      {canOperate && (editorVisited || showCode) && (
        <div
          style={{
            height: '100%',
            display: showCode ? 'flex' : 'none',
            flexDirection: 'column',
            overflow: 'hidden',
          }}
        >
          <RunCodeEditor
            runId={runId}
            runStatus={run.status}
            runConsole={{ active: showCode, gateId: notificationGateId }}
            takeoverMode={canOperate && !isRunCleared && !run.current_gate?.event_payload_pending
              ? run.current_gate?.payload?.takeover_mode : null}
          />
        </div>
      )}
      {showGate && run.current_gate && isRunCleared && !clarificationGateId && (
        <Alert type="warning" showIcon message={t('runConsole.clearedRunHint')} />
      )}
      {mountGate && clarificationGateId && (
        <div className="run-console-clarification" hidden={!showGate}>
          <GateClarificationPanel
            runId={runId}
            gateId={clarificationGateId}
            active={showGate}
            onDraftChange={(id, text) => saveDraft(id, text ? { clarification: text } : {})}
            onAnswered={() => { void reload({ silent: true }); }}
          />
        </div>
      )}
      {mountGate && run.current_gate && !isRunCleared && !clarificationGateId && (
        <div
          key={run.current_gate.gate_id}
          style={{
            height: '100%',
            display: showGate ? 'flex' : 'none',
            flexDirection: 'column',
            overflow: 'hidden',
          }}
        >
          <PermissionVisibilityContext.Provider value={pageVisible && gateAllowed}>
            <HumanGatePanel
              runId={runId}
              gateId={run.current_gate.gate_id}
              active={showGate}
              preferMarkdownPreview={simple}
              onResolved={() => {
                void reload({ silent: true });
                setCenterTab('graph');
              }}
              onDraftChange={saveDraft}
              onDraftSubmitted={submittedDraft}
              onOpenCodeTab={openCode}
              onTakeoverStarted={({ mode }) => {
                if (mode === 'local') {
                  openCode?.();
                }
              }}
              compact
            />
          </PermissionVisibilityContext.Provider>
        </div>
      )}
      </>, workbench, runId)}
      {!simple && staleSince != null && <Alert type="warning" message={t('simpleRun.stale', { time: new Date(staleSince).toLocaleTimeString() })} />}
      {!simple && diagnosis?.unavailable && <Alert type="warning" message={t('simpleRun.unavailable')}
        action={<Button onClick={diagnosis.refresh}>{t('simpleRun.refresh')}</Button>} />}
      {(!simple || classicVisited) && <div className="flow-debugger-body run-console-debug-body" style={simple ? { display: 'none' } : undefined}>
        <CollapsiblePanel
          testId={TESTIDS.run.panel('left')} side="left" label={t('runConsole.panelRun')} collapsed={!isRunPanelVisible}
          onExpand={() => showPanel('run')}
          className="flow-debugger-left-column run-console-debug-left-column"
        >
          <Card className="flow-debugger-side-card run-console-debug-run-card">
            <div className="flow-debugger-panel-head">
              <Text strong style={{ fontSize: 12 }}>{t('runConsole.panelRun')}</Text>
              <Button
                className="flow-debugger-hide-btn"
                type="text"
                size="small"
                icon={<LeftOutlined />}
                onClick={() => hidePanel('run')}
                title={t('runConsole.collapse')}
                aria-label={t('runConsole.ariaCollapsePanel', { panel: t('runConsole.panelRun') })}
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
        </CollapsiblePanel>

        <div
          ref={centerColumnRef}
          className={`flow-debugger-center-column${hasResizableCenterPanels ? ' flow-debugger-center-column--resizable' : ''}`}
          style={centerColumnStyle as React.CSSProperties}
        >
          <CenterCardShell
            panelRef={graphPanelRef}
            title={t('runConsole.panelExecutionConsole')}
            isFullscreen={isGraphFullscreen}
            onToggleFullscreen={toggleGraphFullscreen}
            fullscreenTitle={t('runConsole.fullscreen')}
            exitFullscreenTitle={t('runConsole.exitFullscreen')}
            fullscreenAria={t('runConsole.ariaFullscreen', { panel: t('runConsole.panelGraph') })}
            exitFullscreenAria={t('runConsole.ariaExitFullscreen', { panel: t('runConsole.panelGraph') })}
            tabs={centerTabs}
            activeTab={centerTab}
            onTabChange={setCenterTab}
            tabTestId={(key) => TESTIDS.run.centerTab(key)}
          >
            <div style={{ flex: 1, minHeight: 0 }}>
                {!simple && centerTab === 'graph' && (
                  run.flow_snapshot ? (
                    <LiveGraph
                      key={runId}
                      flowSnapshot={run.flow_snapshot}
                      runStatus={run.status}
                      graphIdentity={runId}
                      nodeExecutions={nodes}
                      activeNodeId={run.current_node_id}
                      selectedNodeId={selectedNodeId}
                      focusRequest={graphFocusRequest?.runId === runId ? graphFocusRequest : null}
                      isActive={runIsActive}
                      onNodeClick={handleNodeClick}
                      initialDirection="TB"
                    />
                  ) : (
                    <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'center', height: '100%' }}>
                      <Text type="secondary">{t('runConsole.flowSnapshotUnavailable')}</Text>
                    </div>
                  )
                )}
                {!simple && <div ref={attach} style={{ height: centerTab === 'graph' ? 0 : '100%' }} />}
              </div>
          </CenterCardShell>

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

          <CollapsiblePanel
            testId={TESTIDS.run.panel('bottom')} side="bottom" railLabel={t('runConsole.infoShort')} label={t('runConsole.information')} collapsed={!isInfoPanelVisible}
            onExpand={() => showPanel('info')} expandedRef={infoPanelRef}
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
                      icon={<DownOutlined />}
                      onClick={() => hidePanel('info')}
                      disabled={isInfoFullscreen}
                      title={t('runConsole.collapse')}
                      aria-label={t('runConsole.ariaCollapsePanel', { panel: t('runConsole.information') })}
                    />
                  </Space>
                </div>
              )}
            >
              <NodeDetailPanel
                canOperate={canOperate}
                onReadError={onReadError}
                nodeModel={infoScope === 'node' ? selectedNodeModel : null}
                nodeExecution={infoScope === 'node' ? selectedNodeExecution : null}
                runId={runId}
                run={run}
                nodeExecutions={nodes}
                activeTabKey={detailTabKey}
                panelVisible={!simple && isInfoPanelVisible}
                canRecover={actions.some(action => action.key === 'recover-run' && !action.disabled)}
                canRetryPublish={actions.some(action => action.key === 'retry-publish')}
                onTabChange={setDetailTabKey}
                onRunUpdated={handleRunUpdated}
              />
            </Card>
          </CollapsiblePanel>
        </div>

        <CollapsiblePanel
          testId={TESTIDS.run.panel('right')} side="right" railLabel={t('runConsole.timelineShort')} label={t('runConsole.executionTimeline')} collapsed={!isTimelinePanelVisible}
          onExpand={() => showPanel('timeline')}
          className="flow-debugger-right-column run-console-debug-right-column"
        >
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
                    icon={<RightOutlined />}
                    onClick={() => hidePanel('timeline')}
                    title={t('runConsole.collapse')}
                    aria-label={t('runConsole.ariaCollapsePanel', { panel: t('runConsole.executionTimeline') })}
                  />
                </Space>
              </div>
            )}
          >
            <div className={`run-console-debug-timeline-body${nodes.length === 0 ? ' is-empty' : ''}`}>
              {nodes.length === 0 ? (
                <ExecutionTimelineEmptyState runStatus={run.status} />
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
        </CollapsiblePanel>
      </div>}
    </div>
  );
}

export default RunDetailView;
