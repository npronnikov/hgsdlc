/**
 * ExecutionTimeline — порт одноимённой функции из FlowDebugger.jsx
 * (строки 244-281 v1). Список node-executions в правой колонке FlowDebugger,
 * кликабельный (onSelectExec переключает инфо-панель на выбранный узел).
 *
 * Контракт DOM/className 1:1 с v1.
 */

import { Tag, Typography } from 'antd';
import { useTranslation } from 'react-i18next';

import type { PolledNodeExecutionLike as NodeExecutionLike } from '@domains/runtime/run-detail';

const { Text } = Typography;

const STATUS_COLOR: Record<string, string> = {
  succeeded: '#52c41a',
  failed: '#ff4d4f',
  running: '#1677ff',
  created: '#d9d9d9',
};

export interface ExecutionTimelineProps {
  nodeExecutions: NodeExecutionLike[] | null | undefined;
  onSelectExec: (exec: NodeExecutionLike) => void;
}

export function ExecutionTimeline({
  nodeExecutions,
  onSelectExec,
}: ExecutionTimelineProps): JSX.Element {
  const { t } = useTranslation();
  if (!nodeExecutions || nodeExecutions.length === 0) {
    return <Text type="secondary" style={{ fontSize: 12 }}>{t('flowDebug.emptyNoExecutions')}</Text>;
  }

  return (
    <div style={{ display: 'flex', flexDirection: 'column', gap: 4 }}>
      {[...nodeExecutions].reverse().map((exec) => (
        <div
          key={exec.node_execution_id}
          style={{
            display: 'flex',
            alignItems: 'center',
            gap: 8,
            padding: '4px 8px',
            borderRadius: 4,
            background: 'var(--surface-2)',
            cursor: 'pointer',
            border: '1px solid var(--border)',
          }}
          onClick={() => onSelectExec(exec)}
        >
          <div style={{ width: 8, height: 8, borderRadius: '50%', background: STATUS_COLOR[exec.status || ''] || '#d9d9d9', flexShrink: 0 }} />
          <Text style={{ fontSize: 12, flex: 1 }} ellipsis>{exec.node_id}</Text>
          <Tag style={{ margin: 0, fontSize: 10 }}>{exec.node_kind}</Tag>
          <Text type="secondary" style={{ fontSize: 11 }}>#{exec.attempt_no}</Text>
        </div>
      ))}
    </div>
  );
}
