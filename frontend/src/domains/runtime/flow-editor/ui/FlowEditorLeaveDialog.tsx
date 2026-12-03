import { useCallback, useLayoutEffect, useRef, useState } from 'react';
import { Modal } from 'antd';
import { useTranslation } from 'react-i18next';
import { useBlocker, useOutletContext, type BlockerFunction } from 'react-router-dom';
import type { ShellOutletContext } from '@app/shell';

export function FlowEditorLeaveDialog({ dirty }: { dirty: boolean }): JSX.Element {
  const { t } = useTranslation();
  const dirtyRef = useRef(dirty);
  const confirmLogout = useOutletContext<ShellOutletContext | null>()?.confirmLogout;
  const [pendingLogout, setPendingLogout] = useState<(() => Promise<void>) | null>(null);
  const shouldBlock = useCallback<BlockerFunction>(({ currentLocation, nextLocation }) =>
    dirtyRef.current && currentLocation.pathname !== nextLocation.pathname, []);
  const blocker = useBlocker(shouldBlock);

  useLayoutEffect(() => {
    dirtyRef.current = dirty;
    if (!dirty) return;
    const warnBeforeUnload = (event: BeforeUnloadEvent): void => {
      if (!dirtyRef.current) return;
      event.preventDefault();
      event.returnValue = true;
    };
    window.addEventListener('beforeunload', warnBeforeUnload);
    if (confirmLogout) confirmLogout.current = logout => setPendingLogout(() => logout);
    return () => {
      window.removeEventListener('beforeunload', warnBeforeUnload);
      if (confirmLogout) confirmLogout.current = null;
    };
  }, [dirty, confirmLogout]);

  function discard(): void {
    if (pendingLogout) {
      dirtyRef.current = false;
      setPendingLogout(null);
      void pendingLogout();
    } else {
      blocker.proceed?.();
    }
  }

  return (
    <Modal
      open={blocker.state === 'blocked' || Boolean(pendingLogout)}
      title={t('flowEditor.modalLeaveTitle')}
      okText={t('flowEditor.modalDiscardChanges')}
      cancelText={t('flowEditor.modalKeepEditing')}
      okButtonProps={{ danger: true }}
      onOk={discard}
      onCancel={() => {
        setPendingLogout(null);
        blocker.reset?.();
      }}
    >
      {t('flowEditor.modalCancelEditContentCreate')}
    </Modal>
  );
}
