/**
 * TimelineSidePanel — карточка execution-timeline под списком версий.
 *
 * Не владеет state — все props из композитора.
 */

import { Button, Card, Typography } from 'antd';
import { RightOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';

import type { PolledNodeExecutionLike as NodeExecutionLike } from '@domains/runtime/run-detail';
import { ExecutionTimeline } from './ExecutionTimeline';

const { Text } = Typography;

export interface TimelineSidePanelProps {
  nodeExecutions: NodeExecutionLike[];
  runStatus?: string;
  selectedNodeExecutionId?: string | null;
  onSelectExec: (exec: NodeExecutionLike) => void;
  onHide: () => void;
}

export function TimelineSidePanel({
  nodeExecutions,
  runStatus,
  selectedNodeExecutionId,
  onSelectExec,
  onHide,
}: TimelineSidePanelProps): JSX.Element {
  const { t } = useTranslation();
  return (
      <Card
        className="flow-debugger-right-card"
        size="small"
        title={(
          <div className="flow-debugger-panel-head flow-debugger-panel-head--card-title">
            <Text strong style={{ fontSize: 12 }}>{t('runConsole.executionTimeline')}</Text>
            <Button
              className="flow-debugger-hide-btn"
              type="text"
              size="small"
              icon={<RightOutlined />}
              onClick={onHide}
              title={t('runConsole.collapse')}
              aria-label={t('runConsole.ariaCollapsePanel', { panel: t('runConsole.executionTimeline') })}
            />
          </div>
        )}
      >
        <div className={`run-console-debug-timeline-scroll${nodeExecutions.length === 0 ? ' is-empty' : ''}`}>
          <ExecutionTimeline nodeExecutions={nodeExecutions} runStatus={runStatus} selectedNodeExecutionId={selectedNodeExecutionId}
            onSelectExec={onSelectExec} />
        </div>
      </Card>
  );
}
