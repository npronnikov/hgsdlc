import { useRef, useState } from 'react';
import { App, Button, Modal } from 'antd';
import { CopyOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';

interface Props {
  text: string | (() => Promise<string>);
  label: string;
  disabled?: boolean;
  compact?: boolean;
}

export function CopyOutput({ text, label, disabled, compact }: Props) {
  const { t } = useTranslation();
  const { message } = App.useApp();
  const field = useRef<HTMLTextAreaElement>(null);
  const [manual, setManual] = useState('');
  const [busy, setBusy] = useState(false);
  async function copy() {
    setBusy(true);
    try {
      const value = typeof text === 'string' ? text : await text();
      if (!value) throw new Error();
      try {
        await navigator.clipboard.writeText(value);
        void message.success(t('simpleRun.copied'));
      } catch {
        setManual(value);
      }
    } catch {
      void message.error(t('simpleRun.copyFailed'));
    } finally { setBusy(false); }
  }
  return <>
    <Button size="small" type="text" loading={busy} disabled={disabled || !text} title={label}
      aria-label={label} icon={<CopyOutlined />} onClick={() => void copy()}>
      {!compact && t('simpleRun.copy')}
    </Button>
    <Modal open={!!manual} onCancel={() => setManual('')} footer={null} title={t('simpleRun.manualCopy')}
      afterOpenChange={open => { if (open) field.current?.focus(); }}>
      <textarea ref={field} aria-label={label} style={{ width: '100%' }} rows={9}
        value={manual} readOnly onFocus={e => e.currentTarget.select()} />
    </Modal>
  </>;
}
