import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import {
  Badge, Button, Card, Dropdown, Modal, Space, Switch, Tag, Typography,
} from 'antd';
import { message } from '../../ui/notifications.js';
import {
  CompressOutlined, DownOutlined, ExpandOutlined, EyeInvisibleOutlined, EyeOutlined, MinusCircleOutlined, ReloadOutlined, } from "@ant-design/icons";
import HeaderActionsPortal from "../HeaderActionsPortal.jsx";
import HeaderBreadcrumbChipsPortal from "../HeaderBreadcrumbChipsPortal.jsx";
import StatusTag, { formatStatusLabel } from "../StatusTag.jsx";
import HumanGatePanel from "./HumanGatePanel.jsx";
import RunCodeEditor from "./RunCodeEditor.jsx";
import LiveGraph from "./LiveGraph.jsx";
import NodeDetailPanel from "./NodeDetailPanel.jsx";
import NodeExecDuration from "./NodeExecDuration.jsx";
import TokenUsageSummary from "./TokenUsageSummary.jsx";
import { apiRequest } from "../../api/request.js";
import { shouldShowRunConsoleGate } from "../../utils/runConsoleGatePolicy.js";
import {
  INFO_PANEL_DEFAULT_HEIGHT_RATIO, INFO_PANEL_MIN_HEIGHT_PX, GRAPH_PANEL_MIN_HEIGHT_PX,
  PANEL_RESIZER_HEIGHT_PX, readStoredInfoPanelHeight, storeInfoPanelHeight,
} from "../../utils/infoPanelHeight.js";
import {
  ACTIVE_RUN_STATUSES, resolveRunType,
  resolveRunProjectName, resolveWorkflowConfigAgent, nodeTimelineColor, isSamePollPayload,
} from "../../utils/runConsoleFormat.js";
import { hasGateBeenNotified, markGateNotified } from "../../utils/notifiedGates.js";
import { writeLastRunId } from "../../utils/lastRunStorage.js";
import { useFullscreen } from "../../hooks/useFullscreen.js";

const { Text } = Typography;

const RUN_CONSOLE_VIEW_PANELS = [
  { key: "run", label: "Run" },
  { key: "graph", label: "Graph" },
  { key: "timeline", label: "Execution Timeline" },
  { key: "info", label: "Information" },
];
const INFO_PANEL_HEIGHT_STORAGE_KEY = "runConsole.infoPanelHeightPx";

function formatMcpWarning(warning) {
  const node = warning?.node_id ? `node ${warning.node_id}` : 'flow';
  const ref = warning?.mcp_ref ? ` · ${warning.mcp_ref}` : '';
  const code = warning?.code || 'MCP_WARNING';
  const text = warning?.message || code;
  return { code, text: `${node}${ref}: ${text}` };
}

