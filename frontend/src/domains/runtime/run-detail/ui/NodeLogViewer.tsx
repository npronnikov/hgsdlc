/**
 * NodeLogViewer — просмотр лога исполнения ноды со слежением за концом. Polling-логика
 * инкапсулирована в useNodeExecutionLog (машиная граница ui→hooks→api).
 * Stderr-переключатель появляется только когда агент/команда писали в stderr.
 */

import { Segmented, Spin } from 'antd';
import { useTranslation } from 'react-i18next';
import { useEffect, useState } from 'react';
import { createPortal } from 'react-dom';
import { MonacoEditor as Editor } from '@shared/ui/MonacoEditor';
import { configureMonacoThemes, useMonacoLogFollowing } from '@shared/index';
import { READONLY_MONACO_VIEWER_OPTIONS } from '../model';
import { useNodeExecutionLog } from '../hooks/useNodeExecutionLog';
import { NodeLogJumpControl } from './NodeLogJumpControl';

export interface NodeLogViewerProps {
  runId: string | null | undefined;
  nodeExecutionId: string | null | undefined;
  monacoTheme: string;
  controlsContainer?: HTMLElement | null;
  visible?: boolean;
}

type LogSource = 'stdout' | 'stderr';

export function NodeLogViewer({ runId, nodeExecutionId, monacoTheme, controlsContainer, visible = true }: NodeLogViewerProps): JSX.Element {
  const { t } = useTranslation();
  const stdoutLog = useNodeExecutionLog({ runId, nodeExecutionId, enabled: visible });
  const stderrLog = useNodeExecutionLog({ runId, nodeExecutionId, source: 'stderr', enabled: visible });
  const [selected, setSelected] = useState<LogSource>('stdout');

  useEffect(() => {
    setSelected('stdout');
  }, [runId, nodeExecutionId]);

  const hasStderr = stderrLog.content.trim().length > 0;
  const source = selected === 'stderr' && hasStderr ? 'stderr' : 'stdout';
  const active = source === 'stderr' ? stderrLog : stdoutLog;
  const value = active.content || (active.running ? t('runInfo.waitingForLog') : t('runInfo.noLog'));
  const identity = JSON.stringify([runId, nodeExecutionId, source]);
  const { onMount, showJump, scrollbarWidth, jumpToLatest, focusEditor } = useMonacoLogFollowing(
    value, { identity, followWhile: active.running },
  );

  const controls = active.running || hasStderr ? (
    <div className="node-detail-log-controls">
      {active.running && <Spin size="small" />}
      {hasStderr && (
        <Segmented className="node-detail-log-switch"
          size="small"
          value={source}
          onChange={(value) => setSelected(value as LogSource)}
          options={[
            { label: 'Stdout', value: 'stdout' },
            { label: 'Stderr', value: 'stderr' },
          ]}
        />
      )}
    </div>
  ) : null;

  return (
    <div className="node-detail-log-viewer">
      {controlsContainer ? createPortal(controls, controlsContainer) : controls}
      <div className="node-detail-log-editor">
        <Editor
          height="100%"
          language="plaintext"
          value={value}
          onMount={onMount}
          beforeMount={configureMonacoThemes}
          theme={monacoTheme}
          options={READONLY_MONACO_VIEWER_OPTIONS}
        />
        <NodeLogJumpControl
          key={identity}
          visible={showJump}
          scrollbarWidth={scrollbarWidth}
          label={t('runInfo.jumpToLatestLog')}
          onJump={jumpToLatest}
          onFocusEditor={focusEditor}
        />
      </div>
    </div>
  );
}
