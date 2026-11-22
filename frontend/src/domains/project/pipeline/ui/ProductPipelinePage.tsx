/**
 * ProductPipelinePage — thin composer (mounts 4 stages + refs + layout).
 * Порт дословный render-блока `return ( ... )` из pages/ProductPipelineMvp.jsx (lines 929-1030).
 *
 * State и расчёт layout-а держит useProductPipeline, здесь — только дословный JSX.
 * 4 стадии: IdeaStage, RunStage (live run panel), FlowGenerationStage, RequirementsStage.
 */

import type { CSSProperties } from 'react';
import { Modal, Typography } from 'antd';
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
    profiles,
    profilesLoading,
    profilesError,
    selectedProfileId,
    setSelectedProfileId,
    selectedProfile,
    launching,
    openLaunchConfirmation,
    confirmLaunch,
    launchConfirmOpen,
    setLaunchConfirmOpen,
    selectedProjectRecord,
    launchRepository,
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
    if (!isRunningFlow && task.trim() && selectedProject && selectedProfile && !launching) {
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
            <Typography.Text type="secondary">{t('pipeline.confirmProfile')}</Typography.Text>
            <Typography.Text>{selectedProfile?.name || '—'}</Typography.Text>
          </div>
          <div className="vp-launch-confirm-row">
            <Typography.Text type="secondary">{t('pipeline.confirmFlow')}</Typography.Text>
            <Typography.Text>
              {flows.find((flow) => flow.canonical_name === selectedProfile?.flow_canonical_name)?.title
                || selectedProfile?.flow_canonical_name || '—'}
            </Typography.Text>
          </div>
          <div className="vp-launch-confirm-row">
            <Typography.Text type="secondary">{t('pipeline.confirmRepository')}</Typography.Text>
            <Typography.Text>{launchRepository?.alias || '—'}</Typography.Text>
          </div>
          <div className="vp-launch-confirm-row">
            <Typography.Text type="secondary">{t('pipeline.confirmTargetBranch')}</Typography.Text>
            <Typography.Text>{launchRepository?.default_branch || 'main'}</Typography.Text>
          </div>
          <div className="vp-launch-confirm-row">
            <Typography.Text type="secondary">{t('pipeline.confirmPublish')}</Typography.Text>
            <Typography.Text>{t(`projectSettings.launchProfilesPublishModes.${selectedProfile?.publish_mode}`,
              { defaultValue: selectedProfile?.publish_mode || '—' })}</Typography.Text>
          </div>
          <div className="vp-launch-confirm-row">
            <Typography.Text type="secondary">{t('pipeline.confirmGates')}</Typography.Text>
            <Typography.Text>{selectedProfile?.gate_mode === 'skip_all_gates'
              ? t('runLaunch.gateModeSkipAll')
              : selectedProfile?.gate_mode === 'require_all_gates'
                ? t('runLaunch.gateModeRequireAll')
                : selectedProfile?.gate_mode === 'require_po_gates_only'
                  ? t('runLaunch.gateModeRequirePoOnly')
                  : selectedProfile?.gate_mode || '—'}</Typography.Text>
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
          className={`vp-stage-center ${isStageVisible ? 'is-visible' : ''} ${showsInlineHumanInputPanel
            || currentGate?.gate_kind === 'ai_clarification' || activeRun?.queued_gate_id ? 'is-human-input-gate' : ''}`}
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
                profiles={profiles}
                profilesLoading={profilesLoading}
                profilesError={profilesError}
                selectedProject={selectedProject}
                setSelectedProject={setSelectedProject}
                selectedProfileId={selectedProfileId}
                setSelectedProfileId={setSelectedProfileId}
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
