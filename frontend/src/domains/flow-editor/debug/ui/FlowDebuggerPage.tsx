/**
 * FlowDebuggerPage — тонкий композитор страницы debug-режима flow.
 *
 * Порт frontend/src/pages/FlowDebugger.jsx (строки 283-1499 v1, ~1200 строк) на
 * архитектуру frontend: state-логика делегирована в useFlowDebugger (композитор
 * всей state-машинки — load/run/publish/retry/stop/recover), презентационные
 * секции — в отдельные компоненты:
 *   - FlowDebuggerHeader  — header-actions (Select/Stop/Run/Publish/Retry/Recover/Views)
 *   - VersionsSidePanel   — левая колонка, список версий
 *   - RunsSidePanel       — левая колонка, список debug-runs
 *   - GraphCenterPanel    — центральная карточка с табами (graph/code/gate/edit)
 *   - ExecutionInfoPanel  — нижняя info-панель с drag-resize
 *   - TimelineSidePanel   — правая колонка, execution timeline
 *   - RunDraftModal       — модалка запуска debug-run
 *
 * Композитор владеет:
 *   - centerTab state (graph/code/gate/edit) — его мутируют табы/модалки
 *   - isDraftDirty state — выставляет DraftYamlEditor через onDirtyChange
 *   - visiblePanels + infoPanelHeightPx state (layout-local, не в hook)
 *   - refs (centerColumn/graphPanel/infoPanel) + useFullscreen на них
 *   - route-парсинг из URL (flowId/runId)
 *
 * Контракт DOM/className/testid 1:1 с v1.
 * Машиная граница (R5): композитор НЕ вызывает apiRequest. Все POST — в
 * debug/api/flowDebugApi.ts (через useFlowDebugger и useDraftYaml).
 */

import { useEffect, useMemo, useRef, useState, type CSSProperties, type ReactNode } from 'react';
import { Alert, Badge, Spin, Tag, Typography, Space } from 'antd';
import { useSearchParams } from 'react-router-dom';
import { useTranslation } from 'react-i18next';
import {
  getFirstEnabledPublishMode,
  getMonacoThemeName,
  toPublishModeSelectOptions,
  useFullscreen,
  usePublishModes,
  useThemeMode,
} from '@shared/index';
import { HeaderBreadcrumbChipsPortal } from '@app/shell';

import { useFlowDebugger } from '../hooks/useFlowDebugger';
import {
  FLOW_DEBUGGER_INFO_PANEL_HEIGHT_STORAGE_KEY,
  runStatusColor,
} from '../lib/flowDebuggerFormat';
import { readStoredInfoPanelHeight } from '../../lib/infoPanelHeight';
import { FlowDebuggerHeader } from './FlowDebuggerHeader';
import { GraphCenterPanel } from './GraphCenterPanel';
import { ExecutionInfoPanel } from './ExecutionInfoPanel';
import { VersionsSidePanel, type VersionItem } from './VersionsSidePanel';
import { RunsSidePanel, type RunListItem } from './RunsSidePanel';
import { TimelineSidePanel } from './TimelineSidePanel';
import { RunDraftModal } from './RunDraftModal';

const { Text } = Typography;

type CenterTab = 'graph' | 'code' | 'gate' | 'edit';

