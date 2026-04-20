import React, { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import {
  Button, Card, Empty, Select, Space, Spin, Tag, Tabs, Tree, Typography, message,
} from 'antd';
import {
  FileOutlined, FolderOutlined,
  PlayCircleOutlined, RedoOutlined, ReloadOutlined,
} from '@ant-design/icons';
import { useNavigate, useParams } from 'react-router-dom';
import Editor, { DiffEditor } from '@monaco-editor/react';
import { apiRequest } from '../api/request.js';
import StatusTag from '../components/StatusTag.jsx';
import { useThemeMode } from '../theme/ThemeContext.jsx';
import { configureMonacoThemes, getMonacoThemeName } from '../utils/monacoTheme.js';

const { Text } = Typography;
const CODING_AGENT_OPTIONS = [
  { value: 'qwen', label: 'qwen' },
  { value: 'gigacode', label: 'gigacode' },
  { value: 'claude', label: 'claude' },
];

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


function shortId(id) {
  if (!id) return '—';
  return String(id).slice(0, 8);
}

function buildFileTree(files) {
  const root = { key: '__root__', title: 'Files', children: [], isLeaf: false };
  const dirs = {};
  for (const f of files) {
    const parts = f.path.split('/');
    let current = root;
    for (let i = 0; i < parts.length - 1; i += 1) {
      const dirKey = parts.slice(0, i + 1).join('/');
      if (!dirs[dirKey]) {
        const node = {
          key: dirKey,
          title: parts[i],
          icon: <FolderOutlined />,
          children: [],
          isLeaf: false,
        };
        current.children.push(node);
        dirs[dirKey] = node;
      }
      current = dirs[dirKey];
    }
    const hasDiff = f.content_a !== f.content_b || f.exists_a !== f.exists_b;
    current.children.push({
      key: f.path,
      title: (
        <span className={hasDiff ? 'bench-lab-file--diff' : ''}>
          {parts[parts.length - 1]}
        </span>
      ),
      icon: <FileOutlined />,
      isLeaf: true,
    });
  }
  return root.children.length > 0 ? root.children : [];
}

function BenchmarkFlowGraph({ run }) {
  const nodes = [
    { id: 'ai_node', label: 'AI', icon: '🤖' },
    { id: 'approval_node', label: 'Approval', icon: '👤' },
    { id: 'end_node', label: 'End', icon: '⬛' },
  ];

  function nodeStatus(nodeId) {
    if (!run) return null;
    const s = run.status;
    if (nodeId === 'ai_node') {
      if (s === 'RUNNING') return 'running';
      if (s === 'WAITING_COMPARISON' || s === 'COMPLETED') return 'succeeded';
      if (s === 'FAILED') return 'failed';
    }
    if (nodeId === 'approval_node') {
      if (s === 'WAITING_COMPARISON') return 'running';
      if (s === 'COMPLETED') return 'succeeded';
    }
    if (nodeId === 'end_node') {
      if (s === 'COMPLETED') return 'succeeded';
    }
    return null;
  }

  return (
    <div className="bench-lab-graph">
      {nodes.map((node, idx) => {
        const ns = nodeStatus(node.id);
        return (
          <React.Fragment key={node.id}>
            <div className={`bench-lab-graph-node bench-lab-graph-node--${ns || 'idle'}`}>
              <div className="bench-lab-graph-node-icon">{node.icon}</div>
              <div className="bench-lab-graph-node-label">{node.label}</div>
              {ns && <div className="bench-lab-graph-node-status">{formatStatus(ns)}</div>}
            </div>
            {idx < nodes.length - 1 && (
              <div className="bench-lab-graph-arrow">→</div>
            )}
          </React.Fragment>
        );
      })}
    </div>
  );
}

export default function BenchmarkLab() {
  const { caseId } = useParams();
  const navigate = useNavigate();
  const { isDark } = useThemeMode();
  const monacoRef = useRef(null);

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
  const [loading, setLoading] = useState(false);
  const [starting, setStarting] = useState(false);
  const [centerTab, setCenterTab] = useState('graph');
  const [selectedFilePath, setSelectedFilePath] = useState(null);

  // Form state
  const [instruction, setInstruction] = useState('');
  const [versionAId, setVersionAId] = useState(null);
  const [versionBId, setVersionBId] = useState(null);
  const [projectId, setProjectId] = useState(null);
  const [codingAgent, setCodingAgent] = useState(null);

  const monacoTheme = getMonacoThemeName(isDark);

  function handleEditorMount(editor, monaco) {
    monacoRef.current = { editor, monaco };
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
        await loadVersions(bc);
      }
      if (sortedRuns.length > 0 && !selectedRunId) {
        setSelectedRunId(sortedRuns[0].id);
      }
    } catch (err) {
      message.error(err.message || 'Failed to load');
    } finally {
      setLoading(false);
    }
  }, [caseId, selectedRunId, loadVersions]);

  useEffect(() => { load(); }, [caseId]);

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
      setSelectedFilePath(null);
    } catch (err) {
      message.error(err.message || 'Failed to load run');
    }
  }, []);

  useEffect(() => {
    if (selectedRunId) loadRun(selectedRunId);
  }, [selectedRunId, loadRun]);

  useEffect(() => {
    if (!selectedRunId || !selectedRun) return undefined;
    if (selectedRun.status !== 'RUNNING') return undefined;
    const timer = setInterval(() => loadRun(selectedRunId), 5000);
    return () => clearInterval(timer);
  }, [selectedRunId, selectedRun?.status, loadRun]);

  // Load skill content for Edit A/B tabs
  useEffect(() => {
    if (!benchCase) return;
    async function fetchContent(type, id, versionId, setter) {
      if (!type || !id) { setter(null); return; }
      try {
        const endpoint = type === 'SKILL' ? `/skills/${encodeURIComponent(id)}` : `/rules/${encodeURIComponent(id)}`;
        const data = await apiRequest(endpoint);
        setter(data?.skill_markdown || data?.rule_markdown || data?.description || null);
      } catch (_) { setter(null); }
    }
    fetchContent(benchCase.artifact_type, benchCase.artifact_id, versionAId, setSkillContentA);
    fetchContent(benchCase.artifact_type, benchCase.artifact_id_b, versionBId, setSkillContentB);
  }, [benchCase?.artifact_id, benchCase?.artifact_id_b, versionAId, versionBId]);

  const handleStartRun = async () => {
    if (!caseId || !benchCase) return;
    setStarting(true);
    try {
      const payload = {
        case_id: caseId,
        instruction_override: (instruction && instruction !== benchCase.instruction) ? instruction : null,
        project_id_override: (projectId && projectId !== benchCase.project_id) ? projectId : null,
        coding_agent: codingAgent || runtimeCodingAgent || null,
        artifact_version_id_override: versionAId || null,
        artifact_version_id_b_override: versionBId || null,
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
        body: JSON.stringify({}),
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

  const versionOptions = (versions) => [
    { value: '', label: 'Latest (auto)' },
    ...(versions || []).map((v) => ({
      value: v.version_id || '',
      label: `${v.version} (${v.status})`,
    })),
  ];

  const projectName = (id) => projects.find((p) => p.id === id)?.name || id;

  const fileTreeData = useMemo(() => buildFileTree(fileComparison), [fileComparison]);

  const selectedFile = useMemo(
    () => fileComparison.find((f) => f.path === selectedFilePath),
    [fileComparison, selectedFilePath],
  );

  const diffFiles = useMemo(
    () => fileComparison.filter((f) => f.content_a !== f.content_b || f.exists_a !== f.exists_b),
    [fileComparison],
  );

  const tabItems = [
    {
      key: 'graph',
      label: 'Graph',
      children: (
        <div className="bench-lab-tab-content">
          {selectedRun ? (
            <BenchmarkFlowGraph run={selectedRun} />
          ) : (
            <Empty description="Select a run to view graph" image={Empty.PRESENTED_IMAGE_SIMPLE} />
          )}
        </div>
      ),
    },
    {
      key: 'diff',
      label: `Diff${fileComparison.length > 0 ? ` (${diffFiles.length} changed)` : ''}`,
      children: (
        <div className="bench-lab-diff-pane">
          {fileComparison.length === 0 ? (
            <Empty
              description={
                selectedRun
                  ? selectedRun.status === 'RUNNING'
                    ? 'Run still executing…'
                    : 'No file comparison available'
                  : 'Select a run to view diff'
              }
              image={Empty.PRESENTED_IMAGE_SIMPLE}
              style={{ margin: 'auto' }}
            />
          ) : (
            <>
              <div className="bench-lab-diff-tree">
                <Tree
                  treeData={fileTreeData}
                  selectedKeys={selectedFilePath ? [selectedFilePath] : []}
                  onSelect={(keys) => setSelectedFilePath(keys[0] || null)}
                  defaultExpandAll
                  showIcon
                  blockNode
                  className="bench-lab-file-tree"
                />
              </div>
              <div className="bench-lab-diff-editor">
                {selectedFile ? (
                  <DiffEditor
                    original={selectedFile.content_a || ''}
                    modified={selectedFile.content_b || ''}
                    language="plaintext"
                    theme={monacoTheme}
                    options={{
                      readOnly: true,
                      minimap: { enabled: false },
                      renderSideBySide: true,
                      fontSize: 12,
                      wordWrap: 'on',
                    }}
                    onMount={(editor, monaco) => {
                      configureMonacoThemes(monaco);
                      monaco.editor.setTheme(monacoTheme);
                    }}
                  />
                ) : (
                  <Empty description="Select a file" image={Empty.PRESENTED_IMAGE_SIMPLE} style={{ margin: 'auto' }} />
                )}
              </div>
            </>
          )}
        </div>
      ),
    },
    {
      key: 'edit-a',
      label: `Edit A${benchCase?.artifact_id ? ` (${benchCase.artifact_id})` : ''}`,
      children: (
        <div className="bench-lab-tab-content">
          {skillContentA ? (
            <Editor
              defaultLanguage="markdown"
              value={skillContentA}
              theme={monacoTheme}
              options={{ readOnly: true, minimap: { enabled: false }, fontSize: 12, wordWrap: 'on' }}
              onMount={handleEditorMount}
            />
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
          {skillContentB ? (
            <Editor
              defaultLanguage="markdown"
              value={skillContentB}
              theme={monacoTheme}
              options={{ readOnly: true, minimap: { enabled: false }, fontSize: 12, wordWrap: 'on' }}
              onMount={handleEditorMount}
            />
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
      <div className="bench-lab-body">
        {/* ── Left: Run form + Runs history ── */}
        <div className="bench-lab-left">
          <Card className="bench-lab-card bench-lab-card--form" size="small" title="Run Configuration">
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
          </Card>

          <Card
            className="bench-lab-card bench-lab-card--runs"
            size="small"
            title={
              <Space size={4}>
                <span>Runs</span>
                <Tag style={{ marginLeft: 2 }}>{runs.length}</Tag>
              </Space>
            }
            extra={
              <Button size="small" icon={<ReloadOutlined />} onClick={load} loading={loading} type="text" />
            }
          >
            <div className="bench-lab-runs-list">
              {runs.length === 0 && (
                <Empty description="No runs yet" image={Empty.PRESENTED_IMAGE_SIMPLE} style={{ padding: '16px 0' }} />
              )}
              {runs.map((run, idx) => {
                const isSelected = run.id === selectedRunId;
                return (
                  <div
                    key={run.id}
                    role="button"
                    tabIndex={0}
                    className={`bench-lab-run-item${isSelected ? ' bench-lab-run-item--selected' : ''}`}
                    onClick={() => setSelectedRunId(run.id)}
                    onKeyDown={(e) => e.key === 'Enter' && setSelectedRunId(run.id)}
                  >
                    <div className="bench-lab-run-item-header">
                      <span className="bench-lab-run-item-num">#{runs.length - idx}</span>
                      <StatusTag value={String(run.status || '').toLowerCase()} />
                      {run.human_verdict && (
                        <Tag color={verdictColor(run.human_verdict)} style={{ margin: 0, fontSize: 10 }}>
                          {formatStatus(run.human_verdict)}
                        </Tag>
                      )}
                      {run.source_run_id && (
                        <Tag color="purple" style={{ margin: 0, fontSize: 10 }}>rerun</Tag>
                      )}
                    </div>
                    <div className="bench-lab-run-item-versions">
                      {run.artifact_id || '—'}
                      {' vs '}
                      {run.artifact_id_b || 'control'}
                    </div>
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
                  </div>
                );
              })}
            </div>
          </Card>
        </div>

        {/* ── Center: Tabs ── */}
        <div className="bench-lab-center">
          <Card className="bench-lab-card bench-lab-card--center" size="small" bodyStyle={{ padding: 0, display: 'flex', flexDirection: 'column', flex: '1 1 auto', minHeight: 0 }}>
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

        {/* ── Right: Run info ── */}
        <div className="bench-lab-right">
          <Card className="bench-lab-card bench-lab-card--info" size="small" title="Run Info">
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
                    <Text>{projectName(selectedRun.project_id) || '—'}</Text>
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
          </Card>
        </div>
      </div>
    </div>
  );
}
