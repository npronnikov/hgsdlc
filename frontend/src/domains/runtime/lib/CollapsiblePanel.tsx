import { useLayoutEffect, useRef, type ReactNode, type RefObject } from 'react';
import { useTranslation } from 'react-i18next';
import { DownOutlined, LeftOutlined, RightOutlined } from '@ant-design/icons';

export interface CollapsiblePanelProps {
  as?: 'div' | 'aside';
  side: 'left' | 'right' | 'bottom';
  label: string;
  railLabel?: ReactNode;
  testId?: string;
  collapsed: boolean;
  onExpand: () => void;
  className: string;
  expandedRef?: RefObject<HTMLDivElement>;
  children: ReactNode;
}

export function CollapsiblePanel({
  as: Container = 'div', side, label, railLabel, testId, collapsed, onExpand, className, expandedRef, children,
}: CollapsiblePanelProps): JSX.Element {
  const { t } = useTranslation();
  const ownRef = useRef<HTMLDivElement>(null);
  const contentRef = expandedRef ?? ownRef;
  const railRef = useRef<HTMLButtonElement>(null);
  const previous = useRef(collapsed);
  useLayoutEffect(() => {
    if (previous.current !== collapsed) {
      (collapsed ? railRef.current : contentRef.current)?.focus({ preventScroll: true });
      previous.current = collapsed;
    }
  }, [collapsed, contentRef]);

  return (
    <Container aria-label={Container === 'aside' ? label : undefined} data-testid={testId} className={`${className} run-console-collapsible run-console-collapsible--${side}${collapsed ? ' is-collapsed' : ''}`}>
      {collapsed && (
        <button
          ref={railRef}
          type="button"
          className="run-console-panel-rail"
          aria-label={t('runConsole.ariaExpandPanel', { panel: label })}
          onClick={onExpand}
        >
          <span className="run-console-panel-rail-label">{railLabel ?? label}</span>
          {side === 'left' ? <RightOutlined /> : side === 'right' ? <LeftOutlined /> : <DownOutlined rotate={180} />}
        </button>
      )}
      <div ref={contentRef} className="run-console-panel-content" hidden={collapsed} tabIndex={-1}>
        {children}
      </div>
    </Container>
  );
}
