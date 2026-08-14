import { useState } from 'react';
import { useTranslation } from 'react-i18next';
import { Modal } from 'antd';
import { message } from '@shared/index';
import { cancelRun, recoverRun, retryPublish, retryRun } from '../api';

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
  recoverRunAction: () => Promise<void>;
  retryNodeAction: () => void;
}

export function useRunDetailActions({
  runId,
  onAfterMutation,
}: UseRunDetailActionsArgs): UseRunDetailActionsResult {
  const { t } = useTranslation();
  const [recovering, setRecovering] = useState(false);

  const cancelRunAction = async (): Promise<void> => {
    try {
      await cancelRun(runId);
      await onAfterMutation();
    } catch (err) {
      message.errorFrom(err, t('runConsole.cancelRunFailed'));
    }
  };

  const retryPublishAction = async (): Promise<void> => {
    try {
      await retryPublish(runId);
      message.success(t('runConsole.publishRetryRequested'));
      await onAfterMutation();
    } catch (err) {
      message.errorFrom(err, t('runConsole.retryPublishFailed'));
    }
  };

  const recoverRunAction = async (): Promise<void> => {
    try {
      setRecovering(true);
      await recoverRun(runId);
      message.success(t('runConsole.runRecoveryRequested'));
      await onAfterMutation();
    } catch (err) {
      message.errorFrom(err, t('runConsole.recoverRunFailed'));
    } finally {
      setRecovering(false);
    }
  };

  const retryNodeAction = (): void => {
    Modal.confirm({
      title: t('runConsole.retryNodeTitle'),
      content: t('runConsole.retryNodeContent'),
      okText: t('common.retry'),
      cancelText: t('common.cancel'),
      onOk: async (): Promise<void> => {
        try {
          await retryRun(runId);
          message.success(t('runConsole.retryRequested'));
          await onAfterMutation();
        } catch (err) {
          message.errorFrom(err, t('runConsole.retryFailed'));
        }
      },
    });
  };

  return {
    recovering,
    cancelRunAction,
    retryPublishAction,
    recoverRunAction,
    retryNodeAction,
  };
}
