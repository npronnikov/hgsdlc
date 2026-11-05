/**
 * ExecutionInfoPanel — нижняя info-панель композитора FlowDebugger с drag-resize.
 * Порт строк 1318-1386 v1 (card + NodeDetailPanel) + resize-логики 696-790.
 *
 * Resize-механика (mouse + keyboard + reset + persistence) — в общем хуке
 * useInfoPanelResize (@domains/runtime/lib). Композитор прокидывает только refs
 * (centerColumn / infoPanel) и flag hasResizableCenterPanels (true только когда
 * видны и graph, и info).
 *
 * DOM/className 1:1 с v1 (flow-debugger-info-shell, run-console-panel-resizer,
 * flow-debugger-bottom-card, flow-debugger-panel-head--card-title, ...).
 */

import { type Dispatch, type RefObject, type SetStateAction } from 'react';
import { Button, Card, Space, Switch, Tag, Typography } from 'antd';

const { Text } = Typography;
import { CompressOutlined, ExpandOutlined, EyeInvisibleOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import { NodeDetailPanel, STATUS_COLORS } from '@domains/runtime/run-detail';

import { useInfoPanelResize } from '@domains/runtime/lib';
import { FLOW_DEBUGGER_INFO_PANEL_HEIGHT_STORAGE_KEY } from '../lib/flowDebuggerFormat';
import type {
  PolledNodeExecutionLike as NodeExecutionLike,
  PolledRunLike as RunLike,
} from '@domains/runtime/run-detail';

export interface ExecutionInfoPanelProps {
  centerColumnRef: RefObject<HTMLDivElement>;
  infoPanelRef: RefObject<HTMLDivElement>;
  infoPanelHeightPx: number | null;
  setInfoPanelHeightPx: Dispatch<SetStateAction<number | null>>;
  isInfoFullscreen: boolean;
  toggleInfoFullscreen: () => Promise<void>;
  hasResizableCenterPanels: boolean;
  // Panel visibility controls.
  hidePanel: () => void;
  // Node selection scope.
  infoScope: 'flow' | 'node';
  setInfoScope: (scope: 'flow' | 'node') => void;
  selectedNode: Record<string, unknown> | null;
  selectedNodeExec: Record<string, unknown> | null;
  selectedRunId: string | null;
  run: RunLike | null;
  nodeExecutions: NodeExecutionLike[];
  onRunUpdated: () => void | Promise<void>;
  onContinueNode?: () => void;
}

export function ExecutionInfoPanel(props: ExecutionInfoPanelProps): JSX.Element {
  const {
    centerColumnRef,
    infoPanelRef,
    infoPanelHeightPx,
    setInfoPanelHeightPx,
    isInfoFullscreen,
    toggleInfoFullscreen,
    hasResizableCenterPanels,
    hidePanel,
    infoScope,
    setInfoScope,
    selectedNode,
    selectedNodeExec,
    selectedRunId,
    run,
    nodeExecutions,
    onRunUpdated,
    onContinueNode,
  } = props;

  const { t } = useTranslation();

  const {
    startResize: startInfoPanelResize,
    resetHeight: resetInfoPanelHeight,
    handleKeyDown: handleInfoPanelResizerKeyDown,
  } = useInfoPanelResize({
    centerColumnRef,
    heightPx: infoPanelHeightPx,
    setHeightPx: setInfoPanelHeightPx,
    enabled: hasResizableCenterPanels,
    storageKey: FLOW_DEBUGGER_INFO_PANEL_HEIGHT_STORAGE_KEY,
  });

  const infoPanelTitle = infoScope === 'node' && selectedNode ? (
    <Space size={8} wrap>
      <Text strong style={{ fontSize: 13, lineHeight: 1.2 }}>
        {t('flowDebug.infoNodeTitle', { title: (selectedNode.data as { title?: string } | undefined)?.title || String(selectedNode.id ?? '') })}
      </Text>
      <Tag>{(selectedNode.data as { nodeKind?: string } | undefined)?.nodeKind || '—'}</Tag>
      {(selectedNodeExec as { status?: string } | null)?.status && (
        <Tag color={STATUS_COLORS[String((selectedNodeExec as { status?: string }).status || '')] || 'default'}>
          {String((selectedNodeExec as { status?: string }).status || '')}
        </Tag>
      )}
    </Space>
  ) : t('flowDebug.infoPanelFlowTitle');

  return (
    <>
      {hasResizableCenterPanels && (
        <div
          className="run-console-panel-resizer"
          role="separator"
          aria-orientation="horizontal"
          aria-label={t('flowDebug.ariaResizeInfoPanel')}
          tabIndex={0}
          onMouseDown={startInfoPanelResize}
          onDoubleClick={resetInfoPanelHeight}
          onKeyDown={handleInfoPanelResizerKeyDown}
        />
      )}
      <div
        ref={infoPanelRef}
        className={`flow-debugger-info-shell${hasResizableCenterPanels ? ' flow-debugger-info-shell--resizable' : ''}`}
      >
        <Card
          className="flow-debugger-bottom-card"
          size="small"
          title={(
            <div className="flow-debugger-panel-head flow-debugger-panel-head--card-title">
              <div className="flow-debugger-panel-title">{infoPanelTitle}</div>
              <Space size={8}>
                {infoScope === 'node' && selectedNodeExec && onContinueNode && (
                  <Button size="small" onClick={onContinueNode}>{t('flowDebug.rollbackToAttempt')}</Button>
                )}
                <Switch
                  checked={infoScope === 'node'}
                  onChange={(checked) => setInfoScope(checked ? 'node' : 'flow')}
                  disabled={!selectedNode}
                  checkedChildren={t('flowDebug.infoScopeNode')}
                  unCheckedChildren={t('flowDebug.infoScopeFlow')}
                  style={{ width: 'fit-content' }}
                />
                <Button
                  className="flow-debugger-hide-btn"
                  type="text"
                  size="small"
                  icon={isInfoFullscreen ? <CompressOutlined /> : <ExpandOutlined />}
                  onClick={() => { void toggleInfoFullscreen(); }}
                  title={isInfoFullscreen ? t('flowDebug.exitFullscreen') : t('flowDebug.fullscreen')}
                  aria-label={isInfoFullscreen ? t('flowDebug.ariaExitFullscreenInfo') : t('flowDebug.ariaFullscreenInfo')}
                />
                <Button
                  className="flow-debugger-hide-btn"
                  type="text"
                  size="small"
                  icon={<EyeInvisibleOutlined />}
                  onClick={hidePanel}
                  title={t('flowDebug.hide')}
                  aria-label={t('flowDebug.ariaHideInfoPanel')}
                />
              </Space>
            </div>
          )}
        >
          <NodeDetailPanel
            nodeModel={infoScope === 'node' ? selectedNode : null}
            nodeExecution={infoScope === 'node' ? selectedNodeExec : null}
            runId={selectedRunId}
            run={run}
            nodeExecutions={nodeExecutions}
            onRunUpdated={onRunUpdated}
          />
        </Card>
      </div>
    </>
  );
}
