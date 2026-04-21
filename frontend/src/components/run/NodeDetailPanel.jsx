import { useCallback, useEffect, useRef, useState } from 'react';
import { Descriptions, Space, Spin, Tabs, Tag, Typography } from 'antd';
import Editor from '@monaco-editor/react';
import AuditTab from './AuditTab.jsx';
import { apiRequest } from '../../api/request.js';
import { useThemeMode } from '../../theme/ThemeContext.jsx';
import { configureMonacoThemes, getMonacoThemeName } from '../../utils/monacoTheme.js';

const { Text } = Typography;

const STATUS_COLORS = {
  succeeded: 'success',
  failed: 'error',
  running: 'processing',
  created: 'default',
  skipped: 'default',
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
    <div style={{ position: 'relative', height: 320 }}>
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

export default function NodeDetailPanel({ nodeModel, nodeExecution, runId, nodeExecutions = [] }) {
  const { isDark } = useThemeMode();
  const monacoTheme = getMonacoThemeName(isDark);
  const [renderedPrompt, setRenderedPrompt] = useState('');
  const [promptLoading, setPromptLoading] = useState(false);
  const [promptError, setPromptError] = useState('');
  const [executionSkillRefs, setExecutionSkillRefs] = useState([]);
  const [skillContents, setSkillContents] = useState([]);
  const [skillsLoading, setSkillsLoading] = useState(false);
  const [skillsError, setSkillsError] = useState('');

  const instruction = nodeModel?.data?.instruction || nodeModel?.instruction || '';
  const executionContext = nodeModel?.data?.executionContext || nodeModel?.executionContext || [];
  const producedArtifacts = nodeModel?.data?.producedArtifacts || nodeModel?.producedArtifacts || [];
  const configuredSkillRefs = nodeModel?.data?.skillRefs || nodeModel?.skillRefs || [];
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

  if (!nodeModel) {
    return (
      <div style={{ padding: 24, color: '#888' }}>
        <Text type="secondary">Select a node to view details</Text>
      </div>
    );
  }

  const configTab = (
    <div style={{ display: 'flex', flexDirection: 'column', gap: 12, padding: '8px 0' }}>
      {instruction && (
        <div>
          <Editor
            height="180px"
            language="markdown"
            value={instruction}
            beforeMount={configureMonacoThemes}
            theme={monacoTheme}
            options={{ readOnly: true, minimap: { enabled: false }, scrollBeyondLastLine: false, wordWrap: 'on' }}
          />
        </div>
      )}
      {!instruction && <Text type="secondary">No node instruction</Text>}
      {executionContext.length > 0 && (
        <div>
          <Text strong>Execution Context</Text>
          <Editor
            height="80px"
            language="json"
            value={JSON.stringify(executionContext, null, 2)}
            beforeMount={configureMonacoThemes}
            theme={monacoTheme}
            options={{ readOnly: true, minimap: { enabled: false }, scrollBeyondLastLine: false }}
            style={{ marginTop: 4 }}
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
  );

  const promptTab = !isAiNode ? (
    <Text type="secondary">Prompt is available only for AI nodes.</Text>
  ) : !nodeExecution ? (
    <Text type="secondary">No execution yet</Text>
  ) : promptLoading ? (
    <Spin />
  ) : promptError ? (
    <Text type="danger">{promptError}</Text>
  ) : renderedPrompt ? (
    <Editor
      height="320px"
      language="markdown"
      value={renderedPrompt}
      beforeMount={configureMonacoThemes}
      theme={monacoTheme}
      options={{ readOnly: true, minimap: { enabled: false }, scrollBeyondLastLine: false, wordWrap: 'on' }}
    />
  ) : (
    <Text type="secondary">Prompt is not available for this execution.</Text>
  );

  const logTab = nodeExecution ? (
    <LogViewer runId={runId} nodeExecutionId={nodeExecution.node_execution_id} monacoTheme={monacoTheme} />
  ) : (
    <Text type="secondary">No execution yet</Text>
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
          {!skillsLoading && !skillsError && skillContents.map((skill) => (
            <div
              key={skill.ref}
              style={{
                border: '1px solid var(--border)',
                borderRadius: 4,
                padding: 8,
                background: 'var(--surface-2)',
              }}
            >
              <Space size={8} wrap style={{ marginBottom: 8 }}>
                <Text code>{skill.ref}</Text>
                {skill.path && <Text type="secondary">{skill.path}</Text>}
              </Space>
              {skill.error ? (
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
              )}
            </div>
          ))}
        </div>
      )}
    </div>
  ) : (
    <Text type="secondary">No execution yet</Text>
  );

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
        style={{ flex: 1, overflow: 'auto', padding: '0 8px' }}
        items={[
          { key: 'config', label: 'Node Instruction', children: configTab },
          { key: 'prompt', label: 'Prompt', children: promptTab },
          { key: 'log', label: 'Log', children: logTab },
          { key: 'info', label: 'Info', children: infoTab },
          { key: 'audit', label: 'Audit', children: auditTab },
        ]}
      />
    </div>
  );
}
