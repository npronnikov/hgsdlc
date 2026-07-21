/**
 * useRunPublishActions — POST-мутации retry-publish и recover-run.
 * Машиная граница: вызывает api/retryPublish и api/recoverRun, не делает apiRequest.
 *
 * Перенос из frontend/src/components/run/NodeDetailPanel.jsx (useCallback retryPublish
 * и recoverRun).
 */

import { useCallback, useState } from 'react';
import { message } from '@shared/index';
import { recoverRun, retryPublish } from '../api';

export interface UseRunPublishActionsArgs {
  runId: string | null | undefined;
  onRunUpdated?: () => void | Promise<void>;
}

export interface UseRunPublishActionsResult {
  retryPublishLoading: boolean;
  recoverRunLoading: boolean;
  retryPublish: () => Promise<void>;
  recoverRun: () => Promise<void>;
}

export function useRunPublishActions({
  runId,
  onRunUpdated,
}: UseRunPublishActionsArgs): UseRunPublishActionsResult {
  const [retryPublishLoading, setRetryPublishLoading] = useState(false);
  const [recoverRunLoading, setRecoverRunLoading] = useState(false);

  const handleRetryPublish = useCallback(async (): Promise<void> => {
    if (!runId) {
      return;
    }
    setRetryPublishLoading(true);
    try {
      await retryPublish(runId);
      message.success('Publish retry requested');
      if (onRunUpdated) {
        await onRunUpdated();
      }
    } catch (err) {
      message.errorFrom(err, 'Failed to retry publish');
    } finally {
      setRetryPublishLoading(false);
    }
  }, [onRunUpdated, runId]);

  const handleRecoverRun = useCallback(async (): Promise<void> => {
    if (!runId) {
      return;
    }
    setRecoverRunLoading(true);
    try {
      await recoverRun(runId);
      message.success('Run recovery requested');
      if (onRunUpdated) {
        await onRunUpdated();
      }
    } catch (err) {
      message.errorFrom(err, 'Failed to recover run');
    } finally {
      setRecoverRunLoading(false);
    }
  }, [onRunUpdated, runId]);

  return {
    retryPublishLoading,
    recoverRunLoading,
    retryPublish: handleRetryPublish,
    recoverRun: handleRecoverRun,
  };
}
