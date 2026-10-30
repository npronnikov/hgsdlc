import { Button, Input, Modal, Space, Typography } from 'antd';
import { useTranslation } from 'react-i18next';

export function CallbackTokenRevealModal({ token, onClose }: { token: string | null; onClose: () => void }): JSX.Element {
  const { t } = useTranslation();
  return (
    <Modal title={t('projectSettings.externalGatesTokenTitle')} open={token !== null} onCancel={onClose} onOk={onClose}
      okText={t('projectSettings.externalGatesTokenSaved')} destroyOnHidden>
      <Space direction="vertical" style={{ width: '100%' }}>
        <Typography.Text>{t('projectSettings.externalGatesTokenOnce')}</Typography.Text>
        <Input.Password readOnly value={token ?? ''} visibilityToggle />
        <Button onClick={() => { if (token) void navigator.clipboard.writeText(token); }}>{t('projectSettings.externalGatesTokenCopy')}</Button>
      </Space>
    </Modal>
  );
}
