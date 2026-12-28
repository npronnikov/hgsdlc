import { useCallback, useContext, useEffect, useLayoutEffect, useMemo, useRef, useState } from 'react';
import { Alert, Button, Card, Col, ConfigProvider, Row, Tag, Typography } from 'antd';
import { ArrowLeftOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import { v4 as uuidv4 } from 'uuid';
import { HeaderBreadcrumbChipsPortal } from '@app/shell';
import { StatusTag } from '@shared/index';
import { usePermissionVisibility } from '@shared/rbac/PermissionVisibility';
import type { FileSelectionContext, InlineCodeThread, DesignReviewFocus, DesignReviewInteraction } from '@domains/runtime/code';
import { CodeChangesWorkbench, matchesAnyEditablePath, selectionPath } from '@domains/runtime/code';
import GateTakeoverPanel, { GateTakeoverEmptyDiff } from './GateTakeoverPanel';
import { RequestReworkModal } from './GateReworkPanel';
import GateActionRail from './GateActionRail';
import { GateReviewPanel } from './GateReviewPanel';
import { GateInlineReviewThread } from './GateInlineReviewThread';
import { GateReviewCommentModal, GateVisualEditor } from './GateReviewCommentModal';
import { GateReviewDeleteButton } from './GateReviewPrimitives';
import { GateClarificationPanel } from './GateClarificationPanel';
import { commentSelection, commentTarget, commentTargetLabel, visualCommentTarget } from '../model/commentTypes';
import type { GateReviewComment, GateReviewCommentTarget, GateReviewReply } from '../model/commentTypes';
import { isReviewClosed } from '../model/reviewTypes';
import type { ReviewVerdict } from '../model/reviewTypes';
import { useGate } from '../hooks/useGate';
import {
  artifactEditablePath,
  EMPTY_REQUEST_DRAFT,
  resolvePortalContainer,
  resolveTakeoverPanelConfig,
} from '../model/gateUtils';
import type { TakeoverCompletionMode, TakeoverStartMode } from '../model/types';

const { Title } = Typography;

export type GateDraftFields = Record<string, string>;

export interface GatePanelProps {
  runId?: string | null;
  gateId?: string | null;
  onResolved?: () => void | Promise<void>;
  returnAfterApplied?: boolean;
  compact?: boolean;
  preferMarkdownPreview?: boolean;
  active?: boolean;
  onOpenCodeTab?: () => void;
  onDraftChange?: (id: string, fields: GateDraftFields) => void;
  onDraftSubmitted?: (id: string, sent: GateDraftFields, commandId?: string) => void;
  onTakeoverStarted?: (result: { mode: TakeoverStartMode }) => void;
}

export function GatePanel({
  runId,
  gateId,
  onResolved,
  returnAfterApplied = false,
  compact = false,
  preferMarkdownPreview = returnAfterApplied && !compact,
  active = true,
  onOpenCodeTab,
  onTakeoverStarted,
  onDraftChange,
  onDraftSubmitted,
}: GatePanelProps): JSX.Element {
  const { t } = useTranslation();
  const visible = usePermissionVisibility();
  const parentConfig = useContext(ConfigProvider.ConfigContext);
  const sourceReload = useRef<(() => Promise<void>) | null>(null);
  const onSourceReloadReady = useCallback((reload: (() => Promise<void>) | null) => { sourceReload.current = reload; }, []);
  const [revertInputFile, setRevertInputFile] = useState<(() => void) | null>(null);
  const onRevertReady = useCallback((revert: (() => void) | null) => setRevertInputFile(() => revert), []);
  const onSourceRefresh = useCallback(async () => {
    if (!sourceReload.current) throw new Error(t('code.failedToLoadFile'));
    await sourceReload.current();
  }, [t]);
  const g = useGate({ runId, gateId, active, onResolved, returnAfterApplied, onSourceRefresh, onCommentSubmitted: onDraftSubmitted, onSubmitted: (kind, commandId, edits) => {
    if (!gateId) return;
    // Keep the submitted values, including the original files of an idempotent retry.
    const sent: GateDraftFields = {};
    if (kind === 'input') {
      for (const edit of edits ?? []) {
        const artifact = g.editableArtifacts.find(a => a.path === edit.path);
        const path = Object.keys(g.gateBuffer).find(key => key === edit.path
          || matchesAnyEditablePath(key, [artifactEditablePath(artifact)])) ?? edit.path;
        sent['input:' + path] = path + '\n' + edit.content;
      }
    } else {
      for (const [key, value] of Object.entries(fields)) {
        if (key.startsWith(kind + ':')) sent[key] = value;
      }
      if (!commandId && currentDraft.current.gateId === gateId) {
        const latest = currentDraft.current.fields;
        if (sent['decision:comment'] && latest['decision:comment'] === sent['decision:comment']) setDecisionComment('');
        if (sent['takeover:comment'] && latest['takeover:comment'] === sent['takeover:comment']) setTakeoverComment('');
        if (sent['approve:comment'] && latest['approve:comment'] === sent['approve:comment']) setApproveComment('');
        if (sent['rework:comment'] && latest['rework:comment'] === sent['rework:comment']) setReworkComment('');
        if (sent['rework:instruction'] && latest['rework:instruction'] === sent['rework:instruction']) setReworkInstruction('');
      }
    }
    onDraftSubmitted?.(gateId, sent, commandId);
  } });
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

  const wasActive = useRef(active);
  useEffect(() => {
    if (active && !wasActive.current) void refresh();
    wasActive.current = active;
  }, [active, refresh]);

  useEffect(() => {
    if (g.canRetryRework && activeActionPanel === 'rework') setActiveActionPanel(null);
  }, [g.canRetryRework, activeActionPanel, setActiveActionPanel]);

  const [decisionComment, setDecisionComment] = useState('');
  const { generalBody, draft, replyDrafts } = g.comments;
  const requests = inputRework?.requests;
  const instruction = inputRework?.draft.instruction;
  const fields = useMemo(() => {
    const values: GateDraftFields = {
      'approve:comment': approveComment, 'decision:comment': decisionComment, 'rework:comment': reworkComment,
      'rework:instruction': reworkInstruction, 'takeover:comment': takeoverComment, generalBody, draft: draft?.body ?? '',
      request: instruction ?? '',
    };
    for (const [id, text] of Object.entries(replyDrafts)) values['reply:' + id] = text;
    for (const item of requests ?? []) values['rework:request:' + item.id] = item.instruction;
    for (const [path, value] of Object.entries(g.gateBuffer)) values['input:' + path] = path + '\n' + value;
    return Object.fromEntries(Object.entries(values).filter(([, value]) => value));
  }, [approveComment, decisionComment, reworkComment, reworkInstruction, takeoverComment, generalBody, draft?.body,
    replyDrafts, instruction, requests, g.gateBuffer]);
  const currentDraft = useRef({ gateId, fields });
  currentDraft.current = { gateId, fields };
  useLayoutEffect(() => {
    if (gateId) onDraftChange?.(gateId, fields);
  }, [gateId, onDraftChange, fields]);
  const [reviewerVerdict, setReviewerVerdict] = useState<ReviewVerdict | null>(null);
  const [jumpTo, setJumpTo] = useState<FileSelectionContext | null>(null);
  const [visualFocus, setVisualFocus] = useState<DesignReviewFocus>();
  const [showDiscussionHistory, setShowDiscussionHistory] = useState(false);
  const [showHistoricalDiff, setShowHistoricalDiff] = useState(false);
  const closed = g.discussionClosed || (isInput ? !!g.inputPermissions && !['AWAITING_INPUT', 'FAILED_VALIDATION'].includes(g.inputPermissions.phase.toUpperCase()) : isReviewClosed(g.review.state?.phase));
  const discussionHistoryOpen = showDiscussionHistory || (closed && !showHistoricalDiff);
  const toggleDiscussionHistory = () => {
    if (discussionHistoryOpen) setShowHistoricalDiff(true);
    setShowDiscussionHistory(!discussionHistoryOpen);
  };
  useEffect(() => { setDecisionComment(''); setShowHistoricalDiff(false); setShowDiscussionHistory(false); setReviewerVerdict(null); setJumpTo(null); setVisualFocus(undefined); }, [gateId]);

  const canReviewDecide = !closed && g.review.state?.phase === 'REVIEW_IN_PROGRESS'
    && g.review.state.permissions.can_review_decide;
  const codeComments = useMemo(() => g.comments.comments.filter((comment) => commentSelection(comment)), [g.comments.comments]);
  const historyComments = g.comments.comments.filter(comment => commentTarget(comment));
  const inlineThreads: InlineCodeThread[] = codeComments.map((comment) => ({ id: comment.id, context: commentSelection(comment)!,
    retainOnChange: true,
    content: ({ outdated, originalContext }) => <GateInlineReviewThread comment={comment} controller={g.comments}
      outdated={outdated} originalContext={originalContext} /> }));
  const jumpToComment = (context: GateReviewCommentTarget) => {
    setActiveActionPanel(null);
    setShowHistoricalDiff(true);
    setShowDiscussionHistory(false);
    if (context.contextType === 'VISUAL') {
      setJumpTo(null);
      setVisualFocus({ target: context, requestId: uuidv4() });
    } else {
      setVisualFocus(undefined);
      setJumpTo({ ...context, range: { ...context.range } });
    }
  };
  const markerMessage = (message: GateReviewComment | GateReviewReply) => ({
    id: message.id,
    label: message.body,
    author: message.author_display_name?.trim() || message.author_username,
    actions: <GateReviewDeleteButton message={message} controller={g.comments} />,
  });
  const edit = g.comments.draft?.context.contextType === 'VISUAL' && g.comments.draft.context.edit
    ? g.comments.draft.context : undefined;
  const interactiveDesignReview: DesignReviewInteraction | undefined = visible && active && isApproval ? {
    canComment: (g.comments.canCreate || !!edit) && !closed,
    editor: edit && !closed ? {
      target: edit,
      controls: <GateVisualEditor comments={g.comments} target={edit} />,
      preview: g.comments.draft?.preview,
      locked: g.comments.submitting || g.comments.canRetry || g.comments.refreshing,
      cancel: g.comments.close,
    } : undefined,
    previewChanges: !closed,
    markers: historyComments.flatMap(comment => {
      const target = visualCommentTarget(comment);
      return target ? [{ ...markerMessage(comment), target, replies: comment.replies?.map(markerMessage) }] : [];
    }),
    focus: visualFocus,
    onComment: target => g.comments.open(target),
  } : undefined;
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
  }, [parentConfig, portalContainer, visible]);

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

        {g.commandStatus && <Alert showIcon role="status"
          type={g.commandStatus === 'applied' ? 'success' : g.commandStatus === 'conflict' || g.commandStatus === 'invalid' ? 'warning' : 'info'}
          message={t(`gate.commandStatus.${g.commandStatus}`)} />}
        <GateActionRail
          discussionHistory={{ count: historyComments.length, open: discussionHistoryOpen, onToggle: toggleDiscussionHistory }}
          participants={isApproval ? <GateReviewPanel display="participants" review={g.review} reviewerRoles={reviewerRoles}
            decisionComment={decisionComment} onDecisionCommentChange={setDecisionComment} getContainer={portalContainer || document.body} /> : undefined}
          canReviewDecide={canReviewDecide}
          onReviewApproveOpen={() => setReviewerVerdict('APPROVE')}
          onReviewReworkOpen={() => setReviewerVerdict('REWORK')}
          reworkComments={g.reworkComments}
          reworkInstructionPreview={g.reworkInstructionPreview}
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
          onRevertInputFile={revertInputFile ?? undefined}
          canSubmitInput={g.canSubmitInput}
          canRetryInput={g.canRetryInput}
          canRetryRework={g.canRetryRework}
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
          onApprove={async () => { if (await approve()) setActiveActionPanel(null); }}
          reworkComment={reworkComment}
          onReworkCommentChange={setReworkComment}
          reworkInstruction={reworkInstruction}
          onReworkInstructionChange={setReworkInstruction}
          reworkRequests={inputRework?.requests}
          onRemoveReworkRequest={inputRework?.remove}
          canSubmitRework={canSubmitRework}
          onRequestRework={async () => { if (await requestRework()) setActiveActionPanel(null); }}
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
        {g.comments.rebinding && <Alert type="info" message={t('gate.review.comments.reselectSource')}
          action={<Button onClick={g.comments.cancelRebind}>{t('common.cancel')}</Button>} />}
        {g.comments.loadError && <Alert type="error" showIcon message={t('gate.review.comments.loadFailed')}
          description={g.comments.loadError.message} action={<Button onClick={() => void g.comments.reload()}>{t('common.refresh')}</Button>} />}
        <Row gutter={[16, 16]} className="human-gate-main-row">
          <Col xs={24} lg={24} className="human-gate-main-col">
            <Card className="human-gate-main-card" styles={{ body: { padding: 0, height: '100%', display: 'flex', minHeight: 0 } }}>
              <div className="gate-code-workspace">
              {(!gate && historyComments.length === 0) || (isApproval && !g.review.state) ? null : discussionHistoryOpen ? (
                <div style={{ padding: 16, height: '100%', overflowY: 'auto' }}>
                  <Button icon={<ArrowLeftOutlined aria-hidden="true" />} onClick={toggleDiscussionHistory}>{t('gate.review.backToGate')}</Button>
                  {historyComments.map((comment) => <div key={comment.id} id={`gate-comment-${comment.id}`} className="gate-comment-history">
                    <a href={`#gate-comment-${comment.id}`} onClick={(event) => { event.preventDefault(); jumpToComment(commentTarget(comment)!); }}>
                      {commentTargetLabel(commentTarget(comment)!)} · {comment.range?.start_line}
                    </a>
                    <pre>{comment.visual_context?.quote ?? comment.selected_text}</pre>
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
              ) : showTakeoverEmptyDiffState && historyComments.length === 0 ? (
                <GateTakeoverEmptyDiff onOpenCodeTab={onOpenCodeTab} takeoverMode={activeTakeoverMode} />
              ) : (
                <div style={{ height: '100%', minHeight: 0 }}>
                  <CodeChangesWorkbench
                    key={isInput ? g.inputBufferKey : gateId}
                    dataSource={gateDataSource}
                    refreshKey={workbenchRefreshKey}
                    showFullTree={false}
                    runScopeTab
                    editMode={isInput && g.canSubmitInput ? 'buffered' : 'readonly'}
                    actionPaths={isInput ? requiredPaths : null}
                    editablePaths={isInput && g.canSubmitInput ? editablePaths : []}
                    editPolicy={isInput && g.canSubmitInput ? 'editable-only' : 'none'}
                    editableTab={isInput}
                    viewedTracking
                    onViewedChange={handleViewedChange}
                    onSelectPath={setSelectedPath}
                    onSourceReloadReady={onSourceReloadReady}
                    onRevertReady={isInput ? onRevertReady : undefined}
                    onBufferChange={handleBufferChange}
                    initialBuffer={isInput ? g.gateBuffer : undefined}
                    forms={isInput}
                    decorations={isInput ? reworkDecorations : undefined}
                    inlineThreads={inlineThreads}
                    commentContexts={codeComments.map((comment) => commentSelection(comment)!)}
                    jumpTo={jumpTo}
                    designReview={interactiveDesignReview}
                    preferMarkdownPreview={preferMarkdownPreview && isApproval}
                    contextMenuLabel={g.comments.canCreate ? t('gate.review.comments.add') : undefined}
                    fullFileContextMenuLabel={isInput && canUseRework ? t('gate.requestReworkTitle') : undefined}
                    contextMenu={g.comments.canCreate || (isInput && canUseRework) ? (ctx) => { if (g.comments.canCreate && ctx.selectionContext) g.comments.open(ctx.selectionContext);
                      else if (isInput && canUseRework && !ctx.selectedText) inputRework?.openFromContext(ctx); } : undefined}
                    focusPath={defaultFocusPath || (codeComments[0] ? selectionPath(commentSelection(codeComments[0])!) : undefined)}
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
        {!edit && <GateReviewCommentModal comments={g.comments} getContainer={portalContainer || document.body} />}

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
            if (result.status === 'started') onTakeoverStarted?.({ mode: result.mode });
          }}
          getContainer={portalContainer || document.body}
        />
      </div>
    </ConfigProvider>
  );
}

export default GatePanel;
