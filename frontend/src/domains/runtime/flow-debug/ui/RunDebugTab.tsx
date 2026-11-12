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
import { useTranslation } from 'react-i18next';
import { LiveGraph } from '@domains/runtime/flow-graph';

import type {
  PolledNodeExecutionLike as NodeExecutionLike,
  PolledRunLike as RunLike,
} from '@domains/runtime/run-detail';

const { Text } = Typography;

export interface RunDebugTabProps {
  run: RunLike | null;
  nodeExecutions: NodeExecutionLike[];
  isActive: boolean;
  selectedRunId: string | null;
  selectedNodeId: string | null;
  graphFocusRequest?: { runId: string; nodeId: string; requestId: number } | null;
  onNodeClick: (node: { id?: string | null } | null) => void;
}

export function RunDebugTab({
  run,
  nodeExecutions,
  isActive,
  selectedRunId,
  selectedNodeId,
  graphFocusRequest,
  onNodeClick,
}: RunDebugTabProps): JSX.Element {
  const { t } = useTranslation();
  return (
    <div style={{ height: '100%', display: 'flex', flexDirection: 'column' }}>
      <div style={{ flex: 1, minHeight: 0 }}>
        {run?.flow_snapshot ? (
          <LiveGraph
            flowSnapshot={run.flow_snapshot}
            runStatus={run.status}
            graphIdentity={selectedRunId ?? undefined}
            nodeExecutions={nodeExecutions as never}
            activeNodeId={run.current_node_id}
            selectedNodeId={selectedNodeId}
            focusRequest={graphFocusRequest?.runId === selectedRunId ? graphFocusRequest : null}
            isActive={isActive}
            onNodeClick={onNodeClick}
          />
        ) : (
          <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'center', height: '100%' }}>
            <Text type="secondary">
              {selectedRunId ? t('flowDebug.loadingRun') : t('flowDebug.emptySelectProjectRun')}
            </Text>
          </div>
        )}
      </div>
    </div>
  );
}
