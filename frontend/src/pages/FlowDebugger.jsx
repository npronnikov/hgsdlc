import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import {
  Alert, Badge, Button, Card, Col, Dropdown, Form, Input, List, Modal, Row, Select, Space, Spin, Switch, Tag, Typography, message,
} from 'antd';
import {
  CompressOutlined,
  DownOutlined,
  EyeInvisibleOutlined,
  EyeOutlined,
  ExpandOutlined,
  PlayCircleOutlined,
  ReloadOutlined,
  StopOutlined,
} from '@ant-design/icons';
import { useSearchParams } from 'react-router-dom';
import Editor from '@monaco-editor/react';
import { v4 as uuidv4 } from 'uuid';
import { parse as parseYaml } from 'yaml';
import HeaderActionsPortal from '../components/HeaderActionsPortal.jsx';
import HeaderBreadcrumbChipsPortal from '../components/HeaderBreadcrumbChipsPortal.jsx';
import LiveGraph from '../components/run/LiveGraph.jsx';
import NodeDetailPanel from '../components/run/NodeDetailPanel.jsx';
import HumanGatePanel from '../components/run/HumanGatePanel.jsx';
import { useRunPolling } from '../hooks/useRunPolling.js';
import { apiRequest } from '../api/request.js';
import { useThemeMode } from '../theme/ThemeContext.jsx';
import { configureMonacoThemes, getMonacoThemeName } from '../utils/monacoTheme.js';
import {
  DEFAULT_VERSION,
  parseMajorMinor,
  getLatestVersion,
  getMaxPublishedMajor,
  getMaxPublishedMinorForMajor,
  getDraftForMajor,
} from '../utils/flowVersionUtils.js';
import { buildEnvObject, collectRequiredEnvVarsFromNodes } from '../utils/envVariables.js';

const { Text } = Typography;
const ACTIVE_RUN_STATUSES = ['created', 'running', 'waiting_gate', 'human_takeover', 'waiting_publish', 'publish_failed'];
const DEBUG_VIEW_PANELS = [
  { key: 'versions', label: 'Versions' },
  { key: 'runs', label: 'Runs' },
  { key: 'graph', label: 'Graph' },
  { key: 'timeline', label: 'Execution Timeline' },
  { key: 'info', label: 'Information' },
];
const NODE_EXEC_STATUS_COLORS = {
  succeeded: 'success',
  failed: 'error',
  running: 'processing',
  created: 'default',
  skipped: 'default',
};
const FLOW_DEBUGGER_INFO_PANEL_HEIGHT_STORAGE_KEY = 'flowDebugger.infoPanelHeightPx';
const INFO_PANEL_DEFAULT_HEIGHT_RATIO = 0.34;
const INFO_PANEL_MIN_HEIGHT_PX = 220;
const GRAPH_PANEL_MIN_HEIGHT_PX = 260;
const PANEL_RESIZER_HEIGHT_PX = 10;

function readStoredInfoPanelHeight() {
  if (typeof window === 'undefined' || !window.localStorage) {
    return null;
  }
  try {
    const raw = window.localStorage.getItem(FLOW_DEBUGGER_INFO_PANEL_HEIGHT_STORAGE_KEY);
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
    window.localStorage.setItem(FLOW_DEBUGGER_INFO_PANEL_HEIGHT_STORAGE_KEY, String(Math.round(height)));
  } catch (_) {
    // ignore localStorage errors
  }
}

function runStatusColor(status) {
  if (status === 'completed') return 'success';
  if (status === 'failed' || status === 'crashed') return 'error';
  if (['running', 'created'].includes(status)) return 'processing';
  if (['waiting_gate', 'human_takeover', 'waiting_publish'].includes(status)) return 'warning';
  if (status === 'cancelled') return 'default';
  return 'default';
}

function timeAgo(isoString) {
  if (!isoString) return '';
  const diff = Date.now() - new Date(isoString).getTime();
  const s = Math.floor(diff / 1000);
  if (s < 60) return `${s}s ago`;
  const m = Math.floor(s / 60);
  if (m < 60) return `${m}m ago`;
  const h = Math.floor(m / 60);
  return `${h}h ago`;
}

function timeElapsed(isoStart, nowMs) {
  if (!isoStart) return '';
  const s = Math.max(0, Math.floor((nowMs - new Date(isoStart).getTime()) / 1000));
  if (s < 60) return `${s}s`;
  const m = Math.floor(s / 60);
  return `${m}m ${s % 60}s`;
}

function isDraftVersion(version) {
  return version?.status === 'DRAFT' || version?.status === 'draft';
}

// Isolated 1s ticker for a single run-list row. Keeps the per-second re-render
// scoped to the tiny label instead of re-rendering the whole FlowDebugger
// (which drags in LiveGraph/ReactFlow and the Monaco-heavy info panel).
function RunListElapsed({ createdAt, active }) {
  const [now, setNow] = useState(() => Date.now());
  useEffect(() => {
    if (!active) {
      return undefined;
    }
    const id = setInterval(() => setNow(Date.now()), 1000);
    return () => clearInterval(id);
  }, [active]);
  return <>{active ? `running ${timeElapsed(createdAt, now)}` : timeAgo(createdAt)}</>;
}

