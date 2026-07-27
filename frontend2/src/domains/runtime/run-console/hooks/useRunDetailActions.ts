import { useState } from 'react';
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
  const [recovering, setRecovering] = useState(false);

  const cancelRunAction = async (): Promise<void> => {
    try {
      await cancelRun(runId);
      await onAfterMutation();
    } catch (err) {
      message.errorFrom(err, 'Failed to cancel run');
    }
  };

  const retryPublishAction = async (): Promise<void> => {
    try {
      await retryPublish(runId);
      message.success('Publish retry requested');
      await onAfterMutation();
    } catch (err) {
      message.errorFrom(err, 'Failed to retry publish');
    }
  };

  const recoverRunAction = async (): Promise<void> => {
    try {
      setRecovering(true);
      await recoverRun(runId);
      message.success('Run recovery requested');
      await onAfterMutation();
    } catch (err) {
      message.errorFrom(err, 'Failed to recover run');
    } finally {
      setRecovering(false);
    }
  };

  const retryNodeAction = (): void => {
    Modal.confirm({
      title: 'Retry failed node from checkpoint?',
      content: 'Runtime will reset workspace to the node pre-attempt checkpoint and start a new attempt on the same failed node.',
      okText: 'Retry',
      cancelText: 'Cancel',
      onOk: async (): Promise<void> => {
        try {
          await retryRun(runId);
          message.success('Retry requested');
          await onAfterMutation();
        } catch (err) {
          message.errorFrom(err, 'Failed to retry');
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
