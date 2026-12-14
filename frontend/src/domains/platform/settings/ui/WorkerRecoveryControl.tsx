import { Alert, Button, Form, Input, Modal, Select, Typography } from 'antd';
import { useState } from 'react';
import { useTranslation } from 'react-i18next';
import { useWorkerRecovery } from '../hooks/useWorkerRecovery';
import type { ServerStateWorker, WorkerRecoveryConfirmation } from '../model';

const recoveryKey = 'settingsPage.serverState.workerRecovery';

export function WorkerRecoveryHistory({ decisions }: { decisions: WorkerRecoveryConfirmation[] }): JSX.Element {
  const { t, i18n } = useTranslation();
  if (decisions.length === 0) {
    return <Typography.Text type="secondary">{t(`${recoveryKey}.emptyHistory`)}</Typography.Text>;
  }

  return (
    <ul className="worker-recovery-history">
      {decisions.map((decision) => (
        <li key={decision.predecessor_incarnation_id}>
          <div className="worker-recovery-heading">
            <h3>{t(`${recoveryKey}.historyEntry`)}</h3>
            <time dateTime={decision.confirmed_at} title={t(`${recoveryKey}.confirmedAt`)}>
              {new Date(decision.confirmed_at).toLocaleString(i18n.resolvedLanguage)}
            </time>
          </div>
          <dl>
            <div>
              <dt>{t(`${recoveryKey}.confirmedBy`)}</dt>
              <dd>{decision.actor_name}</dd>
            </div>
            <div>
              <dt>{t(`${recoveryKey}.predecessor`)}</dt>
              <dd><code>{decision.predecessor_incarnation_id}</code></dd>
            </div>
            <div>
              <dt>{t(`${recoveryKey}.comment`)}</dt>
              <dd className="worker-recovery-comment">{decision.comment}</dd>
            </div>
          </dl>
        </li>
      ))}
    </ul>
  );
}

export function WorkerRecoveryControl({ worker, refreshDirectory }: {
  worker: ServerStateWorker;
  refreshDirectory: () => void;
}): JSX.Element {
  const { t } = useTranslation();
  const key = recoveryKey;
  const [target, setTarget] = useState<ServerStateWorker>();
  const [predecessorId, setPredecessorId] = useState('');
  const [comment, setComment] = useState('');
  const { confirm, sending } = useWorkerRecovery(refreshDirectory);
  const problem = worker.recovery_problem;
  const choices = problem?.confirmable_predecessors ?? [];
  const commentLength = [...comment.trim()].length;

  function open(): void {
    setTarget(worker);
    setPredecessorId(choices[0] ?? '');
    setComment('');
  }

  async function submit(): Promise<void> {
    if (target && predecessorId && commentLength > 0 && commentLength <= 1000
        && await confirm(target, predecessorId, comment)) {
      setTarget(undefined);
    }
  }

  return (
    <>
      {problem && (
        <Alert
          className="worker-details-alert"
          type="warning"
          showIcon
          message={t(`${key}.${problem.code}`)}
          description={choices.length > 0 ? (
            <Button className="worker-recovery-action" size="small" onClick={open}>
              {t(`${key}.action`)}
            </Button>
          ) : undefined}
        />
      )}
      <Modal title={t(`${key}.action`)} open={target != null} okText={t(`${key}.confirm`)}
        confirmLoading={sending} closable={!sending} maskClosable={!sending}
        cancelButtonProps={{ disabled: sending }} okButtonProps={{ disabled: commentLength === 0 || commentLength > 1000 }}
        onCancel={() => setTarget(undefined)} onOk={() => void submit()}>
        {target && (
          <Form layout="vertical" requiredMark={false}>
            <Form.Item label={t(`${key}.workerAndVolume`)}>
              <Typography.Text>{target.worker_id} · {target.recovery_problem?.volume_id}</Typography.Text>
            </Form.Item>
            <Form.Item label={t(`${key}.predecessor`)} htmlFor="worker-recovery-predecessor">
              <Select id="worker-recovery-predecessor" value={predecessorId} onChange={setPredecessorId}
                disabled={sending} options={target.recovery_problem?.confirmable_predecessors?.map((id) => (
                  { value: id, label: id }
                ))} />
            </Form.Item>
            <Form.Item label={t(`${key}.comment`)} htmlFor="worker-recovery-comment">
              <Input.TextArea id="worker-recovery-comment" rows={3} value={comment} disabled={sending}
                onChange={(event) => setComment(event.target.value)} placeholder={t(`${key}.instruction`)} />
            </Form.Item>
          </Form>
        )}
      </Modal>
    </>
  );
}
