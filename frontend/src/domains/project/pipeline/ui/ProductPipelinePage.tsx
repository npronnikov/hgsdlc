/**
 * ProductPipelinePage — thin composer (mounts 4 stages + refs + layout).
 * Порт дословный render-блока `return ( ... )` из pages/ProductPipelineMvp.jsx (lines 929-1030).
 *
 * State и расчёт layout-а держит useProductPipeline, здесь — только дословный JSX.
 * 4 стадии: IdeaStage, RunStage (live run panel), FlowGenerationStage, RequirementsStage.
 */

import type { CSSProperties } from 'react';
import { Modal, Select, Typography } from 'antd';
import { useTranslation } from 'react-i18next';
import { useProductPipeline } from '../hooks';
import { IdeaStage } from './IdeaStage';
import { FlowGenerationStage } from './FlowGenerationStage';
import { RequirementsStage } from './RequirementsStage';
import { RunStage, type CurrentGate as CurrentGateProps } from './RunStage';

export function ProductPipelinePage(): JSX.Element {
  const { t } = useTranslation();
  const pipeline = useProductPipeline();
  const {
    isRunLayoutActive,
    shellRef,
    centerZoneRef,
    composerRef,
    shouldRenderHeadline,
    isHeadlineHidden,
    keepHeadlineSpaceOnStop,
    isStageVisible,
    showsInlineHumanInputPanel,
    showsInlineGatePanel,
    canSubmitInput,
    canApproveGate,
    gatePermissionsError,
    gatePermissionsLoading,
    gateDraftIdentity,
    reloadGatePermissions,
    isRunningFlow,
    stageGapHeight,
    stopping,
    composerDocked,
    task,
    setTask,
    projects,
    flows,
    selectedProject,
    setSelectedProject,
    selectedFlow,
    setSelectedFlow,
    launching,
    openLaunchConfirmation,
    confirmLaunch,
    launchConfirmOpen,
    setLaunchConfirmOpen,
    selectedProjectRecord,
    selectedFlowRecord,
    launchRepository,
    launchRepositories,
    setLaunchRepoAlias,
    requestStopRun,
    activeRunId,
    activeRun,
    currentNodeTitle,
    currentProjectName,
    statusText,
    elapsedRunTimeLabel,
    hasHumanGate,
    currentGate,
    progressMessageIndex,
    isFlowFinished,
    loadRunRuntime,
  } = pipeline;

  const isCancelDisabled = isFlowFinished || stopping;

  const handleComposerEnter = (event: { shiftKey: boolean; preventDefault: () => void }) => {
    if (event.shiftKey) {
      return;
    }
    event.preventDefault();
    if (!isRunningFlow && task.trim() && selectedProject && selectedFlow && !launching) {
      openLaunchConfirmation();
    }
  };

  const stageGapStyle =
    isRunningFlow && stageGapHeight !== null
      ? ({ '--vp-stage-gap-height': `${stageGapHeight}px` } as CSSProperties)
      : undefined;

  return (
    <div className={`vp-pipeline-shell ${isRunLayoutActive ? 'is-running' : ''}`} ref={shellRef}>
      <Modal
        title={t('pipeline.startRunTitle')}
        open={launchConfirmOpen}
        okText={t('pipeline.startRun')}
        cancelText={t('common.cancel')}
        onOk={confirmLaunch}
        onCancel={() => setLaunchConfirmOpen(false)}
        confirmLoading={launching}
        destroyOnHidden
      >
        <div className="vp-launch-confirm">
          <div className="vp-launch-confirm-row">
            <Typography.Text type="secondary">{t('pipeline.confirmProject')}</Typography.Text>
            <Typography.Text>{selectedProjectRecord?.name || selectedProject || '—'}</Typography.Text>
          </div>
          <div className="vp-launch-confirm-row">
            <Typography.Text type="secondary">{t('pipeline.confirmFlow')}</Typography.Text>
            <Typography.Text>
              {selectedFlowRecord?.title || selectedFlowRecord?.canonical_name || selectedFlow || '—'}
            </Typography.Text>
          </div>
          <div className="vp-launch-confirm-row">
            <Typography.Text type="secondary">{t('pipeline.confirmRepository')}</Typography.Text>
            {launchRepositories.length > 1 ? (
              <Select
                value={launchRepository?.alias}
                onChange={setLaunchRepoAlias}
                style={{ width: '100%' }}
                options={launchRepositories.map((repo) => ({ value: repo.alias, label: repo.alias }))}
              />
            ) : (
              <Typography.Text>{launchRepository?.alias || '—'}</Typography.Text>
            )}
          </div>
          <div className="vp-launch-confirm-row">
            <Typography.Text type="secondary">{t('pipeline.confirmTargetBranch')}</Typography.Text>
            <Typography.Text>{launchRepository?.default_branch || 'main'}</Typography.Text>
          </div>
          <div className="vp-launch-confirm-row">
            <Typography.Text type="secondary">{t('pipeline.confirmPublish')}</Typography.Text>
            <Typography.Text>{t('pipeline.publishModeBranch')}</Typography.Text>
          </div>
          <div className="vp-launch-confirm-row">
            <Typography.Text type="secondary">{t('pipeline.confirmGates')}</Typography.Text>
            <Typography.Text>{t('pipeline.gatesProductOwnerOnly')}</Typography.Text>
          </div>
          <div className="vp-launch-confirm-row">
            <Typography.Text type="secondary">{t('pipeline.confirmAiSession')}</Typography.Text>
            <Typography.Text>{t('pipeline.aiSessionIsolated')}</Typography.Text>
          </div>
        </div>
      </Modal>
      <div className="vp-center-zone" ref={centerZoneRef}>
        <IdeaStage
          shouldRender={shouldRenderHeadline}
          isHeadlineHidden={isHeadlineHidden}
          keepHeadlineSpaceOnStop={keepHeadlineSpaceOnStop}
        />

        <div
          className={`vp-stage-center ${isStageVisible ? 'is-visible' : ''} ${showsInlineHumanInputPanel ? 'is-human-input-gate' : ''}`}
          style={stageGapStyle}
        >
          {isStageVisible ? (
            <RunStage
              activeRunId={activeRunId}
              activeRun={activeRun}
              currentNodeTitle={currentNodeTitle}
              currentProjectName={currentProjectName}
              statusText={statusText}
              elapsedRunTimeLabel={elapsedRunTimeLabel}
              hasHumanGate={hasHumanGate}
              showsInlineHumanInputPanel={showsInlineHumanInputPanel}
              showsInlineGatePanel={showsInlineGatePanel}
              canSubmitInput={canSubmitInput}
              canApproveGate={canApproveGate}
              gatePermissionsError={gatePermissionsError}
              gatePermissionsLoading={gatePermissionsLoading}
              gateDraftIdentity={gateDraftIdentity}
              onReloadGatePermissions={reloadGatePermissions}
              currentGate={currentGate as unknown as CurrentGateProps}
              progressMessageIndex={progressMessageIndex}
              isFlowFinished={isFlowFinished}
              onGateDone={() => {
                void loadRunRuntime(activeRunId);
              }}
            />
          ) : null}
        </div>

        <div
          className={`vp-composer-zone ${stopping ? 'is-returning' : composerDocked ? 'is-docked' : 'is-idle'}`}
          ref={composerRef}
        >
          <div className={`vp-composer-shell ${isRunningFlow ? 'is-locked is-cancel-only' : ''}`}>
            {isRunningFlow ? (
              <RequirementsStage
                stopping={stopping}
                isCancelDisabled={isCancelDisabled}
                onCancel={requestStopRun}
              />
            ) : (
              <FlowGenerationStage
                task={task}
                onTaskChange={setTask}
                onPressEnter={handleComposerEnter}
                projects={projects}
                flows={flows}
                selectedProject={selectedProject}
                setSelectedProject={setSelectedProject}
                selectedFlow={selectedFlow}
                setSelectedFlow={setSelectedFlow}
                launching={launching}
                hasRepository={Boolean(launchRepository?.alias)}
                onStartRun={openLaunchConfirmation}
              />
            )}
          </div>
        </div>
      </div>
    </div>
  );
}