export default function RunDetailView({ runId }) {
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
  const [infoPanelHeightPx, setInfoPanelHeightPx] = useState(() => readStoredInfoPanelHeight(INFO_PANEL_HEIGHT_STORAGE_KEY));
  const [isInfoPanelResizing, setIsInfoPanelResizing] = useState(false);
  const notificationPermissionRequestedRef = useRef(false);
  const centerColumnRef = useRef(null);
  const graphPanelRef = useRef(null);
  const infoPanelRef = useRef(null);
  const timelinePanelRef = useRef(null);
  const [isGraphFullscreen, toggleGraphFullscreen] = useFullscreen(graphPanelRef);
  const [isInfoFullscreen, toggleInfoFullscreen] = useFullscreen(infoPanelRef);
  const [isTimelineFullscreen, toggleTimelineFullscreen] = useFullscreen(timelinePanelRef);

  const projectNames = useMemo(() => new Map(
    projects.map((project) => [project.id, project.name])
  ), [projects]);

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
    // На фоновом (silent) поллинге не трогаем loading — флаг нужен только для
    // первичного скелетона <Card loading>. Иначе каждые 2с было бы 2 ре-рендера.
    if (!silent) {
      setLoading(true);
    }
    try {
      const settingsRequest = includeRuntimeSettings
        ? apiRequest('/settings/runtime')
        : Promise.resolve(null);
      const [runResult, nodeResult, settingsResult, auditResult] = await Promise.allSettled([
        apiRequest(`/runs/${runId}`),
        apiRequest(`/runs/${runId}/nodes`),
        settingsRequest,
        apiRequest(`/runs/${runId}/audit/count`),
      ]);

      const errors = [];
      if (runResult.status === 'fulfilled') {
        // Сохраняем прежнюю ссылку, если payload не изменился — React тогда
        // не ре-рендерит дерево (LiveGraph/NodeDetailPanel мемоизированы).
        setRun((prev) => (isSamePollPayload(prev, runResult.value) ? prev : runResult.value));
      } else {
        errors.push(runResult.reason);
      }

      if (nodeResult.status === 'fulfilled') {
        const nextNodes = nodeResult.value || [];
        setNodes((prev) => (isSamePollPayload(prev, nextNodes) ? prev : nextNodes));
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
        // Примитив — React сам отсекает ре-рендер при равном значении.
        setAuditEventsCount(Number(auditResult.value?.count) || 0);
      } else {
        errors.push(auditResult.reason);
      }

      const expectedFailures = includeRuntimeSettings ? 4 : 3;
      if (!silent && errors.length === expectedFailures) {
        message.errorFrom(errors[0], 'Failed to load run');
      }
    } finally {
      if (!silent) {
        setLoading(false);
      }
    }
  };

  // Стабильная ссылка на актуальный load для мемоизированных колбэков ниже —
  // чтобы handleRunUpdated не пересоздавался каждый рендер и не ломал memo.
  const loadRef = useRef(load);
  loadRef.current = load;

  // Стабильные колбэки тяжёлых детей (LiveGraph/NodeDetailPanel обёрнуты в memo):
  // без этого новая ссылка на каждый рендер сводила бы memo на нет.
  const handleNodeClick = useCallback((node) => {
    setSelectedNodeId(node?.id || null);
    setSelectedNodeExecutionId(null);
    setInfoScope('node');
    setDetailTabKey('info');
  }, []);

  const handleRunUpdated = useCallback(async () => {
    await loadRef.current({ silent: true });
  }, []);

  useEffect(() => {
    writeLastRunId(runId);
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

    const loadProjects = async () => {
      try {
        const projectsData = await apiRequest('/projects');
        if (!cancelled) {
          setProjects(projectsData || []);
        }
      } catch (_) {
        if (!cancelled) {
          setProjects([]);
        }
      }
    };

    loadProjects();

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

  // Авто-выбор активной ноды: при реальной смене run.current_node_id выделяем
  // её в инфо-панели. Ручной выбор пользователем другой ноды (пока активная
  // нода не меняется) не перетирается — сравниваем с прошлым значением через реф.
  const prevActiveNodeIdRef = useRef(null);
  useEffect(() => {
    const activeNodeId = run?.current_node_id || null;
    if (activeNodeId && activeNodeId !== prevActiveNodeIdRef.current) {
      setSelectedNodeId(activeNodeId);
      setSelectedNodeExecutionId(null);
      // Намеренно переводим инфо-панель в scope 'node' при смене активной ноды —
      // «всегда показываем активную ноду». Это перебивает ручной выбор scope 'flow'
      // именно при смене активной ноды (в пределах одной активной ноды выбор сохраняется).
      setInfoScope('node');
    }
    prevActiveNodeIdRef.current = activeNodeId;
  }, [run?.current_node_id]);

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

  const cancelRun = async () => {
    try {
      await apiRequest(`/runs/${runId}/cancel`, { method: 'POST' });
      await load();
    } catch (err) {
      message.errorFrom(err, 'Failed to cancel run');
    }
  };

  const retryPublish = async () => {
    try {
      await apiRequest(`/runs/${runId}/publish/retry`, { method: 'POST' });
      message.success('Publish retry requested');
      await load();
    } catch (err) {
      message.errorFrom(err, 'Failed to retry publish');
    }
  };

  const recoverRun = async () => {
    try {
      setRecovering(true);
      await apiRequest(`/runs/${runId}/recover`, { method: 'POST' });
      message.success('Run recovery requested');
      await load();
    } catch (err) {
      message.errorFrom(err, 'Failed to recover run');
    } finally {
      setRecovering(false);
    }
  };

  const RETRYABLE_NODE_ERROR_CODES = [
    'NODE_VALIDATION_FAILED',
    'AGENT_EXECUTION_FAILED',
    'AGENT_SESSION_RESUME_FAILED',
    'ACP_REQUEST_FAILED',
    'NODE_SUMMARY_VALIDATION_FAILED',
    'MAX_LOOP_COUNT_EXCEEDED',
    'COMMAND_EXECUTION_FAILED',
  ];

  const latestRetryableFailedNode = nodes
    .filter((n) => n.status === 'failed'
      && RETRYABLE_NODE_ERROR_CODES.includes(n.error_code))
    .sort((a, b) => b.attempt_no - a.attempt_no)[0] || null;

  const canRetryNode = run != null
    && run.status === 'failed'
    && RETRYABLE_NODE_ERROR_CODES.includes(run.error_code)
    && latestRetryableFailedNode !== null;

  const retryNode = () => {
    Modal.confirm({
      title: 'Retry failed node from checkpoint?',
      content: 'Runtime will reset workspace to the node pre-attempt checkpoint and start a new attempt on the same failed node.',
      okText: 'Retry',
      cancelText: 'Cancel',
      onOk: async () => {
        try {
          await apiRequest(`/runs/${runId}/retry`, { method: 'POST' });
          message.success('Retry requested');
          await load();
        } catch (err) {
          message.errorFrom(err, 'Failed to retry');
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
    storeInfoPanelHeight(INFO_PANEL_HEIGHT_STORAGE_KEY, infoPanelHeightPx);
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
  const projectName = resolveRunProjectName(run, projectNames.get(run.project_id));
  const mcpWarnings = Array.isArray(run.mcp_warnings) ? run.mcp_warnings.map(formatMcpWarning) : [];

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
      key: 'team',
      label: 'Team',
      tone: run.team_name ? 'neutral' : 'neutral',
      value: run.team_name
        ? <span className="mono">{run.team_name}</span>
        : <Text type="secondary">—</Text>,
    },
    { key: 'section-context', section: 'Context' },
    { key: 'workflow', label: 'Workflow', tone: 'neutral', value: <span className="mono">{run.flow_canonical_name || '—'}</span> },
    { key: 'project', label: 'Project', tone: 'neutral', value: <span className="mono">{projectName}</span> },
    { key: 'workspace', label: 'Workspace', tone: 'neutral', value: <span className="mono">{workspaceRoot}</span> },
    { key: 'workflow-config-agent', label: 'Workflow Config Agent', tone: 'neutral', value: <span className="mono">{workflowConfigAgent}</span> },
    { key: 'token-usage', label: 'Token Usage', tone: 'metric', value: <TokenUsageSummary tokenUsage={run.token_usage} /> },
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
    { key: 'code', label: 'Code' },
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
        <StatusTag value={run.status} data-testid="run-status" />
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
            {canRetryNode && (
              <Button type="primary" onClick={retryNode} icon={<ReloadOutlined />}>
                Retry node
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
                {mcpWarnings.length > 0 && (
                  <div style={{ padding: '8px 10px', border: '1px solid #faad14', borderRadius: 6, background: 'color-mix(in oklab, #faad14 12%, transparent)', marginBottom: 10 }}>
                    <div style={{ display: 'flex', alignItems: 'center', gap: 6, marginBottom: 6 }}>
                      <Tag color="warning" style={{ margin: 0 }}>MCP</Tag>
                      <Text strong style={{ fontSize: 12 }}>Warnings</Text>
                    </div>
                    <Space direction="vertical" size={4} style={{ width: '100%' }}>
                      {mcpWarnings.map((warning, index) => (
                        <Text key={`${warning.code}-${index}`} style={{ fontSize: 12 }}>
                          <span className="mono">{warning.code}</span> {warning.text}
                        </Text>
                      ))}
                    </Space>
                  </div>
                )}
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
                        onClick={toggleGraphFullscreen}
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
                          onNodeClick={handleNodeClick}
                        />
                      ) : (
                        <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'center', height: '100%' }}>
                          <Text type="secondary">Flow snapshot is unavailable for this run</Text>
                        </div>
                      )
                    )}
                    {centerTab === 'code' && (
                      <div style={{ height: '100%', display: 'flex', flexDirection: 'column', overflow: 'hidden' }}>
                        <RunCodeEditor
                          runId={runId}
                          runStatus={run.status}
                          takeoverMode={run.current_gate?.payload?.takeover_mode || null}
                        />
                      </div>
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
                          onOpenCodeTab={() => setCenterTab('code')}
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
                          onClick={toggleInfoFullscreen}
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
                  <Text strong style={{ fontSize: 12 }}>Execution Timeline</Text>
                  <Space size={4}>
                    <Button
                      className="flow-debugger-hide-btn"
                      type="text"
                      size="small"
                      icon={isTimelineFullscreen ? <CompressOutlined /> : <ExpandOutlined />}
                      onClick={toggleTimelineFullscreen}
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
