/**
 * ExecutionInfoPanel — нижняя info-панель композитора FlowDebugger с drag-resize.
 * Порт строк 1318-1386 v1 (card + NodeDetailPanel) + resize-логики 696-790.
 *
 * Вся resize-математика инкапсулирована здесь (mouse + keyboard + reset +
 * persistence). Композитор прокидывает только refs (centerColumn / infoPanel) и
 * flag hasResizableCenterPanels (true только когда видны и graph, и info).
 *
 * DOM/className 1:1 с v1 (flow-debugger-info-shell, run-console-panel-resizer,
 * flow-debugger-bottom-card, flow-debugger-panel-head--card-title, ...).
 */

import { useCallback, useEffect, type RefObject } from 'react';
import { Button, Card, Space, Switch, Tag, Typography } from 'antd';

const { Text } = Typography;
import { CompressOutlined, ExpandOutlined, EyeInvisibleOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import { NodeDetailPanel } from '@domains/runtime/run-detail';

import {
  GRAPH_PANEL_MIN_HEIGHT_PX,
  INFO_PANEL_DEFAULT_HEIGHT_RATIO,
  INFO_PANEL_MIN_HEIGHT_PX,
  PANEL_RESIZER_HEIGHT_PX,
  storeInfoPanelHeight,
} from '../../lib/infoPanelHeight';
import { NODE_EXEC_STATUS_COLORS } from '../lib/flowDebuggerFormat';
import type { NodeExecutionLike, RunLike } from '../hooks/useRunPolling';

export interface ExecutionInfoPanelProps {
  centerColumnRef: RefObject<HTMLDivElement>;
  infoPanelRef: RefObject<HTMLDivElement>;
  infoPanelHeightPx: number;
  setInfoPanelHeightPx: (height: number) => void;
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
  } = props;

  const { t } = useTranslation();

  const clampInfoPanelHeight = useCallback((height: number): number => {
    const containerHeight = centerColumnRef.current?.clientHeight || 0;
    if (!Number.isFinite(height)) {
      return INFO_PANEL_MIN_HEIGHT_PX;
    }
    if (containerHeight <= 0) {
      return Math.max(INFO_PANEL_MIN_HEIGHT_PX, Math.round(height));
    }
    const rawMax = containerHeight - GRAPH_PANEL_MIN_HEIGHT_PX - PANEL_RESIZER_HEIGHT_PX;
    const minHeight = Math.min(INFO_PANEL_MIN_HEIGHT_PX, Math.max(120, rawMax));
    const maxHeight = Math.max(minHeight, rawMax);
    return Math.min(maxHeight, Math.max(minHeight, Math.round(height)));
  }, [centerColumnRef]);

  const resetInfoPanelHeight = useCallback(() => {
    const containerHeight = centerColumnRef.current?.clientHeight || 0;
    const defaultHeight = containerHeight > 0
      ? containerHeight * INFO_PANEL_DEFAULT_HEIGHT_RATIO
      : INFO_PANEL_MIN_HEIGHT_PX;
    setInfoPanelHeightPx(clampInfoPanelHeight(defaultHeight));
  }, [centerColumnRef, clampInfoPanelHeight, setInfoPanelHeightPx]);

  const startInfoPanelResize = useCallback((event: React.MouseEvent<HTMLDivElement>) => {
    if (!hasResizableCenterPanels || !Number.isFinite(infoPanelHeightPx)) {
      return;
    }
    if (event.button !== 0) {
      return;
    }
    event.preventDefault();
    const startY = event.clientY;
    const startHeight = infoPanelHeightPx;
    const previousCursor = document.body.style.cursor;
    const previousUserSelect = document.body.style.userSelect;
    document.body.style.cursor = 'row-resize';
    document.body.style.userSelect = 'none';

    const handleMouseMove = (moveEvent: MouseEvent): void => {
      const delta = moveEvent.clientY - startY;
      setInfoPanelHeightPx(clampInfoPanelHeight(startHeight - delta));
    };

    const stopResize = (): void => {
      document.body.style.cursor = previousCursor;
      document.body.style.userSelect = previousUserSelect;
      window.removeEventListener('mousemove', handleMouseMove);
      window.removeEventListener('mouseup', stopResize);
    };

    window.addEventListener('mousemove', handleMouseMove);
    window.addEventListener('mouseup', stopResize);
  }, [clampInfoPanelHeight, hasResizableCenterPanels, infoPanelHeightPx, setInfoPanelHeightPx]);

  const handleInfoPanelResizerKeyDown = useCallback((event: React.KeyboardEvent<HTMLDivElement>) => {
    if (!hasResizableCenterPanels || !Number.isFinite(infoPanelHeightPx)) {
      return;
    }
    if (event.key === 'Home') {
      event.preventDefault();
      setInfoPanelHeightPx(clampInfoPanelHeight(INFO_PANEL_MIN_HEIGHT_PX));
      return;
    }
    if (event.key === 'End') {
      event.preventDefault();
      const containerHeight = centerColumnRef.current?.clientHeight || 0;
      setInfoPanelHeightPx(clampInfoPanelHeight(containerHeight));
      return;
    }
    if (event.key === 'Enter') {
      event.preventDefault();
      resetInfoPanelHeight();
      return;
    }
    const step = event.shiftKey ? 40 : 20;
    if (event.key === 'ArrowUp') {
      event.preventDefault();
      setInfoPanelHeightPx(clampInfoPanelHeight(infoPanelHeightPx + step));
    } else if (event.key === 'ArrowDown') {
      event.preventDefault();
      setInfoPanelHeightPx(clampInfoPanelHeight(infoPanelHeightPx - step));
    }
  }, [
    centerColumnRef,
    clampInfoPanelHeight,
    hasResizableCenterPanels,
    infoPanelHeightPx,
    resetInfoPanelHeight,
    setInfoPanelHeightPx,
  ]);

  // Normalize info-panel height when resizable layout is active and on window resize.
  // The ref-state read inside keeps us from re-running on every height change.
  const storageKey = 'flowDebugger.infoPanelHeightPx';
  useEffect(() => {
    if (!hasResizableCenterPanels) {
      return undefined;
    }
    const normalizeInfoHeight = (): void => {
      setInfoPanelHeightPx(
        clampInfoPanelHeight(
          Number.isFinite(infoPanelHeightPx) && infoPanelHeightPx > 0
            ? infoPanelHeightPx
            : (centerColumnRef.current?.clientHeight || 0) * INFO_PANEL_DEFAULT_HEIGHT_RATIO,
        ),
      );
    };
    normalizeInfoHeight();
    window.addEventListener('resize', normalizeInfoHeight);
    return () => {
      window.removeEventListener('resize', normalizeInfoHeight);
    };
    // We intentionally don't include infoPanelHeightPx/setInfoPanelHeightPx:
    // re-running this on every drag tick would re-bind the listener needlessly
    // and, worse, re-clamp mid-drag. The handler reads latest values via the
    // parent's state, which is what we want.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [centerColumnRef, clampInfoPanelHeight, hasResizableCenterPanels]);

  // Persist whenever height changes.
  useEffect(() => {
    if (!Number.isFinite(infoPanelHeightPx) || infoPanelHeightPx <= 0) {
      return;
    }
    storeInfoPanelHeight(storageKey, infoPanelHeightPx);
  }, [infoPanelHeightPx, storageKey]);

  const infoPanelTitle = infoScope === 'node' && selectedNode ? (
    <Space size={8} wrap>
      <Text strong style={{ fontSize: 13, lineHeight: 1.2 }}>
        {t('flowDebug.infoNodeTitle', { title: (selectedNode.data as { title?: string } | undefined)?.title || String(selectedNode.id ?? '') })}
      </Text>
      <Tag>{(selectedNode.data as { nodeKind?: string } | undefined)?.nodeKind || '—'}</Tag>
      {(selectedNodeExec as { status?: string } | null)?.status && (
        <Tag color={NODE_EXEC_STATUS_COLORS[String((selectedNodeExec as { status?: string }).status || '')] || 'default'}>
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
