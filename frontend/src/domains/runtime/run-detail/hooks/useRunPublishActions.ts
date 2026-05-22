/**
 * useRunPublishActions — POST-мутации retry-publish и recover-run.
 * Машиная граница: вызывает api/retryPublish и api/recoverRun, не делает apiRequest.
 *
 * Перенос из frontend/src/components/run/NodeDetailPanel.jsx (useCallback retryPublish
 * и recoverRun).
 */

import { useCallback, useState } from 'react';
import { useTranslation } from 'react-i18next';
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
  const { t } = useTranslation();

  const handleRetryPublish = useCallback(async (): Promise<void> => {
    if (!runId) {
      return;
    }
    setRetryPublishLoading(true);
    try {
      await retryPublish(runId);
      message.success(t('runInfo.publishRetryRequested'));
      if (onRunUpdated) {
        await onRunUpdated();
      }
    } catch (err) {
      message.errorFrom(err, t('runInfo.failedToRetryPublish'));
    } finally {
      setRetryPublishLoading(false);
    }
  }, [onRunUpdated, runId, t]);

  const handleRecoverRun = useCallback(async (): Promise<void> => {
    if (!runId) {
      return;
    }
    setRecoverRunLoading(true);
    try {
      await recoverRun(runId);
      message.success(t('runInfo.runRecoveryRequested'));
      if (onRunUpdated) {
        await onRunUpdated();
      }
    } catch (err) {
      message.errorFrom(err, t('runInfo.failedToRecoverRun'));
    } finally {
      setRecoverRunLoading(false);
    }
  }, [onRunUpdated, runId, t]);

  return {
    retryPublishLoading,
    recoverRunLoading,
    retryPublish: handleRetryPublish,
    recoverRun: handleRecoverRun,
  };
}
