import { useCallback, useEffect, useRef, useState } from 'react';
import { getCurrentLocale } from '@shared/i18n';
import type { VisualProposal } from '@domains/runtime/code';
import { useGateReadBarrier } from './useGateReadBarrier';
import { idempotencyHeader, useRunSectionRefresh } from '@shared/index';
import { confirmGateReviewCommentContext, createGateReviewComment, createGateReviewReply, deleteGateReviewMessage, loadGateReviewComments } from '../api/gateApi';
import { commentSelectionRequest } from '../model/commentTypes';
import type { CreateGateReviewCommentRequest, GateReviewComment, GateReviewCommentDraft, GateReviewCommentTarget, GateReviewReply } from '../model/commentTypes';
import { isReviewClosed } from '../model/reviewTypes';
import type { GateReview } from '../model/reviewTypes';

export interface UseGateReviewCommentsArgs {
  gateId?: string | null;
  runId?: string | null;
  active?: boolean;
  enabled: boolean;
  actorId?: string;
  currentUserId?: string;
  review: GateReview | null;
  input?: { gate_id: string; phase: string; permissions: { can_comment?: boolean } } | null;
  canSend: boolean;
  onSaved?: () => Promise<unknown>;
  onCommentSubmitted?: (gateId: string, fields: Record<string, string>) => void;
  onRefresh?: () => Promise<boolean>;
  onSourceRefresh?: () => Promise<unknown>;
  onConflict?: (error: Error) => Promise<unknown>;
}
interface PendingComment {
  gateId: string;
  epoch: number;
  body: CreateGateReviewCommentRequest;
  origin: 'code';
  draft: GateReviewCommentDraft;
}
interface PendingGeneralComment {
  gateId: string;
  epoch: number;
  origin: 'general';
  body: CreateGateReviewCommentRequest;
}
interface PendingReply {
  gateId: string;
  epoch: number;
  origin: 'reply';
  rootId: string;
  body: { body: string; client_request_id: string };
}
type PendingMessage = PendingComment | PendingGeneralComment | PendingReply;
function compareText(a: string, b: string): number { return a < b ? -1 : a > b ? 1 : 0; }
/** Instant JSON uses UTC with optional fractional seconds. Keep all nine nanosecond digits. */
function instantParts(value: string) {
  const fraction = value.match(/\.(\d+)Z$/)?.[1] ?? '';
  return { second: Date.parse(value.replace(/\.\d+Z$/, 'Z')), fraction: fraction.padEnd(9, '0') };
}
function chronological(a: { created_at: string; id: string }, b: { created_at: string; id: string }) {
  const first = instantParts(a.created_at); const second = instantParts(b.created_at);
  return first.second - second.second || compareText(first.fraction, second.fraction) || compareText(a.id, b.id);
}
function orderedUnique(comments: GateReviewComment[]): GateReviewComment[] {
  const merged = new Map<string, GateReviewComment>();
  for (const comment of comments) {
    const previous = merged.get(comment.id);
    merged.set(comment.id, previous?.replies || comment.replies ? { ...comment, replies: [...new Map([...(previous?.replies ?? []), ...(comment.replies ?? [])].map((reply) => [reply.id, reply])).values()].sort(chronological) } : comment);
  }
  return [...merged.values()]
    .sort(chronological);
}
function withoutDeletedMessages(comments: GateReviewComment[], deleted: ReadonlySet<string>): GateReviewComment[] {
  return comments.filter(root => !deleted.has(root.id)).map(root => ({
    ...root, replies: root.replies?.filter(reply => !deleted.has(reply.id)),
  }));
}
export function useGateReviewComments({ gateId, runId, active = true, actorId, currentUserId, enabled, review, input, canSend, onSaved, onCommentSubmitted, onRefresh, onSourceRefresh, onConflict }: UseGateReviewCommentsArgs) {
  const [discussion, setDiscussion] = useState<{ comments: GateReviewComment[]; version?: string; confirmedContextRequired: boolean }>(
    { comments: [], confirmedContextRequired: false });
  const comments = discussion.comments;
  const currentComments = useRef<GateReviewComment[]>([]);
  const readVersion = useRef(0);
  const fetchedAuthors = useRef(new Map<string, { version: number; name: string | null | undefined }>());
  const publishComments = useCallback((list: GateReviewComment[], version?: string, confirmedContextRequired?: boolean) => {
    currentComments.current = list;
    setDiscussion((previous) => ({ comments: list, version,
      confirmedContextRequired: confirmedContextRequired ?? previous.confirmedContextRequired }));
  }, []);
  const preserveFetchedAuthor = <T extends GateReviewComment | GateReviewReply>(message: T, startedAt: number): T => {
    const fetched = fetchedAuthors.current.get(message.id);
    return fetched && fetched.version > startedAt ? { ...message, author_display_name: fetched.name } : message;
  };
  const [draft, setDraft] = useState<GateReviewCommentDraft | null>(null);
  const contextConfirmation = useRef<AbortController | null>(null);
  const [confirming, setConfirming] = useState(false);
  const [generalBody, setGeneralBody] = useState('');
  const [generalError, setGeneralError] = useState<Error | null>(null);
  const [generalSubmitting, setGeneralSubmitting] = useState(false);
  const [generalCanRetry, setGeneralCanRetry] = useState(false);
  const [generalSavedVersion, setGeneralSavedVersion] = useState(0);
  const generalDraft = useRef(generalBody);
  generalDraft.current = generalBody;
  const generalPending = useRef<PendingGeneralComment | null>(null);
  const [error, setError] = useState<Error | null>(null);
  const [loadError, setLoadError] = useState<Error | null>(null);
  const [loading, setLoading] = useState(enabled && !!gateId);
  const [submitting, setSubmitting] = useState(false);
  const [canRetry, setCanRetry] = useState(false);
  const [rebinding, setRebinding] = useState(false);
  const [sourceConflict, setSourceConflict] = useState(false);
  const [conflict, setConflict] = useState(false);
  const [refreshing, setRefreshing] = useState(false);
  const [refreshFailed, setRefreshFailed] = useState(false);
  const refreshBusy = useRef(false);
  const epoch = useRef(0);
  const sequence = useRef(0);
  const readBarrier = useGateReadBarrier();
  const readTrusted = useRef(false);
  const actorContext = JSON.stringify([actorId, runId, gateId, enabled]);
  const actorContextRef = useRef(actorContext);
  if (actorContextRef.current !== actorContext) {
    actorContextRef.current = actorContext;
    readTrusted.current = false;
    ++epoch.current;
    ++sequence.current;
  }
  const selected = useRef(gateId);
  selected.current = gateId;
  const busy = useRef(false);
  const pending = useRef<PendingComment | null>(null);
  const accepted = useRef<GateReviewComment[]>([]);
  const deletedMessages = useRef(new Set<string>());
  const [deletingId, setDeletingId] = useState<string | null>(null);
  const [deleteErrors, setDeleteErrors] = useState<Record<string, Error | null>>({});
  const callbacks = useRef({ onSaved, onRefresh, onSourceRefresh, onConflict });
  callbacks.current = { onSaved, onRefresh, onSourceRefresh, onConflict };
  const valid = useCallback((selection: number, id: string) => epoch.current === selection && selected.current === id, []);

  const load = useCallback(async (signal?: AbortSignal) => {
    if (!enabled || !gateId || actorContextRef.current !== actorContext) return false;
    const manual = signal ? undefined : readBarrier.beginManual();
    signal ??= manual?.signal;
    const selection = epoch.current;
    const request = ++sequence.current;
    try {
      const { comments: list, discussion_version: discussionVersion, confirmed_context_required: confirmedContextRequired,
        deleted_message_ids: deletedIds } =
        await loadGateReviewComments(gateId, signal);
      if (signal?.aborted || !valid(selection, gateId) || request !== sequence.current) return false;
      readTrusted.current = true;
      for (const id of deletedIds ?? []) deletedMessages.current.add(id);
      const version = ++readVersion.current;
      for (const root of list) {
        fetchedAuthors.current.set(root.id, { version, name: root.author_display_name });
        for (const reply of root.replies ?? []) fetchedAuthors.current.set(reply.id, { version, name: reply.author_display_name });
      }
      // Fetched attribution is current; keep only missing local acknowledgments as fallback.
      const acceptedIds = new Set(accepted.current.map((comment) => comment.id));
      const merged = withoutDeletedMessages(orderedUnique([...accepted.current, ...list]), deletedMessages.current);
      accepted.current = merged.filter((comment) => acceptedIds.has(comment.id));
      const messageCount = (items: GateReviewComment[]) => items.reduce(
        (count, root) => count + 1 + (root.replies?.length ?? 0), 0);
      // A local acknowledgment may be newer than the fetch. Its combined view has no server version yet.
      publishComments(merged, messageCount(merged) === messageCount(list) ? discussionVersion : undefined,
        confirmedContextRequired === true);
      setLoadError(null);
      return true;
    } catch (failure) {
      if (!signal?.aborted && valid(selection, gateId) && request === sequence.current) setLoadError(failure as Error);
      throw failure;
    } finally {
      manual?.finish();
      if (valid(selection, gateId) && request === sequence.current) setLoading(false);
    }
  }, [enabled, gateId, actorContext, valid, publishComments, readBarrier]);

  useEffect(() => {
    ++epoch.current; ++sequence.current;
    readTrusted.current = false;
    readBarrier.cancelManual();
    refreshBusy.current = false; setRefreshing(false); setRefreshFailed(false);
    busy.current = false; pending.current = null; generalPending.current = null; accepted.current = [];
    deletedMessages.current.clear(); setDeletingId(null); setDeleteErrors({});
    readVersion.current = 0; fetchedAuthors.current.clear();
    setGeneralBody(''); setGeneralError(null); setGeneralSubmitting(false); setGeneralCanRetry(false); setGeneralSavedVersion(0);
    publishComments([], undefined, false); setDraft(null); setConfirming(false); setError(null); setLoadError(null); setConflict(false); setSourceConflict(false); setRebinding(false); setCanRetry(false); setSubmitting(false);
    setLoading(enabled && !!gateId);
    return () => {
      readBarrier.cancelManual();
      contextConfirmation.current?.abort();
      contextConfirmation.current = null;
      ++epoch.current;
      ++sequence.current;
    };
  }, [enabled, gateId, actorId, runId, load, publishComments, readBarrier]);
  useRunSectionRefresh(async (signal) => {
    await readBarrier.runAutomatic(signal, () => load(signal));
  }, {
    runId: runId ?? review?.run_id, section: 'gate', resourceKey: actorContext,
    intervalMs: 5000, enabled: enabled && active && !!gateId,
    repeat: input ? ['AWAITING_INPUT', 'FAILED_VALIDATION'].includes(input.phase.toUpperCase()) : !!review && !isReviewClosed(review.phase),
    onInvalidate: () => {
      ++sequence.current;
      readBarrier.cancelManual();
      contextConfirmation.current?.abort();
      contextConfirmation.current = null;
      setConfirming(false);
      readTrusted.current = false;
      fetchedAuthors.current.clear();
      publishComments([], undefined, false);
      setLoading(enabled && !!gateId);
      setLoadError(null);
    },
  });

  /** Only an explicit successful refresh clears a rejected command, never polling. */
  const refresh = useCallback(async () => {
    const selection = epoch.current;
    const updated = await load();
    if (updated && selection === epoch.current) { setConflict(false); setError(null); setGeneralError(null); }
    return updated && selection === epoch.current;
  }, [load]);

  /** Modal recovery reads both selected review and comments without changing the frozen draft. */
  const refreshReview = async (): Promise<boolean> => {
    if (!gateId || busy.current || refreshBusy.current || !callbacks.current.onRefresh) return false;
    const selection = epoch.current;
    refreshBusy.current = true; setRefreshing(true); setRefreshFailed(false);
    try {
      const updated = await callbacks.current.onRefresh();
      if (!valid(selection, gateId)) return false;
      setRefreshFailed(!updated);
      return updated;
    } catch {
      if (valid(selection, gateId)) setRefreshFailed(true);
      return false;
    } finally {
      if (valid(selection, gateId)) { refreshBusy.current = false; setRefreshing(false); }
    }
  };

  const [replyDrafts, setReplyDrafts] = useState<Record<string, string>>({});
  const [replyErrors, setReplyErrors] = useState<Record<string, Error | null>>({});
  const [replyCanRetry, setReplyCanRetry] = useState<Record<string, boolean>>({});
  const [replySubmitting, setReplySubmitting] = useState<string | null>(null);
  const replyPending = useRef<Record<string, PendingReply>>({});
  useEffect(() => {
    setReplyDrafts({}); setReplyErrors({}); setReplyCanRetry({}); setReplySubmitting(null); replyPending.current = {};
  }, [enabled, gateId, actorId, runId]);
  const discussionAllowed = readTrusted.current && enabled && (input ? input.gate_id === gateId && input.permissions.can_comment === true
    && ['AWAITING_INPUT', 'FAILED_VALIDATION'].includes(input.phase.toUpperCase()) : !!review && review.gate_id === gateId
    && review.permissions?.can_comment === true && !isReviewClosed(review.phase));
  const canCreateMessage = discussionAllowed && canSend && !refreshing && !submitting && !generalSubmitting
    && !replySubmitting && !deletingId && !conflict;
  const canSelect = canCreateMessage && !loading && !canRetry && (!sourceConflict || rebinding);
  const canCreate = canSelect && !confirming;
  const canCreateGeneral = canCreateMessage && !generalCanRetry;
  const canDelete = (message: GateReviewComment | GateReviewReply) => !!currentUserId && discussionAllowed
    && message.author_user_id === currentUserId && !deletedMessages.current.has(message.id);
  const deleteMessage = async (message: GateReviewComment | GateReviewReply): Promise<boolean> => {
    if (!gateId || !canDelete(message) || !canCreateMessage || busy.current || refreshBusy.current
      || ('replies' in message && message.replies?.length)) return false;
    const selection = epoch.current;
    busy.current = true; setDeletingId(message.id); ++sequence.current;
    setDeleteErrors(values => ({ ...values, [message.id]: null }));
    try {
      await deleteGateReviewMessage(gateId, message.id);
      if (!valid(selection, gateId)) return false;
      deletedMessages.current.add(message.id);
      accepted.current = withoutDeletedMessages(accepted.current, deletedMessages.current);
      publishComments(withoutDeletedMessages(currentComments.current, deletedMessages.current));
      try {
        await callbacks.current.onSaved?.();
        if (valid(selection, gateId)) await load();
      } catch {
        // The deletion is acknowledged; subsequent polling can refresh discussion metadata.
      }
      return valid(selection, gateId);
    } catch (failure) {
      if (valid(selection, gateId)) setDeleteErrors(values => ({ ...values, [message.id]: failure as Error }));
      return false;
    } finally {
      if (valid(selection, gateId)) { busy.current = false; setDeletingId(null); }
    }
  };
  const setReplyBody = (rootId: string, body: string) => setReplyDrafts((values) => ({ ...values, [rootId]: body }));
  const saveReply = async (rootId: string) => {
    if (!gateId || !canCreateMessage || !replyDrafts[rootId]?.trim()) return false;
    const body = replyDrafts[rootId]!;
    const original = replyPending.current[rootId];
    // Replaying an unchanged draft is safe; editing must not replace the unresolved request.
    if (original && original.body.body !== body) return false;
    return execute(original ?? { gateId, epoch: epoch.current, origin: 'reply', rootId,
      body: { body, client_request_id: idempotencyHeader() } });
  };
  // A completed receipt can replay after closure, but only in the same readable actor context.
  const replayAvailable = readTrusted.current && enabled && (input?.gate_id ?? review?.gate_id) === gateId && !loading && !loadError;
  const retryReply = async (rootId: string) => {
    const command = replyPending.current[rootId];
    return replayAvailable && replyCanRetry[rootId] && command ? execute(command) : false;
  };
  const open = (context: GateReviewCommentTarget) => {
    if ((context.contextType === 'RUN_ARTIFACT' || context.contextType === 'VISUAL') && context.sourceKey !== `gate:${gateId}`) return;
    const replacingEdit = draft?.context.contextType === 'VISUAL' && draft.context.edit && context.contextType === 'VISUAL';
    if (!gateId || !(replacingEdit ? canSelect : canCreate) || (draft && !rebinding && !replacingEdit)) return;
    if (context.contextType !== 'VISUAL' && (!context.selectedText || !context.range)) return;
    const captured: GateReviewCommentTarget = context.contextType === 'VISUAL'
      ? { ...context, visualContext: { ...context.visualContext, point: { ...context.visualContext.point }, viewport: { ...context.visualContext.viewport } } }
      : { ...context, range: { ...context.range } };
    setDraft((value) => ({ context: captured, body: rebinding ? value?.body ?? '' : '' }));
    setRebinding(false); setSourceConflict(false); setError(null);
    if (!discussion.confirmedContextRequired && captured.contextType !== 'VISUAL') return;

    const controller = new AbortController();
    const selection = epoch.current;
    contextConfirmation.current?.abort();
    contextConfirmation.current = controller;
    setConfirming(true);
    const isCurrent = () => !controller.signal.aborted && contextConfirmation.current === controller && valid(selection, gateId);
    void confirmGateReviewCommentContext(gateId, commentSelectionRequest(captured), controller.signal)
      .then(({ context_signature }) => {
        if (isCurrent()) {
          setDraft((value) => value?.context === captured ? { ...value, contextSignature: context_signature } : value);
        }
      })
      .catch((failure) => {
        if (isCurrent()) { setError(failure as Error); setSourceConflict(true); }
      })
      .finally(() => {
        if (isCurrent()) { contextConfirmation.current = null; setConfirming(false); }
      });
  };
  const setPreview = (preview?: VisualProposal) => setDraft(value => value ? { ...value, preview } : value);
  const setBody = (body: string) => setDraft((value) => value ? { ...value, body } : value);
  const close = () => {
    if (busy.current || refreshBusy.current || pending.current) return;
    contextConfirmation.current?.abort();
    contextConfirmation.current = null;
    setConfirming(false); setDraft(null); setSourceConflict(false); setRebinding(false); setError(null);
  };

  const rebindSource = async () => {
    if (!sourceConflict || !draft || busy.current || refreshBusy.current || pending.current || !gateId) return false;
    const selection = epoch.current;
    setRefreshing(true); refreshBusy.current = true;
    try {
      if (!callbacks.current.onSourceRefresh) throw new Error('Source reload unavailable');
      const refreshed = await callbacks.current.onSourceRefresh();
      if (refreshed === false) throw new Error('Source reload failed');
      if (!valid(selection, gateId)) return false;
      setRebinding(true);
      return true;
    } catch (failure) {
      if (valid(selection, gateId)) setError(failure as Error);
      return false;
    } finally {
      if (valid(selection, gateId)) { setRefreshing(false); refreshBusy.current = false; }
    }
  };
  const cancelRebind = () => setRebinding(false);

  const execute = async (command: PendingMessage): Promise<boolean> => {
    if (busy.current || refreshBusy.current || !valid(command.epoch, command.gateId)) return false;
    const startedAt = readVersion.current;
    const updateError = command.origin === 'reply'
      ? (issue: Error | null) => setReplyErrors((values) => ({ ...values, [command.rootId]: issue }))
      : command.origin === 'general' ? setGeneralError : setError;
    const updateSubmitting = command.origin === 'reply'
      ? (value: boolean) => setReplySubmitting(value ? command.rootId : null)
      : command.origin === 'general' ? setGeneralSubmitting : setSubmitting;
    const updateCanRetry = command.origin === 'reply'
      ? (value: boolean) => setReplyCanRetry((values) => ({ ...values, [command.rootId]: value }))
      : command.origin === 'general' ? setGeneralCanRetry : setCanRetry;
    const retainPending = (retain: boolean) => {
      if (command.origin === 'reply') {
        if (retain) replyPending.current[command.rootId] = command;
        else delete replyPending.current[command.rootId];
      } else if (command.origin === 'general') generalPending.current = retain ? command : null;
      else pending.current = retain ? command : null;
      updateCanRetry(retain);
    };
    busy.current = true; updateSubmitting(true); updateError(null); ++sequence.current;
    try {
      let receipt: GateReviewComment | GateReviewReply;
      try {
        // A change has its own signed selection, including the requested property and value.
        if (command.origin === 'code' && command.draft.context.contextType === 'VISUAL'
            && command.body.visual_context?.operation && !command.body.context_signature) {
          const controller = new AbortController();
          contextConfirmation.current = controller;
          const proof = await confirmGateReviewCommentContext(command.gateId,
            commentSelectionRequest({ ...command.draft.context,
              visualContext: command.body.visual_context }), controller.signal);
          if (!valid(command.epoch, command.gateId) || controller.signal.aborted) return false;
          command.body.context_signature = proof.context_signature;
          contextConfirmation.current = null;
        }
        receipt = command.origin === 'reply'
          ? await createGateReviewReply(command.gateId, command.rootId, command.body)
          : await createGateReviewComment(command.gateId, command.body, command.body.client_request_id);
      } catch (failure) {
        if (!valid(command.epoch, command.gateId)) return false;
        const issue = failure as Error & { status?: number };
        retainPending(issue.status === undefined || issue.status >= 500); updateError(issue);
        const sourceFailure = command.origin === 'code' && command.body.artifact_context && (
          (issue.status === 400 && /(?:^|: )(?:Selection does not match Source|Invalid selection range(?: or selected_text)?|Artifact Source is not commentable)$/.test(issue.message))
          || (issue.status === 404 && /(?:^|: )File not found: /.test(issue.message)));
        const visualSourceFailure = command.origin === 'code' && command.body.visual_context && (
          (issue.status === 409 && /(?:HTML source has changed|selected visual context has changed|selected file is no longer|selected file changed during visual confirmation|Visual quote does not match)/i.test(issue.message))
          || (issue.status === 400 && /(?:visual element ID|visual element path|confirmed selection)/i.test(issue.message)));
        if (sourceFailure || visualSourceFailure || (issue.status === 409 && /^(?:conflict: )?STALE_ARTIFACT_SOURCE:/.test(issue.message))) {
          setSourceConflict(true);
        } else if (issue.status === 409) {
          setConflict(true);
          try { await callbacks.current.onConflict?.(issue); }
          catch (refreshFailure) { if (valid(command.epoch, command.gateId)) updateError(refreshFailure as Error); }
        }
        return false;
      }
      // SSE may already have closed this panel. Acknowledge only the saved body in its owning Run.
      const key = command.origin === 'reply' ? 'reply:' + command.rootId : command.origin === 'general' ? 'generalBody' : 'draft';
      if (actorContextRef.current === actorContext) onCommentSubmitted?.(command.gateId, { [key]: command.body.body });
      if (!valid(command.epoch, command.gateId)) return false;
      retainPending(false);
      let rootId: string;
      let updated: GateReviewComment[];
      if (command.origin === 'reply') {
        const reply = preserveFetchedAuthor(receipt as GateReviewReply, startedAt);
        rootId = command.rootId;
        updated = currentComments.current.map((root) => root.id === rootId
          ? { ...root, replies: [...new Map([...(root.replies ?? []), reply].map((value) => [value.id, value])).values()].sort(chronological) }
          : root);
        setReplyDrafts((values) => values[rootId] === command.body.body ? { ...values, [rootId]: '' } : values);
      } else {
        let root = preserveFetchedAuthor(receipt as GateReviewComment, startedAt);
        root = { ...root, replies: root.replies?.map((reply) => preserveFetchedAuthor(reply, startedAt)) };
        rootId = root.id;
        updated = orderedUnique([...currentComments.current, root]);
        // Only clear the acknowledged draft, retaining edits made after an uncertain response.
        if (command.origin === 'general') {
          setGeneralBody((value) => value === command.body.body ? '' : value);
          setGeneralSavedVersion((value) => value + 1);
        } else {
          setDraft((value) => value?.body === command.draft.body && value.context === command.draft.context ? null : value);
        }
      }
      accepted.current = withoutDeletedMessages(orderedUnique([...accepted.current, ...updated.filter((root) => root.id === rootId)]), deletedMessages.current);
      if (readTrusted.current) publishComments(withoutDeletedMessages(updated, deletedMessages.current));
      try {
        await callbacks.current.onSaved?.();
        if (!valid(command.epoch, command.gateId)) return false;
        await load();
      } catch (refreshFailure) {
        if (valid(command.epoch, command.gateId)) updateError(refreshFailure as Error);
      }
      return valid(command.epoch, command.gateId);
    } finally {
      if (valid(command.epoch, command.gateId)) { busy.current = false; updateSubmitting(false); }
    }
  };
  const save = async (change?: VisualProposal) => {
    if (!canCreate || rebinding || !gateId || !draft || (!change && !draft.body.trim())
        || ((discussion.confirmedContextRequired || draft.context.contextType === 'VISUAL') && !draft.contextSignature)) return false;
    const body: CreateGateReviewCommentRequest = {
      ...commentSelectionRequest(draft.context), context_signature: draft.contextSignature,
      body: draft.body, client_request_id: idempotencyHeader(),
    };
    if (change) {
      if (!body.visual_context) return false;
      const language = getCurrentLocale();
      body.visual_context = { ...body.visual_context, operation: { ...change, language } };
      body.body = change.type === 'batch' ? change.changes.map(item => item.new).join('\n') : change.new;
      delete body.context_signature;
    }
    return execute({ gateId, epoch: epoch.current, body, draft, origin: 'code' });
  };
  const retry = async () => replayAvailable && pending.current ? execute(pending.current) : false;
  const saveGeneral = async () => {
    if (!canCreateGeneral || !gateId || !generalDraft.current.trim()) return false;
    return execute({ gateId, epoch: epoch.current, origin: 'general',
      body: { body: generalDraft.current, client_request_id: idempotencyHeader() } });
  };
  const retryGeneral = async () => replayAvailable && generalPending.current ? execute(generalPending.current) : false;
  return { generalBody, setGeneralBody, generalError, generalSubmitting, generalCanRetry, generalSavedVersion, canCreateGeneral, saveGeneral, retryGeneral, replyCanRetry, retryReply, replyDrafts, replyErrors, replySubmitting, setReplyBody, saveReply, canDelete, deleteMessage, deletingId, deleteErrors, canCreateReply: canCreateMessage, canReply: discussionAllowed, comments, discussionVersion: discussion.version, draft, sourceConflict, rebinding, rebindSource, cancelRebind, loading, error, loadError, submitting, conflict, canRetry, canCreate, refreshing, refreshFailed, refreshReview, open, setBody, setPreview, close, save, retry, refresh, reload: load };
}
export type UseGateReviewCommentsResult = ReturnType<typeof useGateReviewComments>;
