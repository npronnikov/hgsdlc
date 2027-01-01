import { useLayoutEffect, useRef, useState } from 'react';

const DIVIDER = 14;
const SPLIT_AT = 960;
const MIN_PAGE = 600;
const MIN_CHAT = 320;
const DEFAULT_RATIO = 0.7;

function readRatio(key: string): number {
  try {
    const ratio = JSON.parse(localStorage.getItem(key) ?? 'null')?.ratio;
    if (typeof ratio === 'number' && ratio > 0 && ratio < 1) return ratio;
  } catch { /* Storage may be disabled. */ }
  return DEFAULT_RATIO;
}

export function useAssistantSplit(username?: string) {
  const key = 'hgsdlc.assistant.layout.' + (username ?? '');
  const [stored, setStored] = useState(() => ({ key, ratio: readRatio(key) }));
  if (key !== stored.key) setStored({ key, ratio: readRatio(key) });
  const [width, setWidth] = useState(0);
  const wide = !width || width >= SPLIT_AT;
  const drag = useRef<{ id: number; x: number; start: number }>();
  const [preview, setPreview] = useState<number>();

  useLayoutEffect(() => {
    // Keep saved proportions and the 960px breakpoint independent of the navigation rail.
    const el = document.documentElement;
    const measure = () => {
      if (el.clientWidth) setWidth(el.clientWidth);
    };
    measure();
    const observer = new ResizeObserver(measure);
    observer.observe(el);
    return () => observer.disconnect();
  }, []);

  const available = Math.max(MIN_PAGE + MIN_CHAT, width - DIVIDER);
  const limit = (px: number) => Math.max(MIN_PAGE, Math.min(available - MIN_CHAT, px));
  const left = limit(preview ?? Math.round(available * stored.ratio));
  const save = (ratio: number) => {
    setStored({ key, ratio });
    try {
      localStorage.setItem(key, JSON.stringify({ ratio }));
    } catch { /* Keep the choice in memory. */ }
  };
  const resize = (px: number) => save(limit(px) / available);
  const reset = () => save(DEFAULT_RATIO);
  const cancel = () => {
    drag.current = undefined;
    setPreview(undefined);
  };
  useLayoutEffect(cancel, [width, key]);

  const separator = {
    'aria-valuemin': Math.round(100 * MIN_PAGE / available),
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
        case 'Home': resize(MIN_PAGE); break;
        case 'End': resize(available - MIN_CHAT); break;
        case 'Enter': reset(); break;
        default: return;
      }
      event.preventDefault();
    },
  };
  return {
    wide, separator,
    dividerWidth: DIVIDER,
    chatWidth: available - left,
  };
}
