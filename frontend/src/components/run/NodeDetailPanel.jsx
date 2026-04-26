import { useCallback, useEffect, useRef, useState } from 'react';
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
  message,
} from 'antd';
import {
  BranchesOutlined,
  CheckCircleOutlined,
  CloudUploadOutlined,
  CloseCircleOutlined,
  LinkOutlined,
  LoadingOutlined,
  MinusCircleOutlined,
  SyncOutlined,
} from '@ant-design/icons';
import Editor from '@monaco-editor/react';
import AuditTab from './AuditTab.jsx';
import StatusTag from '../StatusTag.jsx';
import { apiRequest } from '../../api/request.js';
import { useThemeMode } from '../../theme/ThemeContext.jsx';
import { configureMonacoThemes, getMonacoThemeName } from '../../utils/monacoTheme.js';

const { Text, Title } = Typography;

const STATUS_COLORS = {
  succeeded: 'success',
  failed: 'error',
  running: 'processing',
  created: 'default',
  skipped: 'default',
};

function shortSha(value) {
  if (!value) {
    return '—';
  }
  return String(value).slice(0, 10);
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
  if (['created', 'running', 'waiting_gate'].includes(run.status)) {
    return 'Publish not started yet';
  }
  if (['failed', 'cancelled'].includes(run.status)) {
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
  if (['created', 'running', 'waiting_gate'].includes(run.status)) {
    return 'Workflow is still in progress. Publish starts after terminal node.';
  }
  if (['failed', 'cancelled'].includes(run.status)) {
    return 'Run ended before publish phase, so publish pipeline was skipped.';
  }
  if (run.publish_mode === 'branch') {
    return 'Runtime prepares final commit and pushes work branch without creating pull request.';
  }
  if (run.publish_mode === 'local') {
    return 'Legacy mode: runtime prepares a final local commit without push and without PR.';
  }
  if (run.publish_mode === 'pr') {
    return 'Runtime prepares final commit, pushes work branch and opens pull request.';
  }
  return 'Publish mode is not set for this run.';
}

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
        offsetRef.current = data.offset;
      }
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

