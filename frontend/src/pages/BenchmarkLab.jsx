import React, { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import {
  Badge, Button, Card, Collapse, Drawer, Dropdown, Empty, Input, List, Modal, Segmented, Select, Space, Spin, Tag, Tabs, Tree, Typography, message,
} from 'antd';
import {
  CompressOutlined,
  CheckCircleOutlined, CloseCircleOutlined,
  DownOutlined, EyeInvisibleOutlined, EyeOutlined, ExperimentOutlined,
  ExpandOutlined,
  MinusCircleOutlined, PlayCircleOutlined, RedoOutlined, ReloadOutlined,
} from '@ant-design/icons';
import { useParams } from 'react-router-dom';
import Editor from '@monaco-editor/react';
import { v4 as uuidv4 } from 'uuid';
import { apiRequest } from '../api/request.js';
import { useThemeMode } from '../theme/ThemeContext.jsx';
import { configureMonacoThemes, getMonacoThemeName } from '../utils/monacoTheme.js';
import { toRussianError } from '../utils/errorMessages.js';
import LiveGraph from '../components/run/LiveGraph.jsx';
import { useRunPolling } from '../hooks/useRunPolling.js';

const { Text, Title } = Typography;
const BENCHMARK_LAB_PANELS = [
  { key: 'versions', label: 'Versions' },
  { key: 'runs', label: 'Runs' },
  { key: 'workbench', label: 'Workbench' },
  { key: 'info', label: 'Run Info' },
  { key: 'verdict', label: 'Review Verdict' },
];
const FILE_FILTER_OPTIONS = [
  { label: 'Different', value: 'different' },
  { label: 'All', value: 'all' },
  { label: 'Same', value: 'same' },
];
const ACTIVE_BENCHMARK_RUN_STATUSES = ['CREATED', 'RUNNING', 'WAITING_COMPARISON', 'WAITING_GATE', 'WAITING_PUBLISH', 'PUBLISH_FAILED'];
const BENCH_LAB_RUN_CHIP_COLORS = {
  completed: '#16a34a',
  pending: '#94a3b8',
  rerun: '#4f46e5',
};

function formatBenchmarkVerdictLabel(verdict, run) {
  const hasArtifactB = Boolean(run?.artifact_id_b);
  if (verdict === 'SKILL_USEFUL') return hasArtifactB ? `Run A better (${run?.artifact_id || 'A'})` : 'Skill useful';
  if (verdict === 'SKILL_NOT_HELPFUL') return hasArtifactB ? `Run B better (${run?.artifact_id_b || 'B'})` : 'Skill not helpful';
  if (verdict === 'NEUTRAL') return hasArtifactB ? 'Tie / Skip' : 'Neutral / Skip';
  return verdict || '—';
}

function formatDate(value) {
  if (!value) return '—';
  try {
    return new Intl.DateTimeFormat('ru-RU', { dateStyle: 'short', timeStyle: 'short' }).format(new Date(value));
  } catch (_) {
    return String(value);
  }
}

function formatStatus(s) {
  return (s || '').replace(/_/g, ' ').replace(/\b\w/g, (c) => c.toUpperCase());
}

function verdictColor(verdict) {
  if (!verdict) return 'default';
  if (verdict === 'SKILL_USEFUL') return 'success';
  if (verdict === 'SKILL_NOT_HELPFUL') return 'error';
  return 'default';
}

function benchmarkRunStatusColor(status) {
  const normalized = String(status || '').toUpperCase();
  if (normalized === 'COMPLETED') return 'success';
  if (normalized === 'FAILED') return 'error';
  if (normalized === 'RUNNING' || normalized === 'CREATED') return 'processing';
  if (normalized === 'WAITING_COMPARISON' || normalized === 'WAITING_GATE' || normalized === 'WAITING_PUBLISH') return 'warning';
  if (normalized === 'PUBLISH_FAILED') return 'error';
  return 'default';
}

function shortId(id) {
  if (!id) return '—';
  return String(id).slice(0, 8);
}

function formatWithoutArtifactShort(artifactType) {
  if (artifactType === 'SKILL') return 'w/o skill';
  if (artifactType === 'RULE') return 'w/o rule';
  return 'w/o artifact';
}

function formatNoArtifactLabel(artifactType) {
  if (artifactType === 'SKILL') return 'no skill';
  if (artifactType === 'RULE') return 'no rule';
  return 'no artifact';
}

function normalizeId(value) {
  const text = String(value || '').trim();
  return text ? text.toLowerCase() : null;
}

function isCommentForRun(commentRunId, runRef, benchmarkRunId) {
  const commentId = normalizeId(commentRunId);
  if (!commentId) return true;
  const runId = normalizeId(runRef);
  const benchId = normalizeId(benchmarkRunId);
  if (runId && commentId === runId) return true;
  if (benchId && commentId === benchId) return true;
  return false;
}

function normalizeLineComments(value) {
  if (!Array.isArray(value)) return [];
  return value.reduce((acc, item) => {
    const path = String(item?.path || '').trim();
    const side = String(item?.side || '').toUpperCase();
    const benchmarkRunId = normalizeId(item?.benchmark_run_id);
    const runIdRaw = normalizeId(item?.run_id);
    const runId = runIdRaw && runIdRaw !== benchmarkRunId ? runIdRaw : null;
    const line = Number(item?.line || 0);
    const text = String(item?.text || '').trim();
    if (!path || (side !== 'A' && side !== 'B') || !Number.isInteger(line) || line < 1 || !text) {
      return acc;
    }
    acc.push({
      id: item?.id ? String(item.id) : `${benchmarkRunId || 'benchmark'}:${runId || side}:${path}:${line}`,
      benchmark_run_id: benchmarkRunId,
      run_id: runId,
      path,
      side,
      line,
      text,
      created_at: item?.created_at || new Date().toISOString(),
    });
    return acc;
  }, []);
}

function parseLineCommentsJson(raw) {
  if (typeof raw !== 'string' || raw.trim() === '') {
    return [];
  }
  try {
    return normalizeLineComments(JSON.parse(raw));
  } catch {
    return [];
  }
}

function toLineCommentsJson(comments) {
  return JSON.stringify(normalizeLineComments(comments));
}

function parseMajor(version) {
  if (!version) return null;
  const [major] = String(version).split('.');
  const parsed = Number.parseInt(major, 10);
  return Number.isFinite(parsed) ? parsed : null;
}

function isUuidLike(value) {
  return /^[0-9a-f]{8}-[0-9a-f]{4}-[1-5][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i.test(String(value || '').trim());
}

function resolveReadableVersion(artifactVersion) {
  if (!artifactVersion) return '';
  const direct = String(
    artifactVersion.version_display
    || artifactVersion.version_label
    || artifactVersion.version
    || '',
  ).trim();
  if (direct && !isUuidLike(direct)) {
    return direct;
  }
  const canonical = String(artifactVersion.canonical_name || '').trim();
  if (canonical.includes('@')) {
    const fromCanonical = canonical.split('@').pop()?.trim();
    if (fromCanonical) {
      return fromCanonical;
    }
  }
  return direct || '';
}

function resolveVersionLabelById(versions, versionId) {
  if (!versionId) return null;
  const normalizedId = String(versionId);
  const version = (versions || []).find((item) => String(item.version_id || '') === normalizedId);
  return resolveReadableVersion(version) || null;
}

function resolveEffectiveVersionId(selectedVersionId, versions) {
  const normalizedSelected = selectedVersionId ? String(selectedVersionId) : null;
  if (normalizedSelected) {
    const exists = (versions || []).some((item) => String(item.version_id || '') === normalizedSelected);
    if (exists) {
      return normalizedSelected;
    }
  }
  const latest = (versions || []).find((item) => item?.version_id);
  return latest?.version_id || null;
}

function detectLanguage(path) {
  if (!path) return 'plaintext';
  const lower = path.toLowerCase();
  if (lower.endsWith('.md') || lower.endsWith('.markdown')) return 'markdown';
  if (lower.endsWith('.java')) return 'java';
  if (lower.endsWith('.kt')) return 'kotlin';
  if (lower.endsWith('.js') || lower.endsWith('.jsx')) return 'javascript';
  if (lower.endsWith('.ts') || lower.endsWith('.tsx')) return 'typescript';
  if (lower.endsWith('.json')) return 'json';
  if (lower.endsWith('.yml') || lower.endsWith('.yaml')) return 'yaml';
  if (lower.endsWith('.xml')) return 'xml';
  if (lower.endsWith('.html')) return 'html';
  if (lower.endsWith('.css') || lower.endsWith('.scss')) return 'css';
  if (lower.endsWith('.sql')) return 'sql';
  if (lower.endsWith('.sh')) return 'shell';
  if (lower.endsWith('.py')) return 'python';
  return 'plaintext';
}

function toTreeData(files) {
  const root = {};
  files.forEach((file) => {
    const parts = String(file.path || '').split('/').filter(Boolean);
    if (parts.length === 0) return;
    let node = root;
    parts.forEach((part, index) => {
      if (!node[part]) node[part] = { __children: {}, __path: null };
      if (index === parts.length - 1) node[part].__path = file.path;
      node = node[part].__children;
    });
  });

  const buildNodes = (obj, prefix = '') => Object.keys(obj)
    .sort((a, b) => a.localeCompare(b))
    .map((name) => {
      const item = obj[name];
      const key = item.__path || `${prefix}/${name}`;
      const children = buildNodes(item.__children, key);
      return {
        key,
        title: name,
        children: children.length > 0 ? children : undefined,
        isLeaf: !!item.__path,
      };
    });

  return buildNodes(root);
}

function formatBytes(value) {
  const size = Number(value || 0);
  if (!Number.isFinite(size) || size <= 0) {
    return '0 B';
  }
  if (size < 1024) {
    return `${size} B`;
  }
  const units = ['KB', 'MB', 'GB'];
  let current = size / 1024;
  let idx = 0;
  while (current >= 1024 && idx < units.length - 1) {
    current /= 1024;
    idx += 1;
  }
  return `${current.toFixed(current >= 10 || idx === 0 ? 1 : 2)} ${units[idx]}`;
}

function isFileDifferent(file) {
  if (!file) return false;
  const existsA = Boolean(file.exists_a);
  const existsB = Boolean(file.exists_b);
  if (existsA !== existsB) return true;
  if (!existsA && !existsB) return false;

  const binaryA = Boolean(file.binary_a);
  const binaryB = Boolean(file.binary_b);
  if (binaryA !== binaryB) return true;
  if (binaryA && binaryB) {
    return Number(file.size_bytes_a || 0) !== Number(file.size_bytes_b || 0);
  }

  const contentA = String(file.content_a || '');
  const contentB = String(file.content_b || '');
  return contentA !== contentB;
}

function resolvePortalContainer() {
  if (typeof document === 'undefined') {
    return null;
  }
  return document.fullscreenElement || document.body;
}

export default function BenchmarkLab() {
  const { caseId } = useParams();
  const { isDark } = useThemeMode();

  const [benchCase, setBenchCase] = useState(null);
  const [runs, setRuns] = useState([]);
  const [selectedRunId, setSelectedRunId] = useState(null);
  const [selectedRun, setSelectedRun] = useState(null);
  const [fileComparison, setFileComparison] = useState([]);
  const [projects, setProjects] = useState([]);
  const [runtimeCodingAgent, setRuntimeCodingAgent] = useState(null);
  const [versionsA, setVersionsA] = useState([]);
  const [versionsB, setVersionsB] = useState([]);
  const [skillContentA, setSkillContentA] = useState(null);
  const [skillContentB, setSkillContentB] = useState(null);
  const [resourceVersionA, setResourceVersionA] = useState(0);
  const [resourceVersionB, setResourceVersionB] = useState(0);
  const [artifactMetaA, setArtifactMetaA] = useState(null);
  const [artifactMetaB, setArtifactMetaB] = useState(null);
  const [dirtyA, setDirtyA] = useState(false);
  const [dirtyB, setDirtyB] = useState(false);
  const [savingDraftA, setSavingDraftA] = useState(false);
  const [savingDraftB, setSavingDraftB] = useState(false);
  const [loading, setLoading] = useState(false);
  const [starting, setStarting] = useState(false);
  const [centerTab, setCenterTab] = useState('graph');
  const [graphArm, setGraphArm] = useState('A');
  const [visiblePanels, setVisiblePanels] = useState(['versions', 'runs', 'workbench', 'info', 'verdict']);
  const [isWorkbenchFullscreen, setIsWorkbenchFullscreen] = useState(false);
  const [portalContainer, setPortalContainer] = useState(() => resolvePortalContainer());
  const [configDialogOpen, setConfigDialogOpen] = useState(false);
  const [resultsSelectedFilePath, setResultsSelectedFilePath] = useState(null);
  const [resultsFileFilter, setResultsFileFilter] = useState('different');
  const [runVersionSelections, setRunVersionSelections] = useState({});
  const [reviewPanelOpen, setReviewPanelOpen] = useState(false);
  const [submittingVerdict, setSubmittingVerdict] = useState(false);
  const [reviewComment, setReviewComment] = useState('');
  const [lineComments, setLineComments] = useState([]);
  const [lineCommentDraft, setLineCommentDraft] = useState(null);
  const [contextMenuState, setContextMenuState] = useState({
    open: false,
    x: 0,
    y: 0,
    side: null,
    line: null,
    path: null,
  });

  // Form state
  const [instruction, setInstruction] = useState('');
  const [versionAId, setVersionAId] = useState(null);
  const [versionBId, setVersionBId] = useState(null);
  const [projectId, setProjectId] = useState(null);
  const [codingAgent, setCodingAgent] = useState(null);

  const editorRefs = useRef({ A: null, B: null });
  const monacoRefs = useRef({ A: null, B: null });
  const decorationIdsRef = useRef({ A: [], B: [] });
  const contextMenuListenerRef = useRef({ A: null, B: null });
  const mouseDownListenerRef = useRef({ A: null, B: null });
  const selectedFilePathRef = useRef(null);
  const runStatusRef = useRef(null);
  const workbenchPanelRef = useRef(null);

  const monacoTheme = getMonacoThemeName(isDark);
  const selectedRuntimeRunId = useMemo(() => {
    if (!selectedRun) return null;
    if (graphArm === 'B' && selectedRun.run_b_id) return selectedRun.run_b_id;
    return selectedRun.run_a_id || selectedRun.run_b_id || null;
  }, [selectedRun, graphArm]);
  const {
    run: graphRuntimeRun,
    nodeExecutions: graphNodeExecutions,
    isActive: graphRunIsActive,
  } = useRunPolling(selectedRuntimeRunId);

  function handleEditorMount(editor, monaco) {
    configureMonacoThemes(monaco);
    monaco.editor.setTheme(monacoTheme);
    editor.onKeyDown((event) => {
      event.stopPropagation();
    });
  }

  const loadVersions = useCallback(async (bc) => {
    if (!bc) return;
    const typeA = bc.artifact_type;
    const idA = bc.artifact_id;
    const idB = bc.artifact_id_b;
    if (typeA && idA) {
      try {
        const endpoint = typeA === 'SKILL' ? `/skills/${encodeURIComponent(idA)}/versions` : `/rules/${encodeURIComponent(idA)}/versions`;
        const data = await apiRequest(endpoint);
        setVersionsA(Array.isArray(data) ? data : []);
      } catch (_) {
        setVersionsA([]);
      }
    }
    if (typeA && idB) {
      try {
        const endpoint = typeA === 'SKILL' ? `/skills/${encodeURIComponent(idB)}/versions` : `/rules/${encodeURIComponent(idB)}/versions`;
        const data = await apiRequest(endpoint);
        setVersionsB(Array.isArray(data) ? data : []);
      } catch (_) {
        setVersionsB([]);
      }
    }
  }, []);

  const load = useCallback(async () => {
    setLoading(true);
    try {
      const [casesData, runsData, projectsData, settingsData] = await Promise.all([
        apiRequest('/benchmark/cases'),
        apiRequest(`/benchmark/cases/${caseId}/runs`),
        apiRequest('/projects'),
        apiRequest('/settings/runtime'),
      ]);
      const bc = (casesData || []).find((c) => c.id === caseId);
      setBenchCase(bc || null);
      const sortedRuns = Array.isArray(runsData)
        ? [...runsData].sort((a, b) => String(b.created_at || '').localeCompare(String(a.created_at || '')))
        : [];
      setRuns(sortedRuns);
      setProjects(Array.isArray(projectsData) ? projectsData : []);
      setRuntimeCodingAgent(settingsData?.coding_agent || null);
      if (bc) {
        setInstruction(bc.instruction || '');
        setProjectId(bc.project_id || null);
        setCodingAgent(settingsData?.coding_agent || null);
        setVersionAId(null);
        setVersionBId(null);
        await loadVersions(bc);
      }
      const runExistsInCase = sortedRuns.some((run) => run.id === selectedRunId);
      if (!runExistsInCase) {
        setSelectedRunId(sortedRuns.length > 0 ? sortedRuns[0].id : null);
      }
    } catch (err) {
      message.error(err.message || 'Failed to load');
    } finally {
      setLoading(false);
    }
  }, [caseId, selectedRunId, loadVersions]);

  useEffect(() => {
    setSelectedRunId(null);
    setSelectedRun(null);
    setFileComparison([]);
    setSkillContentA(null);
    setSkillContentB(null);
    setArtifactMetaA(null);
    setArtifactMetaB(null);
    setDirtyA(false);
    setDirtyB(false);
    setResourceVersionA(0);
    setResourceVersionB(0);
    setResultsSelectedFilePath(null);
    setResultsFileFilter('different');
    setRunVersionSelections({});
    load();
  }, [caseId]);

  const loadRun = useCallback(async (runId) => {
    if (!runId) return;
    try {
      const run = await apiRequest(`/benchmark/runs/${runId}`);
      setSelectedRun(run);
      if (run.status === 'WAITING_COMPARISON' || run.status === 'COMPLETED') {
        try {
          const fc = await apiRequest(`/benchmark/runs/${runId}/file-comparison`);
          setFileComparison(fc?.files || []);
        } catch (_) {
          setFileComparison([]);
        }
      } else {
        setFileComparison([]);
      }
      setResultsSelectedFilePath(null);
    } catch (err) {
      message.error(err.message || 'Failed to load run');
    }
  }, []);

  useEffect(() => {
    if (selectedRunId) loadRun(selectedRunId);
  }, [selectedRunId, loadRun]);

  useEffect(() => {
    setGraphArm('A');
  }, [selectedRunId]);

  useEffect(() => {
    if (graphArm === 'B' && !selectedRun?.run_b_id) {
      setGraphArm('A');
    }
  }, [graphArm, selectedRun?.run_b_id]);

  useEffect(() => {
    if (!selectedRunId || !selectedRun) return undefined;
    if (selectedRun.status !== 'RUNNING') return undefined;
    const timer = setInterval(() => loadRun(selectedRunId), 5000);
    return () => clearInterval(timer);
  }, [selectedRunId, selectedRun?.status, loadRun]);

  useEffect(() => {
    runStatusRef.current = String(selectedRun?.status || '').toUpperCase();
    setReviewComment(String(selectedRun?.review_comment || ''));
    setLineComments(parseLineCommentsJson(selectedRun?.line_comments_json));
    setContextMenuState((prev) => (prev.open ? { ...prev, open: false } : prev));
    setLineCommentDraft(null);
  }, [selectedRun?.id, selectedRun?.status, selectedRun?.review_comment, selectedRun?.line_comments_json]);

  useEffect(() => {
    selectedFilePathRef.current = resultsSelectedFilePath || null;
  }, [resultsSelectedFilePath]);

  const loadArtifactContent = useCallback(async ({
    type,
    id,
    versionId,
    versions,
    setContent,
    setMeta,
    setResourceVersion,
    setDirty,
  }) => {
    if (!type || !id) {
      setContent(null);
      setMeta(null);
      setResourceVersion(0);
      setDirty(false);
      return;
    }
    const selectedVersion = resolveVersionLabelById(versions, versionId);
    const endpointBase = type === 'SKILL' ? '/skills' : '/rules';
    const endpoint = selectedVersion
      ? `${endpointBase}/${encodeURIComponent(id)}/versions/${encodeURIComponent(selectedVersion)}`
      : `${endpointBase}/${encodeURIComponent(id)}`;
    try {
      const data = await apiRequest(endpoint);
      setContent(data?.skill_markdown || data?.rule_markdown || data?.description || '');
      setMeta(data || null);
      setResourceVersion(data?.resource_version ?? 0);
      setDirty(false);
    } catch (_) {
      setContent(null);
      setMeta(null);
      setResourceVersion(0);
      setDirty(false);
    }
  }, []);

  // Load artifact content for Edit A/B tabs.
  useEffect(() => {
    if (!benchCase) return;
    loadArtifactContent({
      type: benchCase.artifact_type,
      id: benchCase.artifact_id,
      versionId: versionAId,
      versions: versionsA,
      setContent: setSkillContentA,
      setMeta: setArtifactMetaA,
      setResourceVersion: setResourceVersionA,
      setDirty: setDirtyA,
    });
    loadArtifactContent({
      type: benchCase.artifact_type,
      id: benchCase.artifact_id_b,
      versionId: versionBId,
      versions: versionsB,
      setContent: setSkillContentB,
      setMeta: setArtifactMetaB,
      setResourceVersion: setResourceVersionB,
      setDirty: setDirtyB,
    });
  }, [
    benchCase,
    versionAId,
    versionBId,
    versionsA,
    versionsB,
    loadArtifactContent,
  ]);

  const buildRunOverridesPayload = useCallback(() => ({
    instruction_override: (instruction && instruction !== benchCase?.instruction) ? instruction : null,
    project_id_override: (projectId && projectId !== benchCase?.project_id) ? projectId : null,
    coding_agent: codingAgent || runtimeCodingAgent || null,
    artifact_version_id_override: resolveEffectiveVersionId(versionAId, versionsA),
    artifact_version_id_b_override: resolveEffectiveVersionId(versionBId, versionsB),
  }), [
    instruction,
    benchCase?.instruction,
    projectId,
    benchCase?.project_id,
    codingAgent,
    runtimeCodingAgent,
    versionAId,
    versionBId,
    versionsA,
    versionsB,
  ]);

  const handleStartRun = async () => {
    if (!caseId || !benchCase) return;
    setStarting(true);
    try {
      const payload = {
        case_id: caseId,
        ...buildRunOverridesPayload(),
      };
      const run = await apiRequest('/benchmark/runs', { method: 'POST', body: JSON.stringify(payload) });
      message.success('Run started');
      setRuns((prev) => [run, ...prev]);
      setSelectedRunId(run.id);
      return true;
    } catch (err) {
      message.error(err.message || 'Failed to start run');
      return false;
    } finally {
      setStarting(false);
    }
  };

  const handleRerun = async (sourceRun) => {
    setStarting(true);
    try {
      const run = await apiRequest(`/benchmark/runs/${sourceRun.id}/rerun`, {
        method: 'POST',
        body: JSON.stringify(buildRunOverridesPayload()),
      });
      message.success('Rerun started');
      setRuns((prev) => [run, ...prev]);
      setSelectedRunId(run.id);
    } catch (err) {
      message.error(err.message || 'Failed to rerun');
    } finally {
      setStarting(false);
    }
  };

  const computeEffectiveDraftResourceVersion = (versions, currentVersion, fallbackResourceVersion) => {
    const major = parseMajor(currentVersion);
    if (major === null) {
      return fallbackResourceVersion ?? 0;
    }
    const matchingDraft = (versions || []).find((item) => item.status === 'draft' && parseMajor(item.version) === major);
    if (matchingDraft) {
      return matchingDraft.resource_version ?? 0;
    }
    return fallbackResourceVersion ?? 0;
  };

  const saveDraft = async ({
    side,
    type,
    id,
    content,
    meta,
    versions,
    resourceVersion,
  }) => {
    if (!type || !id || !meta) {
      message.error('No artifact selected');
      return;
    }

    const isA = side === 'A';
    const setSaving = isA ? setSavingDraftA : setSavingDraftB;
    const setContent = isA ? setSkillContentA : setSkillContentB;
    const setMeta = isA ? setArtifactMetaA : setArtifactMetaB;
    const setRv = isA ? setResourceVersionA : setResourceVersionB;
    const setDirty = isA ? setDirtyA : setDirtyB;

    const currentVersion = meta?.version || resolveVersionLabelById(versions, isA ? versionAId : versionBId);
    const effectiveResourceVersion = computeEffectiveDraftResourceVersion(
      versions,
      currentVersion,
      resourceVersion,
    );

    setSaving(true);
    try {
      if (type === 'SKILL') {
        const payload = {
          name: meta.name,
          description: meta.description,
          skill_id: meta.skill_id || id,
          coding_agent: meta.coding_agent,
          team_code: meta.team_code,
          platform_code: meta.platform_code,
          tags: meta.tags || [],
          skill_kind: meta.skill_kind,
          scope: meta.scope,
          lifecycle_status: meta.lifecycle_status,
          forked_from: meta.forked_from || undefined,
          files: [{ path: 'SKILL.md', text_content: content || '', is_executable: false }],
          publish: false,
          release: false,
          base_version: currentVersion || undefined,
          resource_version: effectiveResourceVersion,
        };
        const response = await apiRequest(`/skills/${encodeURIComponent(id)}/save`, {
          method: 'POST',
          headers: { 'Idempotency-Key': uuidv4() },
          body: JSON.stringify(payload),
        });
        setContent(response?.skill_markdown || content || '');
        setMeta(response);
        setRv(response?.resource_version ?? effectiveResourceVersion);
      } else {
        const payload = {
          title: meta.title,
          description: meta.description,
          rule_id: meta.rule_id || id,
          coding_agent: meta.coding_agent,
          team_code: meta.team_code,
          platform_code: meta.platform_code,
          tags: meta.tags || [],
          rule_kind: meta.rule_kind,
          scope: meta.scope,
          lifecycle_status: meta.lifecycle_status,
          forked_from: meta.forked_from || undefined,
          rule_markdown: content || '',
          publish: false,
          release: false,
          base_version: currentVersion || undefined,
          resource_version: effectiveResourceVersion,
        };
        const response = await apiRequest(`/rules/${encodeURIComponent(id)}/save`, {
          method: 'POST',
          headers: { 'Idempotency-Key': uuidv4() },
          body: JSON.stringify(payload),
        });
        setContent(response?.rule_markdown || content || '');
        setMeta(response);
        setRv(response?.resource_version ?? effectiveResourceVersion);
      }
      await loadVersions(benchCase);
      setDirty(false);
      message.success('Draft saved');
    } catch (err) {
      const errText = String(err?.message || '');
      if (/resource_version mismatch for draft/i.test(errText)) {
        message.warning('Draft conflict detected. Reloading latest content...');
        await loadArtifactContent({
          type,
          id,
          versionId: isA ? versionAId : versionBId,
          versions,
          setContent,
          setMeta,
          setResourceVersion: setRv,
          setDirty,
        });
        return;
      }
      message.error(toRussianError(err?.message, 'Failed to save draft'));
    } finally {
      setSaving(false);
    }
  };

  const versionOptions = (versions) => (
    (versions || []).map((v) => ({
      value: v.version_id || '',
      label: `${resolveReadableVersion(v) || 'Unknown version'} (${String(v.status || 'unknown')})`,
    })).filter((option) => option.value)
  );

  const versionEntries = useCallback((versions) => ([
    ...(versions || []).map((v) => ({
      key: v.version_id || '',
      label: resolveReadableVersion(v) || 'Unknown version',
      status: String(v.status || '').toUpperCase(),
    })),
  ]), []);

  useEffect(() => {
    if (!selectedRunId) return;
    const byRun = runVersionSelections[selectedRunId];
    const nextA = byRun?.a ?? selectedRun?.artifact_version_id ?? null;
    const nextB = byRun?.b ?? selectedRun?.artifact_version_id_b ?? null;
    setVersionAId(nextA);
    setVersionBId(nextB);
  }, [
    selectedRunId,
    selectedRun?.artifact_version_id,
    selectedRun?.artifact_version_id_b,
    runVersionSelections,
  ]);

  const applyVersionSelection = useCallback((side, nextVersionId, nextLabel) => {
    const isA = side === 'A';
    const currentId = isA
      ? (resolveEffectiveVersionId(versionAId, versionsA) || '')
      : (resolveEffectiveVersionId(versionBId, versionsB) || '');
    if (currentId === (nextVersionId || '')) {
      return;
    }
    const isDirty = isA ? dirtyA : dirtyB;
    Modal.confirm({
      title: `Apply ${isA ? 'A' : 'B'} version ${nextLabel}?`,
      content: isDirty
        ? 'Current unsaved changes in editor will be replaced.'
        : 'Selected version content will replace current editor content.',
      okText: 'Apply',
      okButtonProps: { danger: isDirty },
      cancelText: 'Cancel',
      onOk: () => {
        if (isA) {
          setVersionAId(nextVersionId || null);
          setCenterTab('edit-a');
        } else {
          setVersionBId(nextVersionId || null);
          setCenterTab('edit-b');
        }
        if (selectedRunId) {
          setRunVersionSelections((prev) => {
            const previous = prev[selectedRunId] || {};
            return {
              ...prev,
              [selectedRunId]: {
                a: isA ? (nextVersionId || null) : (previous.a ?? selectedRun?.artifact_version_id ?? null),
                b: isA ? (previous.b ?? selectedRun?.artifact_version_id_b ?? null) : (nextVersionId || null),
              },
            };
          });
        }
      },
    });
  }, [
    dirtyA,
    dirtyB,
    versionAId,
    versionBId,
    selectedRunId,
    selectedRun?.artifact_version_id,
    selectedRun?.artifact_version_id_b,
    versionsA,
    versionsB,
  ]);

  const hidePanel = useCallback((panelKey) => {
    setVisiblePanels((prev) => prev.filter((key) => key !== panelKey));
  }, []);

  const showPanel = useCallback((panelKey) => {
    setVisiblePanels((prev) => (prev.includes(panelKey) ? prev : [...prev, panelKey]));
  }, []);

  const viewsMenu = useMemo(() => ({
    className: 'panels-dropdown-menu',
    items: [
      {
        key: 'show',
        type: 'group',
        label: 'Show',
        children: BENCHMARK_LAB_PANELS.map((panel) => {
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
  }), [visiblePanels, hidePanel, showPanel]);

  const projectName = (id) => projects.find((p) => p.id === id)?.name || id;
  const headerProjectId = graphRuntimeRun?.project_id || benchCase?.project_id || projectId;
  const headerProjectName = headerProjectId ? projectName(headerProjectId) : null;
  const headerCaseTitle = benchCase?.name || `${benchCase?.artifact_id || 'Artifact A'} vs ${benchCase?.artifact_id_b || 'Control'}`;
  const hasAnyPanelVisible = visiblePanels.length > 0;
  const showLeftColumn = visiblePanels.includes('versions') || visiblePanels.includes('runs');
  const showCenterColumn = visiblePanels.includes('workbench');
  const showRightColumn = visiblePanels.includes('info') || visiblePanels.includes('verdict');

  useEffect(() => {
    const onFullscreenChange = () => {
      setIsWorkbenchFullscreen(document.fullscreenElement === workbenchPanelRef.current);
      setPortalContainer(resolvePortalContainer());
    };
    document.addEventListener('fullscreenchange', onFullscreenChange);
    onFullscreenChange();
    return () => {
      document.removeEventListener('fullscreenchange', onFullscreenChange);
    };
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

  const verdictLineCommentsCount = lineComments.length;

  const diffFiles = useMemo(
    () => fileComparison.filter((f) => isFileDifferent(f)),
    [fileComparison],
  );
  const runIdBySide = useMemo(() => ({
    A: selectedRun?.run_a_id ? String(selectedRun.run_a_id) : null,
    B: selectedRun?.run_b_id ? String(selectedRun.run_b_id) : null,
  }), [selectedRun?.run_a_id, selectedRun?.run_b_id]);
  const canOpenReviewPanel = Boolean(selectedRun) && ['WAITING_COMPARISON', 'COMPLETED'].includes(String(selectedRun?.status || '').toUpperCase());
  const canEditReview = String(selectedRun?.status || '').toUpperCase() === 'WAITING_COMPARISON';
  const isResultsReady = selectedRun && (selectedRun.status === 'WAITING_COMPARISON' || selectedRun.status === 'COMPLETED');

  const filesWithMeta = useMemo(
    () => fileComparison.map((file) => ({ ...file, __different: isFileDifferent(file) })),
    [fileComparison],
  );
  const filteredResultFiles = useMemo(() => {
    if (resultsFileFilter === 'all') return filesWithMeta;
    if (resultsFileFilter === 'same') return filesWithMeta.filter((item) => !item.__different);
    return filesWithMeta.filter((item) => item.__different);
  }, [filesWithMeta, resultsFileFilter]);
  const resultTreeData = useMemo(() => toTreeData(filteredResultFiles), [filteredResultFiles]);
  const resultFileByPath = useMemo(() => {
    const map = new Map();
    filesWithMeta.forEach((item) => map.set(item.path, item));
    return map;
  }, [filesWithMeta]);
  const selectedResultFile = useMemo(
    () => resultFileByPath.get(resultsSelectedFilePath) || null,
    [resultFileByPath, resultsSelectedFilePath],
  );
  const selectedResultLanguage = detectLanguage(selectedResultFile?.path || '');
  const lineCommentsSorted = useMemo(() => [...lineComments].sort((a, b) => {
    if ((a.run_id || '') !== (b.run_id || '')) return (a.run_id || '').localeCompare(b.run_id || '');
    if (a.path !== b.path) return a.path.localeCompare(b.path);
    if (a.side !== b.side) return a.side.localeCompare(b.side);
    return a.line - b.line;
  }), [lineComments]);
  const commentGroups = useMemo(() => {
    const groups = new Map();
    lineCommentsSorted.forEach((item) => {
      const sideRunId = item.side === 'A' ? runIdBySide.A : runIdBySide.B;
      const runRef = isCommentForRun(item.run_id, sideRunId, selectedRun?.id) && item.run_id
        ? item.run_id
        : sideRunId || item.run_id || 'unknown';
      const key = `${runRef}::${item.path}::${item.side}`;
      if (!groups.has(key)) {
        groups.set(key, {
          key,
          side: item.side,
          path: item.path,
          runRef,
          comments: [],
        });
      }
      groups.get(key).comments.push(item);
    });
    return Array.from(groups.values()).sort((a, b) => a.key.localeCompare(b.key));
  }, [lineCommentsSorted, runIdBySide, selectedRun?.id]);

  const closeContextMenu = useCallback(() => {
    setContextMenuState((prev) => (prev.open ? { ...prev, open: false } : prev));
  }, []);

  const handleResultEditorMount = useCallback((side) => (editor, monaco) => {
    editorRefs.current[side] = editor;
    monacoRefs.current[side] = monaco;
    configureMonacoThemes(monaco);
    monaco.editor.setTheme(monacoTheme);

    if (contextMenuListenerRef.current[side]) {
      contextMenuListenerRef.current[side].dispose();
    }
    if (mouseDownListenerRef.current[side]) {
      mouseDownListenerRef.current[side].dispose();
    }

    contextMenuListenerRef.current[side] = editor.onContextMenu((event) => {
      if (runStatusRef.current !== 'WAITING_COMPARISON') {
        return;
      }
      const position = event?.target?.position || editor.getPosition();
      if (!position) return;
      const browserEvent = event?.event?.browserEvent;
      if (browserEvent?.preventDefault) {
        browserEvent.preventDefault();
      }
      const path = selectedFilePathRef.current;
      if (!path) return;
      setContextMenuState({
        open: true,
        x: Number(browserEvent?.clientX || 0),
        y: Number(browserEvent?.clientY || 0),
        side,
        line: position.lineNumber,
        path,
      });
    });

    mouseDownListenerRef.current[side] = editor.onMouseDown(() => {
      closeContextMenu();
    });
  }, [closeContextMenu, monacoTheme]);

  useEffect(() => {
    if (!filteredResultFiles.length) {
      setResultsSelectedFilePath(null);
      return;
    }
    const exists = filteredResultFiles.some((item) => item.path === resultsSelectedFilePath);
    if (!exists) {
      setResultsSelectedFilePath(filteredResultFiles[0].path);
    }
  }, [filteredResultFiles, resultsSelectedFilePath]);

  useEffect(() => {
    if (centerTab === 'results' && !isResultsReady) {
      setCenterTab('graph');
    }
  }, [centerTab, isResultsReady]);

  useEffect(() => {
    if (!canEditReview) {
      closeContextMenu();
    }
  }, [canEditReview, closeContextMenu]);

  useEffect(() => {
    closeContextMenu();
  }, [resultsSelectedFilePath, closeContextMenu]);

  useEffect(() => {
    if (!contextMenuState.open) {
      return undefined;
    }
    const onClick = () => closeContextMenu();
    const onEsc = (event) => {
      if (event.key === 'Escape') {
        closeContextMenu();
      }
    };
    window.addEventListener('click', onClick);
    window.addEventListener('scroll', onClick, true);
    window.addEventListener('keydown', onEsc);
    return () => {
      window.removeEventListener('click', onClick);
      window.removeEventListener('scroll', onClick, true);
      window.removeEventListener('keydown', onEsc);
    };
  }, [contextMenuState.open, closeContextMenu]);

  useEffect(() => {
    ['A', 'B'].forEach((side) => {
      const editor = editorRefs.current[side];
      const monaco = monacoRefs.current[side];
      if (!editor || !monaco) return;
      const path = selectedResultFile?.path;
      const runRef = runIdBySide[side] || null;
      const relevant = path
        ? lineComments.filter((item) => item.path === path
          && item.side === side
          && isCommentForRun(item.run_id, runRef, selectedRun?.id))
        : [];
      const decorations = relevant.map((comment) => ({
        range: new monaco.Range(comment.line, 1, comment.line, 1),
        options: {
          isWholeLine: true,
          glyphMarginClassName: 'benchmark-line-comment-glyph',
          className: 'benchmark-line-comment-line',
          glyphMarginHoverMessage: [{ value: comment.text }],
        },
      }));
      decorationIdsRef.current[side] = editor.deltaDecorations(
        decorationIdsRef.current[side] || [],
        decorations,
      );
    });
  }, [lineComments, selectedResultFile?.path, runIdBySide, selectedRun?.id]);

  useEffect(() => () => {
    ['A', 'B'].forEach((side) => {
      if (contextMenuListenerRef.current[side]) {
        contextMenuListenerRef.current[side].dispose();
      }
      if (mouseDownListenerRef.current[side]) {
        mouseDownListenerRef.current[side].dispose();
      }
    });
  }, []);

  const contextMenuCommentExists = useMemo(() => {
    if (!contextMenuState.open || !contextMenuState.path || !contextMenuState.side || !contextMenuState.line) {
      return false;
    }
    const runRef = contextMenuState.side ? runIdBySide[contextMenuState.side] : null;
    return lineComments.some((item) => item.path === contextMenuState.path
      && item.side === contextMenuState.side
      && isCommentForRun(item.run_id, runRef, selectedRun?.id)
      && item.line === contextMenuState.line);
  }, [contextMenuState, lineComments, runIdBySide, selectedRun?.id]);

  const openLineCommentDraft = useCallback((side, line, path) => {
    const runRef = runIdBySide[side] || null;
    const existing = lineComments.find((item) => item.path === path
      && item.side === side
      && item.line === line
      && isCommentForRun(item.run_id, runRef, selectedRun?.id));
    setLineCommentDraft({
      id: existing?.id || null,
      benchmark_run_id: selectedRun?.id || null,
      run_id: runRef,
      path,
      side,
      line,
      text: existing?.text || '',
    });
  }, [lineComments, runIdBySide, selectedRun?.id]);

  const saveLineCommentDraft = useCallback(() => {
    if (!lineCommentDraft || !canEditReview) return;
    const text = String(lineCommentDraft.text || '').trim();
    const keyMatch = (item) => (
      item.benchmark_run_id === lineCommentDraft.benchmark_run_id
      && item.run_id === lineCommentDraft.run_id
      && item.path === lineCommentDraft.path
      && item.side === lineCommentDraft.side
      && item.line === lineCommentDraft.line
    );
    setLineComments((prev) => {
      const idx = prev.findIndex(keyMatch);
      if (!text) {
        if (idx === -1) return prev;
        const next = [...prev];
        next.splice(idx, 1);
        return next;
      }
      const nextItem = {
        id: idx >= 0
          ? prev[idx].id
          : `${lineCommentDraft.benchmark_run_id || selectedRun?.id}:${lineCommentDraft.run_id || lineCommentDraft.side}:${lineCommentDraft.path}:${lineCommentDraft.line}`,
        benchmark_run_id: lineCommentDraft.benchmark_run_id || selectedRun?.id,
        run_id: lineCommentDraft.run_id || null,
        path: lineCommentDraft.path,
        side: lineCommentDraft.side,
        line: lineCommentDraft.line,
        text,
        created_at: idx >= 0 ? prev[idx].created_at : new Date().toISOString(),
      };
      if (idx >= 0) {
        const next = [...prev];
        next[idx] = nextItem;
        return next;
      }
      return [...prev, nextItem];
    });
    setLineCommentDraft(null);
  }, [lineCommentDraft, canEditReview, selectedRun?.id]);

  const removeLineComment = useCallback((comment) => {
    if (!canEditReview) return;
    setLineComments((prev) => prev.filter((item) => !(item.benchmark_run_id === comment.benchmark_run_id
      && item.run_id === comment.run_id
      && item.path === comment.path
      && item.side === comment.side
      && item.line === comment.line)));
  }, [canEditReview]);

  const focusLineComment = useCallback((comment, attempt = 0) => {
    if (selectedFilePathRef.current !== comment.path) {
      setCenterTab('results');
      setResultsSelectedFilePath(comment.path);
    }
    const editor = editorRefs.current[comment.side];
    if (!editor) {
      if (attempt < 8) {
        setTimeout(() => focusLineComment(comment, attempt + 1), 80);
      }
      return;
    }
    editor.revealLineInCenter(comment.line);
    editor.setPosition({ lineNumber: comment.line, column: 1 });
    editor.focus();
  }, []);

  const submitVerdict = useCallback(async (verdict) => {
    if (!selectedRun?.id) return;
    setSubmittingVerdict(true);
    try {
      const data = await apiRequest(`/benchmark/runs/${selectedRun.id}/verdict`, {
        method: 'POST',
        body: JSON.stringify({
          verdict,
          review_comment: reviewComment.trim() || null,
          line_comments_json: toLineCommentsJson(lineComments),
          decision_scores_json: selectedRun.decision_scores_json || null,
        }),
      });
      setSelectedRun(data);
      setRuns((prev) => prev.map((item) => (item.id === data.id ? data : item)));
      message.success('Verdict and comments saved');
    } catch (err) {
      message.error(err.message || 'Failed to submit verdict');
    } finally {
      setSubmittingVerdict(false);
    }
  }, [selectedRun, reviewComment, lineComments]);

  const renderResultPane = (side) => {
    if (!selectedResultFile) {
      return <div className="benchmark-pane-empty">Select a file to compare content.</div>;
    }

    const isA = side === 'A';
    const exists = isA ? selectedResultFile.exists_a : selectedResultFile.exists_b;
    const binary = isA ? selectedResultFile.binary_a : selectedResultFile.binary_b;
    const content = isA ? selectedResultFile.content_a : selectedResultFile.content_b;

    if (binary) {
      return <div className="benchmark-pane-empty">Binary file</div>;
    }
    if (!exists) {
      return <div className="benchmark-pane-empty">{isA ? 'File does not exist in Run A' : 'File does not exist in Run B'}</div>;
    }

    return (
      <div className="benchmark-editor-wrap">
        <Editor
          height="100%"
          beforeMount={configureMonacoThemes}
          language={selectedResultLanguage}
          value={content || ''}
          theme={monacoTheme}
          options={{
            readOnly: true,
            contextmenu: false,
            minimap: { enabled: false },
            scrollBeyondLastLine: false,
            wordWrap: 'off',
            glyphMargin: true,
            fontSize: 13,
            automaticLayout: true,
            scrollbar: { vertical: 'auto', horizontal: 'auto', verticalScrollbarSize: 10, horizontalScrollbarSize: 10 },
          }}
          onMount={handleResultEditorMount(side)}
        />
      </div>
    );
  };

  const tabItems = [
    {
      key: 'graph',
      label: 'Graph',
      children: (
        <div className="bench-lab-tab-content">
          {selectedRun ? (
            <div style={{ height: '100%', display: 'flex', flexDirection: 'column', minHeight: 0 }}>
              <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginBottom: 8, gap: 8 }}>
                <Space size={8}>
                  {selectedRun?.run_b_id ? (
                    <Segmented
                      size="small"
                      value={graphArm}
                      onChange={(value) => setGraphArm(value)}
                      options={[
                        { label: 'Run A', value: 'A' },
                        { label: 'Run B', value: 'B' },
                      ]}
                    />
                  ) : (
                    <Tag style={{ margin: 0 }}>Run A</Tag>
                  )}
                  {selectedRuntimeRunId && (
                    <Text type="secondary" style={{ fontSize: 12 }}>#{shortId(selectedRuntimeRunId)}</Text>
                  )}
                </Space>
                {graphRuntimeRun?.status && (
                  <Tag color={benchmarkRunStatusColor(graphRuntimeRun.status)} style={{ margin: 0 }}>
                    {String(graphRuntimeRun.status || '').toLowerCase()}
                  </Tag>
                )}
              </div>
              <div style={{ flex: 1, minHeight: 0 }}>
                {graphRuntimeRun?.flow_snapshot ? (
                  <LiveGraph
                    flowSnapshot={graphRuntimeRun.flow_snapshot}
                    nodeExecutions={graphNodeExecutions}
                    activeNodeId={graphRuntimeRun.current_node_id}
                    isActive={graphRunIsActive}
                  />
                ) : (
                  <Empty
                    description={selectedRuntimeRunId ? 'Loading runtime graph...' : 'Select a run to view graph'}
                    image={Empty.PRESENTED_IMAGE_SIMPLE}
                    style={{ marginTop: 56 }}
                  />
                )}
              </div>
            </div>
          ) : (
            <Empty description="Select a run to view graph" image={Empty.PRESENTED_IMAGE_SIMPLE} />
          )}
        </div>
      ),
    },
    ...(isResultsReady ? [{
      key: 'results',
      label: (
        <Space size={4}>
          <Badge status="processing" />
          <span>{`Results${fileComparison.length > 0 ? ` (${diffFiles.length} changed)` : ''}`}</span>
        </Space>
      ),
      children: (
        <div className="bench-lab-tab-content">
          <div className="bench-lab-results-layout">
            <Card
              size="small"
              title="Files"
              className="benchmark-files-card bench-lab-results-files-card"
              extra={(
                <Segmented
                  size="small"
                  value={resultsFileFilter}
                  onChange={setResultsFileFilter}
                  options={FILE_FILTER_OPTIONS}
                />
              )}
              styles={{ body: { height: '100%', minHeight: 0, overflow: 'auto' } }}
            >
              {filteredResultFiles.length === 0 ? (
                <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description="No files for selected filter" />
              ) : (
                <Tree
                  treeData={resultTreeData}
                  selectedKeys={resultsSelectedFilePath ? [resultsSelectedFilePath] : []}
                  defaultExpandAll
                  titleRender={(node) => {
                    if (!node.isLeaf) {
                      return <span>{node.title}</span>;
                    }
                    const file = resultFileByPath.get(node.key);
                    const sizeA = file?.exists_a ? formatBytes(file?.size_bytes_a) : '—';
                    const sizeB = file?.exists_b ? formatBytes(file?.size_bytes_b) : '—';
                    return (
                      <span className="benchmark-file-tree-row">
                        <span className="benchmark-file-tree-name">{node.title}</span>
                        <span className="benchmark-file-tree-meta">
                          {file?.__different ? <Tag color="red">diff</Tag> : <Tag>same</Tag>}
                          <span>A: {sizeA}</span>
                          <span>B: {sizeB}</span>
                        </span>
                      </span>
                    );
                  }}
                  onSelect={(keys) => {
                    const key = keys?.[0];
                    if (typeof key === 'string' && resultFileByPath.has(key)) {
                      setResultsSelectedFilePath(key);
                    }
                  }}
                />
              )}
            </Card>

            <Card
              size="small"
              className="benchmark-viewer-card bench-lab-results-viewer-card"
              title={selectedResultFile ? selectedResultFile.path : 'File Content'}
              styles={{ body: { padding: 0, height: '100%', minHeight: 0, overflow: 'hidden' } }}
            >
              <div className="benchmark-columns">
                <div className="benchmark-column benchmark-column-left">
                  <div className="benchmark-column-head">
                    <Text strong>{selectedRun?.artifact_id ? `Run A · ${selectedRun.artifact_id}` : 'Run A'}</Text>
                    <Tag>{selectedResultFile?.status_a || 'unchanged'}</Tag>
                  </div>
                  {renderResultPane('A')}
                </div>
                <div className="benchmark-column">
                  <div className="benchmark-column-head">
                    <Text strong>{selectedRun?.artifact_id_b ? `Run B · ${selectedRun.artifact_id_b}` : 'Run B'}</Text>
                    <Tag>{selectedResultFile?.status_b || 'unchanged'}</Tag>
                  </div>
                  {renderResultPane('B')}
                </div>
              </div>
            </Card>
          </div>
        </div>
      ),
    }] : []),
    {
      key: 'edit-a',
      label: `Edit A${benchCase?.artifact_id ? ` (${benchCase.artifact_id})` : ''}`,
      children: (
        <div className="bench-lab-tab-content">
          {skillContentA !== null ? (
            <>
              <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginBottom: 8, gap: 8 }}>
                <Text type="secondary" style={{ fontSize: 12 }}>
                  resource_version:
                  {' '}
                  {resourceVersionA}
                  {dirtyA ? ' • unsaved' : ''}
                </Text>
                <Button
                  size="small"
                  type="primary"
                  loading={savingDraftA}
                  onClick={() => saveDraft({
                    side: 'A',
                    type: benchCase?.artifact_type,
                    id: benchCase?.artifact_id,
                    content: skillContentA,
                    meta: artifactMetaA,
                    versions: versionsA,
                    resourceVersion: resourceVersionA,
                  })}
                >
                  Save Draft
                </Button>
              </div>
              <div style={{ flex: 1, minHeight: 0 }}>
                <Editor
                  defaultLanguage="markdown"
                  value={skillContentA}
                  theme={monacoTheme}
                  options={{
                    readOnly: false,
                    minimap: { enabled: false },
                    fontSize: 12,
                    wordWrap: 'on',
                    scrollBeyondLastLine: false,
                    acceptSuggestionOnCommitCharacter: false,
                  }}
                  onMount={handleEditorMount}
                  onChange={(value) => {
                    setSkillContentA(value ?? '');
                    setDirtyA(true);
                  }}
                />
              </div>
            </>
          ) : (
            <Empty description="No content available" image={Empty.PRESENTED_IMAGE_SIMPLE} />
          )}
        </div>
      ),
    },
    {
      key: 'edit-b',
      label: `Edit B${benchCase?.artifact_id_b ? ` (${benchCase.artifact_id_b})` : ''}`,
      children: (
        <div className="bench-lab-tab-content">
          {skillContentB !== null ? (
            <>
              <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginBottom: 8, gap: 8 }}>
                <Text type="secondary" style={{ fontSize: 12 }}>
                  resource_version:
                  {' '}
                  {resourceVersionB}
                  {dirtyB ? ' • unsaved' : ''}
                </Text>
                <Button
                  size="small"
                  type="primary"
                  loading={savingDraftB}
                  onClick={() => saveDraft({
                    side: 'B',
                    type: benchCase?.artifact_type,
                    id: benchCase?.artifact_id_b,
                    content: skillContentB,
                    meta: artifactMetaB,
                    versions: versionsB,
                    resourceVersion: resourceVersionB,
                  })}
                >
                  Save Draft
                </Button>
              </div>
              <div style={{ flex: 1, minHeight: 0 }}>
                <Editor
                  defaultLanguage="markdown"
                  value={skillContentB}
                  theme={monacoTheme}
                  options={{
                    readOnly: false,
                    minimap: { enabled: false },
                    fontSize: 12,
                    wordWrap: 'on',
                    scrollBeyondLastLine: false,
                    acceptSuggestionOnCommitCharacter: false,
                  }}
                  onMount={handleEditorMount}
                  onChange={(value) => {
                    setSkillContentB(value ?? '');
                    setDirtyB(true);
                  }}
                />
              </div>
            </>
          ) : (
            <Empty description="No content available" image={Empty.PRESENTED_IMAGE_SIMPLE} />
          )}
        </div>
      ),
    },
  ];

  if (loading && !benchCase) {
    return (
      <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'center', height: '100%' }}>
        <Spin size="large" />
      </div>
    );
  }

  if (!benchCase && !loading) {
    return (
      <div style={{ padding: 24 }}>
        <Empty description={`Benchmark case not found: ${caseId}`} />
      </div>
    );
  }

  return (
    <div className="bench-lab-page">
      <div className="page-header">
        <Space>
          <Title level={4} style={{ margin: 0 }}>
            <ExperimentOutlined style={{ marginRight: 8 }} />
            Benchmark Lab — {headerCaseTitle}{headerProjectName ? `: on project "${headerProjectName}"` : ''}
          </Title>
          {selectedRun && (
            <Tag color={benchmarkRunStatusColor(selectedRun.status)}>
              {String(selectedRun.status || '').toLowerCase()}
            </Tag>
          )}
        </Space>
        <Space>
          <Button
            type="default"
            icon={<PlayCircleOutlined />}
            onClick={() => setConfigDialogOpen(true)}
          >
            Run Benchmark
          </Button>
          <Dropdown trigger={['click']} menu={viewsMenu}>
            <Button>
              Views <DownOutlined />
            </Button>
          </Dropdown>
        </Space>
      </div>
      <div className="bench-lab-body">
        {showLeftColumn && (
          <div className="bench-lab-left">
            {visiblePanels.includes('versions') && (
              <Card
                className="bench-lab-card bench-lab-card--versions"
                size="small"
                title={(
                  <div className="flow-debugger-panel-head flow-debugger-panel-head--card-title">
                    <Text strong style={{ fontSize: 12 }}>Versions</Text>
                    <Button
                      className="flow-debugger-hide-btn"
                      type="text"
                      size="small"
                      icon={<EyeInvisibleOutlined />}
                      onClick={() => hidePanel('versions')}
                      aria-label="Hide versions panel"
                      title="Hide versions panel"
                    />
                  </div>
                )}
              >
                <div className="bench-lab-card-content">
                  {(() => {
                    const artifactTypeForLabels = selectedRun?.artifact_type || benchCase?.artifact_type;
                    const artifactALabel = selectedRun?.artifact_id || benchCase?.artifact_id || formatNoArtifactLabel(artifactTypeForLabels);
                    const artifactBLabel = selectedRun?.artifact_id_b || benchCase?.artifact_id_b || formatNoArtifactLabel(artifactTypeForLabels);
                    const selectedAKey = resolveEffectiveVersionId(versionAId, versionsA) || '';
                    const selectedBKey = resolveEffectiveVersionId(versionBId, versionsB) || '';
                    return (
                  <Space direction="vertical" size={10} style={{ width: '100%' }}>
                    <div>
                      <Text type="secondary" style={{ fontSize: 11 }}>
                            A · {artifactALabel}
                      </Text>
                      <List
                        size="small"
                        dataSource={versionEntries(versionsA)}
                        locale={{ emptyText: 'No versions' }}
                        renderItem={(item) => (
                          <List.Item
                                className={selectedAKey === item.key ? 'debugger-run-item--selected' : undefined}
                            style={{ padding: '4px 8px', cursor: 'pointer' }}
                            onClick={() => applyVersionSelection('A', item.key, item.label)}
                          >
                            <Space size={6}>
                                  <Tag color={item.status === 'DRAFT' ? 'orange' : 'green'} style={{ margin: 0, fontSize: 10 }}>
                                {item.status}
                              </Tag>
                              <Text style={{ fontSize: 12 }}>{item.label}</Text>
                            </Space>
                          </List.Item>
                        )}
                      />
                    </div>
                    <div>
                      <Text type="secondary" style={{ fontSize: 11 }}>
                            B · {artifactBLabel}
                      </Text>
                      <List
                        size="small"
                        dataSource={versionEntries(versionsB)}
                        locale={{ emptyText: 'No versions' }}
                        renderItem={(item) => (
                          <List.Item
                                className={selectedBKey === item.key ? 'debugger-run-item--selected' : undefined}
                            style={{ padding: '4px 8px', cursor: 'pointer' }}
                            onClick={() => applyVersionSelection('B', item.key, item.label)}
                          >
                            <Space size={6}>
                                  <Tag color={item.status === 'DRAFT' ? 'orange' : 'green'} style={{ margin: 0, fontSize: 10 }}>
                                {item.status}
                              </Tag>
                              <Text style={{ fontSize: 12 }}>{item.label}</Text>
                            </Space>
                          </List.Item>
                        )}
                      />
                    </div>
                  </Space>
                    );
                  })()}
                </div>
              </Card>
            )}

            {visiblePanels.includes('runs') && (
              <Card
                className="bench-lab-card bench-lab-card--runs"
                size="small"
                title={(
                  <div className="flow-debugger-panel-head flow-debugger-panel-head--card-title">
                    <Text strong style={{ fontSize: 12 }}>Runs</Text>
                    <Space size={4}>
                      <Button size="small" icon={<ReloadOutlined />} onClick={load} loading={loading} type="text" />
                      <Button
                        className="flow-debugger-hide-btn"
                        type="text"
                        size="small"
                        icon={<EyeInvisibleOutlined />}
                        onClick={() => hidePanel('runs')}
                        aria-label="Hide runs panel"
                        title="Hide runs panel"
                      />
                    </Space>
                  </div>
                )}
              >
                <div className="bench-lab-card-content">
                  <List
                    size="small"
                    dataSource={runs}
                    locale={{ emptyText: 'No runs yet' }}
                    renderItem={(run, idx) => {
                      const isSelected = run.id === selectedRunId;
                      const normalizedStatus = String(run.status || '').toUpperCase();
                      const isRunActive = ACTIVE_BENCHMARK_RUN_STATUSES.includes(normalizedStatus);
                      const isCompleted = normalizedStatus === 'COMPLETED';
                      const borderColor = ['WAITING_COMPARISON', 'WAITING_GATE', 'WAITING_PUBLISH'].includes(normalizedStatus)
                        ? '#fa8c16'
                        : '#1677ff';
                      return (
                        <List.Item
                          className={isSelected ? 'debugger-run-item--selected' : undefined}
                          style={{
                            padding: '4px 12px 4px 9px',
                            cursor: 'pointer',
                            borderLeft: isRunActive ? `3px solid ${borderColor}` : '3px solid transparent',
                          }}
                          onClick={() => setSelectedRunId(run.id)}
                        >
                          <Space direction="vertical" size={0} style={{ width: '100%' }}>
                            <Space size={4}>
                              <Text style={{ fontSize: 12 }} ellipsis>
                                #{runs.length - idx}
                              </Text>
                              <Tag color={isCompleted ? BENCH_LAB_RUN_CHIP_COLORS.completed : BENCH_LAB_RUN_CHIP_COLORS.pending} style={{ margin: 0, fontSize: 10 }}>
                                {isCompleted ? 'Completed' : 'Not completed'}
                              </Tag>
                              {run.source_run_id && (
                                <Tag color={BENCH_LAB_RUN_CHIP_COLORS.rerun} style={{ margin: 0, fontSize: 10 }}>rerun</Tag>
                              )}
                            </Space>
                            <Text type="secondary" style={{ fontSize: 11 }} ellipsis>
                              {run.artifact_id || '—'}
                              {' vs '}
                              {run.artifact_id_b || 'control'}
                            </Text>
                            <div className="bench-lab-run-item-meta">
                              <span>{formatDate(run.created_at)}</span>
                              {isSelected && (
                                <Button
                                  size="small"
                                  icon={<RedoOutlined />}
                                  type="text"
                                  onClick={(e) => { e.stopPropagation(); handleRerun(run); }}
                                  loading={starting}
                                  title="Rerun with same parameters"
                                >
                                  Rerun
                                </Button>
                              )}
                            </div>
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

        {showCenterColumn && (
          <div ref={workbenchPanelRef} className="bench-lab-center">
            <Card
              className="bench-lab-card bench-lab-card--center"
              size="small"
              title={(
                <div className="flow-debugger-panel-head flow-debugger-panel-head--card-title">
                  <Text strong style={{ fontSize: 12 }}>Workbench</Text>
                  <Space size={4}>
                    <Button
                      className="flow-debugger-hide-btn"
                      type="text"
                      size="small"
                      icon={isWorkbenchFullscreen ? <CompressOutlined /> : <ExpandOutlined />}
                      onClick={() => toggleFullscreen(workbenchPanelRef)}
                      title={isWorkbenchFullscreen ? 'Exit fullscreen' : 'Fullscreen'}
                      aria-label={isWorkbenchFullscreen ? 'Exit fullscreen for workbench panel' : 'Fullscreen workbench panel'}
                    />
                    <Button
                      className="flow-debugger-hide-btn"
                      type="text"
                      size="small"
                      icon={<EyeInvisibleOutlined />}
                      onClick={() => hidePanel('workbench')}
                      aria-label="Hide workbench panel"
                      title="Hide workbench panel"
                    />
                  </Space>
                </div>
              )}
              styles={{ body: { padding: 0, display: 'flex', flexDirection: 'column', flex: '1 1 auto', minHeight: 0 } }}
            >
              <Tabs
                activeKey={centerTab}
                onChange={setCenterTab}
                items={tabItems}
                size="small"
                className="bench-lab-tabs"
                tabBarExtraContent={(
                  <Button
                    size="small"
                    type="default"
                    onClick={() => setReviewPanelOpen(true)}
                    disabled={!canOpenReviewPanel}
                    className="bench-lab-workbench-action-btn"
                  >
                    {String(selectedRun?.status || '').toUpperCase() === 'COMPLETED' ? 'Review Report' : 'Review Panel'}
                  </Button>
                )}
                tabBarStyle={{ marginBottom: 0, paddingLeft: 12, paddingRight: 12 }}
              />
            </Card>
          </div>
        )}

        {showRightColumn && (
          <div className="bench-lab-right">
            {visiblePanels.includes('info') && (
              <Card
                className="bench-lab-card bench-lab-card--info"
                size="small"
                title={(
                  <div className="flow-debugger-panel-head flow-debugger-panel-head--card-title">
                    <Text strong style={{ fontSize: 12 }}>Run Info</Text>
                    <Button
                      className="flow-debugger-hide-btn"
                      type="text"
                      size="small"
                      icon={<EyeInvisibleOutlined />}
                      onClick={() => hidePanel('info')}
                      aria-label="Hide run info panel"
                      title="Hide run info panel"
                    />
                  </div>
                )}
              >
                <div className="bench-lab-card-content">
                  {!selectedRun ? (
                    <Empty description="Select a run" image={Empty.PRESENTED_IMAGE_SIMPLE} />
                  ) : (
                    <div className="bench-lab-info">
                      <div className="bench-lab-info-section">
                        <div className="bench-lab-info-row">
                          <Text type="secondary">Status</Text>
                          <Tag color={benchmarkRunStatusColor(selectedRun.status)}>
                            {String(selectedRun.status || '').toLowerCase()}
                          </Tag>
                        </div>
                        <div className="bench-lab-info-row">
                          <Text type="secondary">Project</Text>
                          <Text>{headerProjectName || '—'}</Text>
                        </div>
                        <div className="bench-lab-info-row">
                          <Text type="secondary">Agent</Text>
                          <Text>{selectedRun.coding_agent || '—'}</Text>
                        </div>
                        <div className="bench-lab-info-row">
                          <Text type="secondary">Instruction</Text>
                          <Text ellipsis style={{ maxWidth: 180 }}>{benchCase?.instruction || instruction || '—'}</Text>
                        </div>
                      </div>
                      <div className="bench-lab-info-divider" />
                      <div className="bench-lab-info-section">
                        <Text type="secondary" strong style={{ fontSize: 11, textTransform: 'uppercase' }}>Launch Parameters</Text>
                        <div className="bench-lab-info-row">
                          <Text type="secondary">Run A artifact</Text>
                          <Text className="mono" style={{ fontSize: 11 }}>
                            {selectedRun.artifact_id || '—'}
                            {selectedRun.artifact_version_id && (
                              <span className="bench-lab-version-pin"> @{shortId(selectedRun.artifact_version_id)}</span>
                            )}
                          </Text>
                        </div>
                        <div className="bench-lab-info-row">
                          <Text type="secondary">Run B artifact</Text>
                          <Text className="mono" style={{ fontSize: 11 }}>
                            {selectedRun.artifact_id_b || formatWithoutArtifactShort(selectedRun.artifact_type)}
                            {selectedRun.artifact_version_id_b && (
                              <span className="bench-lab-version-pin"> @{shortId(selectedRun.artifact_version_id_b)}</span>
                            )}
                          </Text>
                        </div>
                        {selectedRun.source_run_id && (
                          <div className="bench-lab-info-row">
                            <Text type="secondary">Source run</Text>
                            <Text className="mono" style={{ fontSize: 11 }}>{shortId(selectedRun.source_run_id)}</Text>
                          </div>
                        )}
                      </div>
                      <div className="bench-lab-info-divider" />
                      <div className="bench-lab-info-section">
                        <div className="bench-lab-info-row">
                          <Text type="secondary">Created</Text>
                          <Text style={{ fontSize: 11 }}>{formatDate(selectedRun.created_at)}</Text>
                        </div>
                        {selectedRun.completed_at && (
                          <div className="bench-lab-info-row">
                            <Text type="secondary">Completed</Text>
                            <Text style={{ fontSize: 11 }}>{formatDate(selectedRun.completed_at)}</Text>
                          </div>
                        )}
                      </div>
                    </div>
                  )}
                </div>
              </Card>
            )}

            {visiblePanels.includes('verdict') && (
              <Card
                className="bench-lab-card bench-lab-card--review"
                size="small"
                title={(
                  <div className="flow-debugger-panel-head flow-debugger-panel-head--card-title">
                    <Text strong style={{ fontSize: 12 }}>Review Verdict</Text>
                    <Button
                      className="flow-debugger-hide-btn"
                      type="text"
                      size="small"
                      icon={<EyeInvisibleOutlined />}
                      onClick={() => hidePanel('verdict')}
                      aria-label="Hide review verdict panel"
                      title="Hide review verdict panel"
                    />
                  </div>
                )}
              >
                <div className="bench-lab-card-content">
                  {!selectedRun ? (
                    <Empty description="Select a run" image={Empty.PRESENTED_IMAGE_SIMPLE} />
                  ) : (
                    <div className="bench-lab-info">
                      <div className="bench-lab-info-section">
                        <Text type="secondary">Verdict</Text>
                        {selectedRun.human_verdict ? (
                          <Text style={{ whiteSpace: 'normal', lineHeight: 1.35 }}>
                            {formatBenchmarkVerdictLabel(selectedRun.human_verdict, selectedRun)}
                          </Text>
                        ) : (
                          <Text>No verdict yet</Text>
                        )}
                      </div>
                      <div className="bench-lab-info-row">
                        <Text type="secondary">Review comment</Text>
                        <Text>{selectedRun.review_comment || '—'}</Text>
                      </div>
                      <div className="bench-lab-info-row">
                        <Text type="secondary">Line comments</Text>
                        <Text>{verdictLineCommentsCount}</Text>
                      </div>
                    </div>
                  )}
                </div>
              </Card>
            )}
          </div>
        )}

        {!hasAnyPanelVisible && (
          <div className="bench-lab-empty-panels">
            <Empty
              description="All panels are hidden. Use Views to show panels."
              image={Empty.PRESENTED_IMAGE_SIMPLE}
            />
          </div>
        )}
      </div>

      {contextMenuState.open && canEditReview && (
        <div
          className="benchmark-editor-context-menu"
          style={{
            position: 'fixed',
            left: contextMenuState.x,
            top: contextMenuState.y,
            zIndex: 1500,
          }}
          onContextMenu={(event) => event.preventDefault()}
        >
          <Button
            type="text"
            onClick={() => {
              closeContextMenu();
              openLineCommentDraft(contextMenuState.side, contextMenuState.line, contextMenuState.path);
            }}
          >
            {contextMenuCommentExists ? 'Edit line comment' : 'Add line comment'}
          </Button>
        </div>
      )}

      <Modal
        title="Line comment"
        open={!!lineCommentDraft}
        onCancel={() => setLineCommentDraft(null)}
        onOk={saveLineCommentDraft}
        okText="Save"
        okButtonProps={{ disabled: !canEditReview }}
      >
        <Space direction="vertical" size={10} style={{ width: '100%' }}>
          <Text>
            {lineCommentDraft?.path || '—'} • {lineCommentDraft?.side}:{lineCommentDraft?.line}
          </Text>
          <Input.TextArea
            rows={4}
            value={lineCommentDraft?.text || ''}
            onChange={(event) => setLineCommentDraft((prev) => (prev ? { ...prev, text: event.target.value } : prev))}
            disabled={!canEditReview}
            placeholder="Describe issue or note"
          />
          <Text type="secondary">Leave empty and save to remove comment.</Text>
        </Space>
      </Modal>

      <Drawer
        title="Review & Verdict"
        placement="right"
        width={460}
        getContainer={portalContainer || document.body}
        open={reviewPanelOpen}
        onClose={() => setReviewPanelOpen(false)}
        footer={canEditReview ? (
          <Space direction="vertical" size={8} style={{ width: '100%' }}>
            <Text className="muted">Verdict</Text>
            <div className="benchmark-verdict-actions">
              <Button
                type="primary"
                icon={<CheckCircleOutlined />}
                onClick={() => submitVerdict('SKILL_USEFUL')}
                loading={submittingVerdict}
              >
                Skill useful
              </Button>
              <Button
                danger
                icon={<CloseCircleOutlined />}
                onClick={() => submitVerdict('SKILL_NOT_HELPFUL')}
                loading={submittingVerdict}
              >
                Skill not helpful
              </Button>
              <Button
                icon={<MinusCircleOutlined />}
                onClick={() => submitVerdict('NEUTRAL')}
                loading={submittingVerdict}
              >
                Neutral
              </Button>
            </div>
          </Space>
        ) : null}
      >
        {canOpenReviewPanel ? (
          <Space direction="vertical" size={12} style={{ width: '100%' }}>
            <Text className="muted">Review comments</Text>
            {canEditReview && (
              <Text type="secondary">Right click in Results editor and choose "Add line comment".</Text>
            )}
            {commentGroups.length === 0 ? (
              <List
                size="small"
                bordered
                locale={{ emptyText: 'No line comments yet.' }}
                dataSource={[]}
              />
            ) : (
              <Collapse
                className="benchmark-comments-collapse"
                items={commentGroups.map((group) => ({
                  key: group.key,
                  label: `${group.side} • ${group.path}`,
                  extra: <Text type="secondary" className="mono">{group.runRef}</Text>,
                  children: (
                    <List
                      size="small"
                      dataSource={group.comments}
                      renderItem={(item) => (
                        <List.Item
                          actions={[
                            <Button key="jump" type="link" size="small" onClick={() => focusLineComment(item)}>
                              Jump
                            </Button>,
                            canEditReview ? (
                              <Button
                                key="edit"
                                type="link"
                                size="small"
                                onClick={() => openLineCommentDraft(item.side, item.line, item.path)}
                              >
                                Edit
                              </Button>
                            ) : null,
                            canEditReview ? (
                              <Button
                                key="delete"
                                type="link"
                                danger
                                size="small"
                                onClick={() => removeLineComment(item)}
                              >
                                Delete
                              </Button>
                            ) : null,
                          ].filter(Boolean)}
                        >
                          <List.Item.Meta
                            title={`${item.side}:${item.line}`}
                            description={item.text}
                          />
                        </List.Item>
                      )}
                    />
                  ),
                }))}
              />
            )}

            <Text className="muted">General comment</Text>
            <Input.TextArea
              rows={5}
              value={reviewComment}
              onChange={(event) => setReviewComment(event.target.value)}
              placeholder="Overall conclusion and important observations"
              disabled={!canEditReview}
            />

            {String(selectedRun?.status || '').toUpperCase() === 'COMPLETED' && (
              <>
                <Text className="muted">Saved verdict</Text>
                {selectedRun?.human_verdict ? (
                  <Tag
                    color={verdictColor(selectedRun.human_verdict)}
                    style={{ fontSize: 14, padding: '4px 12px' }}
                  >
                    {formatBenchmarkVerdictLabel(selectedRun.human_verdict, selectedRun)}
                  </Tag>
                ) : (
                  <Text>No verdict submitted.</Text>
                )}
              </>
            )}
          </Space>
        ) : (
          <Text type="secondary">Verdict becomes available after run comparison is ready.</Text>
        )}
      </Drawer>

      <Modal
        title="Run Benchmark"
        open={configDialogOpen}
        onCancel={() => setConfigDialogOpen(false)}
        width={560}
        footer={(
          <Space>
            <Button onClick={() => setConfigDialogOpen(false)}>Cancel</Button>
            <Button
              type="default"
              icon={<PlayCircleOutlined />}
              loading={starting}
              disabled={starting || !projectId}
              onClick={async () => {
                const started = await handleStartRun();
                if (started) {
                  setConfigDialogOpen(false);
                }
              }}
            >
              Run Comparison
            </Button>
          </Space>
        )}
      >
        <div className="bench-lab-form">
          <div className="bench-lab-form-row">
            <Text type="secondary" className="bench-lab-form-label">Project</Text>
            <Select
              placeholder="Select project"
              value={projectId || undefined}
              options={projects.map((project) => ({
                value: project.id,
                label: `${project.name}${project.default_branch ? ` (${project.default_branch})` : ''}`,
              }))}
              onChange={setProjectId}
              className="dialog-input"
            />
          </div>
          <div className="bench-lab-form-row">
            <Text type="secondary" className="bench-lab-form-label">Instruction</Text>
            <Input.TextArea
              className="bench-lab-instruction"
              value={instruction}
              onChange={(e) => setInstruction(e.target.value)}
              autoSize={{ minRows: 4, maxRows: 10 }}
              placeholder="Task for the coding agent…"
            />
          </div>
          {benchCase?.artifact_type && benchCase?.artifact_id && (
            <div className="bench-lab-form-row">
              <Text type="secondary" className="bench-lab-form-label">
                Version A
                {' '}
                <span className="bench-lab-artifact-badge">{benchCase.artifact_id}</span>
              </Text>
              <Select
                value={resolveEffectiveVersionId(versionAId, versionsA) || undefined}
                onChange={(v) => setVersionAId(v || null)}
                options={versionOptions(versionsA)}
                className="dialog-input"
              />
            </div>
          )}
          {benchCase?.artifact_type && benchCase?.artifact_id_b && (
            <div className="bench-lab-form-row">
              <Text type="secondary" className="bench-lab-form-label">
                Version B
                {' '}
                <span className="bench-lab-artifact-badge">{benchCase.artifact_id_b}</span>
              </Text>
              <Select
                value={resolveEffectiveVersionId(versionBId, versionsB) || undefined}
                onChange={(v) => setVersionBId(v || null)}
                options={versionOptions(versionsB)}
                className="dialog-input"
              />
            </div>
          )}
        </div>
      </Modal>
    </div>
  );
}
