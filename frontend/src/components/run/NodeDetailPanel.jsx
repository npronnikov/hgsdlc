import {
  memo, useCallback, useEffect, useMemo, useRef, useState,
} from 'react';
import {
  Button,
  Card,
  Col,
  Collapse,
  Descriptions,
  Row,
  Space,
  Spin,
  Table,
  Tabs,
  Tag,
  Typography,
  } from 'antd';
import { message } from '../../ui/notifications.js';
import {
  BranchesOutlined,
  CheckCircleOutlined,
  CloudUploadOutlined,
  CloseCircleOutlined,
  CopyOutlined,
  LinkOutlined,
  LoadingOutlined,
  MinusCircleOutlined,
  SyncOutlined,
} from '@ant-design/icons';
import Editor from '@monaco-editor/react';
import AuditTab from './AuditTab.jsx';
import StatusTag from '../StatusTag.jsx';
import { apiRequest } from '../../api/request.js';
import { useRunHooksPolling } from '../../hooks/useRunHooksPolling.js';
import { useThemeMode } from '../../theme/ThemeContext.jsx';
import { configureMonacoThemes, getMonacoThemeName } from '../../utils/monacoTheme.js';
import { formatRunConsoleUserRequest } from '../../utils/runConsoleUserRequest.js';

const { Text, Title } = Typography;

const STATUS_COLORS = {
  succeeded: 'success',
  failed: 'error',
  running: 'processing',
  created: 'default',
  skipped: 'default',
};
const ACTIVE_RUN_STATUSES = ['created', 'running', 'waiting_gate', 'human_takeover', 'waiting_publish', 'publish_failed'];

function shortSha(value) {
  if (!value) {
    return '—';
  }
  return String(value).slice(0, 10);
}

function formatDateTime(value) {
  if (!value) {
    return '—';
  }
  const timestamp = new Date(value).getTime();
  if (!Number.isFinite(timestamp)) {
    return '—';
  }
  return new Date(timestamp).toLocaleString();
}

function formatElapsedDuration(totalSeconds) {
  const safeSeconds = Math.max(0, Number.isFinite(totalSeconds) ? Math.floor(totalSeconds) : 0);
  const hours = Math.floor(safeSeconds / 3600);
  const minutes = Math.floor((safeSeconds % 3600) / 60);
  const seconds = safeSeconds % 60;
  if (hours > 0) {
    return `${hours}:${String(minutes).padStart(2, '0')}:${String(seconds).padStart(2, '0')}`;
  }
  return `${minutes}:${String(seconds).padStart(2, '0')}`;
}

function formatRunElapsed(startedAt, finishedAt, nowTimestamp) {
  if (!startedAt) {
    return '—';
  }
  const startedTimestamp = new Date(startedAt).getTime();
  if (!Number.isFinite(startedTimestamp)) {
    return '—';
  }
  const finishedTimestamp = finishedAt ? new Date(finishedAt).getTime() : NaN;
  const effectiveEnd = Number.isFinite(finishedTimestamp) ? finishedTimestamp : nowTimestamp;
  const diffMs = Math.max(0, effectiveEnd - startedTimestamp);
  return formatElapsedDuration(diffMs / 1000);
}

function formatTokenCount(value) {
  const numeric = Number(value);
  if (!Number.isFinite(numeric)) {
    return '—';
  }
  return new Intl.NumberFormat('en-US').format(numeric);
}