export default function NodeDetailPanel({
  nodeModel,
  nodeExecution,
  runId,
  run = null,
  nodeExecutions = [],
  onRunUpdated,
}) {
  const { isDark } = useThemeMode();
  const monacoTheme = getMonacoThemeName(isDark);
  const [renderedPrompt, setRenderedPrompt] = useState('');
  const [promptLoading, setPromptLoading] = useState(false);
  const [promptError, setPromptError] = useState('');
  const [executionSkillRefs, setExecutionSkillRefs] = useState([]);
  const [skillContents, setSkillContents] = useState([]);
  const [skillsLoading, setSkillsLoading] = useState(false);
  const [skillsError, setSkillsError] = useState('');
  const [retryPublishLoading, setRetryPublishLoading] = useState(false);

  const instruction = nodeModel?.data?.instruction || nodeModel?.instruction || '';
  const executionContext = nodeModel?.data?.executionContext || nodeModel?.executionContext || [];
  const producedArtifacts = nodeModel?.data?.producedArtifacts || nodeModel?.producedArtifacts || [];
  const configuredSkillRefs = nodeModel?.data?.skillRefs || nodeModel?.skillRefs || [];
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
  const nodeKind = nodeModel?.data?.nodeKind || nodeModel?.nodeKind || '';
  const isAiNode = String(nodeKind || '').toLowerCase() === 'ai';

  useEffect(() => {
    let cancelled = false;

    const loadAiExecutionDetails = async () => {
      setRenderedPrompt('');
      setPromptError('');
      setExecutionSkillRefs([]);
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
      message.error(err.message || 'Failed to retry publish');
    } finally {
      setRetryPublishLoading(false);
    }
  }, [onRunUpdated, runId]);

  if (!nodeModel) {
    if (!runId) {
      return (
        <div style={{ padding: 24, color: '#888' }}>
          <Text type="secondary">Select a run to view details</Text>
        </div>
      );
    }

    const publishPhaseVisible = isPublishPhaseVisible(run);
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
        status: publishPhaseVisible ? run?.push_status : null,
        hint: 'Push work branch to remote',
      },
      {
        key: 'pr',
        label: 'Pull Request',
        status: publishPhaseVisible ? run?.pr_status : null,
        hint: 'Open pull request to target branch',
      },
    ];

    return (
      <div style={{ height: '100%', display: 'flex', flexDirection: 'column' }}>
        <Tabs
          style={{ flex: 1, overflow: 'auto', padding: '0 8px' }}
          items={[
            {
              key: 'run-info',
              label: 'Run Info',
              children: (
                <Descriptions size="small" column={1} bordered>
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
                  <Descriptions.Item label="Publish Mode">
                    {run?.publish_mode ? <StatusTag value={run.publish_mode} /> : '—'}
                  </Descriptions.Item>
                </Descriptions>
              ),
            },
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
                          <div className="publish-meta-value mono">{shortSha(run?.publish_commit_sha)}</div>
                        </div>
                      </Col>
                      <Col xs={24} md={12} xl={6}>
                        <div className="publish-meta-card">
                          <Text className="publish-meta-label">PR</Text>
                          <div className="publish-meta-value">
                            {run?.pr_number ? `#${run.pr_number}` : '—'}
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

                  {run?.pr_url && (
                    <Card size="small" className="publish-link-card">
                      <Space size={8} wrap>
                        <LinkOutlined />
                        <Text strong>Pull request:</Text>
                        <a href={run.pr_url} target="_blank" rel="noreferrer" className="publish-pr-link">{run.pr_url}</a>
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
                            <Descriptions.Item label="Publish mode">{run?.publish_mode || '—'}</Descriptions.Item>
                            <Descriptions.Item label="PR commit strategy">{run?.pr_commit_strategy || '—'}</Descriptions.Item>
                            <Descriptions.Item label="Publish error step">{run?.publish_error_step || '—'}</Descriptions.Item>
                            <Descriptions.Item label="Final commit SHA">{run?.publish_commit_sha || '—'}</Descriptions.Item>
                            <Descriptions.Item label="PR URL">
                              {run?.pr_url ? (
                                <a href={run.pr_url} target="_blank" rel="noreferrer">{run.pr_url}</a>
                              ) : '—'}
                            </Descriptions.Item>
                            <Descriptions.Item label="PR number">{run?.pr_number ?? '—'}</Descriptions.Item>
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
                />
              ),
            },
          ]}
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
      {(executionContext.length > 0 || producedArtifacts.length > 0 || configuredSkillRefs.length > 0) && (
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

  const infoTab = nodeExecution ? (
    <div style={{ display: 'flex', flexDirection: 'column', gap: 12, marginTop: 8 }}>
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
        <div style={{ display: 'flex', flexDirection: 'column', gap: 8 }}>
          <Text strong>Skills used in this execution</Text>
          {skillsLoading && <Spin size="small" />}
          {!skillsLoading && skillsError && <Text type="danger">{skillsError}</Text>}
          {!skillsLoading && !skillsError && executionSkillRefs.length === 0 && (
            <Text type="secondary">No skills were attached to this AI node execution.</Text>
          )}
          {!skillsLoading && !skillsError && skillContents.length > 0 && (
            <Collapse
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
                  <Editor
                    height="220px"
                    language="markdown"
                    value={skill.textContent || '(empty)'}
                    beforeMount={configureMonacoThemes}
                    theme={monacoTheme}
                    options={{ readOnly: true, minimap: { enabled: false }, scrollBeyondLastLine: false, wordWrap: 'on' }}
                  />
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
    />
  ) : (
    <Text type="secondary">No execution yet</Text>
  );

  return (
    <div style={{ height: '100%', display: 'flex', flexDirection: 'column' }}>
      <Tabs
        className="node-detail-tabs"
        style={{ flex: 1, minHeight: 0 }}
        items={[
          { key: 'config', label: 'Node Instruction', children: configTab },
          { key: 'prompt', label: 'Prompt', children: promptTab },
          ...(isAiNode ? [{ key: 'summary', label: 'Summary', children: summaryTab }] : []),
          { key: 'log', label: 'Log', children: logTab },
          { key: 'info', label: 'Info', children: infoTab },
          { key: 'audit', label: 'Audit', children: auditTab },
        ]}
      />
    </div>
  );
}
