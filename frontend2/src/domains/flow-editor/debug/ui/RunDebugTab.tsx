/**
 * RunDebugTab — центральная вкладка "Run" композитора FlowDebugger. Порт строк
 * 1003-1023 v1 (graphContent). Показывает LiveGraph с выполнением узлов либо
 * placeholder при отсутствии выбранного прогона.
 *
 * Не владеет state: все props приходят из композитора. Кнопки действий запуска
 * (Stop/Retry/Recover) живут в композиторе — они в шапке страницы и доступны
 * с любой вкладки.
 *
 * DOM/className 1:1 с v1.
 */

import { Typography } from 'antd';
import { LiveGraph } from '@domains/flow-editor/graph';

import type { NodeExecutionLike, RunLike } from '../hooks/useRunPolling';

const { Text } = Typography;

export interface RunDebugTabProps {
  run: RunLike | null;
  nodeExecutions: NodeExecutionLike[];
  isActive: boolean;
  selectedRunId: string | null;
  onNodeClick: (node: { id?: string | null } | null) => void;
}

export function RunDebugTab({
  run,
  nodeExecutions,
  isActive,
  selectedRunId,
  onNodeClick,
}: RunDebugTabProps): JSX.Element {
  return (
    <div style={{ height: '100%', display: 'flex', flexDirection: 'column' }}>
      <div style={{ flex: 1, minHeight: 0 }}>
        {run?.flow_snapshot ? (
          <LiveGraph
            flowSnapshot={run.flow_snapshot}
            nodeExecutions={nodeExecutions as never}
            activeNodeId={run.current_node_id}
            isActive={isActive}
            onNodeClick={onNodeClick}
          />
        ) : (
          <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'center', height: '100%' }}>
            <Text type="secondary">
              {selectedRunId ? 'Loading run...' : 'Select a project above and click Run Draft to begin'}
            </Text>
          </div>
        )}
      </div>
    </div>
  );
}
