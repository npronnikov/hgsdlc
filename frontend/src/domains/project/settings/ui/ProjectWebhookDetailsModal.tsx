import { Button, Descriptions, Modal, Tag } from 'antd';
import { useTranslation } from 'react-i18next';

import type { ProjectOutboundWebhook } from '../model/projectWebhooks';

interface ProjectWebhookDetailsModalProps {
  webhook: ProjectOutboundWebhook | null;
  onClose: () => void;
}

export function ProjectWebhookDetailsModal({ webhook, onClose }: ProjectWebhookDetailsModalProps): JSX.Element {
  const { t, i18n } = useTranslation();
  if (!webhook) return <></>;

  return (
    <Modal
      open
      title={t('projectSettings.webhooks.detailsTitle', { name: webhook.name })}
      onCancel={onClose}
      width={640}
      footer={<Button onClick={onClose}>{t('common.close')}</Button>}
    >
      <Descriptions bordered size="small" column={1} className="project-webhook-details">
        <Descriptions.Item label={t('projectSettings.webhooks.name')}>{webhook.name}</Descriptions.Item>
        <Descriptions.Item label={t('projectSettings.webhooks.displayName')}>{webhook.display_name || '—'}</Descriptions.Item>
        <Descriptions.Item label={t('projectSettings.webhooks.event')}>{webhook.event || '—'}</Descriptions.Item>
        <Descriptions.Item label={t('projectSettings.webhooks.method')}>{webhook.method || '—'}</Descriptions.Item>
        <Descriptions.Item label="URL"><span style={{ overflowWrap: 'anywhere' }}>{webhook.url || '—'}</span></Descriptions.Item>
        <Descriptions.Item label={t('projectSettings.webhooks.headerName')}>{webhook.header_name || '—'}</Descriptions.Item>
        <Descriptions.Item label={t('projectSettings.webhooks.headerValue')}>
          {webhook.token_masked ? <Tag>{t('projectSettings.webhooks.masked')}</Tag> : '—'}
        </Descriptions.Item>
        <Descriptions.Item label={t('projectSettings.webhooks.createdAt')}>
          {webhook.created_at ? new Date(webhook.created_at).toLocaleString(i18n.language) : '—'}
        </Descriptions.Item>
      </Descriptions>
    </Modal>
  );
}
