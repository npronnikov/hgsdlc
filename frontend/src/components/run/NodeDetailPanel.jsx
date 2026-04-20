import { useCallback, useEffect, useRef, useState } from 'react';
import { Descriptions, Spin, Tabs, Tag, Typography } from 'antd';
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

  const instruction = nodeModel?.data?.instruction || nodeModel?.instruction || '';
  const executionContext = nodeModel?.data?.executionContext || nodeModel?.executionContext || [];
  const producedArtifacts = nodeModel?.data?.producedArtifacts || nodeModel?.producedArtifacts || [];
  const status = nodeExecution?.status;
  const nodeKind = nodeModel?.data?.nodeKind || nodeModel?.nodeKind || nodeExecution?.node_kind || '';
  const isAiNode = String(nodeKind || '').toLowerCase() === 'ai';

  useEffect(() => {
    let cancelled = false;

    const loadRenderedPrompt = async () => {
      setRenderedPrompt('');
      setPromptError('');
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
        const prompt = String(events[0]?.payload?.rendered_prompt || '');
        setRenderedPrompt(prompt);
      } catch (err) {
        if (!cancelled) {
          setPromptError(err.message || 'Failed to load prompt');
        }
      } finally {
        if (!cancelled) {
          setPromptLoading(false);
        }
      }
    };

    loadRenderedPrompt();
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

  const summaryTab = !isAiNode ? (
    <Text type="secondary">Summary is available only for AI nodes.</Text>
  ) : !nodeExecution ? (
    <Text type="secondary">No execution yet</Text>
  ) : nodeExecution.step_summary_json ? (() => {
    const raw = String(nodeExecution.step_summary_json || '');
    let value = raw;
    let language = 'plaintext';
    try {
      const parsed = JSON.parse(raw);
      value = JSON.stringify(parsed, null, 2);
      language = 'json';
    } catch {
      // keep raw summary as plaintext
    }
    return (
      <Editor
        height="320px"
        language={language}
        value={value}
        beforeMount={configureMonacoThemes}
        theme={monacoTheme}
        options={{ readOnly: true, minimap: { enabled: false }, scrollBeyondLastLine: false, wordWrap: 'on' }}
      />
    );
  })() : (
    <Text type="secondary">step-summary.json is not available for this execution.</Text>
  );

  const logTab = nodeExecution ? (
    <LogViewer runId={runId} nodeExecutionId={nodeExecution.node_execution_id} monacoTheme={monacoTheme} />
  ) : (
    <Text type="secondary">No execution yet</Text>
  );

  const infoTab = nodeExecution ? (
    <Descriptions size="small" column={1} bordered style={{ marginTop: 8 }}>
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
          ...(isAiNode ? [{ key: 'summary', label: 'Summary', children: summaryTab }] : []),
          { key: 'log', label: 'Log', children: logTab },
          { key: 'info', label: 'Info', children: infoTab },
          { key: 'audit', label: 'Audit', children: auditTab },
        ]}
      />
    </div>
  );
}
