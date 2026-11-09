/**
 * ExecutionTimeline — порт одноимённой функции из FlowDebugger.jsx
 * (строки 244-281 v1). Список node-executions в правой колонке FlowDebugger,
 * кликабельный (onSelectExec переключает инфо-панель на выбранный узел).
 *
 * Контракт DOM/className 1:1 с v1.
 */

import { Tag, Typography } from 'antd';
import { useTranslation } from 'react-i18next';
import { formatStatusLabel } from '@shared/index';
import { nodeTimelineColor } from '@domains/runtime/lib';

import type { PolledNodeExecutionLike as NodeExecutionLike } from '@domains/runtime/run-detail';

const { Text } = Typography;

export interface ExecutionTimelineProps {
  nodeExecutions: NodeExecutionLike[] | null | undefined;
  selectedNodeExecutionId?: string | null;
  onSelectExec: (exec: NodeExecutionLike) => void;
}

export function ExecutionTimeline({
  nodeExecutions,
  selectedNodeExecutionId,
  onSelectExec,
}: ExecutionTimelineProps): JSX.Element {
  const { t } = useTranslation();
  if (!nodeExecutions || nodeExecutions.length === 0) {
    return <Text type="secondary" style={{ fontSize: 12 }}>{t('flowDebug.emptyNoExecutions')}</Text>;
  }

  return (
    <div className="run-console-debug-timeline-body">
      {[...nodeExecutions].reverse().map((exec) => (
        <button
          key={exec.node_execution_id}
          type="button"
          className={`run-console-debug-exec-item${exec.node_execution_id === selectedNodeExecutionId ? ' is-active' : ''}`}
          aria-pressed={exec.node_execution_id === selectedNodeExecutionId}
          onClick={() => onSelectExec(exec)}
        >
          <span className="run-console-debug-exec-dot" style={{ background: nodeTimelineColor(exec.status || '') }} />
          <span className="run-console-debug-exec-main">
            <span className="run-console-debug-exec-node">{exec.node_id}</span>
            <span className="run-console-debug-exec-meta">
              <Tag style={{ margin: 0, fontSize: 10 }}>{exec.node_kind}</Tag>
              <span className="mono">#{exec.attempt_no}</span>
              <span className="run-console-debug-exec-right">{formatStatusLabel(exec.status || '')}</span>
            </span>
          </span>
        </button>
      ))}
    </div>
  );
}
