/**
 * GraphCenterPanel — центральная "graph"-карточка композитора FlowDebugger с
 * табами и заголовком. Порт строк 1233-1316 v1 (Card flow-debugger-center-card,
 * tab switcher graph/code/gate/edit, кнопки fullscreen/hide).
 *
 * Таб-контент собирается здесь из RunDebugTab / ConsoleTab / HumanGatePanel /
 * DraftsTab. Не владеет state — все props приходят из композитора.
 *
 * DOM/className 1:1 с v1.
 */

import { type RefObject, type ReactNode } from 'react';
import { Button, Card, Space, Typography } from 'antd';
import {
  CompressOutlined,
  ExpandOutlined,
  EyeInvisibleOutlined,
} from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import { HumanGatePanel } from '@domains/runtime/run-detail';

import type { NodeExecutionLike, RunLike } from '../hooks/useRunPolling';
import type { DraftVersion } from '../hooks/useFlowDebugger';
import { RunDebugTab } from './RunDebugTab';
import { ConsoleTab } from './ConsoleTab';
import { DraftsTab } from './DraftsTab';

const { Text } = Typography;

type CenterTab = 'graph' | 'code' | 'gate' | 'edit';

export interface GraphCenterPanelProps {
  graphPanelRef: RefObject<HTMLDivElement>;
  isGraphFullscreen: boolean;
  toggleGraphFullscreen: () => Promise<void>;
  onHideGraph: () => void;
  centerTab: CenterTab;
  setCenterTab: (tab: CenterTab) => void;
  tabs: Array<{ key: CenterTab; label: ReactNode }>;
  // Tab content props:
  run: RunLike | null;
  nodeExecutions: NodeExecutionLike[];
  isActive: boolean;
  selectedRunId: string | null;
  onNodeClick: (node: { id?: string | null } | null) => void;
  onRefreshAfterGateResolve: () => Promise<void>;
  // Edit-draft props:
  baseFlowId: string | undefined;
  draftVersion: DraftVersion | undefined;
  monacoTheme: string;
  onDraftSaved: () => void | Promise<void>;
  onDraftDirtyChange: (dirty: boolean) => void;
}

export function GraphCenterPanel(props: GraphCenterPanelProps): JSX.Element {
  const {
    graphPanelRef, isGraphFullscreen, toggleGraphFullscreen, onHideGraph,
    centerTab, setCenterTab, tabs,
    run, nodeExecutions, isActive, selectedRunId, onNodeClick,
    onRefreshAfterGateResolve,
    baseFlowId, draftVersion, monacoTheme, onDraftSaved, onDraftDirtyChange,
  } = props;

  const { t } = useTranslation();

  return (
    <div ref={graphPanelRef} className="flow-debugger-graph-shell">
      <Card className="flow-debugger-center-card">
        <div className="flow-debugger-panel-head">
          <Text strong style={{ fontSize: 12 }}>{t('flowDebug.panelGraph')}</Text>
          <Space size={4}>
            <Button
              className="flow-debugger-hide-btn"
              type="text"
              size="small"
              icon={isGraphFullscreen ? <CompressOutlined /> : <ExpandOutlined />}
              onClick={() => { void toggleGraphFullscreen(); }}
              title={isGraphFullscreen ? t('flowDebug.exitFullscreen') : t('flowDebug.fullscreen')}
              aria-label={isGraphFullscreen ? t('flowDebug.ariaExitFullscreenGraph') : t('flowDebug.ariaFullscreenGraph')}
            />
            <Button
              className="flow-debugger-hide-btn"
              type="text"
              size="small"
              icon={<EyeInvisibleOutlined />}
              onClick={onHideGraph}
              title={t('flowDebug.hide')}
              aria-label={t('flowDebug.ariaHideGraphPanel')}
            />
          </Space>
        </div>
        <div style={{ display: 'flex', borderBottom: '1px solid var(--border)', padding: '0 4px', flexShrink: 0 }}>
          {tabs.map((tab) => (
            <div
              key={tab.key}
              style={{
                padding: '8px 12px',
                cursor: 'pointer',
                fontSize: 13,
                borderBottom: centerTab === tab.key ? '2px solid #1677ff' : '2px solid transparent',
                color: centerTab === tab.key ? '#1677ff' : undefined,
                userSelect: 'none',
              }}
              onClick={() => setCenterTab(tab.key)}
            >
              {tab.label}
            </div>
          ))}
        </div>

        <div style={{ flex: 1, display: 'flex', flexDirection: 'column', overflow: 'hidden', minHeight: 0 }}>
          <div style={{ flex: 1, overflow: 'hidden', minHeight: 0 }}>
            {centerTab === 'graph' && (
              <RunDebugTab
                run={run}
                nodeExecutions={nodeExecutions}
                isActive={isActive}
                selectedRunId={selectedRunId}
                onNodeClick={onNodeClick}
              />
            )}

            {centerTab === 'code' && (
              <ConsoleTab selectedRunId={selectedRunId} run={run} />
            )}

            {centerTab === 'gate' && run?.current_gate && (
              <div style={{ height: '100%', display: 'flex', flexDirection: 'column', overflow: 'hidden' }}>
                <HumanGatePanel
                  runId={selectedRunId}
                  gateId={run.current_gate.gate_id}
                  onResolved={async () => {
                    await onRefreshAfterGateResolve();
                    setCenterTab('graph');
                  }}
                  compact
                />
              </div>
            )}

            {centerTab === 'edit' && (
              <DraftsTab
                baseFlowId={baseFlowId}
                draftVersion={draftVersion}
                monacoTheme={monacoTheme}
                onSaved={onDraftSaved}
                onDirtyChange={onDraftDirtyChange}
              />
            )}
          </div>
        </div>
      </Card>
    </div>
  );
}
