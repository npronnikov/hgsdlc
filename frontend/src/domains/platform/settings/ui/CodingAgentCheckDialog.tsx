import { CheckCircleOutlined, ExclamationCircleOutlined, LoadingOutlined } from '@ant-design/icons';
import { Button, Modal } from 'antd';
import { useTranslation } from 'react-i18next';
import type { AgentCheckResult } from '../hooks/useCodingAgentCheck';

interface CodingAgentCheckDialogProps extends AgentCheckResult {
  open: boolean;
  launchCommand: string;
  onClose: () => void;
}

export function CodingAgentCheckDialog({ open, busy, status, error, launchCommand, onClose }: CodingAgentCheckDialogProps): JSX.Element {
  const { t } = useTranslation();
  const stateText = status && t(`settingsPage.agentCheck.state.${status.state}`, { count: status.model_count });
  const message = error ? t('settingsPage.agentCheck.requestFailed') : stateText ?? t('settingsPage.agentCheck.requesting');
  const failure = status?.state === 'FAILED' && status.error_code
    ? t(`settingsPage.agentCheck.failure.${status.error_code}`, { defaultValue: status.error_code })
    : null;
  const workerId = status?.worker_id;
  const workerName = workerId === 'worker_solo' ? t('settingsPage.serverState.workerSolo') : workerId;
  const detail = error?.detail ?? failure;
  const succeeded = status?.state === 'SUCCEEDED';
  const StatusIcon = busy ? LoadingOutlined : succeeded ? CheckCircleOutlined : ExclamationCircleOutlined;

  return (
    <Modal
      title={t('settingsPage.agentCheck.title')}
      open={open}
      width={460}
      centered
      classNames={{ content: 'agent-check-dialog', body: 'agent-check-dialog-body' }}
      styles={{ footer: { textAlign: 'center' } }}
      onCancel={onClose}
      closable={false}
      maskClosable={false}
      footer={<Button type="primary" onClick={onClose}>{t('common.close')}</Button>}
    >
      <div className="agent-check-progress" role="status" data-testid="coding-agent-check-status">
        <div className="agent-check-progress-content">
          <StatusIcon
            aria-hidden
            className="agent-check-progress-icon"
            style={{ color: busy ? 'var(--status-running)' : succeeded ? 'var(--success)' : 'var(--danger)' }}
          />
          <strong>{message}</strong>
          {detail && <span>{detail}</span>}
          {workerName && <span>{t('settingsPage.agentCheck.worker', { name: workerName })}</span>}
        </div>
      </div>
      <div className="agent-check-command">
        <div>{t('settingsPage.launchCommand')}</div>
        <pre data-testid="coding-agent-check-command"><code>{launchCommand}</code></pre>
      </div>
    </Modal>
  );
}
