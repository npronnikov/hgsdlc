import { useRunAssistant } from '@domains/assistant';
/**
 * GraphCenterPanel — центральная "graph"-карточка композитора FlowDebugger с
 * табами и заголовком (Card flow-debugger-center-card,
 * tab switcher graph/code/gate/edit, кнопки fullscreen/hide).
 *
 * Хром карточки — общий CenterCardShell (@domains/runtime/lib); здесь — только
 * таб-контент из RunDebugTab / ConsoleTab / HumanGatePanel / DraftsTab.
 * Не владеет state — все props приходят из композитора.
 *
 * DOM/className 1:1 с v1.
 */

import { useLayoutEffect, useState, type RefObject, type ReactNode } from 'react';
import { useTranslation } from 'react-i18next';
import { HumanGatePanel } from '@domains/runtime/run-detail';
import { CenterCardShell } from '@domains/runtime/lib';

import type {
  PolledNodeExecutionLike as NodeExecutionLike,
  PolledRunLike as RunLike,
} from '@domains/runtime/run-detail';
import type { DraftVersion } from '../hooks/useFlowDebugger';
import { RunDebugTab } from './RunDebugTab';
import { ConsoleTab } from './ConsoleTab';
import { DraftsTab } from './DraftsTab';

type CenterTab = 'graph' | 'code' | 'gate' | 'edit';

export interface GraphCenterPanelProps {
  graphPanelRef: RefObject<HTMLDivElement>;
  isGraphFullscreen: boolean;
  toggleGraphFullscreen: () => Promise<void>;
  centerTab: CenterTab;
  setCenterTab: (tab: CenterTab) => void;
  tabs: Array<{ key: CenterTab; label: ReactNode }>;
  // Tab content props:
  run: RunLike | null;
  nodeExecutions: NodeExecutionLike[];
  isActive: boolean;
  selectedRunId: string | null;
  selectedNodeId?: string | null;
  graphFocusRequest?: { runId: string; nodeId: string; requestId: number } | null;
  onNodeClick: (node: { id?: string | null } | null) => void;
  onRefreshAfterGateResolve: () => Promise<void>;
  // Edit-draft props:
  baseFlowId: string | undefined;
  draftVersion: DraftVersion | undefined;
  /** Смена ключа = ремоунт редактора: сервер обновил контент драфта (apply/save). */
  draftContentKey: string;
  monacoTheme: string;
  onDraftSaved: (resourceVersion: number) => void | Promise<void>;
  onDraftDirtyChange: (dirty: boolean) => void;
}

export function GraphCenterPanel(props: GraphCenterPanelProps): JSX.Element {
  const {
    graphPanelRef, isGraphFullscreen, toggleGraphFullscreen,
    centerTab, setCenterTab, tabs,
    run, nodeExecutions, isActive, selectedRunId, selectedNodeId, graphFocusRequest, onNodeClick,
    onRefreshAfterGateResolve,
    baseFlowId, draftVersion, draftContentKey, monacoTheme, onDraftSaved, onDraftDirtyChange,
  } = props;

  const { t } = useTranslation();
  useRunAssistant(selectedRunId, Boolean(run),
    centerTab === 'gate' && run?.current_gate?.gate_kind !== 'ai_clarification' ? run?.current_gate?.gate_id ?? null : null);

  // Keep-alive для табов code/gate (как у DraftsTab ниже): панель после первого открытия
  // остаётся смонтированной и скрывается CSS — размонтирование HumanGatePanel теряло бы
  // созданные rework-запросы и комментарии, ConsoleTab — несохранённые правки takeover.
  const [openedTabs, setOpenedTabs] = useState<CenterTab[]>(['graph', 'edit']);
  useLayoutEffect(() => {
    setOpenedTabs((prev) => (prev.includes(centerTab) ? prev : [...prev, centerTab]));
  }, [centerTab]);

  return (
    <CenterCardShell
      panelRef={graphPanelRef}
      title={selectedRunId ? t('runConsole.panelExecutionConsole') : t('flowDebug.panelGraph')}
      isFullscreen={isGraphFullscreen}
      onToggleFullscreen={() => { void toggleGraphFullscreen(); }}
      fullscreenTitle={t('flowDebug.fullscreen')}
      exitFullscreenTitle={t('flowDebug.exitFullscreen')}
      fullscreenAria={t('flowDebug.ariaFullscreenGraph')}
      exitFullscreenAria={t('flowDebug.ariaExitFullscreenGraph')}
      tabs={tabs}
      activeTab={centerTab}
      onTabChange={(tab) => setCenterTab(tab as CenterTab)}
    >
      <div style={{ flex: 1, display: 'flex', flexDirection: 'column', overflow: 'hidden', minHeight: 0 }}>
          <div style={{ flex: 1, overflow: 'hidden', minHeight: 0 }}>
            {centerTab === 'graph' && (
              <RunDebugTab
                run={run}
                nodeExecutions={nodeExecutions}
                isActive={isActive}
                selectedRunId={selectedRunId}
                selectedNodeId={selectedNodeId ?? null}
                graphFocusRequest={graphFocusRequest}
                onNodeClick={onNodeClick}
              />
            )}

            {openedTabs.includes('code') && (
              <div style={{ height: '100%', display: centerTab === 'code' ? 'flex' : 'none', flexDirection: 'column', overflow: 'hidden' }}>
                <ConsoleTab selectedRunId={selectedRunId} run={run} />
              </div>
            )}

            {openedTabs.includes('gate') && run?.current_gate && (
              <div
                key={run.current_gate.gate_id}
                style={{ height: '100%', display: centerTab === 'gate' ? 'flex' : 'none', flexDirection: 'column', overflow: 'hidden' }}
              >
                <HumanGatePanel
                  runId={selectedRunId}
                  gateId={run.current_gate.gate_id}
                  active={centerTab === 'gate'}
                  onResolved={async () => {
                    await onRefreshAfterGateResolve();
                    setCenterTab('graph');
                  }}
                  compact
                />
              </div>
            )}

            {/* Драфт-редактор держим смонтированным всегда (скрываем CSS): при размонтировании
                теряется несохранённый YAML и onDirtyChange(false) разблокирует Run/Publish. */}
            <div
              key={draftContentKey}
              style={{ height: '100%', display: centerTab === 'edit' ? 'flex' : 'none', flexDirection: 'column', overflow: 'hidden' }}
            >
              <DraftsTab
                baseFlowId={baseFlowId}
                draftVersion={draftVersion}
                monacoTheme={monacoTheme}
                onSaved={onDraftSaved}
                onDirtyChange={onDraftDirtyChange}
              />
            </div>
          </div>
        </div>
    </CenterCardShell>
  );
}
