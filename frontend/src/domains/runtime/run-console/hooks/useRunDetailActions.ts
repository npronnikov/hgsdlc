import { usePermissionModal } from '@shared/rbac/PermissionModal';
import { useEffect, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { message } from '@shared/index';
import { cancelRun, forcePublish, recoverRun, retryPublish, retryRun } from '../api';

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
  cancelRunAction: () => Promise<void>;
  retryPublishAction: () => Promise<void>;
  forcePublishAction: () => void;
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
    };
  }, []);

  useEffect(() => {
    actionRequestRef.current += 1;
    setRecoveringOwner(null);
    retryConfirmationRef.current?.destroy?.();
    retryConfirmationRef.current = null;
  }, [runId]);

  const startAction = (): { owns: () => boolean; owner: string } | null => {
    if (!mountedRef.current || actionOwnerRef.current !== runId) {
      return null;
    }
    const requestId = ++actionRequestRef.current;
    const owner = runId;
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

  const forcePublishAction = (): void => {
    const action = startAction();
    if (!action) return;
    retryConfirmationRef.current?.destroy?.();
    retryConfirmationRef.current = modal.confirm({
      title: t('runConsole.forcePublishTitle'),
      content: t('runConsole.forcePublishContent'),
      okText: t('runConsole.forcePublish'),
      cancelText: t('common.cancel'),
      onOk: async (): Promise<void> => {
        if (!action.owns()) return;
        try {
          await forcePublish(action.owner);
          if (!action.owns()) return;
          await onAfterMutation();
          if (!action.owns()) return;
          message.success(t('runConsole.forcePublishRequested'));
        } catch (err) {
          if (!action.owns()) return;
          message.errorFrom(err, t('runConsole.forcePublishFailed'));
          // 409 «воркспейс очищен» приходит после зачистки при открытой странице —
          // рефетчим ран, чтобы бейдж и заблокированная кнопка появились сразу
          await onAfterMutation();
        }
      },
    });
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
    cancelRunAction,
    retryPublishAction,
    forcePublishAction,
    recoverRunAction,
    retryNodeAction,
  };
}
