/**
 * NodeLogViewer — просмотр лога исполнения ноды со слежением за концом. Polling-логика
 * инкапсулирована в useNodeExecutionLog (машиная граница ui→hooks→api).
 * Stderr-переключатель появляется только когда агент/команда писали в stderr.
 */

import { WarningOutlined } from '@ant-design/icons';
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
  attemptStatus?: string;
}

type LogSource = 'stdout' | 'stderr';

export function NodeLogViewer({ runId, nodeExecutionId, monacoTheme, controlsContainer, visible = true, attemptStatus }: NodeLogViewerProps): JSX.Element {
  const { t } = useTranslation();
  const [selected, setSelected] = useState<LogSource>('stdout');
  const [reading, setReading] = useState<LogSource | null>(null);
  const stdoutLog = useNodeExecutionLog({
    runId, nodeExecutionId, attemptStatus, enabled: visible && selected === 'stdout', holdOnTrim: reading === 'stdout',
  });
  const stderrLog = useNodeExecutionLog({
    runId, nodeExecutionId, attemptStatus, source: 'stderr',
    enabled: visible && selected === 'stderr', holdOnTrim: reading === 'stderr',
  });

  useEffect(() => {
    setSelected('stdout');
  }, [runId, nodeExecutionId]);

  const hasStderr = selected === 'stderr' || (stdoutLog.hasStderr ?? Boolean(stderrLog.content.trim()));
  const source = selected;
  const active = source === 'stderr' ? stderrLog : stdoutLog;
  const empty = active.running
    ? t('runInfo.waitingForLog')
    : t(active.missing ? 'runInfo.logMissing' : 'runInfo.noLog');
  const value = active.content || (active.failed || active.oversizedEvent ? '' : empty);
  const identity = JSON.stringify([runId, nodeExecutionId, source]);
  const { onMount, showJump, scrollbarWidth, jumpToLatest, focusEditor } = useMonacoLogFollowing(
    value, { identity, followWhile: active.running },
  );

  useEffect(() => {
    setReading(showJump && active.running ? source : null);
  }, [source, showJump, active.running]);

  const controls = active.running || hasStderr ? (
    <div className="node-detail-log-controls">
      {active.running && !active.paused && <Spin size="small" />}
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
      {active.failed && (
        <div className="node-detail-log-notice" role="alert">
          <WarningOutlined aria-hidden="true" />
          <span>{t('runInfo.logFailed')}</span>
          <button type="button" onClick={active.retry}>{t('runInfo.retryLog')}</button>
        </div>
      )}
      {active.oversizedEvent && (
        <div className="node-detail-log-notice" role="status">
          <WarningOutlined aria-hidden="true" />
          <span>{t('runInfo.logOversizedEvent')}</span>
        </div>
      )}
      {((active.truncated && !active.oversizedEvent) || active.paused) && (
        <div className="node-detail-log-notice" role="status">
          <WarningOutlined aria-hidden="true" />
          <span>{active.paused ? t('runInfo.logPaused') : t('runInfo.logTail')}</span>
          {active.paused && (
            <button type="button" onClick={jumpToLatest}>{t('runInfo.resumeLog')}</button>
          )}
        </div>
      )}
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
