/**
 * NodeLogViewer — state-less просмотр лога исполнения ноды. Polling-логика
 * инкапсулирована в useNodeExecutionLog (машиная граница ui→hooks→api).
 *
 * Источник: frontend/src/components/run/NodeDetailPanel.jsx → функция LogViewer
 * (строки 379-430).
 */

import { Spin } from 'antd';
import { useTranslation } from 'react-i18next';
import Editor from '@monaco-editor/react';
import { configureMonacoThemes } from '@shared/index';
import { useNodeExecutionLog } from '../hooks/useNodeExecutionLog';

export interface NodeLogViewerProps {
  runId: string | null | undefined;
  nodeExecutionId: string | null | undefined;
  monacoTheme: string;
}

export function NodeLogViewer({ runId, nodeExecutionId, monacoTheme }: NodeLogViewerProps): JSX.Element {
  const { t } = useTranslation();
  const { content, running } = useNodeExecutionLog({ runId, nodeExecutionId });

  return (
    <div className="node-detail-log-viewer">
      <Editor
        height="100%"
        language="plaintext"
        value={content || (running ? t('runInfo.waitingForLog') : t('runInfo.noLog'))}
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
