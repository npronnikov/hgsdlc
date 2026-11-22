import { useCallback, useContext, useEffect, useMemo, useRef, useState } from 'react';
import { Alert, Button, Card, Col, ConfigProvider, Row, Tag, Typography } from 'antd';
import { useTranslation } from 'react-i18next';
import { HeaderBreadcrumbChipsPortal } from '@app/shell';
import { StatusTag } from '@shared/index';
import { usePermissionVisibility } from '@shared/rbac/PermissionVisibility';
import type { CodeSelectionContext, InlineCodeThread } from '@domains/runtime/code';
import { CodeChangesWorkbench } from '@domains/runtime/code';
import GateTakeoverPanel, { GateTakeoverEmptyDiff } from './GateTakeoverPanel';
import { RequestReworkModal } from './GateReworkPanel';
import GateActionRail from './GateActionRail';
import { GateReviewPanel } from './GateReviewPanel';
import { GateInlineReviewThread } from './GateInlineReviewThread';
import { GateReviewCommentModal } from './GateReviewCommentModal';
import { GateClarificationPanel } from './GateClarificationPanel';
import { commentSelection } from '../model/commentTypes';
import { isReviewClosed } from '../model/reviewTypes';
import type { ReviewVerdict } from '../model/reviewTypes';
import { useGate } from '../hooks/useGate';
import {
  EMPTY_REQUEST_DRAFT,
  resolvePortalContainer,
  resolveTakeoverPanelConfig,
} from '../model/gateUtils';
import type { TakeoverCompletionMode, TakeoverStartMode } from '../model/types';

const { Title } = Typography;

export interface GatePanelProps {
  runId?: string | null;
  gateId?: string | null;
  onResolved?: () => void | Promise<void>;
  compact?: boolean;
  active?: boolean;
  onOpenCodeTab?: () => void;
  onTakeoverStarted?: (result: { mode: TakeoverStartMode }) => void;
}

