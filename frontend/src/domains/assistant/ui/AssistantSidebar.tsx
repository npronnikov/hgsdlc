import { useLayoutEffect, useRef, type PropsWithChildren, type ReactNode } from 'react';
import { CloseOutlined } from '@ant-design/icons';
import { Button } from 'antd';
import { useTranslation } from 'react-i18next';
import { TESTIDS } from '@shared/index';
import type { useAssistantSplit } from '../hooks/useAssistantSplit';
import './assistantOverlay.css';

type Props = PropsWithChildren<{
  layout: Pick<ReturnType<typeof useAssistantSplit>, 'wide' | 'chatWidth' | 'dividerWidth' | 'separator'>;
  controls: string;
  id?: string;
  simple?: boolean;
  hidden?: boolean;
  actions?: ReactNode;
  onClose: () => void;
}>;

export function AssistantSidebar({ layout, controls, id, simple, hidden, actions, children, onClose }: Props) {
  const { t } = useTranslation();
  const panel = useRef<HTMLElement>(null);
  useLayoutEffect(() => {
    const el = panel.current;
    if (!hidden && !layout.wide && el && !el.contains(document.activeElement)) {
      el.focus({ preventScroll: true });
    }
  }, [hidden, layout.wide]);

  return <>
    {!hidden && layout.wide && (
      <div role="separator" aria-orientation="vertical" aria-controls={controls} tabIndex={0}
        aria-label={t('assistant.resizeChat')} title={t('assistant.resizeHint')}
        className="assistant-divider" style={{ width: layout.dividerWidth }}
        data-testid={simple ? 'simple-divider' : TESTIDS.assistant.divider} {...layout.separator} />
    )}
    <aside ref={panel} id={id} hidden={hidden} tabIndex={-1}
      className={'assistant-sidebar' + (simple ? ' simple-chat' : '') + (layout.wide ? '' : ' is-overlay')}
      aria-label={t('assistant.title')} data-testid={TESTIDS.assistant.window}
      style={{ width: layout.wide ? layout.chatWidth : undefined }}>
      <header className="assistant-heading">
        <strong>{t('assistant.title')}</strong>
        {actions}
        <Button type="text" size="small" icon={<CloseOutlined />} aria-label={t('common.close')}
          title={t('common.close')} data-testid={TESTIDS.assistant.close} onClick={onClose} />
      </header>
      {children}
    </aside>
  </>;
}
