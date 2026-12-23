import { useLayoutEffect, useRef } from 'react';

// The summary and the new log arrive separately. Reserve only the distance already
// scrolled so a shorter intermediate layout cannot clamp the viewport to the top.
export function useSimpleFeed(enabled: boolean) {
  const feed = useRef<HTMLDivElement>(null);
  const column = useRef<HTMLDivElement>(null);
  const reading = useRef(0);

  useLayoutEffect(() => {
    const viewport = feed.current;
    const content = column.current;
    if (!enabled || !viewport || !content) return;

    let applied = viewport.scrollTop;
    const reserve = (top: number) => viewport.style.setProperty('--reading-offset', top + 'px');
    const onScroll = () => {
      if (viewport.scrollTop === applied) return;
      applied = reading.current = Math.max(0, viewport.scrollTop);
      reserve(applied);
    };
    const restore = () => {
      if (!viewport.clientHeight) return;
      // If the new screen is much shorter, keep its last few lines in view
      // instead of showing an empty page. Retain the requested offset as it grows.
      const top = Math.min(reading.current, Math.max(0, content.offsetHeight - 64));
      reserve(top);
      if (viewport.scrollTop !== top) viewport.scrollTop = top;
      applied = viewport.scrollTop;
    };

    restore();
    const observer = new ResizeObserver(restore);
    observer.observe(content);
    observer.observe(viewport);
    viewport.addEventListener('scroll', onScroll);
    return () => {
      observer.disconnect();
      viewport.removeEventListener('scroll', onScroll);
    };
  }, [enabled, feed]);

  return { feed, column };
}
