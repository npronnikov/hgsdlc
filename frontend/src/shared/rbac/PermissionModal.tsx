import { createContext, useCallback, useContext, useEffect, useMemo, useRef, type ReactNode } from 'react';
import { Modal, type ModalFuncProps } from 'antd';
import { usePermissionVisibility } from './PermissionVisibility';

type ModalKind = 'confirm' | 'info' | 'success' | 'warning' | 'error';
type ModalApi = Pick<typeof Modal, ModalKind>;
type ModalHandle = ReturnType<ModalApi['confirm']>;
type ShowModal = (kind: ModalKind, config: ModalFuncProps, canAct: () => boolean) => ModalHandle;

const ScopedModalContext = createContext<ShowModal | null>(null);
const ignoredModal: ModalHandle = { destroy: () => {}, update: () => {} };

function guardedConfig(config: ModalFuncProps, canAct: () => boolean, retainOnDenial: boolean): ModalFuncProps {
  const guard = (action: ModalFuncProps['onOk'], retain: boolean) => {
    if (!action) return undefined;
    // Antd uses callback arity to distinguish explicit close callbacks from auto-close.
    if (action.length) {
      return (close: () => void) => {
        if (canAct()) return action(close);
        if (retain) return Promise.reject();
        close();
      };
    }
    return () => {
      if (canAct()) return action();
      if (retain) return Promise.reject();
    };
  };
  // Escape and the close icon invoke onCancel outside Antd's awaited action button.
  return { ...config, onOk: guard(config.onOk, retainOnDenial), onCancel: guard(config.onCancel, false) };
}

/** One contextual modal holder belongs to each retained permission boundary. */
export function PermissionModalProvider({ children }: { children: ReactNode }): JSX.Element {
  const visible = usePermissionVisibility();
  const permissionVisible = useRef(visible);
  permissionVisible.current = visible;
  useEffect(() => {
    permissionVisible.current = visible;
    return () => { permissionVisible.current = false; };
  }, [visible]);
  const [modal, holder] = Modal.useModal();
  const show = useCallback<ShowModal>((kind, config, canAct) => {
    const allowed = () => permissionVisible.current && canAct();
    if (!allowed()) return ignoredModal;
    const handle = modal[kind](guardedConfig(config, allowed, true));
    // Hook await mode consumes rejected onOk promises while preserving the open dialog.
    void handle.then(() => {}, () => {});
    return handle;
  }, [modal]);
  return <ScopedModalContext.Provider value={show}>{children}{holder}</ScopedModalContext.Provider>;
}

/** Falls back to Antd's static API outside a retained permission boundary. */
export function usePermissionModal(allowed = true): ModalApi {
  const scoped = useContext(ScopedModalContext);
  const visible = usePermissionVisibility();
  const canAct = useRef(visible && allowed);
  canAct.current = visible && allowed;
  useEffect(() => {
    canAct.current = visible && allowed;
    return () => { canAct.current = false; };
  }, [visible, allowed]);
  return useMemo(() => {
    const show = (kind: ModalKind) => (config: ModalFuncProps): ModalHandle => {
      if (!canAct.current) return ignoredModal;
      if (scoped) return scoped(kind, config, () => canAct.current);
      return Modal[kind](guardedConfig(config, () => canAct.current, false));
    };
    return { confirm: show('confirm'), info: show('info'), success: show('success'), warning: show('warning'), error: show('error') };
  }, [scoped]);
}
