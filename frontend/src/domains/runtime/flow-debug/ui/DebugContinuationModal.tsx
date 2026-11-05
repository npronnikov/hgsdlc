import { useEffect, useState } from 'react';
import { Alert, Button, Modal, Radio, Space, Spin, Tag, Typography } from 'antd';
import { useTranslation } from 'react-i18next';
import type { DebugContinuationOperation, DebugContinuationOptions } from '../api/flowDebugApi';

const { Text } = Typography;

export interface DebugContinuationModalProps {
  open: boolean;
  nodeId: string | null;
  options: DebugContinuationOptions | null;
  operation: DebugContinuationOperation | null;
  active: boolean;
  dirty: boolean;
  loading: boolean;
  submitting: boolean;
  onClose: () => void;
  onStop: () => void;
  onChoose: (nodeExecutionId: string) => void;
  onRetry: () => void;
  onNewRun: () => void;
}

export function DebugContinuationModal(props: DebugContinuationModalProps): JSX.Element {
  const {
    open, nodeId, options, operation, active, dirty, loading, submitting,
    onClose, onStop, onChoose, onRetry, onNewRun,
  } = props;
  const { t } = useTranslation();
  const [selected, setSelected] = useState<string | null>(null);
  useEffect(() => { setSelected(null); }, [nodeId, open]);

  const pendingRestore = operation?.status === 'NEEDS_RESTORE'
    || operation?.status === 'RESTORING' || operation?.status === 'PREPARED';
  const pendingDispatch = operation?.status === 'NEEDS_DISPATCH';
  const pendingOperation = pendingRestore || pendingDispatch;
  const available = options?.attempts?.filter((attempt) => attempt.available) || [];
  const selectedAttempt = available.find((attempt) => attempt.node_execution_id === selected);
  const incompatible = options && !options.compatible;
  const formatReason = (reason: string | null | undefined): string => reason
    ? t(`flowDebug.continuationReasons.${reason}`, { defaultValue: t('flowDebug.continuationReasonGeneric') })
    : t('flowDebug.continuationReasonGeneric');
  const reasons = options?.changed_paths?.length
    ? `${formatReason(options.reason)} ${options.changed_paths.join(', ')}` : formatReason(options?.reason);

  return (
    <Modal
      open={open}
      title={nodeId ? t('flowDebug.continuationTitle', { nodeId }) : t('flowDebug.continuationGenericTitle')}
      onCancel={onClose}
      footer={(
        <Space>
          <Button onClick={onClose}>{t('flowDebug.continuationClose')}</Button>
          {pendingOperation && (
            <Button type="primary" loading={submitting} disabled={submitting} onClick={onRetry}>
              {t(pendingDispatch ? 'flowDebug.continuationRetryDispatch' : 'flowDebug.continuationRetryRestore')}
            </Button>
          )}
          {incompatible && <Button type="primary" onClick={onNewRun}>{t('flowDebug.continuationNewRun')}</Button>}
          {!pendingOperation && !incompatible && !active && (
            <Button
              type="primary"
              loading={submitting}
              disabled={!selectedAttempt || dirty || loading}
              onClick={() => { if (selectedAttempt) onChoose(selectedAttempt.node_execution_id); }}
            >
              {t('flowDebug.continuationContinue')}
            </Button>
          )}
        </Space>
      )}
      width={620}
      destroyOnHidden
    >
      <Space direction="vertical" style={{ width: '100%' }} size={12}>
        {pendingOperation ? (
          <Alert
            type={operation?.status === 'NEEDS_RESTORE' || pendingDispatch ? 'error' : 'info'}
            showIcon
            message={pendingDispatch ? t('flowDebug.continuationDispatchFailed')
              : operation?.status === 'NEEDS_RESTORE' ? t('flowDebug.continuationRestoreFailed') : t('flowDebug.continuationRestoreRunning')}
            description={pendingDispatch ? t('flowDebug.continuationDispatchRetryNotice')
              : `${operation?.error ? formatReason(operation.error) : ''} ${t('flowDebug.continuationRestoreRetryNotice')}`}
          />
        ) : incompatible ? (
          <Alert
            type="warning"
            showIcon
            message={t('flowDebug.continuationIncompatible')}
            description={reasons || t('flowDebug.continuationIncompatibleHint')}
          />
        ) : active ? (
          <Alert
            type="info"
            showIcon
            message={t('flowDebug.continuationStopFirst')}
            action={<Button size="small" danger onClick={onStop}>{t('flowDebug.continuationStopRun')}</Button>}
          />
        ) : (
          <>
            {loading && <Spin size="small" />}
            {dirty && <Alert type="warning" showIcon message={t('flowDebug.continuationSaveFirst')} />}
            <Text type="secondary">{t('flowDebug.continuationChooseHint')}</Text>
            <Radio.Group
              value={selected}
              onChange={(event) => setSelected(event.target.value as string)}
              style={{ width: '100%' }}
            >
              <Space direction="vertical" style={{ width: '100%' }}>
                {(options?.attempts || []).map((attempt) => (
                  <Radio
                    key={attempt.node_execution_id}
                    value={attempt.node_execution_id}
                    disabled={!attempt.available || dirty || submitting}
                    style={{ display: 'flex', alignItems: 'flex-start' }}
                  >
                    <Space size={8} wrap>
                      <Text strong>#{attempt.attempt_no}</Text>
                      <Tag>{attempt.status}</Tag>
                      <Text type="secondary">{attempt.started_at ? new Date(attempt.started_at).toLocaleString() : '—'}</Text>
                      <Text code>{attempt.pre_attempt_sha?.slice(0, 8) || '—'}</Text>
                      {!attempt.available && <Text type="secondary">{formatReason(attempt.reason)}</Text>}
                    </Space>
                  </Radio>
                ))}
              </Space>
            </Radio.Group>
            {!loading && options?.attempts?.length === 0 && (
              <Text type="secondary">{t('flowDebug.continuationNoAttempts')}</Text>
            )}
            <Alert
              type="info"
              showIcon
              message={t('flowDebug.continuationNewSession')}
              description={t('flowDebug.continuationSuffix')}
            />
          </>
        )}
      </Space>
    </Modal>
  );
}
