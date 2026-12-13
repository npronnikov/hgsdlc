import { useState } from 'react';
import { useTranslation } from 'react-i18next';
import { ApiRequestError, message } from '@shared/index';
import { confirmWorkerRecovery } from '../api';
import type { ServerStateWorker } from '../model';

export function useWorkerRecovery(refreshDirectory: () => void) {
  const { t } = useTranslation();
  const [sending, setSending] = useState(false);

  async function confirm(worker: ServerStateWorker, predecessorId: string, comment: string) {
    setSending(true);
    try {
      await confirmWorkerRecovery(worker.worker_id, worker.incarnation_id, predecessorId, comment.trim());
      message.success(t('settingsPage.serverState.workerRecovery.saved'));
      return true;
    } catch (error) {
      if (error instanceof ApiRequestError && error.status === 409) {
        message.warning(t('settingsPage.serverState.workerRecovery.stale'));
        return true;
      }
      message.errorFrom(error as Error, t('settingsPage.serverState.workerRecovery.failed'));
      return false;
    } finally {
      refreshDirectory();
      setSending(false);
    }
  }

  return { confirm, sending };
}
