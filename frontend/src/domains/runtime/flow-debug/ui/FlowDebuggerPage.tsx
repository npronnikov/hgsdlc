/**
 * FlowDebuggerPage — тонкий композитор страницы debug-режима flow.
 *
 * Порт v1 FlowDebugger.jsx на архитектуру frontend: state-логика делегирована
 * в useFlowDebugger (композитор
 * всей state-машинки — load/run/publish/retry/stop/recover), презентационные
 * секции — в отдельные компоненты:
 *   - FlowDebuggerHeader  — запуск, публикация, меню действий и управление панелями
 *   - DebugRunSidePanel   — левая колонка, вкладки запусков и выбранного run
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
 *   - route-парсинг из URL (flowId/runId) + URL-синхронизация выборов панели
 *     (runId/flowId, replace-семантика) — URL остаётся источником контекста ассистента
 *
 * Layout повторяет Run Console, сохраняя выбор Debug runs.
 * Машиная граница (R5): композитор НЕ вызывает apiRequest. Все POST — в
 * debug/api/flowDebugApi.ts (через useFlowDebugger и useDraftYaml).
 */

import { usePermissionModal } from '@shared/rbac/PermissionModal';
import { setFlowDebugLiveState } from '@domains/assistant';
import { useCallback, useEffect, useMemo, useRef, useState, type CSSProperties, type ReactNode } from 'react';
import { Alert, Badge, Button, Form, Modal, Spin, Space } from 'antd';
import { useSearchParams } from 'react-router-dom';
import { useTranslation } from 'react-i18next';
import {
  getMonacoThemeName,
  useFullscreen,
  useThemeMode,
  readStoredVisiblePanels,
  storeVisiblePanels,
} from '@shared/index';
import { externalGateLaunchReady, useExternalGatePreflight, useMcpPreflight, useRunModelPreflight } from '@domains/runtime/run-launch';

import { useFlowDebugger } from '../hooks/useFlowDebugger';
import { FLOW_DEBUGGER_INFO_PANEL_HEIGHT_STORAGE_KEY } from '../lib/flowDebuggerFormat';
import { hasRunStartFailure, readStoredInfoPanelHeight } from '@domains/runtime/lib';
import { FlowDebuggerHeader } from './FlowDebuggerHeader';
import { GraphCenterPanel } from './GraphCenterPanel';
import { ExecutionInfoPanel } from './ExecutionInfoPanel';
import { type RunListItem } from './RunsSidePanel';
import { DebugRunSidePanel } from './DebugRunSidePanel';
import { TimelineSidePanel } from './TimelineSidePanel';
import { RunDraftModal } from './RunDraftModal';
import { DebugContinuationModal } from './DebugContinuationModal';
import { DraftCompatibilityDetails } from './DraftCompatibilityDetails';
import { summarizeFlowNodes } from '../lib/draftCompatibility';

type CenterTab = 'graph' | 'code' | 'gate' | 'edit';

const FLOW_DEBUGGER_PANEL_KEYS = ['runs', 'graph', 'timeline', 'info'] as const;
const HIDDEN_PANELS_STORAGE_KEY = 'flowDebugger.hiddenPanels';

