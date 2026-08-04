/**
 * NewKeyRevealModal — state-less модалка показа свежесозданного ключа.
 * Дословный порт из pages/Settings.jsx.
 */

import { useState } from 'react';
import { Button, Modal, Space } from 'antd';

interface NewKeyRevealModalProps {
  open: boolean;
  plaintext: string;
  onClose: () => void;
}

export function NewKeyRevealModal({ open, plaintext, onClose }: NewKeyRevealModalProps): JSX.Element {
  const [copied, setCopied] = useState(false);

  const handleCopy = (): void => {
    navigator.clipboard.writeText(plaintext).then(() => {
      setCopied(true);
      setTimeout(() => setCopied(false), 2000);
    });
  };

  return (
    <Modal
      title="API Key Generated"
      open={open}
      onCancel={onClose}
      footer={[
        <Button key="close" type="primary" onClick={onClose}>
          I&apos;ve copied it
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
          This is the only time this key will be shown. Copy it now — it cannot be retrieved later.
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
          {copied ? 'Copied!' : 'Copy to clipboard'}
        </Button>
      </Space>
    </Modal>
  );
}
