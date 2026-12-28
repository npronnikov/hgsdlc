import { useCallback, useEffect, useRef, useState } from 'react';
import { useGateReadBarrier } from './useGateReadBarrier';
import { idempotencyHeader, useRunSectionRefresh } from '@shared/index';
import { approveGate, loadGateReview, reworkGate, startGateReview, submitGateReviewDecision } from '../api/gateApi';
import type { ReworkRequest } from '../api/gateApi';
import { isGateCommandReceipt, isReviewClosed } from '../model/reviewTypes';
import type { GateCommandReceipt, GateSubmission } from '../model/reviewTypes';
import type { GateActionReceipt, GateReview, GateReviewState, ReviewVerdict, StartGateReviewRequest } from '../model/reviewTypes';

export interface UseGateReviewArgs {
  gateId?: string | null;
  runId?: string | null;
  active?: boolean;
  enabled: boolean;
  queued?: boolean;
  actorId?: string;
  onResolved?: () => void | Promise<void>;
  appliedCommandId?: string | null;
  onReworkConflict?: () => void;
  onSubmitted?: GateSubmission;
  onAcceptedCommand?: (receipt: GateCommandReceipt) => void;
  /** Read comments without workspace; false reports a superseded read. clearConflict is explicit refresh only. */
  onRefreshComments?: (clearConflict?: boolean) => Promise<void | boolean>;
}
type CommandKind = 'start-review' | 'review-decision' | 'approve' | 'rework';
interface PendingCommand {
  gateId: string;
  kind: CommandKind;
  epoch: number;
  startsReworkReview?: boolean;
  onSubmitted?: GateSubmission;
  send: () => Promise<GateReviewState | GateActionReceipt>;
}
export function useGateReview({ gateId, runId, active = true, actorId, enabled, queued = false, onResolved, appliedCommandId, onRefreshComments, onReworkConflict, onAcceptedCommand, onSubmitted }: UseGateReviewArgs) {
  const context = JSON.stringify([actorId, runId, gateId]);
  const contextRef = useRef(context);
  contextRef.current = context;
  const stateContextRef = useRef('');
  const [state, setState] = useState<GateReview | null>(null);
  const [error, setError] = useState<Error | null>(null);
  const [conflict, setConflict] = useState(false);
  const [reworkConflict, setReworkConflict] = useState(false);
  const [loading, setLoading] = useState(false);
  const [submitting, setSubmitting] = useState<CommandKind | null>(null);
  const [canRetry, setCanRetry] = useState(false);
  const selectedRef = useRef(gateId);
  selectedRef.current = gateId;
  const sequence = useRef(0);
  const readBarrier = useGateReadBarrier();
  const readTrusted = useRef(false);
  const failedRead = useRef<Error | null>(null);
  const selectionEpoch = useRef(0);
  const pending = useRef<PendingCommand | null>(null);
  const busy = useRef(false);
  const resolved = useRef(false);
  const acceptedCommandId = useRef<string | null>(null);
  const callbacks = useRef({ onResolved, onRefreshComments, onReworkConflict, onAcceptedCommand });
  callbacks.current = { onResolved, onRefreshComments, onReworkConflict, onAcceptedCommand };

  const load = useCallback(async (signal?: AbortSignal, retryOnError = false): Promise<GateReview | null> => {
    if (!enabled || !gateId) return null;
    const manual = signal ? undefined : readBarrier.beginManual();
    signal ??= manual?.signal;
    const request = ++sequence.current;
    try {
      const next = await loadGateReview(gateId, signal);
      if (signal?.aborted || request !== sequence.current || contextRef.current !== context || selectedRef.current !== gateId) return null;
      if (next.gate_id !== gateId || (runId && next.run_id !== runId)) throw new Error('Gate review identity does not match');
      readTrusted.current = true;
      const previousReadError = failedRead.current;
      failedRead.current = null;
      if (previousReadError) setError(previous => previous === previousReadError ? null : previous);
      stateContextRef.current = context;
      setState(next);
      return next;
    } catch (err) {
      if (!signal?.aborted && contextRef.current === context && selectedRef.current === gateId && request === sequence.current) {
        failedRead.current = err as Error;
        setError(err as Error);
      }
      if (retryOnError) throw err;
      return null;
    } finally {
      manual?.finish();
      if (contextRef.current === context && request === sequence.current && selectedRef.current === gateId) setLoading(false);
    }
  }, [enabled, gateId, context, runId, readBarrier]);

  useEffect(() => {
    ++sequence.current;
    ++selectionEpoch.current;
    readTrusted.current = false;
    failedRead.current = null;
    readBarrier.cancelManual();
    pending.current = null;
    busy.current = false;
    resolved.current = false;
    acceptedCommandId.current = null;
    setState(null);
    setError(null);
    setConflict(false);
    setReworkConflict(false);
    setCanRetry(false);
    setSubmitting(null);
    setLoading(enabled && !!gateId);
    return () => { ++selectionEpoch.current; ++sequence.current; readBarrier.cancelManual(); };
  }, [enabled, gateId, context, readBarrier]);

  useRunSectionRefresh(async (signal) => {
    await readBarrier.runAutomatic(signal, () => load(signal, true));
  }, {
    runId: runId ?? state?.run_id, section: 'gate', resourceKey: context,
    intervalMs: 5000, enabled: enabled && active && !!gateId,
    repeat: !isReviewClosed(state?.phase),
    onInvalidate: () => {
      ++sequence.current;
      readBarrier.cancelManual();
      readTrusted.current = false;
      failedRead.current = null;
      stateContextRef.current = '';
      setState(null);
      setLoading(enabled && !!gateId);
      setError(null);
    },
  });

  const refreshComments = useCallback(async (clearConflict = false): Promise<boolean> => {
    const epoch = selectionEpoch.current;
    try {
      const updated = await callbacks.current.onRefreshComments?.(clearConflict);
      return updated !== false && epoch === selectionEpoch.current;
    } catch (err) {
      if (epoch === selectionEpoch.current) setError(err as Error);
      return false;
    }
  }, []);

  const refresh = useCallback(async (options?: { requireComments?: boolean }) => {
    const epoch = selectionEpoch.current;
    setLoading(true);
    const next = await load();
    if (!next || epoch !== selectionEpoch.current) return null;
    const commentsUpdated = await refreshComments(true);
    if (epoch !== selectionEpoch.current) return null;
    if (commentsUpdated) {
      setConflict(false);
      setReworkConflict(false);
      setError(null);
      return next;
    }
    // Existing consumers (including takeover) may still use the authoritative review GET.
    return options?.requireComments ? null : next;
  }, [load, refreshComments]);

  /** Conflict recovery reads current state, but requires a visible refresh before a new verdict. */
  const handleConflict = useCallback(async (err: Error) => {
    const epoch = selectionEpoch.current;
    setError(err);
    setConflict(true);
    await load();
    if (epoch !== selectionEpoch.current) return;
    await refreshComments();
  }, [load, refreshComments]);

  const execute = useCallback(async (command: PendingCommand): Promise<boolean> => {
    if (busy.current || selectedRef.current !== command.gateId || command.epoch !== selectionEpoch.current) return false;
    busy.current = true;
    setSubmitting(command.kind);
    setError(null);
    // Do not allow a polling response started before this command to overwrite its GET.
    ++sequence.current;
    let receipt: GateReviewState | GateActionReceipt;
    try {
      receipt = await command.send();
    } catch (err) {
      if (command.epoch !== selectionEpoch.current) return false;
      if (selectedRef.current === command.gateId) {
        const failure = err as Error & { status?: number };
        if (failure.status === 409) {
          pending.current = null;
          setCanRetry(false);
          if (command.kind === 'rework' || command.startsReworkReview) {
            setReworkConflict(true);
            callbacks.current.onReworkConflict?.();
          }
          await handleConflict(failure);
        } else {
          // Only uncertain transport/server failures can replay the identical logical request.
          const retryable = failure.status === undefined || failure.status >= 500;
          pending.current = retryable ? command : null;
          setCanRetry(retryable);
          setError(failure);
        }
      }
      if (command.epoch !== selectionEpoch.current) return false;
      busy.current = false;
      if (selectedRef.current === command.gateId) setSubmitting(null);
      return false;
    }
    const kind = command.kind === 'start-review' ? (command.startsReworkReview ? 'rework' : 'approve')
      : command.kind === 'review-decision' ? 'decision' : command.kind;
    command.onSubmitted?.(kind, isGateCommandReceipt(receipt) ? receipt.command_id : undefined);
    if (selectedRef.current !== command.gateId || command.epoch !== selectionEpoch.current) return false;
    pending.current = null;
    setCanRetry(false);
    if (isGateCommandReceipt(receipt)) {
      acceptedCommandId.current = receipt.command_id;
      if (readTrusted.current) callbacks.current.onAcceptedCommand?.(receipt);
    }
    const next = await load();
    if (command.epoch !== selectionEpoch.current) return false;
    busy.current = false;
    setSubmitting(null);
    // Current GET is required: a historical acknowledgment can precede actual finalization.
    const directFinal = 'status' in receipt && (receipt.status === 'approved' || receipt.status === 'rework_requested');
    const unanimousFinal = command.kind === 'review-decision' && 'cycle' in receipt
      && receipt.cycle?.status === 'COMPLETED_UNANIMOUS' && receipt.cycle.id === next?.cycle?.id;
    if (next && (next.phase === 'APPROVED' || next.phase === 'REWORK_REQUESTED')
        && (directFinal || unanimousFinal) && !resolved.current) {
      resolved.current = true;
      await callbacks.current.onResolved?.();
    }
    return true;
  }, [handleConflict, load]);

  const currentState = stateContextRef.current === context ? state : null;
  useEffect(() => {
    // A worker admission receipt is not a decision. A tracked command can finish after the POST's
    // immediate review GET; navigate only when this view submitted it and the review confirms closure.
    if (!active || !enabled || !appliedCommandId || acceptedCommandId.current !== appliedCommandId
      || resolved.current || error || loading || !currentState || currentState.gate_id !== gateId
      || (currentState.phase !== 'APPROVED' && currentState.phase !== 'REWORK_REQUESTED')) return;
    resolved.current = true;
    void callbacks.current.onResolved?.();
  }, [active, enabled, appliedCommandId, currentState, error, loading, gateId]);
  const canSend = !queued && currentState?.gate_id === gateId && !error && !loading && !isReviewClosed(state?.phase) && !conflict && !canRetry && !submitting;
  const approve = async (comment: string) => {
    if (!gateId || !state?.permissions.can_approve || !canSend) return false;
    const body = { expectedGateVersion: state.gate_version, comment, reviewedArtifactVersionIds: [] };
    const key = idempotencyHeader();
    return execute({ gateId, epoch: selectionEpoch.current, kind: 'approve', onSubmitted, send: () => approveGate(gateId, body, key) });
  };
  const rework = async (params: Omit<ReworkRequest, 'expectedGateVersion'>) => {
    if (!gateId || !state?.permissions.can_rework || !canSend) return false;
    const body = { ...params, reviewedArtifactVersionIds: [...(params.reviewedArtifactVersionIds ?? [])],
      selectedMessageIds: params.selectedMessageIds?.slice(), selectedReviewSlotIds: params.selectedReviewSlotIds?.slice(),
      expectedGateVersion: state.gate_version };
    const key = idempotencyHeader();
    return execute({ gateId, epoch: selectionEpoch.current, kind: 'rework', onSubmitted, send: () => reworkGate(gateId, body, key) });
  };
  const start = async (initialVerdict: ReviewVerdict, comment: string, rework?: StartGateReviewRequest['rework']) => {
    if (!gateId || !state?.permissions.can_start_review || state.cycle || !canSend) return false;
    const body: StartGateReviewRequest = { expected_gate_version: state.gate_version,
      initial_verdict: initialVerdict, comment, client_request_id: idempotencyHeader(),
      ...(rework ? { rework: { ...rework, reviewed_artifact_version_ids: [...(rework.reviewed_artifact_version_ids ?? [])],
        selected_message_ids: rework.selected_message_ids?.slice(), selected_review_slot_ids: rework.selected_review_slot_ids?.slice() } } : {}) };
    return execute({ gateId, epoch: selectionEpoch.current, kind: 'start-review', onSubmitted,
      startsReworkReview: initialVerdict === 'REWORK', send: () => startGateReview(gateId, body) });
  };
  const decide = async (verdict: ReviewVerdict, comment: string) => {
    if (!gateId || !state?.cycle || !state.permissions.can_review_decide || !state.permissions.reviewer_role || !canSend) return false;
    const body = { expected_cycle_version: state.cycle.version, reviewer_role: state.permissions.reviewer_role,
      verdict, comment, client_request_id: idempotencyHeader() };
    return execute({ gateId, epoch: selectionEpoch.current, kind: 'review-decision', onSubmitted, send: () => submitGateReviewDecision(gateId, body) });
  };
  const retry = async () => !queued && pending.current ? execute(pending.current) : false;
  return { state: currentState, permissions: !error && !loading ? currentState?.permissions ?? null : null, loading, error, conflict, reworkConflict, canRetry: !queued && canRetry,
    submitting, canSend, refresh, handleConflict, approve, rework, start, decide, retry };
}
export type UseGateReviewResult = ReturnType<typeof useGateReview>;
