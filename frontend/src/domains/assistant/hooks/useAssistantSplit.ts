import { useLayoutEffect, useRef, useState } from 'react';

const DIVIDER = 14;
// The app frame also includes the navigation menu. Simple Run only splits its content.
const limits = {
  app: { splitAt: 960, minPage: 600, minChat: 320 },
  simple: { splitAt: 820, minPage: 360, minChat: 240 },
};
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

export function useAssistantSplit(username?: string, mode: keyof typeof limits = 'app') {
  const { splitAt, minPage, minChat } = limits[mode];
  const prefix = mode === 'simple' ? 'hgsdlc.simple-run.layout.' : 'hgsdlc.assistant.layout.';
  const key = prefix + (username ?? '');
  const [stored, setStored] = useState(() => ({ key, layout: readLayout(key) }));
  if (key !== stored.key) setStored({ key, layout: readLayout(key) });
  const { layout } = stored;
  const root = useRef<HTMLDivElement>(null);
  const [width, setWidth] = useState(0);
  const wide = !width || width >= splitAt;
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

  const available = Math.max(minPage + minChat, width - DIVIDER);
  const limit = (px: number) => Math.max(minPage, Math.min(available - minChat, px));
  const left = limit(preview ?? Math.round(available * layout.ratio));
  const save = (next: typeof layout) => {
    setStored({ key, layout: next });
    try {
      localStorage.setItem(key, JSON.stringify(next));
    } catch { /* Keep the choice in memory. */ }
  };
  const resize = (px: number) => save({ ...layout, ratio: limit(px) / available });
  const reset = () => save({ ...layout, ratio: defaults.ratio });
  const cancel = () => {
    drag.current = undefined;
    setPreview(undefined);
  };
  useLayoutEffect(cancel, [width, key]);

  const separator = {
    'aria-valuemin': Math.round(100 * minPage / available),
    'aria-valuemax': Math.round(100 * (available - minChat) / available),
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
        case 'Home': resize(minPage); break;
        case 'End': resize(available - minChat); break;
        case 'Enter': reset(); break;
        default: return;
      }
      event.preventDefault();
    },
  };
  return {
    root, wide, separator,
    dividerWidth: DIVIDER,
    chatWidth: available - left,
    centeredWidth: Math.round(width * defaults.ratio) + 'px',
    hidden: layout.hidden,
    toggle: () => save({ ...layout, hidden: !layout.hidden }),
  };
}
