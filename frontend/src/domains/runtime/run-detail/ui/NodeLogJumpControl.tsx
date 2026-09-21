import { ArrowDownOutlined } from '@ant-design/icons';
import { Tooltip } from 'antd';
import { useCallback, useEffect, useLayoutEffect, useRef, useState } from 'react';

interface NodeLogJumpControlProps {
  visible: boolean;
  scrollbarWidth: number;
  label: string;
  onJump: () => void;
  onFocusEditor: () => void;
}

/** Keyed by log identity by the viewer, so pending hover never crosses logs. */
export function NodeLogJumpControl({ visible, scrollbarWidth, label, onJump, onFocusEditor }: NodeLogJumpControlProps) {
  const button = useRef<HTMLButtonElement>(null);
  const timer = useRef<ReturnType<typeof setTimeout>>();
  const generation = useRef(0);
  const dismissed = useRef(false);
  const hovered = useRef(false);
  const [open, setOpen] = useState(false);

  const cancelPending = useCallback(() => {
    generation.current++;
    clearTimeout(timer.current);
    timer.current = undefined;
  }, []);

  const dismiss = useCallback(() => {
    cancelPending();
    dismissed.current = hovered.current;
    setOpen(false);
  }, [cancelPending]);

  useLayoutEffect(() => {
    cancelPending();
    setOpen(false);
    dismissed.current = false;
    hovered.current = false;
    if (!visible && document.activeElement === button.current) onFocusEditor();
    return cancelPending;
  }, [visible, cancelPending, onFocusEditor]);

  useEffect(() => {
    if (!visible) return;
    const onKeyDown = (event: KeyboardEvent) => {
      if (event.key === 'Escape' && (open || timer.current !== undefined)) dismiss();
    };
    document.addEventListener('keydown', onKeyDown);
    return () => document.removeEventListener('keydown', onKeyDown);
  }, [visible, open, dismiss]);

  const startHover = () => {
    hovered.current = true;
    if (!visible || open || dismissed.current || timer.current !== undefined) return;
    const expectedGeneration = generation.current;
    timer.current = setTimeout(() => {
      if (generation.current === expectedGeneration) {
        timer.current = undefined;
        setOpen(true);
      }
    }, 2000);
  };

  return (
    <Tooltip
      title={label}
      placement="left"
      open={visible && open}
      mouseEnterDelay={0}
      onOpenChange={next => { if (!next) setOpen(false); }}
      transitionName="node-log-tooltip-motion"
      classNames={{ root: 'node-log-jump-tooltip' }}
    >
      <button
        ref={button}
        type="button"
        className={`node-detail-log-jump${visible ? ' is-visible' : ''}`}
        style={{ right: scrollbarWidth + 12 }}
        aria-label={label}
        aria-hidden={!visible}
        aria-disabled={!visible}
        tabIndex={visible ? 0 : -1}
        onMouseEnter={startHover}
        onMouseLeave={() => { cancelPending(); hovered.current = false; dismissed.current = false; }}
        onClick={() => { if (visible) { dismiss(); onJump(); } }}
      >
        <span className="node-detail-log-jump-face"><ArrowDownOutlined aria-hidden /></span>
      </button>
    </Tooltip>
  );
}
