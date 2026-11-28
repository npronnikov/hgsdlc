import { useEffect } from 'react';
import { Modal } from 'antd';
import { useTranslation } from 'react-i18next';
import { useBlocker } from 'react-router-dom';

export function FlowEditorLeaveDialog(): JSX.Element {
  const { t } = useTranslation();
  const blocker = useBlocker(({ currentLocation, nextLocation }) => currentLocation.pathname !== nextLocation.pathname);

  useEffect(() => {
    const warnBeforeUnload = (event: BeforeUnloadEvent): void => {
      event.preventDefault();
      event.returnValue = true;
    };
    window.addEventListener('beforeunload', warnBeforeUnload);
    return () => window.removeEventListener('beforeunload', warnBeforeUnload);
  }, []);

  return (
    <Modal
      open={blocker.state === 'blocked'}
      title={t('flowEditor.modalLeaveTitle')}
      okText={t('flowEditor.modalDiscardChanges')}
      cancelText={t('flowEditor.modalKeepEditing')}
      okButtonProps={{ danger: true }}
      onOk={blocker.proceed}
      onCancel={blocker.reset}
    >
      {t('flowEditor.modalCancelEditContentCreate')}
    </Modal>
  );
}