function DraftYamlEditor({
  baseFlowId,
  draftVersion,
  monacoTheme,
  onSaved,
  onDirtyChange,
}) {
  const [flowData, setFlowData] = useState(null);
  const [yaml, setYaml] = useState('');
  const [savedYaml, setSavedYaml] = useState('');
  const [saving, setSaving] = useState(false);
  const [loading, setLoading] = useState(true);

  useEffect(() => {
    if (!baseFlowId || !draftVersion) {
      setLoading(false);
      setFlowData(null);
      setYaml('');
      setSavedYaml('');
      onDirtyChange?.(false);
      return;
    }
    setLoading(true);
    apiRequest(`/flows/${baseFlowId}/versions/${draftVersion.version}`)
      .then((data) => {
        const nextYaml = data.flow_yaml || '';
        setFlowData(data);
        setYaml(nextYaml);
        setSavedYaml(nextYaml);
        onDirtyChange?.(false);
      })
      .catch((err) => message.error(err.message || 'Failed to load draft'))
      .finally(() => setLoading(false));
  }, [baseFlowId, draftVersion?.version, onDirtyChange]);

  useEffect(() => {
    onDirtyChange?.(yaml !== savedYaml);
  }, [onDirtyChange, savedYaml, yaml]);

  useEffect(() => () => {
    onDirtyChange?.(false);
  }, [onDirtyChange]);

  const save = async () => {
    if (!flowData) return;
    setSaving(true);
    try {
      await apiRequest(`/flows/${baseFlowId}/save`, {
        method: 'POST',
        headers: { 'Idempotency-Key': uuidv4() },
        body: JSON.stringify({
          flow_id: flowData.flow_id,
          flow_yaml: yaml,
          coding_agent: flowData.coding_agent,
          platform_code: flowData.platform_code,
          scope: flowData.scope,
          flow_kind: flowData.flow_kind,
          lifecycle_status: flowData.lifecycle_status,
          resource_version: flowData.resource_version,
          publish: false,
        }),
      });
      setSavedYaml(yaml);
      onDirtyChange?.(false);
      message.success('Draft saved');
      onSaved?.();
    } catch (err) {
      message.error(err.message || 'Failed to save draft');
    } finally {
      setSaving(false);
    }
  };

  if (!draftVersion) {
    return (
      <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'center', height: '100%' }}>
        <Text type="secondary">No draft version — create a new version in Flow Editor first</Text>
      </div>
    );
  }

  if (loading) {
    return (
      <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'center', height: '100%' }}>
        <Spin />
      </div>
    );
  }

  return (
    <div style={{ height: '100%', display: 'flex', flexDirection: 'column' }}>
      <div style={{ padding: '6px 12px', borderBottom: '1px solid var(--border)', background: 'var(--surface)', display: 'flex', justifyContent: 'flex-end', flexShrink: 0 }}>
        <Button type="primary" size="small" onClick={save} loading={saving} disabled={!flowData}>
          Save draft
        </Button>
      </div>
      <div style={{ flex: 1, minHeight: 0 }}>
        <Editor
          height="100%"
          language="yaml"
          value={yaml}
          onChange={(v) => setYaml(v || '')}
          onMount={(_, monaco) => {
            if (monaco) {
              configureMonacoThemes(monaco);
              monaco.editor.setTheme(monacoTheme);
            }
          }}
          options={{ minimap: { enabled: false }, wordWrap: 'on', scrollBeyondLastLine: false }}
          theme={monacoTheme}
        />
      </div>
    </div>
  );
}

function ExecutionTimeline({ nodeExecutions, onSelectExec }) {
  if (!nodeExecutions || nodeExecutions.length === 0) {
    return <Text type="secondary" style={{ fontSize: 12 }}>No executions yet</Text>;
  }

  const statusColor = {
    succeeded: '#52c41a',
    failed: '#ff4d4f',
    running: '#1677ff',
    created: '#d9d9d9',
  };

  return (
    <div style={{ display: 'flex', flexDirection: 'column', gap: 4 }}>
      {[...nodeExecutions].reverse().map((exec) => (
        <div
          key={exec.node_execution_id}
          style={{
            display: 'flex',
            alignItems: 'center',
            gap: 8,
            padding: '4px 8px',
            borderRadius: 4,
            background: 'var(--surface-2)',
            cursor: 'pointer',
            border: '1px solid var(--border)',
          }}
          onClick={() => onSelectExec(exec)}
        >
          <div style={{ width: 8, height: 8, borderRadius: '50%', background: statusColor[exec.status] || '#d9d9d9', flexShrink: 0 }} />
          <Text style={{ fontSize: 12, flex: 1 }} ellipsis>{exec.node_id}</Text>
          <Tag style={{ margin: 0, fontSize: 10 }}>{exec.node_kind}</Tag>
          <Text type="secondary" style={{ fontSize: 11 }}>#{exec.attempt_no}</Text>
        </div>
      ))}
    </div>
  );
}

