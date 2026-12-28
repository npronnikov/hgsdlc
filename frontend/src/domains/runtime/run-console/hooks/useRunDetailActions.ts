import { usePermissionModal } from '@shared/rbac/PermissionModal';
import { createElement, useEffect, useLayoutEffect, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { ApiRequestError, idempotencyHeader, message } from '@shared/index';
import { FailureSnapshotForm } from '../ui/FailureSnapshotForm';
import type { CaptureFailureSnapshotResponse } from '@domains/runtime/lib';
import {
  cancelRun, createFailureSnapshot, recoverRun, retryPublish, retryRun,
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
  enabled?: boolean;
  confirmationScope?: string;
  snapshotAvailable?: boolean;
  retryScope?: string;
  onAfterMutation: () => Promise<void> | void;
}

export interface UseRunDetailActionsResult {
  recovering: boolean;
  failureSnapshotBusy: boolean;
  cancelRunAction: () => Promise<void>;
  retryPublishAction: () => Promise<void>;
  saveFailureSnapshotAction: (repositories: Array<{ alias?: string }>) => void;
  recoverRunAction: () => Promise<void>;
  retryNodeAction: () => void;
}

export function useRunDetailActions({
  runId,
  enabled = true,
  confirmationScope,
  snapshotAvailable = true,
  retryScope,
  onAfterMutation,
}: UseRunDetailActionsArgs): UseRunDetailActionsResult {
  const modal = usePermissionModal();
  const { t } = useTranslation();
  const [recoveringOwner, setRecoveringOwner] = useState<string | null>(null);
  const [snapshotBusyOwner, setSnapshotBusyOwner] = useState<string | null>(null);
  const snapshotKey = useRef<{ branch?: string; key: string }>();
  const snapshotBusyRef = useRef<string | null>(null);
  const snapshotConfirmationOpenRef = useRef(false);
  const actionOwnerRef = useRef<string | null>(null);
  const actionRequestRef = useRef(0);
  const mountedRef = useRef(true);
  const confirmationRef = useRef<{ destroy?: () => void } | null>(null);
  actionOwnerRef.current = enabled ? runId : null;

  useEffect(() => {
    mountedRef.current = true;
    return () => {
      mountedRef.current = false;
      actionRequestRef.current += 1;
      confirmationRef.current?.destroy?.();
      confirmationRef.current = null;
      snapshotConfirmationOpenRef.current = false;
      snapshotBusyRef.current = null;
    };
  }, []);

  useEffect(() => {
    actionRequestRef.current += 1;
    setRecoveringOwner(null);
    snapshotBusyRef.current = null;
    setSnapshotBusyOwner(null);
  }, [runId, enabled]);

  useLayoutEffect(() => {
    snapshotKey.current = undefined;
  }, [confirmationScope, runId, enabled]);

  // A transient worker outage invalidates the dialog, not the unresolved snapshot request.
  useLayoutEffect(() => {
    confirmationRef.current?.destroy?.();
    confirmationRef.current = null;
    snapshotConfirmationOpenRef.current = false;
  }, [confirmationScope, runId, enabled, snapshotAvailable]);

  useLayoutEffect(() => {
    if (snapshotConfirmationOpenRef.current) return;
    confirmationRef.current?.destroy?.();
    confirmationRef.current = null;
  }, [retryScope]);

  const startAction = (): { owns: () => boolean; owner: string } | null => {
    if (!enabled || !mountedRef.current || actionOwnerRef.current !== runId) {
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

  const showSnapshotResult = (result: CaptureFailureSnapshotResponse): void => {
    if (result.outcome === 'already_pushed') {
      message.success(t('runConsole.failureSnapshotAlreadyPushed'));
    } else if (result.outcome === 'nothing_to_save') {
      message.info(t('runConsole.failureSnapshotNothingToSave'));
    } else if (result.outcome === 'processed'
        && result.snapshot?.repositories.some((repository) => repository.push_status === 'unverified')) {
      message.warning(t('runConsole.failureSnapshotUnverified'));
    } else if (result.outcome === 'processed' && result.snapshot?.status === 'succeeded') {
      message.success(t('runConsole.failureSnapshotSaved'));
    } else if (result.outcome === 'processed' && result.snapshot?.status === 'partial') {
      message.warning(t('runConsole.failureSnapshotPartial'));
    } else if (result.outcome === 'processed' && result.snapshot?.status === 'failed') {
      message.error(t('runConsole.failureSnapshotFailed'));
    } else {
      message.warning(t('runConsole.failureSnapshotUnverified'));
    }
  };

  const sendSnapshot = async (
    action: { owns: () => boolean; owner: string },
    branch?: string,
  ): Promise<void> => {
    if (!action.owns() || snapshotBusyRef.current === action.owner) return;
    snapshotBusyRef.current = action.owner;
    setSnapshotBusyOwner(action.owner);
    try {
      if (!snapshotKey.current || snapshotKey.current.branch !== branch) {
        snapshotKey.current = { branch, key: idempotencyHeader() };
      }
      const result = await createFailureSnapshot(action.owner, snapshotKey.current.key, branch);
      if (!action.owns()) return;
      snapshotKey.current = undefined;
      showSnapshotResult(result);
      try { await onAfterMutation(); } catch { /* The command result is already shown. */ }
    } catch (err) {
      if (!action.owns()) return;
      if (err instanceof ApiRequestError && err.status >= 400 && err.status < 500 && err.status !== 408) {
        snapshotKey.current = undefined;
        message.errorFrom(err, t('runConsole.failureSnapshotFailed'));
      } else {
        message.warning(t('runConsole.failureSnapshotUnverified'));
      }
      try { await onAfterMutation(); } catch { /* Reload is optional after the toast. */ }
    } finally {
      if (snapshotBusyRef.current === action.owner) snapshotBusyRef.current = null;
      if (action.owns()) setSnapshotBusyOwner(null);
    }
  };

  const saveFailureSnapshotAction = (repositories: Array<{ alias?: string }>): void => {
    if (!snapshotAvailable || snapshotConfirmationOpenRef.current || snapshotBusyRef.current === runId) return;
    const action = startAction();
    if (!action) return;
    let branch: string | undefined;
    const content = (disabled: boolean) => createElement(FailureSnapshotForm, {
      repositories, defaultBranch: `failure/${action.owner}`, disabled,
      onChange: value => { branch = value; },
    });
    let submitted = false;
    snapshotConfirmationOpenRef.current = true;
    confirmationRef.current?.destroy?.();
    const dialog = modal.confirm({
      width: 540,
      title: t('runConsole.failureSnapshotTitle'),
      content: content(false),
      okText: t('runConsole.failureSnapshotConfirm'),
      cancelText: t('common.cancel'),
      onCancel: () => { snapshotConfirmationOpenRef.current = false; },
      onOk: async (): Promise<void> => {
        if (submitted || confirmationRef.current !== dialog) return;
        submitted = true;
        snapshotConfirmationOpenRef.current = false;
        if (!action.owns()) return;
        dialog.update({ content: content(true) });
        await sendSnapshot(action, branch);
      },
    });
    confirmationRef.current = dialog;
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
    confirmationRef.current?.destroy?.();
    const dialog = modal.confirm({
      title: t('runConsole.retryNodeTitle'),
      content: t('runConsole.retryNodeContent'),
      okText: t('common.retry'),
      cancelText: t('common.cancel'),
      onOk: async (): Promise<void> => {
        if (!action.owns() || confirmationRef.current !== dialog) return;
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
    confirmationRef.current = dialog;
  };

  return {
    recovering: recoveringOwner === runId,
    failureSnapshotBusy: snapshotBusyOwner === runId,
    cancelRunAction,
    retryPublishAction,
    saveFailureSnapshotAction,
    recoverRunAction,
    retryNodeAction,
  };
}
