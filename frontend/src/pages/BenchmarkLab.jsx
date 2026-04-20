import React, { useCallback, useEffect, useMemo, useState } from 'react';
import {
  Badge, Button, Card, Dropdown, Empty, List, Segmented, Select, Space, Spin, Tag, Tabs, Tree, Typography, message,
} from 'antd';
import {
  DownOutlined, EyeInvisibleOutlined, EyeOutlined, ExperimentOutlined,
  PlayCircleOutlined, RedoOutlined, ReloadOutlined,
} from '@ant-design/icons';
import { useNavigate, useParams } from 'react-router-dom';
import Editor from '@monaco-editor/react';
import { apiRequest } from '../api/request.js';
import StatusTag from '../components/StatusTag.jsx';
import { useThemeMode } from '../theme/ThemeContext.jsx';
import { configureMonacoThemes, getMonacoThemeName } from '../utils/monacoTheme.js';
import { toRussianError } from '../utils/errorMessages.js';
import LiveGraph from '../components/run/LiveGraph.jsx';
import { useRunPolling } from '../hooks/useRunPolling.js';

const { Text, Title } = Typography;
const CODING_AGENT_OPTIONS = [
  { value: 'qwen', label: 'qwen' },
  { value: 'gigacode', label: 'gigacode' },
  { value: 'claude', label: 'claude' },
];
const BENCHMARK_LAB_PANELS = [
  { key: 'config', label: 'Run Configuration' },
  { key: 'runs', label: 'Runs' },
  { key: 'workbench', label: 'Workbench' },
  { key: 'info', label: 'Run Info' },
];
const FILE_FILTER_OPTIONS = [
  { label: 'Different', value: 'different' },
  { label: 'All', value: 'all' },
  { label: 'Same', value: 'same' },
];
const ACTIVE_BENCHMARK_RUN_STATUSES = ['CREATED', 'RUNNING', 'WAITING_COMPARISON', 'WAITING_GATE', 'WAITING_PUBLISH', 'PUBLISH_FAILED'];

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

function parseMajor(version) {
  if (!version) return null;
  const [major] = String(version).split('.');
  const parsed = Number.parseInt(major, 10);
  return Number.isFinite(parsed) ? parsed : null;
}

function resolveVersionLabelById(versions, versionId) {
  if (!versionId) return null;
  return (versions || []).find((item) => item.version_id === versionId)?.version || null;
}