export function FlowDebuggerPage(): JSX.Element {
  const modal = usePermissionModal();
  const { t } = useTranslation();
  const { isDark } = useThemeMode();
  const monacoTheme = getMonacoThemeName(isDark);
  const [searchParams, setSearchParams] = useSearchParams();
  const flowParam = searchParams.get('flowId');
  const preferredRunId = searchParams.get('runId');
  const baseFlowId = flowParam?.split('@')[0];
  const flowIdIsCanonical = !!flowParam?.includes('@');

  // URL — источник контекста ассистента (run:{id} / flow-debug:{flowId}): выборы панели
  // пишутся в query с replace-семантикой (Back не листает выборы), прочие params сохраняются.
  const replaceQueryParam = useCallback((key: string, value: string | null) => {
    if (searchParams.get(key) === value) return;
    setSearchParams((prev) => {
      const next = new URLSearchParams(prev);
      if (value === null) next.delete(key);
      else next.set(key, value);
      return next;
    }, { replace: true });
  }, [searchParams, setSearchParams]);

  // Layout-local state (composer-owned; hook doesn't need them).
  const [centerTab, setCenterTab] = useState<CenterTab>('graph');
  const [runPanelTab, setRunPanelTab] = useState<'runs' | 'run'>('runs');
  const [detailTabKey, setDetailTabKey] = useState('run-info');
  const [graphFocusRequest, setGraphFocusRequest] = useState<{
    runId: string; nodeId: string; requestId: number;
  } | null>(null);
  const graphFocusSequenceRef = useRef(0);
  const [isDraftDirty, setIsDraftDirty] = useState(false);
  const [restoreModalOpen, setRestoreModalOpen] = useState(false);
  const [compatibilityModalOpen, setCompatibilityModalOpen] = useState(false);
  const [visiblePanels, setVisiblePanels] = useState<string[]>(() =>
    readStoredVisiblePanels(HIDDEN_PANELS_STORAGE_KEY, FLOW_DEBUGGER_PANEL_KEYS));
  const [infoPanelHeightPx, setInfoPanelHeightPx] = useState<number | null>(() =>
    readStoredInfoPanelHeight(FLOW_DEBUGGER_INFO_PANEL_HEIGHT_STORAGE_KEY),
  );

  useEffect(() => {
    storeVisiblePanels(HIDDEN_PANELS_STORAGE_KEY, FLOW_DEBUGGER_PANEL_KEYS, visiblePanels);
  }, [visiblePanels]);

  const centerColumnRef = useRef<HTMLDivElement>(null);
  const graphPanelRef = useRef<HTMLDivElement>(null);
  const infoPanelRef = useRef<HTMLDivElement>(null);
  const mountedDraftContentKeyRef = useRef('');
  const [isGraphFullscreen, toggleGraphFullscreen] = useFullscreen(graphPanelRef);
  const [isInfoFullscreen, toggleInfoFullscreen] = useFullscreen(infoPanelRef);

  const dbg = useFlowDebugger({
    route: { flowParam, preferredRunId, baseFlowId, flowIdIsCanonical },
    centerTab,
    setCenterTab: (tab) => setCenterTab(tab as CenterTab),
    isDraftDirty,
    setIsDraftDirty,
    syncRunIdToUrl: (runId) => replaceQueryParam('runId', runId),
  });
  const {
    rawVersions, debugRuns, projects, debugCanonicalName,
    draftVersion, draftNodes, draftCompatibility, hasDraft, selectedProjectId, selectedRunId, setSelectedRunId,
    run, nodeExecutions, isActive, refresh,
    loading, loadError, starting, stopping, recovering, publishing,
    runIsActive, runCompleted, runFailed, hasPublicationRequest, launchBlocked,
    launchBlockReason, runDraftReposReady, runDraftRepoSelection,
    publishLabel, releaseLabel,
    runDraftModalOpen, setRunDraftModalOpen, runDraftRequiredEnvVars, runDraftEnvFields,
    runDraftForm,
    infoScope, setInfoScope, selectedNodeId,
    selectedNode, selectedNodeExec,
    setSelectedProjectId, projectNameById,
    openRunDraftDialog, confirmRunDraft, publishDraftAction,
    retryRunAction, stopRunAction, recoverRunAction,
    refreshDebugRuns, handleNodeClick, handleTimelineSelectExec,
    loadFlowData,
    continuationNodeId, continuationOptions, continuationOperation, continuationLoading, continuationSubmitting,
    openContinuation, closeContinuation, confirmContinuation, retryContinuation, draftSaveConfirmed,
  } = dbg;

  useEffect(() => {
    setFlowDebugLiveState(!loading && !loadError && baseFlowId ? {
      flowId: baseFlowId, flowCanonicalName: debugCanonicalName, runId: selectedRunId,
      selectedNodeId, selectedNodeExecutionId: selectedNodeExec?.node_execution_id
        ? String(selectedNodeExec.node_execution_id) : null,
      draftDirty: isDraftDirty, tab: centerTab,
    } : null);
    return () => setFlowDebugLiveState(null);
  }, [loading, loadError, baseFlowId, debugCanonicalName, selectedRunId, selectedNodeId,
    selectedNodeExec, isDraftDirty, centerTab]);

  useEffect(() => {
    setDetailTabKey('run-info');
    setGraphFocusRequest(null);
    setCompatibilityModalOpen(false);
  }, [selectedRunId]);

  const runNodes = useMemo(() => summarizeFlowNodes(run?.flow_snapshot?.nodes), [run?.flow_snapshot?.nodes]);

  const modelPreflight = useRunModelPreflight({
    form: runDraftForm,
    projectId: runDraftModalOpen ? selectedProjectId : null,
    flowCanonicalName: runDraftModalOpen ? debugCanonicalName : null,
    flowRevision: draftVersion?.resource_version,
    debugMode: true,
  });
  const externalGatePreflight = useExternalGatePreflight(
    runDraftModalOpen ? selectedProjectId : null,
    runDraftModalOpen ? debugCanonicalName : null,
    true,
    draftVersion?.resource_version,
  );
  const mcpPreflight = useMcpPreflight({
    projectId: runDraftModalOpen ? selectedProjectId : null,
    flowCanonicalName: runDraftModalOpen ? debugCanonicalName : null,
    debugMode: true,
    flowRevision: draftVersion?.resource_version,
  });
  const externalGateBindings = Form.useWatch('external_gate_bindings', runDraftForm) as
    | Record<string, string> | undefined;
  const externalGateReady = Boolean(selectedProjectId && debugCanonicalName
    && externalGatePreflight.resolvedFor === `${selectedProjectId}\u0000${debugCanonicalName}`
    && externalGatePreflight.resolvedRevision === draftVersion?.resource_version
    && !externalGatePreflight.loading && !externalGatePreflight.error
    && externalGateLaunchReady(externalGatePreflight.nodes, externalGateBindings));
  const debugLaunchReady = modelPreflight.ready && externalGateReady && mcpPreflight.ready;

  const continuationPending = continuationOperation?.status === 'NEEDS_RESTORE'
    || continuationOperation?.status === 'RESTORING' || continuationOperation?.status === 'PREPARED'
    || continuationOperation?.status === 'NEEDS_DISPATCH';
  const openNodeContinuation = (): void => {
    if (!runIsActive && selectedNodeId) void openContinuation(selectedNodeId);
  };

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
    if (!run?.run_id) return debugRuns;
    return debugRuns.map((item) => (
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

  const centerColumnStyle = (hasResizableCenterPanels && infoPanelHeightPx != null && Number.isFinite(infoPanelHeightPx) && infoPanelHeightPx > 0)
    ? ({ '--run-console-info-panel-height': `${infoPanelHeightPx}px` } as CSSProperties)
    : undefined;

  // Драфт опубликован и нового нет — страница инертна, показываем end-state в header
  const draftPublishedEndState = !hasDraft && rawVersions.length > 0;

  // Полноэкранный спиннер — только первичная загрузка. Повторные loadFlowData (после
  // save/publish/apply) НЕ размонтируют страницу: иначе теряется несохранённый YAML драфта.
  const hasLoadedOnceRef = useRef(false);
  if (!loading && !loadError) hasLoadedOnceRef.current = true;
  // страница переиспользуется при смене flow — латч сбрасываем; @version-часть flowId
  // (её пишет выбор версии) базу не меняет и полноэкранный спиннер не включает
  useEffect(() => {
    hasLoadedOnceRef.current = false;
  }, [baseFlowId]);
  if (loading && !hasLoadedOnceRef.current) {
    return (
      <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'center', height: '100vh' }}>
        <Spin size="large" />
      </div>
    );
  }

  if (loadError && !hasLoadedOnceRef.current) {
    return (
      <Alert
        type="error"
        message={loadError}
        style={{ margin: 24 }}
        action={(
          <Button size="small" danger onClick={() => { void loadFlowData(); }}>
            {t('flowDebug.btnRetryLoad')}
          </Button>
        )}
      />
    );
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
    { key: 'edit', label: (
      <span className="debug-draft-tab-label">
        {t('flowDebug.tabEditDraft')}
        {draftCompatibility && !draftCompatibility.compatible && (
          <button
            type="button"
            className="debug-draft-incompatible-badge"
            onClick={(event) => { event.stopPropagation(); setCompatibilityModalOpen(true); }}
            aria-label={t('flowDebug.compatibilityOpen')}
          >
            {t('flowDebug.compatibilityBadge')}
          </button>
        )}
        {isDraftDirty && <span className="debug-draft-unsaved-dot" title={t('flowDebug.draftUnsavedChanges')}
          aria-label={t('flowDebug.draftUnsavedChanges')} />}
      </span>
    ) },
  ];

  // гейт закрылся извне, а таб ещё на нём — показываем граф вместо пустого центра
  const effectiveCenterTab: CenterTab = centerTab === 'gate' && !run?.current_gate?.gate_id ? 'graph' : centerTab;
  // смена контента драфта на сервере (save/apply бампит resource_version/saved_at) → ремоунт редактора;
  // пока драфт dirty, ключ заморожен — ремоунт за время save-roundtrip съедал бы ввод, набранный вслед
  const draftContentKey = draftVersion
    ? `${draftVersion.version}:${draftVersion.resource_version ?? draftVersion.saved_at ?? ''}`
    : 'none';
  if (!isDraftDirty) mountedDraftContentKeyRef.current = draftContentKey;

  const launchForm = (
    <RunDraftModal
      open={runDraftModalOpen}
      starting={starting}
      runDraftForm={runDraftForm}
      runDraftRequiredEnvVars={runDraftRequiredEnvVars}
      runDraftEnvFields={runDraftEnvFields}
      projects={projects}
      selectedProjectId={selectedProjectId}
      onSelectedProjectIdChange={(id) => {
        runDraftForm.setFieldsValue({
          run_model: undefined,
          external_gate_bindings: {},
          repository_branch_overrides: {},
          flow_repository_alias: undefined,
        });
        setSelectedProjectId(id);
      }}
      launchBlock={launchBlockReason}
      reposReady={runDraftReposReady}
      repoSelection={runDraftRepoSelection}
      flowName={baseFlowId}
      draftVersion={draftVersion?.version}
      publicationStatus={draftVersion?.publication_status}
      modelPreflight={modelPreflight.data}
      mcpPreflight={mcpPreflight}
      modelLoading={modelPreflight.loading}
      modelError={modelPreflight.error instanceof Error ? modelPreflight.error.message : null}
      onRetryModelPreflight={modelPreflight.retry}
      externalGateNodes={externalGatePreflight.nodes}
      externalGateLoading={externalGatePreflight.loading}
      externalGateError={externalGatePreflight.error instanceof Error
        ? externalGatePreflight.error.message : null}
      onRetryExternalGatePreflight={externalGatePreflight.retry}
      preflightReady={debugLaunchReady}
      onOk={() => { if (debugLaunchReady) void confirmRunDraft(modelPreflight.data, modelPreflight.retry); }}
      onCancel={() => setRunDraftModalOpen(false)}
    />
  );

  return (
    <div className="flow-debugger-page run-console-debug-page">
      {loadError && hasLoadedOnceRef.current && (
        <Alert
          type="error"
          message={loadError}
          style={{ margin: 12 }}
          action={(
            <Button size="small" danger onClick={() => { void loadFlowData(); }}>
              {t('flowDebug.btnRetryLoad')}
            </Button>
          )}
        />
      )}
      {continuationPending && (
        <Alert
          type={continuationOperation?.status === 'NEEDS_RESTORE'
            || continuationOperation?.status === 'NEEDS_DISPATCH' ? 'error' : 'info'}
          showIcon
          message={continuationOperation?.status === 'NEEDS_DISPATCH' ? t('flowDebug.continuationDispatchNeedsRetry')
            : continuationOperation?.status === 'NEEDS_RESTORE' ? t('flowDebug.continuationRestoreNeedsRetry') : t('flowDebug.continuationRestoreRunning')}
          action={<Button size="small" onClick={() => setRestoreModalOpen(true)}>{t('flowDebug.continuationOpenOperation')}</Button>}
          style={{ margin: 12 }}
        />
      )}
      <FlowDebuggerHeader
        selectedProjectId={selectedProjectId}
        selectedRunId={selectedRunId}
        debugCanonicalName={debugCanonicalName}
        hasDraft={hasDraft}
        baseFlowId={baseFlowId}
        draftPublishedEndState={draftPublishedEndState}
        runIsActive={runIsActive}
        runCompleted={runCompleted}
        runFailed={runFailed && !hasRunStartFailure(run)}
        runCrashed={run?.status === 'crashed' && !hasRunStartFailure(run)}
        canContinueFromNode={Boolean(selectedNodeId && selectedNodeExec) && !hasRunStartFailure(run)}
        starting={starting}
        stopping={stopping || run?.status === 'stopping'}
        recovering={recovering}
        publishing={publishing}
        hasPublicationRequest={hasPublicationRequest}
        launchBlocked={launchBlocked}
        launchBlockReason={launchBlockReason}
        publishLabel={publishLabel}
        releaseLabel={releaseLabel}
        visiblePanels={visiblePanels}
        onOpenRunDraft={() => {
          if (runIsActive) {
            modal.confirm({
              title: t('flowDebug.confirmNewRunTitle'),
              content: t('flowDebug.confirmNewRunBody'),
              okText: t('flowDebug.confirmNewRunOk'),
              okButtonProps: { danger: true },
              onOk: async () => {
                if (await stopRunAction()) await openRunDraftDialog();
              },
            });
            return;
          }
          void openRunDraftDialog();
        }}
        onStopRun={() => { void stopRunAction(); }}
        onPublishDraft={(opts) => {
          if (isDraftDirty) {
            modal.confirm({
              title: t('flowDebug.confirmPublishDirtyTitle'),
              content: t('flowDebug.confirmPublishDirtyBody'),
              okButtonProps: { danger: true },
              onOk: () => publishDraftAction(opts),
            });
            return;
          }
          void publishDraftAction(opts);
        }}
        onRetryRun={() => { void retryRunAction(); }}
        onRecoverRun={() => { void recoverRunAction(); }}
        onOpenContinuation={openNodeContinuation}
        onTogglePanel={togglePanel}
      />

      <div className={`flow-debugger-body run-console-debug-body${isInfoOnlyLayout ? ' run-console-debug-body--info-only' : ''}`}>
        {visiblePanels.includes('runs') && (
          <div className="flow-debugger-left-column run-console-debug-left-column">
            <DebugRunSidePanel
              activeTab={runPanelTab}
              onTabChange={setRunPanelTab}
              runs={debugRunsWithLiveStatus}
              run={run}
              selectedRunId={selectedRunId}
              projectNameById={projectNameById}
              onSelectRun={(runId) => { setSelectedRunId(runId); setRunPanelTab('run'); }}
              onHide={() => hidePanel('runs')}
            />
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
                centerTab={effectiveCenterTab}
                setCenterTab={setCenterTab}
                tabs={tabs}
                run={run}
                nodeExecutions={nodeExecutions}
                isActive={isActive}
                selectedRunId={selectedRunId}
                selectedNodeId={selectedNodeId}
                graphFocusRequest={graphFocusRequest}
                onNodeClick={(node) => {
                  setGraphFocusRequest(null);
                  setDetailTabKey('info');
                  handleNodeClick(node);
                }}
                onRefreshAfterGateResolve={async () => { await refresh(); }}
                baseFlowId={baseFlowId}
                draftVersion={draftVersion}
                draftContentKey={mountedDraftContentKeyRef.current}
                monacoTheme={monacoTheme}
                onDraftSaved={async (resourceVersion) => {
                  await draftSaveConfirmed(resourceVersion);
                  await loadFlowData();
                }}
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
                activeTabKey={detailTabKey}
                onTabChange={setDetailTabKey}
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
          <div className="flow-debugger-right-column run-console-debug-right-column">
            <TimelineSidePanel
              nodeExecutions={nodeExecutions}
              runStatus={run?.status}
              selectedNodeExecutionId={selectedNodeExec?.node_execution_id
                ? String(selectedNodeExec.node_execution_id) : null}
              onSelectExec={(exec) => {
                handleTimelineSelectExec(exec);
                setDetailTabKey(exec.status === 'failed' ? 'audit' : 'log');
                setVisiblePanels((current) => current.includes('info') ? current : [...current, 'info']);
                if (exec.node_id && selectedRunId) {
                  setGraphFocusRequest({
                    runId: selectedRunId,
                    nodeId: exec.node_id,
                    requestId: ++graphFocusSequenceRef.current,
                  });
                  setVisiblePanels((current) => current.includes('graph') ? current : [...current, 'graph']);
                  setCenterTab('graph');
                }
              }}
              onHide={() => hidePanel('timeline')}
            />
          </div>
        )}
      </div>

      {launchForm}

      <Modal
        open={compatibilityModalOpen && Boolean(draftCompatibility && !draftCompatibility.compatible)}
        title={t('flowDebug.continuationIncompatibleSaved')}
        onCancel={() => setCompatibilityModalOpen(false)}
        footer={(
          <Space>
            <Button onClick={() => setCompatibilityModalOpen(false)}>{t('flowDebug.continuationClose')}</Button>
            <Button type="primary" onClick={() => { setCompatibilityModalOpen(false); void openRunDraftDialog(); }}>
              {t('flowDebug.continuationNewRun')}
            </Button>
          </Space>
        )}
        width={620}
      >
        {draftCompatibility && !draftCompatibility.compatible && (
          <DraftCompatibilityDetails options={draftCompatibility} runNodes={runNodes} draftNodes={draftNodes} />
        )}
      </Modal>

      <DebugContinuationModal
        open={Boolean(continuationNodeId) || restoreModalOpen}
        nodeId={continuationNodeId}
        options={continuationOptions}
        runNodes={runNodes}
        draftNodes={draftNodes}
        operation={continuationOperation}
        active={runIsActive}
        dirty={isDraftDirty}
        loading={continuationLoading}
        submitting={continuationSubmitting}
        onClose={() => { closeContinuation(); setRestoreModalOpen(false); }}
        onChoose={(executionId) => { void confirmContinuation(executionId); }}
        onRetry={() => { void retryContinuation(); }}
        onNewRun={() => { closeContinuation(); setRestoreModalOpen(false); void openRunDraftDialog(); }}
      />
    </div>
  );
}
