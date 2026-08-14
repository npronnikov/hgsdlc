/**
 * NewKeyRevealModal — state-less модалка показа свежесозданного ключа.
 * Дословный порт из pages/Settings.jsx.
 */

import { useState } from 'react';
import { Button, Modal, Space } from 'antd';
import { useTranslation } from 'react-i18next';

interface NewKeyRevealModalProps {
  open: boolean;
  plaintext: string;
  onClose: () => void;
}

export function NewKeyRevealModal({ open, plaintext, onClose }: NewKeyRevealModalProps): JSX.Element {
  const { t } = useTranslation();
  const [copied, setCopied] = useState(false);

  const handleCopy = (): void => {
    navigator.clipboard.writeText(plaintext).then(() => {
      setCopied(true);
      setTimeout(() => setCopied(false), 2000);
    });
  };

  return (
    <Modal
      title={t('settingsPage.apiKeyGenerated')}
      open={open}
      onCancel={onClose}
      footer={[
        <Button key="close" type="primary" onClick={onClose}>
          {t('settingsPage.iHaveCopied')}
        </Button>,
      ]}
      closable={false}
      maskClosable={false}
    >
      <Space direction="vertical" style={{ width: '100%' }} size={12}>
        <div
          style={{
            padding: '10px 12px',
            background: 'var(--status-warn-bg)',
            border: '1px solid color-mix(in oklab, var(--status-warn) 40%, transparent)',
            borderRadius: 6,
            fontSize: 12.5,
            color: 'var(--text-secondary)',
            lineHeight: 1.5,
          }}
        >
          {t('settingsPage.apiKeyRevealWarning')}
        </div>
        <div
          style={{
            fontFamily: 'monospace',
            fontSize: 13,
            padding: '10px 12px',
            background: 'var(--surface-2)',
            border: '1px solid var(--border)',
            borderRadius: 6,
            wordBreak: 'break-all',
          }}
        >
          {plaintext}
        </div>
        <Button onClick={handleCopy} style={{ width: '100%' }}>
          {copied ? t('common.copied') : t('settingsPage.copyToClipboard')}
        </Button>
      </Space>
    </Modal>
  );
}