function createIdempotencyKey() {
  if (globalThis?.crypto?.randomUUID) {
    return globalThis.crypto.randomUUID();
  }
  return `bench-lab-${Date.now()}-${Math.random().toString(36).slice(2)}`;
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

export default function BenchmarkLab() {
  const { caseId } = useParams();
  const navigate = useNavigate();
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
  const [visiblePanels, setVisiblePanels] = useState(['config', 'runs', 'workbench', 'info']);
  const [resultsSelectedFilePath, setResultsSelectedFilePath] = useState(null);
  const [resultsFileFilter, setResultsFileFilter] = useState('different');

  // Form state
  const [instruction, setInstruction] = useState('');
  const [versionAId, setVersionAId] = useState(null);
  const [versionBId, setVersionBId] = useState(null);
  const [projectId, setProjectId] = useState(null);
  const [codingAgent, setCodingAgent] = useState(null);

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

  function handleEditorMount(_editor, monaco) {
    configureMonacoThemes(monaco);
    monaco.editor.setTheme(monacoTheme);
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
    artifact_version_id_override: versionAId || null,
    artifact_version_id_b_override: versionBId || null,
  }), [
    instruction,
    benchCase?.instruction,
    projectId,
    benchCase?.project_id,
    codingAgent,
    runtimeCodingAgent,
    versionAId,
    versionBId,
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
    } catch (err) {
      message.error(err.message || 'Failed to start run');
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
          headers: { 'Idempotency-Key': createIdempotencyKey() },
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
          headers: { 'Idempotency-Key': createIdempotencyKey() },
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

  const versionOptions = (versions) => [
    { value: '', label: 'Latest (auto)' },
    ...(versions || []).map((v) => ({
      value: v.version_id || '',
      label: `${v.version} (${v.status})`,
    })),
  ];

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
  const showLeftColumn = visiblePanels.includes('config') || visiblePanels.includes('runs');
  const showCenterColumn = visiblePanels.includes('workbench');
  const showRightColumn = visiblePanels.includes('info');

  const diffFiles = useMemo(
    () => fileComparison.filter((f) => isFileDifferent(f)),
    [fileComparison],
  );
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
            minimap: { enabled: false },
            scrollBeyondLastLine: false,
            wordWrap: 'off',
            fontSize: 13,
            automaticLayout: true,
            scrollbar: { vertical: 'auto', horizontal: 'auto', verticalScrollbarSize: 10, horizontalScrollbarSize: 10 },
          }}
          onMount={handleEditorMount}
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
      label: `Results${fileComparison.length > 0 ? ` (${diffFiles.length} changed)` : ''}`,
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
                  options={{ readOnly: false, minimap: { enabled: false }, fontSize: 12, wordWrap: 'on' }}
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
                  options={{ readOnly: false, minimap: { enabled: false }, fontSize: 12, wordWrap: 'on' }}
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
          <ExperimentOutlined />
          <Title level={4} style={{ margin: 0 }}>
            Benchmark Lab — {headerCaseTitle}{headerProjectName ? `: on project "${headerProjectName}"` : ''}
          </Title>
          {selectedRun && (
            <Tag color={benchmarkRunStatusColor(selectedRun.status)}>
              {String(selectedRun.status || '').toLowerCase()}
            </Tag>
          )}
        </Space>
        <Space>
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
            {visiblePanels.includes('config') && (
              <Card
                className="bench-lab-card bench-lab-card--form"
                size="small"
                title={(
                  <div className="flow-debugger-panel-head flow-debugger-panel-head--card-title">
                    <Text strong style={{ fontSize: 12 }}>Run Configuration</Text>
                    <Button
                      className="flow-debugger-hide-btn"
                      type="text"
                      size="small"
                      icon={<EyeInvisibleOutlined />}
                      onClick={() => hidePanel('config')}
                    >
                      Hide
                    </Button>
                  </div>
                )}
              >
                <div className="bench-lab-card-content">
                  <div className="bench-lab-form">
                    <div className="bench-lab-form-row">
                      <Text type="secondary" className="bench-lab-form-label">Instruction</Text>
                      <textarea
                        className="bench-lab-instruction"
                        value={instruction}
                        onChange={(e) => setInstruction(e.target.value)}
                        rows={4}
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
                          value={versionAId || ''}
                          onChange={(v) => setVersionAId(v || null)}
                          options={versionOptions(versionsA)}
                          size="small"
                          style={{ width: '100%' }}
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
                          value={versionBId || ''}
                          onChange={(v) => setVersionBId(v || null)}
                          options={versionOptions(versionsB)}
                          size="small"
                          style={{ width: '100%' }}
                        />
                      </div>
                    )}
                    <div className="bench-lab-form-row">
                      <Text type="secondary" className="bench-lab-form-label">Project</Text>
                      <Select
                        value={projectId}
                        onChange={setProjectId}
                        options={projects.map((p) => ({ value: p.id, label: p.name }))}
                        size="small"
                        style={{ width: '100%' }}
                      />
                    </div>
                    <div className="bench-lab-form-row">
                      <Text type="secondary" className="bench-lab-form-label">Agent</Text>
                      <Select
                        value={codingAgent || runtimeCodingAgent}
                        onChange={setCodingAgent}
                        options={CODING_AGENT_OPTIONS}
                        size="small"
                        style={{ width: '100%' }}
                      />
                    </div>
                    <Button
                      type="primary"
                      icon={<PlayCircleOutlined />}
                      loading={starting}
                      onClick={handleStartRun}
                      style={{ width: '100%', marginTop: 4 }}
                    >
                      Run Comparison
                    </Button>
                  </div>
                </div>
              </Card>
            )}

            {visiblePanels.includes('runs') && (
              <Card
                className="bench-lab-card bench-lab-card--runs"
                size="small"
                title={(
                  <div className="flow-debugger-panel-head flow-debugger-panel-head--card-title">
                    <Space size={4}>
                      <Text strong style={{ fontSize: 12 }}>Runs</Text>
                      <Tag style={{ marginLeft: 2 }}>{runs.length}</Tag>
                    </Space>
                    <Space size={4}>
                      <Button size="small" icon={<ReloadOutlined />} onClick={load} loading={loading} type="text" />
                      <Button
                        className="flow-debugger-hide-btn"
                        type="text"
                        size="small"
                        icon={<EyeInvisibleOutlined />}
                        onClick={() => hidePanel('runs')}
                      >
                        Hide
                      </Button>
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
                              <Badge status={benchmarkRunStatusColor(run.status)} />
                              <Text style={{ fontSize: 12 }} ellipsis>
                                #{runs.length - idx}
                              </Text>
                              <StatusTag value={String(run.status || '').toLowerCase()} />
                              {run.human_verdict && (
                                <Tag color={verdictColor(run.human_verdict)} style={{ margin: 0, fontSize: 10 }}>
                                  {formatStatus(run.human_verdict)}
                                </Tag>
                              )}
                              {run.source_run_id && (
                                <Tag color="purple" style={{ margin: 0, fontSize: 10 }}>rerun</Tag>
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
          <div className="bench-lab-center">
            <Card
              className="bench-lab-card bench-lab-card--center"
              size="small"
              title={(
                <div className="flow-debugger-panel-head flow-debugger-panel-head--card-title">
                  <Text strong style={{ fontSize: 12 }}>Workbench</Text>
                  <Button
                    className="flow-debugger-hide-btn"
                    type="text"
                    size="small"
                    icon={<EyeInvisibleOutlined />}
                    onClick={() => hidePanel('workbench')}
                  >
                    Hide
                  </Button>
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
                tabBarStyle={{ marginBottom: 0, paddingLeft: 12, paddingRight: 12 }}
              />
            </Card>
          </div>
        )}

        {showRightColumn && (
          <div className="bench-lab-right">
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
                  >
                    Hide
                  </Button>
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
                      <StatusTag value={String(selectedRun.status || '').toLowerCase()} />
                    </div>
                    {selectedRun.human_verdict && (
                      <div className="bench-lab-info-row">
                        <Text type="secondary">Verdict</Text>
                        <Tag color={verdictColor(selectedRun.human_verdict)}>
                          {formatStatus(selectedRun.human_verdict)}
                        </Tag>
                      </div>
                    )}
                    <div className="bench-lab-info-row">
                      <Text type="secondary">Agent</Text>
                      <Text>{selectedRun.coding_agent || '—'}</Text>
                    </div>
                    <div className="bench-lab-info-row">
                      <Text type="secondary">Project</Text>
                      <Text>{headerProjectName || '—'}</Text>
                    </div>
                  </div>
                  <div className="bench-lab-info-divider" />
                  <div className="bench-lab-info-section">
                    <Text type="secondary" strong style={{ fontSize: 11, textTransform: 'uppercase' }}>Artifacts</Text>
                    <div className="bench-lab-info-row">
                      <Text type="secondary">Run A</Text>
                      <Text className="mono" style={{ fontSize: 11 }}>
                        {selectedRun.artifact_id || '—'}
                        {selectedRun.artifact_version_id && (
                          <span className="bench-lab-version-pin"> @{shortId(selectedRun.artifact_version_id)}</span>
                        )}
                      </Text>
                    </div>
                    <div className="bench-lab-info-row">
                      <Text type="secondary">Run B</Text>
                      <Text className="mono" style={{ fontSize: 11 }}>
                        {selectedRun.artifact_id_b || 'control'}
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
                    <Text type="secondary" strong style={{ fontSize: 11, textTransform: 'uppercase' }}>Timing</Text>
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
                  {fileComparison.length > 0 && (
                    <>
                      <div className="bench-lab-info-divider" />
                      <div className="bench-lab-info-section">
                        <Text type="secondary" strong style={{ fontSize: 11, textTransform: 'uppercase' }}>Files</Text>
                        <div className="bench-lab-info-row">
                          <Text type="secondary">Total</Text>
                          <Text>{fileComparison.length}</Text>
                        </div>
                        <div className="bench-lab-info-row">
                          <Text type="secondary">Changed</Text>
                          <Tag color="orange">{diffFiles.length}</Tag>
                        </div>
                      </div>
                    </>
                  )}
                  <div className="bench-lab-info-divider" />
                  <div className="bench-lab-info-section">
                    <Button
                      size="small"
                      style={{ width: '100%' }}
                      onClick={() => navigate(`/benchmark/${selectedRun.id}`)}
                    >
                      Open Full Review
                    </Button>
                  </div>
                </div>
                )}
              </div>
            </Card>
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
    </div>
  );
}
