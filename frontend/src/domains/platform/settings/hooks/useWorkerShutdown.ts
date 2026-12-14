import { useState } from 'react';
import { useTranslation } from 'react-i18next';
import { ApiRequestError, message } from '@shared/index';
import { shutdownWorker } from '../api';
import type { ServerStateWorker } from '../model';

type WorkerIdentity = Pick<ServerStateWorker, 'worker_id' | 'incarnation_id'>;

export function useWorkerShutdown(refreshDirectory: () => void) {
  const { t } = useTranslation();
  const [sending, setSending] = useState(false);
  const [accepted, setAccepted] = useState<WorkerIdentity>();

  async function stop(worker: WorkerIdentity): Promise<'accepted' | 'stale' | 'failed'> {
    setSending(true);
    try {
      await shutdownWorker(worker.worker_id, worker.incarnation_id);
      setAccepted(worker);
      return 'accepted';
    } catch (error) {
      message.errorFrom(error as Error, t('settingsPage.serverState.workerShutdownFailed'));
      return error instanceof ApiRequestError && error.status === 409 ? 'stale' : 'failed';
    } finally {
      refreshDirectory();
      setSending(false);
    }
  }

  return { stop, sending, accepted };
}
