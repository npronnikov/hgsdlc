import { Button, Modal } from 'antd';
import { useState } from 'react';
import { useTranslation } from 'react-i18next';
import { useWorkerShutdown } from '../hooks/useWorkerShutdown';
import type { ServerStateWorker } from '../model';

interface WorkerShutdownControlProps {
  worker: ServerStateWorker | undefined;
  refreshDirectory: () => void;
}

export function WorkerShutdownControl({ worker, refreshDirectory }: WorkerShutdownControlProps): JSX.Element {
  const { t } = useTranslation();
  const [target, setTarget] = useState<ServerStateWorker>();
  const { stop, sending, accepted } = useWorkerShutdown(refreshDirectory);
  const acceptedForWorker = accepted?.worker_id === worker?.worker_id
    && accepted?.incarnation_id === worker?.incarnation_id;
  const canStop = worker?.online && (worker.state === 'READY' || worker.state === 'DRAINING')
    && !worker.shutdown_state && !acceptedForWorker;

  async function confirm(): Promise<void> {
    if (target && await stop(target) !== 'failed') setTarget(undefined);
  }

  return <>
    {canStop && (
      <Button danger size="small" onClick={() => setTarget(worker)}>
        {t('settingsPage.serverState.workerStopButton')}
      </Button>
    )}
    <Modal
      title={t('settingsPage.serverState.workerStopButton')}
      open={target != null}
      okText={t('settingsPage.serverState.workerStopConfirm')}
      okButtonProps={{ danger: true }}
      confirmLoading={sending}
      closable={!sending}
      maskClosable={!sending}
      cancelButtonProps={{ disabled: sending }}
      onOk={() => void confirm()}
      onCancel={() => setTarget(undefined)}
    >
      {target && t('settingsPage.serverState.workerStopWarning', { workerId: target.worker_id })}
    </Modal>
  </>;
}