function renderNodeTokenUsage(tokenUsage) {
  if (!tokenUsage) {
    return '—';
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

function isPublishPhaseVisible(run) {
  return ['waiting_publish', 'publish_failed', 'completed'].includes(run?.status);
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

function publishHeadline(run) {
  if (!run) {
    return 'Publish pipeline';
  }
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
    return 'Published locally';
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
  if (!run) {
    return 'Publish mode is not set for this run.';
  }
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

const DIRECT_PUSH_ERROR_HINTS = {
  TARGET_BRANCH_MOVED: 'Target branch moved before publish. Retry the run after syncing with latest target branch state.',
  TARGET_PUSH_REJECTED: 'Remote rejected direct push (non-fast-forward or policy). Re-run from fresh branch state.',
  TARGET_PUSH_AUTH_FAILED: 'Authentication failed for direct push. Check SCM credentials and permissions.',
  TARGET_SYNC_FAILED: 'Failed to fetch target branch before push. Check network/remote availability.',
};

function parseCanonicalSkillRef(skillRef) {
  if (!skillRef) {
    return null;
  }
  const raw = String(skillRef).trim();
  const atIndex = raw.lastIndexOf('@');
  if (atIndex <= 0 || atIndex >= raw.length - 1) {
    return null;
  }
  return {
    ref: raw,
    skillId: raw.slice(0, atIndex),
    version: raw.slice(atIndex + 1),
  };
}

function normalizeStepSummary(stepSummaryJson) {
  if (stepSummaryJson === null || stepSummaryJson === undefined || stepSummaryJson === '') {
    return { content: '', language: 'json', invalidJson: false, isEmpty: true };
  }
  if (typeof stepSummaryJson === 'object') {
    return {
      content: JSON.stringify(stepSummaryJson, null, 2),
      language: 'json',
      invalidJson: false,
      isEmpty: false,
    };
  }
  const raw = String(stepSummaryJson);
  try {
    return {
      content: JSON.stringify(JSON.parse(raw), null, 2),
      language: 'json',
      invalidJson: false,
      isEmpty: false,
    };
  } catch {
    return { content: raw, language: 'plaintext', invalidJson: true, isEmpty: false };
  }
}

function renderExecutionContextValue(value, { mono = false } = {}) {
  if (value === null || value === undefined || value === '') {
    return '—';
  }
  if (typeof value === 'boolean') {
    return value ? 'true' : 'false';
  }
  if (typeof value === 'number') {
    return String(value);
  }
  if (typeof value === 'string') {
    return mono ? <span className="mono">{value}</span> : value;
  }
  return <pre className="code-block">{JSON.stringify(value, null, 2)}</pre>;
}

function detectLanguage(path) {
  if (!path) {
    return 'plaintext';
  }
  const ext = String(path).split('.').pop()?.toLowerCase();
  const map = {
    md: 'markdown',
    json: 'json',
    yaml: 'yaml',
    yml: 'yaml',
    js: 'javascript',
    jsx: 'javascript',
    ts: 'typescript',
    tsx: 'typescript',
    java: 'java',
    py: 'python',
    sql: 'sql',
    xml: 'xml',
    html: 'html',
    css: 'css',
    sh: 'shell',
    bash: 'shell',
  };
  return map[ext] || 'plaintext';
}

function normalizeScope(value) {
  return String(value || 'run').trim().toLowerCase() === 'project' ? 'project' : 'run';
}

function normalizePath(value) {
  return String(value || '').trim().replace(/\\/g, '/');
}

function hasGlobSyntax(value) {
  return /[*?[\]]/.test(String(value || ''));
}

function escapeRegexChar(value) {
  return value.replace(/[|\\{}()[\]^$+?.]/g, '\\$&');
}

function globToRegex(glob) {
  const source = normalizePath(glob);
  let pattern = '';
  for (let i = 0; i < source.length; i += 1) {
    const char = source[i];
    if (char === '*') {
      const next = source[i + 1];
      if (next === '*') {
        const after = source[i + 2];
        if (after === '/') {
          pattern += '(?:.*/)?';
          i += 2;
          continue;
        }
        pattern += '.*';
        i += 1;
        continue;
      }
      pattern += '[^/]*';
      continue;
    }
    if (char === '?') {
      pattern += '[^/]';
      continue;
    }
    if (char === '[') {
      const closeIndex = source.indexOf(']', i + 1);
      if (closeIndex > i + 1) {
        pattern += source.slice(i, closeIndex + 1);
        i = closeIndex;
        continue;
      }
    }
    pattern += escapeRegexChar(char);
  }
  return new RegExp(`^${pattern}$`);
}

function globMatchesPath(path, pattern) {
  const normalizedPath = normalizePath(path).replace(/^\/+/, '');
  const normalizedPattern = normalizePath(pattern).replace(/^\/+/, '');
  if (!normalizedPath || !normalizedPattern) {
    return false;
  }
  try {
    const regex = globToRegex(normalizedPattern);
    if (regex.test(normalizedPath)) {
      return true;
    }
    const segments = normalizedPath.split('/');
    for (let i = 1; i < segments.length; i += 1) {
      if (regex.test(segments.slice(i).join('/'))) {
        return true;
      }
    }
    return false;
  } catch {
    return false;
  }
}

function pathMatchesDeclaration(artifactPath, declaredPath) {
  const normalizedDeclared = normalizePath(declaredPath);
  if (!normalizedDeclared) {
    return false;
  }
  const normalizedArtifact = normalizePath(artifactPath);
  if (normalizedArtifact === normalizedDeclared) {
    return true;
  }
  if (hasGlobSyntax(normalizedDeclared)) {
    return globMatchesPath(normalizedArtifact, normalizedDeclared);
  }
  return normalizedArtifact.endsWith(`/${normalizedDeclared}`);
}

function LogViewer({ runId, nodeExecutionId, monacoTheme }) {
  const [content, setContent] = useState('');
  const [running, setRunning] = useState(true);
  const timerRef = useRef(null);
  const offsetRef = useRef(0);

  const poll = useCallback(async () => {
    if (!runId || !nodeExecutionId) return;
    try {
      const data = await apiRequest(`/runs/${runId}/nodes/${nodeExecutionId}/log?offset=${offsetRef.current}`);
      if (data.content) {
        setContent((prev) => prev + data.content);
      }
      offsetRef.current = data.offset;
      setRunning(data.running);
      if (data.running) {
        timerRef.current = setTimeout(poll, 2000);
      }
    } catch {
      setRunning(false);
    }
  }, [runId, nodeExecutionId]);

  useEffect(() => {
    setContent('');
    offsetRef.current = 0;
    setRunning(true);
    if (timerRef.current) clearTimeout(timerRef.current);
    poll();
    return () => {
      if (timerRef.current) clearTimeout(timerRef.current);
    };
  }, [nodeExecutionId, poll]);

  return (
    <div className="node-detail-log-viewer">
      <Editor
        height="100%"
        language="plaintext"
        value={content || (running ? 'Waiting for log...' : '(no log)')}
        beforeMount={configureMonacoThemes}
        theme={monacoTheme}
        options={{ readOnly: true, minimap: { enabled: false }, scrollBeyondLastLine: false, wordWrap: 'on' }}
      />
      {running && (
        <div style={{ position: 'absolute', bottom: 8, right: 8 }}>
          <Spin size="small" />
        </div>
      )}
    </div>
  );
}

// Isolated ticker: re-renders only this tiny label once per second while the run
// is active, instead of re-rendering the whole (Monaco-heavy) NodeDetailPanel.
function RunElapsed({ startedAt, finishedAt, active }) {
  const [nowTimestamp, setNowTimestamp] = useState(() => Date.now());
  useEffect(() => {
    if (!active || !startedAt || finishedAt) {
      return undefined;
    }
    const timerId = window.setInterval(() => setNowTimestamp(Date.now()), 1000);
    return () => window.clearInterval(timerId);
  }, [active, startedAt, finishedAt]);
  return <span className="mono">{formatRunElapsed(startedAt, finishedAt, nowTimestamp)}</span>;
}

function NodeDetailPanel({
  nodeModel,
  nodeExecution,
  runId,
  run = null,
  nodeExecutions = [],
  activeTabKey = null,
  onTabChange = null,
  onRunUpdated,
}) {
  const { isDark } = useThemeMode();
  const monacoTheme = getMonacoThemeName(isDark);
  const [renderedPrompt, setRenderedPrompt] = useState('');
  const [promptLoading, setPromptLoading] = useState(false);
  const [promptError, setPromptError] = useState('');
  const [executionSkillRefs, setExecutionSkillRefs] = useState([]);
  const [executionSubagentRefs, setExecutionSubagentRefs] = useState([]);
  const [skillContents, setSkillContents] = useState([]);
  const [skillsLoading, setSkillsLoading] = useState(false);
  const [skillsError, setSkillsError] = useState('');
  const [retryPublishLoading, setRetryPublishLoading] = useState(false);
  const [recoverRunLoading, setRecoverRunLoading] = useState(false);
  const [nodeArtifacts, setNodeArtifacts] = useState([]);
  const [artifactsLoading, setArtifactsLoading] = useState(false);
  const [artifactsError, setArtifactsError] = useState('');
  const [selectedProducedArtifactKey, setSelectedProducedArtifactKey] = useState('');
  const [selectedArtifactContent, setSelectedArtifactContent] = useState('');
  const [artifactContentLoading, setArtifactContentLoading] = useState(false);
  const [artifactContentError, setArtifactContentError] = useState('');
  // Cycle 1 (perf): опрос hooks/records только когда открыта вкладка Hooks
  // и прогон ещё активен. Раньше поллилось каждые 5с всегда, даже на
  // завершённых прогонах и вне вкладки.
  const { inboundHooks, outboundRecords, loading: hooksLoading } = useRunHooksPolling(runId, {
    enabled: activeTabKey === 'hooks',
    poll: ACTIVE_RUN_STATUSES.includes(run?.status),
  });

  const instruction = nodeModel?.data?.instruction || nodeModel?.instruction || '';
  const executionContext = nodeModel?.data?.executionContext || nodeModel?.executionContext || [];
  const producedArtifacts = useMemo(
    () => nodeModel?.data?.producedArtifacts || nodeModel?.producedArtifacts || [],
    [nodeModel?.data?.producedArtifacts, nodeModel?.producedArtifacts],
  );
  const configuredSkillRefs = nodeModel?.data?.skillRefs || nodeModel?.skillRefs || [];
  const configuredSubagentRefs = nodeModel?.data?.subagentRefs || nodeModel?.subagentRefs || [];
  const selectedNodeId = String(nodeModel?.id || '').trim();

  const executionContextRows = Array.isArray(executionContext)
    ? executionContext.map((entry, index) => {
      const normalized = (entry && typeof entry === 'object' && !Array.isArray(entry)) ? entry : { value: entry };
      return {
        key: `execution-context-${index}`,
        index: index + 1,
        type: normalized.type ?? (entry === null ? 'null' : typeof entry),
        path: normalized.path,
        scope: normalized.scope,
        sourceNodeId: normalized.node_id ?? normalized.nodeId ?? normalized.source_node_id ?? normalized.sourceNodeId,
        required: normalized.required,
        transferMode: normalized.transfer_mode ?? normalized.transferMode,
        raw: normalized,
      };
    })
    : [];
  const status = nodeExecution?.status;
  const isRunActive = ACTIVE_RUN_STATUSES.includes(String(run?.status || ''));
  const takeoverPayload = run?.current_gate?.payload && typeof run.current_gate.payload === 'object' && !Array.isArray(run.current_gate.payload)
    ? run.current_gate.payload
    : {};
  const nodeKind = nodeModel?.data?.nodeKind || nodeModel?.nodeKind || '';
  const normalizedNodeKind = String(nodeKind || '').toLowerCase();
  const isAiNode = normalizedNodeKind === 'ai';
  const isCommandNode = normalizedNodeKind === 'command';
  const isHumanInputNode = normalizedNodeKind === 'human_input';
  const isHumanGateNode = normalizedNodeKind === 'human_input' || normalizedNodeKind === 'human_approval';
  const isArtifactsTabEligibleNode = isAiNode || isCommandNode || isHumanInputNode;
  const runStartedAtLabel = formatDateTime(run?.started_at);
  const fullUserRequest = String(run?.feature_request || '');
  const hasUserRequest = fullUserRequest.trim().length > 0;
  const runRepositories = Array.isArray(run?.repositories) ? run.repositories : [];
  const primaryRunRepository = runRepositories[0] || null;
  const publishCommitSha = primaryRunRepository?.publish_commit_sha || null;
  const publishPrUrl = primaryRunRepository?.pr_url || null;
  const publishPrNumber = primaryRunRepository?.pr_number || null;

  const copyFullUserRequest = useCallback(async () => {
    if (!hasUserRequest) {
      return;
    }

    try {
      await navigator.clipboard.writeText(fullUserRequest);
      message.success('User request copied');
    } catch (err) {
      message.errorFrom(err, 'Failed to copy user request');
    }
  }, [fullUserRequest, hasUserRequest]);

  useEffect(() => {
    let cancelled = false;

    const loadAiExecutionDetails = async () => {
      setRenderedPrompt('');
      setPromptError('');
      setExecutionSkillRefs([]);
      setExecutionSubagentRefs([]);
      setSkillContents([]);
      setSkillsError('');
      setSkillsLoading(false);
      if (!isAiNode || !runId || !nodeExecution?.node_execution_id) {
        return;
      }
      setPromptLoading(true);
      try {
        const params = new URLSearchParams({
          nodeExecutionId: String(nodeExecution.node_execution_id),
          eventType: 'prompt_package_built',
          limit: '1',
        });
        const data = await apiRequest(`/runs/${runId}/audit/query?${params.toString()}`);
        if (cancelled) {
          return;
        }
        const events = Array.isArray(data?.events) ? data.events : [];
        const payload = events[0]?.payload || {};
        const prompt = String(payload?.rendered_prompt || '');
        setRenderedPrompt(prompt);
        const refs = Array.isArray(payload?.skill_refs)
          ? payload.skill_refs.map((value) => String(value || '').trim()).filter(Boolean)
          : [];
        setExecutionSkillRefs(refs);
        const subagentRefs = Array.isArray(payload?.subagent_refs)
          ? payload.subagent_refs.map((value) => String(value || '').trim()).filter(Boolean)
          : [];
        setExecutionSubagentRefs(subagentRefs);

        if (refs.length === 0) {
          return;
        }

        setSkillsLoading(true);
        const loadedSkills = await Promise.all(refs.map(async (skillRef) => {
          const parsed = parseCanonicalSkillRef(skillRef);
          if (!parsed) {
            return {
              ref: skillRef,
              path: null,
              textContent: '',
              error: `Invalid canonical skill ref: ${skillRef}`,
            };
          }
          const encodedSkillId = encodeURIComponent(parsed.skillId);
          const encodedVersion = encodeURIComponent(parsed.version);
          try {
            const files = await apiRequest(`/skills/${encodedSkillId}/versions/${encodedVersion}/files`);
            const availableFiles = Array.isArray(files) ? files : [];
            const preferredFile = availableFiles.find((file) => file?.path === 'SKILL.md') || availableFiles[0];
            const selectedPath = preferredFile?.path || 'SKILL.md';
            const contentResponse = await apiRequest(`/skills/${encodedSkillId}/versions/${encodedVersion}/files/content`, {
              method: 'POST',
              body: JSON.stringify({ path: selectedPath }),
            });
            return {
              ref: parsed.ref,
              path: selectedPath,
              textContent: String(contentResponse?.text_content || ''),
              error: '',
            };
          } catch (error) {
            return {
              ref: parsed.ref,
              path: null,
              textContent: '',
              error: error?.message || 'Failed to load skill content',
            };
          }
        }));
        if (!cancelled) {
          setSkillContents(loadedSkills);
        }
      } catch (err) {
        if (!cancelled) {
          setPromptError(err.message || 'Failed to load prompt');
          setSkillsError(err.message || 'Failed to load skills');
        }
      } finally {
        if (!cancelled) {
          setPromptLoading(false);
          setSkillsLoading(false);
        }
      }
    };

    loadAiExecutionDetails();
    return () => {
      cancelled = true;
    };
  }, [isAiNode, nodeExecution?.node_execution_id, runId]);

  const retryPublish = useCallback(async () => {
    if (!runId) {
      return;
    }
    setRetryPublishLoading(true);
    try {
      await apiRequest(`/runs/${runId}/publish/retry`, { method: 'POST' });
      message.success('Publish retry requested');
      if (onRunUpdated) {
        await onRunUpdated();
      }
    } catch (err) {
      message.errorFrom(err, 'Failed to retry publish');
    } finally {
      setRetryPublishLoading(false);
    }
  }, [onRunUpdated, runId]);

  const recoverRun = useCallback(async () => {
    if (!runId) {
      return;
    }
    setRecoverRunLoading(true);
    try {
      await apiRequest(`/runs/${runId}/recover`, { method: 'POST' });
      message.success('Run recovery requested');
      if (onRunUpdated) {
        await onRunUpdated();
      }
    } catch (err) {
      message.errorFrom(err, 'Failed to recover run');
    } finally {
      setRecoverRunLoading(false);
    }
  }, [onRunUpdated, runId]);

  useEffect(() => {
    let cancelled = false;
    const loadNodeArtifacts = async () => {
      setNodeArtifacts([]);
      setArtifactsError('');
      setSelectedProducedArtifactKey('');
      setSelectedArtifactContent('');
      setArtifactContentError('');
      setArtifactContentLoading(false);
      if (!isArtifactsTabEligibleNode || !runId || !selectedNodeId || producedArtifacts.length === 0) {
        setArtifactsLoading(false);
        return;
      }
      setArtifactsLoading(true);
      try {
        const list = await apiRequest(`/runs/${runId}/artifacts`);
        if (cancelled) {
          return;
        }
        const filtered = (Array.isArray(list) ? list : []).filter((artifact) => artifact?.node_id === selectedNodeId);
        setNodeArtifacts(filtered);
      } catch (err) {
        if (!cancelled) {
          setArtifactsError(err.message || 'Failed to load artifacts');
        }
      } finally {
        if (!cancelled) {
          setArtifactsLoading(false);
        }
      }
    };
    loadNodeArtifacts();
    return () => {
      cancelled = true;
    };
  }, [isArtifactsTabEligibleNode, producedArtifacts.length, runId, selectedNodeId]);

  const producedArtifactRows = useMemo(() => {
    if (!Array.isArray(producedArtifacts) || producedArtifacts.length === 0) {
      return [];
    }
    return producedArtifacts.map((requirement, index) => {
      const path = normalizePath(requirement?.path);
      const scope = normalizeScope(requirement?.scope);
      const artifact = nodeArtifacts.find((candidate) => (
        normalizeScope(candidate?.scope) === scope
          && pathMatchesDeclaration(candidate?.path, path)
      )) || null;
      return {
        key: `${scope}:${path || `artifact-${index}`}:${index}`,
        index: index + 1,
        path,
        scope,
        required: requirement?.required === true,
        modifiable: requirement?.modifiable === true,
        artifact,
      };
    });
  }, [nodeArtifacts, producedArtifacts]);

  useEffect(() => {
    if (producedArtifactRows.length === 0) {
      setSelectedProducedArtifactKey('');
      return;
    }
    const hasCurrent = producedArtifactRows.some((row) => row.key === selectedProducedArtifactKey);
    if (hasCurrent) {
      return;
    }
    const firstWithArtifact = producedArtifactRows.find((row) => row.artifact);
    setSelectedProducedArtifactKey((firstWithArtifact || producedArtifactRows[0]).key);
  }, [producedArtifactRows, selectedProducedArtifactKey]);

  const selectedProducedArtifactRow = useMemo(
    () => producedArtifactRows.find((row) => row.key === selectedProducedArtifactKey) || null,
    [producedArtifactRows, selectedProducedArtifactKey]
  );

  useEffect(() => {
    let cancelled = false;
    const loadArtifactContent = async () => {
      setSelectedArtifactContent('');
      setArtifactContentError('');
      if (!runId || !selectedProducedArtifactRow?.artifact?.artifact_version_id) {
        setArtifactContentLoading(false);
        return;
      }
      setArtifactContentLoading(true);
      try {
        const response = await apiRequest(
          `/runs/${runId}/artifacts/${selectedProducedArtifactRow.artifact.artifact_version_id}/content`
        );
        if (cancelled) {
          return;
        }
        setSelectedArtifactContent(String(response?.content || ''));
      } catch (err) {
        if (!cancelled) {
          setArtifactContentError(err.message || 'Failed to load artifact content');
        }
      } finally {
        if (!cancelled) {
          setArtifactContentLoading(false);
        }
      }
    };
    loadArtifactContent();
    return () => {
      cancelled = true;
    };
  }, [runId, selectedProducedArtifactRow?.artifact?.artifact_version_id]);

  if (!nodeModel) {
    if (!runId) {
      return (
        <div style={{ padding: 24, color: '#888' }}>
          <Text type="secondary">Select a run to view details</Text>
        </div>
      );
    }

    const publishPhaseVisible = isPublishPhaseVisible(run);
    const directPushErrorHint = run?.publish_mode === 'direct_push'
      ? DIRECT_PUSH_ERROR_HINTS[run?.error_code] || null
      : null;
    const publishStages = [
      {
        key: 'publish',
        label: 'Publish',
        status: publishPhaseVisible ? run?.publish_status : null,
        hint: run?.publish_mode === 'pr' ? 'Prepare final release commit' : 'Prepare final branch commit',
      },
      {
        key: 'push',
        label: 'Push',
        status: publishPhaseVisible ? primaryRunRepository?.push_status : null,
        hint: run?.publish_mode === 'direct_push'
          ? 'Push HEAD directly to target branch'
          : 'Push work branch to remote',
      },
      {
        key: 'pr',
        label: 'Pull Request',
        status: publishPhaseVisible ? primaryRunRepository?.pr_status : null,
        hint: 'Open pull request to target branch',
      },
    ];

    const runTabItems = [
      {
        key: 'run-info',
        label: 'Run Info',
        children: (
          <Descriptions size="small" column={1} bordered>
            <Descriptions.Item label="User Request">
              <span className="node-detail-user-request">
                <span>{formatRunConsoleUserRequest(run?.feature_request)}</span>
                <Button
                  aria-label="Copy full user request"
                  className="node-detail-user-request-copy"
                  disabled={!hasUserRequest}
                  icon={<CopyOutlined />}
                  onClick={copyFullUserRequest}
                  size="small"
                  title="Copy full user request"
                  type="text"
                />
              </span>
            </Descriptions.Item>
            <Descriptions.Item label="Run Status">
              {run?.status ? <StatusTag value={run.status} /> : '—'}
            </Descriptions.Item>
            <Descriptions.Item label="Current Node">
              <span className="mono">{run?.current_node_id || '—'}</span>
            </Descriptions.Item>
            <Descriptions.Item label="Workflow">
              <span className="mono">{run?.flow_canonical_name || '—'}</span>
            </Descriptions.Item>
            <Descriptions.Item label="Target Branch">
              <span className="mono">{run?.target_branch || '—'}</span>
            </Descriptions.Item>
            <Descriptions.Item label="Work Branch">
              <span className="mono">{run?.work_branch || '—'}</span>
            </Descriptions.Item>
            <Descriptions.Item label="Started At">
              <span className="mono">{runStartedAtLabel}</span>
            </Descriptions.Item>
            <Descriptions.Item label="Elapsed">
              <RunElapsed
                startedAt={run?.started_at}
                finishedAt={run?.finished_at}
                active={isRunActive}
              />
            </Descriptions.Item>
            <Descriptions.Item label="Publish Mode">
              {run?.publish_mode ? <StatusTag value={run.publish_mode} /> : '—'}
            </Descriptions.Item>
            <Descriptions.Item label="ACP Process">
              {run?.acp_process_status ? <StatusTag value={run.acp_process_status} /> : '—'}
            </Descriptions.Item>
            <Descriptions.Item label="ACP Command">
              <span className="mono">{run?.acp_process_command || '—'}</span>
            </Descriptions.Item>
            <Descriptions.Item label="ACP PID">
              <span className="mono">{run?.acp_process_pid || '—'}</span>
            </Descriptions.Item>
            {run?.status === 'crashed' && (
              <Descriptions.Item label="Recovery">
                <Button type="primary" onClick={recoverRun} loading={recoverRunLoading}>
                  Recover run
                </Button>
              </Descriptions.Item>
            )}
            {run?.error_code && (
              <Descriptions.Item label="Error Code">
                <span className="mono">{run.error_code}</span>
              </Descriptions.Item>
            )}
            {run?.error_message && (
              <Descriptions.Item label="Error Message">
                {run.error_message}
              </Descriptions.Item>
            )}
          </Descriptions>
        ),
      },
      ...(run?.status === 'human_takeover' ? [{
        key: 'takeover',
        label: 'Takeover',
        children: (
          <Descriptions size="small" column={1} bordered>
            <Descriptions.Item label="Branch">
              <span className="mono">{takeoverPayload.takeover_branch || '—'}</span>
            </Descriptions.Item>
            <Descriptions.Item label="Base HEAD">
              <span className="mono">{takeoverPayload.takeover_base_head_sha || '—'}</span>
            </Descriptions.Item>
            <Descriptions.Item label="Started By">
              <span className="mono">{takeoverPayload.takeover_started_by || '—'}</span>
            </Descriptions.Item>
            <Descriptions.Item label="Started At">
              <span className="mono">{formatDateTime(takeoverPayload.takeover_started_at)}</span>
            </Descriptions.Item>
          </Descriptions>
        ),
      }] : []),
      {
        key: 'publish',
        label: 'Publish',
        children: (
          <div className="publish-tab-layout">
            <Card className="publish-hero-card" bordered={false}>
              <div className="publish-hero-head">
                <div>
                  <Text className="publish-eyebrow">Delivery</Text>
                  <Title level={4} className="publish-hero-title">{publishHeadline(run)}</Title>
                  <Text type="secondary">{publishSubtitle(run)}</Text>
                </div>
                <Space wrap size={[8, 8]} className="publish-hero-tags">
                  <StatusTag value={run?.publish_mode} />
                  {publishPhaseVisible && <StatusTag value={run?.publish_status} />}
                  {run?.status === 'publish_failed' && (
                    <Button type="primary" onClick={retryPublish} loading={retryPublishLoading}>
                      Retry publish
                    </Button>
                  )}
                </Space>
              </div>
              <Row gutter={[10, 10]} className="publish-meta-grid">
                <Col xs={24} md={12} xl={6}>
                  <div className="publish-meta-card">
                    <Text className="publish-meta-label">Work branch</Text>
                    <div className="publish-meta-value mono">{run?.work_branch || '—'}</div>
                  </div>
                </Col>
                <Col xs={24} md={12} xl={6}>
                  <div className="publish-meta-card">
                    <Text className="publish-meta-label">PR strategy</Text>
                    <div className="publish-meta-value">{run?.pr_commit_strategy || '—'}</div>
                  </div>
                </Col>
                <Col xs={24} md={12} xl={6}>
                  <div className="publish-meta-card">
                    <Text className="publish-meta-label">Final commit</Text>
                    <div className="publish-meta-value mono">{shortSha(publishCommitSha)}</div>
                  </div>
                </Col>
                <Col xs={24} md={12} xl={6}>
                  <div className="publish-meta-card">
                    <Text className="publish-meta-label">PR</Text>
                    <div className="publish-meta-value">
                      {publishPrNumber ? `#${publishPrNumber}` : '—'}
                    </div>
                  </div>
                </Col>
              </Row>
            </Card>

            <Row gutter={[10, 10]}>
              {publishStages.map((stage) => (
                <Col xs={24} lg={8} key={stage.key}>
                  <div className={`publish-stage-card ${publishStageClass(stage.status)}`}>
                    <div className="publish-stage-head">
                      <span className="publish-stage-icon">{publishStageIcon(stage.key, stage.status)}</span>
                      <div>
                        <div className="publish-stage-label">{stage.label}</div>
                        <Text className="publish-stage-hint">{stage.hint}</Text>
                      </div>
                    </div>
                    <div className="publish-stage-footer">
                      {stage.status ? <StatusTag value={stage.status} /> : <Text type="secondary">Not started</Text>}
                    </div>
                  </div>
                </Col>
              ))}
            </Row>

            {publishPrUrl && (
              <Card size="small" className="publish-link-card">
                <Space size={8} wrap>
                  <LinkOutlined />
                  <Text strong>Pull request:</Text>
                  <a href={publishPrUrl} target="_blank" rel="noreferrer" className="publish-pr-link">{publishPrUrl}</a>
                </Space>
              </Card>
            )}

            {(run?.publish_error_step || run?.error_message) && (
              <Card size="small" className="publish-error-card">
                <Space direction="vertical" size={6} style={{ width: '100%' }}>
                  <Text strong className="publish-error-title">Publish diagnostics</Text>
                  <Text>
                    <Text strong>Step:</Text> {run?.publish_error_step || '—'}
                  </Text>
                  {directPushErrorHint && (
                    <Text type="warning">{directPushErrorHint}</Text>
                  )}
                  <pre className="code-block publish-error-message">{run?.error_message || 'No error message'}</pre>
                </Space>
              </Card>
            )}

            <Collapse
              size="small"
              items={[
                {
                  key: 'technical',
                  label: 'Technical details',
                  children: (
                    <Descriptions bordered size="small" column={1}>
                      <Descriptions.Item label="Work branch">{run?.work_branch || '—'}</Descriptions.Item>
                      <Descriptions.Item label="Repository">{primaryRunRepository?.alias || '—'}</Descriptions.Item>
                      <Descriptions.Item label="Publish mode">{run?.publish_mode || '—'}</Descriptions.Item>
                      <Descriptions.Item label="PR commit strategy">{run?.pr_commit_strategy || '—'}</Descriptions.Item>
                      <Descriptions.Item label="Publish error step">{run?.publish_error_step || '—'}</Descriptions.Item>
                      <Descriptions.Item label="Final commit SHA">{publishCommitSha || '—'}</Descriptions.Item>
                      <Descriptions.Item label="PR URL">
                        {publishPrUrl ? (
                          <a href={publishPrUrl} target="_blank" rel="noreferrer">{publishPrUrl}</a>
                        ) : '—'}
                      </Descriptions.Item>
                      <Descriptions.Item label="PR number">{publishPrNumber ?? '—'}</Descriptions.Item>
                    </Descriptions>
                  ),
                },
              ]}
            />
          </div>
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
                { title: 'Updated', dataIndex: 'updated_at', render: (value) => value ? new Date(value).toLocaleString() : '—' },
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
                { title: 'HTTP', dataIndex: 'http_status', render: (value) => value ?? '—' },
                { title: 'Error', dataIndex: 'error', ellipsis: true, render: (value) => value || '—' },
                { title: 'Fired', dataIndex: 'fired_at', render: (value) => value ? new Date(value).toLocaleString() : '—' },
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

  const configTab = (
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
      {(executionContext.length > 0 || producedArtifacts.length > 0 || configuredSkillRefs.length > 0 || configuredSubagentRefs.length > 0) && (
        <div className="node-detail-config-meta">
          {executionContext.length > 0 && (
            <div>
              <Text strong>Execution Context</Text>
              <Table
                size="small"
                bordered
                pagination={false}
                scroll={{ x: 780 }}
                style={{ marginTop: 6 }}
                dataSource={executionContextRows}
                columns={[
                  {
                    title: '#',
                    dataIndex: 'index',
                    key: 'index',
                    width: 48,
                    render: (value) => <span className="mono">{value}</span>,
                  },
                  {
                    title: 'Type',
                    dataIndex: 'type',
                    key: 'type',
                    width: 140,
                    render: (value) => renderExecutionContextValue(value, { mono: true }),
                  },
                  {
                    title: 'Path',
                    dataIndex: 'path',
                    key: 'path',
                    render: (value) => renderExecutionContextValue(value, { mono: true }),
                  },
                  {
                    title: 'Scope',
                    dataIndex: 'scope',
                    key: 'scope',
                    width: 96,
                    render: (value) => renderExecutionContextValue(value, { mono: true }),
                  },
                  {
                    title: 'Source node',
                    dataIndex: 'sourceNodeId',
                    key: 'sourceNodeId',
                    width: 150,
                    render: (value) => renderExecutionContextValue(value, { mono: true }),
                  },
                  {
                    title: 'Required',
                    dataIndex: 'required',
                    key: 'required',
                    width: 90,
                    render: (value) => renderExecutionContextValue(value),
                  },
                  {
                    title: 'Transfer mode',
                    dataIndex: 'transferMode',
                    key: 'transferMode',
                    width: 130,
                    render: (value, row) => (value !== null && value !== undefined && value !== ''
                      ? <Tag>{value}</Tag>
                      : renderExecutionContextValue(row.raw)),
                  },
                ]}
              />
            </div>
          )}
          {producedArtifacts.length > 0 && (
            <div>
              <Text strong>Produced Artifacts</Text>
              <ul style={{ margin: '4px 0 0', paddingLeft: 20 }}>
                {producedArtifacts.map((a, i) => (
                  <li key={i}>
                    <Text code>{a.artifact_key || a.artifactKey}</Text>
                    {a.path && <Text type="secondary"> → {a.path}</Text>}
                  </li>
                ))}
              </ul>
            </div>
          )}
          {configuredSkillRefs.length > 0 && (
            <div>
              <Text strong>Skill Refs</Text>
              <ul style={{ margin: '4px 0 0', paddingLeft: 20 }}>
                {configuredSkillRefs.map((skillRef) => (
                  <li key={skillRef}>
                    <Text code>{skillRef}</Text>
                  </li>
                ))}
              </ul>
            </div>
          )}
          {configuredSubagentRefs.length > 0 && (
            <div>
              <Text strong>Subagent Refs</Text>
              <ul style={{ margin: '4px 0 0', paddingLeft: 20 }}>
                {configuredSubagentRefs.map((subagentRef) => (
                  <li key={subagentRef}>
                    <Text code>{subagentRef}</Text>
                  </li>
                ))}
              </ul>
            </div>
          )}
        </div>
      )}
    </div>
  );

  const promptTab = !isAiNode ? (
    <div className="node-detail-tab-fill node-detail-tab-centered">
      <Text type="secondary">Prompt is available only for AI nodes.</Text>
    </div>
  ) : !nodeExecution ? (
    <div className="node-detail-tab-fill node-detail-tab-centered">
      <Text type="secondary">No execution yet</Text>
    </div>
  ) : promptLoading ? (
    <div className="node-detail-tab-fill node-detail-tab-centered">
      <Spin />
    </div>
  ) : promptError ? (
    <div className="node-detail-tab-fill node-detail-tab-centered">
      <Text type="danger">{promptError}</Text>
    </div>
  ) : renderedPrompt ? (
    <div className="node-detail-editor-fill">
      <Editor
        height="100%"
        language="markdown"
        value={renderedPrompt}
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

  const logTab = nodeExecution ? (
    <div className="node-detail-tab-fill">
      <LogViewer runId={runId} nodeExecutionId={nodeExecution.node_execution_id} monacoTheme={monacoTheme} />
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
    && nodeExecution?.effective_model
    && requestedNodeModel
    && nodeExecution.effective_model !== requestedNodeModel;

  const infoTab = nodeExecution ? (
    <div className="node-detail-info-tab">
      <Descriptions size="small" column={1} bordered>
        <Descriptions.Item label="Status">
          <Tag color={STATUS_COLORS[status] || 'default'}>{status}</Tag>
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
              {showModelFallback && <Tag color="warning">fallback from {requestedNodeModel}</Tag>}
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
        <div className="node-detail-skills-section">
          <Text strong>Skills used in this execution</Text>
          {skillsLoading && <Spin size="small" />}
          {!skillsLoading && skillsError && <Text type="danger">{skillsError}</Text>}
          {!skillsLoading && !skillsError && executionSkillRefs.length === 0 && (
            <Text type="secondary">No skills were attached to this AI node execution.</Text>
          )}
          {!skillsLoading && !skillsError && executionSubagentRefs.length > 0 && (
            <div>
              <Text strong>Subagents used in this execution</Text>
              <ul style={{ margin: '4px 0 0', paddingLeft: 20 }}>
                {executionSubagentRefs.map((subagentRef) => (
                  <li key={subagentRef}>
                    <Text code>{subagentRef}</Text>
                  </li>
                ))}
              </ul>
            </div>
          )}
          {!skillsLoading && !skillsError && skillContents.length > 0 && (
            <Collapse
              className="node-detail-skills-collapse"
              size="small"
              items={skillContents.map((skill, index) => ({
                key: `${skill.ref}-${index}`,
                label: (
                  <Space size={8} wrap>
                    <Text code>{skill.ref}</Text>
                    {skill.path && <Text type="secondary">{skill.path}</Text>}
                  </Space>
                ),
                children: skill.error ? (
                  <Text type="danger">{skill.error}</Text>
                ) : (
                  <div className="node-detail-skill-content">
                    <Editor
                      height="100%"
                      language="markdown"
                      value={skill.textContent || '(empty)'}
                      beforeMount={configureMonacoThemes}
                      theme={monacoTheme}
                      options={{ readOnly: true, minimap: { enabled: false }, scrollBeyondLastLine: false, wordWrap: 'on' }}
                    />
                  </div>
                ),
              }))}
            />
          )}
        </div>
      )}
    </div>
  ) : (
    <Text type="secondary">No execution yet</Text>
  );

  const summaryTab = !nodeExecution ? (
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

  const auditTab = nodeExecution ? (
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

  const artifactsTab = (
    <div className="node-detail-tab-fill">
      <div className="node-detail-artifacts-layout">
        <div className="node-detail-artifacts-list">
          {artifactsLoading ? (
            <div className="node-detail-tab-fill node-detail-tab-centered">
              <Spin />
            </div>
          ) : (
            <Table
              size="small"
              bordered
              pagination={false}
              rowKey="key"
              dataSource={producedArtifactRows}
              rowClassName={(row) => (row.key === selectedProducedArtifactKey ? 'node-detail-artifact-row-selected' : '')}
              onRow={(row) => ({
                onClick: () => setSelectedProducedArtifactKey(row.key),
              })}
              columns={[
                {
                  title: '#',
                  dataIndex: 'index',
                  key: 'index',
                  width: 44,
                  render: (value) => <span className="mono">{value}</span>,
                },
                {
                  title: 'Path',
                  dataIndex: 'path',
                  key: 'path',
                  render: (value) => <span className="mono">{value || '—'}</span>,
                },
                {
                  title: 'Scope',
                  dataIndex: 'scope',
                  key: 'scope',
                  width: 88,
                  render: (value) => <Tag>{value}</Tag>,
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
          {!artifactsLoading && artifactsError && (
            <Text type="danger">{artifactsError}</Text>
          )}
        </div>
        <div className="node-detail-artifacts-content">
          {!selectedProducedArtifactRow ? (
            <div className="node-detail-tab-fill node-detail-tab-centered">
              <Text type="secondary">Select a produced artifact</Text>
            </div>
          ) : !selectedProducedArtifactRow.artifact ? (
            <div className="node-detail-tab-fill node-detail-tab-centered">
              <Text type="secondary">No materialized content for selected declaration yet.</Text>
            </div>
          ) : artifactContentLoading ? (
            <div className="node-detail-tab-fill node-detail-tab-centered">
              <Spin />
            </div>
          ) : artifactContentError ? (
            <div className="node-detail-tab-fill node-detail-tab-centered">
              <Text type="danger">{artifactContentError}</Text>
            </div>
          ) : (
            <>
              <Space size={12} wrap style={{ marginBottom: 8 }}>
                <Text type="secondary">Key: <span className="mono">{selectedProducedArtifactRow.artifact.artifact_key}</span></Text>
                <Text type="secondary">Version: <span className="mono">v{selectedProducedArtifactRow.artifact.version_no}</span></Text>
                <Text type="secondary">Size: {selectedProducedArtifactRow.artifact.size_bytes
                  ? `${selectedProducedArtifactRow.artifact.size_bytes} B`
                  : '—'}
                </Text>
              </Space>
              <div className="node-detail-editor-fill">
                <Editor
                  height="100%"
                  language={detectLanguage(selectedProducedArtifactRow.artifact.path)}
                  value={selectedArtifactContent}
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

  const detailTabItems = [
    { key: 'config', label: 'Node Instruction', children: configTab },
    { key: 'prompt', label: 'Prompt', children: promptTab },
    ...(isArtifactsTabEligibleNode && producedArtifactRows.length > 0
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
export default memo(NodeDetailPanel);
