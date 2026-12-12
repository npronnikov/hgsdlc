import { host } from '@shared/platform/host';
import { useState } from 'react';
import { Alert, Button, Divider, Input, Modal, Space, Typography } from 'antd';
import { useTranslation } from 'react-i18next';
import { defaultServer, server } from './connection';
import { useConnection } from './useConnection';
import { useNotificationSettings } from './notifications';

function NotificationSettings({ userId }: { userId: string }) {
  const { t } = useTranslation();
  const { permission, toggle } = useNotificationSettings(userId);
  const [failed, setFailed] = useState(false);
  const enabled = permission === 'granted';
  return (
    <>
      <Divider />
      <Typography.Title level={5}>{t('desktop.alerts')}</Typography.Title>
      <Typography.Paragraph>{t('desktop.' + permission)}</Typography.Paragraph>
      {permission !== 'denied' && (
        <Button data-testid="desktop-notifications" onClick={() => {
          setFailed(false);
          void toggle().catch(() => setFailed(true));
        }}>{t(enabled ? 'desktop.disable' : 'desktop.enable')}</Button>
      )}
      {failed && <Alert type="error" message={t('desktop.denied')} />}
    </>
  );
}

export function ConnectionSettings({ userId, onClose }: { userId?: string; onClose: () => void }) {
  const { t } = useTranslation();
  const { value, edit, error, checking, connect } = useConnection();
  return (
    <Modal open title={t('desktop.title')} footer={null} onCancel={onClose}
      closable={!checking} maskClosable={!checking} keyboard={!checking}>
      {defaultServer && (
        <Space direction="vertical" style={{ width: '100%' }}>
          <label htmlFor="hg-server">{t('desktop.server')}</label>
          <Input id="hg-server" data-testid="desktop-server" value={value} disabled={checking}
            placeholder={defaultServer} onChange={event => edit(event.target.value)} />
          <Typography.Text type="secondary">{t('desktop.help', { defaultServer })}</Typography.Text>
          {error && <Alert type="error" showIcon message={t(error)} />}
          <Space>
            <Button type="primary" data-testid="desktop-connect" loading={checking}
              disabled={value.trim() === server} onClick={() => void connect()}>{t('desktop.connect')}</Button>
            <Button disabled={value === defaultServer || checking} onClick={() => edit(defaultServer)}>{t('desktop.local')}</Button>
          </Space>
        </Space>
      )}
      {host.notifications && userId && <NotificationSettings userId={userId} />}
    </Modal>
  );
}
