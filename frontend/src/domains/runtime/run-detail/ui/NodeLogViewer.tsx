/**
 * NodeLogViewer — state-less просмотр лога исполнения ноды. Polling-логика
 * инкапсулирована в useNodeExecutionLog (машиная граница ui→hooks→api).
 * Stderr-переключатель появляется только когда агент/команда писали в stderr.
 */

import { Segmented, Spin } from 'antd';
import { useTranslation } from 'react-i18next';
import { useEffect, useState } from 'react';
import Editor from '@monaco-editor/react';
import { configureMonacoThemes } from '@shared/index';
import { useNodeExecutionLog } from '../hooks/useNodeExecutionLog';

export interface NodeLogViewerProps {
  runId: string | null | undefined;
  nodeExecutionId: string | null | undefined;
  monacoTheme: string;
}

type LogSource = 'stdout' | 'stderr';

export function NodeLogViewer({ runId, nodeExecutionId, monacoTheme }: NodeLogViewerProps): JSX.Element {
  const { t } = useTranslation();
  const stdoutLog = useNodeExecutionLog({ runId, nodeExecutionId });
  const stderrLog = useNodeExecutionLog({ runId, nodeExecutionId, source: 'stderr' });
  const [selected, setSelected] = useState<LogSource>('stdout');

  useEffect(() => {
    setSelected('stdout');
  }, [nodeExecutionId]);

  const hasStderr = stderrLog.content.trim().length > 0;
  const active = selected === 'stderr' && hasStderr ? stderrLog : stdoutLog;

  return (
    <div className="node-detail-log-viewer">
      {hasStderr && (
        <div className="node-detail-log-switch">
          <Segmented
            size="small"
            value={selected === 'stderr' && hasStderr ? 'stderr' : 'stdout'}
            onChange={(value) => setSelected(value as LogSource)}
            options={[
              { label: 'Stdout', value: 'stdout' },
              { label: 'Stderr', value: 'stderr' },
            ]}
          />
        </div>
      )}
      <div className="node-detail-log-editor">
        <Editor
          height="100%"
          language="plaintext"
          value={active.content || (active.running ? t('runInfo.waitingForLog') : t('runInfo.noLog'))}
          beforeMount={configureMonacoThemes}
          theme={monacoTheme}
          options={{ readOnly: true, minimap: { enabled: false }, scrollBeyondLastLine: false, wordWrap: 'on' }}
        />
      </div>
      {active.running && (
        <div style={{ position: 'absolute', bottom: 8, right: 8 }}>
          <Spin size="small" />
        </div>
      )}
    </div>
  );
}
