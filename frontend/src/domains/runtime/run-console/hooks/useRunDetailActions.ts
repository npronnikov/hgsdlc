import { usePermissionModal } from '@shared/rbac/PermissionModal';
import { createElement, useEffect, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { ApiRequestError, idempotencyHeader, message } from '@shared/index';
import type { FailureSnapshotResult } from '@domains/runtime/lib';
import {
  cancelRun, createFailureSnapshot, fetchFailureSnapshotByRequest, fetchLatestFailureSnapshot,
  recoverRun, retryFailureSnapshotPush, retryPublish, retryRun,
} from '../api';

/**
 * useRunDetailActions — POST-мутации run-уровня (RunDetailView):
 * cancel / retryPublish / recover / retryNode. Возвращают либо прямое действие,
 * либо функцию, открывающую Modal.confirm (как в v1).
 *
 * Машиная граница ui→api.
 */

export interface UseRunDetailActionsArgs {
  runId: string;
  onAfterMutation: () => Promise<void> | void;
}

export interface UseRunDetailActionsResult {
  recovering: boolean;
  failureSnapshotResult: FailureSnapshotResult | null;
  failureSnapshotBusy: boolean;
  failureSnapshotCanResend: boolean;
  failureSnapshotCanRetryPush: boolean;
  cancelRunAction: () => Promise<void>;
  retryPublishAction: () => Promise<void>;
  saveFailureSnapshotAction: (repositories: Array<{ alias?: string }>) => void;
  resendFailureSnapshotAction: () => Promise<void>;
  retryFailureSnapshotPushAction: () => Promise<void>;
  recoverRunAction: () => Promise<void>;
  retryNodeAction: () => void;
}

export function useRunDetailActions({
  runId,
  onAfterMutation,
}: UseRunDetailActionsArgs): UseRunDetailActionsResult {
  const modal = usePermissionModal();
  const { t } = useTranslation();
  const [recoveringOwner, setRecoveringOwner] = useState<string | null>(null);
  const [failureSnapshotState, setFailureSnapshotState] = useState<{
    owner: string; result: FailureSnapshotResult | null; canResend: boolean;
  } | null>(null);
  const [snapshotBusyOwner, setSnapshotBusyOwner] = useState<string | null>(null);
  const snapshotBusyRef = useRef<string | null>(null);
  const snapshotRequestKeyRef = useRef<{ owner: string; key: string } | null>(null);
  const snapshotConfirmationOpenRef = useRef(false);
  const actionOwnerRef = useRef(runId);
  const actionRequestRef = useRef(0);
  const mountedRef = useRef(true);
  const retryConfirmationRef = useRef<{ destroy?: () => void } | null>(null);
  actionOwnerRef.current = runId;

  useEffect(() => {
    mountedRef.current = true;
    return () => {
      mountedRef.current = false;
      actionRequestRef.current += 1;
      retryConfirmationRef.current?.destroy?.();
      retryConfirmationRef.current = null;
      snapshotConfirmationOpenRef.current = false;
      snapshotBusyRef.current = null;
    };
  }, []);

  useEffect(() => {
    actionRequestRef.current += 1;
    setRecoveringOwner(null);
    retryConfirmationRef.current?.destroy?.();
    retryConfirmationRef.current = null;
    snapshotConfirmationOpenRef.current = false;
    snapshotBusyRef.current = null;
    snapshotRequestKeyRef.current = null;
    setSnapshotBusyOwner(null);
    setFailureSnapshotState(null);
  }, [runId]);

  useEffect(() => {
    let current = true;
    const requestAtLoad = actionRequestRef.current;
    void fetchLatestFailureSnapshot(runId).then((result) => {
      if (current && mountedRef.current && actionOwnerRef.current === runId
          && actionRequestRef.current === requestAtLoad && result
          && Array.isArray(result.repositories)) {
        setFailureSnapshotState({ owner: runId, result, canResend: false });
      }
    }).catch(() => { /* A missing history should not block the run detail. */ });
    return () => { current = false; };
  }, [runId]);

  const startAction = (): { owns: () => boolean; owner: string } | null => {
    if (!mountedRef.current || actionOwnerRef.current !== runId) {
      return null;
    }
    const requestId = ++actionRequestRef.current;
    const owner = runId;
    snapshotConfirmationOpenRef.current = false;
    setRecoveringOwner(null);
    return {
      owner,
      owns: () => (
        mountedRef.current
        && actionOwnerRef.current === owner
        && actionRequestRef.current === requestId
      ),
    };
  };

  const cancelRunAction = async (): Promise<void> => {
    const action = startAction();
    if (!action) return;
    try {
      await cancelRun(action.owner);
      if (!action.owns()) return;
      await onAfterMutation();
    } catch (err) {
      if (!action.owns()) return;
      message.errorFrom(err, t('runConsole.cancelRunFailed'));
    }
  };

  const retryPublishAction = async (): Promise<void> => {
    const action = startAction();
    if (!action) return;
    try {
      await retryPublish(action.owner);
      if (!action.owns()) return;
      await onAfterMutation();
      if (!action.owns()) return;
      message.success(t('runConsole.publishRetryRequested'));
    } catch (err) {
      if (!action.owns()) return;
      message.errorFrom(err, t('runConsole.retryPublishFailed'));
    }
  };

  const showSnapshotResult = async (
    action: { owns: () => boolean; owner: string }, result: FailureSnapshotResult,
  ): Promise<void> => {
    if (!action.owns()) return;
    snapshotRequestKeyRef.current = null;
    setFailureSnapshotState({ owner: action.owner, result, canResend: false });
    await onAfterMutation();
    if (action.owns() && result.status === 'succeeded') {
      message.success(t('runConsole.failureSnapshotSaved'));
    }
  };

  const pollSnapshotByRequest = async (
    action: { owns: () => boolean; owner: string }, key: string,
  ): Promise<FailureSnapshotResult | null> => {
    for (let attempt = 0; attempt < 5 && action.owns(); attempt += 1) {
      try {
        const result = await fetchFailureSnapshotByRequest(action.owner, key);
        if (result && result.status !== 'pending') return result;
      } catch {
        // Keep the original request key and offer a manual resend after the probe.
        return null;
      }
      if (attempt < 4) await new Promise((resolve) => { setTimeout(resolve, 300); });
    }
    return null;
  };

  const sendSnapshot = async (
    action: { owns: () => boolean; owner: string }, key: string,
  ): Promise<void> => {
    if (!action.owns() || snapshotBusyRef.current === action.owner) return;
    snapshotBusyRef.current = action.owner;
    setSnapshotBusyOwner(action.owner);
    setFailureSnapshotState((previous) => previous?.owner === action.owner
      ? { ...previous, canResend: false } : previous);
    try {
      const result = await createFailureSnapshot(action.owner, key);
      if (!action.owns()) return;
      if (result.status === 'pending') {
        const recovered = await pollSnapshotByRequest(action, key);
        if (recovered) await showSnapshotResult(action, recovered);
        else if (action.owns()) setFailureSnapshotState({ owner: action.owner, result, canResend: true });
      } else {
        await showSnapshotResult(action, result);
      }
    } catch (err) {
      if (!action.owns()) return;
      if (err instanceof ApiRequestError && err.status === 409) {
        snapshotRequestKeyRef.current = null;
        await onAfterMutation();
        if (action.owns()) message.errorFrom(err, t('runConsole.failureSnapshotFailed'));
        return;
      }
      const recovered = await pollSnapshotByRequest(action, key);
      if (recovered) {
        await showSnapshotResult(action, recovered);
      } else if (action.owns()) {
        setFailureSnapshotState((previous) => ({
          owner: action.owner,
          result: previous?.owner === action.owner ? previous.result : null,
          canResend: true,
        }));
        message.errorFrom(err, t('runConsole.failureSnapshotUnverified'));
      }
    } finally {
      if (snapshotBusyRef.current === action.owner) snapshotBusyRef.current = null;
      if (action.owns()) setSnapshotBusyOwner(null);
    }
  };

  const saveFailureSnapshotAction = (repositories: Array<{ alias?: string }>): void => {
    if (snapshotConfirmationOpenRef.current || snapshotBusyRef.current === runId) return;
    const action = startAction();
    if (!action) return;
    const branch = `failure/${action.owner}`;
    const repositoryRows = repositories.map((repository) => createElement('li',
      { key: repository.alias ?? '' }, `${repository.alias ?? '?'} → ${branch}`));
    snapshotConfirmationOpenRef.current = true;
    retryConfirmationRef.current?.destroy?.();
    retryConfirmationRef.current = modal.confirm({
      title: t('runConsole.failureSnapshotTitle'),
      content: createElement('div', null,
        createElement('p', null, t('runConsole.failureSnapshotContent')),
        createElement('ul', null, repositoryRows)),
      okText: t('runConsole.failureSnapshotConfirm'),
      cancelText: t('common.cancel'),
      onCancel: () => { snapshotConfirmationOpenRef.current = false; },
      onOk: async (): Promise<void> => {
        snapshotConfirmationOpenRef.current = false;
        if (!action.owns()) return;
        const previous = snapshotRequestKeyRef.current;
        const key = previous?.owner === action.owner ? previous.key : idempotencyHeader();
        snapshotRequestKeyRef.current = { owner: action.owner, key };
        await sendSnapshot(action, key);
      },
    });
  };

  const resendFailureSnapshotAction = async (): Promise<void> => {
    const previous = snapshotRequestKeyRef.current;
    if (!previous || previous.owner !== runId) return;
    const action = startAction();
    if (action) await sendSnapshot(action, previous.key);
  };

  const retryFailureSnapshotPushAction = async (): Promise<void> => {
    const current = failureSnapshotState;
    if (!current || current.owner !== runId || !current.result || snapshotBusyRef.current === runId) return;
    const action = startAction();
    if (!action) return;
    snapshotBusyRef.current = action.owner;
    setSnapshotBusyOwner(action.owner);
    try {
      const result = await retryFailureSnapshotPush(action.owner, current.result.operation_id);
      if (action.owns()) await showSnapshotResult(action, result);
    } catch (err) {
      if (action.owns()) message.errorFrom(err, t('runConsole.failureSnapshotPushFailed'));
    } finally {
      if (snapshotBusyRef.current === action.owner) snapshotBusyRef.current = null;
      if (action.owns()) setSnapshotBusyOwner(null);
    }
  };

  const recoverRunAction = async (): Promise<void> => {
    const action = startAction();
    if (!action) return;
    try {
      setRecoveringOwner(action.owner);
      await recoverRun(action.owner);
      if (!action.owns()) return;
      await onAfterMutation();
      if (!action.owns()) return;
      message.success(t('runConsole.runRecoveryRequested'));
    } catch (err) {
      if (!action.owns()) return;
      message.errorFrom(err, t('runConsole.recoverRunFailed'));
      // 409 «воркспейс очищен» приходит после зачистки при открытой странице —
      // рефетчим ран, чтобы бейдж и заблокированная кнопка появились сразу
      await onAfterMutation();
    } finally {
      if (action.owns()) {
        setRecoveringOwner(null);
      }
    }
  };

  const retryNodeAction = (): void => {
    const action = startAction();
    if (!action) return;
    retryConfirmationRef.current?.destroy?.();
    retryConfirmationRef.current = modal.confirm({
      title: t('runConsole.retryNodeTitle'),
      content: t('runConsole.retryNodeContent'),
      okText: t('common.retry'),
      cancelText: t('common.cancel'),
      onOk: async (): Promise<void> => {
        if (!action.owns()) return;
        try {
          await retryRun(action.owner);
          if (!action.owns()) return;
          await onAfterMutation();
          if (!action.owns()) return;
          message.success(t('runConsole.retryRequested'));
        } catch (err) {
          if (!action.owns()) return;
          message.errorFrom(err, t('runConsole.retryFailed'));
          // 409 «воркспейс очищен» приходит после зачистки при открытой странице —
          // рефетчим ран, чтобы бейдж и заблокированная кнопка появились сразу
          await onAfterMutation();
        }
      },
    });
  };

  return {
    recovering: recoveringOwner === runId,
    failureSnapshotResult: failureSnapshotState?.owner === runId ? failureSnapshotState.result : null,
    failureSnapshotBusy: snapshotBusyOwner === runId,
    failureSnapshotCanResend: failureSnapshotState?.owner === runId && failureSnapshotState.canResend,
    failureSnapshotCanRetryPush: failureSnapshotState?.owner === runId
      && failureSnapshotState.result?.repositories?.some((repository) =>
        repository.snapshot_sha && repository.push_status !== 'pushed'
        && !['LOCAL_SNAPSHOT_MISSING', 'LOCAL_SNAPSHOT_EXPIRED', 'LOCAL_SNAPSHOT_DISCARDED_LOW_SPACE']
          .includes(repository.error_code ?? '')) === true,
    cancelRunAction,
    retryPublishAction,
    saveFailureSnapshotAction,
    resendFailureSnapshotAction,
    retryFailureSnapshotPushAction,
    recoverRunAction,
    retryNodeAction,
  };
}