export default function FlowDebugger() {
  const { isDark } = useThemeMode();
  const monacoTheme = getMonacoThemeName(isDark);
  const [searchParams] = useSearchParams();
  const flowParam = searchParams.get('flowId');
  const preferredRunId = searchParams.get('runId');
  const baseFlowId = flowParam?.split('@')[0];
  const flowIdIsCanonical = flowParam?.includes('@');

  const [flow, setFlow] = useState(null);
  const [versions, setVersions] = useState([]);
  const [debugRuns, setDebugRuns] = useState([]);
  const [selectedRunId, setSelectedRunId] = useState(null);
  const [projects, setProjects] = useState([]);
  const [selectedProjectId, setSelectedProjectId] = useState(null);
  const [debugCanonicalName, setDebugCanonicalName] = useState(null);
  const [loading, setLoading] = useState(true);
  const [loadError, setLoadError] = useState(null);
  const [starting, setStarting] = useState(false);
  const [stopping, setStopping] = useState(false);
  const [recovering, setRecovering] = useState(false);
  const [publishing, setPublishing] = useState(false);
  const [applyingVersion, setApplyingVersion] = useState(null);
  const [runDraftModalOpen, setRunDraftModalOpen] = useState(false);
  const [runDraftRequiredEnvVars, setRunDraftRequiredEnvVars] = useState([]);
  const [publishModeOptions, setPublishModeOptions] = useState([
    { value: 'local', label: 'Local (commit only)' },
    { value: 'branch', label: 'Branch (push branch)' },
  ]);
  const [selectedNodeId, setSelectedNodeId] = useState(null);
  const [selectedNodeExecutionId, setSelectedNodeExecutionId] = useState(null);
  const [infoScope, setInfoScope] = useState('flow');
  const [isDraftDirty, setIsDraftDirty] = useState(false);
  const [centerTab, setCenterTab] = useState('graph');
  const [visiblePanels, setVisiblePanels] = useState(['versions', 'runs', 'graph', 'timeline', 'info']);
  const [isGraphFullscreen, setIsGraphFullscreen] = useState(false);
  const [isInfoFullscreen, setIsInfoFullscreen] = useState(false);
  const [infoPanelHeightPx, setInfoPanelHeightPx] = useState(() => readStoredInfoPanelHeight());
  const [isInfoPanelResizing, setIsInfoPanelResizing] = useState(false);
  const [runDraftForm] = Form.useForm();
  const runDraftPublishMode = Form.useWatch('publish_mode', runDraftForm);
  const centerColumnRef = useRef(null);
  const graphPanelRef = useRef(null);
  const infoPanelRef = useRef(null);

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

  const { run, nodeExecutions, isActive, refresh } = useRunPolling(selectedRunId);
  const debugRunsWithLiveStatus = useMemo(() => {
    if (!run?.run_id) {
      return debugRuns;
    }
    return debugRuns.map((item) => (
      item.run_id === run.run_id
        ? {
          ...item,
          status: run.status || item.status,
          started_at: run.started_at || item.started_at,
          finished_at: run.finished_at || item.finished_at,
        }
        : item
    ));
  }, [debugRuns, run]);

  const loadFlow = useCallback(async () => {
    if (!baseFlowId) {
      setLoading(false);
      setLoadError('flowId query parameter is required');
      return;
    }
    setLoadError(null);
    setLoading(true);
    try {
      const [flowData, versionsData, projectsData, publishModesData] = await Promise.all([
        apiRequest(`/flows/${baseFlowId}`),
        apiRequest(`/flows/${baseFlowId}/versions`),
        apiRequest('/projects'),
        apiRequest('/settings/publish-modes?context=debug'),
      ]);
      const availableModes = Array.isArray(publishModesData?.options)
        ? publishModesData.options.filter((item) => item?.value && item?.label)
        : [];
      setPublishModeOptions(availableModes.length > 0 ? availableModes : [
        { value: 'local', label: 'Local (commit only)' },
        { value: 'branch', label: 'Branch (push branch)' },
      ]);
      const nextVersions = versionsData || [];
      const draftVersion = nextVersions.find(isDraftVersion);
      const resolvedCanonicalName = draftVersion?.canonical_name
        || (flowIdIsCanonical ? flowParam : flowData?.canonical_name || null);
      const runsData = resolvedCanonicalName
        ? await apiRequest(`/runs/debug?canonicalName=${encodeURIComponent(resolvedCanonicalName)}&limit=50`)
        : [];

      setFlow(flowData);
      setVersions(nextVersions);
      setDebugRuns(runsData || []);
      setProjects(projectsData || []);
      setDebugCanonicalName(resolvedCanonicalName);
      setSelectedProjectId((prev) => {
        if (!prev) return null;
        return (projectsData || []).some((project) => project.id === prev) ? prev : null;
      });
      setSelectedRunId((prev) => {
        if (runsData?.length === 0) {
          return null;
        }
        if (preferredRunId && runsData.some((item) => item.run_id === preferredRunId)) {
          return preferredRunId;
        }
        if (prev && runsData.some((item) => item.run_id === prev)) {
          return prev;
        }
        return runsData[0].run_id;
      });
    } catch (err) {
      setLoadError(err.message);
    } finally {
      setLoading(false);
    }
  }, [baseFlowId, flowIdIsCanonical, flowParam, preferredRunId]);

  useEffect(() => {
    loadFlow();
  }, [loadFlow]);

  useEffect(() => {
    const onFullscreenChange = () => {
      setIsGraphFullscreen(document.fullscreenElement === graphPanelRef.current);
      setIsInfoFullscreen(document.fullscreenElement === infoPanelRef.current);
    };
    document.addEventListener('fullscreenchange', onFullscreenChange);
    return () => {
      document.removeEventListener('fullscreenchange', onFullscreenChange);
    };
  }, []);

  useEffect(() => {
    setSelectedNodeId(null);
    setSelectedNodeExecutionId(null);
    setInfoScope('flow');
  }, [selectedRunId]);

  // Auto-switch to gate tab when a gate becomes active, back to graph when resolved
  const prevGateIdRef = useRef(null);
  useEffect(() => {
    const gateId = run?.current_gate?.gate_id;
    if (gateId && gateId !== prevGateIdRef.current) {
      setCenterTab('gate');
    } else if (!gateId && prevGateIdRef.current) {
      setCenterTab('graph');
    }
    prevGateIdRef.current = gateId ?? null;
  }, [run?.current_gate?.gate_id]);

  const runDraft = async (featureRequest, targetBranch, publishMode, workBranch, envValues) => {
    if (!flow || !selectedProjectId) {
      message.error('Select project before starting debug run');
      return false;
    }
    if (!debugCanonicalName) {
      message.error('Draft canonical flow name is unavailable');
      return false;
    }
    setStarting(true);
    try {
      const selectedProject = projects.find((project) => project.id === selectedProjectId);
      if (!selectedProject) {
        message.error('Selected project is not available');
        return false;
      }
      const idempotencyKey = uuidv4();
      const normalizedTargetBranch = (targetBranch || selectedProject.default_branch || 'main').trim();
      const normalizedPublishMode = (publishMode || 'local').trim().toLowerCase();
      // Если пользователь явно задал work branch — используем его (после trim).
      // Иначе оставляем прежний дебаг-дефолт `debug/<timestamp>`, чтобы каждый
      // debug-run не конфликтовал с предыдущим в том же worktree.
      const trimmedWorkBranch = (workBranch || '').trim();
      const resolvedWorkBranch = trimmedWorkBranch || `debug/${Date.now()}`;
      const created = await apiRequest('/runs', {
        method: 'POST',
        headers: { 'Idempotency-Key': idempotencyKey },
        body: JSON.stringify({
          project_id: selectedProject.id,
          target_branch: normalizedTargetBranch,
          flow_canonical_name: debugCanonicalName,
          feature_request: featureRequest.trim(),
          ai_session_mode: 'isolated_attempt_sessions',
          publish_mode: normalizedPublishMode,
          pr_commit_strategy: normalizedPublishMode === 'pr' ? 'squash' : undefined,
          work_branch: resolvedWorkBranch,
          gate_mode: 'require_all_gates',
          debug_mode: true,
          env: buildEnvObject(envValues || {}),
        }),
      });
      const newRunId = created.run_id;
      const runsData = await apiRequest(`/runs/debug?canonicalName=${encodeURIComponent(debugCanonicalName)}&limit=50`);
      setDebugRuns(runsData || []);
      setSelectedRunId(newRunId);
      setCenterTab('graph');
      message.success('Debug run started');
      return true;
    } catch (err) {
      message.error(err.message);
      return false;
    } finally {
      setStarting(false);
    }
  };

  const openRunDraftDialog = async () => {
    if (!flow || !selectedProjectId) {
      message.error('Select project before starting debug run');
      return;
    }
    if (!debugCanonicalName) {
      message.error('Draft canonical flow name is unavailable');
      return;
    }
    if (isDraftDirty) {
      setCenterTab('edit');
      message.warning('Save draft before run');
      return;
    }
    let envKeys = [];
    if (baseFlowId && draftVersion?.version) {
      try {
        const draftFlow = await apiRequest(`/flows/${baseFlowId}/versions/${draftVersion.version}`);
        const parsed = parseYaml(draftFlow?.flow_yaml || '');
        const rawNodes = Array.isArray(parsed?.nodes) ? parsed.nodes : [];
        envKeys = collectRequiredEnvVarsFromNodes(rawNodes);
      } catch (err) {
        message.error(err.message || 'Failed to load draft flow details');
        return;
      }
    }
    setRunDraftRequiredEnvVars(envKeys);
    const selectedProject = projects.find((project) => project.id === selectedProjectId);
    runDraftForm.setFieldsValue({
      feature_request: '',
      target_branch: selectedProject?.default_branch || 'main',
      work_branch: '',
      publish_mode: publishModeOptions?.[0]?.value || 'local',
      env: {},
    });
    setRunDraftModalOpen(true);
  };

  const confirmRunDraft = async () => {
    try {
      const values = await runDraftForm.validateFields();
      const started = await runDraft(
        values.feature_request,
        values.target_branch,
        values.publish_mode,
        values.work_branch,
        values.env,
      );
      if (started) {
        setRunDraftModalOpen(false);
        runDraftForm.resetFields();
        setRunDraftRequiredEnvVars([]);
      }
    } catch (err) {
      if (!err?.errorFields) {
        message.error(err.message || 'Failed to start debug run');
      }
    }
  };

  const prModeEnabled = useMemo(
    () => (publishModeOptions || []).some((item) => item.value === 'pr'),
    [publishModeOptions]
  );

  useEffect(() => {
    const availableValues = new Set((publishModeOptions || []).map((item) => item.value));
    if (runDraftPublishMode && !availableValues.has(runDraftPublishMode)) {
      runDraftForm.setFieldValue('publish_mode', publishModeOptions?.[0]?.value || 'local');
    }
  }, [publishModeOptions, runDraftForm, runDraftPublishMode]);

  const publishDraft = async ({ release = false } = {}) => {
    if (!flow || !draftVersion) {
      message.error('No draft version to publish');
      return;
    }
    setPublishing(true);
    try {
      const draftFlow = await apiRequest(`/flows/${baseFlowId}/versions/${draftVersion.version}`);
      await apiRequest(`/flows/${baseFlowId}/save`, {
        method: 'POST',
        headers: { 'Idempotency-Key': uuidv4() },
        body: JSON.stringify({
          flow_id: draftFlow.flow_id,
          flow_yaml: draftFlow.flow_yaml,
          coding_agent: draftFlow.coding_agent,
          platform_code: draftFlow.platform_code,
          scope: draftFlow.scope,
          flow_kind: draftFlow.flow_kind,
          team_code: draftFlow.team_code,
          tags: draftFlow.tags || [],
          risk_level: draftFlow.risk_level,
          lifecycle_status: draftFlow.lifecycle_status,
          forked_from: draftFlow.forked_from,
          source_ref: draftFlow.source_ref,
          source_path: draftFlow.source_path,
          resource_version: draftFlow.resource_version,
          publish: true,
          release,
          base_version: draftFlow.version,
        }),
      });
      message.success('Publication requested');
      loadFlow();
    } catch (err) {
      message.error(err.message);
    } finally {
      setPublishing(false);
    }
  };

  const retryRun = async () => {
    if (!selectedRunId) return;
    try {
      await apiRequest(`/runs/${selectedRunId}/retry`, { method: 'POST' });
      refresh();
    } catch (err) {
      message.error(err.message);
    }
  };

  const stopRun = async () => {
    if (!selectedRunId) return;
    setStopping(true);
    try {
      await apiRequest(`/runs/${selectedRunId}/cancel`, { method: 'POST' });
      message.success('Run stopped');
      refresh();
      refreshDebugRuns();
    } catch (err) {
      message.error(err.message || 'Failed to stop run');
    } finally {
      setStopping(false);
    }
  };

  const recoverRun = async () => {
    if (!selectedRunId) return;
    setRecovering(true);
    try {
      await apiRequest(`/runs/${selectedRunId}/recover`, { method: 'POST' });
      message.success('Run recovery requested');
      refresh();
      refreshDebugRuns();
    } catch (err) {
      message.error(err.message || 'Failed to recover run');
    } finally {
      setRecovering(false);
    }
  };

  const handleNodeClick = useCallback((node) => {
    setSelectedNodeId(node?.id || null);
    setSelectedNodeExecutionId(null);
    if (node?.id) {
      setInfoScope('node');
    }
  }, []);
  const hidePanel = useCallback((panelKey) => {
    setVisiblePanels((prev) => prev.filter((key) => key !== panelKey));
  }, []);
  const showPanel = useCallback((panelKey) => {
    setVisiblePanels((prev) => (prev.includes(panelKey) ? prev : [...prev, panelKey]));
  }, []);

  const refreshDebugRuns = async () => {
    if (!debugCanonicalName) {
      setDebugRuns([]);
      return;
    }
    try {
      const runsData = await apiRequest(`/runs/debug?canonicalName=${encodeURIComponent(debugCanonicalName)}&limit=50`);
      setDebugRuns(runsData || []);
    } catch {
      // ignore
    }
  };

  const draftVersion = versions.find(isDraftVersion);
  const hasDraft = !!draftVersion;
  const normalizedVersionOptions = useMemo(
    () => versions.map((item) => ({
      value: item.version,
      status: String(item.status || '').toLowerCase(),
      resourceVersion: item.resource_version,
    })),
    [versions],
  );
  const latestPublishedVersion = getLatestVersion(normalizedVersionOptions, 'published');
  const currentParsed = parseMajorMinor(draftVersion?.version || latestPublishedVersion || DEFAULT_VERSION);
  const currentMajor = currentParsed.valid ? currentParsed.major : parseMajorMinor(DEFAULT_VERSION).major;
  const maxMinorForMajor = getMaxPublishedMinorForMajor(normalizedVersionOptions, currentMajor);
  const nextDraftVersion = maxMinorForMajor !== null
    ? `${currentMajor}.${maxMinorForMajor + 1}`
    : (currentMajor === parseMajorMinor(DEFAULT_VERSION).major && !latestPublishedVersion
      ? DEFAULT_VERSION
      : `${currentMajor}.0`);
  const draftForMajor = getDraftForMajor(normalizedVersionOptions, currentMajor);
  const publishVersion = draftForMajor ? draftForMajor.value : nextDraftVersion;
  const publishLabel = `Publish version -> ${publishVersion}`;
  const maxPublishedMajor = getMaxPublishedMajor(normalizedVersionOptions);
  const releaseMajor = maxPublishedMajor === null ? 1 : maxPublishedMajor + 1;
  const releaseVersion = `${releaseMajor}.0`;
  const releaseLabel = `Breaking update (major) -> ${releaseVersion}`;
  const draftPublicationStatus = String(draftVersion?.publication_status || '').toLowerCase();
  const hasPublicationRequest = ['pending_approval', 'approved', 'publishing', 'published'].includes(draftPublicationStatus);
  const runIsActive = run && ACTIVE_RUN_STATUSES.includes(run.status);
  const runCompleted = run?.status === 'completed';
  const runFailed = run?.status === 'failed' && run?.error_code === 'NODE_VALIDATION_FAILED';
  const isGraphPanelVisible = visiblePanels.includes('graph');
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

  const projectNameById = useMemo(
    () => new Map(projects.map((project) => [project.id, project.name])),
    [projects],
  );
  const breadcrumbProjectName = useMemo(() => {
    const projectId = run?.project_id || selectedProjectId;
    return projectId ? projectNameById.get(projectId) || null : null;
  }, [projectNameById, run?.project_id, selectedProjectId]);
  const breadcrumbProjectText = useMemo(() => {
    if (!breadcrumbProjectName) {
      return null;
    }
    return `on project "${breadcrumbProjectName}"`;
  }, [breadcrumbProjectName]);

  const applyVersionToDraft = useCallback(async (versionValue) => {
    if (!baseFlowId) return;
    if (!draftVersion?.version) {
      message.error('No draft version — create a draft first');
      return;
    }
    if (!versionValue || versionValue === draftVersion.version) {
      setCenterTab('edit');
      return;
    }
    setApplyingVersion(versionValue);
    try {
      const [sourceFlow, draftFlow] = await Promise.all([
        apiRequest(`/flows/${baseFlowId}/versions/${versionValue}`),
        apiRequest(`/flows/${baseFlowId}/versions/${draftVersion.version}`),
      ]);
      await apiRequest(`/flows/${baseFlowId}/save`, {
        method: 'POST',
        headers: { 'Idempotency-Key': uuidv4() },
        body: JSON.stringify({
          flow_id: draftFlow.flow_id,
          flow_yaml: sourceFlow.flow_yaml,
          coding_agent: sourceFlow.coding_agent || draftFlow.coding_agent,
          team_code: sourceFlow.team_code ?? draftFlow.team_code,
          platform_code: sourceFlow.platform_code || draftFlow.platform_code,
          tags: sourceFlow.tags ?? draftFlow.tags ?? [],
          flow_kind: sourceFlow.flow_kind || draftFlow.flow_kind,
          risk_level: sourceFlow.risk_level ?? draftFlow.risk_level,
          scope: sourceFlow.scope || draftFlow.scope,
          lifecycle_status: sourceFlow.lifecycle_status || draftFlow.lifecycle_status,
          forked_from: sourceFlow.forked_from ?? draftFlow.forked_from,
          source_ref: sourceFlow.source_ref ?? draftFlow.source_ref,
          source_path: sourceFlow.source_path ?? draftFlow.source_path,
          resource_version: draftFlow.resource_version,
          publish: false,
        }),
      });
      setIsDraftDirty(false);
      setCenterTab('edit');
      await loadFlow();
      message.success(`Draft updated from v${versionValue}`);
    } catch (err) {
      message.error(err.message || 'Failed to apply version to draft');
    } finally {
      setApplyingVersion(null);
    }
  }, [baseFlowId, draftVersion?.version, loadFlow]);

  const handleVersionClick = useCallback((versionItem) => {
    if (!versionItem) return;
    if (isDraftVersion(versionItem)) {
      setCenterTab('edit');
      return;
    }
    if (!draftVersion?.version) {
      message.error('No draft version — create a draft first');
      return;
    }
    Modal.confirm({
      title: `Apply v${versionItem.version} to draft?`,
      content: isDraftDirty
        ? 'Current unsaved draft changes will be lost.'
        : 'Selected version content will replace current draft content.',
      okText: 'Apply',
      okButtonProps: { danger: isDraftDirty },
      cancelText: 'Cancel',
      onOk: () => applyVersionToDraft(versionItem.version),
    });
  }, [applyVersionToDraft, draftVersion?.version, isDraftDirty]);

  const latestNodeExecByNodeId = {};
  for (const exec of nodeExecutions) {
    const prev = latestNodeExecByNodeId[exec.node_id];
    if (!prev || new Date(exec.started_at) > new Date(prev.started_at)) {
      latestNodeExecByNodeId[exec.node_id] = exec;
    }
  }
  const selectedNodeExecById = selectedNodeExecutionId
    ? nodeExecutions.find((exec) => exec.node_execution_id === selectedNodeExecutionId) || null
    : null;
  const selectedNodeExec = selectedNodeExecById || (selectedNodeId ? latestNodeExecByNodeId[selectedNodeId] : null);
  const selectedNode = useMemo(() => {
    if (!selectedNodeId) {
      return null;
    }
    const snapshotNodes = run?.flow_snapshot?.nodes || [];
    const snapshotNode = snapshotNodes.find((node) => node.id === selectedNodeId);
    if (!snapshotNode) {
      return { id: selectedNodeId, data: { nodeKind: selectedNodeExec?.node_kind || '' } };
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
        nodeKind: snapshotNode.node_kind || snapshotNode.nodeKind || snapshotNode.type || selectedNodeExec?.node_kind || '',
      },
    };
  }, [run?.flow_snapshot?.nodes, selectedNodeExec?.node_kind, selectedNodeId]);
  useEffect(() => {
    if (infoScope === 'node' && !selectedNode) {
      setInfoScope('flow');
    }
  }, [infoScope, selectedNode]);
  const infoPanelTitle = infoScope === 'node' && selectedNode ? (
    <Space size={8} wrap>
      <Text strong style={{ fontSize: 13, lineHeight: 1.2 }}>
        Node: {selectedNode.data?.title || selectedNode.id}
      </Text>
      <Tag>{selectedNode.data?.nodeKind || '—'}</Tag>
      {selectedNodeExec?.status && (
        <Tag color={NODE_EXEC_STATUS_COLORS[selectedNodeExec.status] || 'default'}>
          {selectedNodeExec.status}
        </Tag>
      )}
    </Space>
  ) : 'Information (Flow)';

  if (loading) {
    return <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'center', height: '100vh' }}><Spin size="large" /></div>;
  }

  if (loadError) {
    return <Alert type="error" message={loadError} style={{ margin: 24 }} />;
  }

  // Center tab definitions
  const gateTab = run?.current_gate
    ? {
      key: 'gate',
      label: (
        <Space size={4}>
          <Badge status="processing" />
          <span>Gate</span>
        </Space>
      ),
    }
    : null;

  const tabs = [
    { key: 'graph', label: 'Graph' },
    ...(gateTab ? [gateTab] : []),
    { key: 'edit', label: 'Edit Draft' },
  ];

  const handleTimelineSelectExec = (exec) => {
    setSelectedNodeId(exec?.node_id || null);
    setSelectedNodeExecutionId(exec?.node_execution_id || null);
    if (exec?.node_id) {
      setInfoScope('node');
    }
  };
  const toggleGraphFullscreen = async () => {
    try {
      if (!graphPanelRef.current) {
        return;
      }
      if (document.fullscreenElement === graphPanelRef.current) {
        await document.exitFullscreen();
        return;
      }
      if (!document.fullscreenElement) {
        await graphPanelRef.current.requestFullscreen();
      }
    } catch {
      // Ignore fullscreen API failures (browser policy or user cancellation).
    }
  };
  const toggleInfoFullscreen = async () => {
    try {
      if (!infoPanelRef.current) {
        return;
      }
      if (document.fullscreenElement === infoPanelRef.current) {
        await document.exitFullscreen();
        return;
      }
      if (!document.fullscreenElement) {
        await infoPanelRef.current.requestFullscreen();
      }
    } catch {
      // Ignore fullscreen API failures (browser policy or user cancellation).
    }
  };
  const viewsMenu = {
    className: 'panels-dropdown-menu',
    items: [
      {
        key: 'show',
        type: 'group',
        label: 'Show',
        children: DEBUG_VIEW_PANELS.map((panel) => {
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

  const graphContent = (
    <div style={{ height: '100%', display: 'flex', flexDirection: 'column' }}>
      <div style={{ flex: 1, minHeight: 0 }}>
        {run?.flow_snapshot ? (
          <LiveGraph
            flowSnapshot={run.flow_snapshot}
            nodeExecutions={nodeExecutions}
            activeNodeId={run.current_node_id}
            isActive={isActive}
            onNodeClick={handleNodeClick}
          />
        ) : (
          <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'center', height: '100%' }}>
            <Text type="secondary">
              {selectedRunId ? 'Loading run...' : 'Select a project above and click Run Draft to begin'}
            </Text>
          </div>
        )}
      </div>
    </div>
  );

  return (
    <div className="flow-debugger-page">
      <HeaderBreadcrumbChipsPortal>
        {breadcrumbProjectText && (
          <Text type="secondary" style={{ whiteSpace: 'nowrap' }}>{breadcrumbProjectText}</Text>
        )}
        {run && (
          <Tag color={runStatusColor(run.status)}>{run.status}</Tag>
        )}
      </HeaderBreadcrumbChipsPortal>
      <HeaderActionsPortal>
        <div className="page-header page-header-controls">
          <Space>
            <Select
              style={{ width: 180 }}
              placeholder="Select project"
              value={selectedProjectId || undefined}
              options={projects.map((project) => ({
                value: project.id,
                label: `${project.name} (${project.default_branch || 'main'})`,
              }))}
              onChange={setSelectedProjectId}
            />
            {runIsActive ? (
              <Button
                danger
                icon={<StopOutlined />}
                onClick={stopRun}
                loading={stopping}
                disabled={stopping || !selectedRunId}
              >
                Stop
              </Button>
            ) : (
              hasDraft && (
                <Button
                  type="primary"
                  icon={<PlayCircleOutlined />}
                  onClick={openRunDraftDialog}
                  loading={starting}
                  disabled={starting || !selectedProjectId || !debugCanonicalName}
                >
                  Run Draft
                </Button>
              )
            )}
            {runCompleted && hasDraft && (
              <Dropdown
                trigger={['click']}
                menu={{
                  items: [
                    { key: 'minor', label: publishLabel },
                    { key: 'major', label: releaseLabel },
                  ],
                  onClick: ({ key }) => {
                    publishDraft({ release: key === 'major' });
                  },
                }}
                disabled={publishing || hasPublicationRequest}
              >
                <Button
                  type="primary"
                  loading={publishing}
                  disabled={publishing || hasPublicationRequest}
                >
                  {hasPublicationRequest ? 'Publication requested' : 'Publish Draft'} <DownOutlined />
                </Button>
              </Dropdown>
            )}
            {runFailed && (
              <Button danger onClick={retryRun}>
                Retry AI node
              </Button>
            )}
            {run?.status === 'crashed' && (
              <Button type="primary" onClick={recoverRun} loading={recovering}>
                Recover run
              </Button>
            )}
            <Dropdown
              trigger={['click']}
              menu={viewsMenu}
            >
              <Button>Views <DownOutlined /></Button>
            </Dropdown>
          </Space>
        </div>
      </HeaderActionsPortal>

      {/* Body */}
      <div className="flow-debugger-body">
        {(visiblePanels.includes('versions') || visiblePanels.includes('runs')) && (
          <div className="flow-debugger-left-column">
            {visiblePanels.includes('versions') && (
              <Card className="flow-debugger-side-card flow-debugger-side-card--versions">
                <div className="flow-debugger-panel-head">
                  <Text strong style={{ fontSize: 12 }}>Versions</Text>
                  <Button
                    className="flow-debugger-hide-btn"
                    type="text"
                    size="small"
                    icon={<EyeInvisibleOutlined />}
                    onClick={() => hidePanel('versions')}
                    title="Hide"
                    aria-label="Hide versions panel"
                  />
                </div>
                <div style={{ flex: 1, minHeight: 0, overflowY: 'auto' }}>
                  <List
                    size="small"
                    dataSource={versions}
                    locale={{ emptyText: 'No versions' }}
                    renderItem={(v) => {
                      const isDraft = isDraftVersion(v);
                      const isApplying = applyingVersion === v.version;
                      return (
                        <List.Item
                          style={{ padding: '4px 12px', cursor: isApplying ? 'wait' : 'pointer' }}
                          onClick={() => {
                            if (!isApplying) {
                              handleVersionClick(v);
                            }
                          }}
                        >
                        <Space direction="vertical" size={0}>
                          <Space size={4}>
                            <Tag color={isDraft ? 'orange' : 'green'} style={{ margin: 0, fontSize: 11 }}>
                              {v.status?.toUpperCase()}
                            </Tag>
                            <Text style={{ fontSize: 12 }}>v{v.version}</Text>
                            {isApplying && <Spin size="small" />}
                          </Space>
                          <Text type="secondary" style={{ fontSize: 11 }}>
                            {isDraft ? 'Current draft' : 'Click to apply to draft'} · {timeAgo(v.saved_at || v.created_at)}
                          </Text>
                        </Space>
                        </List.Item>
                      );
                    }}
                  />
                </div>
              </Card>
            )}
            {visiblePanels.includes('runs') && (
              <Card className="flow-debugger-side-card flow-debugger-side-card--runs">
                <div className="flow-debugger-panel-head">
                  <Text strong style={{ fontSize: 12 }}>Runs</Text>
                  <Space size={4}>
                    <Button size="small" type="text" icon={<ReloadOutlined />} onClick={refreshDebugRuns} />
                    <Button
                      className="flow-debugger-hide-btn"
                      type="text"
                      size="small"
                      icon={<EyeInvisibleOutlined />}
                      onClick={() => hidePanel('runs')}
                      title="Hide"
                      aria-label="Hide runs panel"
                    />
                  </Space>
                </div>
                <div style={{ flex: 1, minHeight: 0, overflowY: 'auto' }}>
                  <List
                    size="small"
                    dataSource={debugRunsWithLiveStatus}
                    locale={{ emptyText: 'No runs yet' }}
                    renderItem={(r) => {
                      const isRunActive = ACTIVE_RUN_STATUSES.includes(r.status);
                      const borderColor = ['waiting_gate', 'human_takeover', 'waiting_publish'].includes(r.status) ? '#fa8c16' : '#1677ff';
                      const runProjectName = r.project_id ? projectNameById.get(r.project_id) : null;
                      return (
                        <List.Item
                          className={r.run_id === selectedRunId ? 'debugger-run-item--selected' : undefined}
                          style={{
                            padding: '4px 12px 4px 9px',
                            cursor: 'pointer',
                            borderLeft: isRunActive ? `3px solid ${borderColor}` : '3px solid transparent',
                          }}
                          onClick={() => setSelectedRunId(r.run_id)}
                        >
                          <Space direction="vertical" size={0} style={{ width: '100%' }}>
                            <Space size={4}>
                              <Badge status={runStatusColor(r.status)} />
                              <Text style={{ fontSize: 12 }} ellipsis>
                                #{r.run_id?.slice(-6)}
                                {runProjectName ? ` · ${runProjectName}` : ''}
                              </Text>
                            </Space>
                            <Text type="secondary" style={{ fontSize: 11 }}>
                              <RunListElapsed createdAt={r.created_at} active={isRunActive} />
                            </Text>
                          </Space>
                        </List.Item>
                      );
                    }}
                  />
                </div>
              </Card>
            )}
          </div>
        )}

        {/* Center: tab section + information */}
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
                    {tabs.map((tab) => (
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

                  <div style={{ flex: 1, display: 'flex', flexDirection: 'column', overflow: 'hidden', minHeight: 0 }}>
                    <div style={{ flex: 1, overflow: 'hidden', minHeight: 0 }}>
                      {centerTab === 'graph' && graphContent}

                      {centerTab === 'gate' && run?.current_gate && (
                        <div style={{ height: '100%', display: 'flex', flexDirection: 'column', overflow: 'hidden' }}>
                          <HumanGatePanel
                            runId={selectedRunId}
                            gateId={run.current_gate.gate_id}
                            onResolved={() => { refresh(); setCenterTab('graph'); }}
                            compact
                          />
                        </div>
                      )}

                      {centerTab === 'edit' && (
                        <DraftYamlEditor
                          baseFlowId={baseFlowId}
                          draftVersion={draftVersion}
                          monacoTheme={monacoTheme}
                          onSaved={loadFlow}
                          onDirtyChange={setIsDraftDirty}
                        />
                      )}
                    </div>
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
                          disabled={!selectedNode}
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
                    nodeModel={infoScope === 'node' ? selectedNode : null}
                    nodeExecution={infoScope === 'node' ? selectedNodeExec : null}
                    runId={selectedRunId}
                    run={run}
                    nodeExecutions={nodeExecutions}
                    onRunUpdated={async () => {
                      await refresh();
                      await refreshDebugRuns();
                    }}
                  />
                </Card>
              </div>
            )}
          </div>
        )}

        {/* Right: standalone panels */}
        {visiblePanels.includes('timeline') && (
          <div className="flow-debugger-right-column">
            {visiblePanels.includes('timeline') && (
              <Card
                className="flow-debugger-right-card"
                size="small"
                title={(
                  <div className="flow-debugger-panel-head flow-debugger-panel-head--card-title">
                    <Text strong style={{ fontSize: 12 }}>Execution Timeline</Text>
                    <Button
                      className="flow-debugger-hide-btn"
                      type="text"
                      size="small"
                      icon={<EyeInvisibleOutlined />}
                      onClick={() => hidePanel('timeline')}
                      title="Hide"
                      aria-label="Hide timeline panel"
                    />
                  </div>
                )}
              >
                <div style={{ flex: 1, minHeight: 0, overflowY: 'auto', padding: '8px 12px' }}>
                  <ExecutionTimeline nodeExecutions={nodeExecutions} onSelectExec={handleTimelineSelectExec} />
                </div>
              </Card>
            )}
          </div>
        )}
      </div>

      <Modal
        title="Run Draft"
        open={runDraftModalOpen}
        okText="Run Draft"
        cancelText="Cancel"
        confirmLoading={starting}
        onOk={confirmRunDraft}
        onCancel={() => {
          setRunDraftModalOpen(false);
          setRunDraftRequiredEnvVars([]);
        }}
        destroyOnClose
      >
        <Form form={runDraftForm} layout="vertical">
          <Row gutter={12}>
            <Col xs={24} md={12}>
              <Form.Item
                label="Source branch (branch off from)"
                name="target_branch"
                rules={[{ required: true, message: 'Specify source branch' }]}
                tooltip="The base branch the run will clone and create the work branch from. Also the PR base for publish_mode=pr."
              >
                <Input placeholder="main" />
              </Form.Item>
            </Col>
            <Col xs={24} md={12}>
              <Form.Item
                label="Work branch (commits land here)"
                name="work_branch"
                tooltip="Optional. The new branch the run's commits go to. Pushed in publish_mode=branch and used as the PR head in publish_mode=pr."
              >
                <Input placeholder="debug/<timestamp> (default)" />
              </Form.Item>
            </Col>
          </Row>
          <Form.Item
            label="Publish mode"
            name="publish_mode"
            rules={[{ required: true, message: 'Select publish mode' }]}
          >
            <Select
              options={publishModeOptions}
            />
          </Form.Item>
          {(runDraftPublishMode === 'branch' || runDraftPublishMode === 'pr') && (
            <Alert
              type="warning"
              showIcon
              style={{ marginBottom: 16 }}
              message={
                runDraftPublishMode === 'pr'
                  ? 'This mode will push branch changes and create a pull request.'
                  : 'This mode will push branch changes to the remote repository.'
              }
            />
          )}
          <Form.Item
            label="Feature request"
            name="feature_request"
            rules={[{ required: true, message: 'Describe feature request' }]}
          >
            <Input.TextArea
              rows={6}
              placeholder="Describe the requested change"
            />
          </Form.Item>
          {runDraftRequiredEnvVars.length > 0 && (
            <Card
              size="small"
              title="Environment variables"
              style={{ marginBottom: 8 }}
            >
              {runDraftRequiredEnvVars.map((key) => (
                <Form.Item
                  key={key}
                  label={`env.${key}`}
                  name={['env', key]}
                  rules={[{ required: true, whitespace: true, message: `Enter value for env.${key}` }]}
                >
                  <Input />
                </Form.Item>
              ))}
            </Card>
          )}
        </Form>
      </Modal>
    </div>
  );
}
