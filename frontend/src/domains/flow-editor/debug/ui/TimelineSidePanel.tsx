/**
 * TimelineSidePanel — правая боковая панель с execution-timeline. Порт строк
 * 1390-1418 v1 (Card flow-debugger-right-card).
 *
 * Не владеет state — все props из композитора. DOM/className 1:1 с v1.
 */

import { Button, Card, Typography } from 'antd';
import { EyeInvisibleOutlined } from '@ant-design/icons';

import type { NodeExecutionLike } from '../hooks/useRunPolling';
import { ExecutionTimeline } from './ExecutionTimeline';

const { Text } = Typography;

export interface TimelineSidePanelProps {
  nodeExecutions: NodeExecutionLike[];
  onSelectExec: (exec: NodeExecutionLike) => void;
  onHide: () => void;
}

export function TimelineSidePanel({
  nodeExecutions,
  onSelectExec,
  onHide,
}: TimelineSidePanelProps): JSX.Element {
  return (
    <div className="flow-debugger-right-column">
      <Card
        className="flow-debugger-right-card"
        size="small"
        title={(
          <div className="flow-debugger-panel-head flow-debugger-panel-head--card-title">
            <Text strong style={{ fontSize: 12 }}>Execution Timeline</Text>
            <Button
              className="flow-debugger-hide-btn"
              type="text"
              size="small"
              icon={<EyeInvisibleOutlined />}
              onClick={onHide}
              title="Hide"
              aria-label="Hide timeline panel"
            />
          </div>
        )}
      >
        <div style={{ flex: 1, minHeight: 0, overflowY: 'auto', padding: '8px 12px' }}>
          <ExecutionTimeline nodeExecutions={nodeExecutions} onSelectExec={onSelectExec} />
        </div>
      </Card>
    </div>
  );
}
