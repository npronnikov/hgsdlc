import { useCallback, useEffect, useRef, useState } from 'react';
import { Descriptions, Space, Spin, Tabs, Tag, Typography } from 'antd';
import Editor from '@monaco-editor/react';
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

export default function NodeDetailPanel({ nodeModel, nodeExecution, runId }) {
  const { isDark } = useThemeMode();
  const monacoTheme = getMonacoThemeName(isDark);

  if (!nodeModel) {
    return (
      <div style={{ padding: 24, color: '#888' }}>
        <Text type="secondary">Select a node to view details</Text>
      </div>
    );
  }

  const instruction = nodeModel.data?.instruction || nodeModel.instruction || '';
  const executionContext = nodeModel.data?.executionContext || nodeModel.executionContext || [];
  const producedArtifacts = nodeModel.data?.producedArtifacts || nodeModel.producedArtifacts || [];
  const status = nodeExecution?.status;
  const nodeKind = nodeModel.data?.nodeKind || nodeModel.nodeKind || '';

  const configTab = (
    <div style={{ display: 'flex', flexDirection: 'column', gap: 12, padding: '8px 0' }}>
      {instruction && (
        <div>
          <Text strong>Instruction</Text>
          <Editor
            height="180px"
            language="markdown"
            value={instruction}
            beforeMount={configureMonacoThemes}
            theme={monacoTheme}
            options={{ readOnly: true, minimap: { enabled: false }, scrollBeyondLastLine: false, wordWrap: 'on' }}
            style={{ marginTop: 4 }}
          />
        </div>
      )}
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

  return (
    <div style={{ height: '100%', display: 'flex', flexDirection: 'column' }}>
      <div style={{ padding: '8px 16px', borderBottom: '1px solid #f0f0f0' }}>
        <Space>
          <Title level={5} style={{ margin: 0 }}>{nodeModel.data?.title || nodeModel.id}</Title>
          <Tag>{nodeKind}</Tag>
          {status && <Tag color={STATUS_COLORS[status] || 'default'}>{status}</Tag>}
        </Space>
      </div>
      <Tabs
        style={{ flex: 1, overflow: 'auto', padding: '0 8px' }}
        items={[
          { key: 'config', label: 'Config', children: configTab },
          { key: 'log', label: 'Log', children: logTab },
          { key: 'info', label: 'Info', children: infoTab },
        ]}
      />
    </div>
  );
}
