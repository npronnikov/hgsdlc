import { useLayoutEffect, useRef, useState } from 'react';

const DIVIDER = 14;
const MIN_STATUS = 360;
const MIN_CHAT = 240;
const SPLIT_AT = 820;
const defaults = { ratio: 0.7, hidden: false };

function readLayout(key: string): typeof defaults {
  try {
    const saved = JSON.parse(localStorage.getItem(key) ?? 'null');
    if (typeof saved?.hidden === 'boolean' && typeof saved.ratio === 'number' && Number.isFinite(saved.ratio)
      && saved.ratio > 0 && saved.ratio < 1) {
      return { ratio: saved.ratio, hidden: saved.hidden };
    }
  } catch { /* Storage may be disabled. */ }
  return defaults;
}

export function useSimpleSplit(username?: string, gateVisible = false) {
  const key = `hgsdlc.simple-run.layout.${username ?? ''}`;
  const [stored, setStored] = useState(() => ({ key, layout: readLayout(key) }));
  if (key !== stored.key) setStored({ key, layout: readLayout(key) });
  const { layout } = stored;
  const root = useRef<HTMLDivElement>(null);
  const [width, setWidth] = useState(0);
  const wide = width >= SPLIT_AT;
  // The Gate borrows the chat column without changing the saved summary layout.
  const [gateChatHidden, setGateChatHidden] = useState<boolean>();
  const hidden = gateVisible ? (gateChatHidden ?? (wide || layout.hidden)) : layout.hidden;
  useLayoutEffect(() => { setGateChatHidden(undefined); }, [gateVisible, key]);
  const drag = useRef<{ id: number; x: number; start: number }>();
  const [preview, setPreview] = useState<number>();

  useLayoutEffect(() => {
    const el = root.current;
    if (!el) return;
    const measure = () => {
      if (el.clientWidth) setWidth(el.clientWidth);
    };
    measure();
    const observer = new ResizeObserver(measure);
    observer.observe(el);
    return () => observer.disconnect();
  }, []);

  const available = Math.max(MIN_STATUS + MIN_CHAT, width - DIVIDER);
  const limit = (px: number) => Math.max(MIN_STATUS, Math.min(available - MIN_CHAT, px));
  const left = limit(preview ?? Math.round(available * layout.ratio));
  const save = (next: typeof layout) => {
    setStored({ key, layout: next });
    try {
      localStorage.setItem(key, JSON.stringify(next));
    } catch { /* Keep the choice for the current Run. */ }
  };
  const resize = (px: number) => save({ ...layout, ratio: limit(px) / available });
  const reset = () => save({ ...layout, ratio: defaults.ratio });
  const cancel = () => {
    drag.current = undefined;
    setPreview(undefined);
  };
  const separator = {
    'aria-valuemin': Math.round(100 * MIN_STATUS / available),
    'aria-valuemax': Math.round(100 * (available - MIN_CHAT) / available),
    'aria-valuenow': Math.round(100 * left / available),
    onPointerDown(event: React.PointerEvent<HTMLDivElement>) {
      if (event.button !== 0 || !event.isPrimary) return;
      event.currentTarget.setPointerCapture(event.pointerId);
      drag.current = { id: event.pointerId, x: event.clientX, start: left };
    },
    onPointerMove(event: React.PointerEvent<HTMLDivElement>) {
      const start = drag.current;
      if (start?.id === event.pointerId) setPreview(start.start + event.clientX - start.x);
    },
    onPointerUp(event: React.PointerEvent<HTMLDivElement>) {
      const start = drag.current;
      if (start?.id !== event.pointerId) return;
      if (start.x !== event.clientX) resize(start.start + event.clientX - start.x);
      cancel();
    },
    onPointerCancel: cancel,
    onLostPointerCapture: cancel,
    onDoubleClick: reset,
    onKeyDown(event: React.KeyboardEvent<HTMLDivElement>) {
      switch (event.key) {
        case 'ArrowLeft': resize(left - 24); break;
        case 'ArrowRight': resize(left + 24); break;
        case 'Home': resize(MIN_STATUS); break;
        case 'End': resize(available - MIN_CHAT); break;
        case 'Enter': reset(); break;
        default: return;
      }
      event.preventDefault();
    },
  };
  return {
    root, wide, hidden, separator,
    centeredWidth: !gateVisible && hidden && wide ? Math.round(width * defaults.ratio) + 'px' : undefined,
    columns: `${left}px ${DIVIDER}px minmax(0, 1fr)`,
    toggle: () => gateVisible ? setGateChatHidden(!hidden) : save({ ...layout, hidden: !hidden }),
  };
}
