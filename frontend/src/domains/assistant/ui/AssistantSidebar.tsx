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
  actions?: ReactNode;
  onClose: () => void;
}>;

export function AssistantSidebar({ layout, controls, actions, children, onClose }: Props) {
  const { t } = useTranslation();
  const panel = useRef<HTMLElement>(null);
  useLayoutEffect(() => {
    const el = panel.current;
    if (!layout.wide && el && !el.contains(document.activeElement)) {
      el.focus({ preventScroll: true });
    }
  }, [layout.wide]);

  return <>
    {layout.wide && (
      <div role="separator" aria-orientation="vertical" aria-controls={controls} tabIndex={0}
        aria-label={t('assistant.resizeChat')} title={t('assistant.resizeHint')}
        className="assistant-divider" style={{ width: layout.dividerWidth }}
        data-testid={TESTIDS.assistant.divider} {...layout.separator} />
    )}
    <aside ref={panel} tabIndex={-1}
      className={'assistant-sidebar' + (layout.wide ? '' : ' is-overlay')}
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