export function FlowDebuggerPage(): JSX.Element {
  const { t } = useTranslation();
  const { isDark } = useThemeMode();
  const monacoTheme = getMonacoThemeName(isDark);
  const [searchParams] = useSearchParams();
  const flowParam = searchParams.get('flowId');
  const preferredRunId = searchParams.get('runId');
  const baseFlowId = flowParam?.split('@')[0];
  const flowIdIsCanonical = !!flowParam?.includes('@');

  // Layout-local state (composer-owned; hook doesn't need them).
  const [centerTab, setCenterTab] = useState<CenterTab>('graph');
  const [isDraftDirty, setIsDraftDirty] = useState(false);
  const [visiblePanels, setVisiblePanels] = useState<string[]>(['versions', 'runs', 'graph', 'timeline', 'info']);
  const [infoPanelHeightPx, setInfoPanelHeightPx] = useState<number>(() =>
    readStoredInfoPanelHeight(FLOW_DEBUGGER_INFO_PANEL_HEIGHT_STORAGE_KEY) ?? 0,
  );

  const centerColumnRef = useRef<HTMLDivElement>(null);
  const graphPanelRef = useRef<HTMLDivElement>(null);
  const infoPanelRef = useRef<HTMLDivElement>(null);
  const [isGraphFullscreen, toggleGraphFullscreen] = useFullscreen(graphPanelRef);
  const [isInfoFullscreen, toggleInfoFullscreen] = useFullscreen(infoPanelRef);

  const publishModeOptions = usePublishModes('debug');
  const publishModeSelectOptions = useMemo(
    () => toPublishModeSelectOptions(publishModeOptions),
    [publishModeOptions],
  );

  const dbg = useFlowDebugger({
    route: { flowParam, preferredRunId, baseFlowId, flowIdIsCanonical },
    centerTab,
    setCenterTab: (tab) => setCenterTab(tab as CenterTab),
    isDraftDirty,
    setIsDraftDirty,
  });
  const {
    rawVersions, debugRuns, projects, debugCanonicalName,
    draftVersion, hasDraft, selectedProjectId, selectedRunId, setSelectedRunId,
    run, nodeExecutions, isActive, refresh,
    loading, loadError, starting, stopping, recovering, publishing, applyingVersion,
    runIsActive, runCompleted, runFailed, hasPublicationRequest,
    publishLabel, releaseLabel,
    runDraftModalOpen, setRunDraftModalOpen, runDraftRequiredEnvVars,
    runDraftForm, runDraftPublishMode,
    infoScope, setInfoScope,
    selectedNode, selectedNodeExec,
    setSelectedProjectId, projectNameById, breadcrumbProjectText,
    openRunDraftDialog, confirmRunDraft, publishDraftAction,
    retryRunAction, stopRunAction, recoverRunAction,
    refreshDebugRuns, handleVersionClick, handleNodeClick, handleTimelineSelectExec,
    loadFlowData,
  } = dbg;

  // Auto-correct publish_mode on modal open (v1 строки 545-551). До раннего return.
  useEffect(() => {
    if (!runDraftModalOpen) return;
    const selectedMode = (publishModeOptions || []).find((item) => item.value === runDraftPublishMode);
    const nextPublishMode = getFirstEnabledPublishMode(publishModeOptions);
    if ((!runDraftPublishMode || !selectedMode || selectedMode.enabled === false) && nextPublishMode) {
      runDraftForm.setFieldValue('publish_mode', nextPublishMode);
    }
  }, [publishModeOptions, runDraftForm, runDraftPublishMode, runDraftModalOpen]);

  const hidePanel = (panelKey: string): void => {
    setVisiblePanels((prev) => prev.filter((key) => key !== panelKey));
  };
  const togglePanel = (panelKey: string): void => {
    setVisiblePanels((prev) => (prev.includes(panelKey)
      ? prev.filter((key) => key !== panelKey)
      : [...prev, panelKey]));
  };

  const isGraphPanelVisible = visiblePanels.includes('graph');
  const isInfoPanelVisible = visiblePanels.includes('info');
  const isInfoOnlyLayout = isInfoPanelVisible && !isGraphPanelVisible;
  const hasResizableCenterPanels = isGraphPanelVisible && isInfoPanelVisible;

  const debugRunsWithLiveStatus = useMemo<RunListItem[]>(() => {
    if (!run?.run_id) return debugRuns as RunListItem[];
    return (debugRuns as RunListItem[]).map((item) => (
      item.run_id === run.run_id
        ? {
          ...item,
          status: run.status || item.status,
          started_at: run.started_at ?? item.started_at,
          finished_at: run.finished_at ?? item.finished_at,
        }
        : item
    ));
  }, [debugRuns, run]);

  const centerColumnStyle = (hasResizableCenterPanels && Number.isFinite(infoPanelHeightPx) && infoPanelHeightPx > 0)
    ? ({ '--run-console-info-panel-height': `${infoPanelHeightPx}px` } as CSSProperties)
    : undefined;

  if (loading) {
    return (
      <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'center', height: '100vh' }}>
        <Spin size="large" />
      </div>
    );
  }

  if (loadError) {
    return <Alert type="error" message={loadError} style={{ margin: 24 }} />;
  }

  const gateTab: { key: CenterTab; label: ReactNode } | null = run?.current_gate?.gate_id
    ? {
      key: 'gate',
      label: (
        <Space size={4}>
          <Badge status="processing" />
          <span>Gate</span>
        </Space>
      ),
    }
    : null;

  const tabs: Array<{ key: CenterTab; label: ReactNode }> = [
    { key: 'graph', label: t('flowDebug.panelGraph') },
    ...(selectedRunId ? [{ key: 'code' as const, label: t('flowDebug.tabCode') as ReactNode }] : []),
    ...(gateTab ? [gateTab] : []),
    { key: 'edit', label: t('flowDebug.tabEditDraft') },
  ];

  return (
    <div className="flow-debugger-page">
      <HeaderBreadcrumbChipsPortal>
        {breadcrumbProjectText && (
          <Text type="secondary" style={{ whiteSpace: 'nowrap' }}>{breadcrumbProjectText}</Text>
        )}
        {run && (
          <Tag color={runStatusColor(run.status)}>{run.status}</Tag>
        )}
      </HeaderBreadcrumbChipsPortal>

      <FlowDebuggerHeader
        projects={projects}
        selectedProjectId={selectedProjectId}
        setSelectedProjectId={setSelectedProjectId}
        selectedRunId={selectedRunId}
        debugCanonicalName={debugCanonicalName}
        hasDraft={hasDraft}
        runIsActive={runIsActive}
        runCompleted={runCompleted}
        runFailed={runFailed}
        runCrashed={run?.status === 'crashed'}
        starting={starting}
        stopping={stopping}
        recovering={recovering}
        publishing={publishing}
        hasPublicationRequest={hasPublicationRequest}
        publishLabel={publishLabel}
        releaseLabel={releaseLabel}
        visiblePanels={visiblePanels}
        onOpenRunDraft={() => { void openRunDraftDialog(); }}
        onStopRun={() => { void stopRunAction(); }}
        onPublishDraft={(opts) => { void publishDraftAction(opts); }}
        onRetryRun={() => { void retryRunAction(); }}
        onRecoverRun={() => { void recoverRunAction(); }}
        onTogglePanel={togglePanel}
      />

      <div className="flow-debugger-body">
        {(visiblePanels.includes('versions') || visiblePanels.includes('runs')) && (
          <div className="flow-debugger-left-column">
            {visiblePanels.includes('versions') && (
              <VersionsSidePanel
                versions={rawVersions as VersionItem[]}
                applyingVersion={applyingVersion}
                onVersionClick={handleVersionClick}
                onHide={() => hidePanel('versions')}
              />
            )}
            {visiblePanels.includes('runs') && (
              <RunsSidePanel
                runs={debugRunsWithLiveStatus}
                selectedRunId={selectedRunId}
                projectNameById={projectNameById}
                onSelectRun={setSelectedRunId}
                onRefresh={() => { void refreshDebugRuns(); }}
                onHide={() => hidePanel('runs')}
              />
            )}
          </div>
        )}

        {(isGraphPanelVisible || isInfoPanelVisible) && (
          <div
            ref={centerColumnRef}
            className={`flow-debugger-center-column${isInfoOnlyLayout ? ' flow-debugger-center-column--info-only' : ''}${hasResizableCenterPanels ? ' flow-debugger-center-column--resizable' : ''}`}
            style={centerColumnStyle}
          >
            {isGraphPanelVisible && (
              <GraphCenterPanel
                graphPanelRef={graphPanelRef}
                isGraphFullscreen={isGraphFullscreen}
                toggleGraphFullscreen={toggleGraphFullscreen}
                onHideGraph={() => hidePanel('graph')}
                centerTab={centerTab}
                setCenterTab={setCenterTab}
                tabs={tabs}
                run={run}
                nodeExecutions={nodeExecutions}
                isActive={isActive}
                selectedRunId={selectedRunId}
                onNodeClick={handleNodeClick}
                onRefreshAfterGateResolve={async () => { await refresh(); }}
                baseFlowId={baseFlowId}
                draftVersion={draftVersion}
                monacoTheme={monacoTheme}
                onDraftSaved={() => { void loadFlowData(); }}
                onDraftDirtyChange={setIsDraftDirty}
              />
            )}

            {isInfoPanelVisible && (
              <ExecutionInfoPanel
                centerColumnRef={centerColumnRef}
                infoPanelRef={infoPanelRef}
                infoPanelHeightPx={infoPanelHeightPx}
                setInfoPanelHeightPx={setInfoPanelHeightPx}
                isInfoFullscreen={isInfoFullscreen}
                toggleInfoFullscreen={toggleInfoFullscreen}
                hasResizableCenterPanels={hasResizableCenterPanels}
                hidePanel={() => hidePanel('info')}
                infoScope={infoScope}
                setInfoScope={setInfoScope}
                selectedNode={selectedNode}
                selectedNodeExec={selectedNodeExec}
                selectedRunId={selectedRunId}
                run={run}
                nodeExecutions={nodeExecutions}
                onRunUpdated={async () => {
                  await refresh();
                  await refreshDebugRuns();
                }}
              />
            )}
          </div>
        )}

        {visiblePanels.includes('timeline') && (
          <TimelineSidePanel
            nodeExecutions={nodeExecutions}
            onSelectExec={handleTimelineSelectExec}
            onHide={() => hidePanel('timeline')}
          />
        )}
      </div>

      <RunDraftModal
        open={runDraftModalOpen}
        starting={starting}
        publishModeSelectOptions={publishModeSelectOptions}
        runDraftForm={runDraftForm}
        runDraftPublishMode={runDraftPublishMode}
        runDraftRequiredEnvVars={runDraftRequiredEnvVars}
        onOk={() => { void confirmRunDraft(); }}
        onCancel={() => setRunDraftModalOpen(false)}
      />
    </div>
  );
}