export function GatePanel({
  runId,
  gateId,
  onResolved,
  compact = false,
  active = true,
  onOpenCodeTab,
  onTakeoverStarted,
}: GatePanelProps): JSX.Element {
  const { t } = useTranslation();
  const visible = usePermissionVisibility();
  const parentConfig = useContext(ConfigProvider.ConfigContext);
  const g = useGate({ runId, gateId, onResolved });
  const wasActive = useRef(active);
  useEffect(() => {
    if (active && !wasActive.current) void g.refresh();
    wasActive.current = active;
  }, [active, g.refresh]);
  const {
    gate,
    summary,
    takeoverReview,
    defaultFocusPath,
    defaultWorkbenchPanel,
    loading,
    isInput,
    isApproval,
    canUseRework,
    isTakeoverInProgress,
    canStartTakeover,
    canContinueTakeover,
    isGateWaitingForAnotherRole,
    gateRoleWarningText,
    gateAssigneeRoleLabel,
    editablePaths,
    requiredPaths,
    viewedCount,
    totalFiles,
    showTakeoverEmptyDiffState,
    effectiveSessionPolicy,
    canSubmitRework,
    showSessionPolicySelector,
    isSharedRunSessionMode,
    reworkMode,
    reworkDiscardBlocked,
    reworkDiscardBlockedReason,
    keepChangesForcedByFileComments,
    takeoverPayload,
    activeTakeoverMode,
    takeoverStartMode,
    setTakeoverStartMode,
    selectedIsEditable,
    reworkDecorations,
    dataSource: gateDataSource,
    workbenchRefreshKey,
    setSelectedPath,
    handleViewedChange,
    handleBufferChange,
    refresh,
    approve,
    requestRework,
    submitInput,
    startTakeover,
    continueTakeover,
    inputRework,
    approveComment,
    setApproveComment,
    reworkComment,
    setReworkComment,
    reworkInstruction,
    setReworkInstruction,
    keepChanges,
    handleKeepChangesToggle,
    reworkSessionPolicy,
    setReworkSessionPolicy,
    takeoverComment,
    setTakeoverComment,
    takeoverExpectedRemoteHeadSha,
    setTakeoverExpectedRemoteHeadSha,
    takeoverPanelMode,
    setTakeoverPanelMode,
    submitting,
    activeActionPanel,
    setActiveActionPanel,
  } = g;

  const [decisionComment, setDecisionComment] = useState('');
  const [reviewerVerdict, setReviewerVerdict] = useState<ReviewVerdict | null>(null);
  const [jumpTo, setJumpTo] = useState<CodeSelectionContext | null>(null);
  const [showHistoricalDiff, setShowHistoricalDiff] = useState(false);
  const closed = isReviewClosed(g.review.state?.phase);
  useEffect(() => { setDecisionComment(''); setShowHistoricalDiff(false); setReviewerVerdict(null); setJumpTo(null); }, [gateId]);

  const canReviewDecide = !closed && g.review.state?.phase === 'REVIEW_IN_PROGRESS'
    && g.review.state.permissions.can_review_decide;
  const codeComments = useMemo(() => g.comments.comments.filter((comment) => commentSelection(comment)), [g.comments.comments]);
  const inlineThreads: InlineCodeThread[] = codeComments.map((comment) => ({ id: comment.id, context: commentSelection(comment)!,
    retainOnChange: true,
    content: ({ outdated, originalContext }) => <GateInlineReviewThread comment={comment} controller={g.comments}
      outdated={outdated} originalContext={originalContext} /> }));
  const jumpToComment = (context: CodeSelectionContext) => {
    setActiveActionPanel(null);
    setShowHistoricalDiff(true);
    setJumpTo({ ...context, range: { ...context.range } });
  };
  const reviewerRoles = Array.isArray(gate?.payload?.reviewers)
    ? gate.payload.reviewers.filter((role): role is string => typeof role === 'string') : [];

  const [portalContainer, setPortalContainer] = useState<HTMLElement | null>(() =>
    resolvePortalContainer(),
  );
  const [takeoverCompletionMode, setTakeoverCompletionMode] =
    useState<TakeoverCompletionMode>('approve_and_continue');
  const getPopupContainer = useCallback(() => {
    if (visible && portalContainer !== document.body && portalContainer) return portalContainer;
    return parentConfig.getPopupContainer?.(document.body) || document.body;
  }, [parentConfig.getPopupContainer, portalContainer, visible]);

  useEffect(() => {
    const handleFullscreenChange = () => setPortalContainer(resolvePortalContainer());
    document.addEventListener('fullscreenchange', handleFullscreenChange);
    handleFullscreenChange();
    return () => {
      document.removeEventListener('fullscreenchange', handleFullscreenChange);
    };
  }, []);

  const takeoverPanelConfig = resolveTakeoverPanelConfig(
    takeoverPanelMode,
    takeoverCompletionMode,
  );

  if (gate?.gate_kind === 'ai_clarification' && gate.gate_id === gateId) {
    return <GateClarificationPanel runId={runId} gateId={gate.gate_id} active={active} />;
  }

  return (
    <ConfigProvider getPopupContainer={getPopupContainer}>
      {/*
        human_approval никогда не редактирует workspace из Source; human_input редактирует только
        объявленные editable-артефакты. Делаем это явной политикой workbench, а не побочным
        эффектом null/[] в editablePaths.
      */}
      <div className={compact ? 'human-approval-gate-compact' : 'human-approval-gate-page'}>
        {!compact && (
          <HeaderBreadcrumbChipsPortal>
            <StatusTag value={gate?.status || 'awaiting'} />
            {selectedIsEditable && <Tag color="green">{t('gate.editable')}</Tag>}
          </HeaderBreadcrumbChipsPortal>
        )}
        {!compact && !isApproval && (
          <div className="page-header">
            <div>
              <Title level={3} style={{ margin: 0 }}>
                {t('route.humanGate')}
              </Title>
            </div>
          </div>
        )}

        <GateActionRail
          participants={isApproval ? <GateReviewPanel display="participants" review={g.review} reviewerRoles={reviewerRoles}
            decisionComment={decisionComment} onDecisionCommentChange={setDecisionComment} getContainer={portalContainer || document.body} /> : undefined}
          canReviewDecide={canReviewDecide}
          onReviewApproveOpen={() => setReviewerVerdict('APPROVE')}
          onReviewReworkOpen={() => setReviewerVerdict('REWORK')}
          reworkComments={isApproval ? g.reworkComments : undefined}
          onJumpToComment={jumpToComment}
          canApprove={g.canApprove}
          canRework={g.canRework}
          canStartReview={g.canStartReview}
          actionsDisabled={isApproval ? !g.review.canSend : !!submitting}
          onStartReviewApprove={async () => { if (await g.startReviewApprove()) setActiveActionPanel(null); }}
          onStartReviewRework={async () => { if (await g.startReviewRework()) setActiveActionPanel(null); }}
          summary={summary}
          viewedCount={viewedCount}
          totalFiles={totalFiles}
          isGateWaitingForAnotherRole={isGateWaitingForAnotherRole}
          isApproval={isApproval}
          isInput={isInput}
          canUseRework={canUseRework}
          isTakeoverInProgress={isTakeoverInProgress}
          canStartTakeover={canStartTakeover}
          canContinueTakeover={canContinueTakeover}
          showPullDiff={isTakeoverInProgress && activeTakeoverMode === 'ide'}
          submitting={submitting}
          loading={loading}
          onPullDiff={refresh}
          onApproveOpen={() => setActiveActionPanel('approve')}
          onReworkOpen={() => setActiveActionPanel('rework')}
          onSubmitInput={submitInput}
          canSubmitInput={g.canSubmitInput}
          onTakeoverStart={(mode) => {
            setTakeoverStartMode(mode);
            setTakeoverPanelMode('start');
          }}
          onTakeoverEnd={(completionMode) => {
            setTakeoverCompletionMode(completionMode);
            setTakeoverPanelMode('continue');
          }}
          activeActionPanel={activeActionPanel}
          onActionPanelClose={() => setActiveActionPanel(null)}
          approveComment={approveComment}
          onApproveCommentChange={setApproveComment}
          onApprove={async () => {
            const ok = await approve();
            if (!ok) return;
            setActiveActionPanel(null);
          }}
          reworkComment={reworkComment}
          onReworkCommentChange={setReworkComment}
          reworkInstruction={reworkInstruction}
          onReworkInstructionChange={setReworkInstruction}
          reworkRequests={inputRework?.requests}
          onRemoveReworkRequest={inputRework?.remove}
          canSubmitRework={canSubmitRework}
          onRequestRework={async () => {
            const ok = await requestRework();
            if (!ok) return;
            setActiveActionPanel(null);
          }}
          keepChanges={keepChanges}
          onKeepChangesToggle={handleKeepChangesToggle}
          reworkMode={reworkMode}
          reworkDiscardBlocked={reworkDiscardBlocked}
          reworkDiscardBlockedReason={reworkDiscardBlockedReason}
          keepChangesForcedByFileComments={keepChangesForcedByFileComments}
          showSessionPolicySelector={showSessionPolicySelector}
          reworkSessionPolicy={reworkSessionPolicy}
          onSessionPolicyChange={setReworkSessionPolicy}
          effectiveSessionPolicy={effectiveSessionPolicy}
          isSharedRunSessionMode={isSharedRunSessionMode}
          getContainer={portalContainer || document.body}
        />

        {isInput && g.inputPermissionsError && <Alert type="error" showIcon message={t('gate.loadGateFailed')}
          description={g.inputPermissionsError.message}
          action={<Button onClick={() => void g.refresh()}>{t('common.refresh')}</Button>} />}
        {isApproval && <GateReviewPanel display="feedback" review={g.review} activeVerdict={reviewerVerdict}
          onVerdictChange={setReviewerVerdict} decisionComment={decisionComment}
          onDecisionCommentChange={setDecisionComment} getContainer={portalContainer || document.body} />}
        {isApproval && g.comments.loadError && <Alert type="error" showIcon message={t('gate.review.comments.loadFailed')}
          description={g.comments.loadError.message} action={<Button onClick={() => void g.comments.reload()}>{t('common.refresh')}</Button>} />}
        <Row gutter={[16, 16]} className="human-gate-main-row">
          <Col xs={24} lg={24} className="human-gate-main-col">
            <Card className="human-gate-main-card" styles={{ body: { padding: 0, height: '100%', display: 'flex', minHeight: 0 } }}>
              <div className="gate-code-workspace">
              {!gate || (isApproval && !g.review.state) ? null : closed && !showHistoricalDiff ? (
                <div style={{ padding: 16 }}>
                  <Button onClick={() => setShowHistoricalDiff(true)}>{t('gate.review.showDiff')}</Button>
                  {codeComments.map((comment) => <div key={comment.id} className="gate-comment-history">
                    <a href={`#gate-comment-${comment.id}`} onClick={(event) => { event.preventDefault(); jumpToComment(commentSelection(comment)!); }}>
                      {comment.repository_alias}/{comment.file_path} · {comment.diff_side} · {comment.range?.start_line}
                    </a>
                    <pre>{comment.selected_text}</pre>
                    <GateInlineReviewThread comment={comment} controller={g.comments} />
                  </div>)}
                </div>
              ) : isInput && !g.inputCodeReady ? (
                <div
                  className="human-gate-fill-pane"
                  style={{ display: 'grid', placeItems: 'center', padding: 24 }}
                >
                  <Alert
                    type="error"
                    showIcon
                    message={g.inputPermissionsError ? t('gate.loadGateFailed') : loading ? t('common.loading') : gateRoleWarningText}
                    description={g.inputPermissions ? t('gate.onlyRoleCanContinue', { role: gateAssigneeRoleLabel }) : undefined}
                    style={{ maxWidth: 560 }}
                  />
                </div>
              ) : showTakeoverEmptyDiffState && codeComments.length === 0 ? (
                <GateTakeoverEmptyDiff onOpenCodeTab={onOpenCodeTab} takeoverMode={activeTakeoverMode} />
              ) : (
                <div style={{ height: '100%', minHeight: 0 }}>
                  <CodeChangesWorkbench
                    key={gateId}
                    dataSource={gateDataSource}
                    refreshKey={workbenchRefreshKey}
                    showFullTree={false}
                    runScopeTab={isApproval}
                    editMode={isInput && g.canSubmitInput ? 'buffered' : 'readonly'}
                    actionPaths={isInput ? requiredPaths : null}
                    editablePaths={isInput && g.canSubmitInput ? editablePaths : []}
                    editPolicy={isInput && g.canSubmitInput ? 'editable-only' : 'none'}
                    editableTab={isInput}
                    viewedTracking
                    onViewedChange={handleViewedChange}
                    onSelectPath={setSelectedPath}
                    onBufferChange={handleBufferChange}
                    forms={isInput}
                    decorations={isInput ? reworkDecorations : undefined}
                    inlineThreads={isApproval ? inlineThreads : undefined}
                    commentContexts={isApproval ? codeComments.map((comment) => commentSelection(comment)!) : undefined}
                    jumpTo={jumpTo}
                    contextMenuLabel={isApproval ? t('gate.review.comments.add') : undefined}
                    contextMenu={isInput ? (canUseRework ? inputRework?.openFromContext : undefined) : g.comments.canCreate ? (ctx) => { if (ctx.selectionContext) g.comments.open(ctx.selectionContext); } : undefined}
                    focusPath={defaultFocusPath || (codeComments[0] ? `${codeComments[0].repository_alias}/${codeComments[0].file_path}` : undefined)}
                    defaultPanel={defaultWorkbenchPanel}
                    resolveChangeOpenMode={({ change, panel }) => {
                      if (panel === 'editable') {
                        return 'file';
                      }
                      if (panel === 'run' || change?.is_run_scope) {
                        return 'file';
                      }
                      return change?.status === 'modified' || change?.status === 'present' ? 'diff' : 'file';
                    }}
                  />
                </div>
              )}
              </div>
            </Card>
          </Col>
        </Row>

        {inputRework && <RequestReworkModal open={inputRework.open} draft={inputRework.draft}
          onDraftChange={inputRework.setDraft} onOk={inputRework.add} onCancel={() => {
            inputRework.setOpen(false); inputRework.setDraft({ ...EMPTY_REQUEST_DRAFT });
          }} getContainer={portalContainer || document.body} />}
        {isApproval && <GateReviewCommentModal comments={g.comments} getContainer={portalContainer || document.body} />}

        <GateTakeoverPanel
          panelConfig={takeoverPanelConfig}
          payload={takeoverPayload}
          takeoverMode={takeoverPanelMode === 'start' ? takeoverStartMode : activeTakeoverMode}
          takeoverReview={takeoverReview}
          comment={takeoverComment}
          onCommentChange={setTakeoverComment}
          expectedRemoteHeadSha={takeoverExpectedRemoteHeadSha}
          onExpectedRemoteHeadShaChange={setTakeoverExpectedRemoteHeadSha}
          submitting={submitting}
          onClose={() => setTakeoverPanelMode(null)}
          onSubmit={async () => {
            if (takeoverPanelMode === 'continue') {
              await continueTakeover({ completionMode: takeoverCompletionMode });
              return;
            }
            const result = await startTakeover(takeoverStartMode);
            if (result.status === 'started') {
              onTakeoverStarted?.({ mode: result.mode });
            }
          }}
          getContainer={portalContainer || document.body}
        />
      </div>
    </ConfigProvider>
  );
}

export default GatePanel;
